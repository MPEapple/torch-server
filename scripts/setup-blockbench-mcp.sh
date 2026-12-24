#!/usr/bin/env bash
# 在 Linux 服务器上装 Blockbench MCP（无头路线 + 可选桌面路线）
#
# 用法：
#   bash setup-blockbench-mcp.sh headless        # 只装无头 stdio server，不需要图形界面
#   bash setup-blockbench-mcp.sh desktop         # 额外装 Blockbench 本体 + Xvfb 虚拟屏
#
# 无头路线直接读写 .bbmodel，不依赖 Blockbench 进程，适合低配机器。
# 桌面路线会拉起 Electron，显存/内存吃得凶，8G 机器只建议临时用。
set -euo pipefail

MODE="${1:-headless}"
ROOT="${BBMCP_ROOT:-/opt/blockbench-mcp}"
MODELS="${BBMCP_MODELS:-$ROOT/models}"

log() { printf '[bbmcp] %s\n' "$*"; }

need_node() {
  if command -v node >/dev/null 2>&1; then
    local v
    v="$(node -v | sed 's/v//;s/\..*//')"
    if [ "$v" -ge 20 ]; then log "node $(node -v) 可用"; return; fi
    log "node 版本偏低（$v），装 20.x"
  fi
  log "安装 Node.js 20"
  curl -fsSL https://deb.nodesource.com/setup_20.x | bash -
  apt-get install -y nodejs
}

install_headless() {
  mkdir -p "$ROOT" "$MODELS"
  cd "$ROOT"
  [ -f package.json ] || npm init -y >/dev/null
  # npm 的 github: 前缀会走 ssh://git@github.com，公网机器没配 key 直接 Permission denied；
  # 先经 gh-proxy 下 tarball 再本地装，另外把 git 的 ssh 地址改写到 https 兜底
  git config --global url."https://gh-proxy.com/https://github.com/".insteadOf "ssh://git@github.com/" || true
  git config --global url."https://gh-proxy.com/https://github.com/".insteadOf "git@github.com:" || true
  local tgz="$ROOT/bbmcp.tgz"
  curl -fL --retry 3 -m 180 -o "$tgz" \
    "${GH_PROXY:-https://gh-proxy.com/}https://github.com/jasonjgardner/blockbench-mcp-plugin/archive/refs/heads/main.tar.gz"
  npm install --no-audit --no-fund "$tgz"
  # 渲染走 WebGPU（Dawn），没有独显就靠 lavapipe 软件 Vulkan，不装会报 VK_ERROR_INCOMPATIBLE_DRIVER
  if [ "$(id -u)" = "0" ]; then
    apt-get install -y mesa-vulkan-drivers vulkan-tools >/dev/null || log "mesa-vulkan-drivers 装失败，渲染会不可用"
  fi
  log "工具清单："
  "$ROOT/node_modules/.bin/blockbench-mcp-headless" --list-tools 2>/dev/null | sed 's/^/  /'
  log "无头 server 就绪"
  cat > "$ROOT/mcp.json" <<JSON
{
  "mcpServers": {
    "blockbench": {
      "command": "npx",
      "args": ["-y", "github:jasonjgardner/blockbench-mcp-plugin", "--root", "$MODELS"]
    }
  }
}
JSON
  log "客户端配置写到 $ROOT/mcp.json"
}

install_desktop() {
  log "装 Blockbench 桌面版"
  apt-get update
  apt-get install -y xvfb libgtk-3-0 libnotify4 libnss3 libxss1 libxtst6 xdg-utils \
    libatspi2.0-0 libuuid1 libsecret-1-0 wget
  cd "$ROOT"
  if [ ! -f blockbench.AppImage ]; then
    wget -O blockbench.AppImage "https://github.com/JannisX11/blockbench/releases/latest/download/Blockbench_x86_64.AppImage"
    chmod +x blockbench.AppImage
    ./blockbench.AppImage --appimage-extract >/dev/null
  fi
  log "桌面版解包在 $ROOT/squashfs-root"
  cat > "$ROOT/start-blockbench.sh" <<'SH'
#!/usr/bin/env bash
# 虚拟屏里拉起 Blockbench；要看得见就接 VNC 到 :99
export DISPLAY=:99
Xvfb :99 -screen 0 1280x800x24 -nolisten tcp &
sleep 2
exec "$(dirname "$0")/squashfs-root/blockbench" --no-sandbox --disable-gpu
SH
  chmod +x "$ROOT/start-blockbench.sh"
  log "启动脚本：$ROOT/start-blockbench.sh"
  log "插件文件在 Blockbench 里用 File ▸ Plugins ▸ Load Plugin from URL 加载："
  log "  https://cdn.jsdelivr.net/npm/@anningui/blockbench-mcp/dist/blockbench_mcp.js"
}

need_node
install_headless
if [ "$MODE" = "desktop" ]; then install_desktop; fi
log "完成。模型目录：$MODELS"
