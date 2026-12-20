package com.torch.mcserver

import kotlinx.coroutines.CoroutineScope

/**
 * Android 集成辅助。
 * 火把（Kotlin/Compose）依赖本 AAR 后：
 *   1. 调用 [configureDataRoot] 注入 context.filesDir 下的目录
 *   2. 创建 [TorchServer] 实例即可本地开服
 *
 * 注意：Android 上真正启动 JRE 需要宿主提供 javaPath（自带 JRE 的 bin/java），
 * 且 Android 的 ProcessBuilder 是否能 exec 取决于 ROM；生产环境建议宿主接管进程启动。
 */
object TorchServerAndroid {
    /** 注入数据根目录（务必在创建 TorchServer 之前调用）。 */
    fun configureDataRoot(path: String) {
        Platform.setDataRoot(path)
    }

    /** 创建服务端实例（dataRoot 已注入的前提下）。 */
    fun create(scope: CoroutineScope): TorchServer = TorchServer(scope)

    /** 检查运行环境是否具备 exec 能力（粗略探测）。 */
    fun canExec(): Boolean = try {
        val p = Runtime.getRuntime().exec(arrayOf("/system/bin/sh", "-c", "echo ok"))
        p.waitFor() == 0
    } catch (_: Exception) {
        false
    }
}
