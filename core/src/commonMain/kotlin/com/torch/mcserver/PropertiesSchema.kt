package com.torch.mcserver

/**
 * server.properties 全量规格。
 *
 * 为什么要有这张表：手写十几个 Field 只够演示，真开服迟早要改 `max-tick-time`、
 * `entity-broadcast-range-percentage`、`enable-rcon` 这些。这里把官方服务端认的键
 * 按「基础 / 世界 / 玩家 / 性能 / 网络 / 安全 / 高级」分类整理出来，UI 直接按表渲染，
 * 新增版本改这一处即可。
 *
 * 只做规格与校验，不替用户写死值：没在表里的键读到就保留、写回也不动。
 */
object PropertiesSchema {

    enum class Type { BOOL, INT, TEXT, ENUM, SEED }

    enum class Group(val label: String) {
        BASIC("基础"),
        WORLD("世界"),
        PLAYER("玩家"),
        PERF("性能"),
        NETWORK("网络"),
        SECURITY("安全"),
        ADVANCED("高级"),
    }

    data class Spec(
        val key: String,
        val label: String,
        val type: Type,
        val group: Group,
        val default: String,
        val range: IntRange? = null,
        val options: List<String> = emptyList(),
        val hint: String = "",
    )

    /** 稳定顺序即 UI 顺序，按分组装。 */
    val specs: List<Spec> = listOf(
        // ── 基础 ──
        Spec("motd", "服务器标语", Type.TEXT, Group.BASIC, "A Minecraft Server", hint = "玩家列表里看到的一行字"),
        Spec("server-port", "端口", Type.INT, Group.BASIC, "25565", 1..65535, hint = "1024 以下需要系统权限，手机上通常绑不上"),
        Spec("server-ip", "绑定地址", Type.TEXT, Group.BASIC, "", hint = "留空监听所有网卡"),
        Spec("max-players", "最大人数", Type.INT, Group.BASIC, "20", 1..10000),
        Spec("online-mode", "正版验证", Type.BOOL, Group.BASIC, "true", hint = "盗版服要关掉"),
        Spec("white-list", "白名单", Type.BOOL, Group.BASIC, "false"),
        Spec("enforce-whitelist", "强制白名单", Type.BOOL, Group.BASIC, "false"),
        Spec("gamemode", "默认游戏模式", Type.ENUM, Group.BASIC, "survival",
            options = listOf("survival", "creative", "adventure", "spectator")),
        Spec("force-gamemode", "强制游戏模式", Type.BOOL, Group.BASIC, "false"),
        Spec("difficulty", "难度", Type.ENUM, Group.BASIC, "easy",
            options = listOf("peaceful", "easy", "normal", "hard")),
        Spec("hardcore", "极限模式", Type.BOOL, Group.BASIC, "false"),
        Spec("pvp", "PVP", Type.BOOL, Group.BASIC, "true"),
        Spec("allow-flight", "允许飞行", Type.BOOL, Group.BASIC, "false", hint = "装飞行类插件要开"),
        Spec("allow-nether", "允许下界", Type.BOOL, Group.BASIC, "true"),
        Spec("enable-command-block", "命令方块", Type.BOOL, Group.BASIC, "false"),
        Spec("hide-online-players", "隐藏在线玩家", Type.BOOL, Group.BASIC, "false"),
        Spec("enable-status", "允许查询状态", Type.BOOL, Group.BASIC, "true"),

        // ── 世界 ──
        Spec("level-name", "存档目录名", Type.TEXT, Group.WORLD, "world"),
        Spec("level-seed", "世界种子", Type.SEED, Group.WORLD, ""),
        Spec("level-type", "世界类型", Type.ENUM, Group.WORLD, "minecraft:normal",
            options = listOf("minecraft:normal", "minecraft:flat", "minecraft:large_biomes",
                "minecraft:amplified", "minecraft:single_biome_surface")),
        Spec("generate-structures", "生成结构", Type.BOOL, Group.WORLD, "true"),
        Spec("generator-settings", "超平坦生成器参数", Type.TEXT, Group.WORLD, "{}"),
        Spec("spawn-protection", "出生点保护半径", Type.INT, Group.WORLD, "16", 0..1000),
        Spec("view-distance", "视距", Type.INT, Group.WORLD, "10", 2..32),
        Spec("simulation-distance", "模拟距离", Type.INT, Group.WORLD, "10", 2..32),
        Spec("max-world-size", "世界边界半径", Type.INT, Group.WORLD, "29999984", 1..29999984),
        Spec("initial-enabled-packs", "默认启用数据包", Type.TEXT, Group.WORLD, "vanilla"),
        Spec("initial-disabled-packs", "默认禁用数据包", Type.TEXT, Group.WORLD, ""),

        // ── 玩家 ──
        Spec("spawn-animals", "生成动物", Type.BOOL, Group.PLAYER, "true"),
        Spec("spawn-monsters", "生成怪物", Type.BOOL, Group.PLAYER, "true"),
        Spec("spawn-npcs", "生成村民", Type.BOOL, Group.PLAYER, "true"),
        Spec("player-idle-timeout", "挂机踢出分钟", Type.INT, Group.PLAYER, "0", 0..525600),
        Spec("op-permission-level", "OP 权限等级", Type.INT, Group.PLAYER, "4", 1..4),
        Spec("function-permission-level", "函数权限等级", Type.INT, Group.PLAYER, "2", 1..4),
        Spec("resource-pack", "资源包地址", Type.TEXT, Group.PLAYER, ""),
        Spec("resource-pack-prompt", "资源包提示", Type.TEXT, Group.PLAYER, ""),
        Spec("resource-pack-sha1", "资源包 sha1", Type.TEXT, Group.PLAYER, ""),
        Spec("require-resource-pack", "强制资源包", Type.BOOL, Group.PLAYER, "false"),
        Spec("log-ips", "日志记录 IP", Type.BOOL, Group.PLAYER, "true"),

        // ── 性能 ──
        Spec("max-tick-time", "单 tick 超时毫秒", Type.INT, Group.PERF, "60000", -1..600000,
            hint = "-1 表示不因卡顿退出"),
        Spec("entity-broadcast-range-percentage", "实体广播范围 %", Type.INT, Group.PERF, "100", 10..1000),
        Spec("network-compression-threshold", "网络压缩阈值", Type.INT, Group.PERF, "256", -1..65535,
            hint = "-1 关闭压缩"),
        Spec("rate-limit", "每秒包上限", Type.INT, Group.PERF, "0", 0..10000),
        Spec("sync-chunk-writes", "同步写区块", Type.BOOL, Group.PERF, "false"),
        Spec("use-native-transport", "原生网络传输", Type.BOOL, Group.PERF, "true"),
        Spec("max-chained-neighbor-updates", "链式方块更新上限", Type.INT, Group.PERF, "1000000", -1..100000000),
        Spec("pause-when-empty-seconds", "空服暂停秒数", Type.INT, Group.PERF, "60", 0..86400,
            hint = "1.21.2+，0 表示不暂停"),
        Spec("region-file-compression", "区块压缩算法", Type.ENUM, Group.PERF, "deflate",
            options = listOf("deflate", "lz4", "none")),

        // ── 网络 ──
        Spec("enable-query", "开启 Query", Type.BOOL, Group.NETWORK, "false"),
        Spec("query.port", "Query 端口", Type.INT, Group.NETWORK, "25565", 1..65535),
        Spec("enable-rcon", "开启 RCON", Type.BOOL, Group.NETWORK, "false"),
        Spec("rcon.port", "RCON 端口", Type.INT, Group.NETWORK, "25575", 1..65535),
        Spec("rcon.password", "RCON 密码", Type.TEXT, Group.NETWORK, ""),
        Spec("broadcast-rcon-to-ops", "RCON 广播给 OP", Type.BOOL, Group.NETWORK, "true"),
        Spec("accepts-transfers", "接受跨服转移", Type.BOOL, Group.NETWORK, "false",
            hint = "1.20.5+"),

        // ── 安全 ──
        Spec("enforce-secure-profile", "强制安全档案签名", Type.BOOL, Group.SECURITY, "true",
            hint = "盗版服常关"),
        Spec("prevent-proxy-connections", "阻挡代理连接", Type.BOOL, Group.SECURITY, "false"),
        Spec("broadcast-console-to-ops", "控制台广播给 OP", Type.BOOL, Group.SECURITY, "true"),
        Spec("text-filtering-config", "文本过滤配置", Type.TEXT, Group.SECURITY, ""),

        // ── 高级 ──
        Spec("enable-jmx-monitoring", "JMX 监控", Type.BOOL, Group.ADVANCED, "false"),
        Spec("bug-report-link", "崩溃报告链接", Type.TEXT, Group.ADVANCED, ""),
    )

