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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 面板层能力：在线列表解析、目录占用统计、任务手动执行。 */
class PanelFeatureTest {

    private var root = ""
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @BeforeTest
    fun setUp() {
        root = "${Platform.dataRoot}/test-panel-${Platform.now()}-${Random.nextLong().toULong()}"
        Platform.mkdirs(root)
    }

    @AfterTest
    fun tearDown() {
        scope.cancel()
        Platform.deleteRecursively(root)
    }

    @Test
    fun 解析list回显() {
        val line = "[12:00:01] [Server thread/INFO]: There are 2 of a max of 20 players online: Steve, Alex"
        assertEquals(listOf("Steve", "Alex"), PlayerManager.parseOnlineList(line))
        assertEquals(emptyList(), PlayerManager.parseOnlineList("There are 0 of a max of 20 players online:"))
        assertNull(PlayerManager.parseOnlineList("Steve joined the game"))
        assertEquals(listOf("小明"), PlayerManager.parseOnlineList("There are 1 of a max of 8 players online: 小明"))
    }

    @Test
    fun 目录占用递归统计() {
        Platform.mkdirs("$root/a/b")
        Platform.writeText("$root/one.txt", "12345")          // 5 字节
        Platform.writeText("$root/a/two.txt", "1234567890")    // 10 字节
        Platform.writeText("$root/a/b/three.txt", "123")       // 3 字节
        assertEquals(18L, dirSize(root))
    }

    @Test
    fun 目录占用对不存在的路径给零() {
        assertEquals(0L, dirSize("$root/not-here"))
    }

    @Test
    fun 手动执行任务会留记录() {
        val reg = InstanceRegistry(scope, root)
        val inst = reg.create(
            InstanceConfig(
                id = "inst-manual",
                name = "手动",
                version = "1.20.1",
                coreType = CoreType.PAPER,
                port = 25571,
            ),
        )
        val s = Scheduler(reg, BackupManager(reg, "$root/backups"), scope, "$root/tasks.json", "$root/runs.json")
        s.add(ScheduledTask("m1", inst.config.id, "0 4 * * *", TaskAction.Backup))

        val run = runBlocking { s.runNow("m1") }
        assertTrue(run.ok, "备份应成功：${run.detail}")
        assertEquals(1, s.runs().size)

        assertFailsWith<ServerException> { runBlocking { s.runNow("没这个任务") } }
    }

    @Test
    fun 手动执行实例不存在时记失败而不是抛() {
        val reg = InstanceRegistry(scope, root)
        val s = Scheduler(reg, BackupManager(reg, "$root/backups"), scope, "$root/tasks.json", "$root/runs.json")
        s.add(ScheduledTask("m2", "ghost", "0 4 * * *", TaskAction.Backup))
        val run = runBlocking { s.runNow("m2") }
        assertTrue(!run.ok)
        assertTrue(run.detail.isNotBlank())
    }
}
