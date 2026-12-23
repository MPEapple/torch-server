package com.torch.mcserver

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import android.content.Context
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ── 配色：一律取自宿主 MaterialTheme，跟随启动器深浅色，不自造色板 ──
// 名字保留是为了少改调用点；取值全部走 colorScheme，宿主换主题这里自动跟着换。
private val Paper: Color @Composable get() = MaterialTheme.colorScheme.background
private val Wood: Color @Composable get() = MaterialTheme.colorScheme.primary
private val WoodSoft: Color @Composable get() = MaterialTheme.colorScheme.outline
private val Grass: Color @Composable get() = MaterialTheme.colorScheme.primary
private val Rust: Color @Composable get() = MaterialTheme.colorScheme.error
private val Ink: Color @Composable get() = MaterialTheme.colorScheme.onBackground
private val Faint: Color @Composable get() = MaterialTheme.colorScheme.surfaceVariant
private val Warn: Color @Composable get() = MaterialTheme.colorScheme.tertiary

private const val CONSOLE_CAP = 600

/**
 * 实例管理界面：开服页点「管理」进入，复用同一份 [TorchServer]，
 * 两个界面看到的是同一个 registry，不会出现两边状态打架。
 *
 * 功能面对齐服务端面板：实例增删、启停与强杀、实时控制台与指令、
 * server.properties 可视化、插件启停、备份恢复、白名单与 OP、定时任务、文件浏览、性能曲线。
 * 布局按手机重排：列表 → 详情分页签，不做桌面三栏。
 */
/** 界面层级：主菜单 → 选实例/列表 → 实例详情（分组） → 功能页。 */
private sealed interface Route {
    object Menu : Route
    object Instances : Route
    object Create : Route
    object Settings : Route
    data class Detail(val id: String?, val tab: Tab) : Route
}

@Composable
fun TorchManageScreen(server: TorchServer, javaPath: () -> String?, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()

    var configs by remember { mutableStateOf<List<InstanceConfig>>(emptyList()) }
    var snapshots by remember { mutableStateOf<Map<String, InstanceSnapshot>>(emptyMap()) }
    var route by remember { mutableStateOf<Route>(Route.Menu) }
    var batchMessage by remember { mutableStateOf("") }
    var about by remember { mutableStateOf(false) }

    // 后台调度与监控：与开服页共用同一个 TorchServer，重复调用是幂等的
    LaunchedEffect(Unit) { runCatching { server.startBackground() } }

    // 秒级刷新：状态、CPU、内存、在线人数
    LaunchedEffect(Unit) {
        while (true) {
            // 新装/新识别的实例不在 startBackground 的初始名单里，这里补绑一次
            configs.forEach { cfg -> server.registry.find(cfg.id)?.let { server.monitor.observe(it) } }
            configs = server.registry.configs.value
            snapshots = runCatching { server.registry.snapshots().associateBy { it.config.id } }
                .getOrDefault(emptyMap())
            delay(1500)
        }
    }

    BackHandler(enabled = route != Route.Menu) { route = Route.Menu }

    if (about) {
        AlertDialog(
            onDismissRequest = { about = false },
            title = { Text("关于", fontSize = 15.sp) },
            text = {
                Column {
                    Text("火把启动器 · 开服模块", fontSize = 12.sp, color = Ink)
                    Spacer(Modifier.height(4.dp))
                    Text("Apache-2.0，源码在 MPEapple/torch-server", fontSize = 11.sp, color = WoodSoft)
                    Spacer(Modifier.height(4.dp))
                    Text("服务端跑在本机进程里，不连任何外部面板", fontSize = 11.sp, color = WoodSoft)
                }
            },
            confirmButton = {
                Text("知道了", fontSize = 12.sp, color = Wood, modifier = Modifier.clickable { about = false })
            },
        )
    }

    when (val r = route) {
        Route.Menu -> MenuPage(
            configs = configs,
            snapshots = snapshots,
            batchMessage = batchMessage,
            onBack = onBack,
            onInstances = { route = Route.Instances },
            onCreate = { route = Route.Create },
            onSettings = { route = Route.Settings },
            onAbout = { about = true },
            onFeature = { tab ->
                // 多实例也不插一层选实例：进详情页点标题就能换
                route = Route.Detail(configs.firstOrNull()?.id, tab)
            },
            onStartAll = {
                scope.launch {
                    val results = withContext(Dispatchers.IO) { server.startAll() }
                    batchMessage = summarize("启动", results)
                }
            },
            onStopAll = {
                scope.launch {
                    val results = withContext(Dispatchers.IO) { server.stopAll() }
                    batchMessage = summarize("停止", results)
                }
            },
            onCommandAll = { line ->
                scope.launch {
                    runCatching { server.commandAll(line) }
                        .onSuccess { batchMessage = summarize("指令", it) }
                        .onFailure { batchMessage = "指令没发出去：${it.message}" }
                }
            },
        )

        Route.Instances -> InstanceList(
            configs = configs,
            snapshots = snapshots,
            onBack = { route = Route.Menu },
            onCreate = { route = Route.Create },
            onOpen = { route = Route.Detail(it, Tab.CONSOLE) },
            onStart = { cfg ->
                scope.launch { runCatching { startInstance(server, cfg, javaPath()) } }
            },
            onStop = { cfg -> scope.launch { runCatching { server.registry.get(cfg.id).stop() } } },
            onDelete = { cfg ->
                scope.launch { runCatching { server.registry.remove(cfg.id, deleteFiles = true) } }
            },
            batchMessage = batchMessage,
            onStartAll = {
                scope.launch {
                    val results = withContext(Dispatchers.IO) { server.startAll() }
                    batchMessage = summarize("启动", results)
                }
            },
            onRescan = {
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { server.registry.rescan() } }
                        .onSuccess { found ->
                            batchMessage = if (found.isEmpty()) "目录里没有新实例"
                            else "发现 ${found.size} 个：${found.joinToString { "${it.name}(${it.port})" }}"
                        }
                        .onFailure { batchMessage = "扫描失败：${it.message}" }
                }
            },
            onCommandAll = { line ->
                scope.launch {
                    runCatching { server.commandAll(line) }
                        .onSuccess { batchMessage = summarize("指令", it) }
                        .onFailure { batchMessage = "指令没发出去：${it.message}" }
                }
            },
            onStopAll = {
                scope.launch {
                    val results = withContext(Dispatchers.IO) { server.stopAll() }
                    batchMessage = summarize("停止", results)
                }
            },
        )

        Route.Create -> CreateScreen(
            server = server,
            javaPath = javaPath,
            onDone = { newId -> route = Route.Detail(newId, Tab.CONSOLE) },
            onBack = { route = Route.Menu },
        )

        Route.Settings -> SettingsPage(
            configs = configs,
            onBack = { route = Route.Menu },
            onAbout = { about = true },
        )

        is Route.Detail -> {
            val cfg = configs.firstOrNull { it.id == r.id } ?: configs.firstOrNull()
            if (cfg == null) {
                route = Route.Create
            } else {
                InstanceDetail(
                    server = server,
                    config = cfg,
                    snapshot = snapshots[cfg.id],
                    javaPath = javaPath,
                    initialTab = r.tab,
                    siblings = configs,
                    onSwitch = { other -> route = Route.Detail(other, tab = r.tab) },
                    onBack = { route = Route.Menu },
                    onConfigChange = { server.registry.update(it) },
                    scope = scope,
                )
            }
        }
    }
}

// ══════════════════════ 主菜单 ══════════════════════

/** 主菜单里的一格。tab 为空表示走专门的页面（列表、设置、新建）。 */
private class MenuEntry(
    val title: String,
    val desc: String,
    val tab: Tab? = null,
    val key: String = "",
)

private val MENU_SECTIONS: List<Pair<String, List<MenuEntry>>> = listOf(
    "开服" to listOf(
        MenuEntry("新建服务器", "选版本和核心，下完就能起", key = "create"),
        MenuEntry("实例管理", "全部服务器、批量启停、扫描目录", key = "instances"),
    ),
    "运行" to listOf(
        MenuEntry("控制台", "看输出、敲指令、强杀进程", Tab.CONSOLE),
        MenuEntry("状态", "CPU、内存、TPS、磁盘占用", Tab.STATUS),
    ),
    "配置" to listOf(
        MenuEntry("服务端设置", "server.properties 逐个改，也能改原始键值", Tab.SERVER),
        MenuEntry("启动参数", "内存、JVM 参数、自动重启", Tab.RUNTIME),
        MenuEntry("插件", "装上的插件启停与删除", Tab.PLUGIN),
    ),
    "数据" to listOf(
        MenuEntry("文件", "翻目录、上传、删除、压缩、解压", Tab.FILE),
        MenuEntry("备份", "整个实例打包，能还原", Tab.BACKUP),
        MenuEntry("玩家", "白名单、OP、封禁、在线踢人", Tab.PLAYER),
        MenuEntry("计划任务", "定时和事件触发的指令与备份", Tab.TASK),
    ),
    "网络" to listOf(
        MenuEntry("端口与地址", "改成多少、别人怎么连进来", Tab.PORT),
        MenuEntry("内网穿透", "没有公网 IP 时用 frp 出去", Tab.FRP),
    ),
    "系统" to listOf(
        MenuEntry("设置", "数据放哪、占了多少空间", key = "settings"),
        MenuEntry("关于", "版本与开源协议", key = "about"),
    ),
)

