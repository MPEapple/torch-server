package com.torch.mcserver

import kotlinx.coroutines.flow.Flow

/**
 * 平台适配层：把文件系统、进程、时间等平台相关能力抽象出来。
 * commonMain 只依赖此接口，jvmMain / androidMain 各自提供 actual 实现。
 */
expect object Platform {
    /** 应用数据根目录（可读写）。 */
    val dataRoot: String

    /** 当前时间戳（毫秒）。 */
    fun now(): Long

    /** 阻塞当前线程指定毫秒（供同步等待进程退出）。 */
    fun sleep(ms: Long)

    /** 把时间戳按设备本地时区解析为日历字段（供 cron 匹配，用户按本地时间设定）。 */
    fun timeFields(epochMs: Long): TimeFields

    /** 创建目录（含父目录）。 */
    fun mkdirs(path: String)

    /** 文件是否存在。 */
    fun exists(path: String): Boolean

    /** 写文本（覆盖）。 */
    fun writeText(path: String, text: String)

    /** 文本 md5 十六进制小写。离线 UUID 推导用，不引入额外依赖。 */
    fun md5Hex(text: String): String

    /** 追加文本（不存在则创建，父目录自动建）。控制台落盘用，不能整文件重写。 */
    fun appendText(path: String, text: String)

    /** 读文本；不存在抛 IO 异常。 */
    fun readText(path: String): String

    /** 删除文件或空目录。 */
    fun delete(path: String): Boolean

    /** 递归删除目录。 */
    fun deleteRecursively(path: String): Boolean

    /** 列出直接子项名称。 */
    fun listChildren(path: String): List<String>

    /** 文件大小（字节）。 */
    fun fileSize(path: String): Long

    /** 计算文件 SHA-1（小写十六进制）。 */
    fun sha1Of(path: String): String

    /** 复制文件/目录到目标。 */
    fun copy(from: String, to: String, overwrite: Boolean = true)

    /** 把目录压缩为 zip。 */
    fun compressToZip(sourceDir: String, zipPath: String)

    /** 解压 zip 到目录。 */
    fun extractZip(zipPath: String, destDir: String)

    /**
     * 直接读 zip 里某个条目的文本（UTF-8），不存在返回 null。
     * 插件描述文件要靠它读，避免为了一个 yml 把整个 jar 解开。
     */
    fun readZipEntry(zipPath: String, entryName: String): String?

    /** 重命名/移动目录；失败抛异常。用于备份恢复的原子替换。 */
    fun rename(from: String, to: String)

    /**
     * 启动一个长驻子进程。
     * @param command 命令与参数
     * @param workingDir 工作目录
     * @param env 额外环境变量
     * @param onLine 每行输出回调
     * @return 进程句柄
     */
    fun startProcess(
        command: List<String>,
        workingDir: String,
        env: Map<String, String> = emptyMap(),
        onLine: (String) -> Unit,
    ): ProcessHandle

    /** 根据 PID 找进程句柄；找不到返回 null。 */
    fun processById(pid: Long): ProcessHandle?

    /** 读 /proc/<pid>/stat 的 CPU ticks（utime+stime），失败返回 -1。 */
    fun procCpuTicks(pid: Long): Long

    /** 读 /proc/<pid>/statm 的常驻内存页数，失败返回 -1。 */
    fun procRssPages(pid: Long): Long

    /** 系统内存页大小（字节）。 */
    val pageSize: Long

    /**
     * 未显式配置 javaPath 时的默认 Java 命令。
     * 桌面 JVM 有系统 java，返回 "java"；Android 无系统 java，抛异常给出明确提示。
     */
    fun defaultJava(): String
}

/** 跨平台进程句柄。 */
expect class ProcessHandle {
    val pid: Long
    val alive: Boolean
    fun sendCommand(line: String)
    fun destroy()
    fun destroyForcibly()
    fun waitFor()
    fun exitValue(): Int
    fun cpuPercent(): Double
    fun memoryBytes(): Long
}

/** UTC 日历字段。 */
data class TimeFields(
    val year: Int,
    val minute: Int,
    val hour: Int,
    val dayOfMonth: Int,
    val month: Int,
    val dayOfWeek: Int,
)

/** 下载进度事件。 */
data class DownloadProgress(
    val fileName: String,
    val downloaded: Long,
    val total: Long,
) {
    val fraction: Float get() = if (total <= 0) 0f else downloaded.toFloat() / total
}

/** 简化的 HTTP 下载器接口（platform 实现）。 */
expect object HttpClientFactory {
    suspend fun download(
        url: String,
        destPath: String,
        onProgress: (DownloadProgress) -> Unit,
    )

    suspend fun getString(url: String): String
}

/**
 * 递归统计目录占用。目录在有的平台 fileSize 返回 0，所以先看有没有子项再决定要不要深入。
 * 统计不出来就跳过，不让面板因为一个坏文件崩掉。
 */
fun dirSize(path: String, depth: Int = 0): Long {
    // 深度兜底：软链接成环时不至于把面板卡死
    if (depth > 16) return 0
    if (!Platform.exists(path)) return 0
    var total = 0L
    val children = runCatching { Platform.listChildren(path) }.getOrDefault(emptyList())
    if (children.isEmpty()) return runCatching { Platform.fileSize(path) }.getOrDefault(0L)
    children.forEach { child ->
        val full = if (path.endsWith("/")) "$path$child" else "$path/$child"
        total += dirSize(full, depth + 1)
    }
    return total
}
