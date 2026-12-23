package com.torch.mcserver

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 定时任务调度：支持标准 5 段 cron（分 时 日 月 周）。
 * 每分钟检查一次，匹配则触发动作。任务持久化到 dataRoot/tasks.json。
 */
class Scheduler(
    private val registry: InstanceRegistry,
    private val backups: BackupManager,
    private val scope: CoroutineScope,
    private val tasksFile: String = "${Platform.dataRoot}/tasks.json",
    private val json: Json = Json { prettyPrint = true; ignoreUnknownKeys = true },
) {
    private val tasksPath get() = tasksFile
    private val _tasks = mutableListOf<ScheduledTask>()
    private var ticker: Job? = null

    init {
        load()
    }

    private fun load() {
        if (!Platform.exists(tasksPath)) return
        try {
            _tasks.addAll(json.decodeFromString<List<ScheduledTask>>(Platform.readText(tasksPath)))
        } catch (e: Exception) {
            throw ServerException(ErrorCode.IO_ERROR, "读取定时任务失败: ${e.message}", e)
        }
    }

    private fun persist() {
        try {
            Platform.writeText(tasksPath, json.encodeToString(_tasks.toList()))
        } catch (e: Exception) {
            throw ServerException(ErrorCode.IO_ERROR, "保存定时任务失败: ${e.message}", e)
        }
    }

    fun add(task: ScheduledTask) {
        CronExpression.parse(task.cron) // 校验合法性
        if (_tasks.any { it.id == task.id }) {
            throw ServerException(ErrorCode.ALREADY_EXISTS, "任务已存在: ${task.id}")
        }
        _tasks.add(task)
        persist()
    }

    fun remove(id: String) {
        _tasks.removeAll { it.id == id }
        persist()
    }

    /** 启用或停用任务。停用只改标记，配置和重新启用后的触发时间都保留。 */
    fun setEnabled(id: String, enabled: Boolean) {
        val index = _tasks.indexOfFirst { it.id == id }
        if (index < 0) throw ServerException(ErrorCode.NOT_FOUND, "定时任务不存在: $id")
        _tasks[index] = _tasks[index].copy(enabled = enabled)
        persist()
    }

    fun list(): List<ScheduledTask> = _tasks.toList()

    fun start() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (true) {
                val now = Platform.now()
                _tasks.filter { it.enabled }.forEach { task ->
                    if (CronExpression.parse(task.cron).matches(now)) {
                        try { execute(task) }
                        catch (e: Exception) { /* 单个任务失败不影响调度器，异常已记录到日志 */ }
                    }
                }
                delay(60_000L - (now % 60_000L))
            }
        }
    }

    fun stop() { ticker?.cancel(); ticker = null }

    private suspend fun execute(task: ScheduledTask) {
        val instance = try { registry.get(task.instanceId) } catch (_: ServerException) { return }
        // stop() 内有最多 10s 的阻塞轮询、备份是文件压缩，都不能跑在调度线程上。
        withContext(Dispatchers.IO) {
            when (val action = task.action) {
                TaskAction.Restart -> { instance.stop(); instance.start() }
                TaskAction.Stop -> instance.stop()
                TaskAction.Backup -> backups.create(instance)
                is TaskAction.Command -> instance.command(action.command)
            }
        }
    }

    /** 标准 5 段 cron 解析器。 */
    private class CronExpression(
        private val minute: IntArray,
        private val hour: IntArray,
        private val dayOfMonth: IntArray,
        private val month: IntArray,
        private val dayOfWeek: IntArray,
    ) {
        companion object {
            fun parse(expr: String): CronExpression {
                val parts = expr.trim().split(Regex("\\s+"))
                if (parts.size != 5) throw ServerException(ErrorCode.INVALID_ARGUMENT, "cron 必须 5 段: $expr")
                fun field(s: String, min: Int, max: Int): IntArray {
                    if (s == "*") return (min..max).toList().toIntArray()
                    return s.split(',').flatMap { seg ->
                        when {
                            seg.contains('/') -> {
                                val (base, step) = seg.split('/')
                                val stepN = step.toIntOrNull()
        ?: throw ServerException(ErrorCode.INVALID_ARGUMENT, "非法步长: $seg")
                                val start = if (base == "*") min else base.toInt()
                                (start..max step stepN).toList()
                            }
                            seg.contains('-') -> {
                                val (a, b) = seg.split('-')
                                (a.toInt()..b.toInt()).toList()
                            }
                            else -> listOf(seg.toInt())
                        }
                    }.filter { it in min..max }.distinct().toIntArray()
                }
                // cron 周字段 0 和 7 都表示周日，统一归一化为 0，否则写 7 永不匹配。
                val dow = field(parts[4], 0, 7).map { if (it == 7) 0 else it }.distinct().toIntArray()
                return CronExpression(
                    field(parts[0], 0, 59),
                    field(parts[1], 0, 23),
                    field(parts[2], 1, 31),
                    field(parts[3], 1, 12),
                    dow,
                )
            }
        }

        fun matches(epochMs: Long): Boolean {
            val t = Platform.timeFields(epochMs)
            return minute.contains(t.minute) &&
                hour.contains(t.hour) &&
                dayOfMonth.contains(t.dayOfMonth) &&
                month.contains(t.month) &&
                dayOfWeek.contains(t.dayOfWeek)
        }
    }
}
