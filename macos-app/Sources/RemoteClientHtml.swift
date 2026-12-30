import Foundation

enum RemoteClientHtml {
    static let html: String = #"""
<!DOCTYPE html>
<html lang="zh-CN">
<head>
  <meta charset="UTF-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no, viewport-fit=cover" />
  <meta name="apple-mobile-web-app-capable" content="yes" />
  <meta name="apple-mobile-web-app-status-bar-style" content="black-translucent" />
  <meta name="apple-mobile-web-app-title" content="灵犀远控" />
  <meta name="theme-color" content="#0B1120" />
  <link rel="manifest" href="/manifest.webmanifest" />
  <link rel="apple-touch-icon" href="/apple-touch-icon.png" />
  <title>灵犀远控 · 远程控制 Mac</title>
  <style>
    :root {
      --bg: #090e1a; --surface: rgba(19, 28, 46, .94); --surface-2: rgba(30, 41, 59, .86);
      --border: rgba(148, 163, 184, .18); --text: #f1f5f9; --muted: #94a3b8;
      --accent: #0a84ff; --green: #30d158; --amber: #f59e0b; --red: #ff453a;
    }
    * { box-sizing: border-box; -webkit-tap-highlight-color: transparent; user-select: none; -webkit-user-select: none; }
    input, textarea { user-select: text; -webkit-user-select: text; }
    html, body {
      margin: 0; padding: 0; width: 100%; height: 100%;
      background: var(--bg); color: var(--text);
      font-family: -apple-system, BlinkMacSystemFont, "SF Pro Text", "PingFang SC", sans-serif;
      overscroll-behavior: none;
    }
    .hidden { display: none !important; }

