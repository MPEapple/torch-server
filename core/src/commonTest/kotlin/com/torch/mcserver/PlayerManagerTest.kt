package com.torch.mcserver

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * 离线 UUID 推导：盗版服的白名单/OP/封禁都靠它，算错了玩家进不来。
 * 参考值来自标准算法 md5("OfflinePlayer:名字") + UUID v3 版本位。
 */
class PlayerManagerTest {

    private val root = "${Platform.dataRoot}/test-players-${Platform.now()}"
    private val instanceDir = "$root/instance"

    @BeforeTest
    fun setUp() {
        Platform.mkdirs(instanceDir)
    }

    @AfterTest
    fun tearDown() {
        Platform.deleteRecursively(root)
    }

    private fun manager() = PlayerManager(instanceDir)

    @Test
    fun 离线UUID与标准算法一致() {
        assertEquals("b50ad385-829d-3141-a216-7e7d7539ba7f", manager().offlineUuid("Notch"))
        assertEquals("5627dd98-e6be-3c21-b8a8-e92344183641", manager().offlineUuid("Steve"))
        // 中文名同样要能算（md5 走 UTF-8）
        assertEquals("e1fa999f-d9e9-3419-bc01-2f51157a00e5", manager().offlineUuid("小明"))
    }

    @Test
    fun 离线UUID带版本3标记且长度正确() {
        val uuid = manager().offlineUuid("Torch")
        assertEquals(36, uuid.length)
        assertEquals('3', uuid[14], "第 3 段首位应为版本号 3：$uuid")
        assertTrue(uuid[19] in listOf('8', '9', 'a', 'b'), "variant 位应落在 8-b：$uuid")
    }

    @Test
    fun 空名字拒绝() {
        assertFailsWith<ServerException> { manager().offlineUuid("  ") }
    }

    @Test
    fun 白名单和封禁走同一份文件语义() {
        val pm = manager()
        val uuid = pm.offlineUuid("Steve")
        pm.addWhitelist(uuid, "Steve")
        pm.ban(uuid, "Steve")

        assertEquals(1, pm.whiteList().size)
        assertEquals(1, pm.banned().size)

        pm.unban(uuid)
        assertTrue(pm.banned().isEmpty())
        assertEquals(1, pm.whiteList().size, "解封不该把白名单一起清掉")
    }
}
