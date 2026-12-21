package com.torch.mcserver

import kotlinx.coroutines.CoroutineScope

/**
 * Android 集成辅助。
 *
 * 常规用法是火把直接加载 [TorchHostScreen]，数据目录、UI、协议、下载全在 AAR 内，
 * 宿主不用碰这些。本对象只留给需要直接用核心 API 的场景：
 *   1. [configureDataRoot] 注入数据目录（一般是 filesDir/TouchServer）
 *   2. [create] 创建 [TorchServer]
 *
 * 注意：Android 上真正启动 JRE 需要宿主提供 javaPath（自带 JRE 的 bin/java），
 * 且 Android 的 ProcessBuilder 是否能 exec 取决于 ROM。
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
