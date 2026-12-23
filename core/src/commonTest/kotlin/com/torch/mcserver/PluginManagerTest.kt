package com.torch.mcserver

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 插件管理的行为约束。用平台自己的 compressToZip 造真实 jar，测的是解析与改名逻辑本身，
 * 不依赖任何外部下载。
 */
class PluginManagerTest {

    private val root = "${Platform.dataRoot}/test-plugins-${Platform.now()}"
    private val instanceDir = "$root/instance"

    @BeforeTest
    fun setUp() {
        Platform.mkdirs(instanceDir)
    }

    @AfterTest
    fun tearDown() {
        Platform.deleteRecursively(root)
    }

    /** 造一个带描述文件的插件 jar，返回它的路径。 */
    private fun makeJar(fileName: String, descriptorName: String, yml: String): String {
        val stage = "$root/stage-$fileName"
        Platform.mkdirs(stage)
        Platform.writeText("$stage/$descriptorName", yml)
        val jar = "$root/$fileName"
        Platform.compressToZip(stage, jar)
        return jar
    }

    @Test
    fun `插件 jar 能读出名称版本作者`() {
        val jar = makeJar(
            "EssentialsX.jar", "plugin.yml",
            """
            name: EssentialsX
            version: 2.20.1
            main: com.earth2me.essentials.Essentials
            api-version: '1.20'
            description: 基础指令与家系统
            authors: [md-5, 另一人]
            """.trimIndent(),
        )
        val mgr = PluginManager(instanceDir)
        val info = mgr.install(jar)
        assertEquals("EssentialsX", info.name)
        assertEquals("2.20.1", info.version)
        assertEquals("com.earth2me.essentials.Essentials", info.main)
        assertEquals(listOf("md-5", "另一人"), info.authors)
        assertEquals("1.20", info.apiVersion)
        assertTrue(info.enabled)
    }

    @Test
    fun `块列表写法与单个 author 都能解析`() {
        val blockJar = makeJar(
            "Block.jar", "plugin.yml",
            """
            name: BlockAuthors
            version: 1.0
            main: a.B
            authors:
              - 甲
              - 乙
            """.trimIndent(),
        )
        val singleJar = makeJar(
            "Single.jar", "plugin.yml",
            """
            name: SingleAuthor
            version: 1.0
            main: a.C
            author: 丙
            """.trimIndent(),
        )
        val mgr = PluginManager(instanceDir)
        assertEquals(listOf("甲", "乙"), mgr.install(blockJar).authors)
        assertEquals(listOf("丙"), mgr.install(singleJar).authors)
    }

    @Test
    fun `paper-plugin_yml 优先于 plugin_yml`() {
        val stage = "$root/stage-paper"
        Platform.mkdirs(stage)
        Platform.writeText("$stage/plugin.yml", "name: Old\nversion: 0.1\nmain: a.Old")
        Platform.writeText("$stage/paper-plugin.yml", "name: New\nversion: 9.9\nmain: a.New")
        val jar = "$root/PaperOnly.jar"
        Platform.compressToZip(stage, jar)
        val info = PluginManager(instanceDir).install(jar)
        assertEquals("New", info.name)
        assertEquals("9.9", info.version)
    }

    @Test
    fun `禁用靠改扩展名且列表能区分状态`() {
        val jar = makeJar("LuckPerms.jar", "plugin.yml", "name: LuckPerms\nversion: 5.4\nmain: me.lucko.LuckPerms")
        val mgr = PluginManager(instanceDir)
        mgr.install(jar)
        val disabled = mgr.setEnabled("LuckPerms.jar", false)
        assertTrue(!disabled.enabled)
        assertEquals("LuckPerms.jar.disabled", disabled.fileName)
        assertEquals("5.4", disabled.version)
        // 再启用回来，文件名复原
        val enabled = mgr.setEnabled("LuckPerms.jar.disabled", true)
        assertTrue(enabled.enabled)
        assertEquals("LuckPerms.jar", enabled.fileName)
    }

    @Test
    fun `删除插件后列表为空`() {
        val jar = makeJar("WorldEdit.jar", "plugin.yml", "name: WorldEdit\nversion: 7.3\nmain: com.sk89q.WorldEdit")
        val mgr = PluginManager(instanceDir)
        mgr.install(jar)
        assertTrue(mgr.remove("WorldEdit.jar"))
        assertEquals(0, mgr.list().size)
        // 已删除再删返回 false，不抛异常
        assertTrue(!mgr.remove("WorldEdit.jar"))
    }

    @Test
    fun `非插件包与非法扩展名被拒绝`() {
        val junk = "$root/not-a-plugin.zip"
        val stage = "$root/stage-junk"
        Platform.mkdirs(stage)
        Platform.writeText("$stage/readme.txt", "hello")
        Platform.compressToZip(stage, junk)
        val mgr = PluginManager(instanceDir)
        assertFailsWith<IllegalArgumentException> { mgr.install(junk) }
        val noNameJar = makeJar("NoName.jar", "plugin.yml", "version: 1.0\nmain: a.N")
        assertFailsWith<IllegalArgumentException> { mgr.install(noNameJar) }
    }

    @Test
    fun `启用后排在最前并按名称排序`() {
        val mgr = PluginManager(instanceDir)
        mgr.install(makeJar("b.jar", "plugin.yml", "name: Bravo\nversion: 1\nmain: a.B"))
        mgr.install(makeJar("a.jar", "plugin.yml", "name: Alpha\nversion: 1\nmain: a.A"))
        mgr.setEnabled("b.jar", false)
        val list = mgr.list()
        assertEquals(listOf("Alpha", "Bravo"), list.map { it.name })
        assertEquals(listOf(true, false), list.map { it.enabled })
    }

    @Test
    fun `读不到的描述文件会带错误信息返回而不是崩`() {
        val stage = "$root/stage-broken"
        Platform.mkdirs(stage)
        Platform.writeText("$stage/plugin.yml", "  # 只有注释\n")
        val jar = "$root/Broken.jar"
        Platform.compressToZip(stage, jar)
        Platform.mkdirs("$instanceDir/plugins")
        Platform.copy(jar, "$instanceDir/plugins/Broken.jar")
        val info = PluginManager(instanceDir).list().single()
        assertNotNull(info.loadError)
    }
}