@Composable
private fun MenuPage(
    configs: List<InstanceConfig>,
    snapshots: Map<String, InstanceSnapshot>,
    batchMessage: String,
    onBack: () -> Unit,
    onInstances: () -> Unit,
    onCreate: () -> Unit,
    onSettings: () -> Unit,
    onAbout: () -> Unit,
    onFeature: (Tab) -> Unit,
    onStartAll: () -> Unit,
    onStopAll: () -> Unit,
    onCommandAll: (String) -> Unit,
) {
    val running = configs.count { snapshots[it.id]?.state == InstanceState.RUNNING }
    val online = snapshots.values.sumOf { it.onlinePlayers }
    var cmdOpen by remember { mutableStateOf(false) }
    var cmdText by remember { mutableStateOf("") }

    Column(Modifier.fillMaxSize().background(Paper)) {
        Bar(title = "开服", onBack = onBack)

        // 有实例时才显示这一条，没有就是空的，不占地方
        if (configs.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${configs.size} 个服务器 · $running 在跑 · $online 人在线",
                    fontSize = 11.sp,
                    color = WoodSoft,
                    modifier = Modifier.weight(1f),
                )
                SmallAction("全部启动", enabled = running < configs.size) { onStartAll() }
                Spacer(Modifier.width(6.dp))
                SmallAction("全部停止", enabled = running > 0, danger = true) { onStopAll() }
                Spacer(Modifier.width(6.dp))
                SmallAction("批量指令", enabled = running > 0) { cmdText = ""; cmdOpen = true }
            }
            if (batchMessage.isNotBlank()) {
                Text(
                    batchMessage,
                    fontSize = 10.sp,
                    color = WoodSoft,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp),
                )
            }
        }

        if (cmdOpen) {
            AlertDialog(
                onDismissRequest = { cmdOpen = false },
                title = { Text("给运行中的服务器发指令", fontSize = 14.sp) },
                text = {
                    Column {
                        OutlinedTextField(
                            value = cmdText,
                            onValueChange = { cmdText = it },
                            singleLine = true,
                            label = { Text("不带斜杠，例：say 十分钟后维护", fontSize = 11.sp) },
                            textStyle = LocalTextStyle.current.copy(fontSize = 12.sp),
                        )
                        Text("停着的会跳过，不报错", fontSize = 9.sp, color = WoodSoft)
                    }
                },
                confirmButton = {
                    Text("发送", fontSize = 12.sp, color = Wood, modifier = Modifier.clickable {
                        cmdOpen = false
                        onCommandAll(cmdText)
                    })
                },
                dismissButton = {
                    Text("取消", fontSize = 12.sp, color = WoodSoft, modifier = Modifier.clickable { cmdOpen = false })
                },
            )
        }

        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
            MENU_SECTIONS.forEach { (section, entries) ->
                item(key = "s-$section") {
                    Text(
                        section,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = WoodSoft,
                        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                    )
                }
                items(entries, key = { "e-${it.title}" }) { entry ->
                    val badge = when (entry.key) {
                        "instances" -> if (configs.isEmpty()) "空" else "${configs.size} 个 · $running 运行"
                        "create" -> if (configs.isEmpty()) "从这里开始" else ""
                        else -> entry.tab?.let {
                            if (configs.isEmpty()) "先建服务器" else configs.first().name
                        } ?: ""
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp)
                            .border(1.dp, WoodSoft.copy(alpha = 0.45f), RoundedCornerShape(0.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .clickable {
                                when (entry.key) {
                                    "create" -> onCreate()
                                    "instances" -> onInstances()
                                    "settings" -> onSettings()
                                    "about" -> onAbout()
                                    else -> entry.tab?.let(onFeature)
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(entry.title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Ink)
                            Spacer(Modifier.height(2.dp))
                            Text(entry.desc, fontSize = 10.sp, color = WoodSoft)
                        }
                        if (badge.isNotBlank()) {
                            Text(badge, fontSize = 10.sp, color = Wood)
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(28.dp)) }
        }
    }
}

// ══════════════════════ 设置 ══════════════════════

@Composable
private fun SettingsPage(configs: List<InstanceConfig>, onBack: () -> Unit, onAbout: () -> Unit) {
    val root = remember { Platform.dataRoot }
    val totalSize = remember(configs.size) {
        runCatching { dirSize(root) }.getOrDefault(0L)
    }
    val backupSize = remember(configs.size) {
        runCatching { dirSize("$root/backups") }.getOrDefault(0L)
    }
    val instancesSize = remember(configs.size) {
        runCatching { dirSize("$root/instances") }.getOrDefault(0L)
    }
    var msg by remember { mutableStateOf("") }
    val ctx = LocalContext.current

    Column(Modifier.fillMaxSize().background(Paper).verticalScroll(rememberScrollState())) {
        Bar(title = "设置", onBack = onBack)
        Column(Modifier.padding(horizontal = 14.dp)) {
            Text("数据", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Wood)
            InfoRow("存放位置", root)
            InfoRow("实例占用", humanSize(instancesSize))
            InfoRow("备份占用", humanSize(backupSize))
            InfoRow("合计", humanSize(totalSize))
            Spacer(Modifier.height(6.dp))
            Text(
                "卸载 App 会一起清掉，重要存档记得用备份页导出到手机",
                fontSize = 10.sp,
                color = WoodSoft,
            )

            Spacer(Modifier.height(14.dp))
            Text("服务器", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Wood)
            InfoRow("数量", "${configs.size} 个")
            InfoRow("自动开服", "${configs.count { it.autoStart }} 个开着")

            Spacer(Modifier.height(14.dp))
            Text("其他", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Wood)
            Row(
                Modifier.fillMaxWidth().clickable { onAbout() }.padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("关于", fontSize = 12.sp, color = Ink, modifier = Modifier.weight(1f))
                Text(">", fontSize = 12.sp, color = WoodSoft)
            }
            Row(
                Modifier.fillMaxWidth().clickable {
                    runCatching {
                        val clip = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        clip.setPrimaryClip(android.content.ClipData.newPlainText("dataDir", root))
                        msg = "路径已复制"
                    }.onFailure { msg = "复制失败：${it.message}" }
                }.padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("复制数据目录路径", fontSize = 12.sp, color = Ink, modifier = Modifier.weight(1f))
                Text("复制", fontSize = 11.sp, color = Wood)
            }
            if (msg.isNotBlank()) {
                Text(msg, fontSize = 10.sp, color = WoodSoft)
            }
            Spacer(Modifier.height(30.dp))
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(label, fontSize = 11.sp, color = WoodSoft, modifier = Modifier.width(84.dp))
        Text(value, fontSize = 11.sp, color = Ink, modifier = Modifier.weight(1f))
    }
}

private suspend fun startInstance(server: TorchServer, cfg: InstanceConfig, java: String?) {
    val inst = server.registry.get(cfg.id)
    if (!inst.properties.eulaAccepted()) throw ServerException(ErrorCode.ILLEGAL_STATE, "请先同意 EULA")
    if (cfg.javaPath == null && java != null) server.registry.update(cfg.copy(javaPath = java))
    server.registry.find(cfg.id)?.start()
}

// ══════════════════════ 列表页 ══════════════════════

@Composable
private fun InstanceList(
    configs: List<InstanceConfig>,
    snapshots: Map<String, InstanceSnapshot>,
    onBack: () -> Unit,
    onCreate: () -> Unit,
    onOpen: (String) -> Unit,
    onStart: (InstanceConfig) -> Unit,
    onStop: (InstanceConfig) -> Unit,
    onDelete: (InstanceConfig) -> Unit,
    onStartAll: () -> Unit = {},
    onStopAll: () -> Unit = {},
    onCommandAll: (String) -> Unit = {},
    onRescan: () -> Unit = {},
    batchMessage: String = "",
) {
    var cmdOpen by remember { mutableStateOf(false) }
    var cmdText by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().background(Paper)) {
        Bar(title = "手机开服", onBack = onBack) {
            Text(
                "扫描目录",
                fontSize = 14.sp,
                color = Wood,
                modifier = Modifier.clickable { onRescan() }.padding(8.dp),
            )
            Text(
                "新建",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = Wood,
                modifier = Modifier.clickable { onCreate() }.padding(8.dp),
            )
        }
        // 批量操作只处理"能动的"：运行中的不重复启动，停着的不重复停
        val running = configs.count { snapshots[it.id]?.state == InstanceState.RUNNING }
        val idle = configs.size - running
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("共 ${configs.size} 个 · 运行 $running · 停止 $idle", fontSize = 11.sp, color = WoodSoft, modifier = Modifier.weight(1f))
            SmallAction("全部启动", enabled = idle > 0) { onStartAll() }
            Spacer(Modifier.width(6.dp))
            SmallAction("全部停止", enabled = running > 0, danger = true) { onStopAll() }
            Spacer(Modifier.width(6.dp))
            SmallAction("批量指令", enabled = running > 0) { cmdText = ""; cmdOpen = true }
        }
        if (batchMessage.isNotBlank()) {
            Text(
                batchMessage,
                fontSize = 10.sp,
                color = WoodSoft,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp),
            )
        }
        if (cmdOpen) {
            AlertDialog(
                onDismissRequest = { cmdOpen = false },
                title = { Text("向运行中的实例广播指令", fontSize = 14.sp) },
                text = {
                    Column {
                        OutlinedTextField(
                            value = cmdText,
                            onValueChange = { cmdText = it },
                            singleLine = true,
                            label = { Text("不带斜杠，例：say 十分钟后维护", fontSize = 11.sp) },
                            textStyle = LocalTextStyle.current.copy(fontSize = 12.sp),
                        )
                        Text("停着的实例会跳过，不会报错", fontSize = 9.sp, color = WoodSoft)
                    }
                },
                confirmButton = {
                    Text("发送", fontSize = 12.sp, color = Wood, modifier = Modifier.clickable {
                        cmdOpen = false
                        onCommandAll(cmdText)
                    })
                },
                dismissButton = { Text("取消", fontSize = 12.sp, color = WoodSoft, modifier = Modifier.clickable { cmdOpen = false }) },
            )
        }
        if (configs.isEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("还没有服务器", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Wood)
                Spacer(Modifier.height(6.dp))
                Text(
                    "原生支持原版与 Paper，内置 Java 直接跑在手机上",
                    fontSize = 12.sp,
                    color = WoodSoft,
                )
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = onCreate,
                    colors = ButtonDefaults.buttonColors(containerColor = Grass),
                ) { Text("建一个") }
            }
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
            items(configs, key = { it.id }) { cfg ->
                val snap = snapshots[cfg.id]
                val state = snap?.state ?: InstanceState.STOPPED
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 6.dp)
                        .border(1.dp, WoodSoft, RoundedCornerShape(0.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .clickable { onOpen(cfg.id) }
                        .padding(12.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            state.label(),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier
                                .background(state.color(), RoundedCornerShape(0.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(cfg.name, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Ink)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "${cfg.version} · ${cfg.coreType.label} · 端口 ${cfg.port} · ${cfg.maxMemoryMb} MB",
                        fontSize = 11.sp,
                        color = WoodSoft,
                    )
                    if (snap != null && (state == InstanceState.RUNNING || state == InstanceState.STARTING)) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "CPU ${"%.0f".format(snap.cpuPercent)}% · 内存 ${snap.memoryMb} MB · 在线 ${snap.onlinePlayers}" +
                                (snap.tps?.let { " · TPS ${"%.1f".format(it)}" } ?: ""),
                            fontSize = 11.sp,
                            color = WoodSoft,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val busy = state == InstanceState.STARTING || state == InstanceState.STOPPING
                        Button(
                            onClick = { if (state == InstanceState.RUNNING) onStop(cfg) else onStart(cfg) },
                            enabled = !busy,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (state == InstanceState.RUNNING) Rust else Grass,
                            ),
                            modifier = Modifier.height(36.dp),
                        ) { Text(if (state == InstanceState.RUNNING) "停止" else "启动", fontSize = 12.sp) }
                        Text(
                            "删除",
                            fontSize = 12.sp,
                            color = Rust,
                            modifier = Modifier.clickable { onDelete(cfg) }
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                        )
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

// ══════════════════════ 新建页 ══════════════════════

@Composable
private fun CreateScreen(
    server: TorchServer,
    javaPath: () -> String?,
    onDone: (String) -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("我的服务器") }
    var version by remember { mutableStateOf("1.20.1") }
    var core by remember { mutableStateOf(CoreType.PAPER) }
    var memory by remember { mutableStateOf("2048") }
    var port by remember { mutableStateOf("25565") }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var versions by remember { mutableStateOf(listOf("1.20.1", "1.20.4", "1.21.1")) }

    LaunchedEffect(Unit) {
        versions = runCatching { server.downloader.listVanillaVersions(30) }
            .getOrDefault(versions)
    }

    Column(
        Modifier.fillMaxSize().background(Paper).verticalScroll(rememberScrollState()),
    ) {
        Bar(title = "新建服务器", onBack = onBack)
        Column(Modifier.padding(horizontal = 16.dp)) {
            Field("名称", name) { name = it }
            Field("MC 版本", version) { version = it }
            Text("核心", fontSize = 12.sp, color = Wood)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(CoreType.VANILLA, CoreType.PAPER, CoreType.FABRIC).forEach { c ->
                    FilterChip(
                        selected = core == c,
                        onClick = { core = c },
                        label = { Text(c.label, fontSize = 12.sp) },
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "可选版本：" + versions.take(8).joinToString(" / "),
                fontSize = 10.sp,
                color = WoodSoft,
            )
            Spacer(Modifier.height(10.dp))
            Field("内存 MB", memory) { memory = it }
            Field("端口", port) { port = it }

            Spacer(Modifier.height(12.dp))
            Button(
                onClick = {
                    busy = true
                    msg = "准备下核心"
                    scope.launch {
                        val result = runCatching {
                            val inst = server.install(
                                name = name.trim().ifBlank { "服务器" },
                                version = version.trim(),
                                coreType = core,
                                maxMemoryMb = memory.toIntOrNull()?.coerceIn(512, 8192) ?: 2048,
                                onProgress = { p ->
                                    msg = if (p.total > 0) "下载 ${p.fileName} ${(p.fraction * 100).toInt()}%"
                                    else "下载 ${p.fileName} ${p.downloaded / 1024} KB"
                                },
                            )
                            javaPath()?.let { server.registry.update(inst.config.copy(javaPath = it)) }
                            inst
                        }
                        busy = false
                        result.onSuccess { onDone(it.config.id) }
                            .onFailure { msg = "失败：${it.message}" }
                    }
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = Grass),
            ) { Text(if (busy) "创建中" else "创建并下核心") }
            if (busy) {
                Spacer(Modifier.height(8.dp))
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Grass)
            }
            if (msg.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(msg, fontSize = 12.sp, color = if (msg.startsWith("失败")) Rust else Wood)
            }
            Spacer(Modifier.height(30.dp))
        }
    }
}

// ══════════════════════ 详情页 ══════════════════════

/** 一级底部导航：四块互不相干的事各占一格，不混在一起。 */
private enum class RootTab(val label: String) {
    OVERVIEW("总览"), INSTANCES("实例"), CONSOLE("控制台"), SETTINGS("设置"),
}

/** 实例详情里的二级分组：运行 / 配置 / 数据 / 网络。 */
private enum class HostGroup(val label: String) {
    RUN("运行"), CONFIG("配置"), DATA("数据"), NETWORK("网络");
}

/** 三级功能页，各自挂在唯一的分组下，不跨组。 */
private enum class Tab(val label: String, val group: HostGroup) {
    CONSOLE("控制台", HostGroup.RUN),
    STATUS("状态", HostGroup.RUN),

    SERVER("服务端设置", HostGroup.CONFIG),
    RUNTIME("启动参数", HostGroup.CONFIG),
    PLUGIN("插件", HostGroup.CONFIG),

    FILE("文件", HostGroup.DATA),
    BACKUP("备份", HostGroup.DATA),
    PLAYER("玩家", HostGroup.DATA),
    TASK("任务", HostGroup.DATA),

    FRP("内网穿透", HostGroup.NETWORK),
    PORT("端口与地址", HostGroup.NETWORK);

    companion object {
        fun of(group: HostGroup): List<Tab> = entries.filter { it.group == group }
    }
}

@Composable
private fun InstanceDetail(
    server: TorchServer,
    config: InstanceConfig,
    snapshot: InstanceSnapshot?,
    javaPath: () -> String?,
    initialTab: Tab,
    siblings: List<InstanceConfig>,
    onSwitch: (String) -> Unit,
    onBack: () -> Unit,
    onConfigChange: (InstanceConfig) -> Unit,
    scope: CoroutineScope,
) {
    var group by remember(config.id) { mutableStateOf(initialTab.group) }
    var tab by remember(config.id) { mutableStateOf(initialTab) }
    var switchOpen by remember { mutableStateOf(false) }
    var copying by remember { mutableStateOf(false) }
    var tip by remember { mutableStateOf("") }
    val inst = remember(config.id) { server.registry.find(config.id) }
    var state by remember { mutableStateOf(inst?.state?.value ?: InstanceState.STOPPED) }
    LaunchedEffect(config.id) {
        inst?.state?.collect { state = it }
    }

    Column(Modifier.fillMaxSize().background(Paper)) {
        Bar(title = config.name, onBack = onBack) {
            // 实例多于一个时，点名字换实例，不再单独开一层页
            if (siblings.size > 1) {
                Box {
                    Text(
                        "切换",
                        fontSize = 11.sp,
                        color = Wood,
                        modifier = Modifier.clickable { switchOpen = true }.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                    DropdownMenu(expanded = switchOpen, onDismissRequest = { switchOpen = false }) {
                        siblings.forEach { other ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        other.name + if (other.id == config.id) "（当前）" else "",
                                        fontSize = 12.sp,
                                        color = if (other.id == config.id) WoodSoft else Ink,
                                    )
                                },
                                onClick = {
                                    switchOpen = false
                                    if (other.id != config.id) onSwitch(other.id)
                                },
                            )
                        }
                    }
                }
            }
            Text(
                if (copying) "复制中" else "复制",
                fontSize = 11.sp,
                color = Wood,
                modifier = Modifier.clickable {
                    if (copying) return@clickable
                    copying = true
                    scope.launch {
                        runCatching { withContext(Dispatchers.IO) { server.registry.duplicate(config.id) } }
                            .onSuccess { tip = "已复制为「${it.config.name}」，端口 ${it.config.port}，存档未复制" }
                            .onFailure { tip = "复制失败：${it.message}" }
                        copying = false
                    }
                }.padding(end = 10.dp),
            )
            Text(
                state.label(),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.background(state.color(), RoundedCornerShape(0.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        if (tip.isNotBlank()) {
            Text(tip, fontSize = 10.sp, color = WoodSoft, modifier = Modifier.padding(horizontal = 12.dp))
        }
        // 二级：运行 / 配置 / 数据 / 网络，四个分组各管一摊
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 2.dp)) {
            HostGroup.entries.forEach { g ->
                val active = group == g
                Box(
                    Modifier.weight(1f).clickable {
                        group = g
                        tab = Tab.of(g).first()
                    }.padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        g.label,
                        fontSize = 13.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                        color = if (active) Wood else WoodSoft,
                    )
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(WoodSoft.copy(alpha = 0.4f)))

        // 三级：当前分组下的具体功能，组内才出现
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp)
                .horizontalScroll(rememberScrollState()),
        ) {
            Tab.of(group).forEach { t ->
                val active = tab == t
                Box(
                    Modifier.clickable { tab = t }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        t.label,
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                        color = if (active) Wood else WoodSoft,
                        modifier = Modifier
                            .background(if (active) Faint else Color.Transparent)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(WoodSoft.copy(alpha = 0.4f)))

        when (tab) {
            Tab.CONSOLE -> ConsoleTab(
                inst = inst,
                state = state,
                scope = scope,
                onStart = {
                    scope.launch {
                        runCatching {
                            if (config.javaPath == null) javaPath()?.let { onConfigChange(config.copy(javaPath = it)) }
                            inst?.start()
                        }
                    }
                },
                onStop = { scope.launch { runCatching { inst?.stop() } } },
                onKill = { scope.launch { runCatching { inst?.kill() } } },
            )
            Tab.SERVER -> ServerPropertiesTab(inst = inst)
            Tab.RUNTIME -> RuntimeTab(inst = inst, config = config, onChange = onConfigChange)
            Tab.STATUS -> StatusTab(snapshot = snapshot, config = config, state = state, instanceDir = inst?.instanceDir)
            Tab.PLUGIN -> PluginTab(inst = inst)
            Tab.BACKUP -> BackupTab(server = server, config = config, inst = inst, scope = scope)
            Tab.PLAYER -> PlayerTab(server = server, config = config, scope = scope)
            Tab.TASK -> TaskTab(server = server, config = config, scope = scope)
            Tab.FILE -> FileTab(inst = inst)
            Tab.FRP -> FrpTab(server = server, config = config)
            Tab.PORT -> PortTab(config = config, onChange = onConfigChange)
        }
    }
}

@Composable
private fun ConsoleTab(
    inst: ServerInstance?,
    state: InstanceState,
    scope: CoroutineScope,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onKill: () -> Unit,
) {
    var lines by remember(inst?.config?.id) { mutableStateOf<List<ConsoleLine>>(emptyList()) }
    var input by remember { mutableStateOf("") }
    var reply by remember { mutableStateOf("") }
    var level by remember { mutableStateOf<LogLevel?>(null) }
    var keyword by remember { mutableStateOf("") }
    var diskNotice by remember { mutableStateOf("") }
    var history by remember(inst?.config?.id) { mutableStateOf<List<String>>(emptyList()) }
    val listState = rememberLazyListState()

    LaunchedEffect(inst?.config?.id) {
        inst?.console?.collect { line ->
            lines = (lines + line).takeLast(CONSOLE_CAP)
        }
    }

    // 过滤只影响屏幕，不丢盘上的全量日志
    val shown = remember(lines, level, keyword) {
        val key = keyword.trim()
        lines.filter { line ->
            (level == null || line.level == level) &&
                (key.isEmpty() || line.text.contains(key, ignoreCase = true))
        }
    }
    LaunchedEffect(shown.size) {
        if (shown.isNotEmpty()) listState.animateScrollToItem(shown.lastIndex)
    }

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val busy = state == InstanceState.STARTING || state == InstanceState.STOPPING
            Button(
                onClick = { if (state == InstanceState.RUNNING) onStop() else onStart() },
                enabled = !busy,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (state == InstanceState.RUNNING) Rust else Grass,
                ),
                modifier = Modifier.height(36.dp),
            ) { Text(if (state == InstanceState.RUNNING) "停止" else "启动", fontSize = 12.sp) }
            if (state == InstanceState.RUNNING || state == InstanceState.STARTING) {
                Text(
                    "强制结束",
                    fontSize = 12.sp,
                    color = Rust,
                    modifier = Modifier.clickable { onKill() }.padding(8.dp),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            listOf(null to "全部", LogLevel.INFO to "信息", LogLevel.WARN to "警告", LogLevel.ERROR to "错误")
                .forEach { (candidate, label) ->
                    FilterChip(
                        selected = level == candidate,
                        onClick = { level = candidate },
                        label = { Text(label, fontSize = 10.sp) },
                        shape = RoundedCornerShape(0.dp),
                        modifier = Modifier.padding(end = 4.dp),
                    )
                }
            Text(
                "读盘",
                fontSize = 11.sp,
                color = Wood,
                modifier = Modifier.clickable {
                    val archive = inst?.logs
                    if (archive == null) {
                        diskNotice = "实例还没起来"
                        return@clickable
                    }
                    val file = archive.currentFile()
                    val tail = runCatching { archive.tail(file, 200) }.getOrDefault(emptyList())
                    diskNotice = if (tail.isEmpty()) {
                        "今天还没有日志文件：${file.substringAfterLast('/')}"
                    } else {
                        lines = tail.map {
                            val lv = when {
                                it.startsWith("[ERROR]") -> LogLevel.ERROR
                                it.startsWith("[WARN]") -> LogLevel.WARN
                                it.startsWith("[DEBUG]") -> LogLevel.DEBUG
                                else -> LogLevel.INFO
                            }
                            ConsoleLine(inst.config.id, 0L, lv, it.substringAfter("] ").trim())
                        }
                        "已载入今天落盘的 ${tail.size} 行"
                    }
                }.padding(6.dp),
            )
        }
        OutlinedTextField(
            value = keyword,
            onValueChange = { keyword = it },
            label = { Text("过滤关键词（不区分大小写）", fontSize = 11.sp) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )
        if (diskNotice.isNotBlank()) {
            Text(diskNotice, fontSize = 10.sp, color = WoodSoft, fontFamily = FontFamily.Monospace)
        }
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier.fillMaxWidth().weight(1f)
                .border(1.dp, WoodSoft, RoundedCornerShape(0.dp)).background(MaterialTheme.colorScheme.surface),
        ) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize().padding(6.dp)) {
                items(shown) { line ->
                    Text(
                        line.text,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = when (line.level) {
                            LogLevel.ERROR -> Rust
                            LogLevel.WARN -> MaterialTheme.colorScheme.tertiary
                            LogLevel.DEBUG -> WoodSoft
                            LogLevel.INFO -> Ink
                        },
                    )
                }
                if (shown.isEmpty()) {
                    item {
                        Text(
                            if (lines.isEmpty()) "启动后日志会在这里滚动" else "没有匹配的行（共 ${lines.size} 行）",
                            fontSize = 10.sp,
                            color = WoodSoft,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            listOf("list", "tps", "save-all", "say 你好").forEach { quick ->
                SmallAction(quick, enabled = state == InstanceState.RUNNING) {
                    scope.launch {
                        reply = quick + " → 已发送"
                        runCatching { inst?.command(quick) }
                            .onFailure { reply = "失败：${it.message}" }
                    }
                }
                Spacer(Modifier.width(4.dp))
            }
        }
        if (history.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("最近：", fontSize = 10.sp, color = WoodSoft)
                history.forEach { h ->
                    Text(
                        h,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = Wood,
                        modifier = Modifier
                            .border(1.dp, WoodSoft.copy(alpha = 0.5f), RoundedCornerShape(0.dp))
                            .clickable { input = h }
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                label = { Text("服务端指令，如 list", fontSize = 11.sp) },
                singleLine = true,
                enabled = state == InstanceState.RUNNING,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = {
                    val c = input.trim()
                    if (c.isEmpty()) return@Button
                    input = ""
                    scope.launch {
                        reply = c + " → 已发送"
                        runCatching { inst?.command(c) }
                            .onSuccess { history = (listOf(c) + history.filter { it != c }).take(12) }
                            .onFailure { reply = "失败：${it.message}" }
                    }
                },
                enabled = state == InstanceState.RUNNING,
                colors = ButtonDefaults.buttonColors(containerColor = Wood),
            ) { Text("发送", fontSize = 12.sp) }
        }
        if (reply.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(reply, fontSize = 10.sp, color = WoodSoft, fontFamily = FontFamily.Monospace)
        }
    }
}

@Composable
private fun ServerPropertiesTab(inst: ServerInstance?) {
    if (inst == null) return
    var props by remember(inst.config.id) { mutableStateOf(inst.properties.readAll()) }
    var eula by remember(inst.config.id) { mutableStateOf(inst.properties.eulaAccepted()) }
    var msg by remember { mutableStateOf("") }
    var query by remember(inst.config.id) { mutableStateOf("") }
    var schemaGroup by remember(inst.config.id) { mutableStateOf<PropertiesSchema.Group?>(null) }
    var rawMode by remember(inst.config.id) { mutableStateOf(false) }
    var dirty by remember(inst.config.id) { mutableStateOf<Map<String, String>>(emptyMap()) }
    var newKey by remember(inst.config.id) { mutableStateOf("") }
    var newValue by remember(inst.config.id) { mutableStateOf("") }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
        // EULA 是能不能启动的前提，单独一块，不跟配置项混
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Mojang EULA", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Ink)
                Text("没同意就起不来，服务端会直接退出", fontSize = 9.sp, color = WoodSoft)
            }
            Switch(
                checked = eula,
                onCheckedChange = { on ->
                    runCatching { if (on) inst.properties.acceptEula() else inst.properties.deleteKey("eula") }
                    eula = inst.properties.eulaAccepted()
                    msg = if (eula) "已同意 EULA" else "已撤回，服务端将无法启动"
                },
            )
        }
        Spacer(Modifier.height(10.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(WoodSoft.copy(alpha = 0.35f)))
        Spacer(Modifier.height(10.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("server.properties", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Wood,
                modifier = Modifier.weight(1f))
            Text(
                if (rawMode) "改回表单" else "原始键值",
                fontSize = 11.sp,
                color = Wood,
                modifier = Modifier.clickable { rawMode = !rawMode; dirty = emptyMap() },
            )
        }
        Spacer(Modifier.height(6.dp))

        if (rawMode) {
            Text(
                "文件里全部 ${props.size} 个键，含新版本新增和自定义项，改完一起保存",
                fontSize = 10.sp,
                color = WoodSoft,
            )
            Spacer(Modifier.height(6.dp))
            props.keys.sorted().forEach { key ->
                val spec = PropertiesSchema.find(key)
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(key, fontSize = 11.sp, color = Ink, fontFamily = FontFamily.Monospace)
                        Text(spec?.label ?: "未收录，按原样保存", fontSize = 9.sp, color = WoodSoft)
                    }
                    Spacer(Modifier.width(6.dp))
                    OutlinedTextField(
                        value = dirty[key] ?: props[key].orEmpty(),
                        onValueChange = { v -> dirty = dirty.toMutableMap().also { it[key] = v } },
                        singleLine = true,
                        textStyle = LocalTextStyle.current.copy(fontSize = 11.sp),
                        modifier = Modifier.width(160.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        "删",
                        fontSize = 11.sp,
                        color = Rust,
                        modifier = Modifier.clickable {
                            runCatching {
                                inst.properties.deleteKey(key)
                                props = inst.properties.readAll()
                                dirty = dirty.toMutableMap().also { it.remove(key) }
                                msg = "已删除 $key"
                            }.onFailure { msg = "删除失败：${it.message}" }
                        },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = newKey,
                    onValueChange = { newKey = it },
                    singleLine = true,
                    label = { Text("新键名", fontSize = 10.sp) },
                    textStyle = LocalTextStyle.current.copy(fontSize = 11.sp),
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(6.dp))
                OutlinedTextField(
                    value = newValue,
                    onValueChange = { newValue = it },
                    singleLine = true,
                    label = { Text("值", fontSize = 10.sp) },
                    textStyle = LocalTextStyle.current.copy(fontSize = 11.sp),
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    "加入",
                    fontSize = 12.sp,
                    color = Wood,
                    modifier = Modifier.clickable {
                        if (newKey.isBlank()) msg = "键名不能为空"
                        else {
                            dirty = dirty.toMutableMap().also { it[newKey.trim()] = newValue }
                            newKey = ""
                            newValue = ""
                        }
                    },
                )
            }
        } else {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                label = { Text("搜索：键名 / 中文名 / 说明", fontSize = 11.sp) },
                textStyle = LocalTextStyle.current.copy(fontSize = 12.sp),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(6.dp))
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FilterChip(
                    selected = schemaGroup == null,
                    onClick = { schemaGroup = null },
                    label = { Text("全部 ${PropertiesSchema.specs.size}", fontSize = 10.sp) },
                    shape = RoundedCornerShape(0.dp),
                )
                PropertiesSchema.Group.values().forEach { g ->
                    FilterChip(
                        selected = schemaGroup == g,
                        onClick = { schemaGroup = g },
                        label = { Text(g.label, fontSize = 10.sp) },
                        shape = RoundedCornerShape(0.dp),
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            val shown = PropertiesSchema.search(query).filter { schemaGroup == null || it.group == schemaGroup }
            if (shown.isEmpty()) Text("没有匹配的配置项", fontSize = 11.sp, color = WoodSoft)
            shown.forEach { spec ->
                PropertyRow(
                    spec = spec,
                    current = dirty[spec.key] ?: props[spec.key] ?: spec.default,
                    edited = dirty.containsKey(spec.key),
                    onEdit = { v -> dirty = dirty.toMutableMap().also { it[spec.key] = v } },
                    onReset = {
                        runCatching {
                            inst.properties.resetToDefault(spec.key)
                            props = inst.properties.readAll()
                            dirty = dirty.toMutableMap().also { it.remove(spec.key) }
                            msg = "${spec.label} 已恢复默认"
                        }.onFailure { msg = "恢复失败：${it.message}" }
                    },
                )
            }
        }

        if (dirty.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("待保存 ${dirty.size} 项", fontSize = 11.sp, color = Rust, modifier = Modifier.weight(1f))
                Text("放弃修改", fontSize = 11.sp, color = WoodSoft, modifier = Modifier.clickable { dirty = emptyMap() })
            }
        }
        Spacer(Modifier.height(10.dp))
        Button(
            onClick = {
                runCatching {
                    inst.properties.writeAny(dirty)
                    props = inst.properties.readAll()
                    dirty = emptyMap()
                    msg = "已保存 ${props.size} 项，重启实例后生效"
                }.onFailure { msg = "保存失败：${it.message}" }
            },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = Wood),
        ) { Text("保存服务端配置") }
        if (msg.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(msg, fontSize = 11.sp, color = WoodSoft)
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** 单个配置项：按类型换控件，布尔用开关，枚举用一排标签，其余用输入框。 */
@Composable
private fun PropertyRow(
    spec: PropertiesSchema.Spec,
    current: String,
    edited: Boolean,
    onEdit: (String) -> Unit,
    onReset: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 4.dp)
            .border(1.dp, if (edited) Rust else WoodSoft.copy(alpha = 0.45f), RoundedCornerShape(0.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(spec.label, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Ink)
                    if (edited) {
                        Spacer(Modifier.width(5.dp))
                        Text(
                            "改",
                            fontSize = 9.sp,
                            color = MaterialTheme.colorScheme.onError,
                            modifier = Modifier.background(Rust).padding(horizontal = 4.dp, vertical = 1.dp),
                        )
                    }
                }
                Text(spec.key, fontSize = 9.sp, color = WoodSoft, fontFamily = FontFamily.Monospace)
            }
            if (current != spec.default) {
                Text("恢复默认", fontSize = 10.sp, color = Wood, modifier = Modifier.clickable { onReset() })
            }
        }
        val note = buildString {
            if (spec.range != null) append("范围 ").append(spec.range.first).append('~').append(spec.range.last)
            if (spec.range != null && spec.hint.isNotEmpty()) append(" · ")
            append(spec.hint)
        }
        if (note.isNotEmpty()) Text(note, fontSize = 9.sp, color = WoodSoft)
        Spacer(Modifier.height(4.dp))
        when (spec.type) {
            PropertiesSchema.Type.BOOL -> Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = current == "true", onCheckedChange = { onEdit(if (it) "true" else "false") })
                Spacer(Modifier.width(8.dp))
                Text(if (current == "true") "开" else "关", fontSize = 11.sp, color = WoodSoft)
            }
            PropertiesSchema.Type.ENUM -> Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                spec.options.forEach { opt ->
                    FilterChip(
                        selected = current == opt,
                        onClick = { onEdit(opt) },
                        label = { Text(opt.substringAfter(':'), fontSize = 10.sp) },
                        shape = RoundedCornerShape(0.dp),
                    )
                }
            }
            else -> OutlinedTextField(
                value = current,
                onValueChange = onEdit,
                singleLine = true,
                textStyle = LocalTextStyle.current.copy(fontSize = 12.sp),
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = if (spec.type == PropertiesSchema.Type.INT) {
                    KeyboardOptions(keyboardType = KeyboardType.Number)
                } else {
                    KeyboardOptions.Default
                },
            )
        }
    }
}

