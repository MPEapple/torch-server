package com.torch.mcserver

import android.content.Context
import java.io.File

/**
 * 开服数据根目录，由 AAR 自己管，不交给宿主。
 *
 * 固定在应用私有目录 filesDir/TouchServer：
 * - 第一次进入开服工具自动建；
 * - 以后每次进入都检测，被清理工具删掉就重建；
 * - 宿主拿不到也传不进这个路径，开服的事全在 AAR 内闭环。
 *
 * 私有目录无需任何存储权限，卸载应用随之清除。
 */
object HostDataDir {
    const val DIR_NAME = "TouchServer"

    /** 解析根目录绝对路径，顺带把 instances 子目录建好。 */
    fun resolve(context: Context): String {
        val root = File(context.filesDir, DIR_NAME)
        ensureDirectory(root)
        ensureDirectory(File(root, "instances"))
        return root.absolutePath
    }

    private fun ensureDirectory(dir: File) {
        if (dir.exists()) {
            // 同名文件占着位置时不能静默跳过，否则后面写存档会一路失败。
            if (!dir.isDirectory) {
                throw ServerException(ErrorCode.IO_ERROR, "开服数据路径被非目录占用: ${dir.absolutePath}")
            }
            return
        }
        if (!dir.mkdirs()) {
            throw ServerException(ErrorCode.IO_ERROR, "无法创建开服数据目录: ${dir.absolutePath}")
        }
    }
}
