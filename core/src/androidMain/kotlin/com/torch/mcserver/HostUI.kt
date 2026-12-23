package com.torch.mcserver

import android.content.Context
import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

// 木牌风配色，与火把启动器一致。
// 跟随宿主 MaterialTheme，和启动器同一个皮肤，不自造深色科技风
private val Cream: Color @Composable get() = MaterialTheme.colorScheme.surfaceContainerLow
private val Wood: Color @Composable get() = MaterialTheme.colorScheme.primary
private val WoodSoft: Color @Composable get() = MaterialTheme.colorScheme.outline
private val Green: Color @Composable get() = MaterialTheme.colorScheme.primary
private val Red: Color @Composable get() = MaterialTheme.colorScheme.error

/** 开服界面状态，全部由 AAR 内部管理。 */
data class HostUiState(
    val cores: List<CoreCatalog.Core> = emptyList(),
    val versions: List<CoreCatalog.Version> = emptyList(),
    val builds: List<CoreCatalog.Build> = emptyList(),
    val selectedCore: CoreCatalog.Core? = null,
    val selectedVersion: CoreCatalog.Version? = null,
    val selectedBuild: CoreCatalog.Build? = null,
    val activeSource: CoreCatalog.Source = CoreCatalog.Source.FASTMIRROR,
    val name: String = "我的服务器",
    val eulaAccepted: Boolean = false,
    val busy: Boolean = false,
    val installed: Boolean = false,
    val running: Boolean = false,
    val message: String = "",
    /** 进入时扫描 TouchServer/instances 识别出的已有实例。 */
    val existingInstances: List<InstanceConfig> = emptyList(),
    /** 当前操作的实例：点已有实例时记 id，新建走 instanceId() 兜底。 */
    val activeInstanceId: String? = null,
)

