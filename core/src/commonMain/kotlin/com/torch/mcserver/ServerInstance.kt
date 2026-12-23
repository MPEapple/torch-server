package com.torch.mcserver

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 单个 MC 服务器实例：管理进程生命周期、控制台输出、自动重启。
 * 生产级设计：状态机受控、日志不吞、异常上抛由上层决定。
 */
class ServerInstance(
    val config: InstanceConfig,
    private val scope: CoroutineScope,
    /** 存储根目录。默认 dataRoot；注册表注入隔离目录时跟着走，否则测试会写进真实目录。 */
    private val root: String = Platform.dataRoot,
) {
    val instanceDir: String get() = "$root/instances/${config.id}"

    private val _state = MutableStateFlow(InstanceState.STOPPED)
    val state: StateFlow<InstanceState> = _state.asStateFlow()

    private val _startedAt = MutableStateFlow<Long?>(null)
    val startedAt: StateFlow<Long?> = _startedAt.asStateFlow()

    private val _console = MutableSharedFlow<ConsoleLine>(
        replay = 200,
        extraBufferCapacity = 1000,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val console: Flow<ConsoleLine> = _console.asSharedFlow()

    private var process: ProcessHandle? = null
    private var monitorJob: Job? = null
    @Volatile private var intentionalStop = false

    val properties = ServerProperties(instanceDir)

    /** 实例 plugins 目录的管理器：列插件、装插件、启用禁用、删除。 */
    val plugins = PluginManager(instanceDir)

    /** 控制台日志：按天落盘到 实例目录/logs/console-yyyy-MM-dd.log。 */
    val logs = LogArchive("$instanceDir/logs")

    /** 启动实例。重复启动会抛 ILLEGAL_STATE。 */
    fun start() {
        when (_state.value) {
            InstanceState.RUNNING, InstanceState.STARTING ->
                throw ServerException(ErrorCode.ILLEGAL_STATE, "实例 ${config.id} 已在运行")
            InstanceState.STOPPING ->
                throw ServerException(ErrorCode.ILLEGAL_STATE, "实例 ${config.id} 正在停止，请稍候")
            else -> Unit
        }
        if (!properties.eulaAccepted()) {
            throw ServerException(ErrorCode.ILLEGAL_STATE, "必须先同意 EULA 才能启动: ${config.id}")
        }
        // 每次启动顺带清过期的控制台日志，避免长期占存储。
        try { logs.prune() } catch (_: Exception) { /* 清理失败不影响启动 */ }
        val jar = "${instanceDir}/${coreJarName(config.id)}"
        if (!Platform.exists(jar)) {
            throw ServerException(ErrorCode.NOT_FOUND, "服务端核心不存在: $jar")
        }

        intentionalStop = false
        _state.value = InstanceState.STARTING

        // 未注入 javaPath 时走平台默认：桌面 JVM 用系统 java，Android 给明确错误，
        // 避免手机端 fallback 到不存在的 "java" 后只报含糊的"进程启动失败"。
        val java = config.javaPath?.takeIf { it.isNotBlank() } ?: Platform.defaultJava()
        val command = buildList {
            add(java)
            add("-Xmx${config.maxMemoryMb}M")
            add("-Xms${config.minMemoryMb}M")
            addAll(config.extraJvmArgs.split(Regex("\\s+")).filter { it.isNotBlank() })
            add("-jar")
            add(coreJarName(config.id))
            add("nogui")
            addAll(config.extraServerArgs.split(Regex("\\s+")).filter { it.isNotBlank() })
        }

        try {
            process = Platform.startProcess(
                command = command,
                workingDir = instanceDir,
                onLine = { line -> emitLine(line) },
            )
        } catch (e: ServerException) {
            _state.value = InstanceState.STOPPED
            throw e
        }

        _startedAt.value = Platform.now()
        _state.value = InstanceState.RUNNING
        emitLine("实例已启动 (pid=${process?.pid})", LogLevel.INFO)

        // 守护：进程退出后按策略决定是否重启。
        // waitFor() 是阻塞调用，宿主 ViewModel 的 scope 是 Dispatchers.Main——
        // 直接在 scope 里等会让整个界面卡死，必须切到 IO 线程。
        monitorJob = scope.launch {
            withContext(Dispatchers.IO) {
                val p = process ?: return@withContext
                try {
                    p.waitFor()
                } catch (e: ServerException) {
                    emitLine("进程等待异常: ${e.message}", LogLevel.ERROR)
                }
                if (intentionalStop) {
                    // stop() 已负责清状态，这里不要覆盖它，避免自动重启误触发。
                    return@withContext
                }
                val code = try { p.exitValue() } catch (_: Exception) { -1 }
                _state.value = InstanceState.CRASHED
                emitLine("进程意外退出 (code=$code)", LogLevel.ERROR)
                if (config.autoRestart) {
                    emitLine("${config.restartDelaySeconds}s 后自动重启", LogLevel.WARN)
                    kotlinx.coroutines.delay(config.restartDelaySeconds * 1000L)
                    if (!intentionalStop) {
                        try { start() } catch (e: Exception) {
                            emitLine("自动重启失败: ${e.message}", LogLevel.ERROR)
                        }
                    }
                }
            }
        }
    }

    /** 优雅停止：发送 stop 指令，等待；超时强制杀。 */
    fun stop() {
        if (_state.value == InstanceState.STOPPED) return
        intentionalStop = true
        val p = process ?: run {
            _state.value = InstanceState.STOPPED
            return
        }
        _state.value = InstanceState.STOPPING
        var forceKilled = false
        try {
            p.sendCommand("stop")
        } catch (e: ServerException) {
            emitLine("发送 stop 失败，强制终止: ${e.message}", LogLevel.WARN)
            p.destroyForcibly()
            forceKilled = true
        }
        // 等进程真正退出，再清状态。否则调度器紧接着 start() 会撞端口。
        // 轮询 alive 而非 waitFor()，避免无限阻塞；超时则强杀。
        val deadline = Platform.now() + STOP_TIMEOUT_MS
        while (p.alive && Platform.now() < deadline) {
            Platform.sleep(50)
        }
        if (p.alive) {
            emitLine("停止超时，强制终止进程", LogLevel.WARN)
            p.destroyForcibly()
            forceKilled = true
        }
        monitorJob?.cancel()
        _state.value = InstanceState.STOPPED
        process = null
        _startedAt.value = null
        emitLine(if (forceKilled) "实例已强制停止" else "实例已停止", LogLevel.INFO)
    }

    /** 强制终止。 */
    fun kill() {
        intentionalStop = true
        process?.destroyForcibly()
        monitorJob?.cancel()
        process = null
        _state.value = InstanceState.STOPPED
        _startedAt.value = null
        emitLine("实例已强制终止", LogLevel.WARN)
    }

    /** 下发控制台指令。 */
    fun command(line: String) {
        val p = process ?: throw ServerException(ErrorCode.PROCESS_NOT_RUNNING, "实例未运行: ${config.id}")
        if (!p.alive) throw ServerException(ErrorCode.PROCESS_NOT_RUNNING, "进程已退出: ${config.id}")
        p.sendCommand(line)
        emitLine("> $line", LogLevel.DEBUG)
    }

    /**
     * 采集当前进程的 CPU/内存。未运行或采集失败返回 0。
     * Monitor 每次轮询调用，cpuPercent 依赖两次采样的时间差。
     */
    fun sampleProcess(): Pair<Double, Long> {
        val p = process ?: return 0.0 to 0L
        if (_state.value != InstanceState.RUNNING) return 0.0 to 0L
        return try {
            p.cpuPercent() to (p.memoryBytes() / (1024 * 1024))
        } catch (_: Throwable) {
            0.0 to 0L
        }
    }

    /** 当前快照（监控信息由外部 Monitor 注入）。 */
    fun snapshot(
        cpuPercent: Double = 0.0,
        memoryMb: Long = 0,
        tps: Double? = null,
        onlinePlayers: Int = 0,
    ): InstanceSnapshot = InstanceSnapshot(
        config = config,
        state = _state.value,
        pid = process?.pid,
        startedAt = _startedAt.value,
        cpuPercent = cpuPercent,
        memoryMb = memoryMb,
        tps = tps,
        onlinePlayers = onlinePlayers,
    )

    private fun emitLine(text: String, level: LogLevel = parseLevel(text)) {
        val line = ConsoleLine(config.id, Platform.now(), level, text)
        _console.tryEmit(line)
        // 落盘失败不能影响开服本身，但也不能静默到底：写失败时补一行到控制台提示。
        try {
            logs.append(line)
        } catch (e: Exception) {
            _console.tryEmit(ConsoleLine(config.id, Platform.now(), LogLevel.WARN, "控制台日志落盘失败: ${e.message}"))
        }
    }

    private fun parseLevel(text: String): LogLevel = when {
        text.contains("[ERROR]", true) || text.contains("Exception", true) -> LogLevel.ERROR
        text.contains("[WARN]", true) || text.contains("WARNING", true) -> LogLevel.WARN
        text.contains("[DEBUG]", true) -> LogLevel.DEBUG
        else -> LogLevel.INFO
    }

    companion object {
        /** 发 stop 后等待进程退出的上限，超时强杀。 */
        private const val STOP_TIMEOUT_MS = 10_000L
    }
}
