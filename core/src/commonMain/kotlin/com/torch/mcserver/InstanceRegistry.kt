package com.torch.mcserver

import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 实例注册表：所有 MC 服务器实例的顶层管理。
 * 配置的增删改持久化到 dataRoot/instances.json；实例运行时不持久化。
 */
class InstanceRegistry(
    private val scope: CoroutineScope,
    /** 存储根目录。默认真实 dataRoot；测试可注入临时目录，避免读到别人留下的实例。 */
    private val root: String = Platform.dataRoot,
    private val json: Json = Json { prettyPrint = true; ignoreUnknownKeys = true },
) {
    private val configPath: String get() = "$root/instances.json"
    private val instancesDir: String get() = "$root/instances"

    private val _configs = MutableStateFlow<List<InstanceConfig>>(emptyList())
    val configs: StateFlow<List<InstanceConfig>> = _configs.asStateFlow()

    private val instances = linkedMapOf<String, ServerInstance>()

    init {
        Platform.mkdirs(root)
        Platform.mkdirs(instancesDir)
        load()
    }

    /**
     * 恢复实例：以 instances.json 为准，同时扫描 instances/ 下每个子目录的 instance.json。
     *
     * 配置随实例目录走，是为了让存档目录被移动、或 instances.json 损坏/丢失时，
     * AAR 仍能"看目录认实例"，不丢已装的服务端。目录里的配置优先于索引。
     */
    private fun load() {
        val indexed = linkedMapOf<String, InstanceConfig>()
        if (Platform.exists(configPath)) {
            try {
                val text = Platform.readText(configPath)
                json.decodeFromString<List<InstanceConfig>>(text).forEach { indexed[it.id] = it }
            } catch (e: Exception) {
                throw ServerException(ErrorCode.IO_ERROR, "读取实例配置失败: ${e.message}", e)
            }
        }

        // 目录扫描：配置随实例目录走，是权威；目录里的配置覆盖索引里的旧值。
        val fromDisk = linkedMapOf<String, InstanceConfig>()
        if (Platform.exists(instancesDir)) {
            Platform.listChildren(instancesDir).forEach { child ->
                val cfgPath = "$instancesDir/$child/instance.json"
                if (!Platform.exists(cfgPath)) return@forEach
                try {
                    val cfg = json.decodeFromString<InstanceConfig>(Platform.readText(cfgPath))
                    fromDisk[cfg.id] = cfg
                } catch (e: Exception) {
                    throw ServerException(ErrorCode.IO_ERROR, "读取实例配置失败: $cfgPath: ${e.message}", e)
                }
            }
        }

        val merged = linkedMapOf<String, InstanceConfig>()
        merged.putAll(indexed)
        merged.putAll(fromDisk)

        _configs.value = merged.values.toList()
        // 只恢复配置不够：重启后实例句柄也要重建，否则 get() 会误报 NOT_FOUND。
        merged.values.forEach { instances[it.id] = ServerInstance(it, scope, root) }
        // 目录里有、索引里没有的实例回写一次，让 instances.json 跟上。
        if (fromDisk.keys.any { it !in indexed }) persist()
    }

    /**
     * 重新扫一遍 instances/ 目录，把新出现的实例接进来。
     * 用文件页传上服务端包、解压完回到列表点一下就能看见，等于「导入实例」。
     */
    fun rescan(): List<InstanceConfig> {
        if (!Platform.exists(instancesDir)) return emptyList()
        val found = mutableListOf<InstanceConfig>()
        Platform.listChildren(instancesDir).forEach { child ->
            val cfgPath = "$instancesDir/$child/instance.json"
            if (!Platform.exists(cfgPath)) return@forEach
            val cfg = runCatching {
                json.decodeFromString<InstanceConfig>(Platform.readText(cfgPath))
            }.getOrNull() ?: return@forEach
            if (_configs.value.any { it.id == cfg.id }) return@forEach
            // 端口被别的实例占了就往后挪，不因为一个包把整次扫描卡住
            var port = cfg.port
            while (_configs.value.any { it.port == port }) port++
            val fixed = cfg.copy(port = port)
            _configs.value = _configs.value + fixed
            instances[fixed.id] = ServerInstance(fixed, scope, root)
            found += fixed
        }
        if (found.isNotEmpty()) {
            found.forEach { persistInstance(it) }
            persist()
        }
        return found
    }

    private fun persist() {
        try {
            Platform.writeText(configPath, json.encodeToString(_configs.value))
        } catch (e: Exception) {
            throw ServerException(ErrorCode.IO_ERROR, "保存实例配置失败: ${e.message}", e)
        }
    }

    /** 把单个实例配置写进它自己的目录，供下次进入时"看目录认实例"。 */
    private fun persistInstance(config: InstanceConfig) {
        try {
            Platform.writeText("$instancesDir/${config.id}/instance.json", json.encodeToString(config))
        } catch (e: Exception) {
            throw ServerException(ErrorCode.IO_ERROR, "保存实例配置失败: ${e.message}", e)
        }
    }

    /** 端口冲突预检：两个实例抢同一个端口，第二个必然起不来，不如提前说清楚。 */
    private fun requirePortFree(config: InstanceConfig, excludeId: String? = null) {
        if (config.port <= 0) return
        val clash = _configs.value.firstOrNull { it.id != excludeId && it.port == config.port }
        if (clash != null) {
            throw ServerException(
                ErrorCode.INVALID_ARGUMENT,
                "端口 ${config.port} 已被 ${clash.name}（${clash.id}）占用",
            )
        }
    }

    fun create(config: InstanceConfig): ServerInstance {
        if (_configs.value.any { it.id == config.id }) {
            throw ServerException(ErrorCode.ALREADY_EXISTS, "实例已存在: ${config.id}")
        }
        requirePortFree(config)
        Platform.mkdirs("$instancesDir/${config.id}")
        persistInstance(config)
        _configs.value = _configs.value + config
        persist()
        val instance = ServerInstance(config, scope, root)
        instances[config.id] = instance
        return instance
    }

    /**
     * 复制一份实例：配置、server.properties、EULA 一致，端口自动挑下一个空闲的。
     * 存档、插件、日志不复制——那些动辄几个 G，手机上拷一份要命，需要就自己从文件页传。
     */
    fun duplicate(sourceId: String, newName: String? = null): ServerInstance {
        val src = get(sourceId)
        var port = src.config.port + 1
        while (_configs.value.any { it.port == port }) port++
        if (port > 65535) throw ServerException(ErrorCode.INVALID_ARGUMENT, "没有空闲端口可用了")

        val copy = src.config.copy(
            id = "inst-${Platform.now()}",
            name = newName?.trim()?.ifEmpty { null } ?: "${src.config.name} 副本",
            port = port,
            autoStart = false,
        )
        val created = create(copy)
        runCatching {
            val props = src.properties.readAll()
            if (props.isNotEmpty()) created.properties.writeAny(props)
            if (src.properties.eulaAccepted()) created.properties.acceptEula()
        }.onFailure {
            // 复制配置失败不该留下半成品实例，回滚掉再抛
            runCatching { remove(copy.id, deleteFiles = true) }
            throw ServerException(ErrorCode.IO_ERROR, "复制配置失败: ${it.message}", it)
        }
        return created
    }

    fun get(id: String): ServerInstance =
        instances[id] ?: throw ServerException(ErrorCode.NOT_FOUND, "实例不存在: $id")

    fun find(id: String): ServerInstance? = instances[id]

    fun remove(id: String, deleteFiles: Boolean = false) {
        val instance = instances[id]
            ?: throw ServerException(ErrorCode.NOT_FOUND, "实例不存在: $id")
        if (instance.state.value != InstanceState.STOPPED) {
            throw ServerException(ErrorCode.ILLEGAL_STATE, "实例运行中，无法删除: $id")
        }
        instance.kill()
        instances.remove(id)
        _configs.value = _configs.value.filterNot { it.id == id }
        persist()
        if (deleteFiles) {
            Platform.deleteRecursively("$root/instances/$id")
        }
    }

    fun update(config: InstanceConfig) {
        if (!_configs.value.any { it.id == config.id }) {
            throw ServerException(ErrorCode.NOT_FOUND, "实例不存在: ${config.id}")
        }
        requirePortFree(config, excludeId = config.id)
        _configs.value = _configs.value.map { if (it.id == config.id) config else it }
        persistInstance(config)
        persist()
    }

    fun all(): List<ServerInstance> = instances.values.toList()

    fun snapshots(): List<InstanceSnapshot> = instances.values.map { it.snapshot() }
}
