package com.torch.mcserver

/**
 * 控制台日志落盘：按天切文件，写入实例目录下的 logs/console-yyyy-MM-dd.log。
 *
 * 为什么要落盘：手机熄屏后 UI 组合会被回收，内存里的 200 行 replay 留不住现场；
 * 崩服之后要查的第一件事就是最后一次启动的日志。所以只要实例产生行就写盘，
 * 界面上的过滤只是视图层的事，不影响磁盘上的全量。
 *
 * 轮转规则：文件名带日期，跨天自动新开一个；超过 [keepDays] 天的旧文件在
 * 每次启动实例时清掉。单文件超过 [maxBytesPerFile] 时写一条截断提示后不再续写，
 * 避免一个实例把手机存储写满。
 */
class LogArchive(
    private val dir: String,
    private val keepDays: Int = 7,
    private val maxBytesPerFile: Long = 4L * 1024 * 1024,
) {
    init {
        if (keepDays < 1) throw ServerException(ErrorCode.INVALID_ARGUMENT, "日志保留天数必须 >= 1: $keepDays")
    }

    /** 当天的日志文件路径。 */
    fun currentFile(now: Long = Platform.now()): String = "$dir/${fileNameOf(now)}"

    /** 追加一行。level 用方括号标出，方便 grep。 */
    fun append(line: ConsoleLine, now: Long = Platform.now()) {
        val path = currentFile(now)
        if (Platform.exists(path) && Platform.fileSize(path) >= maxBytesPerFile) return
        Platform.mkdirs(dir)
        val level = when (line.level) {
            LogLevel.INFO -> "INFO"
            LogLevel.WARN -> "WARN"
            LogLevel.ERROR -> "ERROR"
            LogLevel.DEBUG -> "DEBUG"
        }
        Platform.appendText(path, "[$level] ${line.text}\n")
    }

    /** 现有日志文件，新→旧。 */
    fun files(): List<String> {
        if (!Platform.exists(dir)) return emptyList()
        return Platform.listChildren(dir)
            .filter { it.startsWith(PREFIX) && it.endsWith(".log") }
            .sortedDescending()
            .map { "$dir/$it" }
    }

    /** 读某个日志文件的尾部 [maxLines] 行；文件不存在返回空。 */
    fun tail(file: String, maxLines: Int = 200): List<String> {
        if (!Platform.exists(file)) return emptyList()
        val text = Platform.readText(file)
        if (text.isEmpty()) return emptyList()
        val lines = text.trimEnd('\n').split('\n')
        return if (lines.size <= maxLines) lines else lines.subList(lines.size - maxLines, lines.size)
    }

    /** 清掉超过保留期的旧日志，返回删掉的文件名。 */
    fun prune(now: Long = Platform.now()): List<String> {
        val cutoff = now - keepDays * 86_400_000L
        val removed = mutableListOf<String>()
        files().forEach { path ->
            val name = path.substringAfterLast('/')
            val day = name.removePrefix(PREFIX).removeSuffix(".log")
            val epoch = parseDay(day) ?: return@forEach
            if (epoch < cutoff) {
                if (Platform.delete(path)) removed.add(name)
            }
        }
        return removed
    }

    private fun fileNameOf(now: Long): String {
        val t = Platform.timeFields(now)
        return "$PREFIX${pad(t.year, 4)}-${pad(t.month, 2)}-${pad(t.dayOfMonth, 2)}.log"
    }

    /** yyyy-MM-dd → 当天 0 点的时间戳；格式不对返回 null（自定义文件不参与清理）。 */
    private fun parseDay(text: String): Long? {
        val parts = text.split('-')
        if (parts.size != 3) return null
        val y = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        val d = parts[2].toIntOrNull() ?: return null
        if (m !in 1..12 || d !in 1..31) return null
        return epochDay(y, m, d)
    }

    /** 公历日期 → 0 点毫秒。不依赖 java.time，commonMain 也能跑。 */
    private fun epochDay(year: Int, month: Int, day: Int): Long {
        var y = year
        var m = month
        if (m <= 2) {
            y -= 1
            m += 12
        }
        val era = if (y >= 0) y / 400 else (y - 399) / 400
        val yoe = y - era * 400
        val doy = (153 * (m - 3) + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        val days = era.toLong() * 146_097L + doe - 719_468L
        return days * 86_400_000L
    }

    private fun pad(value: Int, width: Int): String {
        val text = value.toString()
        return if (text.length >= width) text else "0".repeat(width - text.length) + text
    }

    private companion object {
        const val PREFIX = "console-"
    }
}
