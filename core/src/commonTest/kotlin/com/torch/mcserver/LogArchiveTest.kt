package com.torch.mcserver

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 控制台日志落盘：按天切文件、级别标记、尾部读取、过期清理。
 * 用注入的 now 控制日期，不依赖跑测试的当天。
 */
class LogArchiveTest {

    private val root = "${Platform.dataRoot}/test-logarchive-${Platform.now()}"

    @BeforeTest
    fun setUp() {
        Platform.mkdirs(root)
    }

    @AfterTest
    fun tearDown() {
        Platform.deleteRecursively(root)
    }

    private fun line(text: String, level: LogLevel = LogLevel.INFO) =
        ConsoleLine("inst", 0L, level, text)

    @Test
    fun 同一天的日志写进同一个文件并带级别前缀() {
        val archive = LogArchive(root)
        val day = epochOf(2026, 12, 23)
        archive.append(line("Starting minecraft server"), day + 1_000)
        archive.append(line("Can't keep up", LogLevel.WARN), day + 2_000)

        val file = archive.currentFile(day)
        assertEquals(1, archive.files().size)
        val text = Platform.readText(file)
        assertTrue(text.contains("[INFO] Starting minecraft server"))
        assertTrue(text.contains("[WARN] Can't keep up"))
    }

    @Test
    fun 跨天自动换文件() {
        val archive = LogArchive(root)
        archive.append(line("d1"), epochOf(2026, 12, 23) + 1_000)
        archive.append(line("d2"), epochOf(2026, 12, 24) + 1_000)

        assertEquals(2, archive.files().size)
        assertEquals("console-2026-12-24.log", archive.files().first().substringAfterLast('/'))
    }

    @Test
    fun 尾部读取只返回最后n行() {
        val archive = LogArchive(root)
        val day = epochOf(2026, 12, 23)
        repeat(10) { archive.append(line("line-$it"), day + it * 1000L) }

        val tail = archive.tail(archive.currentFile(day), maxLines = 3)
        assertEquals(listOf("[INFO] line-7", "[INFO] line-8", "[INFO] line-9"), tail)
    }

    @Test
    fun 清理只删超过保留期的文件() {
        val archive = LogArchive(root, keepDays = 2)
        archive.append(line("old"), epochOf(2026, 12, 20) + 1_000)
        archive.append(line("today"), epochOf(2026, 12, 23) + 1_000)

        val removed = archive.prune(epochOf(2026, 12, 23) + 12 * 3_600_000L)
        assertEquals(listOf("console-2026-12-20.log"), removed)
        assertEquals(1, archive.files().size)
    }

    @Test
    fun 单文件超上限后不再追加() {
        val archive = LogArchive(root, maxBytesPerFile = 64)
        val day = epochOf(2026, 12, 23)
        repeat(20) { archive.append(line("x".repeat(20)), day + it) }

        val size = Platform.fileSize(archive.currentFile(day))
        assertTrue(size <= 200, "实际大小 $size 应该停在第一条附近")
    }

    @Test
    fun 保留天数非法直接拒绝() {
        val failed = runCatching { LogArchive(root, keepDays = 0) }.exceptionOrNull()
        assertTrue(failed is ServerException)
    }

    private fun epochOf(year: Int, month: Int, day: Int): Long {
        // 用平台自己的时间字段反推：先取一个基准点，再用 Calendar 语义在同一年内偏移。
        var guess = 0L
        // 从 2026-01-01 起逐日推进，最多 800 天，稳妥且不引平台差异。
        var current = epochFromCivil(year, 1, 1)
        while (true) {
            val t = Platform.timeFields(current)
            if (t.year == year && t.month == month && t.dayOfMonth == day) {
                guess = current
                break
            }
            current += 86_400_000L
        }
        return guess
    }

    private fun epochFromCivil(year: Int, month: Int, day: Int): Long {
        var y = year
        var m = month
        if (m <= 2) { y -= 1; m += 12 }
        val era = if (y >= 0) y / 400 else (y - 399) / 400
        val yoe = y - era * 400
        val doy = (153 * (m - 3) + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return (era.toLong() * 146_097L + doe - 719_468L) * 86_400_000L
    }
}