/** 启动参数：内存、JVM 与服务端参数、java 路径、自动重启、自动开服。只改 instances.json。 */
@Composable
private fun RuntimeTab(inst: ServerInstance?, config: InstanceConfig, onChange: (InstanceConfig) -> Unit) {
    if (inst == null) return
    var msg by remember { mutableStateOf("") }
    var maxMemory by remember(inst.config.id) { mutableStateOf(config.maxMemoryMb.toString()) }
    var minMemory by remember(inst.config.id) { mutableStateOf(config.minMemoryMb.toString()) }
    var autoRestart by remember(inst.config.id, config.autoRestart) { mutableStateOf(config.autoRestart) }
    var autoStart by remember(inst.config.id, config.autoStart) { mutableStateOf(config.autoStart) }
    var restartDelay by remember(inst.config.id) { mutableStateOf(config.restartDelaySeconds.toString()) }
    var jvmArgs by remember(inst.config.id) { mutableStateOf(config.extraJvmArgs) }
    var serverArgs by remember(inst.config.id) { mutableStateOf(config.extraServerArgs) }
    var javaPathText by remember(inst.config.id) { mutableStateOf(config.javaPath.orEmpty()) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
        Text("内存", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Wood)
        Text("手机上给多了系统会杀后台，1024~2048 是常见值", fontSize = 9.sp, color = WoodSoft)
        Field("最大内存 MB", maxMemory) { maxMemory = it.filter { c -> c.isDigit() } }
        Field("最小内存 MB", minMemory) { minMemory = it.filter { c -> c.isDigit() } }

        Spacer(Modifier.height(10.dp))
        Text("启动命令", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Wood)
        Field("额外 JVM 参数（空格分隔）", jvmArgs) { jvmArgs = it }
        Field("额外服务端参数", serverArgs) { serverArgs = it }
        Field("java 路径（留空用启动器自带的）", javaPathText) { javaPathText = it }

        Spacer(Modifier.height(10.dp))
        Text("守护", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Wood)
        Field("重启延迟秒", restartDelay) { restartDelay = it.filter { c -> c.isDigit() } }
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilterChip(
                selected = autoRestart,
                onClick = { autoRestart = !autoRestart },
                label = { Text("崩溃自动重启", fontSize = 10.sp) },
                shape = RoundedCornerShape(0.dp),
            )
            Spacer(Modifier.width(6.dp))
            FilterChip(
                selected = autoStart,
                onClick = { autoStart = !autoStart },
                label = { Text("进服务自动开服", fontSize = 10.sp) },
                shape = RoundedCornerShape(0.dp),
            )
        }

        Spacer(Modifier.height(12.dp))
        Button(
            onClick = {
                runCatching {
                    onChange(
                        config.copy(
                            maxMemoryMb = maxMemory.toIntOrNull()?.coerceIn(512, 8192) ?: config.maxMemoryMb,
                            minMemoryMb = minMemory.toIntOrNull()?.coerceIn(128, 4096) ?: config.minMemoryMb,
                            restartDelaySeconds = restartDelay.toIntOrNull()?.coerceIn(0, 300)
                                ?: config.restartDelaySeconds,
                            autoRestart = autoRestart,
                            autoStart = autoStart,
                            extraJvmArgs = jvmArgs.trim(),
                            extraServerArgs = serverArgs.trim(),
                            javaPath = javaPathText.trim().ifEmpty { null },
                        ),
                    )
                    msg = "已保存，下次启动生效"
                }.onFailure { msg = "保存失败：${it.message}" }
            },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = Wood),
        ) { Text("保存启动参数") }
        if (msg.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(msg, fontSize = 11.sp, color = WoodSoft)
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** 端口与地址：对外怎么连、端口有没有跟别人撞、server.properties 是否对上。 */
@Composable
private fun PortTab(config: InstanceConfig, onChange: (InstanceConfig) -> Unit) {
    var portText by remember(config.id, config.port) { mutableStateOf(config.port.toString()) }
    var msg by remember { mutableStateOf("") }
    var boundIp by remember(config.id) { mutableStateOf("") }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
        Text("对外端口", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Wood)
        Text("改完要在「服务端设置」里把 server-port 调成一样，否则服务端听的是别的端口", fontSize = 9.sp, color = WoodSoft)
        Field("实例端口", portText) { portText = it.filter { c -> c.isDigit() } }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = {
                    val p = portText.toIntOrNull()
                    if (p == null || p !in 1..65535) {
                        msg = "端口要在 1~65535"
                    } else {
                        runCatching { onChange(config.copy(port = p)) }
                            .onSuccess { msg = "已改为 $p，记得同步 server-port" }
                            .onFailure { msg = "改不了：${it.message}" }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Wood),
                modifier = Modifier.height(32.dp),
            ) { Text("保存端口", fontSize = 11.sp) }
        }
        if (msg.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(msg, fontSize = 11.sp, color = WoodSoft)
        }

        Spacer(Modifier.height(12.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(WoodSoft.copy(alpha = 0.35f)))
        Spacer(Modifier.height(10.dp))
        Text("局域网怎么连", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Wood)
        Text(
            "同一 WiFi 下，别人在多人游戏里直接填「本机IP:${config.port}」。"
                + "本机 IP 在手机设置里看，形如 192.168.x.x。",
            fontSize = 10.sp,
            color = WoodSoft,
        )
        Spacer(Modifier.height(8.dp))
        Text("公网", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Wood)
        Text(
            "没有公网 IP 就用「内网穿透」那页填 frp 参数；有公网 IP 的话，"
                + "在路由器把 ${config.port} 端口转发到这台手机。",
            fontSize = 10.sp,
            color = WoodSoft,
        )

        Spacer(Modifier.height(12.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(WoodSoft.copy(alpha = 0.35f)))
        Spacer(Modifier.height(10.dp))
        Text("端口占用", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Wood)
        Text(
            "新建或修改实例时已经查过冲突；运行中端口被别的进程抢了，服务端日志里会有 "
                + "Address already in use，去控制台翻一眼就知道。",
            fontSize = 10.sp,
            color = WoodSoft,
        )
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun PluginTab(inst: ServerInstance?) {
    if (inst == null) return
    var plugins by remember(inst.config.id) { mutableStateOf(inst.plugins.list()) }
    var msg by remember { mutableStateOf("") }
    fun refresh() { plugins = inst.plugins.list() }

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Text(
            "把插件 jar 放进 ${inst.instanceDir}/plugins，或用启动器的导入入口",
            fontSize = 10.sp,
            color = WoodSoft,
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { refresh(); msg = "已刷新" },
                colors = ButtonDefaults.buttonColors(containerColor = Wood),
                modifier = Modifier.height(34.dp),
            ) { Text("刷新", fontSize = 12.sp) }
        }
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
            items(plugins, key = { it.fileName }) { p ->
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp)
                        .border(1.dp, WoodSoft.copy(alpha = 0.5f), RoundedCornerShape(0.dp))
                        .padding(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (p.enabled) "启用" else "禁用",
                            fontSize = 9.sp,
                            color = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.background(if (p.enabled) Grass else WoodSoft)
                                .padding(horizontal = 5.dp, vertical = 1.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(p.name, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Ink)
                        Spacer(Modifier.width(6.dp))
                        Text(p.version, fontSize = 11.sp, color = WoodSoft)
                    }
                    if (p.description != null) {
                        Text(p.description!!, fontSize = 10.sp, color = WoodSoft)
                    }
                    if (p.loadError != null) {
                        Text(p.loadError!!, fontSize = 10.sp, color = Rust)
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                if (p.enabled) "禁用" else "启用",
                                fontSize = 11.sp,
                                color = Wood,
                                modifier = Modifier.clickable {
                                    runCatching { inst.plugins.setEnabled(p.fileName, !p.enabled) }
                                        .onFailure { msg = "操作失败：${it.message}" }
                                    refresh()
                                },
                            )
                            Text(
                                "删除",
                                fontSize = 11.sp,
                                color = Rust,
                                modifier = Modifier.clickable {
                                    runCatching { inst.plugins.remove(p.fileName) }
                                    refresh()
                                },
                            )
                        }
                    }
                }
            }
            if (plugins.isEmpty()) {
                item { Text("还没有插件", fontSize = 12.sp, color = WoodSoft) }
            }
        }
        if (msg.isNotBlank()) Text(msg, fontSize = 11.sp, color = WoodSoft)
    }
}

