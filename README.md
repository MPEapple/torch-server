# Torch Server

跨平台 Minecraft 服务器管理核心，用 **Kotlin Multiplatform** 实现：JVM 侧可独立跑，Android 侧打成 AAR 给火把启动器直接用。

**一份核心代码，两种产物：**

- 🖥️ **JVM 独立进程**（`java -jar`）：跑在 Linux 服务器上，自带轻量 HTTP 管理接口。
- 📱 **Android AAR**：火把启动器直接依赖，用于手机本地开服，零 JNI。

采用前后端解耦设计：本仓库是"核心与守护层"，Web/桌面面板可对接 HTTP API 自行实现。

## 许可

Apache License 2.0，另附 [LICENSE-AGENT](LICENSE-AGENT) 附加条款：未经书面许可，不得用代理（自动化或智能程序）参考、修改或衍生本作品。详见仓库根目录的两个文件。

## 功能清单

| 模块 | 能力 | 状态 |
|---|---|---|
| 实例管理 | 创建 / 复制（带配置不带存档）/ 启动 / 停止 / 强杀 / 删除 / 端口冲突预检 | ✅ |
| 核心下载 | Vanilla / Paper / Spigot / Fabric / Forge / NeoForge / 基岩版，sha1 校验 | ✅ |
| 服务端配置 | `server.properties` **全量约 60 项**，按基础/世界/玩家/性能/网络/安全/高级分组，带类型校验、范围、默认值、搜索、一键恢复默认；另有「原始键值」可改任意键、加自定义键，未知项原样保留 | ✅ |
| 运行参数 | 最大/最小内存、重启延迟、额外 JVM 与服务端参数、java 路径、崩溃自动重启、进服自动开服、EULA | ✅ |
| 进程守护 | stdout/stderr 流、崩溃自动重启、优雅 stop | ✅ |
| 控制台 | 实时日志流、级别筛选、关键词过滤、读盘载入当天末尾 200 行、指令下发、最近 12 条指令历史、list/tps/save-all/say 快捷按钮 | ✅ |
| 定时任务 | 5 段 cron + **事件触发**（实例启动后/停止后/崩溃后）、手动「跑一次」、执行记录（成败都留痕，落盘 `task-runs.json`，可查 40 条） | ✅ |
| 备份 | zip 打包 / 恢复 / 索引 / 删除（防目录穿越）/ **导出到手机**、每实例保留 N 份自动清旧、显示份数与总占用 | ✅ |
| 玩家管理 | 白名单 / OP / 封禁（原生 JSON 读写）、离线 UUID 推导、**在线玩家拉取（解析 `list` 回显）与踢人/给 OP** | ✅ |
| 监控 | TPS / 在线人数 / CPU / 内存快照流，状态页四条折线；**磁盘占用**（递归统计）、运行时长、内存上限、开关状态 | ✅ |
| 文件管理 | 浏览 / 编辑文本（≤256 KB）/ **上传（SAF 选文件）** / **从链接下载** / 新建目录 / 重命名 / **压缩** / **解压** / **导出到手机** / 删除 / 同名自动改名 | ✅ |
| 控制台日志 | 按天落盘 `logs/console-yyyy-MM-dd.log`，7 天保留，单文件 4 MB 封顶 | ✅ |
| 批量操作 | 全部启动 / 全部停止 / **批量指令广播**，逐实例回传 `BatchResult`，未运行的跳过并说明原因 | ✅ |
| 插件管理 | 扫描 / 安装 / 启停（`.jar` ↔ `.jar.disabled`）/ 删除，读 `paper-plugin.yml`、`plugin.yml`、`bungee.yml` | ✅ |
| FRP 配置 | 配置文件持久化（通用进程托管） | ✅ |
| HTTP 管理接口 | /health /api/instances /api/versions（JDK 内置 HttpServer） | ✅ |

### 明确不做（依赖外部服务、无法自研复刻）

- ❌ 内置 MEFRP / MSLFrp 等第三方内网穿透服务（账号/服务在别人手里）。
- FRP 仅提供"通用进程托管 + 配置文件管理"能力，用户可自行放置 `frpc` 二进制与配置。

## 构建

```bash
# JVM 独立可执行 JAR（含全部依赖）
./gradlew :core:fatJar
java -Dtorch.server.home=/var/lib/torch-server -jar core/build/libs/torch-server-0.1.0-all.jar --port 8080

# Android AAR
./gradlew :core:assembleRelease   # 产物 core/build/outputs/aar/
```

## JVM 独立进程用法

```bash
# 默认只监听 127.0.0.1，无需 token
java -jar torch-server-all.jar --port 8080

# 对外监听必须设置 token，否则拒绝启动
java -jar torch-server-all.jar --port 8080 --host 0.0.0.0 --token 你的密钥
# 也可用环境变量 TORCH_ADMIN_TOKEN
```

管理接口（除 `/health` 外，均需 `Authorization: Bearer <token>` 或 `X-Auth-Token` 头；
未设 token 时仅靠监听地址保护）：

