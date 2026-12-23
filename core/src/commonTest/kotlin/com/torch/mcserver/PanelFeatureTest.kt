package com.torch.mcserver

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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
    fun 扫描目录能发现新解压的实例() {
        // 模拟用户从文件页解压一个服务端包进来：目录里只有 instance.json
        val source = InstanceConfig(
            id = "imported",
            name = "导入的服",
            version = "1.20.4",
            coreType = CoreType.PAPER,
            port = 25600,
        )
        Platform.mkdirs("$root/instances/imported")
        Platform.writeText("$root/instances/imported/instance.json", Json.encodeToString(source))

        val reg = InstanceRegistry(scope, root)
        // 构造时会 load 一次，这里先确认它认到了
        assertTrue(reg.all().any { it.config.id == "imported" }, "构造时就该扫到")

        // 再模拟运行中新增一个目录
        val late = source.copy(id = "late", name = "后放进来的", port = 25601)
        Platform.mkdirs("$root/instances/late")
        Platform.writeText("$root/instances/late/instance.json", Json.encodeToString(late))

        val found = reg.rescan()
        assertEquals(1, found.size)
        assertEquals("late", found.first().id)
        assertTrue(reg.get("late").config.name == "后放进来的")
        // 再扫一次不该重复
        assertTrue(reg.rescan().isEmpty())
    }

    @Test
    fun 复制实例带配置但不带存档() {
        val reg = InstanceRegistry(scope, root)
        val src = reg.create(
            InstanceConfig(id = "src", name = "原服", version = "1.20.1", coreType = CoreType.PAPER, port = 25580),
        )
        src.properties.writeAny(mapOf("motd" to "原服标语", "max-players" to "30"))
        src.properties.acceptEula()
        Platform.writeText("${src.instanceDir}/world/level.dat", "存档")

        val copy = reg.duplicate("src")

        assertTrue(copy.config.id != "src")
        assertEquals("原服 副本", copy.config.name)
        assertEquals(25581, copy.config.port)
        assertEquals("原服标语", copy.properties.readAll()["motd"])
        assertEquals("30", copy.properties.readAll()["max-players"])
        assertTrue(copy.properties.eulaAccepted(), "EULA 应该一起带过来")
        assertTrue(!Platform.exists("${copy.instanceDir}/world/level.dat"), "存档不该被复制")
        // 原实例不受影响
        assertEquals("原服标语", src.properties.readAll()["motd"])
    }

    @Test
    fun 复制时端口被占就往后找() {
        val reg = InstanceRegistry(scope, root)
        reg.create(InstanceConfig(id = "a", name = "A", version = "1.20.1", coreType = CoreType.PAPER, port = 25590))
        reg.create(InstanceConfig(id = "b", name = "B", version = "1.20.1", coreType = CoreType.PAPER, port = 25591))
        val copy = reg.duplicate("a")
        assertEquals(25592, copy.config.port)
    }

    @Test
    fun 批量指令跳过未运行的实例() {
        val reg = InstanceRegistry(scope, root)
        reg.create(
            InstanceConfig(id = "idle-1", name = "停着的", version = "1.20.1", coreType = CoreType.PAPER, port = 25572),
        )
        val server = TorchServer(scope, registry = reg)
        val results = server.commandAll("say hi")
        assertEquals(1, results.size)
        assertTrue(!results.first().ok)
        assertTrue(results.first().error!!.contains("未运行"))
    }

    @Test
    fun 空指令直接拒绝() {
        val reg = InstanceRegistry(scope, root)
        val server = TorchServer(scope, registry = reg)
        assertFailsWith<ServerException> { server.commandAll("   ") }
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
