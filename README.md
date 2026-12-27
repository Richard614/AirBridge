# 灵犀隔空 (AirBridge)

**只在安卓端安装一个原生 App，即可让安卓与 iPhone、macOS 像 AirDrop 一样免配对、免确认、高速局域网互传文件/原图/视频/剪贴板。**

## 解决的核心痛点（对比 LocalSend 与系统 AirDrop）

1. **彻底告别「经常搜不到对方设备」**
   - 安卓端内置 **前台常驻保活服务（Foreground Service + WifiLock + MulticastLock）**。
   - 双层 **Bonjour / mDNS 广播**（原生响应 `http://airbridge.local:8765` + 系统 `NsdManager`）。iPhone 和 macOS 原生认识 `.local` 固定域名，即使路由器重新分配了 IP，或者切到手机个人热点，依然直连不失联。
2. **两台/多台自己的设备登记为「永久联络人」，再也不用手点 iPhone AirDrop「所有人」**
   - iPhone 和 macOS **完全不用安装第三方 App**，也完全不碰系统的隔空投送「所有人（10 分钟）」设置。
   - 首次扫码（或输入 6 位配对码）即可把你的 iPhone 和 Mac 同时登记为安卓端的 **「我的联络人」**，签发长效安全凭证并默认开启 **「免确认自动接收」**。
   - 以后随时直接互传，陌生未登记设备无法访问。

---

## 一、如何生成可安装的安卓 `.apk`

本工程是标准 **Android Studio / Gradle (Kotlin + Jetpack Compose)** 项目，支持两种出包方式：

### 方式 A：零配置云端自动编译（推荐，无需在本机装 Android Studio）
项目已内置 GitHub Actions 配置 [`.github/workflows/build-apk.yml`](.github/workflows/build-apk.yml)：
1. 将本目录推送到你的 GitHub 私有或公开仓库。
2. 打开仓库的 **Actions** 页面 → 运行 **Build AirBridge Android APK**。
3. 约 2 分钟后在 Artifacts 下载 **`AirBridge-Android-APK`**，解压得到 `app-debug.apk` 发到安卓安装即可。

### 方式 B：使用 Android Studio 本地编译
1. 在 macOS/Windows 安装 Android Studio，打开 `AirBridge` 目录。
2. 等待 Gradle Sync 完成，点击菜单 **Build → Build Bundle(s) / APK(s) → Build APK(s)**，或插上安卓手机直接点 **Run** 安装。

---

## 二、首次配对与日常使用指南

### 1. 首次登记你的 iPhone（仅需 10 秒）
1. 在安卓打开 **灵犀隔空**，点右上角二维码图标生成「首次配对二维码」。
2. 用 **iPhone 系统相机** 扫码打开 Safari，自动完成联络人登记。
3. （推荐）在 Safari 点底部分享按钮 → **「添加到主屏幕」**，桌面上会出现独立「灵犀隔空」图标，以后像原生 App 一样点开即直连。

### 2. 首次登记你的 macOS（仅需 10 秒）
1. 在 Mac 浏览器打开 `http://airbridge.local:8765`（或安卓上显示的局域网 IP），输入安卓上的 6 位配对码即可登记为联络人。
2. （推荐）在 Safari 顶部菜单点 **「文件 → 添加到程序坞」**，直接常驻 Mac 程序坞。
3. 在 Mac 页面里支持 **直接拖入文件/照片**，以及随时按 **`⌘V`** 粘贴截图或文字一键秒发给安卓！

### 3. 进阶：接入 iPhone / Mac 系统分享菜单（真 AirDrop 手感）
配对完成后，在页面底部展开 **「进阶配置」** 复制你的专属直传 URL（含联络人凭证）：
- **iPhone / macOS「快捷指令」**：新建快捷指令 → 开启「在共享表单中显示（接收图像、媒体、文件）」→ 添加动作 **「获取 URL 内容」** → 粘贴专属 URL，方法选 `POST`，请求体选 `文件`（快捷指令输入），标头加 `X-File-Name` = 名称。之后在相册选图 → 点分享 → 点指令名，后台直传安卓相册！
- **macOS 终端 / 访达右键脚本**：
  ```bash
  chmod +x macos/airbridge-send.sh
  ./macos/airbridge-send.sh --setup "粘贴你的专属直传URL"
  # 以后发送任意文件或剪贴板：
  ./macos/airbridge-send.sh ~/Desktop/photo.jpg ~/Desktop/report.pdf
  ./macos/airbridge-send.sh --clipboard
  ```

---

## 三、在 Mac 上立即本地预览体验（无需先编 APK）

项目自带零依赖的 Python 3 联调服务器，你可以立刻在 Mac 或同局域网的 iPhone 上体验完整的配对与收发界面：

```bash
python3 preview_server.py --port 8765
```
启动后终端会打印本机和局域网地址及 6 位配对码，直接用浏览器打开即可体验。