@Composable
private fun BackupTab(
    server: TorchServer,
    config: InstanceConfig,
    inst: ServerInstance?,
    scope: CoroutineScope,
) {
    var backups by remember(config.id) { mutableStateOf(server.backups.list(config.id)) }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var policy by remember { mutableStateOf(server.backups.policy()) }
    var keepText by remember { mutableStateOf(server.backups.policy().keepPerInstance.toString()) }
    var showPolicy by remember { mutableStateOf(false) }
    val context = LocalContext.current
    var pendingExport by remember { mutableStateOf<String?>(null) }

    // 导出备份 zip：走系统文件保存框，不需要存储权限
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        val path = pendingExport
        pendingExport = null
        if (uri == null || path == null) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            val result = runCatching {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    java.io.File(path).inputStream().use { it.copyTo(out) }
                } ?: throw ServerException(ErrorCode.IO_ERROR, "无法写入所选位置")
            }
            withContext(Dispatchers.Main) {
                msg = result.fold(
                    onSuccess = { "已导出备份" },
                    onFailure = { "导出失败：${it.message}" },
                )
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    if (inst == null) return@Button
                    busy = true
                    scope.launch(Dispatchers.IO) {
                        runCatching { server.backups.create(inst) }
                            .onSuccess {
                                val before = backups.size
                                val after = server.backups.list(config.id).size
                                msg = "已备份 ${it.sizeBytes / 1024 / 1024} MB" +
                                    if (after <= before) "，顺手清了 ${before + 1 - after} 份旧的" else ""
                            }
                            .onFailure { msg = "备份失败：${it.message}" }
                        withContext(Dispatchers.Main) {
                            backups = server.backups.list(config.id)
                            busy = false
                        }
                    }
                },
                enabled = !busy,
                colors = ButtonDefaults.buttonColors(containerColor = Grass),
                modifier = Modifier.height(34.dp),
            ) { Text("立即备份", fontSize = 12.sp) }
            Text(
                "保留 ${policy.keepPerInstance} 份" + if (policy.autoPrune) "（自动清旧）" else "（不自动清）",
                fontSize = 11.sp,
                color = WoodSoft,
                modifier = Modifier.clickable { showPolicy = !showPolicy }.padding(6.dp),
            )
        }
        if (showPolicy) {
            Column(
                Modifier.fillMaxWidth().padding(vertical = 6.dp)
                    .border(1.dp, WoodSoft.copy(alpha = 0.5f), RoundedCornerShape(0.dp))
                    .padding(10.dp),
            ) {
                Text("备份保留策略", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Wood)
                Text(
                    "每次新建备份后按这个份数删最旧的；份数按实例单独算。",
                    fontSize = 10.sp,
                    color = WoodSoft,
                )
                Spacer(Modifier.height(6.dp))
                Field("每个实例保留几份", keepText) { keepText = it.filter { c -> c.isDigit() } }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(18.dp)
                            .background(
                                if (policy.autoPrune) Grass else Color.Transparent,
                                RoundedCornerShape(0.dp),
                            )
                            .border(1.dp, Wood, RoundedCornerShape(0.dp))
                            .clickable { policy = policy.copy(autoPrune = !policy.autoPrune) },
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("新建备份时自动清理", fontSize = 11.sp, color = Ink)
                }
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val keep = keepText.toIntOrNull()
                            if (keep == null || keep < 1) {
                                msg = "份数必须是 1 以上的整数"
                                return@Button
                            }
                            runCatching { server.backups.savePolicy(policy.copy(keepPerInstance = keep)) }
                                .onSuccess {
                                    policy = server.backups.policy()
                                    msg = "已保存：每个实例保留 ${policy.keepPerInstance} 份"
                                }
                                .onFailure { msg = "保存失败：${it.message}" }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Grass),
                        modifier = Modifier.height(32.dp),
                    ) { Text("保存策略", fontSize = 11.sp) }
                    Text(
                        "按策略清一次",
                        fontSize = 11.sp,
                        color = Rust,
                        modifier = Modifier.clickable {
                            scope.launch(Dispatchers.IO) {
                                val removed = runCatching { server.backups.prune(config.id) }
                                    .getOrElse {
                                        withContext(Dispatchers.Main) { msg = "清理失败：${it.message}" }
                                        return@launch
                                    }
                                withContext(Dispatchers.Main) {
                                    backups = server.backups.list(config.id)
                                    msg = if (removed.isEmpty()) "没有需要清理的备份" else "已清理 ${removed.size} 份旧备份"
                                }
                            }
                        }.padding(vertical = 8.dp),
                    )
                }
            }
        }
        Text(
            "共 ${backups.size} 份 · 占用 ${backups.sumOf { it.sizeBytes } / 1024 / 1024} MB",
            fontSize = 10.sp,
            color = WoodSoft,
        )
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
            items(backups, key = { it.id }) { b ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp)
                        .border(1.dp, WoodSoft.copy(alpha = 0.5f), RoundedCornerShape(0.dp))
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA)
                                .format(java.util.Date(b.createdAt)),
                            fontSize = 12.sp,
                            color = Ink,
                        )
                        Text("${b.sizeBytes / 1024 / 1024} MB", fontSize = 10.sp, color = WoodSoft)
                    }
                    Text(
                        "恢复",
                        fontSize = 11.sp,
                        color = Wood,
                        modifier = Modifier.clickable {
                            if (inst == null) return@clickable
                            busy = true
                            scope.launch(Dispatchers.IO) {
                                runCatching { server.backups.restore(b, inst) }
                                    .onSuccess { msg = "已恢复，重启后生效" }
                                    .onFailure { msg = "恢复失败：${it.message}" }
                                withContext(Dispatchers.Main) { busy = false }
                            }
                        }.padding(6.dp),
                    )
                    Text(
                        "导出",
                        fontSize = 11.sp,
                        color = Wood,
                        modifier = Modifier.clickable {
                            pendingExport = server.backups.pathOf(b)
                            exportLauncher.launch(b.fileName)
                        }.padding(6.dp),
                    )
                    Text(
                        "删除",
                        fontSize = 11.sp,
                        color = Rust,
                        modifier = Modifier.clickable {
                            runCatching { server.backups.delete(b) }
                            backups = server.backups.list(config.id)
                        }.padding(6.dp),
                    )
                }
            }
            if (backups.isEmpty()) item { Text("还没有备份", fontSize = 12.sp, color = WoodSoft) }
        }
        if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Grass)
        if (msg.isNotBlank()) Text(msg, fontSize = 11.sp, color = WoodSoft)
    }
}