- `GET  /health` — 健康检查
- `GET  /api/instances` — 所有实例快照
- `GET  /api/versions` — 可安装的 MC 版本
- `POST /api/instances/start`  body `{"id":"..."}` — 启动
- `POST /api/instances/stop`   body `{"id":"..."}` — 停止
- `POST /api/instances/command` body `{"id":"...","command":"say hi"}` — 下发指令

数据目录默认 `~/.torch-server`，可用 `-Dtorch.server.home=/path` 覆盖。目录结构：

```
<dataRoot>/
├── instances.json        # 实例配置
├── tasks.json            # 定时任务
├── backups/              # 备份 zip + 索引
└── instances/<id>/       # 各实例：instance.json / server.jar / server.properties / eula.txt / world / ...
```

Android 上 `<dataRoot>` 即 `filesDir/TouchServer`；每个实例目录内的 `instance.json` 是该实例的配置副本，进入开服工具时据此识别已有实例。

## Android 集成（火把）

AAR 自带两段界面，源码都在 `core/src/androidMain`：

- `HostUI.kt` —— 开服页（协议门禁 → 三源探测核心 → 下载 → 起停）。
- `HostManageUi.kt` —— 管理界面，开服页点「进入实例管理」进入，与开服页共用同一个 `TorchServer`。

管理界面的层级只有两层为主：

- **一级：主菜单**，按用途分区：开服（新建 / 实例管理）、运行（控制台 / 状态）、
  配置（服务端设置 / 启动参数 / 插件）、数据（文件 / 备份 / 玩家 / 计划任务）、
  网络（端口与地址 / 内网穿透）、系统（设置 / 关于）。
- **二级：功能页**。点进去直接到功能，实例相关的落在实例详情：一行业务分组标签
  （运行 / 配置 / 数据 / 网络）+ 一行具体功能，同屏切换不另开页；实例多于一个时点标题可切。
- **三级**只在页内下钻时出现：文件进子目录、备份点开某一条、玩家弹加白名单、任务看执行记录。

各功能页的内容：状态页是 CPU、内存、在线人数、TPS 四条折线（1.5 秒一点，60 点窗口），
另列磁盘占用与开关状态；文件页可浏览、编辑文本（上限 256 KB）、上传、从链接下载、
新建目录、重命名、压缩、解压、导出到手机、删除；服务端设置按规格表渲染全部
`server.properties`，另有原始键值模式（能改任意键、加自定义键、删键）；
启动参数管内存、JVM 与服务端参数、java 路径、自动重启与自动开服；
端口与地址页汇总监听端口、局域网怎么连、公网要走哪种方式；穿透页只落 `frp.json` 参数。

界面配色一律取宿主 `MaterialTheme.colorScheme`，不写死色值，深浅色跟随启动器。
文案按"说人话"写：短句、具体数字，不写"一站式 / 高效 / 助力"这类词。
不做保活：不挂前台服务、不发常驻通知，实例进程跟着 App 走，能活多久交给系统。
唯一保留的是首次进入的电池白名单跳转。


火把只加载一个入口，开服的一切（目录、下载、协议、阅读器、电池白名单、UI、实例识别）都在 AAR 内：

```kotlin
TorchHostScreen(
    javaPath = { AppGraph.jre.javaBinaryFor(17)?.absolutePath },
    onBack = { /* 返回 */ },
)
```

宿主不需要也不允许注入数据目录。AAR 把数据放在应用私有目录 `filesDir/TouchServer`，首次进入自动创建，每次进入自动检测；扫描 `TouchServer/instances/` 把已有服务端识别出来，配置随实例目录走（`instance.json`），存档不会因为索引丢失而"看不见"。

首次进入弹《本地开服用户协议》并申请电池白名单，同意状态用 SharedPreferences 存在 AAR 自己的命名空间里，不依赖宿主设置。

> Android 上 `ProcessBuilder` 能否 exec 取决于 ROM 与 SELinux；`javaPath` 由宿主提供，指向自带的 JRE bin/java。

## 设计原则

- **不吞异常**：所有失败以 `ServerException(code, message, cause)` 上抛，携带稳定 `ErrorCode`。
- **EULA 合规**：绝不自动同意，必须由宿主 UI 在用户明确同意后调用 `acceptEula()`。
- **安全**：备份解压防目录穿越；核心下载 sha1 校验。
- **可替换**：平台能力集中在 `Platform` expect/actual，JVM 与 Android 各自实现。
- **不照抄面板**：功能面对标面板工具（实例、控制台、文件、任务、备份、玩家、监控、批量），
  实现全部自写；多节点、Daemon、多用户权限属于别人生态里的东西，不做。

## 测试

`./gradlew :core:jvmTest`，77 例：配置规格校验、文件与目录统计、任务 cron 与事件触发、
备份保留策略、玩家离线 UUID、端口预检、实例复制、日志落盘与清理等。CI 见
`.github/workflows/build.yml`（只读权限，跑测试 + 打 AAR）。
