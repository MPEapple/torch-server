package com.torch.mcserver

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

/**
 * 开服工具的使用门槛：首次弹《本地开服用户协议》+ 申请电池白名单。
 *
 * 交互与联机大厅协议一致（三按钮：拒绝 / 用户协议 / 同意），但协议内容不同。
 * 同意状态存在 AAR 自己的 SharedPreferences，不依赖宿主的设置系统。
 */
object HostGate {
    private const val PREFS = "torch_host_gate"
    private const val KEY_AGREED_VERSION = "agreed_version"

    /** 协议版本号：内容变更时递增，让已同意过的用户在新版重新确认。 */
    const val AGREEMENT_VERSION = 1

    /** 《本地开服用户协议》——原创文本，讲清手机当服务器的特点与责任。 */
    const val AGREEMENT_TEXT: String = """使用手机本地开服功能前请确认以下条款：

一、功能说明
1. 本功能使用应用内置的 Java 运行环境，在你的手机上直接运行 Minecraft 服务端；服务端核心由 FastMirror、BMCL API、PaperMC 等公开镜像下载，选择哪个源由程序自动探测。
2. 服务端默认仅在同一 WiFi / 局域网内可连接。是否将其暴露到公网、如何暴露，由你自行决定并承担相应责任。
3. 第三方服务端核心（Paper、Purpur、Fabric 等）各有独立许可，版权与许可信息见"设置 → 关于"。

二、资源与后台
1. 手机开服会持续占用 CPU、内存与电量，可能导致设备发热、耗电加快。建议在充电或电量充足时使用。
2. 首次进入本功能会申请加入系统电池优化白名单，以保证服务端在后台不被系统杀掉。你可以拒绝，但拒绝后切到后台可能导致服务器中断。
3. 本功能不会常驻前台通知以外的隐蔽进程；服务端进程的启动与停止由你在本页控制。

三、风险与免责
1. 服务端存档、配置由你自行管理；因设备故障、进程被杀、断电、误操作导致的存档损坏或丢失，开发者不承担责任。
2. 局域网内其他设备连接你的服务器后，其行为由其本人负责；因其他参与者行为造成的损失，开发者不承担责任。
3. 服务端按"现状"提供，不对其稳定性、性能或兼容性作任何明示或默示保证。

四、隐私与数据
1. 开服功能不上传你的存档、聊天内容或个人身份信息到开发者服务器。
2. 服务端核心下载会访问所选镜像站点，具体请求目标由该镜像的域名决定。
3. 你在本机创建的世界与配置仅保存在应用私有目录内。

五、使用规范与承诺
1. 你承诺：在中国大陆境内使用本功能时，遵守《中华人民共和国网络安全法》等法律法规及所在地区规定，仅用于学习、创作、娱乐等正当用途。
2. 你承诺不将本功能用于任何违法用途，包括但不限于传播违法违规信息、破坏或干扰他人网络与设备安全。

六、协议生效与变更
1. 点击"同意"即表示你已阅读、理解并接受本协议全部内容。
2. 协议内容变更时会提升版本号并重新征求你的同意。"""

    /** 是否已同意当前版本协议。 */
    fun agreed(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getInt(KEY_AGREED_VERSION, -1) >= AGREEMENT_VERSION
    }

    /** 记录同意当前版本。 */
    fun markAgreed(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt(KEY_AGREED_VERSION, AGREEMENT_VERSION).apply()
    }

    /** 是否已在电池优化白名单中。 */
    fun inBatteryWhitelist(context: Context): Boolean = try {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        pm?.isIgnoringBatteryOptimizations(context.packageName) == true
    } catch (t: Throwable) {
        false
    }

    /** 申请电池白名单的 Intent（跳系统设置页，用户确认；不是静默授予）。 */
    fun requestBatteryWhitelistIntent(context: Context): Intent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null
        if (inBatteryWhitelist(context)) return null
        return Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
        }
    }
}