@Composable
private fun PlayerTab(server: TorchServer, config: InstanceConfig, scope: CoroutineScope) {
    var uuid by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var whiteList by remember { mutableStateOf(listOf<PlayerManager.Player>()) }
    var ops by remember { mutableStateOf(listOf<PlayerManager.Player>()) }
    var banned by remember { mutableStateOf(listOf<PlayerManager.Player>()) }
    var msg by remember { mutableStateOf("") }
    var online by remember { mutableStateOf<List<String>?>(null) }
    var pulling by remember { mutableStateOf(false) }

    fun refresh() {
        val pm = server.players(config.id)
        whiteList = pm.whiteList()
        ops = pm.ops()
        banned = pm.banned()
    }
    LaunchedEffect(config.id) { refresh() }

    fun uuidFor(target: String): String =
        runCatching { server.players(config.id).offlineUuid(target) }.getOrDefault("")

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
        // 在线玩家：发一条 list，从控制台回显里解析，比让用户自己看日志省事
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("在线玩家", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Wood, modifier = Modifier.weight(1f))
            if (pulling) {
                CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp, color = Wood)
                Spacer(Modifier.width(6.dp))
            }
            MiniButton("拉列表") {
                if (pulling) return@MiniButton
                val inst = server.instance(config.id)
                if (inst == null) {
                    msg = "实例不存在"
                } else if (online == null && inst.state.value != InstanceState.RUNNING) {
                    msg = "实例没在运行，拉不到在线列表"
                } else {
                    pulling = true
                    scope.launch {
                        val collector = launch {
                            inst.console.collect { line ->
                                val names = PlayerManager.parseOnlineList(line.text) ?: return@collect
                                online = names
                                pulling = false
                            }
                        }
                        runCatching { inst.command("list") }
                            .onFailure { msg = "发指令失败：${it.message}"; pulling = false }
                        delay(2500)
                        if (pulling) {
                            pulling = false
                            msg = "没等到 list 回显，实例可能还没准备好"
                        }
                        collector.cancel()
                    }
                }
            }
        }
        when (val list = online) {
            null -> Text("还没拉过", fontSize = 10.sp, color = WoodSoft)
            else -> {
                if (list.isEmpty()) Text("没有人在线", fontSize = 10.sp, color = WoodSoft)
                list.forEach { player ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(player, fontSize = 12.sp, color = Ink, modifier = Modifier.weight(1f))
                        Text(
                            "给 OP",
                            fontSize = 10.sp,
                            color = Wood,
                            modifier = Modifier.clickable {
                                runCatching { server.instance(config.id)?.command("op $player") }
                                    .onSuccess { msg = "已给 $player OP" }
                                    .onFailure { msg = "失败：${it.message}" }
                            },
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "踢出",
                            fontSize = 10.sp,
                            color = Rust,
                            modifier = Modifier.clickable {
                                runCatching { server.instance(config.id)?.command("kick $player 管理员操作") }
                                    .onSuccess { msg = "已踢出 $player" }
                                    .onFailure { msg = "失败：${it.message}" }
                            },
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            "填名字就能用：UUID 按离线模式（md5 OfflinePlayer）推导，正版玩家请填真实 UUID。",
            fontSize = 10.sp,
            color = WoodSoft,
        )
        Field("玩家名", name) { name = it }
        Field("UUID（留空则按名字推离线 UUID）", uuid) { uuid = it }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            SmallAction("算离线 UUID", enabled = name.isNotBlank()) {
                uuid = uuidFor(name.trim())
                msg = "已算：$uuid"
            }
            val effective = uuid.ifBlank { uuidFor(name.trim()) }
            Button(
                onClick = {
                    runCatching { server.players(config.id).addWhitelist(effective, name.trim()) }
                        .onSuccess { msg = "已加入白名单"; refresh() }
                        .onFailure { msg = "失败：${it.message}" }
                },
                enabled = effective.isNotBlank() && name.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = Grass),
                modifier = Modifier.height(32.dp),
            ) { Text("加白名单", fontSize = 11.sp) }
            Button(
                onClick = {
                    runCatching { server.players(config.id).addOp(effective, name.trim()) }
                        .onSuccess { msg = "已设为 OP"; refresh() }
                        .onFailure { msg = "失败：${it.message}" }
                },
                enabled = effective.isNotBlank() && name.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = Wood),
                modifier = Modifier.height(32.dp),
            ) { Text("设为 OP", fontSize = 11.sp) }
            Button(
                onClick = {
                    runCatching { server.players(config.id).ban(effective, name.trim()) }
                        .onSuccess { msg = "已封禁"; refresh() }
                        .onFailure { msg = "失败：${it.message}" }
                },
                enabled = effective.isNotBlank() && name.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = Rust),
                modifier = Modifier.height(32.dp),
            ) { Text("封禁", fontSize = 11.sp) }
        }
        if (msg.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(msg, fontSize = 11.sp, color = WoodSoft)
        }

        Spacer(Modifier.height(12.dp))
        Text("白名单（${whiteList.size}）", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Wood)
        if (whiteList.isEmpty()) Text("空", fontSize = 11.sp, color = WoodSoft)
        whiteList.forEach { p ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(p.name, fontSize = 12.sp, color = Ink)
                    Text(p.uuid, fontSize = 9.sp, color = WoodSoft, fontFamily = FontFamily.Monospace)
                }
                Text(
                    "移除",
                    fontSize = 11.sp,
                    color = Rust,
                    modifier = Modifier.clickable {
                        runCatching { server.players(config.id).removeWhitelist(p.uuid) }
                        refresh()
                    }.padding(4.dp),
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        Text("OP（${ops.size}）", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Wood)
        if (ops.isEmpty()) Text("空", fontSize = 11.sp, color = WoodSoft)
        ops.forEach { p ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${p.name} · 等级 ${p.level ?: 4}", fontSize = 12.sp, color = Ink)
                    Text(p.uuid, fontSize = 9.sp, color = WoodSoft, fontFamily = FontFamily.Monospace)
                }
                Text(
                    "移除",
                    fontSize = 11.sp,
                    color = Rust,
                    modifier = Modifier.clickable {
                        runCatching { server.players(config.id).removeOp(p.uuid) }
                        refresh()
                    }.padding(4.dp),
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        Text("封禁（${banned.size}）", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Wood)
        if (banned.isEmpty()) Text("空", fontSize = 11.sp, color = WoodSoft)
        banned.forEach { p ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(p.name, fontSize = 12.sp, color = Ink)
                    Text(p.uuid, fontSize = 9.sp, color = WoodSoft, fontFamily = FontFamily.Monospace)
                }
                Text(
                    "解封",
                    fontSize = 11.sp,
                    color = Grass,
                    modifier = Modifier.clickable {
                        runCatching { server.players(config.id).unban(p.uuid) }
                        refresh()
                    }.padding(4.dp),
                )
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

// ══════════════════════ 状态：性能曲线 ══════════════════════

private const val SAMPLE_CAP = 60

@Composable
private fun StatusTab(
    snapshot: InstanceSnapshot?,
    config: InstanceConfig,
    state: InstanceState,
    instanceDir: String? = null,
) {
    var disk by remember(config.id) { mutableStateOf(-1L) }
    // 状态一变就重量一次占用，运行中写日志/生成区块会让数字涨
    LaunchedEffect(config.id, state, instanceDir) {
        val path = instanceDir ?: return@LaunchedEffect
        disk = withContext(Dispatchers.IO) { dirSize(path) }
    }
    val cpu = remember(config.id) { mutableStateListOf<Float>() }
    val mem = remember(config.id) { mutableStateListOf<Float>() }
    val online = remember(config.id) { mutableStateListOf<Float>() }
    val tps = remember(config.id) { mutableStateListOf<Float>() }

    LaunchedEffect(config.id, snapshot) {
        val s = snapshot ?: return@LaunchedEffect
        fun push(list: MutableList<Float>, v: Float) {
            if (list.size >= SAMPLE_CAP) list.removeAt(0)
            list.add(v)
        }
        push(cpu, s.cpuPercent.toFloat())
        push(mem, s.memoryMb.toFloat())
        push(online, s.onlinePlayers.toFloat())
        push(tps, (s.tps ?: 0.0).toFloat())
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(state.label(), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = state.color())
            Spacer(Modifier.width(10.dp))
            Text(
                "${config.coreType.label} ${config.version} · 端口 ${config.port} · 上限 ${config.maxMemoryMb} MB",
                fontSize = 11.sp,
                color = WoodSoft,
            )
        }
        Spacer(Modifier.height(10.dp))

        // 进程信息
        val pid = snapshot?.pid
        val uptime = snapshot?.startedAt?.takeIf { it > 0 }?.let { (Platform.now() - it) / 1000 } ?: -1
        Row(Modifier.fillMaxWidth()) {
            Metric("进程", if (pid != null && pid > 0) pid.toString() else "—", Modifier.weight(1f))
            Metric("运行时长", if (uptime >= 0) uptimeText(uptime) else "—", Modifier.weight(1f))
            Metric("TPS", snapshot?.tps?.let { format1(it) } ?: "—", Modifier.weight(1f))
            Metric("在线", "${snapshot?.onlinePlayers ?: 0} 人", Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth()) {
            Metric("磁盘占用", if (disk >= 0) humanSize(disk) else "统计中", Modifier.weight(1f))
            Metric("内存上限", "${config.maxMemoryMb} MB", Modifier.weight(1f))
            Metric("崩溃重启", if (config.autoRestart) "开" else "关", Modifier.weight(1f))
            Metric("自动开服", if (config.autoStart) "开" else "关", Modifier.weight(1f))
        }
        Spacer(Modifier.height(12.dp))

        Spark("CPU", "%", cpu, 100f, Grass)
        Spark("内存", " MB", mem, config.maxMemoryMb.toFloat().coerceAtLeast(512f), MaterialTheme.colorScheme.secondary)
        Spark("在线人数", " 人", online, onlineCeiling(online), Wood)
        Spark("TPS", "", tps, 20f, MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(10.dp))
        Text("每 1.5 秒采一点，保留最近 60 点。", fontSize = 10.sp, color = WoodSoft)
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun Metric(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier.padding(vertical = 4.dp)) {
        Text(value, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Ink)
        Text(label, fontSize = 10.sp, color = WoodSoft)
    }
}

/** 直角折线图：只画轴线、网格和折线，不用圆角卡片和渐变。 */
@Composable
private fun Spark(title: String, unit: String, values: List<Float>, ceiling: Float, color: Color) {
    val last = values.lastOrNull()
    val soft = WoodSoft
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Wood, modifier = Modifier.weight(1f))
            Text(
                if (last == null) "—" else if (unit == "%") "${last.toInt()}%" else "${last.toInt()}$unit",
                fontSize = 12.sp,
                color = Ink,
            )
        }
        Spacer(Modifier.height(4.dp))
        Canvas(
            Modifier.fillMaxWidth().height(64.dp)
                .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(0.dp))
                .border(1.dp, soft.copy(alpha = 0.35f), RoundedCornerShape(0.dp)),
        ) {
            val w = size.width
            val h = size.height
            val top = 4f
            val bottom = h - 2f
            // 四分之一网格
            for (i in 1..3) {
                val y = top + (bottom - top) * i / 4f
                drawLine(soft.copy(alpha = 0.18f), Offset(0f, y), Offset(w, y), 1f)
            }
            if (values.size >= 2) {
                val step = w / (SAMPLE_CAP - 1).toFloat()
                val offset = SAMPLE_CAP - values.size
                var prevX = 0f
                var prevY = 0f
                values.forEachIndexed { i, v ->
                    val ratio = (v / ceiling).coerceIn(0f, 1f)
                    val x = step * (offset + i)
                    val y = bottom - (bottom - top) * ratio
                    if (i > 0) drawLine(color, Offset(prevX, prevY), Offset(x, y), 2f)
                    prevX = x
                    prevY = y
                }
            }
        }
    }
}

