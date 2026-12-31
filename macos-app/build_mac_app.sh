#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
BUILD_DIR="$SCRIPT_DIR/build"
APP_NAME="灵犀隔空.app"
APP_BUNDLE="$BUILD_DIR/$APP_NAME"
CONTENTS="$APP_BUNDLE/Contents"
MACOS_DIR="$CONTENTS/MacOS"
RES_DIR="$CONTENTS/Resources"

rm -rf "$APP_BUNDLE"
mkdir -p "$MACOS_DIR" "$RES_DIR"

echo "🔨 正在使用 Apple Swift 编译原生 macOS 应用 (arm64, macOS 13.0+)..."
swiftc \
  -O \
  -target arm64-apple-macosx13.0 \
  -swift-version 5 \
  -parse-as-library \
  -framework SwiftUI \
  -framework AppKit \
  -framework CoreImage \
  -framework ImageIO \
  -framework CoreMedia \
  -framework CoreVideo \
  -framework ScreenCaptureKit \
  -framework IOKit \
  -framework UniformTypeIdentifiers \
  -o "$MACOS_DIR/AirBridgeMac" \
  "$SCRIPT_DIR/Sources/Models.swift" \
  "$SCRIPT_DIR/Sources/AppStore.swift" \
  "$SCRIPT_DIR/Sources/RemoteControlEngine.swift" \
  "$SCRIPT_DIR/Sources/RemoteTunnelManager.swift" \
  "$SCRIPT_DIR/Sources/WebClientHtml.swift" \
  "$SCRIPT_DIR/Sources/RemoteClientHtml.swift" \
  "$SCRIPT_DIR/Sources/NetworkEngine.swift" \
  "$SCRIPT_DIR/Sources/ContentView.swift" \
  "$SCRIPT_DIR/Sources/AirBridgeMacApp.swift"

cat > "$CONTENTS/Info.plist" <<'EOF'
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>CFBundleDevelopmentRegion</key>
  <string>zh_CN</string>
  <key>CFBundleDisplayName</key>
  <string>灵犀隔空</string>
  <key>CFBundleExecutable</key>
  <string>AirBridgeMac</string>
  <key>CFBundleIconFile</key>
  <string>AppIcon</string>
  <key>CFBundleIdentifier</key>
  <string>com.airbridge.mac</string>
  <key>CFBundleInfoDictionaryVersion</key>
  <string>6.0</string>
  <key>CFBundleName</key>
  <string>灵犀隔空</string>
  <key>CFBundlePackageType</key>
  <string>APPL</string>
  <key>CFBundleShortVersionString</key>
  <string>1.2.0</string>
  <key>CFBundleVersion</key>
  <string>2</string>
  <key>LSMinimumSystemVersion</key>
  <string>13.0</string>
  <key>NSLocalNetworkUsageDescription</key>
  <string>灵犀隔空需要访问本地网络以发现并直连你的安卓手机和 iPhone。</string>
  <key>NSScreenCaptureUsageDescription</key>
  <string>灵犀隔空需要屏幕录制权限，以便你在手机远程控制时实时查看 Mac 屏幕画面。</string>
  <key>NSBonjourServices</key>
  <array>
    <string>_airbridge._tcp</string>
    <string>_http._tcp</string>
  </array>
  <key>NSHighResolutionCapable</key>
  <true/>
</dict>
</plist>
EOF

# Generate valid AppIcon.icns directly (zero iconutil/sips dependency!)
python3 - "$RES_DIR/AppIcon.icns" <<'PY'
import struct, sys, zlib
from pathlib import Path

def render_png(size: int) -> bytes:
    rows = []
    r_rad = int(size * 0.22)
    cx0, cy0 = size * 0.5, size * 0.52
    for y in range(size):
        row = bytearray([0])
        for x in range(size):
            dx = max(r_rad - x, 0, x - (size - 1 - r_rad))
            dy = max(r_rad - y, 0, y - (size - 1 - r_rad))
            if dx*dx + dy*dy > r_rad*r_rad:
                row.extend((0, 0, 0, 0))
                continue
            cx, cy = x - cx0, y - cy0
            d = (cx*cx + cy*cy) ** 0.5
            s = size / 512.0
            if (135*s <= d <= 165*s and y <= 345*s) or (75*s <= d <= 105*s and y <= 325*s) or d <= 32*s:
                row.extend((255, 255, 255, 255))
            else:
                t = (x + y) / (2.0 * size)
                row.extend((int(10 + 27 * t), int(132 - 33 * t), int(255 - 20 * t), 255))
        rows.append(bytes(row))
    def chunk(ct, data):
        c = ct + data
        return struct.pack(">I", len(data)) + c + struct.pack(">I", zlib.crc32(c) & 0xFFFFFFFF)
    ihdr = struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(b"".join(rows), 6)) + chunk(b"IEND", b"")

p256 = render_png(256)
p512 = render_png(512)
body = b"ic08" + struct.pack(">I", len(p256) + 8) + p256 + b"ic09" + struct.pack(">I", len(p512) + 8) + p512
icns = b"icns" + struct.pack(">I", len(body) + 8) + body
Path(sys.argv[1]).write_bytes(icns)
PY

codesign --force --deep --sign - "$APP_BUNDLE" >/dev/null 2>&1 || true

echo "✅ 原生 macOS 应用编译完成：$APP_BUNDLE"
