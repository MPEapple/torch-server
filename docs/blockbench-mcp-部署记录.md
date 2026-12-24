# Blockbench MCP 部署记录（xiawei）

## 结论

无头 stdio server 在 8G 的 xiawei 上跑通了：建模、改模型、渲染出图都正常，不需要开 Blockbench 图形界面，不占显存。

## 落位

| 项 | 路径 |
| --- | --- |
| 安装目录 | `/opt/blockbench-mcp` |
| 模型目录 | `/opt/blockbench-mcp/models` |
| 可执行 | `/opt/blockbench-mcp/node_modules/.bin/blockbench-mcp-headless` |
| 客户端配置 | `/opt/blockbench-mcp/mcp.json` |
| 安装脚本 | `/opt/torch-tools/setup-blockbench-mcp.sh`（仓库 `scripts/setup-blockbench-mcp.sh`） |

`mcp.json`：

```json
{
  "mcpServers": {
    "blockbench": {
      "command": "/opt/blockbench-mcp/node_modules/.bin/blockbench-mcp-headless",
      "args": ["--root", "/opt/blockbench-mcp/models"]
    }
  }
}
```

## 踩到的两个坑

**1. `npm install github:...` 直接失败**

```
npm error command git ls-remote ssh://git@github.com/jasonjgardner/blockbench-mcp-plugin.git
npm error git@github.com: Permission denied (publickey).
```

npm 处理 `github:` 前缀时走的是 ssh 地址，公网机器没配 GitHub key 就必然被拒。改成先用 gh-proxy 下 tarball 再本地装：

```bash
curl -fL -o bbmcp.tgz \
  https://gh-proxy.com/https://github.com/jasonjgardner/blockbench-mcp-plugin/archive/refs/heads/main.tar.gz
npm install --no-audit --no-fund ./bbmcp.tgz
```

同时把 git 的 ssh 地址改写到 https 兜底（依赖里如果还有 git 依赖）：

```bash
git config --global url."https://gh-proxy.com/https://github.com/".insteadOf "ssh://git@github.com/"
```

**2. 渲染报 `VK_ERROR_INCOMPATIBLE_DRIVER`**

```
vkCreateInstance failed with VK_ERROR_INCOMPATIBLE_DRIVER
render: Dawn did not return a GPU adapter
```

渲染走 WebGPU（Dawn），要 Vulkan。装 Mesa 的软件实现就行：

```bash
apt-get install -y mesa-vulkan-drivers vulkan-tools
```

装完 `vulkaninfo --summary` 能看到两块设备：`Intel HD Graphics 620` 和 `llvmpipe`。这块 i5-7200U 的核显本来就能用，llvmpipe 是兜底。

## 验证结果

24 个工具全部可列：

```
bbmodel_info / outline / find_elements / get_node / list_textures / list_animations
sample_pose / validate / validate_animations
bbmodel_create / edit / add_texture / particle_effect / particle_pack
bbmodel_convert_legacy / export_bedrock_geometry / export_bedrock_animation
bbmodel_export_java_block / import_java_block / export_modded_entity
bbmodel_render / contact_sheet / web_url
blockbench_launch
```

端到端：建一个 `free` 格式模型，加 4 个 cube（手柄、头部、两侧火苗），渲染 512×512 透明底 PNG。

```
create: ok
edit:   ok（4 个 cube，revision 43ddf5fc82466ae3）
render: ok（833ms，5868 字节）
```

渲染产物见 `docs/images/torch_mcp_render.png`。

## 顺带修的：合盖休眠导致掉线

原配置 `/etc/systemd/logind.conf` 里写了 `HandleLidSwitch=ignore`，但 `systemd-logind` 从 12 月 14 号起没重载过，写得等于没写。日志证据：

```
Dec 23 01:34:08 Reached target Sleep
Dec 23 01:34:08 wlp2s0: state change: disconnected -> unmanaged (reason 'sleeping')
```

处理：

- `/etc/systemd/logind.conf.d/99-no-lid-sleep.conf`：三项合盖行为 ignore，`IdleAction=ignore`
- `systemctl mask sleep.target suspend.target hibernate.target hybrid-sleep.target`
- `/etc/NetworkManager/conf.d/99-wifi-powersave-off.conf`：`wifi.powersave = 2`
- `natfrp.service` 与 `cloudflared-torch.service` 加 `Restart=always` / `RestartSec=10`，断线自己回来
- `systemctl kill -s HUP systemd-logind` 让配置生效，不重启服务、不断 SSH

验证：盖子 `state: closed` 时 SSH 仍连着，四个 target 均 `masked`。