/** 在线人数没有固定上限，按峰值向上取整到 10 的倍数，至少 20。 */
private fun onlineCeiling(values: List<Float>): Float {
    val peak = values.maxOrNull() ?: 0f
    return ((peak / 10f).toInt() + 1).toFloat() * 10f
}

private fun uptimeText(seconds: Long): String {
    val d = seconds / 86400
    val hh = (seconds % 86400) / 3600
    val mm = (seconds % 3600) / 60
    return when {
        d > 0 -> "${d}天${hh}时"
        hh > 0 -> "${hh}时${mm}分"
        else -> "${mm}分"
    }
}

private fun format1(v: Double): String {
    val scaled = (v * 10).toInt()
    return "${scaled / 10}.${scaled % 10}"
}

// ══════════════════════ 任务：定时任务 ══════════════════════

@Composable
private fun TaskTab(server: TorchServer, config: InstanceConfig, scope: CoroutineScope) {
    var tasks by remember { mutableStateOf<List<ScheduledTask>>(emptyList()) }
    var cron by remember { mutableStateOf("0 4 * * *") }
    var action by remember { mutableStateOf<TaskAction>(TaskAction.Backup) }
    var commandText by remember { mutableStateOf("say 服务器将在 5 分钟后重启") }
    var message by remember { mutableStateOf("") }
    var trigger by remember { mutableStateOf(TaskTrigger.CRON) }
    var runs by remember { mutableStateOf<List<TaskRun>>(emptyList()) }

    fun refresh() {
        tasks = runCatching { server.scheduler.list().filter { it.instanceId == config.id } }
            .getOrDefault(emptyList())
        runs = runCatching { server.scheduler.runs(40).filter { it.instanceId == config.id } }
            .getOrDefault(emptyList())
    }

    LaunchedEffect(config.id) { refresh() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
        Spacer(Modifier.height(10.dp))
        Text("定时任务", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Wood)
        Text("cron 五段：分 时 日 月 周。例 0 4 * * * 每天 4 点。", fontSize = 10.sp, color = WoodSoft)
        Spacer(Modifier.height(8.dp))

        if (tasks.isEmpty()) {
            Text("还没有任务。", fontSize = 12.sp, color = WoodSoft)
        }
        tasks.forEach { task ->
            Row(
                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (task.trigger == TaskTrigger.CRON) task.cron else task.trigger.label,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace,
                        color = Ink,
                    )
                    Text(
                        (if (task.trigger == TaskTrigger.CRON) "" else "启动/停止/崩溃触发 · ") +
                            task.action.label() + if (task.enabled) "" else "（已停用）",
                        fontSize = 11.sp,
                        color = if (task.enabled) Grass else WoodSoft,
                    )
                }
                MiniButton("跑一次") {
                    scope.launch {
                        runCatching { server.scheduler.runNow(task.id) }
                            .onFailure { message = it.message ?: "执行失败" }
                        refresh()
                    }
                }
                Spacer(Modifier.width(6.dp))
                MiniButton(if (task.enabled) "停用" else "启用") {
                    scope.launch {
                        runCatching { server.scheduler.setEnabled(task.id, !task.enabled) }
                            .onFailure { message = it.message ?: "操作失败" }
                        refresh()
                    }
                }
                Spacer(Modifier.width(6.dp))
                MiniButton("删除", danger = true) {
                    scope.launch {
                        runCatching { server.scheduler.remove(task.id) }
                            .onFailure { message = it.message ?: "删除失败" }
                        refresh()
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(WoodSoft.copy(alpha = 0.35f)))
        Spacer(Modifier.height(12.dp))

        Text("新建任务", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Wood)
        Text("触发方式", fontSize = 11.sp, color = WoodSoft)
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TaskTrigger.values().forEach { t ->
                FilterChip(
                    selected = trigger == t,
                    onClick = { trigger = t },
                    label = { Text(t.label, fontSize = 10.sp) },
                    shape = RoundedCornerShape(0.dp),
                )
            }
        }
        if (trigger == TaskTrigger.CRON) {
            // 常用节奏直接点，省得手写 cron（仍然可以自己改）
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
                listOf(
                    Triple("每天 4 点备份", "0 4 * * *", TaskAction.Backup),
                    Triple("每 6 小时备份", "0 */6 * * *", TaskAction.Backup),
                    Triple("每天 5 点重启", "0 5 * * *", TaskAction.Restart),
                ).forEach { (label, preset, presetAction) ->
                    FilterChip(
                        selected = cron == preset && action == presetAction,
                        onClick = { cron = preset; action = presetAction },
                        label = { Text(label, fontSize = 10.sp) },
                        shape = RoundedCornerShape(0.dp),
                        modifier = Modifier.padding(end = 4.dp),
                    )
                }
            }
            Field("cron（分 时 日 月 周）", cron) { cron = it }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth()) {
            listOf(
                TaskAction.Backup to "备份",
                TaskAction.Restart to "重启",
                TaskAction.Stop to "停止",
                TaskAction.Command("") to "指令",
            ).forEach { (candidate, label) ->
                val selected = when (candidate) {
                    is TaskAction.Command -> action is TaskAction.Command
                    else -> action == candidate
                }
                FilterChip(
                    selected = selected,
                    onClick = {
                        action = if (candidate is TaskAction.Command) TaskAction.Command(commandText) else candidate
                    },
                    label = { Text(label, fontSize = 11.sp) },
                    modifier = Modifier.padding(end = 4.dp),
                    shape = RoundedCornerShape(0.dp),
                )
            }
        }
        if (action is TaskAction.Command) {
            Field("要执行的指令（不带斜杠）", commandText) {
                commandText = it
                action = TaskAction.Command(it)
            }
        }
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = {
                scope.launch {
                    message = ""
                    val finalAction = if (action is TaskAction.Command) TaskAction.Command(commandText) else action
                    val task = ScheduledTask(
                        id = "task-${Platform.now()}",
                        instanceId = config.id,
                        cron = if (trigger == TaskTrigger.CRON) cron.trim() else "",
                        action = finalAction,
                        trigger = trigger,
                    )
                    runCatching { server.scheduler.add(task) }
                        .onFailure { message = it.message ?: "添加失败" }
                    refresh()
                }
            },
            shape = RoundedCornerShape(0.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Grass),
        ) { Text("添加任务", fontSize = 12.sp) }
        if (message.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(message, fontSize = 11.sp, color = Rust)
        }

        Spacer(Modifier.height(16.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(WoodSoft.copy(alpha = 0.35f)))
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("执行记录", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Wood, modifier = Modifier.weight(1f))
            MiniButton("刷新") { refresh() }
        }
        if (runs.isEmpty()) {
            Text("还没有执行过", fontSize = 11.sp, color = WoodSoft)
        }
        runs.forEach { run ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (run.ok) "成功" else "失败",
                    fontSize = 9.sp,
                    color = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.background(if (run.ok) Grass else Rust)
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                )
                Spacer(Modifier.width(6.dp))
                Column(Modifier.weight(1f)) {
                    Text(run.taskName, fontSize = 11.sp, color = Ink)
                    Text(
                        "${formatTime(run.at)} · ${run.detail}",
                        fontSize = 9.sp,
                        color = WoodSoft,
                    )
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** 时间戳转 MM-dd HH:mm，记录里够用了。 */
private fun formatTime(epochMs: Long): String {
    val t = Platform.timeFields(epochMs)
    fun two(n: Int) = if (n < 10) "0$n" else "$n"
    return "${two(t.month)}-${two(t.dayOfMonth)} ${two(t.hour)}:${two(t.minute)}"
}

private fun TaskAction.label(): String = when (this) {
    TaskAction.Restart -> "重启服务器"
    TaskAction.Stop -> "停止服务器"
    TaskAction.Backup -> "创建备份"
    is TaskAction.Command -> "执行指令：$command"
}

// ══════════════════════ 穿透：frp 配置 ══════════════════════

/**
 * 内网穿透配置。仓库不内置任何第三方穿透服务，只做参数落盘；
 * frpc 二进制与自定义配置由用户自己放进实例目录。
 */
@Composable
private fun FrpTab(server: TorchServer, config: InstanceConfig) {
    var frp by remember(config.id) { mutableStateOf(server.loadFrpConfig(config.id)) }
    var message by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(false) }

    fun save(next: FrpConfig) {
        frp = next
        saved = false
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
        Spacer(Modifier.height(10.dp))
        Text("frp 穿透配置", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Wood)
        Text("只保存参数，不代替你启动 frpc。", fontSize = 10.sp, color = WoodSoft)
        Spacer(Modifier.height(10.dp))

        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { save(frp.copy(enabled = !frp.enabled)) }) {
            Box(
                Modifier.size(18.dp)
                    .background(if (frp.enabled) Grass else Color.Transparent, RoundedCornerShape(0.dp))
                    .border(1.dp, Wood, RoundedCornerShape(0.dp)),
            )
            Spacer(Modifier.width(8.dp))
            Text("启用这条隧道配置", fontSize = 12.sp, color = Ink)
        }
        Spacer(Modifier.height(8.dp))

        Field("服务端地址", frp.serverAddr) { save(frp.copy(serverAddr = it)) }
        Field("服务端端口", frp.serverPort.toString()) { save(frp.copy(serverPort = it.toIntOrNull() ?: frp.serverPort)) }
        Field("token", frp.token) { save(frp.copy(token = it)) }
        Spacer(Modifier.height(6.dp))
        Row {
            listOf("tcp", "udp").forEach { proto ->
                FilterChip(
                    selected = frp.protocol == proto,
                    onClick = { save(frp.copy(protocol = proto)) },
                    label = { Text(proto, fontSize = 11.sp) },
                    shape = RoundedCornerShape(0.dp),
                    modifier = Modifier.padding(end = 6.dp),
                )
            }
        }
        Field("本地端口（默认跟服务端端口一致：${config.port}）", frp.localPort.toString()) {
            save(frp.copy(localPort = it.toIntOrNull() ?: frp.localPort))
        }
        Field("远端端口", frp.remotePort.toString()) { save(frp.copy(remotePort = it.toIntOrNull() ?: frp.remotePort)) }

        Spacer(Modifier.height(10.dp))
        Button(
            onClick = {
                runCatching { server.saveFrpConfig(config.id, frp) }
                    .onSuccess { message = "已写入实例目录的 frp.json"; saved = true }
                    .onFailure { message = it.message ?: "保存失败" }
            },
            shape = RoundedCornerShape(0.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Grass),
        ) { Text("保存配置", fontSize = 12.sp) }
        if (message.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(message, fontSize = 11.sp, color = if (saved) Grass else Rust)
        }
        Spacer(Modifier.height(10.dp))
        Text(
            "配套操作：把 frpc 二进制和 frpc.ini 放进实例目录，用「文件」页确认，" +
                "然后在控制台用 /list 看人数。",
            fontSize = 10.sp,
            color = WoodSoft,
        )
        Spacer(Modifier.height(24.dp))
    }
}

