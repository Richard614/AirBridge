# 灵犀隔空 · AirBridge (v1.2)

**一套面向 macOS + Windows + Android + iPhone 四端的私有无损隔空传输与 5G 远程控制套件。**

以常驻在线的 **macOS / Windows 原生桌面端** 为中枢，彻底解决 LocalSend 搜不到设备、系统 AirDrop 每次要点「所有人（10 分钟）」、手机挂 VPN 局域网断连，以及出门在外想用 5G 远程操控家里 Mac mini 和传文件的痛点。

> **一键下载最新安装包**：前往 [Releases (latest)](../../releases/latest)
> - **macOS (Apple Silicon)**：`AirBridge-macOS-arm64.zip`（或 `AirBridge-macOS.dmg`）
> - **Windows 10/11**：`AirBridge-Windows.exe`（免安装单文件绿色版，双击即用）
> - **Android 手机**：`AirBridge-latest.apk`
> - **iPhone / iPad**：**零安装免签名**，Safari 扫码打开并「添加到主屏幕」即用

---

## 核心特性

### 1. 四端无缝无损互传（Zero-Copy 零拷贝）
- **100% 字节级无损**：原图、HEIC/RAW、4K 视频与任意文档全程原始二进制流传输，**不做画质压缩、转码或 EXIF 裁剪**。
- **零副本不占硬盘**：macOS、Windows、Android 发送本地文件时均采用只读引用直传，不产生本地缓存副本；**删除传输记录绝不删除原文件**。
- **三端共享池 & 联络人免确认**：手机上传的文件原样保存在电脑 `下载/AirBridge`，同步出现在共享池，另一台手机可立刻领走存相册；传完可一键登记为「我的联络人」，置顶免确认。
- **多方式零配置发现**：
  - 局域网内支持 UDP 45876 广播 + Bonjour + **1 秒全网段并发扫描**，免输 IP 自动搜出电脑；
  - 跨网段/二级路由器时，安卓相机直接扫电脑左侧同一个二维码，点顶部 **「在 App 中打开」**（`airbridge://connect`）即可一键直连。
- **开着 VPN 也能双向收发**：安卓端内置 `MacHubSyncClient` 出站长连接（SSE），即使安卓开启限制入站的 VPN 代理，依然能稳定双向无损互传并自动存相册。
- **网址接力 & 剪贴板秒同步**：已登记设备发来的网页链接自动写入电脑剪贴板并弹开默认浏览器。

### 2. Mac mini 手机远程控制（支持局域网 & 5G 外网）
- **手机浏览器零安装直控（`/remote`）**：iPhone Safari 与 Android 均无需额外安装远控客户端。
- **三大操控模式**：
  - **🖥️ 看屏直控**：实时查看 Mac 画面（带实时鼠标指针），支持单击、双击、长按右键、拖拽模式、双指缩放/拖动细节、横屏全屏。
  - **🖱️ 精准触控板**：上半实时看屏、下半大面积触控板（单指移指针、单指轻点左键、双指轻点右键、双指滚轮、按住拖拽），轻松点准小按钮。
  - **🎛️ 快捷遥控器 & 中文输入**：音量滑块/静音、播放暂停/切歌、**唤醒屏幕 / 立即锁屏 / 关闭显示器 / 防休眠开关**、一键打开常用 Mac 软件、**中文/英文直接打字输入**与常用组合键（`⌘C/V/Z/A/W/Tab/Space`、方向键等）。
- **低延迟 + 高清晰度引擎**：
  - 基于原生 `ScreenCaptureKit` + 纯 C `ImageIO` 零 Metal 硬件编码（杜绝 Metal 显存/着色器缓存卡死）；
  - 单条 `TCP_NODELAY` 原生 **MJPEG 长连接推送** + **动静分离双阶段画质**（移动操作时极速轻帧跟手，停手 `0.4s` 自动补满血锐利帧；提供 `极速720p` / `智能超清(默认)` / `智能2.5K` / `原画无损 PNG` 四档）；
  - 顶部实时显示网络模式与往返延迟（`ms`），无人观看 8 秒后自动停采（0% CPU 占用）。

### 3. 5G 远程双向无损传输 & 远程控制（Tailscale 专网）
- **国内 5G 最佳方案（免费、永久固定地址、端到端加密）**：
  - 在 Mac mini 和手机各装一次免费 **Tailscale** 并登录同一账号，即可建立点对点 WireGuard 加密直连（国内移动/联通/电信 5G 下可自动 IPv6 P2P 直连，实测低延迟且跑满宽带上传，不经过任何海外中转）。
  - Mac 端「远程控制」页**自动识别本机 Tailscale IP（`100.x.x.x`）** 并生成永久不变的 5G 远控/传文件二维码；
  - 安卓端首页新增 **「5G 远程电脑」卡片**，绑定一次 Tailscale IP（或扫 Mac 端 Tailscale 码自动绑定），出门切 5G 即可直接双向无损传原图/4K 视频，并一键打开远程控制；
  - 同时兼容双栈 IPv6+IPv4 与备用 Cloudflare 隧道（适合海外网络或自定义固定域名）。