/** 开服页 ViewModel —— AAR 内部持有 TorchServer 与全部业务逻辑。 */
class HostViewModel(
    context: Context,
    private val javaPathProvider: () -> String?,
) : ViewModel() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val prefs: SharedPreferences = context.getSharedPreferences("torch_host_cache", Context.MODE_PRIVATE)
    private val cacheJson = Json { ignoreUnknownKeys = true }
    val server: TorchServer by lazy {
        // 数据目录由 AAR 自己建：filesDir/TouchServer，每次进入自动检测。
        TorchServerAndroid.configureDataRoot(HostDataDir.resolve(context))
        TorchServer(scope)
    }

    private val _state = MutableStateFlow(HostUiState())
    val state: StateFlow<HostUiState> = _state.asStateFlow()

    init {
        // 进入开服工具即识别已有实例；目录由 HostDataDir.resolve 保证存在。
        refreshExistingInstances()
        restoreCachedCores()
        // 定时任务与 TPS/在线采集都在后台跑，以前只有 JVM 侧调过，安卓端等于没开。
        runCatching { server.startBackground() }
    }

    /** 读上次探测成功的核心列表缓存：避免每次进入都要重新点探测。 */
    private fun restoreCachedCores() {
        val text = prefs.getString("cores_json", null) ?: return
        try {
            val cores = cacheJson.decodeFromString<List<CoreCatalog.Core>>(text)
            val source = prefs.getString("active_source", null)
                ?.let { s -> CoreCatalog.Source.entries.firstOrNull { it.name == s } }
                ?: CoreCatalog.Source.FASTMIRROR
            if (cores.isNotEmpty()) {
                _state.value = _state.value.copy(
                    cores = cores, activeSource = source,
                    message = "已载入缓存 ${cores.size} 个核心（${source.label}），可重新探测刷新",
                )
            }
        } catch (_: Throwable) { /* 缓存损坏时静默丢弃，走重新探测 */ }
    }

    /** 探测成功后写缓存，下次进入直接可用。 */
    private fun cacheCores(cores: List<CoreCatalog.Core>, source: CoreCatalog.Source) {
        try {
            prefs.edit()
                .putString("cores_json", cacheJson.encodeToString(cores))
                .putString("active_source", source.name)
                .apply()
        } catch (_: Throwable) { /* 缓存失败不影响功能 */ }
    }

    /** 扫描 TouchServer/instances，刷新"已有实例"列表。 */
    fun refreshExistingInstances() {
        val list = try {
            server.registry.configs.value
        } catch (t: Throwable) {
            _state.value = _state.value.copy(message = "读取实例失败：${t.message ?: t.javaClass.simpleName}")
            return
        }
        _state.value = _state.value.copy(existingInstances = list)
    }

    /** 选中一个已有实例：回填名称、EULA 状态，标记为已安装并记住 id。 */
    fun selectExisting(config: InstanceConfig) {
        val eula = try {
            server.registry.get(config.id).properties.eulaAccepted()
        } catch (_: Throwable) {
            false
        }
        _state.value = _state.value.copy(
            name = config.name,
            activeInstanceId = config.id,
            installed = true,
            eulaAccepted = eula,
            running = false,
            message = "已选中实例：${config.name}（${config.version} · ${config.coreName}）",
        )
    }

    /** 加载核心列表：AAR 自动按 FastMirror → BMCL → PaperMC 探测。 */
    fun loadCores() {
        scope.launch {
            _state.value = _state.value.copy(busy = true, message = "正在探测下载源…")
            try {
                val cores = withContext(Dispatchers.IO) { server.catalog.listCores() }
                cacheCores(cores, server.catalog.activeSource)
                _state.value = _state.value.copy(
                    cores = cores,
                    activeSource = server.catalog.activeSource,
                    busy = false,
                    message = "已连接 ${server.catalog.activeSource.label}，共 ${cores.size} 个核心",
                )
            } catch (t: Throwable) {
                _state.value = _state.value.copy(
                    busy = false,
                    message = "加载核心失败：${t.message ?: t.javaClass.simpleName}",
                )
            }
        }
    }

    fun selectCore(core: CoreCatalog.Core) {
        _state.value = _state.value.copy(
            selectedCore = core, selectedVersion = null, selectedBuild = null,
            versions = emptyList(), builds = emptyList(), installed = false,
            message = "正在加载 ${core.name} 的版本…",
        )
        scope.launch {
            try {
                val versions = withContext(Dispatchers.IO) { server.catalog.listVersions(core) }
                _state.value = _state.value.copy(versions = versions, message = "${core.name} 共 ${versions.size} 个版本")
            } catch (t: Throwable) {
                _state.value = _state.value.copy(message = "加载版本失败：${t.message}")
            }
        }
    }

    fun selectVersion(version: CoreCatalog.Version) {
        val core = _state.value.selectedCore ?: return
        _state.value = _state.value.copy(
            selectedVersion = version, selectedBuild = null, builds = emptyList(),
            installed = false, message = "正在加载构建…",
        )
        scope.launch {
            try {
                val builds = withContext(Dispatchers.IO) { server.catalog.listBuilds(core, version.mcVersion) }
                _state.value = _state.value.copy(builds = builds, message = "共 ${builds.size} 个构建")
            } catch (t: Throwable) {
                _state.value = _state.value.copy(message = "加载构建失败：${t.message}")
            }
        }
    }

    fun selectBuild(build: CoreCatalog.Build) {
        _state.value = _state.value.copy(selectedBuild = build, installed = false, message = "已选构建 ${build.build}")
    }

    fun setName(name: String) { _state.value = _state.value.copy(name = name) }

    fun toggleEula() {
        val next = !_state.value.eulaAccepted
        _state.value = _state.value.copy(eulaAccepted = next)
        if (next && _state.value.installed) {
            targetInstanceId()?.let { server.acceptEula(it) }
        }
    }

    /** 当前要操作的实例 id：选了已有实例就用它的，否则按新建参数推导。 */
    private fun targetInstanceId(): String? {
        _state.value.activeInstanceId?.let { return it }
        val build = _state.value.selectedBuild ?: return null
        val slug = _state.value.name.trim().lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(20)
        return "$slug-${build.mcVersion}-${build.core}".lowercase().replace(Regex("[^a-z0-9-]+"), "-")
    }

    fun install() {
        val build = _state.value.selectedBuild
        if (build == null) {
            _state.value = _state.value.copy(message = "请先选核心、版本、构建")
            return
        }
        scope.launch {
            _state.value = _state.value.copy(busy = true, message = "下载服务端核心…")
            try {
                val installed = withContext(Dispatchers.IO) {
                    server.installFromBuild(
                        name = _state.value.name.trim(),
                        build = build,
                        maxMemoryMb = 1024,
                        javaPath = javaPathProvider(),
                    ) { progress ->
                        val done = progress.downloaded
                        val total = progress.total
                        _state.value = _state.value.copy(
                            message = if (total > 0) "下载中 $done / $total" else "下载中 ${done / 1024} KB",
                        )
                    }
                }
                // 用户可能在安装前就勾了 EULA；那时 installed=false 未落盘，
                // 现在实例真正建好了，按勾选状态补写，避免"勾了却启动不了"。
                val eulaOn = _state.value.eulaAccepted
                if (eulaOn) withContext(Dispatchers.IO) { server.acceptEula(installed.config.id) }
                refreshExistingInstances()
                _state.value = _state.value.copy(
                    busy = false, installed = true,
                    // 记住刚装好的实例 id，不再靠 name+build 反推——改名后反推会失配。
                    activeInstanceId = installed.config.id,
                    eulaAccepted = eulaOn,
                    message = if (eulaOn) "核心就绪，可以启动" else "核心就绪，同意 EULA 后可启动",
                )
            } catch (t: Throwable) {
                _state.value = _state.value.copy(busy = false, message = "安装失败：${t.message ?: t.javaClass.simpleName}")
            }
        }
    }

    fun start() {
        val id = targetInstanceId()
        if (id == null) {
            _state.value = _state.value.copy(message = "请先安装核心")
            return
        }
        scope.launch {
            _state.value = _state.value.copy(busy = true, message = "启动中…")
            try {
                withContext(Dispatchers.IO) { server.registry.get(id).start() }
                _state.value = _state.value.copy(busy = false, running = true, message = "服务端已启动，同 WiFi 下用手机 IP 连接")
            } catch (t: Throwable) {
                _state.value = _state.value.copy(busy = false, message = "启动失败：${t.message ?: t.javaClass.simpleName}")
            }
        }
    }

    fun stop() {
        val id = targetInstanceId() ?: return
        scope.launch {
            try {
                withContext(Dispatchers.IO) { server.registry.get(id).stop() }
                _state.value = _state.value.copy(running = false, message = "已停止")
            } catch (t: Throwable) {
                _state.value = _state.value.copy(message = "停止失败：${t.message}")
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        server.stopBackground()
    }
}

/** 下拉选择器（三个核心/版本/构建共用）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Picker(label: String, selected: String, options: List<String>, onPick: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = selected, onValueChange = {}, readOnly = true,
            label = { Text(label, fontSize = 12.sp) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier.fillMaxWidth().menuAnchor(),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEachIndexed { idx, opt ->
                DropdownMenuItem(text = { Text(opt, fontSize = 13.sp) }, onClick = {
                    onPick(idx); expanded = false
                })
            }
        }
    }
    Spacer(Modifier.height(8.dp))
}

/**
 * 开服界面入口 —— 火把启动器唯一需要调用的东西。
 *
 * 用法（火把侧）：
 *   TorchHostScreen(
 *       javaPath = { AppGraph.jre.javaBinaryFor(17)?.absolutePath },
 *       onBack = { /* 返回 */ },
 *   )
 *
 * 首次进入弹《本地开服用户协议》并申请电池白名单，全在 AAR 内闭环。
 * 数据目录 filesDir/TouchServer 由 AAR 自己解析，宿主不用也不能传。
 * 三层选择、三源探测、下载、JRE、进程管理、已有实例识别全在 AAR 内部。
 */
