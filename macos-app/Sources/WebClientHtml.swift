import Foundation

enum WebClientHtml {
    static let html: String = #"""
<!DOCTYPE html>
<html lang="zh-CN">
<head>
  <meta charset="UTF-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1.0, viewport-fit=cover" />
  <meta name="apple-mobile-web-app-capable" content="yes" />
  <meta name="apple-mobile-web-app-status-bar-style" content="black-translucent" />
  <meta name="apple-mobile-web-app-title" content="灵犀隔空" />
  <meta name="theme-color" content="#0A84FF" />
  <link rel="manifest" href="/manifest.webmanifest" />
  <link rel="apple-touch-icon" href="/apple-touch-icon.png" />
  <title>灵犀隔空 · 连接 Mac</title>
  <style>
    :root {
      --bg: #0b1120; --surface: rgba(21,30,50,.9); --surface-2: rgba(30,41,59,.78);
      --border: rgba(148,163,184,.18); --text: #f1f5f9; --muted: #94a3b8;
      --accent: #0a84ff; --accent-soft: rgba(10,132,255,.16); --green: #30d158; --amber: #f59e0b; --red: #ff453a;
    }
    @media (prefers-color-scheme: light) {
      :root {
        --bg: #f2f5fa; --surface: rgba(255,255,255,.94); --surface-2: #edf2f9;
        --border: rgba(15,23,42,.08); --text: #0f172a; --muted: #64748b; --accent: #007aff;
      }
    }
    * { box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
    body {
      margin: 0; font-family: -apple-system, BlinkMacSystemFont, "SF Pro Text", "PingFang SC", sans-serif;
      background: var(--bg); color: var(--text); min-height: 100dvh;
      padding: max(16px, env(safe-area-inset-top)) 16px max(28px, env(safe-area-inset-bottom));
    }
    .app { max-width: 680px; margin: 0 auto; display: flex; flex-direction: column; gap: 14px; }
    .top { display: flex; align-items: center; justify-content: space-between; gap: 10px; }
    .brand { display: flex; align-items: center; gap: 12px; }
    .logo {
      width: 40px; height: 40px; border-radius: 12px; background: linear-gradient(135deg,#0a84ff,#2563eb);
      display: grid; place-items: center; color: #fff; font-weight: 800; font-size: 18px;
    }
    h1 { margin: 0; font-size: 19px; }
    .muted { color: var(--muted); font-size: 12.5px; }
    .pill {
      display: inline-flex; align-items: center; gap: 6px; padding: 6px 11px; border-radius: 999px;
      background: var(--surface); border: 1px solid var(--border); font-size: 12px; font-weight: 600;
    }
    .dot { width: 8px; height: 8px; border-radius: 50%; background: var(--amber); }
    .dot.ok { background: var(--green); box-shadow: 0 0 0 4px rgba(48,209,88,.22); }
    .card { background: var(--surface); border: 1px solid var(--border); border-radius: 20px; padding: 16px; }
    .title { font-size: 15px; font-weight: 700; margin-bottom: 10px; display: flex; justify-content: space-between; align-items: center; }
    .btn-row { display: flex; gap: 10px; flex-wrap: wrap; }
    button, .btn {
      appearance: none; border: none; border-radius: 13px; padding: 11px 14px; font-size: 14px;
      font-weight: 600; cursor: pointer; text-decoration: none; display: inline-flex; align-items: center; justify-content: center; gap: 6px;
    }
    .primary { background: var(--accent); color: #fff; }
    .soft { background: var(--surface-2); color: var(--text); border: 1px solid var(--border); }
    .green { background: var(--green); color: #052e16; }
    .grow { flex: 1; }
    .sm { padding: 7px 11px; font-size: 12.5px; border-radius: 10px; }
    textarea, input {
      width: 100%; background: var(--surface-2); color: var(--text); border: 1px solid var(--border);
      border-radius: 13px; padding: 10px 12px; font-size: 15px; font-family: inherit; outline: none;
    }
    .badge { font-size: 11px; font-weight: 700; padding: 3px 8px; border-radius: 999px; }
    .b-in { background: rgba(48,209,88,.18); color: var(--green); }
    .b-out { background: var(--accent-soft); color: var(--accent); }
    .list { display: flex; flex-direction: column; gap: 10px; }
    .item { background: var(--surface-2); border: 1px solid var(--border); border-radius: 14px; padding: 12px; display: flex; flex-direction: column; gap: 8px; }
    .bar { height: 6px; border-radius: 999px; background: rgba(148,163,184,.25); overflow: hidden; margin-top: 6px; }
    .bar > span { display: block; height: 100%; width: 0%; background: var(--accent); transition: width .12s; }
    .preview { max-height: 220px; max-width: 100%; border-radius: 10px; object-fit: cover; }
    .toast {
      position: fixed; left: 50%; bottom: max(20px, env(safe-area-inset-bottom)); transform: translateX(-50%) translateY(18px);
      background: rgba(15,23,42,.95); color: #fff; padding: 10px 16px; border-radius: 999px;
      font-size: 13px; opacity: 0; pointer-events: none; transition: all .2s; z-index: 99;
    }
    .toast.show { opacity: 1; transform: translateX(-50%) translateY(0); }
    .hidden { display: none; }
  </style>
</head>
<body>
  <div class="app">
    <div class="top">
      <div class="brand">
        <div class="logo">⚡</div>
        <div>
          <h1>灵犀隔空</h1>
          <div class="muted" id="sub">正在连接 Mac...</div>
        </div>
      </div>
      <div style="display:flex;align-items:center;gap:8px;">
        <a class="btn primary sm" href="/remote">🖥️ 远程控制</a>
        <div class="pill"><span class="dot" id="dot"></span><span id="conn">连接中</span></div>
      </div>
    </div>

    <div id="androidAppBar" class="card hidden" style="padding:12px 16px;">
      <div class="btn-row" style="align-items:center;">
        <span class="muted grow" style="color:var(--text);">已安装安卓「灵犀隔空」App？一键直连此 Mac（免输 IP）</span>
        <a id="openAndroidAppLink" class="btn primary sm" href="#">在 App 中打开</a>
      </div>
    </div>

    <div class="card">
      <div class="title">
        <span>发给 <span id="macName">Mac</span></span>
        <span class="badge b-in" id="trust">局域网直连</span>
      </div>
      <input id="fileInput" type="file" multiple class="hidden" />
      <div class="btn-row">
        <button id="mediaBtn" class="primary grow">🖼️ 媒体（照片/视频）</button>
        <button id="fileBtn" class="soft grow">📁 任意文件</button>
      </div>
      <div id="prog" class="list" style="margin-top:10px;"></div>
    </div>

    <div class="card">
      <div class="title"><span>发网页 / 文字到 Mac（网址自动弹开）</span></div>
      <textarea id="txt" rows="2" placeholder="粘贴网页链接、验证码或任意文字，发送到 Mac 并自动写入剪贴板/弹开网页..."></textarea>
      <div class="btn-row" style="margin-top:10px;">
        <button id="sendTxt" class="primary grow">发送到 Mac</button>
        <button id="pasteTxt" class="soft">粘贴并发送</button>
      </div>
    </div>

    <div class="card">
      <div class="title">
        <span>三端共享收件箱（Mac / 手机文件互通）</span>
        <button id="refBtn" class="soft sm">刷新</button>
      </div>
      <div id="inbox" class="list"><div class="muted">已在 Mac「灵犀隔空」窗口上线！Mac 发来的文件，或其他手机发到 Mac 的文件，都会实时出现在这里直接下载/存相册。</div></div>
    </div>

    <div class="card muted">
      💡 <strong>iPhone 建议：</strong>点 Safari 底部分享 →「添加到主屏幕」，以后点桌面图标即秒连 Mac，彻底告别每次扫码！
    </div>
  </div>
  <div id="toast" class="toast"></div>

  <script>
  (() => {
    const $ = (id) => document.getElementById(id);
    const ua = navigator.userAgent || '';
    const isIPhone = /iPhone/i.test(ua);
    const isIPad = /iPad/i.test(ua);
    const isAndroid = /Android/i.test(ua);
    const defaultName = isIPhone ? '我的 iPhone' : (isIPad ? '我的 iPad' : (isAndroid ? '我的安卓手机' : '我的设备'));
    const model = isIPhone ? 'iPhone · Safari' : (isAndroid ? 'Android · Browser' : 'Mobile · Browser');

    let token = localStorage.getItem('ab_mac_tok') || '';
    let es = null;

    function toast(m) {
      const t = $('toast'); t.textContent = m; t.classList.add('show');
      clearTimeout(toast._t); toast._t = setTimeout(() => t.classList.remove('show'), 2500);
    }
    function esc(s) { return String(s).replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c])); }
    function fmtSize(b) {
      if (b < 1024) return b + ' B';
      if (b < 1048576) return (b/1024).toFixed(1) + ' KB';
      if (b < 1073741824) return (b/1048576).toFixed(1) + ' MB';
      return (b/1073741824).toFixed(2) + ' GB';
    }

    async function hello() {
      try {
        const res = await fetch('/api/guest/hello', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json', ...(token ? {'X-Contact-Token': token} : {}) },
          body: JSON.stringify({ deviceName: defaultName, deviceModel: model })
        });
        if (res.status === 401) {
          const err = await res.json().catch(() => ({}));
          if (err && err.needPin) { location.replace('/remote?next=/'); return; }
        }
        const d = await res.json();
        if (!d.ok) return;
        token = d.token;
        myContactId = d.contactId || '';
        localStorage.setItem('ab_mac_tok', token);
        $('macName').textContent = d.macName || 'Mac';
        $('sub').textContent = `${d.contactName} ↔ ${d.macName}`;
        $('trust').textContent = d.isTrusted ? '已登记联络人' : '局域网直连';
        await loadStatus();
        connectSse();
      } catch (_) {
        $('conn').textContent = '连接失败';
      }
    }

    async function loadStatus() {
      const res = await fetch('/api/status', { headers: { 'X-Contact-Token': token } });
      if (res.status === 401) return hello();
      const d = await res.json();
      myContactId = (d.contact && d.contact.id) || myContactId;
      $('macName').textContent = d.macName || 'Mac';
      $('trust').textContent = d.contact.isTrusted ? '已登记联络人' : '局域网直连';
      renderInbox(d.items || []);
    }

    function connectSse() {
      if (es) es.close();
      es = new EventSource('/api/events?token=' + encodeURIComponent(token));
      es.onopen = () => { $('dot').className = 'dot ok'; $('conn').textContent = '已直连 Mac'; };
      es.onmessage = (ev) => {
        try {
          const m = JSON.parse(ev.data);
          if (m.type === 'new_item') { toast('收到来自 Mac 的新项目'); loadStatus(); }
          else if (m.type === 'promoted') { $('trust').textContent = '已登记联络人'; toast('Mac 已将本机登记为联络人'); }
        } catch (_) {}
      };
      es.onerror = () => { $('dot').className = 'dot'; $('conn').textContent = '重连中...'; };
    }

    let myContactId = '';
    function renderInbox(items) {
      // Show all files/texts from Mac OR from other phones (hide only items uploaded by this very device)
      const incomingForMe = items.filter(i => i.direction === 'OUTGOING' || (i.direction === 'INCOMING' && i.contactId !== myContactId));
      const box = $('inbox');
      if (!incomingForMe.length) {
        box.innerHTML = '<div class="muted">暂无可接收文件。在 Mac 拖入文件发送，或从另一台手机发文件给 Mac，这里会立刻弹出！</div>';
        return;
      }
      box.innerHTML = '';
      incomingForMe.forEach(item => {
        const el = document.createElement('div');
        el.className = 'item';
        const fromLabel = item.direction === 'OUTGOING' ? 'Mac → 本机' : `${item.contactName || '另一台手机'} → 共享池`;
        if (item.kind === 'TEXT') {
          el.innerHTML = `<div class="title" style="margin:0"><span>文本 / 网页消息</span><span class="badge b-out">${esc(fromLabel)}</span></div>
            <div style="white-space:pre-wrap;word-break:break-word;font-size:14px">${esc(item.textContent || '')}</div>`;
          const b = document.createElement('button');
          b.className = 'primary sm'; b.textContent = '复制文字';
          b.onclick = async () => {
            try { await navigator.clipboard.writeText(item.textContent || ''); } catch (_) {}
            fetch(`/api/items/${encodeURIComponent(item.id)}/ack`, { method: 'POST', headers: {'X-Contact-Token': token} });
            toast('已复制到剪贴板');
          };
          el.appendChild(b);
        } else {
          const url = `/api/download/${encodeURIComponent(item.id)}?token=${encodeURIComponent(token)}`;
          el.innerHTML = `<div class="title" style="margin:0"><span>${esc(item.fileName)}</span><span class="badge b-out">${esc(fromLabel)} · ${fmtSize(item.sizeBytes)}</span></div>`;
          if ((item.mimeType || '').startsWith('image/')) {
            const img = document.createElement('img'); img.className = 'preview'; img.src = url + '&inline=1'; el.appendChild(img);
          }
          const row = document.createElement('div'); row.className = 'btn-row';
          if (((item.mimeType||'').startsWith('image/') || (item.mimeType||'').startsWith('video/')) && navigator.canShare) {
            const sb = document.createElement('button'); sb.className = 'green sm grow'; sb.textContent = '存入相册 / 分享';
            sb.onclick = async () => {
              const r = await fetch(url); const blob = await r.blob();
              const f = new File([blob], item.fileName, { type: item.mimeType || blob.type });
              if (navigator.canShare({ files: [f] })) { await navigator.share({ files: [f] }); }
              fetch(`/api/items/${encodeURIComponent(item.id)}/ack`, { method: 'POST', headers: {'X-Contact-Token': token} });
            };
            row.appendChild(sb);
          }
          const a = document.createElement('a'); a.className = 'btn primary sm grow'; a.href = url; a.download = item.fileName; a.textContent = '下载原文件';
          a.onclick = () => fetch(`/api/items/${encodeURIComponent(item.id)}/ack`, { method: 'POST', headers: {'X-Contact-Token': token} });
          row.appendChild(a);
          el.appendChild(row);
        }
        box.appendChild(el);
      });
    }

    async function upload(files) {
      for (const f of Array.from(files || [])) {
        await new Promise(resolve => {
          const row = document.createElement('div'); row.className = 'item';
          row.innerHTML = `<div class="title" style="margin:0"><span>${esc(f.name)}</span><span class="pct muted">0%</span></div><div class="bar"><span></span></div>`;
          $('prog').prepend(row);
          const pct = row.querySelector('.pct'); const bar = row.querySelector('.bar>span');
          const xhr = new XMLHttpRequest();
          xhr.open('POST', '/api/upload', true);
          xhr.setRequestHeader('X-Contact-Token', token);
          xhr.setRequestHeader('X-File-Name', encodeURIComponent(f.name));
          xhr.setRequestHeader('X-Mime-Type', f.type || 'application/octet-stream');
          xhr.upload.onprogress = e => {
            if (e.lengthComputable) {
              const p = Math.round(e.loaded / e.total * 100);
              pct.textContent = p + '%'; bar.style.width = p + '%';
            }
          };
          xhr.onload = () => {
            pct.textContent = xhr.status < 300 ? '已存入 Mac ✓' : '失败';
            bar.style.width = '100%'; bar.style.background = xhr.status < 300 ? 'var(--green)' : 'var(--red)';
            setTimeout(() => row.remove(), 3000);
            resolve();
          };
          xhr.onerror = () => { pct.textContent = '中断'; resolve(); };
          xhr.send(f);
        });
      }
      loadStatus();
    }

    async function sendText(val) {
      const t = (val || '').trim();
      if (!t) return toast('请先输入或粘贴内容');
      const r = await fetch('/api/text', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'X-Contact-Token': token },
        body: JSON.stringify({ text: t })
      });
      if (r.ok) { $('txt').value = ''; toast('已发送到 Mac！'); } else toast('发送失败');
    }

    if (isAndroid) {
      const host = location.hostname;
      const port = location.port || '8766';
      $('openAndroidAppLink').href = `airbridge://connect?host=${encodeURIComponent(host)}&port=${encodeURIComponent(port)}`;
      $('androidAppBar').classList.remove('hidden');
    }

    const fi = $('fileInput');
    $('mediaBtn').onclick = () => { fi.accept = 'image/*,video/*'; fi.click(); };
    $('fileBtn').onclick = () => { fi.accept = '*/*'; fi.click(); };
    fi.onchange = () => { upload(fi.files); fi.value = ''; };
    $('sendTxt').onclick = () => sendText($('txt').value);
    $('pasteTxt').onclick = async () => {
      try { const t = await navigator.clipboard.readText(); if (t) sendText(t); else toast('剪贴板为空'); }
      catch (_) { toast('请在输入框直接粘贴后发送'); }
    };
    $('refBtn').onclick = () => { loadStatus(); toast('已刷新'); };
    hello();
  })();
  </script>
</body>
</html>
"""#
}
