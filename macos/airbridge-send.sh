#!/usr/bin/env bash
# 灵犀隔空 (AirBridge) macOS 一键隔空发送脚本
# 适用于 macOS 终端或「自动操作 / 快捷指令」访达右键快速操作：
#   用法 1（首次保存凭证）: ./airbridge-send.sh --setup "http://airbridge.local:8765/api/quick-upload?token=你的TOKEN"
#   用法 2（发送任意文件）: ./airbridge-send.sh photo.jpg video.mov document.pdf
#   用法 3（发送剪贴板）  : ./airbridge-send.sh --clipboard

set -euo pipefail

CONFIG_FILE="$HOME/.airbridge_mac_url"

if [[ "${1:-}" == "--setup" ]]; then
  if [[ -z "${2:-}" ]]; then
    echo "用法: $0 --setup \"<从灵犀隔空复制的快捷指令直传链接>\""
    exit 1
  fi
  echo "$2" > "$CONFIG_FILE"
  chmod 600 "$CONFIG_FILE"
  echo "✅ 已保存已登记联络人凭证到 $CONFIG_FILE"
  echo "以后直接运行: $0 <文件1> [文件2 ...]"
  exit 0
fi

if [[ ! -f "$CONFIG_FILE" ]]; then
  echo "❌ 尚未配置联络人凭证。"
  echo "请先在 Mac 浏览器打开 http://airbridge.local:8765 完成首次配对，复制「专属直传链接」后执行："
  echo "  $0 --setup \"粘贴的链接\""
  exit 1
fi

UPLOAD_URL="$(cat "$CONFIG_FILE")"
BASE_URL="${UPLOAD_URL%%/api/quick-upload*}"
TOKEN="${UPLOAD_URL#*token=}"

if [[ "${1:-}" == "--clipboard" ]]; then
  TEXT="$(pbpaste)"
  if [[ -z "$TEXT" ]]; then
    echo "剪贴板为空"
    exit 1
  fi
  curl -fsS -X POST "$BASE_URL/api/text" \
    -H "Content-Type: application/json" \
    -H "X-Contact-Token: $TOKEN" \
    -d "$(python3 -c 'import json,sys; print(json.dumps({"text": sys.stdin.read()}))' <<< "$TEXT")" >/dev/null
  echo "✅ 已将 Mac 剪贴板发送到安卓"
  exit 0
fi

if [[ $# -eq 0 ]]; then
  echo "用法: $0 <文件1> [文件2 ...]  或  $0 --clipboard"
  exit 1
fi

for FILE in "$@"; do
  if [[ ! -f "$FILE" ]]; then
    echo "⚠️ 跳过非文件项: $FILE"
    continue
  fi
  BASENAME="$(basename "$FILE")"
  ENCODED_NAME="$(python3 -c 'import urllib.parse,sys; print(urllib.parse.quote(sys.argv[1]))' "$BASENAME")"
  MIME="$(file --brief --mime-type "$FILE" 2>/dev/null || echo application/octet-stream)"
  echo "⚡ 正在发送: $BASENAME ..."
  curl -fsS -X POST "$UPLOAD_URL" \
    -H "X-File-Name: $ENCODED_NAME" \
    -H "X-Mime-Type: $MIME" \
    --data-binary "@$FILE" >/dev/null
  echo "✅ 已送达安卓: $BASENAME"
done