@Composable
fun TorchHostScreen(
    javaPath: () -> String?,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var agreed by remember { mutableStateOf(HostGate.agreed(context)) }
    var viewer by remember { mutableStateOf<Pair<String, String>?>(null) }
    val batteryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { /* 用户是否授权不阻塞流程，回到页面继续用即可 */ }

    // 协议阅读器盖在最上层；返回后弹窗状态原样保留。
    viewer?.let { (title, content) ->
        HostTextViewer(title = title, content = content, onBack = { viewer = null })
        return
    }

    // 已同意：进主界面。ViewModel 在此创建，init 里建目录、识别实例。
    if (agreed) {
        HostMainScreen(javaPath, onBack)
        return
    }

    // 未同意：三按钮协议弹窗。拒绝退出，同意才记录并申请电池白名单。
    HostAgreementDialog(
        onAgree = {
            HostGate.markAgreed(context)
            agreed = true
            HostGate.requestBatteryWhitelistIntent(context)?.let { batteryLauncher.launch(it) }
        },
        onRefuse = onBack,
        onOpenViewer = { viewer = "本地开服用户协议" to HostGate.AGREEMENT_TEXT },
    )
}

/** 开服主界面：协议门禁通过后才渲染。 */
@Composable
private fun HostMainScreen(
    javaPath: () -> String?,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val factory = remember(context, javaPath) {
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                HostViewModel(context, javaPath) as T
        }
    }
    val vm: HostViewModel = viewModel(factory = factory)
    val state by vm.state.collectAsState()
    var managing by remember { mutableStateOf(false) }

    // 管理界面与开服页共用同一个 TorchServer，实例状态不会两边打架
    if (managing) {
        TorchManageScreen(server = vm.server, javaPath = javaPath, onBack = { managing = false })
        return
    }

    Column(
        Modifier.fillMaxSize().background(Cream).verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", tint = Wood)
            }
            Text("手机开服", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Wood)
        }
        Text("核心 · 版本 · 构建由 AAR 自动探测三源", fontSize = 12.sp, color = WoodSoft)

        Spacer(Modifier.height(8.dp))
        Button(
            onClick = { managing = true },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = Green),
        ) { Text("进入实例管理（控制台 / 配置 / 插件 / 备份 / 玩家 / 任务 / 文件）", fontSize = 12.sp) }

        Spacer(Modifier.height(10.dp))
        Text("当前下载源：${state.activeSource.label}", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Green)

        // 进入时从 TouchServer/instances 识别出的实例，点一下就能接着开。
        if (state.existingInstances.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("已有服务端", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Wood)
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = { vm.refreshExistingInstances() }) {
                    Text("刷新", fontSize = 12.sp, color = WoodSoft)
                }
            }
            state.existingInstances.forEach { cfg ->
                val active = cfg.id == state.activeInstanceId
                Card(
                    modifier = Modifier.fillMaxWidth().clickable { vm.selectExisting(cfg) },
                    colors = CardDefaults.cardColors(
                        containerColor = if (active) Cream else MaterialTheme.colorScheme.surfaceContainerHigh,
                    ),
                    border = BorderStroke(1.dp, if (active) Green else WoodSoft),
                ) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Text(cfg.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Wood)
                        Text(
                            "${cfg.version} · ${cfg.coreName} · ${cfg.maxMemoryMb}MB",
                            fontSize = 12.sp, color = WoodSoft,
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
        }

        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = state.name, onValueChange = { vm.setName(it) },
            label = { Text("服务器名", fontSize = 12.sp) },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(10.dp))
        Picker("服务端核心", state.selectedCore?.name ?: "选择核心", state.cores.map { it.name }) {
            vm.selectCore(state.cores[it])
        }
        Picker("MC 版本", state.selectedVersion?.mcVersion ?: "选择版本", state.versions.map { it.mcVersion }) {
            vm.selectVersion(state.versions[it])
        }
        Picker("构建", state.selectedBuild?.build ?: "选择构建", state.builds.map { it.build }) {
            vm.selectBuild(state.builds[it])
        }

        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { vm.toggleEula() }) {
            Box(
                Modifier.size(18.dp)
                    .background(if (state.eulaAccepted) Green else Color.Transparent, RoundedCornerShape(4.dp))
                    .border(1.dp, Wood, RoundedCornerShape(4.dp)),
            )
            Spacer(Modifier.width(8.dp))
            Text("我已同意 Mojang EULA", fontSize = 13.sp, color = Wood)
        }

        Spacer(Modifier.height(12.dp))
        Button(onClick = { vm.loadCores() }, modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = Wood),
        ) { Text(if (state.cores.isEmpty()) "探测下载源 / 刷新核心" else "刷新核心列表") }

        Spacer(Modifier.height(8.dp))
        Button(onClick = { vm.install() }, enabled = state.selectedBuild != null && !state.busy,
            modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Wood),
        ) { Text("下载服务端核心") }

        Spacer(Modifier.height(8.dp))
        Button(onClick = { if (state.running) vm.stop() else vm.start() },
            enabled = state.installed && state.eulaAccepted && !state.busy,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = if (state.running) Red else Green),
        ) { Text(if (state.running) "停止服务器" else "启动服务器") }

        if (state.busy) {
            Spacer(Modifier.height(10.dp))
            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = Green)
        }
        if (state.message.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Text(state.message, fontSize = 13.sp, color = WoodSoft)
        }
        Spacer(Modifier.height(24.dp))
    }
}

