package com.torch.mcserver

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 玩家管理：白名单、OP、封禁。直接操作服务端原生 JSON 文件。 */
class PlayerManager(private val instanceDir: String) {
    private val whiteListPath get() = "$instanceDir/whitelist.json"
    private val opsPath get() = "$instanceDir/ops.json"
    private val bannedPath get() = "$instanceDir/banned-players.json"

    @Serializable
    data class Player(
        val uuid: String,
        val name: String,
        val level: Int? = null,
    )

    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

    private fun readList(path: String): MutableList<Player> {
        if (!Platform.exists(path)) return mutableListOf()
        return try {
            json.decodeFromString<List<Player>>(Platform.readText(path)).toMutableList()
        } catch (e: Exception) {
            throw ServerException(ErrorCode.IO_ERROR, "读取玩家列表失败: ${e.message}", e)
        }
    }

    private fun writeList(path: String, list: List<Player>) {
        try {
            Platform.writeText(path, json.encodeToString(list))
        } catch (e: Exception) {
            throw ServerException(ErrorCode.IO_ERROR, "写入玩家列表失败: ${e.message}", e)
        }
    }

    fun whiteList(): List<Player> = readList(whiteListPath)
    fun ops(): List<Player> = readList(opsPath)
    fun banned(): List<Player> = readList(bannedPath)

    fun addWhitelist(uuid: String, name: String) {
        val list = readList(whiteListPath)
        if (list.none { it.uuid == uuid }) { list.add(Player(uuid, name)); writeList(whiteListPath, list) }
    }

    fun removeWhitelist(uuid: String) {
        writeList(whiteListPath, readList(whiteListPath).filterNot { it.uuid == uuid })
    }

    fun addOp(uuid: String, name: String, level: Int = 4) {
        val list = readList(opsPath)
        val existing = list.firstOrNull { it.uuid == uuid }
        if (existing == null) list.add(Player(uuid, name, level))
        else list[list.indexOf(existing)] = existing.copy(level = level)
        writeList(opsPath, list)
    }

    fun removeOp(uuid: String) {
        writeList(opsPath, readList(opsPath).filterNot { it.uuid == uuid })
    }

    /**
     * 按名字推导离线模式 UUID：md5("OfflinePlayer:名字")，再按 UUID v3 规则置版本位。
     * 盗版服的白名单/OP/封禁都用这个值，手机上不用再让用户自己去查 UUID。
     */
    fun offlineUuid(name: String): String {
        if (name.isBlank()) throw ServerException(ErrorCode.INVALID_ARGUMENT, "玩家名不能为空")
        val hex = Platform.md5Hex("OfflinePlayer:$name").toCharArray()
        if (hex.size != 32) throw ServerException(ErrorCode.IO_ERROR, "md5 结果长度异常: ${hex.size}")
        hex[12] = '3'
        hex[16] = ((hex[16].digitToInt(16) and 0x3) or 0x8).toString(16)[0]
        val text = String(hex)
        return "${text.substring(0, 8)}-${text.substring(8, 12)}-${text.substring(12, 16)}-" +
            "${text.substring(16, 20)}-${text.substring(20, 32)}"
    }

    fun ban(uuid: String, name: String) {
        val list = readList(bannedPath)
        if (list.none { it.uuid == uuid }) { list.add(Player(uuid, name)); writeList(bannedPath, list) }
    }

    fun unban(uuid: String) {
        writeList(bannedPath, readList(bannedPath).filterNot { it.uuid == uuid })
    }

    companion object {
        private val ONLINE = Regex("""There are (\d+) of a max of (\d+) players online:?\s*(.*)""")

        /**
         * 解析服务端 `list` 指令的回显，例如：
         *   There are 2 of a max of 20 players online: Steve, Alex
         * 不是这种格式就返回 null（还在等回显），匹配但没有玩家则返回空表。
         */
        fun parseOnlineList(line: String): List<String>? {
            val clean = line.substringAfter("]: ", line).trim()
            val m = ONLINE.find(clean) ?: return null
            val names = m.groupValues[3].trim()
            if (names.isEmpty()) return emptyList()
            return names.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        }
    }
}