package com.torch.mcserver

/**
 * server.properties 的可视化配置封装。
 * 只暴露常用关键项，其余未知项原样保留（读时解析，写时合并），避免破坏用户手工配置。
 */
class ServerProperties(private val instanceDir: String) {
    private val path: String get() = "$instanceDir/server.properties"

    /** 关键配置项；null 表示由服务端保持默认。 */
    data class Values(
        val motd: String? = null,
        val port: Int? = null,
        val maxPlayers: Int? = null,
        val onlineMode: Boolean? = null,
        val allowFlight: Boolean? = null,
        val difficulty: String? = null,
        val gameMode: String? = null,
        val spawnProtection: Int? = null,
        val viewDistance: Int? = null,
        val simulationDistance: Int? = null,
        val pvp: Boolean? = null,
        val whiteList: Boolean? = null,
        val spawnAnimals: Boolean? = null,
        val spawnMonsters: Boolean? = null,
        val levelType: String? = null,
    )

    /** 读取全部键值对（保留原始行顺序被打破，但语义完整）。 */
    fun readAll(): Map<String, String> {
        if (!Platform.exists(path)) return emptyMap()
        return Platform.readText(path).lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull { line ->
                val idx = line.indexOf('=')
                if (idx <= 0) null else line.substring(0, idx).trim() to line.substring(idx + 1).trim()
            }
            .toMap()
    }

    /**
     * 按 schema 批量写入：整批先校验，任何一项不合法就整体拒绝，不会写一半。
     * 不在 schema 里的既有键原样保留。
     */
    fun writeChecked(changes: Map<String, String>) {
        val checked = PropertiesSchema.validateAll(changes)
        if (checked.isEmpty()) return
        writeRaw(checked)
    }

    /**
     * 宽松写入：schema 里有的键按类型校验，schema 里没有的键原样落盘。
     * 用于「原始编辑」——新版本服务端可能多出我们不认识的键，得让用户照样能改。
     */
    fun writeAny(changes: Map<String, String>) {
        val checked = linkedMapOf<String, String>()
        changes.forEach { (key, raw) ->
            if (key.isBlank() || key.contains('=')) {
                throw ServerException(ErrorCode.INVALID_ARGUMENT, "键名不合法：$key")
            }
            val spec = PropertiesSchema.find(key)
            checked[key] = if (spec != null) PropertiesSchema.validate(spec, raw) else raw.trim()
        }
        if (checked.isEmpty()) return
        writeRaw(checked)
    }

    /** 删掉某个键，让服务端按自己的默认值来。 */
    fun deleteKey(key: String) = removeKey(key)

    /** 恢复某个键到官方默认值；默认值为空时按“删掉这行”处理。 */
    fun resetToDefault(key: String) {
        val spec = PropertiesSchema.find(key)
            ?: throw ServerException(ErrorCode.INVALID_ARGUMENT, "未知配置项：$key")
        if (spec.default.isEmpty()) removeKey(key) else writeChecked(mapOf(key to spec.default))
    }

    private fun removeKey(key: String) {
        val map = readAll().toMutableMap()
        map.remove(key)
        writeMap(map)
    }

    private fun writeRaw(changes: Map<String, String>) {
        val map = readAll().toMutableMap()
        map.putAll(changes)
        writeMap(map)
    }

    private fun writeMap(map: Map<String, String>) {
        val text = buildString {
            append("# Minecraft server properties - managed by Torch Server\n")
            append("#${Platform.now()}\n")
            map.forEach { (k, v) -> append(k).append('=').append(v).append('\n') }
        }
        try {
            Platform.writeText(path, text)
        } catch (e: Exception) {
            throw ServerException(ErrorCode.IO_ERROR, "写入 server.properties 失败: ${e.message}", e)
        }
    }

    /** 写入关键项，合并保留未管理的项。 */
    fun write(values: Values) {
        val map = readAll().toMutableMap()
        values.motd?.let { map["motd"] = it }
        values.port?.let { map["server-port"] = it.toString() }
        values.maxPlayers?.let { map["max-players"] = it.toString() }
        values.onlineMode?.let { map["online-mode"] = if (it) "true" else "false" }
        values.allowFlight?.let { map["allow-flight"] = if (it) "true" else "false" }
        values.difficulty?.let { map["difficulty"] = it }
        values.gameMode?.let { map["gamemode"] = it }
        values.spawnProtection?.let { map["spawn-protection"] = it.toString() }
        values.viewDistance?.let { map["view-distance"] = it.toString() }
        values.simulationDistance?.let { map["simulation-distance"] = it.toString() }
        values.pvp?.let { map["pvp"] = if (it) "true" else "false" }
        values.whiteList?.let { map["white-list"] = if (it) "true" else "false" }
        values.spawnAnimals?.let { map["spawn-animals"] = if (it) "true" else "false" }
        values.spawnMonsters?.let { map["spawn-monsters"] = if (it) "true" else "false" }
        values.levelType?.let { map["level-type"] = it }
        val text = buildString {
            append("# Minecraft server properties - managed by Torch Server\n")
            append("#${Platform.now()}\n")
            map.forEach { (k, v) -> append(k).append('=').append(v).append('\n') }
        }
        try {
            Platform.writeText(path, text)
        } catch (e: Exception) {
            throw ServerException(ErrorCode.IO_ERROR, "写入 server.properties 失败: ${e.message}", e)
        }
    }

    /** eula.txt：必须由用户在 UI 明确同意 EULA 后调用，绝不自动同意。 */
    fun acceptEula() {
        try {
            Platform.writeText("$instanceDir/eula.txt", "# 用户已阅读并同意 Mojang EULA\neula=true\n")
        } catch (e: Exception) {
            throw ServerException(ErrorCode.IO_ERROR, "写入 eula.txt 失败: ${e.message}", e)
        }
    }

    fun eulaAccepted(): Boolean {
        if (!Platform.exists("$instanceDir/eula.txt")) return false
        return Platform.readText("$instanceDir/eula.txt")
            .lineSequence()
            .any { it.trim().equals("eula=true", ignoreCase = true) }
    }
}