    /* PIN Lock Screen */
    .lock-wrap {
      min-height: 100dvh; display: flex; align-items: center; justify-content: center;
      padding: max(20px, env(safe-area-inset-top)) 18px max(24px, env(safe-area-inset-bottom));
    }
    .lock-card {
      width: 100%; max-width: 390px; background: var(--surface); border: 1px solid var(--border);
      border-radius: 24px; padding: 24px 20px; display: flex; flex-direction: column; gap: 14px;
      box-shadow: 0 24px 64px rgba(0,0,0,.45);
    }
    .lock-icon {
      width: 56px; height: 56px; border-radius: 16px; margin: 0 auto;
      background: linear-gradient(135deg, #0a84ff, #4f46e5);
      display: grid; place-items: center; font-size: 26px;
    }
    .lock-title { text-align: center; font-size: 20px; font-weight: 800; margin: 0; }
    .lock-sub { text-align: center; font-size: 13px; color: var(--muted); line-height: 1.5; }
    .pin-input {
      width: 100%; text-align: center; letter-spacing: 8px; font-size: 26px; font-weight: 800;
      padding: 13px 14px; border-radius: 14px; border: 1px solid var(--border);
      background: var(--surface-2); color: var(--text); outline: none;
    }
    .pin-input:focus { border-color: var(--accent); box-shadow: 0 0 0 3px rgba(10,132,255,.22); }
    .err-msg { color: #ff6961; font-size: 12.5px; text-align: center; min-height: 18px; }

    /* Main Remote Layout */
    .shell {
      display: flex; flex-direction: column; height: 100dvh; max-width: 1000px; margin: 0 auto;
      padding-top: env(safe-area-inset-top); padding-bottom: env(safe-area-inset-bottom);
    }
    .topbar {
      display: flex; align-items: center; justify-content: space-between; gap: 8px;
      padding: 8px 12px; background: var(--surface); border-bottom: 1px solid var(--border);
      flex-shrink: 0;
    }
    .brand { display: flex; align-items: center; gap: 8px; min-width: 0; }
    .dot { width: 8px; height: 8px; border-radius: 50%; background: var(--amber); flex-shrink: 0; }
    .dot.ok { background: var(--green); box-shadow: 0 0 0 4px rgba(48,209,88,.22); }
    .brand-name { font-size: 14px; font-weight: 700; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
    .stat-pill {
      font-size: 11px; font-weight: 700; padding: 3px 8px; border-radius: 999px;
      background: rgba(10,132,255,.16); color: #60a5fa; white-space: nowrap;
    }
    .stat-pill.ext { background: rgba(48,209,88,.16); color: #4ade80; }
    .top-actions { display: flex; align-items: center; gap: 6px; flex-shrink: 0; }

    button, .btn {
      appearance: none; border: none; border-radius: 11px; padding: 8px 11px; font-size: 13px;
      font-weight: 600; cursor: pointer; text-decoration: none;
      display: inline-flex; align-items: center; justify-content: center; gap: 5px;
      background: var(--surface-2); color: var(--text); border: 1px solid var(--border);
    }
    button:active { transform: scale(.97); opacity: .9; }
    .primary { background: var(--accent); color: #fff; border-color: transparent; }
    .green { background: var(--green); color: #052e16; border-color: transparent; }
    .danger { background: rgba(255,69,58,.18); color: #ff6961; border-color: rgba(255,69,58,.35); }
    .active-btn { background: var(--accent); color: #fff; border-color: transparent; }
    .xs { padding: 5px 8px; font-size: 11.5px; border-radius: 8px; }

    /* Mode Nav */
    .mode-bar {
      display: flex; gap: 6px; padding: 7px 10px; background: rgba(15, 23, 42, .85);
      border-bottom: 1px solid var(--border); flex-shrink: 0; overflow-x: auto;
    }
    .mode-bar button, .mode-bar a { flex: 1; white-space: nowrap; padding: 7px 8px; font-size: 12.5px; }

    /* Screen Area */
    .main-area {
      flex: 1; min-height: 0; display: flex; flex-direction: column; overflow: hidden;
    }
    .screen-stage {
      position: relative; flex: 1; min-height: 180px; background: #020617;
      display: flex; align-items: center; justify-content: center; overflow: hidden;
      touch-action: none;
    }
    .screen-stage.compact { flex: 0 0 42%; min-height: 170px; border-bottom: 1px solid var(--border); }
    #screenImg {
      max-width: 100%; max-height: 100%; object-fit: contain; pointer-events: none;
      transform-origin: center center; will-change: transform; display: block;
    }
    .screen-overlay-msg {
      position: absolute; inset: 0; display: flex; flex-direction: column;
      align-items: center; justify-content: center; gap: 10px; padding: 20px; text-align: center;
      background: rgba(2, 6, 23, .82); color: var(--muted); font-size: 13.5px; z-index: 4;
    }
    .floating-tools {
      position: absolute; right: 10px; bottom: 10px; display: flex; gap: 6px; z-index: 5;
    }
    .floating-tools button {
      background: rgba(15,23,42,.82); backdrop-filter: blur(8px); -webkit-backdrop-filter: blur(8px);
      font-size: 11.5px; padding: 6px 9px;
    }
    .tap-ripple {
      position: absolute; width: 28px; height: 28px; border-radius: 50%;
      border: 2.5px solid #38bdf8; background: rgba(56,189,248,.24);
      transform: translate(-50%,-50%) scale(.4); pointer-events: none; z-index: 6;
      animation: rip .36s ease-out forwards;
    }
    @keyframes rip { to { transform: translate(-50%,-50%) scale(1.6); opacity: 0; } }

    /* Trackpad Area */
    .trackpad-wrap {
      flex: 1; min-height: 0; display: flex; flex-direction: column; padding: 10px 12px 6px; gap: 8px;
      background: var(--bg);
    }
    .trackpad-surface {
      flex: 1; min-height: 140px; border-radius: 18px; touch-action: none;
      background: radial-gradient(circle at 50% 45%, rgba(30,41,59,.9), rgba(15,23,42,.96));
      border: 1px solid rgba(148,163,184,.24);
      display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 4px;
      color: var(--muted); font-size: 12.5px; position: relative;
    }
    .tp-buttons { display: flex; gap: 8px; }
    .tp-buttons button { flex: 1; padding: 11px 6px; font-size: 13px; }

    /* Input & Shortcuts Footer */
    .input-dock {
      flex-shrink: 0; background: var(--surface); border-top: 1px solid var(--border);
      padding: 8px 10px; display: flex; flex-direction: column; gap: 7px;
    }
    .text-row { display: flex; gap: 6px; }
    .text-row input {
      flex: 1; min-width: 0; background: var(--surface-2); color: var(--text);
      border: 1px solid var(--border); border-radius: 10px; padding: 8px 10px; font-size: 14px; outline: none;
    }
    .key-strip {
      display: flex; gap: 6px; overflow-x: auto; padding-bottom: 2px;
      scrollbar-width: none;
    }
    .key-strip::-webkit-scrollbar { display: none; }
    .key-strip button {
      flex-shrink: 0; padding: 6px 10px; font-size: 12px; border-radius: 9px;
      background: rgba(30,41,59,.95);
    }

    /* Remote Control Panel Tab */
    .panel-scroll {
      flex: 1; overflow-y: auto; padding: 14px 14px 26px; display: flex; flex-direction: column; gap: 12px;
    }
    .card {
      background: var(--surface); border: 1px solid var(--border); border-radius: 18px; padding: 14px;
      display: flex; flex-direction: column; gap: 10px;
    }
    .card-title { font-size: 14px; font-weight: 700; display: flex; justify-content: space-between; align-items: center; }
    .grid-2 { display: grid; grid-template-columns: repeat(2, 1fr); gap: 8px; }
    .grid-3 { display: grid; grid-template-columns: repeat(3, 1fr); gap: 8px; }
    .grid-4 { display: grid; grid-template-columns: repeat(4, 1fr); gap: 8px; }
    .big-btn { padding: 13px 8px; flex-direction: column; gap: 4px; font-size: 12.5px; border-radius: 14px; }
    .big-btn .ic { font-size: 20px; }
    .vol-row { display: flex; align-items: center; gap: 10px; }
    .vol-row input[type=range] { flex: 1; accent-color: var(--accent); height: 28px; }
    .perm-warn {
      background: rgba(245, 158, 11, .14); border: 1px solid rgba(245, 158, 11, .35);
      color: #fcd34d; border-radius: 14px; padding: 11px 13px; font-size: 12.5px; line-height: 1.5;
    }

    /* Fullscreen Landscape tweak */
    .shell.fullscreen .topbar,
    .shell.fullscreen .mode-bar,
    .shell.fullscreen .input-dock { display: none; }
    .exit-fs-btn {
      position: fixed; top: max(12px, env(safe-area-inset-top)); left: 12px; z-index: 20;
      background: rgba(15,23,42,.82); backdrop-filter: blur(8px);
    }

    .toast {
      position: fixed; left: 50%; bottom: max(76px, env(safe-area-inset-bottom)); transform: translateX(-50%) translateY(14px);
      background: rgba(15,23,42,.96); color: #fff; padding: 9px 15px; border-radius: 999px;
      border: 1px solid var(--border); font-size: 12.5px; opacity: 0; pointer-events: none; transition: all .2s; z-index: 99;
    }
    .toast.show { opacity: 1; transform: translateX(-50%) translateY(0); }
  </style>
</head>
<body>
  <!-- PIN Lock View -->
  <div id="lockView" class="lock-wrap">
    <div class="lock-card">
      <div class="lock-icon">🖥️</div>
      <h1 class="lock-title">灵犀远控 · 安全验证</h1>
      <div class="lock-sub" id="lockSub">正在连接 Mac mini... 请输入 Mac 端「远程控制」页面显示的 6 位安全密码</div>
      <input id="pinInput" class="pin-input" type="password" inputmode="numeric" maxlength="16" placeholder="••••••" autocomplete="one-time-code" />
      <button id="unlockBtn" class="primary" style="padding:13px;font-size:15px;">解锁并连接 Mac</button>
      <div id="lockErr" class="err-msg"></div>
    </div>
  </div>

  <!-- Main Remote Shell -->
  <div id="appShell" class="shell hidden">
    <button id="exitFsBtn" class="exit-fs-btn xs hidden">✕ 退出全屏</button>

    <div class="topbar">
      <div class="brand">
        <span id="dot" class="dot"></span>
        <span id="macTitle" class="brand-name">Mac mini</span>
        <span id="netBadge" class="stat-pill">连接中</span>
      </div>
      <div class="top-actions">
        <button id="qualBtn" class="xs primary">智能超清</button>
        <button id="fsBtn" class="xs">全屏</button>
        <button id="logoutBtn" class="xs danger">锁定</button>
      </div>
    </div>

    <div class="mode-bar">
      <button id="tabScreen" class="active-btn">🖥️ 看屏直控</button>
      <button id="tabTrackpad">🖱️ 触控板</button>
      <button id="tabPanel">🎛️ 遥控器</button>
      <a class="btn" href="/">⚡ 传文件</a>
    </div>

    <div class="main-area">
      <!-- Live Screen Stage (visible in Screen & Trackpad modes) -->
      <div id="screenStage" class="screen-stage">
        <img id="screenImg" alt="Mac 屏幕画面" />
        <div id="screenMsg" class="screen-overlay-msg">
          <div>正在获取 Mac 实时画面...</div>
          <button id="wakeOverlayBtn" class="primary xs">☀️ 唤醒并重连画面</button>
        </div>
        <div class="floating-tools">
          <button id="dragModeBtn" title="单指拖拽模式">✋ 拖拽:关</button>
          <button id="resetZoomBtn" class="hidden">🔍 1x</button>
          <button id="rightClickFab">右键</button>
          <button id="wakeFab">☀️唤醒</button>
        </div>
      </div>

      <!-- Precision Trackpad (Trackpad Mode) -->
      <div id="trackpadWrap" class="trackpad-wrap hidden">
        <div id="trackpadSurface" class="trackpad-surface">
          <div style="font-size:15px;font-weight:700;color:var(--text);">精准无线触控板</div>
          <div>单指移动指针 · 单指轻点左键 · 双指轻点右键 · 双指上下滚动</div>
        </div>
        <div class="tp-buttons">
          <button id="tpLeft">左键单击</button>
          <button id="tpDrag">按住拖拽</button>
          <button id="tpRight">右键菜单</button>
          <button id="tpScrollUp">滚轮 ↑</button>
          <button id="tpScrollDown">滚轮 ↓</button>
        </div>
      </div>

      <!-- Quick Remote Panel (Panel Mode) -->
      <div id="panelView" class="panel-scroll hidden">
        <div id="permBanner" class="perm-warn hidden"></div>

        <div class="card">
          <div class="card-title">
            <span>🔊 音量与媒体控制</span>
            <span id="volLabel" style="font-size:12.5px;color:var(--muted);">50%</span>
          </div>
          <div class="vol-row">
            <button id="muteBtn" class="xs">🔇 静音</button>
            <input id="volSlider" type="range" min="0" max="100" value="50" />
            <button id="volUpBtn" class="xs">+8%</button>
          </div>
          <div class="grid-3">
            <button class="big-btn" data-media="prev"><span class="ic">⏮️</span><span>上一首</span></button>
            <button class="big-btn primary" data-media="play"><span class="ic">⏯️</span><span>播放 / 暂停</span></button>
            <button class="big-btn" data-media="next"><span class="ic">⏭️</span><span>下一首</span></button>
          </div>
        </div>

        <div class="card">
          <div class="card-title"><span>⚡ 电源、屏幕与防休眠</span></div>
          <div class="grid-2">
            <button id="btnWake" class="big-btn green"><span class="ic">☀️</span><span>唤醒屏幕</span></button>
            <button id="btnLock" class="big-btn"><span class="ic">🔒</span><span>立即锁屏</span></button>
            <button id="btnSleepDisp" class="big-btn"><span class="ic">🌙</span><span>关闭显示器</span></button>
            <button id="btnKeepAwake" class="big-btn"><span class="ic">☕</span><span id="keepAwakeTxt">防休眠: 关</span></button>
          </div>
          <button id="btnSwitchDisp" class="hidden" style="width:100%;">🖥️ 切换副屏 / 主屏</button>
        </div>

        <div class="card">
          <div class="card-title"><span>🚀 一键打开 Mac 常用软件</span></div>
          <div class="grid-4">
            <button class="big-btn" data-app="Finder"><span class="ic">📁</span><span>访达</span></button>
            <button class="big-btn" data-app="Safari"><span class="ic">🧭</span><span>Safari</span></button>
            <button class="big-btn" data-app="Chrome"><span class="ic">🌐</span><span>Chrome</span></button>
            <button class="big-btn" data-app="Terminal"><span class="ic">⌨️</span><span>终端</span></button>
            <button class="big-btn" data-app="WeChat"><span class="ic">💬</span><span>微信</span></button>
            <button class="big-btn" data-app="Music"><span class="ic">🎵</span><span>音乐</span></button>
            <button class="big-btn" data-app="ActivityMonitor"><span class="ic">📊</span><span>监视器</span></button>
            <button class="big-btn" data-app="Settings"><span class="ic">⚙️</span><span>设置</span></button>
          </div>
        </div>

        <div class="card">
          <div class="card-title"><span>⌨️ 常用系统组合键</span></div>
          <div class="grid-3">
            <button data-key="space" data-mods="cmd">⌘Space 聚焦</button>
            <button data-key="tab" data-mods="cmd">⌘Tab 切软件</button>
            <button data-key="q" data-mods="cmd">⌘Q 退出软件</button>
            <button data-key="w" data-mods="cmd">⌘W 关窗口</button>
            <button data-key="f11" data-mods="">显示桌面</button>
            <button data-key="4" data-mods="cmd,shift">⌘⇧4 截屏</button>
          </div>
        </div>
      </div>
    </div>

    <!-- Bottom Keyboard + Shortcuts Dock (visible in Screen & Trackpad modes) -->
    <div id="inputDock" class="input-dock">
      <div class="text-row">
        <input id="typeInput" type="text" placeholder="输入中文/英文直接打字到 Mac..." />
        <button id="sendTypeBtn" class="primary">输入</button>
        <button id="sendEnterBtn">输入+↵</button>
      </div>
      <div class="key-strip">
        <button data-key="enter" data-mods="">↵ 回车</button>
        <button data-key="backspace" data-mods="">⌫ 退格</button>
        <button data-key="escape" data-mods="">Esc</button>
        <button data-key="space" data-mods="">空格</button>
        <button data-key="tab" data-mods="">Tab</button>
        <button data-key="c" data-mods="cmd">⌘C</button>
        <button data-key="v" data-mods="cmd">⌘V</button>
        <button data-key="z" data-mods="cmd">⌘Z</button>
        <button data-key="a" data-mods="cmd">⌘A</button>
        <button data-key="w" data-mods="cmd">⌘W</button>
        <button data-key="tab" data-mods="cmd">⌘Tab</button>
        <button data-key="space" data-mods="cmd">⌘Space</button>
        <button data-key="up" data-mods="">↑</button>
        <button data-key="down" data-mods="">↓</button>
        <button data-key="left" data-mods="">←</button>
        <button data-key="right" data-mods="">→</button>
      </div>
    </div>
  </div>

  <div id="toast" class="toast"></div>

  <script>
  (() => {
    const $ = id => document.getElementById(id);
    const params = new URLSearchParams(location.search);
    const nextPath = params.get('next') || '';

    let rToken = localStorage.getItem('ab_remote_tok') || '';
    let mode = 'screen'; // 'screen' | 'trackpad' | 'panel'
    let isExternal = false;
    let isTailscale = false;
    let isIpv6Direct = false;
    let keepAwake = false;
    let displayCount = 1;
    let displayIndex = 0;

    // Quality presets: Smart Motion/Still Dual-Stage default (fast during motion + razor-sharp on still!)
    const QUALITIES = [
      { label: '极速720p', w: 1280, q: 74, smart: 1, fmt: 'jpg' },
      { label: '智能超清', w: 1920, q: 88, smart: 1, fmt: 'jpg' },
      { label: '智能2.5K', w: 2560, q: 92, smart: 1, fmt: 'jpg' },
      { label: '原画无损', w: 2560, q: 96, smart: 1, fmt: 'png' }
    ];
    let qIdx = Math.min(QUALITIES.length - 1, Math.max(0, parseInt(localStorage.getItem('ab_remote_q') || '1', 10)));
    $('qualBtn').textContent = QUALITIES[qIdx].label;

    // Persistent MJPEG push stream state
    let streaming = false;
    let streamReconnectTimer = null;
    let rttMs = 0;
    let rttTimer = null;

    // Screen zoom/pan state
    let zoom = 1;
    let panX = 0;
    let panY = 0;
    let dragMode = false;
    let tpDragHeld = false;

    function toast(msg) {
      const el = $('toast');
      el.textContent = msg;
      el.classList.add('show');
      clearTimeout(toast._t);
      toast._t = setTimeout(() => el.classList.remove('show'), 2200);
    }

    function authHeaders(extra) {
      return Object.assign({ 'Content-Type': 'application/json' }, rToken ? { 'X-Remote-Token': rToken } : {}, extra || {});
    }

    async function sendCmd(payload, showFeedback) {
      try {
        const res = await fetch('/api/remote/input', {
          method: 'POST',
          headers: authHeaders(),
          body: JSON.stringify(payload)
        });
        if (res.status === 401) {
          showLock('会话已过期，请重新输入 6 位密码');
          return null;
        }
        const d = await res.json().catch(() => ({ ok: false, error: `HTTP ${res.status}` }));
        const tip = d.message || d.error || (!res.ok ? `请求失败 (${res.status})` : '');
        if (showFeedback && tip && tip !== 'ok') toast(tip);
        return d;
      } catch (_) {
        if (showFeedback) toast('连接断开，请刷新页面或检查网络');
        return null;
      }
    }

    function stopStream() {
      streaming = false;
      clearTimeout(streamReconnectTimer);
      clearInterval(rttTimer);
      const img = $('screenImg');
      img.onload = null;
      img.onerror = null;
      img.removeAttribute('src');
    }

    function showLock(errText) {
      stopStream();
      $('appShell').classList.add('hidden');
      $('lockView').classList.remove('hidden');
      $('lockErr').textContent = errText || '';
      setTimeout(() => $('pinInput').focus(), 100);
    }

    function showApp() {
      $('lockView').classList.add('hidden');
      $('appShell').classList.remove('hidden');
      refreshInfo();
      startMjpegStream();
      startRttMonitor();
    }

    async function boot() {
      try {
        const res = await fetch('/api/remote/ping', { headers: rToken ? { 'X-Remote-Token': rToken } : {} });
        const d = await res.json();
        if (!d.ok) return showLock('无法连接 Mac 服务');
        isExternal = !!d.isExternal;
        isTailscale = !!d.isTailscale;
        isIpv6Direct = !!d.isIpv6Direct;
        $('macTitle').textContent = d.deviceName || 'Mac mini';
        const viaLabel = isIpv6Direct ? '已通过 5G 原生公网 IPv6 直连 ' : (isTailscale ? '已通过 5G 私有专网 (Tailscale) 连上 ' : (isExternal ? '已通过外网隧道连上 ' : '已发现局域网 '));
        $('lockSub').textContent = viaLabel + (d.deviceName || 'Mac') + '，请输入 6 位安全密码';
        $('qualBtn').textContent = QUALITIES[qIdx].label;
        if (d.authed) {
          if (nextPath && nextPath.startsWith('/')) { location.replace(nextPath); return; }
          showApp();
        } else {
          showLock('');
        }
      } catch (_) {
        showLock('连接 Mac 失败，请检查网络或确认 Mac 端已开启服务');
      }
    }

    async function submitPin() {
      const pin = $('pinInput').value.trim();
      if (pin.length < 4) { $('lockErr').textContent = '请输入 Mac 端显示的 6 位数字密码'; return; }
      $('unlockBtn').disabled = true;
      $('lockErr').textContent = '';
      try {
        const res = await fetch('/api/remote/auth', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ pin })
        });
        const d = await res.json();
        if (res.ok && d.ok && d.token) {
          rToken = d.token;
          localStorage.setItem('ab_remote_tok', rToken);
          $('pinInput').value = '';
          $('macTitle').textContent = d.deviceName || 'Mac mini';
          if (nextPath && nextPath.startsWith('/')) { location.replace(nextPath); return; }
          showApp();
        } else {
          $('lockErr').textContent = d.error || '密码错误';
        }
      } catch (_) {
        $('lockErr').textContent = '请求失败，请检查网络';
      } finally {
        $('unlockBtn').disabled = false;
      }
    }

    async function refreshInfo() {
      try {
        const res = await fetch('/api/remote/info', { headers: authHeaders() });
        if (res.status === 401) { showLock('验证已失效，请重新输入密码'); return; }
        const d = await res.json();
        if (!d.ok) return;
        $('macTitle').textContent = d.deviceName || 'Mac mini';
        $('volSlider').value = d.volume;
        $('volLabel').textContent = d.muted ? '已静音' : (d.volume + '%');
        keepAwake = !!d.keepAwake;
        $('keepAwakeTxt').textContent = keepAwake ? '防休眠: 开' : '防休眠: 关';
        $('btnKeepAwake').classList.toggle('active-btn', keepAwake);
        displayCount = d.displayCount || 1;
        displayIndex = d.displayIndex || 0;
        $('btnSwitchDisp').classList.toggle('hidden', displayCount <= 1);
        $('btnSwitchDisp').textContent = `🖥️ 切换屏幕（当前 ${displayIndex + 1}/${displayCount}）`;

        const warns = [];
        if (!d.hasScreenRecording) warns.push('• Mac 尚未授权「屏幕录制」，画面可能无法显示');
        if (!d.hasAccessibility) warns.push('• Mac 尚未授权「辅助功能」，鼠标/键盘控制暂不可用');
        if (warns.length) {
          $('permBanner').innerHTML = '<strong>请在 Mac 端完成一次性授权：</strong><br/>' + warns.join('<br/>');
          $('permBanner').classList.remove('hidden');
        } else {
          $('permBanner').classList.add('hidden');
        }
      } catch (_) {}
    }

    function startMjpegStream() {
      clearTimeout(streamReconnectTimer);
      if (mode === 'panel' || document.hidden) {
        stopStream();
        return;
      }
      streaming = true;
      const q = QUALITIES[qIdx];
      const img = $('screenImg');
      const url = `/api/remote/stream?w=${q.w}&q=${q.q}&smart=${q.smart}&fmt=${q.fmt}&rtoken=${encodeURIComponent(rToken)}&ts=${Date.now()}`;
      img.onload = () => {
        $('screenMsg').classList.add('hidden');
        updateBadge(true);
      };
      img.onerror = async () => {
        if (!streaming) return;
        updateBadge(false);
        // Check why stream broke (auth vs permission vs network)
        try {
          const r = await fetch(`/api/remote/info`, { headers: authHeaders() });
          if (r.status === 401) { showLock('验证已失效，请重新输入密码'); return; }
          const info = await r.json().catch(() => ({}));
          if (info.captureError) {
            $('screenMsg').classList.remove('hidden');
            $('screenMsg').firstElementChild.textContent = info.captureError;
          }
        } catch (_) {}
        streamReconnectTimer = setTimeout(() => { if (streaming) startMjpegStream(); }, 1800);
      };
      img.src = url;
    }

    function startRttMonitor() {
      clearInterval(rttTimer);
      const probe = async () => {
        if (!streaming || document.hidden) return;
        const t0 = performance.now();
        try {
          const r = await fetch('/api/remote/ping', { cache: 'no-store' });
          if (r.ok) {
            rttMs = Math.round(performance.now() - t0);
            updateBadge(true);
          }
        } catch (_) {
          updateBadge(false);
        }
      };
      probe();
      rttTimer = setInterval(probe, 4000);
    }

    document.addEventListener('visibilitychange', () => {
      if (document.hidden) {
        clearTimeout(streamReconnectTimer);
        if (streaming) { $('screenImg').removeAttribute('src'); }
      } else if (!$('appShell').classList.contains('hidden') && mode !== 'panel') {
        startMjpegStream();
      }
    });

    function updateBadge(ok) {
      $('dot').className = ok ? 'dot ok' : 'dot';
      const b = $('netBadge');
      b.className = (isIpv6Direct || isTailscale || isExternal) ? 'stat-pill ext' : 'stat-pill';
      if (!ok) { b.textContent = '重连中...'; return; }
      const prefix = isIpv6Direct ? '5G直连IPv6' : (isTailscale ? '5G专网' : (isExternal ? '外网隧道' : '局域网'));
      b.textContent = rttMs > 0 ? `${prefix} · ${rttMs}ms` : `${prefix} · 在线`;
    }

    function setMode(m) {
      const prev = mode;
      mode = m;
      $('tabScreen').classList.toggle('active-btn', m === 'screen');
      $('tabTrackpad').classList.toggle('active-btn', m === 'trackpad');
      $('tabPanel').classList.toggle('active-btn', m === 'panel');

      $('screenStage').classList.toggle('hidden', m === 'panel');
      $('screenStage').classList.toggle('compact', m === 'trackpad');
      $('trackpadWrap').classList.toggle('hidden', m !== 'trackpad');
      $('panelView').classList.toggle('hidden', m !== 'panel');
      $('inputDock').classList.toggle('hidden', m === 'panel');
      if (m === 'panel') {
        stopStream();
        refreshInfo();
      } else {
        applyZoom();
        if (prev === 'panel' || !streaming) startMjpegStream();
      }
    }

    // ---- Zoom / Pan + Direct Touch on Screen ----
    function applyZoom() {
      zoom = Math.max(1, Math.min(3.5, zoom));
      if (zoom <= 1.02) { zoom = 1; panX = 0; panY = 0; }
      $('screenImg').style.transform = `translate(${panX}px, ${panY}px) scale(${zoom})`;
      $('resetZoomBtn').classList.toggle('hidden', zoom <= 1.02);
      if (zoom > 1.02) $('resetZoomBtn').textContent = `🔍 ${zoom.toFixed(1)}x`;
    }

    function clientToNormalized(clientX, clientY) {
      const rect = $('screenImg').getBoundingClientRect();
      if (rect.width < 10 || rect.height < 10) return null;
      const nx = (clientX - rect.left) / rect.width;
      const ny = (clientY - rect.top) / rect.height;
      if (nx < 0 || nx > 1 || ny < 0 || ny > 1) return null;
      return { nx, ny };
    }

    function showRipple(clientX, clientY) {
      const stage = $('screenStage');
      const sr = stage.getBoundingClientRect();
      const dot = document.createElement('div');
      dot.className = 'tap-ripple';
      dot.style.left = (clientX - sr.left) + 'px';
      dot.style.top = (clientY - sr.top) + 'px';
      stage.appendChild(dot);
      setTimeout(() => dot.remove(), 380);
    }

    const stage = $('screenStage');
    let stStartX = 0, stStartY = 0, stMoved = false, stStartTime = 0, stLongTimer = null, stLongFired = false;
    let stLastTapTime = 0, stLastTapX = 0, stLastTapY = 0;
    let pinchDist0 = 0, pinchZoom0 = 1, panStartX = 0, panStartY = 0, twoFingerStartY = 0, lastMoveSent = 0;

    stage.addEventListener('touchstart', e => {
      if (e.target.closest('button')) return;
      e.preventDefault();
      clearTimeout(stLongTimer);
      stLongFired = false;

      if (e.touches.length === 2) {
        const dx = e.touches[0].clientX - e.touches[1].clientX;
        const dy = e.touches[0].clientY - e.touches[1].clientY;
        pinchDist0 = Math.hypot(dx, dy);
        pinchZoom0 = zoom;
        panStartX = panX;
        panStartY = panY;
        stStartX = (e.touches[0].clientX + e.touches[1].clientX) / 2;
        stStartY = (e.touches[0].clientY + e.touches[1].clientY) / 2;
        twoFingerStartY = stStartY;
        stMoved = true;
        return;
      }

      if (e.touches.length === 1) {
        const t = e.touches[0];
        stStartX = t.clientX;
        stStartY = t.clientY;
        panStartX = panX;
        panStartY = panY;
        stMoved = false;
        stStartTime = Date.now();

        if (dragMode) {
          const p = clientToNormalized(t.clientX, t.clientY);
          if (p) sendCmd({ type: 'down', button: 'left', nx: p.nx, ny: p.ny });
        } else {
          stLongTimer = setTimeout(() => {
            if (!stMoved) {
              stLongFired = true;
              const p = clientToNormalized(stStartX, stStartY);
              if (p) {
                showRipple(stStartX, stStartY);
                if (navigator.vibrate) navigator.vibrate(25);
                sendCmd({ type: 'click', button: 'right', count: 1, nx: p.nx, ny: p.ny });
                toast('右键点击');
              }
            }
          }, 460);
        }
      }
    }, { passive: false });

    stage.addEventListener('touchmove', e => {
      if (e.target.closest('button')) return;
      e.preventDefault();

      if (e.touches.length === 2 && pinchDist0 > 0) {
        const dx = e.touches[0].clientX - e.touches[1].clientX;
        const dy = e.touches[0].clientY - e.touches[1].clientY;
        const dist = Math.hypot(dx, dy);
        const midX = (e.touches[0].clientX + e.touches[1].clientX) / 2;
        const midY = (e.touches[0].clientY + e.touches[1].clientY) / 2;

        if (Math.abs(dist - pinchDist0) > 16 || zoom > 1.05) {
          zoom = pinchZoom0 * (dist / pinchDist0);
          panX = panStartX + (midX - stStartX);
          panY = panStartY + (midY - stStartY);
          applyZoom();
        } else {
          const scrollDy = (midY - twoFingerStartY) * 2.2;
          if (Math.abs(scrollDy) >= 8) {
            twoFingerStartY = midY;
            sendCmd({ type: 'scroll', dx: 0, dy: Math.round(scrollDy) });
          }
        }
        return;
      }

      if (e.touches.length === 1) {
        const t = e.touches[0];
        const dist = Math.hypot(t.clientX - stStartX, t.clientY - stStartY);
        if (dist > 8) {
          stMoved = true;
          clearTimeout(stLongTimer);
        }
        if (dragMode) {
          const now = Date.now();
          if (now - lastMoveSent > 45) {
            lastMoveSent = now;
            const p = clientToNormalized(t.clientX, t.clientY);
            if (p) sendCmd({ type: 'move', nx: p.nx, ny: p.ny });
          }
        } else if (zoom > 1.05 && stMoved) {
          panX = panStartX + (t.clientX - stStartX);
          panY = panStartY + (t.clientY - stStartY);
          applyZoom();
        }
      }
    }, { passive: false });

    stage.addEventListener('touchend', e => {
      if (e.target.closest('button')) return;
      clearTimeout(stLongTimer);
      if (e.touches.length > 0) return;

      if (dragMode) {
        const t = e.changedTouches[0];
        const p = clientToNormalized(t.clientX, t.clientY);
        sendCmd({ type: 'up', button: 'left', ...(p || {}) });
        return;
      }

      if (!stMoved && !stLongFired && e.changedTouches.length === 1) {
        const t = e.changedTouches[0];
        const p = clientToNormalized(t.clientX, t.clientY);
        if (p) {
          const now = Date.now();
          const isDouble = (now - stLastTapTime < 300) && Math.hypot(t.clientX - stLastTapX, t.clientY - stLastTapY) < 36;
          stLastTapTime = now; stLastTapX = t.clientX; stLastTapY = t.clientY;
          showRipple(t.clientX, t.clientY);
          sendCmd({ type: 'click', button: 'left', count: isDouble ? 2 : 1, nx: p.nx, ny: p.ny });
        }
      }
    });

    // Desktop mouse fallback for testing in browser
    stage.addEventListener('click', e => {
      if (e.target.closest('button') || 'ontouchstart' in window) return;
      const p = clientToNormalized(e.clientX, e.clientY);
      if (p) {
        showRipple(e.clientX, e.clientY);
        sendCmd({ type: 'click', button: 'left', count: 1, nx: p.nx, ny: p.ny });
      }
    });

    // ---- Precision Trackpad Gestures ----
    const tp = $('trackpadSurface');
    let tpLastX = 0, tpLastY = 0, tpMoved = false, tpMaxTouches = 0, tpAccumDx = 0, tpAccumDy = 0, tpLastFlush = 0;

    function flushTrackpadMove() {
      if (Math.abs(tpAccumDx) < 0.5 && Math.abs(tpAccumDy) < 0.5) return;
      const dx = Math.round(tpAccumDx * 1.85);
      const dy = Math.round(tpAccumDy * 1.85);
      tpAccumDx = 0; tpAccumDy = 0;
      if (dx !== 0 || dy !== 0) sendCmd({ type: 'move_rel', dx, dy });
    }

    tp.addEventListener('touchstart', e => {
      e.preventDefault();
      tpMaxTouches = Math.max(tpMaxTouches, e.touches.length);
      tpMoved = false;
      if (e.touches.length === 1) {
        tpLastX = e.touches[0].clientX;
        tpLastY = e.touches[0].clientY;
      } else if (e.touches.length === 2) {
        tpLastX = (e.touches[0].clientX + e.touches[1].clientX) / 2;
        tpLastY = (e.touches[0].clientY + e.touches[1].clientY) / 2;
      }
    }, { passive: false });

    tp.addEventListener('touchmove', e => {
      e.preventDefault();
      const now = Date.now();
      if (e.touches.length === 1 && tpMaxTouches === 1) {
        const dx = e.touches[0].clientX - tpLastX;
        const dy = e.touches[0].clientY - tpLastY;
        tpLastX = e.touches[0].clientX;
        tpLastY = e.touches[0].clientY;
        if (Math.abs(dx) > 1.5 || Math.abs(dy) > 1.5) tpMoved = true;
        tpAccumDx += dx; tpAccumDy += dy;
        if (now - tpLastFlush >= 36) {
          tpLastFlush = now;
          flushTrackpadMove();
        }
      } else if (e.touches.length === 2) {
        const midX = (e.touches[0].clientX + e.touches[1].clientX) / 2;
        const midY = (e.touches[0].clientY + e.touches[1].clientY) / 2;
        const dx = midX - tpLastX;
        const dy = midY - tpLastY;
        if (Math.abs(dx) > 3 || Math.abs(dy) > 3) tpMoved = true;
        if (now - tpLastFlush >= 55 && tpMoved) {
          tpLastFlush = now;
          tpLastX = midX; tpLastY = midY;
          sendCmd({ type: 'scroll', dx: Math.round(dx * 2.5), dy: Math.round(dy * 2.5) });
        }
      }
    }, { passive: false });

    tp.addEventListener('touchend', e => {
      e.preventDefault();
      flushTrackpadMove();
      if (e.touches.length === 0) {
        if (!tpMoved) {
          if (tpMaxTouches >= 2) {
            sendCmd({ type: 'click', button: 'right', count: 1 });
          } else {
            sendCmd({ type: 'click', button: 'left', count: 1 });
          }
        }
        tpMaxTouches = 0;
      }
    }, { passive: false });

    // ---- Wire UI Controls ----
    $('unlockBtn').onclick = submitPin;
    $('pinInput').addEventListener('keydown', e => { if (e.key === 'Enter') submitPin(); });

    $('tabScreen').onclick = () => setMode('screen');
    $('tabTrackpad').onclick = () => setMode('trackpad');
    $('tabPanel').onclick = () => setMode('panel');

    $('qualBtn').onclick = () => {
      qIdx = (qIdx + 1) % QUALITIES.length;
      localStorage.setItem('ab_remote_q', String(qIdx));
      $('qualBtn').textContent = QUALITIES[qIdx].label;
      startMjpegStream();
      toast(`画质已切为：${QUALITIES[qIdx].label}`);
    };

    $('fsBtn').onclick = () => {
      $('appShell').classList.add('fullscreen');
      $('exitFsBtn').classList.remove('hidden');
      if (document.documentElement.requestFullscreen) {
        document.documentElement.requestFullscreen().catch(() => {});
      }
    };
    $('exitFsBtn').onclick = () => {
      $('appShell').classList.remove('fullscreen');
      $('exitFsBtn').classList.add('hidden');
      if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
    };

    $('logoutBtn').onclick = async () => {
      await fetch('/api/remote/logout', { method: 'POST', headers: authHeaders() }).catch(() => {});
      rToken = '';
      localStorage.removeItem('ab_remote_tok');
      showLock('已安全锁定会话');
    };

    $('dragModeBtn').onclick = () => {
      dragMode = !dragMode;
      $('dragModeBtn').textContent = dragMode ? '✋ 拖拽:开' : '✋ 拖拽:关';
      $('dragModeBtn').classList.toggle('active-btn', dragMode);
      toast(dragMode ? '单指拖拽模式已开（可拖动窗口/滑块）' : '已恢复点按模式');
    };
    $('resetZoomBtn').onclick = () => { zoom = 1; panX = 0; panY = 0; applyZoom(); };
    $('rightClickFab').onclick = () => sendCmd({ type: 'click', button: 'right', count: 1 }, true);
    async function triggerWakeAndRetry() {
      toast('正在唤醒 Mac 并重连画面...');
      await sendCmd({ type: 'wake' }, true);
      setTimeout(() => startMjpegStream(), 250);
    }
    $('wakeFab').onclick = triggerWakeAndRetry;
    $('wakeOverlayBtn').onclick = triggerWakeAndRetry;

    $('tpLeft').onclick = () => sendCmd({ type: 'click', button: 'left', count: 1 });
    $('tpRight').onclick = () => sendCmd({ type: 'click', button: 'right', count: 1 });
    $('tpDrag').onclick = () => {
      tpDragHeld = !tpDragHeld;
      $('tpDrag').classList.toggle('active-btn', tpDragHeld);
      $('tpDrag').textContent = tpDragHeld ? '松开拖拽' : '按住拖拽';
      sendCmd({ type: tpDragHeld ? 'down' : 'up', button: 'left' });
    };
    $('tpScrollUp').onclick = () => sendCmd({ type: 'scroll', dx: 0, dy: 120 });
    $('tpScrollDown').onclick = () => sendCmd({ type: 'scroll', dx: 0, dy: -120 });

    async function doTypeText(andEnter) {
      const val = $('typeInput').value;
      if (!val) {
        if (andEnter) sendCmd({ type: 'key', key: 'enter', mods: [] });
        return;
      }
      const res = await sendCmd({ type: 'text', text: val });
      if (res && res.ok) {
        $('typeInput').value = '';
        if (andEnter) {
          setTimeout(() => sendCmd({ type: 'key', key: 'enter', mods: [] }), 140);
        }
        toast('已输入到 Mac');
      }
    }
    $('sendTypeBtn').onclick = () => doTypeText(false);
    $('sendEnterBtn').onclick = () => doTypeText(true);
    $('typeInput').addEventListener('keydown', e => { if (e.key === 'Enter') doTypeText(true); });

    document.querySelectorAll('[data-key]').forEach(btn => {
      btn.onclick = () => {
        const key = btn.getAttribute('data-key');
        const mods = (btn.getAttribute('data-mods') || '').split(',').filter(Boolean);
        sendCmd({ type: 'key', key, mods });
      };
    });

    document.querySelectorAll('[data-media]').forEach(btn => {
      btn.onclick = () => sendCmd({ type: 'media', action: btn.getAttribute('data-media') }, true);
    });

    document.querySelectorAll('[data-app]').forEach(btn => {
      btn.onclick = () => sendCmd({ type: 'open_app', name: btn.getAttribute('data-app') }, true);
    });

    let volTimer = null;
    $('volSlider').addEventListener('input', () => {
      const v = parseInt($('volSlider').value, 10);
      $('volLabel').textContent = v + '%';
      clearTimeout(volTimer);
      volTimer = setTimeout(() => sendCmd({ type: 'volume', level: v }), 120);
    });
    $('muteBtn').onclick = async () => { await sendCmd({ type: 'mute' }, true); setTimeout(refreshInfo, 250); };
    $('volUpBtn').onclick = async () => { await sendCmd({ type: 'media', action: 'volup' }); setTimeout(refreshInfo, 250); };

    $('btnWake').onclick = () => sendCmd({ type: 'wake' }, true);
    $('btnLock').onclick = () => sendCmd({ type: 'lock' }, true);
    $('btnSleepDisp').onclick = () => sendCmd({ type: 'sleep_display' }, true);
    $('btnKeepAwake').onclick = async () => {
      await sendCmd({ type: 'keep_awake', enabled: !keepAwake }, true);
      refreshInfo();
    };
    $('btnSwitchDisp').onclick = async () => {
      const next = (displayIndex + 1) % Math.max(1, displayCount);
      await sendCmd({ type: 'switch_display', index: next }, true);
      refreshInfo();
    };

    boot();
  })();
  </script>
</body>
</html>
"""#
}
