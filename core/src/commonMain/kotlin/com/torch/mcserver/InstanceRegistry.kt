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
    private val json: Json = Json { prettyPrint = true; ignoreUnknownKeys = true },
) {
    private val configPath: String get() = "${Platform.dataRoot}/instances.json"

    private val _configs = MutableStateFlow<List<InstanceConfig>>(emptyList())
    val configs: StateFlow<List<InstanceConfig>> = _configs.asStateFlow()

    private val instances = linkedMapOf<String, ServerInstance>()

    init {
        Platform.mkdirs(Platform.dataRoot)
        load()
    }

    private fun load() {
        if (!Platform.exists(configPath)) return
        try {
            val text = Platform.readText(configPath)
            _configs.value = json.decodeFromString<List<InstanceConfig>>(text)
        } catch (e: Exception) {
            throw ServerException(ErrorCode.IO_ERROR, "读取实例配置失败: ${e.message}", e)
        }
    }

    private fun persist() {
        try {
            Platform.writeText(configPath, json.encodeToString(_configs.value))
        } catch (e: Exception) {
            throw ServerException(ErrorCode.IO_ERROR, "保存实例配置失败: ${e.message}", e)
        }
    }

    fun create(config: InstanceConfig): ServerInstance {
        if (_configs.value.any { it.id == config.id }) {
            throw ServerException(ErrorCode.ALREADY_EXISTS, "实例已存在: ${config.id}")
        }
        Platform.mkdirs("${Platform.dataRoot}/instances/${config.id}")
        _configs.value = _configs.value + config
        persist()
        val instance = ServerInstance(config, scope)
        instances[config.id] = instance
        return instance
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
            Platform.deleteRecursively("${Platform.dataRoot}/instances/$id")
        }
    }

    fun update(config: InstanceConfig) {
        if (!_configs.value.any { it.id == config.id }) {
            throw ServerException(ErrorCode.NOT_FOUND, "实例不存在: ${config.id}")
        }
        _configs.value = _configs.value.map { if (it.id == config.id) config else it }
        persist()
    }

    fun all(): List<ServerInstance> = instances.values.toList()

    fun snapshots(): List<InstanceSnapshot> = instances.values.map { it.snapshot() }
}