---

## 安全与隐私架构

- **6 位远控安全密码（PIN）+ 防爆破**：所有远程控制接口及所有外网/公网 IPv6/隧道访问（含文件接口）均强制 6 位 PIN 码验证（常量时间比对；单 IP 输错 5 次锁 60 秒，累计错 15 次全局锁 5 分钟；仅本机隧道才信任代理头，杜绝伪造 IP 绕过限流）。
- **`HttpOnly; SameSite=Strict` 会话 Cookie**：远控会话令牌不再暴露在 URL 参数或 `localStorage` 中。
- **零通配跨域 & 跨站防护（CSRF）**：macOS、Windows、Android 三端全面移除 `Access-Control-Allow-Origin: *`，增加 `X-Content-Type-Options: nosniff`、`X-Frame-Options: DENY`，并对所有 `POST` 及 `/api/remote/*` 严格执行同源 `Origin` 校验，阻断第三方网页攻击本机 `127.0.0.1`。
- **命令注入与链接安全**：macOS 通知改为 `osascript` `on run argv` 参数化调用（杜绝恶意文件名注入）；本地配置文件 `state.json` 权限锁定为 `0600`；仅对已登记联络人 / Tailscale / 已认证会话自动弹开网页，陌生访客链接只进记录供手动确认。
- **日常 5G 加密建议**：Tailscale 底层自带 WireGuard 端到端加密，出门用 5G 强烈建议始终走 Tailscale，不要在路由器对全网裸露明文 8766 IPv6 端口。

---

## 安装与首次使用提示（避坑指南）

### 1. macOS 端（Apple Silicon, macOS 13.0+）
- **方式 A（直接下载）**：前往 [Releases](../../releases/latest) 下载 `AirBridge-macOS-arm64.zip`（或 `.dmg`），解压将 **`灵犀隔空.app`** 拖入 `/Applications`（应用程序）。
  - **首次打开如提示「无法验证开发者」或「已损坏」**：这是未购买 Apple 99 美元/年开发者公证的正常提示，在终端运行一次即可放行：
    ```bash
    xattr -cr "/Applications/灵犀隔空.app"
    ```
- **方式 B（本机源码编译，约 12 秒）**：
  ```bash
  chmod +x macos-app/build_mac_app.sh && ./macos-app/build_mac_app.sh
  killall -9 AirBridgeMac 2>/dev/null || true; sleep 1; rm -rf "/Applications/灵犀隔空.app" && cp -R "macos-app/build/灵犀隔空.app" "/Applications/" && open "/Applications/灵犀隔空.app"
  ```
- **启用远程控制必做（一次性授权）**：
  1. 打开「灵犀隔空」→ 左侧 **「远程控制」** → 底部权限体检卡依次授权 **「屏幕录制」** 和 **「辅助功能」**；
  2. 勾完「屏幕录制」后请按 `⌘Q` 彻底退出再重新打开一次「灵犀隔空」即可生效；
  3. *(如覆盖升级新版后权限不生效，点权限体检卡里的 **「更新后权限失效？一键重置」** 重新勾选重启即可。)*
- **出门 5G 远控必做**：在「远程控制」页勾上 **「保持 Mac mini 不休眠」**，并在 Mac 和手机上装好 **Tailscale** 登录同一个账号。

### 2. Windows 端（Windows 10 / 11）
- 前往 [Releases](../../releases/latest) 下载 **`AirBridge-Windows.exe`**（独立单文件，无需安装运行库，双击即用）。
- **SmartScreen 蓝窗提示**：未购买商业代码签名证书的开源 `.exe` 首次运行会弹出「Windows 已保护你的电脑」，点击 **「更多信息」→「仍要运行」** 即可。
- **手机搜不到 Windows 电脑？**：点击软件左侧黄色的 **「手机搜不到？一键放行防火墙」** 按钮（自动放行 TCP 8766 和 UDP 45876），或者直接用安卓手机系统相机扫左侧二维码点「在 App 中打开」。
- 文件默认保存在 `%USERPROFILE%\Downloads\AirBridge`，关闭窗口自动缩入右下角托盘待命。

### 3. Android 端（如三星 Galaxy S25 Ultra）
- 在手机浏览器打开 [Releases](../../releases/latest) 下载 **`AirBridge-latest.apk`** 安装。
  - **三星 One UI 提示**：若被拦截，先在「设置 → 安全和隐私 → 自动拦截程序」临时关闭；跨版本更新若提示无法覆盖安装，先卸载旧版再装新版即可。
