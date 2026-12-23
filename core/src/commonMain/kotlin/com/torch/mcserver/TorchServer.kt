package com.torch.mcserver

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString

/**
 * TorchServer —— 顶层门面（单一入口）。
 *
 * JVM 独立进程：`java -jar torch-server-all.jar` 启动后拿到该实例，接 CLI/HTTP 面板。
 * Android 库：火把依赖 AAR 后 `TorchServer(scope)` 直接用，注入 dataRoot 即可本地开服。
 *
 * 所有公开方法在生产级语义下：不吞异常、错误以 [ServerException] 携带 [ErrorCode] 上抛。
 */
class TorchServer(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob()),
    /** 可注入，便于测试失败路径；生产用默认实现。 */
    val downloader: CoreDownloader = CoreDownloader(),
    /** 核心目录：三层选择（核心 → 版本 → 构建），三源兼容（FastMirror/BMCL/PaperMC）。 */
    val catalog: CoreCatalog = CoreCatalog(),
    /** 实例注册表；默认落在 dataRoot，测试可注入隔离目录。 */
    registry: InstanceRegistry = InstanceRegistry(scope),
) {
    val registry = registry

    /** 按 id 取实例，取不到给 null，让调用方自己决定怎么提示。 */
    fun instance(id: String): ServerInstance? = registry.find(id)
    val backups = BackupManager(registry)
    val scheduler = Scheduler(registry, backups, scope)
    val monitor = Monitor(registry, scope)

    private val _events = MutableSharedFlow<ServerEvent>(replay = 50)
    val events: Flow<ServerEvent> = _events.asSharedFlow()

    /** 安装一个新实例（下载核心 + 生成默认配置 + 写 eula 待用户同意）。 */
    suspend fun install(
        name: String,
        version: String,
        coreType: CoreType,
        maxMemoryMb: Int = 2048,
        onProgress: (DownloadProgress) -> Unit = {},
    ): ServerInstance {
        // Forge/NeoForge 拿到的是 installer.jar，需先跑 --installServer 安装；
        // 基岩是 zip，需解压出可执行文件。这三类都不能当 server.jar 直接 -jar 启动。
        // 必须在创建实例之前拒绝：否则会残留一个必然启动失败的僵尸实例。
        if (coreType == CoreType.FORGE || coreType == CoreType.NEOFORGE) {
            throw ServerException(
                ErrorCode.UNSUPPORTED,
                "Forge/NeoForge 需要先运行 installer 安装服务端，暂不支持自动安装，请用原版或 Paper",
            )
        }
        if (coreType == CoreType.BEDROCK) {
            throw ServerException(
                ErrorCode.UNSUPPORTED,
                "基岩版服务端是 zip 包，需解压后单独运行，暂不支持，请用 Java 版核心",
            )
        }
        val id = generateId(name, version, coreType)
        val config = InstanceConfig(
            id = id,
            name = name,
            version = version,
            coreType = coreType,
            maxMemoryMb = maxMemoryMb,
        )
        val existing = registry.find(id)
        if (existing != null && Platform.exists("${existing.instanceDir}/${coreJarName(id)}")) {
            return existing // 已完整安装，直接返回
        }
        val createdNow = existing == null
        val instance = existing ?: registry.create(config)
        try {
            val artifact = downloader.resolve(version, coreType)
            // 固定落盘名为 "${id}.jar"，与 ServerInstance.start() 的查找路径一致。
            downloader.download(artifact, instance.instanceDir, onProgress, jarName = coreJarName(id))
            instance.properties.write(
                ServerProperties.Values(
                    motd = "由 Torch Server 托管",
                    port = config.port,
                    maxPlayers = 20,
                    onlineMode = true,
                ),
            )
        } catch (t: Throwable) {
            // 本次新建却失败：回滚实例，避免留下"显示已安装但没核心"的坏数据。
            if (createdNow) {
                try { registry.remove(id, deleteFiles = true) } catch (_: Throwable) {}
            }
            throw t
        }
        // 新装的实例立刻绑上控制台，否则 TPS / 在线人数要等到下次 startBackground 才有数。
        monitor.observe(instance)
        _events.emit(ServerEvent.InstanceInstalled(instance.config))
        return instance
    }

    /**
     * 按用户所选的三层构建安装（核心 → 版本 → 构建）。
     * 走 CoreCatalog.resolve 解析三源直链，支持 FastMirror 的全部核心、
     * BMCL 原版、PaperMC 官方 Paper。火把接入时用：
     *   catalog.listCores() → catalog.listVersions(core) → catalog.listBuilds(core, v) → installFromBuild(build)
     */
    suspend fun installFromBuild(
        name: String,
        build: CoreCatalog.Build,
        maxMemoryMb: Int = 2048,
        javaPath: String? = null,
        onProgress: (DownloadProgress) -> Unit = {},
    ): ServerInstance {
        // CoreType 只覆盖主流核心；Purpur/Folia 等 FastMirror 核心分类归到原版系。
        // 分类只影响启动参数与展示，实际下载走 build.core 名字，不影响正确性。
        val coreType = CoreType.entries.firstOrNull { it.id.equals(build.core, ignoreCase = true) }
            ?: CoreType.VANILLA
        val slug = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(20)
        val id = "$slug-${build.mcVersion}-${build.core}".lowercase()
            .replace(Regex("[^a-z0-9-]+"), "-")
        val config = InstanceConfig(
            id = id, name = name, version = build.mcVersion,
            coreType = coreType, coreName = build.core, maxMemoryMb = maxMemoryMb,
            javaPath = javaPath,
        )
        val existing = registry.find(id)
        if (existing != null && Platform.exists("${existing.instanceDir}/${coreJarName(id)}")) {
            return existing // 已完整安装，避免重复下载
        }
        val createdNow = existing == null
        val instance = existing ?: registry.create(config)
        try {
            val artifact = catalog.resolve(build)
            downloader.download(artifact.url, artifact.sha1, instance.instanceDir, onProgress, jarName = coreJarName(id))
            instance.properties.write(
                ServerProperties.Values(
                    motd = "由 Torch Server 托管", port = config.port,
                    maxPlayers = 20, onlineMode = true,
                ),
            )
        } catch (t: Throwable) {
            // 下载失败回滚本次新建的实例，否则下次进入"已有实例"会显示它却无核心，
            // 点启动只会报 NOT_FOUND，用户永远装不上。
            if (createdNow) {
                try { registry.remove(id, deleteFiles = true) } catch (_: Throwable) {}
            }
            throw t
        }
        _events.emit(ServerEvent.InstanceInstalled(instance.config))
        return instance
    }

    /** 同意 EULA（必须由宿主 UI 在用户明确同意后调用）。 */
    fun acceptEula(instanceId: String) {
        registry.get(instanceId).properties.acceptEula()
    }

    /** 启动调度器与监控。 */
    private var eventWatcher: Job? = null

    fun startBackground() {
        scheduler.start()
        monitor.start()
        registry.all().forEach { monitor.observe(it) }
        watchInstanceEvents()
    }

    fun stopBackground() {
        scheduler.stop()
        monitor.stop()
        eventWatcher?.cancel()
        eventWatcher = null
    }

    /**
     * 监听实例状态，把「启动后 / 停止后 / 崩溃后」三类事件任务打出去。
     * 只在状态真的变化时触发，避免同一个状态反复重放把任务刷爆。
     */
    private fun watchInstanceEvents() {
        if (eventWatcher?.isActive == true) return
        eventWatcher = scope.launch {
            registry.all().forEach { instance ->
                launch {
                    var last: InstanceState? = instance.state.value
                    instance.state.collect { now ->
                        val prev = last
                        last = now
                        if (prev == now) return@collect
                        val trigger = when (now) {
                            InstanceState.RUNNING -> TaskTrigger.ON_START
                            InstanceState.STOPPED -> TaskTrigger.ON_STOP
                            InstanceState.CRASHED -> TaskTrigger.ON_CRASH
                            else -> null
                        } ?: return@collect
                        runCatching { scheduler.fire(trigger, instance.config.id) }
                    }
                }
            }
        }
    }

    /**
     * 一键启动全部实例。单个实例失败不影响其它实例，失败原因逐条回传。
     * 未同意 EULA / 缺 java 的实例会以 ok=false 返回，不会中断整批。
     */
    fun startAll(): List<BatchResult> = registry.all().map { instance ->
        try {
            instance.start()
            BatchResult(instance.config.id, instance.config.name, true)
        } catch (e: Exception) {
            BatchResult(instance.config.id, instance.config.name, false, e.message ?: e.javaClass.simpleName)
        }
    }

    /**
     * 向所有运行中的实例广播同一条指令（MCSM 面板的"批量命令"）。
     * 没运行的实例直接跳过并记一条原因，不算失败——它本来就没法收指令。
     */
    fun commandAll(line: String): List<BatchResult> {
        val cmd = line.trim().removePrefix("/")
        if (cmd.isEmpty()) throw ServerException(ErrorCode.INVALID_ARGUMENT, "指令不能为空")
        return registry.all().map { instance ->
            if (instance.state.value != InstanceState.RUNNING) {
                BatchResult(instance.config.id, instance.config.name, false, "未运行，已跳过")
            } else {
                try {
                    instance.command(cmd)
                    BatchResult(instance.config.id, instance.config.name, true)
                } catch (e: Exception) {
                    BatchResult(instance.config.id, instance.config.name, false, e.message ?: e.javaClass.simpleName)
                }
            }
        }
    }

    /** 一键停止全部实例（优雅 stop，超时由实例自己强杀）。 */
    fun stopAll(): List<BatchResult> = registry.all().map { instance ->
        try {
            instance.stop()
            BatchResult(instance.config.id, instance.config.name, true)
        } catch (e: Exception) {
            BatchResult(instance.config.id, instance.config.name, false, e.message ?: e.javaClass.simpleName)
        }
    }

    /** 玩家管理入口。 */
    fun players(instanceId: String): PlayerManager =
        PlayerManager(registry.get(instanceId).instanceDir)

    /** FRP 隧道配置持久化（通用进程托管，不内置任何第三方服务）。 */
    fun saveFrpConfig(instanceId: String, config: FrpConfig) {
        val path = "${registry.get(instanceId).instanceDir}/frp.json"
        Platform.writeText(path, kotlinx.serialization.json.Json { prettyPrint = true }.encodeToString(config))
    }

    fun loadFrpConfig(instanceId: String): FrpConfig {
        val path = "${registry.get(instanceId).instanceDir}/frp.json"
        if (!Platform.exists(path)) return FrpConfig()
        return try {
            kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
                .decodeFromString<FrpConfig>(Platform.readText(path))
        } catch (e: Exception) {
            throw ServerException(ErrorCode.IO_ERROR, "读取 FRP 配置失败: ${e.message}", e)
        }
    }

    private fun generateId(name: String, version: String, coreType: CoreType): String {
        val slug = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(20)
        return "${slug}-${version}-${coreType.id}".replace(Regex("[^a-z0-9-]+"), "-")
    }

    /** 顶层事件。 */
    sealed interface ServerEvent {
        data class InstanceInstalled(val config: InstanceConfig) : ServerEvent
        data class InstanceStateChanged(val id: String, val state: InstanceState) : ServerEvent
        data class Error(val code: ErrorCode, val message: String) : ServerEvent
    }
}
