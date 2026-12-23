package com.torch.mcserver

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * 事件任务与执行记录：cron 只对定时任务校验、事件只打本实例、成败都留痕。
 * 任务文件和记录文件都注入到临时目录。
 */
class TaskTriggerTest {

    private var root = ""
    private var tasksFile = ""
    private var runsFile = ""
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @BeforeTest
    fun setUp() {
        root = "${Platform.dataRoot}/test-trigger-${Platform.now()}-${Random.nextLong().toULong()}"
        tasksFile = "$root/tasks.json"
        runsFile = "$root/task-runs.json"
        Platform.mkdirs(root)
    }

    @AfterTest
    fun tearDown() {
        scope.cancel()
        Platform.deleteRecursively(root)
    }

    private fun registry(): InstanceRegistry = InstanceRegistry(scope, root)

    /** 事件任务要真跑起来，实例必须存在；用备份当动作，空目录也能压，不依赖进程。 */
    private fun withInstances(vararg ids: String): Pair<InstanceRegistry, Scheduler> {
        val reg = registry()
        ids.forEachIndexed { i, id ->
            reg.create(
                InstanceConfig(
                    id = id,
                    name = id,
                    version = "1.20.1",
                    coreType = CoreType.PAPER,
                    port = 25565 + i,
                ),
            )
        }
        return reg to Scheduler(reg, BackupManager(reg, "$root/backups"), scope, tasksFile, runsFile)
    }

    @Test
    fun 事件任务不需要写cron() {
        val (_, s) = withInstances()
        s.add(ScheduledTask("t-ev", "inst-a", cron = "", action = TaskAction.Stop, trigger = TaskTrigger.ON_STOP))
        assertEquals(1, s.list().size)
    }

    @Test
    fun 定时任务cron非法仍然拒绝() {
        val (_, s) = withInstances()
        assertFailsWith<ServerException> {
            s.add(ScheduledTask("t-bad", "inst-a", cron = "每天", action = TaskAction.Backup))
        }
    }

    @Test
    fun 事件只打本实例且发生在对应时刻() {
        val (_, s) = withInstances("inst-a", "inst-b")
        s.add(ScheduledTask("a1", "inst-a", "", TaskAction.Backup, trigger = TaskTrigger.ON_START))
        s.add(ScheduledTask("b1", "inst-b", "", TaskAction.Backup, trigger = TaskTrigger.ON_START))
        s.add(ScheduledTask("a2", "inst-a", "", TaskAction.Backup, trigger = TaskTrigger.ON_CRASH))

        runBlocking { s.fire(TaskTrigger.ON_START, "inst-a") }

        val runs = s.runs()
        assertEquals(1, runs.size, "只有 inst-a 的 ON_START 该跑")
        assertEquals("a1", runs.first().taskId)
    }

    @Test
    fun 执行失败也留记录() {
        val (_, s) = withInstances()
        // 实例不存在，execute 会取不到实例直接返回，这条按"已执行"记；
        // 换成对不存在的实例发指令，则会失败并留 failed 记录。
        s.add(ScheduledTask("c1", "inst-ghost", "", TaskAction.Command("say hi"), trigger = TaskTrigger.ON_START))
        runBlocking { s.fire(TaskTrigger.ON_START, "inst-ghost") }
        // 实例不存在时 execute 静默返回，不写记录，这是既有语义：没实例就没有动作可做
        assertTrue(s.runs().isEmpty(), "runs=" + s.runs().joinToString { "${it.taskId}:${it.ok}:${it.detail}" })

        // 真正失败的路径：实例存在但没启动，发指令会抛
        val (reg2, s2) = withInstances("inst-real")
        s2.add(ScheduledTask("c2", "inst-real", "", TaskAction.Command("say hi"), trigger = TaskTrigger.ON_START))
        runBlocking { s2.fire(TaskTrigger.ON_START, "inst-real") }
        val failed = s2.runs()
        assertEquals(1, failed.size)
        assertTrue(!failed.first().ok, "未启动时发指令应该记失败")
        assertTrue(failed.first().detail.isNotBlank())
    }

    @Test
    fun 记录会落盘并在新实例里读回() {
        val (_, s) = withInstances("inst-a")
        s.add(ScheduledTask("r1", "inst-a", "", TaskAction.Backup, trigger = TaskTrigger.ON_STOP))
        runBlocking { s.fire(TaskTrigger.ON_STOP, "inst-a") }
        assertTrue(Platform.exists(runsFile), "执行记录应该写文件")

        val (_, again) = withInstances()
        assertEquals(s.runs().size, again.runs().size, "重开调度器应能读回历史")
    }

    @Test
    fun 停用的任务不会被事件触发() {
        val (_, s) = withInstances("inst-a")
        s.add(ScheduledTask("d1", "inst-a", "", TaskAction.Backup, trigger = TaskTrigger.ON_START))
        s.setEnabled("d1", false)
        runBlocking { s.fire(TaskTrigger.ON_START, "inst-a") }
        assertTrue(s.runs().isEmpty())
    }

    @Test
    fun 事件不能当定时触发用() {
        val (_, s) = withInstances()
        assertFailsWith<ServerException> { runBlocking { s.fire(TaskTrigger.CRON, "inst-a") } }
    }
}
