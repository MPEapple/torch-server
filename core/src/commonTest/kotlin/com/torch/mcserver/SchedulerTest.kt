package com.torch.mcserver

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * 定时任务的行为约束：cron 校验、持久化往返、启停只改标记。
 * 任务文件注入到临时目录，避免动到真实 dataRoot/tasks.json。
 */
class SchedulerTest {

    private val root = "${Platform.dataRoot}/test-scheduler-${Platform.now()}"
    private val tasksFile = "$root/tasks.json"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @BeforeTest
    fun setUp() {
        Platform.mkdirs(root)
    }

    @AfterTest
    fun tearDown() {
        scope.cancel()
        Platform.deleteRecursively(root)
    }

    private fun scheduler(): Scheduler {
        val registry = InstanceRegistry(scope)
        return Scheduler(registry, BackupManager(registry), scope, tasksFile)
    }

    @Test
    fun 添加后落盘并能重新读回() {
        val first = scheduler()
        first.add(ScheduledTask("t1", "inst-a", "0 4 * * *", TaskAction.Backup))
        first.add(ScheduledTask("t2", "inst-a", "*/30 * * * *", TaskAction.Command("say hi")))

        val reloaded = scheduler().list()
        assertEquals(2, reloaded.size)
        assertEquals("0 4 * * *", reloaded.first { it.id == "t1" }.cron)
        assertEquals(TaskAction.Command("say hi"), reloaded.first { it.id == "t2" }.action)
    }

    @Test
    fun 非法cron拒绝入库() {
        val s = scheduler()
        assertFailsWith<ServerException> {
            s.add(ScheduledTask("bad", "inst-a", "0 4 *", TaskAction.Stop))
        }
        assertTrue(s.list().isEmpty())
    }

    @Test
    fun 重复id拒绝() {
        val s = scheduler()
        s.add(ScheduledTask("dup", "inst-a", "0 0 * * *", TaskAction.Restart))
        assertFailsWith<ServerException> {
            s.add(ScheduledTask("dup", "inst-a", "0 1 * * *", TaskAction.Stop))
        }
        assertEquals(1, s.list().size)
    }

    @Test
    fun 停用只改标记不删任务() {
        val s = scheduler()
        s.add(ScheduledTask("t1", "inst-a", "*/5 * * * *", TaskAction.Restart))

        s.setEnabled("t1", false)
        val stored = scheduler().list().single()
        assertEquals(false, stored.enabled)
        assertEquals("*/5 * * * *", stored.cron)

        s.setEnabled("t1", true)
        assertTrue(s.list().single().enabled)
    }

    @Test
    fun 对不存在的任务启停报错() {
        assertFailsWith<ServerException> { scheduler().setEnabled("nope", true) }
    }

    @Test
    fun 删除后从磁盘消失() {
        val s = scheduler()
        s.add(ScheduledTask("t1", "inst-a", "0 0 * * *", TaskAction.Stop))
        s.remove("t1")
        assertTrue(scheduler().list().isEmpty())
    }
}
