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
    private val runsFile: String = "${Platform.dataRoot}/task-runs.json",
    private val json: Json = Json { prettyPrint = true; ignoreUnknownKeys = true },
) {
    private val tasksPath get() = tasksFile
    private val runsPath get() = runsFile
    private val _tasks = mutableListOf<ScheduledTask>()
    private val _runs = mutableListOf<TaskRun>()
    private var ticker: Job? = null

    init {
        load()
        loadRuns()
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
        if (task.trigger == TaskTrigger.CRON) CronExpression.parse(task.cron) // 校验合法性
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

    /**
     * 手动跑一次，不看 cron 也不看启用状态——「先测一下这个任务对不对」用。
     * 实例不存在或动作失败都会返回 ok=false 的记录，不抛给调用方。
     */
    suspend fun runNow(id: String): TaskRun {
        val task = _tasks.firstOrNull { it.id == id }
            ?: throw ServerException(ErrorCode.NOT_FOUND, "定时任务不存在: $id")
        return try {
            if (execute(task)) record(task, true, "手动执行")
            else record(task, false, "实例不存在，没执行")
        } catch (e: Exception) {
            record(task, false, e.message ?: "执行失败")
        }
    }

    /** 最近的执行记录，新的在前。 */
    fun runs(limit: Int = 50): List<TaskRun> = _runs.sortedByDescending { it.at }.take(limit)

    private fun loadRuns() {
        if (!Platform.exists(runsPath)) return
        runCatching {
            _runs.addAll(json.decodeFromString<List<TaskRun>>(Platform.readText(runsPath)))
        }.onFailure {
            // 记录损坏不影响调度，直接当空历史，不抛给上层
            _runs.clear()
        }
    }

    private fun persistRuns() {
        val trimmed = _runs.sortedByDescending { it.at }.take(RUNS_KEEP)
        _runs.clear()
        _runs.addAll(trimmed)
        runCatching { Platform.writeText(runsPath, json.encodeToString(_runs.toList())) }
    }

    private fun record(task: ScheduledTask, ok: Boolean, detail: String): TaskRun {
        val now = Platform.now()
        val run = TaskRun(
            id = "${task.id}-$now",
            taskId = task.id,
            taskName = task.label(),
            instanceId = task.instanceId,
            at = now,
            ok = ok,
            detail = detail,
        )
        _runs.add(run)
        persistRuns()
        return run
    }

    /**
     * 事件触发：实例启动/停止/崩溃时，把挂在该事件上的任务跑一遍。
     * 由 TorchServer 监听实例状态后调用，调度器本身不订阅，避免耦合。
     */
    suspend fun fire(trigger: TaskTrigger, instanceId: String) {
        if (trigger == TaskTrigger.CRON) {
            throw ServerException(ErrorCode.INVALID_ARGUMENT, "定时任务不能当事件触发")
        }
        _tasks.filter { it.enabled && it.trigger == trigger && it.instanceId == instanceId }.forEach { task ->
            try {
                if (execute(task)) record(task, true, "已执行")
            } catch (e: Exception) {
                record(task, false, e.message ?: "执行失败")
            }
        }
    }

    fun start() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (true) {
                val now = Platform.now()
                _tasks.filter { it.enabled && it.trigger == TaskTrigger.CRON }.forEach { task ->
                    if (CronExpression.parse(task.cron).matches(now)) {
                        try {
                            if (execute(task)) record(task, true, "按 cron ${task.cron} 执行")
                        } catch (e: Exception) {
                            // 单个任务失败不影响调度器，但要留下记录
                            record(task, false, e.message ?: "执行失败")
                        }
                    }
                }
                delay(60_000L - (now % 60_000L))
            }
        }
    }

    fun stop() { ticker?.cancel(); ticker = null }

    /** 真正执行；实例不存在返回 false，调用方不该把它记成成功。 */
    private suspend fun execute(task: ScheduledTask): Boolean {
        val instance = registry.find(task.instanceId) ?: return false
        // stop() 内有最多 10s 的阻塞轮询、备份是文件压缩，都不能跑在调度线程上。
        withContext(Dispatchers.IO) {
            when (val action = task.action) {
                TaskAction.Restart -> { instance.stop(); instance.start() }
                TaskAction.Stop -> instance.stop()
                TaskAction.Backup -> backups.create(instance)
                is TaskAction.Command -> instance.command(action.command)
            }
        }
        return true
    }

    private fun ScheduledTask.label(): String {
        val what = when (val a = action) {
            TaskAction.Restart -> "重启"
            TaskAction.Stop -> "停止"
            TaskAction.Backup -> "备份"
            is TaskAction.Command -> "指令 ${a.command}"
        }
        return "${trigger.label} · $what"
    }

    private companion object {
        const val RUNS_KEEP = 200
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