/**
 * 《本地开服用户协议》弹窗——三按钮：拒绝 / 用户协议 / 同意。
 * 与联机大厅协议交互一致；协议全文用内置阅读器打开，返回后回到本弹窗。
 */
@Composable
private fun HostAgreementDialog(
    onAgree: () -> Unit,
    onRefuse: () -> Unit,
    onOpenViewer: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onRefuse,
        title = { Text("本地开服用户协议", color = Wood) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    HostGate.AGREEMENT_TEXT,
                    fontSize = 12.sp,
                    color = WoodSoft,
                )
            }
        },
        confirmButton = {
            Button(onClick = onAgree,
                colors = ButtonDefaults.buttonColors(containerColor = Wood),
            ) { Text("同意") }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onRefuse) { Text("拒绝", color = WoodSoft) }
                TextButton(onClick = onOpenViewer) { Text("用户协议", color = WoodSoft) }
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

/** 内置协议阅读器：本地字符串，零延迟；顶部返回与系统手势返回同一回调。 */
@Composable
private fun HostTextViewer(title: String, content: String, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    Column(
        Modifier.fillMaxSize().background(Cream),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", tint = Wood)
            }
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Wood)
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        ) {
            Text(content, fontSize = 13.sp, lineHeight = 22.sp, color = Wood)
            Spacer(Modifier.height(24.dp))
        }
    }
}
