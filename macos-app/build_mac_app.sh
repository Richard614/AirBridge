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

echo "🔨 正在使用 Apple Swift 编译原生 macOS 应用 (arm64)..."
swiftc \
  -O \
  -swift-version 5 \
  -parse-as-library \
  -framework SwiftUI \
  -framework AppKit \
  -framework CoreImage \
  -framework UniformTypeIdentifiers \
  -o "$MACOS_DIR/AirBridgeMac" \
  "$SCRIPT_DIR/Sources/Models.swift" \
  "$SCRIPT_DIR/Sources/AppStore.swift" \
  "$SCRIPT_DIR/Sources/WebClientHtml.swift" \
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
  <key>CFBundleIdentifier</key>
  <string>com.airbridge.mac</string>
  <key>CFBundleInfoDictionaryVersion</key>
  <string>6.0</string>
  <key>CFBundleName</key>
  <string>灵犀隔空</string>
  <key>CFBundlePackageType</key>
  <string>APPL</string>
  <key>CFBundleShortVersionString</key>
  <string>1.1.0</string>
  <key>CFBundleVersion</key>
  <string>1</string>
  <key>LSMinimumSystemVersion</key>
  <string>13.0</string>
  <key>NSLocalNetworkUsageDescription</key>
  <string>灵犀隔空需要访问本地网络以发现并直连你的安卓手机和 iPhone。</string>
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

# Generate crisp macOS app icon (.icns) using sips + iconutil if available
python3 - <<PY
import struct, zlib
from pathlib import Path

w, h = 512, 512
rows = []
for y in range(h):
    row = bytearray([0])
    for x in range(w):
        # Rounded square mask
        r = 112
        dx = max(r - x, 0, x - (w - 1 - r))
        dy = max(r - y, 0, y - (h - 1 - r))
        if dx*dx + dy*dy > r*r:
            row.extend((0, 0, 0, 0))
            continue
        cx, cy = x - 256, y - 266
        d = (cx*cx + cy*cy) ** 0.5
        if (135 <= d <= 165 and y <= 345) or (75 <= d <= 105 and y <= 325) or d <= 32:
            row.extend((255, 255, 255, 255))
        else:
            t = (x + y) / (w + h)
            R = int(10 + 27 * t)
            G = int(132 - 33 * t)
            B = int(255 - 20 * t)
            row.extend((R, G, B, 255))
    rows.append(bytes(row))

raw = b"".join(rows)
def chunk(ct, data):
    c = ct + data
    return struct.pack(">I", len(data)) + c + struct.pack(">I", zlib.crc32(c) & 0xFFFFFFFF)
ihdr = struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0)
png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(raw, 6)) + chunk(b"IEND", b"")
Path("/tmp/airbridge_icon_512.png").write_bytes(png)
PY

ICONSET="/tmp/AirBridge.iconset"
rm -rf "$ICONSET"
mkdir -p "$ICONSET"
sips -z 16 16     /tmp/airbridge_icon_512.png --out "$ICONSET/icon_16x16.png" >/dev/null
sips -z 32 32     /tmp/airbridge_icon_512.png --out "$ICONSET/icon_16x16@2x.png" >/dev/null
sips -z 32 32     /tmp/airbridge_icon_512.png --out "$ICONSET/icon_32x32.png" >/dev/null
sips -z 64 64     /tmp/airbridge_icon_512.png --out "$ICONSET/icon_32x32@2x.png" >/dev/null
sips -z 128 128   /tmp/airbridge_icon_512.png --out "$ICONSET/icon_128x128.png" >/dev/null
sips -z 256 256   /tmp/airbridge_icon_512.png --out "$ICONSET/icon_128x128@2x.png" >/dev/null
sips -z 256 256   /tmp/airbridge_icon_512.png --out "$ICONSET/icon_256x256.png" >/dev/null
sips -z 512 512   /tmp/airbridge_icon_512.png --out "$ICONSET/icon_256x256@2x.png" >/dev/null
cp /tmp/airbridge_icon_512.png "$ICONSET/icon_512x512.png"
sips -z 1024 1024 /tmp/airbridge_icon_512.png --out "$ICONSET/icon_512x512@2x.png" >/dev/null
iconutil -c icns "$ICONSET" -o "$RES_DIR/AppIcon.icns" && plutil -replace CFBundleIconFile -string AppIcon "$CONTENTS/Info.plist"
rm -rf "$ICONSET" /tmp/airbridge_icon_512.png

codesign --force --deep --sign - "$APP_BUNDLE" >/dev/null 2>&1 || true

echo "✅ 原生 macOS 应用编译完成：$APP_BUNDLE"