// ══════════════════════ 文件：实例目录浏览 ══════════════════════

private const val TEXT_PREVIEW_CAP = 256 * 1024

@Composable
private fun FileTab(inst: ServerInstance?) {
    val root = inst?.instanceDir ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var dir by remember(inst.config.id) { mutableStateOf(root) }
    var entries by remember { mutableStateOf<List<File>>(emptyList()) }
    var editing by remember { mutableStateOf<File?>(null) }
    var content by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var actionTarget by remember { mutableStateOf<File?>(null) }
    var renameTarget by remember { mutableStateOf<File?>(null) }
    var renameText by remember { mutableStateOf("") }
    var mkdirOpen by remember { mutableStateOf(false) }
    var mkdirText by remember { mutableStateOf("") }
    var urlOpen by remember { mutableStateOf(false) }
    var urlText by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var pendingExport by remember { mutableStateOf<File?>(null) }

    fun refresh() {
        entries = File(dir).listFiles()
            ?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
            ?: emptyList()
    }

    LaunchedEffect(dir) { refresh() }

    // 导出：让用户选保存位置，不申请存储权限
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("*/*"),
    ) { uri ->
        val target = pendingExport
        pendingExport = null
        if (uri == null || target == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                target.inputStream().use { it.copyTo(out) }
            } ?: throw ServerException(ErrorCode.IO_ERROR, "无法写入所选位置")
            message = "已导出 ${target.name}"
        }.onFailure { message = "导出失败：${it.message}" }
    }

    // 从手机里挑文件上传
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            val name = queryDisplayName(context, uri) ?: "upload-${Platform.now()}.bin"
            val dest = File(dir, uniqueName(File(dir), name))
            context.contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { input.copyTo(it) }
            } ?: throw ServerException(ErrorCode.IO_ERROR, "读不到所选文件")
            message = "已上传 ${dest.name}"
            refresh()
        }.onFailure { message = "上传失败：${it.message}" }
    }

    val editingFile = editing
    if (editingFile != null) {
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                MiniButton("← 返回") { editing = null }
                Spacer(Modifier.width(8.dp))
                Text(editingFile.name, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Wood, modifier = Modifier.weight(1f))
                MiniButton("保存") {
                    val bytes = content.toByteArray()
                    if (bytes.size > TEXT_PREVIEW_CAP) {
                        message = "文件超过 256 KB，拒绝在手机上编辑"
                    } else {
                        runCatching { editingFile.writeText(content) }
                            .onSuccess { message = "已保存"; refresh() }
                            .onFailure { message = it.message ?: "保存失败" }
                    }
                }
            }
            if (message.isNotEmpty()) Text(message, fontSize = 11.sp, color = WoodSoft)
            OutlinedTextField(
                value = content,
                onValueChange = { content = it },
                modifier = Modifier.fillMaxWidth().weight(1f),
                textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
            )
        }
        return
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                dir.removePrefix(root).ifEmpty { "/" },
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = WoodSoft,
                modifier = Modifier.weight(1f),
            )
            MiniButton("刷新") { refresh() }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            MiniButton("上传") { importLauncher.launch(arrayOf("*/*")) }
            MiniButton("从链接下") { urlOpen = true }
            MiniButton("新建目录") { mkdirText = ""; mkdirOpen = true }
            MiniButton("清过期日志") {
                val removed = runCatching { inst?.logs?.prune() }.getOrNull().orEmpty()
                message = if (removed.isEmpty()) "没有过期日志" else "已删 ${removed.size} 个旧日志文件"
                refresh()
            }
        }
        if (busy) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp, color = Wood)
                Spacer(Modifier.width(6.dp))
                Text("下载中", fontSize = 11.sp, color = WoodSoft)
            }
        }
        if (message.isNotEmpty()) {
            Text(message, fontSize = 11.sp, color = Rust, modifier = Modifier.padding(horizontal = 12.dp))
        }
        LazyColumn(Modifier.fillMaxSize()) {
            if (dir != root) {
                item {
                    FileRow(name = "..", detail = "上级目录", isDir = true, onOpen = {
                        dir = File(dir).parentFile?.absolutePath ?: root
                    }, onMore = null)
                }
            }
            items(entries, key = { it.absolutePath }) { f ->
                FileRow(
                    name = if (f.isDirectory) "${f.name}/" else f.name,
                    detail = if (f.isDirectory) "目录" else humanSize(f.length()),
                    isDir = f.isDirectory,
                    onOpen = {
                        if (f.isDirectory) {
                            dir = f.absolutePath
                        } else if (f.length() > TEXT_PREVIEW_CAP) {
                            message = "文件超过 256 KB，不在手机上打开"
                        } else {
                            runCatching { f.readText() }
                                .onSuccess { content = it; editing = f; message = "" }
                                .onFailure { message = "不是文本文件或读不出来" }
                        }
                    },
                    onMore = { actionTarget = f },
                )
            }
        }
    }

    // 条目操作：重命名 / 压缩 / 解压 / 导出 / 删除
    actionTarget?.let { f ->
        AlertDialog(
            onDismissRequest = { actionTarget = null },
            title = { Text(f.name, fontSize = 14.sp) },
            text = {
                Column {
                    ActionLine("重命名") { actionTarget = null; renameTarget = f; renameText = f.name }
                    ActionLine("压缩成 zip") {
                        actionTarget = null
                        runCatching {
                            val zip = File(dir, uniqueName(File(dir), "${f.name}.zip"))
                            Platform.compressToZip(f.absolutePath, zip.absolutePath)
                            message = "已压缩为 ${zip.name}"
                        }.onFailure { message = "压缩失败：${it.message}" }
                        refresh()
                    }
                    if (f.isFile && f.name.endsWith(".zip", true)) {
                        ActionLine("解压到当前目录") {
                            actionTarget = null
                            runCatching {
                                val target = File(dir, uniqueName(File(dir), f.nameWithoutExtension))
                                Platform.extractZip(f.absolutePath, target.absolutePath)
                                message = "已解压到 ${target.name}"
                            }.onFailure { message = "解压失败：${it.message}" }
                            refresh()
                        }
                    }
                    if (f.isFile) {
                        ActionLine("导出到手机") {
                            actionTarget = null
                            pendingExport = f
                            exportLauncher.launch(f.name)
                        }
                    }
                    ActionLine("删除", danger = true) {
                        actionTarget = null
                        runCatching {
                            if (f.isDirectory) f.deleteRecursively() else f.delete()
                        }.onFailure { message = "删除失败：${it.message}" }
                        refresh()
                    }
                }
            },
            confirmButton = { Text("关闭", fontSize = 12.sp, color = Wood, modifier = Modifier.clickable { actionTarget = null }) },
        )
    }

    renameTarget?.let { f ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("重命名", fontSize = 14.sp) },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    textStyle = LocalTextStyle.current.copy(fontSize = 12.sp),
                )
            },
            confirmButton = {
                Text("确定", fontSize = 12.sp, color = Wood, modifier = Modifier.clickable {
                    val name = renameText.trim()
                    if (name.isEmpty()) {
                        message = "名字不能为空"
                    } else {
                        runCatching {
                            Platform.rename(f.absolutePath, File(f.parentFile, name).absolutePath)
                            message = "已重命名为 $name"
                        }.onFailure { message = "重命名失败：${it.message}" }
                    }
                    renameTarget = null
                    refresh()
                })
            },
            dismissButton = { Text("取消", fontSize = 12.sp, color = WoodSoft, modifier = Modifier.clickable { renameTarget = null }) },
        )
    }

    if (mkdirOpen) {
        AlertDialog(
            onDismissRequest = { mkdirOpen = false },
            title = { Text("新建目录", fontSize = 14.sp) },
            text = {
                OutlinedTextField(
                    value = mkdirText,
                    onValueChange = { mkdirText = it },
                    singleLine = true,
                    label = { Text("目录名", fontSize = 11.sp) },
                    textStyle = LocalTextStyle.current.copy(fontSize = 12.sp),
                )
            },
            confirmButton = {
                Text("创建", fontSize = 12.sp, color = Wood, modifier = Modifier.clickable {
                    val name = mkdirText.trim()
                    if (name.isEmpty()) message = "名字不能为空"
                    else runCatching { Platform.mkdirs(File(dir, name).absolutePath); message = "已创建 $name" }
                        .onFailure { message = "创建失败：${it.message}" }
                    mkdirOpen = false
                    refresh()
                })
            },
            dismissButton = { Text("取消", fontSize = 12.sp, color = WoodSoft, modifier = Modifier.clickable { mkdirOpen = false }) },
        )
    }

    if (urlOpen) {
        AlertDialog(
            onDismissRequest = { urlOpen = false },
            title = { Text("从链接下载到当前目录", fontSize = 14.sp) },
            text = {
                Column {
                    OutlinedTextField(
                        value = urlText,
                        onValueChange = { urlText = it },
                        singleLine = true,
                        label = { Text("http(s) 直链", fontSize = 11.sp) },
                        textStyle = LocalTextStyle.current.copy(fontSize = 11.sp),
                    )
                    Text("插件、地图、jar 都能这么传", fontSize = 9.sp, color = WoodSoft)
                }
            },
            confirmButton = {
                Text("下载", fontSize = 12.sp, color = Wood, modifier = Modifier.clickable {
                    val url = urlText.trim()
                    urlOpen = false
                    if (!url.startsWith("http://") && !url.startsWith("https://")) {
                        message = "只支持 http/https 链接"
                    } else {
                        val name = uniqueName(File(dir), url.substringAfterLast('/').substringBefore('?').ifEmpty { "download.bin" })
                        val dest = File(dir, name)
                        busy = true
                        scope.launch {
                            runCatching {
                                HttpClientFactory.download(url, dest.absolutePath) { }
                                message = "已下载 $name"
                            }.onFailure { message = "下载失败：${it.message}" }
                            busy = false
                            refresh()
                        }
                    }
                })
            },
            dismissButton = { Text("取消", fontSize = 12.sp, color = WoodSoft, modifier = Modifier.clickable { urlOpen = false }) },
        )
    }
}

