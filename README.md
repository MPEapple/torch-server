# Torch Server

跨平台 Minecraft 服务器管理核心，参考 [MSLX](https://github.com/MSLTeam/MSLX) 的功能设计，用 **Kotlin Multiplatform** 实现。

**一份核心代码，两种产物：**

- 🖥️ **JVM 独立进程**（`java -jar`）：跑在 Linux 服务器上，自带轻量 HTTP 管理接口。
- 📱 **Android AAR**：火把启动器直接依赖，用于手机本地开服，零 JNI。

采用前后端解耦设计：本仓库是"核心与守护层"，Web/桌面面板可对接 HTTP API 自行实现。

## 许可

Apache License 2.0，另附 [LICENSE-AGENT](LICENSE-AGENT) 附加条款：未经书面许可，不得用代理（自动化或智能程序）参考、修改或衍生本作品。详见仓库根目录的两个文件。

## 功能清单

| 模块 | 能力 | 状态 |
|---|---|---|
| 实例管理 | 创建 / 配置 / 启动 / 停止 / 强杀 / 删除 / 多实例、端口冲突预检 | ✅ |
| 核心下载 | Vanilla / Paper / Spigot / Fabric / Forge / NeoForge / 基岩版，sha1 校验 | ✅ |
| 版本列表 | 拉取 Mojang 版本清单 | ✅ |
| 配置 | server.properties 可视化读写（未知项保留）、eula 需用户显式同意 | ✅ |
| 进程守护 | stdout/stderr 流、崩溃自动重启、优雅 stop | ✅ |
| 控制台 | 实时日志流、指令下发（say/list/stop…） | ✅ |
| 定时任务 | 标准 5 段 cron：重启 / 停止 / 备份 / 自定义指令 | ✅ |
| 备份 | zip 打包 / 恢复 / 索引 / 删除（防目录穿越）、每实例保留 N 份自动清旧 | ✅ |
| 玩家管理 | 白名单 / OP / 封禁（原生 JSON 读写）、按名字推导离线 UUID（md5 OfflinePlayer + v3 位） | ✅ |
| 监控 | TPS / 在线人数（日志解析）、CPU / 内存快照流 | ✅ |
| 控制台日志 | 按天落盘 `logs/console-yyyy-MM-dd.log`，7 天保留，单文件 4 MB 封顶 | ✅ |
| 批量操作 | `startAll()` / `stopAll()` 逐实例回传 `BatchResult`，单个失败不中断 | ✅ |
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
- `HostManageUi.kt` —— 实例管理，开服页点「进入实例管理」进入，与开服页共用同一个
  `TorchServer`，九个页签：控制台 / 状态 / 配置 / 插件 / 备份 / 玩家 / 任务 / 文件 / 穿透。
  状态页是 CPU、内存、在线人数、TPS 四条折线（1.5 秒一点，60 点窗口）；
  文件页可在实例目录内浏览、编辑文本（上限 256 KB）、删除；穿透页只落 `frp.json` 参数。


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
