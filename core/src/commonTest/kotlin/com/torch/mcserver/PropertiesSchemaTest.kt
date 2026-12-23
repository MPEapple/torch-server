package com.torch.mcserver

import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * server.properties 全量规格与写入：默认值自检、类型校验、未知键保留、恢复默认。
 * 目录建在 dataRoot 下的 test- 前缀里，跑完删干净，不碰真实实例。
 */
class PropertiesSchemaTest {

    private var dir = ""

    @BeforeTest
    fun setUp() {
        dir = "${Platform.dataRoot}/test-props-${Platform.now()}-${Random.nextLong().toULong()}"
        Platform.mkdirs(dir)
    }

    @AfterTest
    fun tearDown() {
        Platform.deleteRecursively(dir)
    }

    private fun props() = ServerProperties(dir)

    @Test
    fun schemaCoversCoreKeysWithoutDuplicates() {
        val keys = PropertiesSchema.specs.map { it.key }
        assertEquals(keys.size, keys.distinct().size, "schema 里有重复键")
        // 官方服务端最常改的一批，必须都在
        listOf(
            "motd", "server-port", "max-players", "online-mode", "white-list", "difficulty",
            "gamemode", "pvp", "allow-flight", "allow-nether", "level-name", "level-seed",
            "view-distance", "simulation-distance", "spawn-protection", "enable-rcon",
            "rcon.port", "enable-query", "max-tick-time", "network-compression-threshold",
            "enforce-secure-profile", "op-permission-level", "hide-online-players",
        ).forEach { assertTrue(PropertiesSchema.find(it) != null, "缺少配置项 $it") }
    }

    @Test
    fun everyDefaultPassesItsOwnValidation() {
        PropertiesSchema.specs.forEach { spec ->
            // 空默认值的文本项表示"服务端自己决定"，不参与校验
            if (spec.default.isEmpty()) return@forEach
            val checked = PropertiesSchema.validate(spec, spec.default)
            assertEquals(spec.default, checked, "${spec.key} 的默认值通不过自己的校验")
        }
    }

    @Test
    fun boolAcceptsOnlyTrueFalse() {
        val spec = PropertiesSchema.find("online-mode")!!
        assertEquals("true", PropertiesSchema.validate(spec, "TRUE"))
        assertEquals("false", PropertiesSchema.validate(spec, " false "))
        assertFailsWith<ServerException> { PropertiesSchema.validate(spec, "yes") }
    }

    @Test
    fun intRespectsRange() {
        val spec = PropertiesSchema.find("view-distance")!!
        assertEquals("12", PropertiesSchema.validate(spec, "12"))
        assertFailsWith<ServerException> { PropertiesSchema.validate(spec, "1") }
        assertFailsWith<ServerException> { PropertiesSchema.validate(spec, "99") }
        assertFailsWith<ServerException> { PropertiesSchema.validate(spec, "十") }
    }

    @Test
    fun enumRejectsUnknownOption() {
        val spec = PropertiesSchema.find("difficulty")!!
        assertEquals("hard", PropertiesSchema.validate(spec, "hard"))
        assertFailsWith<ServerException> { PropertiesSchema.validate(spec, "nightmare") }
    }

    @Test
    fun writeAnyKeepsUnknownKeysAndValidatesKnownOnes() {
        val p = props()
        Platform.writeText(
            "${dir}/server.properties",
            "# 手写注释\nmotd=旧标语\ncustom-from-future-key=abc\n",
        )
        p.writeAny(mapOf("motd" to "火把服", "custom-from-future-key" to "xyz"))

        val all = p.readAll()
        assertEquals("火把服", all["motd"])
        assertEquals("xyz", all["custom-from-future-key"], "schema 外的键也要能改")
    }

    @Test
    fun writeAnyRejectsBadKeyAndBadValue() {
        val p = props()
        assertFailsWith<ServerException> { p.writeAny(mapOf("bad=key" to "1")) }
        assertFailsWith<ServerException> { p.writeAny(mapOf("view-distance" to "999")) }
        // 整批拒绝：前面那条不合法，后面这条也不该落盘
        assertTrue(p.readAll()["motd"] == null)
    }

    @Test
    fun writeCheckedRefusesUnknownKey() {
        val p = props()
        assertFailsWith<ServerException> { p.writeChecked(mapOf("not-a-real-key" to "1")) }
    }

    @Test
    fun resetToDefaultRestoresValueAndDropsEmptyOne() {
        val p = props()
        p.writeAny(mapOf("max-players" to "50", "level-seed" to "12345"))
        p.resetToDefault("max-players")
        assertEquals("20", p.readAll()["max-players"])

        // level-seed 默认是空字符串，恢复默认等于删掉这行，交给服务端随机
        p.resetToDefault("level-seed")
        assertTrue(!p.readAll().containsKey("level-seed"))
    }

    @Test
    fun searchMatchesKeyLabelAndHint() {
        assertEquals(1, PropertiesSchema.search("rcon.password").count { it.key == "rcon.password" })
        assertTrue(PropertiesSchema.search("端口").any { it.key == "server-port" })
        assertTrue(PropertiesSchema.search("1.21.2").any { it.key == "pause-when-empty-seconds" })
        assertEquals(PropertiesSchema.specs.size, PropertiesSchema.search("  ").size)
    }

    @Test
    fun legacyValuesWriteStillWorks() {
        val p = props()
        p.write(ServerProperties.Values(motd = "老接口", port = 25566, pvp = false))
        val all = p.readAll()
        assertEquals("老接口", all["motd"])
        assertEquals("25566", all["server-port"])
        assertEquals("false", all["pvp"])
    }
}
