package com.torch.mcserver

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CoreTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Test
    fun coreIconsMapped() {
        // 每个核心都有非空图标，且不同核心图标不同（避免全是一个默认图标）
        val paper = CoreIcons.forCore("Paper", CoreCatalog.Category.PURE)
        val purpur = CoreIcons.forCore("Purpur", CoreCatalog.Category.PURE)
        val vanilla = CoreIcons.forCore("Vanilla", CoreCatalog.Category.VANILLA)
        assertTrue(paper.isNotBlank())
        assertTrue(paper != purpur)
        assertTrue(vanilla.isNotBlank())
        // 版本图标：正式版 / 快照 不同
        assertTrue(CoreIcons.forVersion("1.20.1") != CoreIcons.forVersion("24w12a"))
    }

    @Test
    fun threeSourcesSupported() {
        // 三源兼容：FastMirror / BMCL / PaperMC 都要在枚举里。
        val labels = CoreCatalog.Source.entries.map { it.label }
        assertTrue("FastMirror" in labels)
        assertTrue("BMCLAPI" in labels)
        assertTrue("PaperMC" in labels)
        assertEquals(3, CoreCatalog.Source.entries.size)
    }

    @Test
    fun coreJarNameContract() {
        // 下载落盘名与启动查找名必须一致：这是评测指出的致命 bug，锁死契约防回归。
        val id = "paper-1.20.1-paper"
        assertEquals("paper-1.20.1-paper.jar", coreJarName(id))
        assertTrue(coreJarName(id).endsWith(".jar"))
        // 不同实例 id 不能产生同名 jar
        assertTrue(coreJarName(id) != coreJarName("purpur-1.20.1-purpur"))
    }

    @Test
    fun coreTypeParsing() {
        assertEquals(CoreType.PAPER, CoreType.fromId("paper"))
        assertEquals(CoreType.VANILLA, CoreType.fromId("VANILLA"))
        assertFailsWith<ServerException> { CoreType.fromId("unknown") }
    }

    @Test
    fun propertiesEulaFlow() {
        val dir = "${Platform.dataRoot}/test-${Platform.now()}"
        Platform.mkdirs(dir)
        val props = ServerProperties(dir)
        assertTrue(!props.eulaAccepted())
        props.acceptEula()
        assertTrue(props.eulaAccepted())

        props.write(ServerProperties.Values(motd = "测试服", port = 25566, maxPlayers = 10, onlineMode = false))
        val all = props.readAll()
        assertEquals("测试服", all["motd"])
        assertEquals("25566", all["server-port"])
        assertEquals("10", all["max-players"])
        assertEquals("false", all["online-mode"])
        Platform.deleteRecursively(dir)
    }

    @Test
    fun instanceRegistryLifecycle() {
        val dir = "${Platform.dataRoot}/test-reg-${Platform.now()}"
        Platform.mkdirs(dir)
        val config = InstanceConfig(
            id = "test-${Platform.now()}",
            name = "Test",
            version = "1.20.1",
            coreType = CoreType.PAPER,
        )
        // 用独立 registry 避免污染默认 instances.json
        val registry = InstanceRegistry(scope, dir)
        val inst = registry.create(config)
        assertEquals(InstanceState.STOPPED, inst.state.value)
        assertFailsWith<ServerException> { registry.create(config) } // 重复
        registry.remove(config.id, deleteFiles = true)
        assertFailsWith<ServerException> { registry.get(config.id) }
        Platform.deleteRecursively(dir)
    }

    @Test
    fun playerManagerCrud() {
        val dir = "${Platform.dataRoot}/test-player-${Platform.now()}"
        Platform.mkdirs(dir)
        val pm = PlayerManager(dir)
        pm.addWhitelist("uuid-1", "Steve")
        assertEquals(1, pm.whiteList().size)
        assertEquals("Steve", pm.whiteList()[0].name)
        pm.addOp("uuid-1", "Steve", 4)
        assertEquals(4, pm.ops()[0].level)
        pm.ban("uuid-2", "Alex")
        assertEquals(1, pm.banned().size)
        pm.unban("uuid-2")
        assertEquals(0, pm.banned().size)
        Platform.deleteRecursively(dir)
    }
}