- **配置 5G 远程传输**：在首页 **「5G 远程电脑」** 卡片点配置，填入 Mac 端「远程控制」页显示的 Tailscale 永久 IP（如 `100.x.x.x`），出门开手机 Tailscale 即可 5G 双向无损互传与一键远控。
- **纯手机开热点直连（无电脑介入）**：如开启热点直接与 iPhone 互传，请在手机端临时关闭 VPN 并在二维码弹窗切换为「热点」网卡。

### 4. iPhone 端（零安装免签名）
- **局域网使用**：用系统相机扫电脑左侧二维码（或在 Safari 打开 `http://<电脑IP>:8766`），点底部分享 → **「添加到主屏幕」**。
- **5G 远程使用**：手机安装并打开 **Tailscale**（登录与 Mac 同一账号），Safari 打开 Mac 的永久地址 `http://100.x.x.x:8766/remote`（或 `http://100.x.x.x:8766`），同样「添加到主屏幕」，以后出门点图标即可秒连。
- *原片保留提示*：iPhone Safari 选相册图片时，点左下角 **「选项 → 格式选当前」** 可保留原始 HEIC 不被 iOS 转成 JPEG。

---

## 工程目录结构

```text
AirBridge/
├── .github/workflows/build-apk.yml       # GitHub Actions 云端自动构建 Android APK + Windows EXE
├── app/                                  # Android 原生工程 (Kotlin + Jetpack Compose)
│   └── src/main/java/com/airbridge/app/
│       ├── MainActivity.kt               # 入口、系统分享与 airbridge://connect 扫码直连
│       ├── data/ContactRepository.kt     # 联络人、零拷贝出站记录、5G 远程主机配置持久化
│       ├── net/HttpBridgeServer.kt       # 流式 HTTP/1.1 + SSE 服务端（同源防 CSRF）
│       ├── net/LanDiscoveryManager.kt    # UDP 45876 + NsdManager + 1 秒全网段扫描 + 5G 探测推送
│       ├── net/MacHubSyncClient.kt       # 出站 SSE 反向拉取客户端（兼容 VPN 与 5G 远程）
│       ├── net/MdnsResponder.kt          # Bonjour / mDNS 广播
│       ├── net/MediaSaver.kt             # 无损流式写入 Android 系统相册 / 下载目录
│       ├── service/AirBridgeService.kt   # 前台常驻保活服务
│       └── ui/AirBridgeScreen.kt         # 主界面（含 5G 远程传输与一键远控卡片）
├── macos-app/                            # macOS 原生工程 (SwiftUI + AppKit, arm64)
│   ├── build_mac_app.sh                  # 12 秒原生编译、纯 Python 生成图标并打包 灵犀隔空.app
│   └── Sources/
│       ├── AirBridgeMacApp.swift         # 应用入口与顶部菜单栏常驻
│       ├── ContentView.swift             # 隔空传输、远程控制控制台（Tailscale/IPv6/PIN/权限）、记录与设置
│       ├── NetworkEngine.swift           # IPv4+IPv6 双栈 HTTP/SSE/MJPEG 服务端、防 CSRF、PIN 安全网关
│       ├── RemoteControlEngine.swift     # ScreenCaptureKit + 纯 ImageIO 零 Metal 采屏、CGEvent 鼠键与系统控制
│       ├── RemoteTunnelManager.swift     # 备用 Cloudflare Tunnel 管理器
│       ├── AppStore.swift                # 零拷贝索引、0600 持久化、PIN 防爆破与全局锁定
│       ├── WebClientHtml.swift           # 内嵌零安装文件互传 PWA 网页
│       └── RemoteClientHtml.swift        # 内嵌零安装手机远程控制网页（看屏/触控板/遥控器/中文输入）
├── windows-app/                          # Windows 原生工程 (.NET 8 WinForms 单文件 EXE)
│   ├── AirBridgeWin.csproj               # win-x64 单文件自包含配置
│   ├── MainForm.cs                       # High-DPI 原生桌面 UI、拖拽、二维码、一键放行防火墙与托盘常驻
│   ├── NetworkEngine.cs                  # TCP HTTP/SSE 服务端、多网卡 UDP 发现与同源防 CSRF
│   ├── AppStore.cs                       # 零拷贝文件索引、联络人与三端共享池
│   └── WebClientHtml.cs                  # 内嵌零安装手机互传 PWA 网页
├── macos/                                # 轻量命令行版 Python 接收端与快捷发送脚本
└── preview_server.py                     # 零依赖本地联调预览服务器
```