    private val byKey: Map<String, Spec> = specs.associateBy { it.key }

    fun find(key: String): Spec? = byKey[key]

    fun inGroup(group: Group): List<Spec> = specs.filter { it.group == group }

    /**
     * 按名字模糊搜（键名、中文名、提示都匹配），不区分大小写。
     * 手机屏幕上几十项，没搜索就是折磨。
     */
    fun search(keyword: String): List<Spec> {
        val q = keyword.trim()
        if (q.isEmpty()) return specs
        return specs.filter {
            it.key.contains(q, true) || it.label.contains(q, true) || it.hint.contains(q, true)
        }
    }

    /** 校验单个值；不合法抛 INVALID_ARGUMENT，合法返回要写盘的字符串。 */
    fun validate(spec: Spec, raw: String): String {
        val value = raw.trim()
        return when (spec.type) {
            Type.BOOL -> when (value.lowercase()) {
                "true", "false" -> value.lowercase()
                else -> throw ServerException(ErrorCode.INVALID_ARGUMENT, "${spec.label} 只能是 true/false：$raw")
            }
            Type.INT -> {
                val n = value.toIntOrNull()
                    ?: throw ServerException(ErrorCode.INVALID_ARGUMENT, "${spec.label} 必须是整数：$raw")
                val range = spec.range
                if (range != null && n !in range) {
                    throw ServerException(
                        ErrorCode.INVALID_ARGUMENT,
                        "${spec.label} 超出范围 ${range.first}~${range.last}：$n",
                    )
                }
                n.toString()
            }
            Type.ENUM -> {
                if (value !in spec.options) {
                    throw ServerException(
                        ErrorCode.INVALID_ARGUMENT,
                        "${spec.label} 只能取 ${spec.options.joinToString("/")}：$raw",
                    )
                }
                value
            }
            Type.SEED, Type.TEXT -> value
        }
    }

    /** 一批改动整体校验，任何一条不合法就整体拒绝，避免写一半。 */
    fun validateAll(changes: Map<String, String>): Map<String, String> {
        val checked = linkedMapOf<String, String>()
        changes.forEach { (key, raw) ->
            val spec = byKey[key] ?: throw ServerException(ErrorCode.INVALID_ARGUMENT, "未知配置项：$key")
            checked[key] = validate(spec, raw)
        }
        return checked
    }
}