/** 同名文件不覆盖，自动加 (1)(2)。 */
private fun uniqueName(dir: File, name: String): String {
    if (!File(dir, name).exists()) return name
    val base = name.substringBeforeLast('.', name)
    val ext = if (name.contains('.')) "." + name.substringAfterLast('.') else ""
    var i = 1
    while (File(dir, "$base($i)$ext").exists()) i++
    return "$base($i)$ext"
}

/** 取 SAF 里文件的显示名。 */
private fun queryDisplayName(context: Context, uri: android.net.Uri): String? =
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()

@Composable
private fun ActionLine(text: String, danger: Boolean = false, onClick: () -> Unit) {
    Text(
        text,
        fontSize = 12.sp,
        color = if (danger) Rust else Ink,
        modifier = Modifier.fillMaxWidth().clickable { onClick() }.padding(vertical = 8.dp),
    )
}

@Composable
private fun FileRow(
    name: String,
    detail: String,
    isDir: Boolean,
    onOpen: () -> Unit,
    onMore: (() -> Unit)?,
) {
    Row(
        Modifier.fillMaxWidth().clickable { onOpen() }.padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(if (isDir) "▣" else "▢", fontSize = 13.sp, color = if (isDir) Wood else WoodSoft)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(name, fontSize = 13.sp, color = Ink, maxLines = 1)
            Text(detail, fontSize = 10.sp, color = WoodSoft)
        }
        if (onMore != null) MiniButton("操作") { onMore() }
    }
}

/** 把批量结果压成一句人话：成功几个、失败几个，失败原因最多列三条。 */
private fun summarize(verb: String, results: List<BatchResult>): String {
    if (results.isEmpty()) return "没有实例可$verb"
    val ok = results.count { it.ok }
    val failed = results.filterNot { it.ok }
    if (failed.isEmpty()) return "$verb 完成：$ok 个实例"
    val detail = failed.take(3).joinToString("；") { "${it.name}：${it.error ?: "未知原因"}" }
    val more = if (failed.size > 3) " 等 ${failed.size} 个" else ""
    return "$verb 完成 $ok 个，失败 ${failed.size} 个$more — $detail"
}

@Composable
private fun SmallAction(text: String, enabled: Boolean = true, danger: Boolean = false, onClick: () -> Unit) {
    val color = when {
        !enabled -> WoodSoft.copy(alpha = 0.4f)
        danger -> Rust
        else -> Wood
    }
    Box(
        Modifier.border(1.dp, color, RoundedCornerShape(0.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text(text, fontSize = 11.sp, color = color)
    }
}

@Composable
private fun MiniButton(text: String, danger: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.border(1.dp, if (danger) Rust else WoodSoft, RoundedCornerShape(0.dp))
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text(text, fontSize = 11.sp, color = if (danger) Rust else Wood)
    }
}

private fun humanSize(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> "${bytes / (1024L * 1024 * 1024)} GB"
    bytes >= 1024L * 1024 -> "${bytes / (1024L * 1024)} MB"
    bytes >= 1024L -> "${bytes / 1024} KB"
    else -> "$bytes B"
}

// ══════════════════════ 小组件 ══════════════════════

@Composable
private fun Bar(title: String, onBack: () -> Unit, trailing: @Composable (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "←",
            fontSize = 20.sp,
            color = Wood,
            modifier = Modifier.clickable { onBack() }.padding(horizontal = 8.dp),
        )
        Text(title, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Wood, modifier = Modifier.weight(1f))
        trailing?.invoke()
    }
}

@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label, fontSize = 11.sp) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    )
}

private fun InstanceState.label(): String = when (this) {
    InstanceState.STOPPED -> "已停止"
    InstanceState.STARTING -> "启动中"
    InstanceState.RUNNING -> "运行中"
    InstanceState.STOPPING -> "停止中"
    InstanceState.CRASHED -> "已崩溃"
}

@Composable
private fun InstanceState.color(): Color = when (this) {
    InstanceState.STOPPED -> WoodSoft
    InstanceState.STARTING -> MaterialTheme.colorScheme.tertiary
    InstanceState.RUNNING -> Grass
    InstanceState.STOPPING -> MaterialTheme.colorScheme.tertiary
    InstanceState.CRASHED -> Rust
}
