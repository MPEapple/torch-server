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
