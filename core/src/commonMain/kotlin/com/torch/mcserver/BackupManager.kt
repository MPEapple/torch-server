package com.torch.mcserver

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 备份管理：对实例目录打包成 zip（保留 world / 配置 / 插件），记录元信息。 */
class BackupManager(
    private val registry: InstanceRegistry,
    /** 备份根目录。默认 dataRoot/backups；测试与多环境可注入独立目录。 */
    private val backupRoot: String = "${Platform.dataRoot}/backups",
) {

    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }
    private val metaPath get() = "$backupRoot/index.json"
    private val policyPath get() = "$backupRoot/policy.json"

    /** 备份保留策略：每个实例最多留几份；超出时自动删最旧的。 */
    @Serializable
    data class Policy(
        val keepPerInstance: Int = 10,
        val autoPrune: Boolean = true,
    )

    fun policy(): Policy {
        if (!Platform.exists(policyPath)) return Policy()
        return try {
            json.decodeFromString<Policy>(Platform.readText(policyPath))
        } catch (e: Exception) {
            throw ServerException(ErrorCode.IO_ERROR, "读取备份策略失败: ${e.message}", e)
        }
    }

    fun savePolicy(policy: Policy) {
        if (policy.keepPerInstance < 1) {
            throw ServerException(ErrorCode.INVALID_ARGUMENT, "保留份数必须 >= 1")
        }
        Platform.mkdirs(backupRoot)
        Platform.writeText(policyPath, json.encodeToString(policy))
    }

    /**
     * 按策略清理某个实例的旧备份，保留最新 keepPerInstance 份。
     * 返回被删掉的记录，UI 可以直接告诉用户「顺手清了 N 份」。
     */
    fun prune(instanceId: String, policy: Policy = policy()): List<BackupRecord> {
        if (!policy.autoPrune) return emptyList()
        val mine = list(instanceId).sortedByDescending { it.createdAt }
        val stale = mine.drop(policy.keepPerInstance)
        stale.forEach { delete(it) }
        return stale
    }

    @Serializable
    data class BackupRecord(
        val id: String,
        val instanceId: String,
        val createdAt: Long,
        val sizeBytes: Long,
        val fileName: String,
    )

    /** 备份 zip 的绝对路径，导出到手机时要用。 */
    fun pathOf(record: BackupRecord): String = "$backupRoot/${record.fileName}"

    fun list(instanceId: String? = null): List<BackupRecord> {
        if (!Platform.exists(metaPath)) return emptyList()
        return try {
            val all = json.decodeFromString<List<BackupRecord>>(Platform.readText(metaPath))
            if (instanceId == null) all else all.filter { it.instanceId == instanceId }
        } catch (e: Exception) {
            throw ServerException(ErrorCode.IO_ERROR, "读取备份索引失败: ${e.message}", e)
        }
    }

    /** 创建备份。运行中的实例建议先 stop 再备份以保证一致性。 */
    fun create(instance: ServerInstance): BackupRecord {
        if (instance.state.value == InstanceState.RUNNING) {
            throw ServerException(ErrorCode.ILLEGAL_STATE, "请先停止实例再备份: ${instance.config.id}")
        }
        Platform.mkdirs(backupRoot)
        val id = "${instance.config.id}-${Platform.now()}"
        val fileName = "$id.zip"
        val dest = "$backupRoot/$fileName"
        try {
            Platform.compressToZip(instance.instanceDir, dest)
        } catch (e: Exception) {
            throw ServerException(ErrorCode.IO_ERROR, "备份失败: ${e.message}", e)
        }
        val record = BackupRecord(
            id = id,
            instanceId = instance.config.id,
            createdAt = Platform.now(),
            sizeBytes = Platform.fileSize(dest),
            fileName = fileName,
        )
        val all = list().toMutableList()
        all.add(record)
        try {
            Platform.writeText(metaPath, json.encodeToString(all))
        } catch (e: Exception) {
            throw ServerException(ErrorCode.IO_ERROR, "写入备份索引失败: ${e.message}", e)
        }
        // 新备份写完再按策略清旧的：先落盘后删除，中途失败也不会丢新备份。
        prune(instance.config.id)
        return record
    }

    /** 恢复到指定实例目录（会先清空目标目录）。 */
    fun restore(record: BackupRecord, targetInstance: ServerInstance) {
        if (targetInstance.state.value != InstanceState.STOPPED) {
            throw ServerException(ErrorCode.ILLEGAL_STATE, "恢复前实例必须停止")
        }
        val src = "$backupRoot/${record.fileName}"
        if (!Platform.exists(src)) throw ServerException(ErrorCode.NOT_FOUND, "备份文件不存在: $src")
        val target = targetInstance.instanceDir
        val staged = "${target}.restore-new"
        val old = "${target}.restore-old"
        // 先解压到临时目录：解压失败时原存档完全不动。
        Platform.deleteRecursively(staged)
        try {
            Platform.extractZip(src, staged)
        } catch (e: Exception) {
            Platform.deleteRecursively(staged)
            throw ServerException(ErrorCode.IO_ERROR, "恢复失败（备份解压出错，原存档未改动）: ${e.message}", e)
        }
        // 解压成功后再原子替换：原目录 -> old，临时 -> 正式。
        try {
            Platform.deleteRecursively(old)
            if (Platform.exists(target)) Platform.rename(target, old)
            Platform.rename(staged, target)
            Platform.deleteRecursively(old)
        } catch (e: Exception) {
            // 替换失败：尽力回滚到原目录。
            if (!Platform.exists(target) && Platform.exists(old)) {
                try { Platform.rename(old, target) } catch (_: Exception) {}
            }
            throw ServerException(ErrorCode.IO_ERROR, "恢复替换失败，已尝试回滚: ${e.message}", e)
        }
    }

    fun delete(record: BackupRecord) {
        Platform.delete("$backupRoot/${record.fileName}")
        val all = list().filterNot { it.id == record.id }
        Platform.writeText(metaPath, json.encodeToString(all))
    }
}
