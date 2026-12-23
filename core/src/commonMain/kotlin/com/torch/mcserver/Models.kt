package com.torch.mcserver

import kotlinx.serialization.Serializable

/** 服务端核心类型。 */
enum class CoreType(val id: String, val label: String) {
    VANILLA("vanilla", "原版"),
    PAPER("paper", "Paper"),
    SPIGOT("spigot", "Spigot"),
    FABRIC("fabric", "Fabric"),
    FORGE("forge", "Forge"),
    NEOFORGE("neoforge", "NeoForge"),
    BEDROCK("bedrock", "基岩版"),
    ;

    companion object {
        fun fromId(id: String): CoreType =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) }
                ?: throw ServerException(ErrorCode.INVALID_ARGUMENT, "未知的核心类型: $id")
    }
}

/** 实例运行状态。 */
enum class InstanceState {
    STOPPED, STARTING, RUNNING, STOPPING, CRASHED
}

/** 一个 MC 服务器实例的持久化配置。 */
@Serializable
data class InstanceConfig(
    val id: String,
    val name: String,
    val version: String,
    val coreType: CoreType,
    /** FastMirror 等源的实际核心名（如 Purpur / Folia），CoreType 装不下时用这个记录。 */
    val coreName: String = coreType.id,
    val maxMemoryMb: Int = 2048,
    val minMemoryMb: Int = 512,
    val port: Int = 25565,
    val extraJvmArgs: String = "",
    val extraServerArgs: String = "",
    val autoRestart: Boolean = true,
    val restartDelaySeconds: Int = 5,
    val autoStart: Boolean = false,
    val javaPath: String? = null,
)

/** 实例运行时快照。 */
@Serializable
data class InstanceSnapshot(
    val config: InstanceConfig,
    val state: InstanceState,
    val pid: Long? = null,
    val startedAt: Long? = null,
    val cpuPercent: Double = 0.0,
    val memoryMb: Long = 0,
    val tps: Double? = null,
    val onlinePlayers: Int = 0,
)

/** 批量操作的单实例结果：ok=false 时 error 一定有内容。 */
data class BatchResult(
    val id: String,
    val name: String,
    val ok: Boolean,
    val error: String? = null,
)

/** 控制台输出行。 */
@Serializable
data class ConsoleLine(
    val instanceId: String,
    val timestamp: Long,
    val level: LogLevel,
    val text: String,
)

enum class LogLevel { INFO, WARN, ERROR, DEBUG }

/** 定时任务动作。 */
@Serializable
data class ScheduledTask(
    val id: String,
    val instanceId: String,
    val cron: String,
    val action: TaskAction,
    val enabled: Boolean = true,
    /** 触发方式：定时，或实例启动/停止/崩溃时。老数据没有这一项，按定时处理。 */
    val trigger: TaskTrigger = TaskTrigger.CRON,
)

@Serializable
enum class TaskTrigger(val label: String) {
    CRON("定时"),
    ON_START("实例启动后"),
    ON_STOP("实例停止后"),
    ON_CRASH("实例崩溃后"),
}

/** 一次任务执行的结果，给界面上"执行记录"用。 */
@Serializable
data class TaskRun(
    val id: String,
    val taskId: String,
    val taskName: String,
    val instanceId: String,
    val at: Long,
    val ok: Boolean,
    val detail: String,
)

@Serializable
sealed interface TaskAction {
    @Serializable
    data object Restart : TaskAction

    @Serializable
    data object Stop : TaskAction

    @Serializable
    data object Backup : TaskAction

    @Serializable
    data class Command(val command: String) : TaskAction
}

/** 备份元信息。 */
@Serializable
data class BackupMeta(
    val id: String,
    val instanceId: String,
    val createdAt: Long,
    val sizeBytes: Long,
    val path: String,
)

/** FRP 隧道配置（通用进程托管，不内置任何第三方服务）。 */
@Serializable
data class FrpConfig(
    val enabled: Boolean = false,
    val serverAddr: String = "",
    val serverPort: Int = 7000,
    val token: String = "",
    val protocol: String = "tcp",
    val remotePort: Int = 25565,
    val localPort: Int = 25565,
    val customConfigPath: String? = null,
)

/** 领域异常：携带稳定的错误码，便于上层分类处理，绝不吞异常。 */
class ServerException(
    val code: ErrorCode,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

enum class ErrorCode {
    NOT_FOUND, ALREADY_EXISTS, INVALID_ARGUMENT,
    DOWNLOAD_FAILED, CHECKSUM_MISMATCH, PROCESS_START_FAILED,
    PROCESS_NOT_RUNNING, ILLEGAL_STATE, IO_ERROR, NETWORK_ERROR, UNSUPPORTED,
}

/**
 * 服务端核心 jar 的统一落盘名。下载、启动、校验都用它，
 * 避免各处各写字符串导致「下载文件名和启动查找名对不上」。
 */
fun coreJarName(instanceId: String): String = "$instanceId.jar"
