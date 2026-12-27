#!/usr/bin/env python3
"""
灵犀隔空 (AirBridge) 本地协议模拟与联调服务器 (零第三方依赖, Python 3 标准库)
作用：
  1. 与安卓原生 App 里的 HttpBridgeServer 实现完全一致的 API、配对码、联络人 Token、SSE 实时推送与大文件流式传输。
  2. 直接托管 app/src/main/assets/web/index.html，让你现在就能在 Mac / iPhone 浏览器体验完整交互流程。
用法：
  python3 preview_server.py --port 8765
"""

import argparse
import base64
import json
import os
import queue
import secrets
import socket
import struct
import threading
import time
import urllib.parse
import uuid
import zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

ROOT_DIR = Path(__file__).resolve().parent
WEB_INDEX = ROOT_DIR / "app" / "src" / "main" / "assets" / "web" / "index.html"
PREVIEW_DATA_DIR = ROOT_DIR / ".preview_data"
INCOMING_DIR = PREVIEW_DATA_DIR / "incoming"
OUTBOX_DIR = PREVIEW_DATA_DIR / "outbox"


def make_minimal_png_icon() -> bytes:
    """Generates a valid 64x64 blue PNG icon without Pillow."""
    w, h = 64, 64
    rows = []
    for y in range(h):
        row = bytearray([0])  # filter type 0
        for x in range(w):
            dx, dy = x - 32, y - 32
            dist = (dx * dx + dy * dy) ** 0.5
            if (19 <= dist <= 23 and y <= 40) or (11 <= dist <= 15 and y <= 38) or dist <= 4.5:
                row.extend((255, 255, 255, 255))
            else:
                row.extend((10, 132, 255, 255))
        rows.append(bytes(row))

    raw = b"".join(rows)

    def chunk(ctype: bytes, data: bytes) -> bytes:
        c = ctype + data
        return struct.pack(">I", len(data)) + c + struct.pack(">I", zlib.crc32(c) & 0xFFFFFFFF)

    ihdr = struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b"")


def get_lan_ip() -> str:
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("8.8.8.8", 80))
        ip = s.getsockname()[0]
        s.close()
        return ip
    except Exception:
        return "127.0.0.1"


class BridgeState:
    def __init__(self, port: int):
        INCOMING_DIR.mkdir(parents=True, exist_ok=True)
        OUTBOX_DIR.mkdir(parents=True, exist_ok=True)
        self.port = port
        self.android_name = "AirBridge 模拟器 (Android)"
        self.mdns_host = "airbridge.local"
        self.lock = threading.Lock()
        self.pairing_code = f"{secrets.randbelow(900000) + 100000}"
        self.contacts = {}  # token -> dict
        self.transfers = []  # newest first
        self.sse_queues = {}  # contact_id -> set[Queue]
        self.icon_png = make_minimal_png_icon()

    def pair(self, code: str, device_name: str, device_model: str):
        with self.lock:
            if code.strip() != self.pairing_code:
                return None
            token = base64.urlsafe_b64encode(secrets.token_bytes(24)).decode("ascii").rstrip("=")
            contact = {
                "id": str(uuid.uuid4()),
                "name": device_name.strip() or "我的设备",
                "deviceModel": device_model.strip() or "Apple Device",
                "token": token,
                "autoAccept": True,
                "createdAt": int(time.time() * 1000),
                "lastSeenAt": int(time.time() * 1000),
            }
            self.contacts[token] = contact
            # Generate a fresh code for next device (e.g. pair both iPhone and Mac!)
            self.pairing_code = f"{secrets.randbelow(900000) + 100000}"
            return contact

    def find_contact(self, token: str):
        with self.lock:
            c = self.contacts.get(token)
            if c:
                c["lastSeenAt"] = int(time.time() * 1000)
            return c

    def add_transfer(self, item: dict):
        with self.lock:
            self.transfers.insert(0, item)
            qs = list(self.sse_queues.get(item["contactId"], set()))
        if item["direction"] == "OUTGOING":
            payload = json.dumps({"type": "new_item", "item": item}, ensure_ascii=False)
            for q in qs:
                q.put(payload)

    def register_sse(self, contact_id: str) -> queue.Queue:
        q: queue.Queue = queue.Queue()
        with self.lock:
            self.sse_queues.setdefault(contact_id, set()).add(q)
        return q

    def unregister_sse(self, contact_id: str, q: queue.Queue):
        with self.lock:
            if contact_id in self.sse_queues:
                self.sse_queues[contact_id].discard(q)


def create_handler(state: BridgeState):
    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, fmt, *args):
            print(f"[AirBridge] {self.address_string()} - {fmt % args}")

        def _extract_token(self, query: dict) -> str:
            if self.headers.get("X-Contact-Token"):
                return self.headers["X-Contact-Token"].strip()
            if query.get("token"):
                return query["token"][0].strip()
            auth = self.headers.get("Authorization", "")
            if auth.lower().startswith("bearer "):
                return auth[7:].strip()
            cookie = self.headers.get("Cookie", "")
            for part in cookie.split(";"):
                if "=" in part:
                    k, v = part.strip().split("=", 1)
                    if k == "ab_token":
                        return urllib.parse.unquote(v)
            return ""

        def _send_bytes(self, code: int, content_type: str, data: bytes, extra_headers=None):
            self.send_response(code)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Cache-Control", "no-store")
            self.send_header("Access-Control-Allow-Origin", "*")
            self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
            self.send_header(
                "Access-Control-Allow-Headers",
                "Content-Type, X-Contact-Token, X-File-Name, X-Mime-Type, Authorization",
            )
            if extra_headers:
                for k, v in extra_headers.items():
                    self.send_header(k, v)
            self.send_header("Connection", "close")
            self.end_headers()
            if data:
                self.wfile.write(data)

        def _send_json(self, code: int, obj: dict, extra_headers=None):
            raw = json.dumps(obj, ensure_ascii=False).encode("utf-8")
            self._send_bytes(code, "application/json; charset=utf-8", raw, extra_headers)

        def do_OPTIONS(self):
            self._send_bytes(204, "text/plain", b"")

        def do_GET(self):
            parsed = urllib.parse.urlsplit(self.path)
            path = parsed.path
            query = urllib.parse.parse_qs(parsed.query)
            ip = get_lan_ip()
            mdns_url = f"http://{state.mdns_host}:{state.port}"
            ip_url = f"http://{ip}:{state.port}"

            if path in ("/", "/pair", "/index.html"):
                self._send_bytes(200, "text/html; charset=utf-8", WEB_INDEX.read_bytes())
                return

            if path == "/manifest.webmanifest":
                self._send_json(
                    200,
                    {
                        "name": f"灵犀隔空 · {state.android_name}",
                        "short_name": "灵犀隔空",
                        "start_url": "/",
                        "display": "standalone",
                        "background_color": "#0B1120",
                        "theme_color": "#0A84FF",
                        "icons": [{"src": "/apple-touch-icon.png", "sizes": "64x64", "type": "image/png"}],
                    },
                )
                return

            if path == "/apple-touch-icon.png":
                self._send_bytes(200, "image/png", state.icon_png)
                return

            if path == "/api/ping":
                self._send_json(
                    200,
                    {"ok": True, "deviceName": state.android_name, "mdnsUrl": mdns_url, "ipUrl": ip_url},
                )
                return

            if path == "/api/status":
                contact = state.find_contact(self._extract_token(query))
                if not contact:
                    self._send_json(401, {"ok": False, "error": "未登记设备"})
                    return
                with state.lock:
                    items = [t for t in state.transfers if t["contactId"] == contact["id"]][:50]
                self._send_json(
                    200,
                    {
                        "ok": True,
                        "androidName": state.android_name,
                        "mdnsUrl": mdns_url,
                        "ipUrl": ip_url,
                        "contact": {
                            "id": contact["id"],
                            "name": contact["name"],
                            "autoAccept": contact["autoAccept"],
                            "shortcutUploadUrl": f"{ip_url}/api/quick-upload?token={urllib.parse.quote(contact['token'])}",
                        },
                        "items": items,
                    },
                )
                return

            if path == "/api/events":
                contact = state.find_contact(self._extract_token(query))
                if not contact:
                    self._send_json(401, {"ok": False, "error": "未登记设备"})
                    return
                self.send_response(200)
                self.send_header("Content-Type", "text/event-stream; charset=utf-8")
                self.send_header("Cache-Control", "no-cache")
                self.send_header("Connection", "keep-alive")
                self.send_header("Access-Control-Allow-Origin", "*")
                self.end_headers()
                q = state.register_sse(contact["id"])
                try:
                    hello = json.dumps({"type": "connected", "contactId": contact["id"]})
                    self.wfile.write(f"data: {hello}\n\n".encode("utf-8"))
                    self.wfile.flush()
                    while True:
                        try:
                            msg = q.get(timeout=15)
                            self.wfile.write(f"data: {msg}\n\n".encode("utf-8"))
                        except queue.Empty:
                            self.wfile.write(b": ping\n\n")
                        self.wfile.flush()
                except Exception:
                    pass
                finally:
                    state.unregister_sse(contact["id"], q)
                return

            if path.startswith("/api/download/"):
                contact = state.find_contact(self._extract_token(query))
                if not contact:
                    self._send_json(401, {"ok": False, "error": "未登记设备"})
                    return
                item_id = path[len("/api/download/") :]
                with state.lock:
                    target = next((t for t in state.transfers if t["id"] == item_id and t["contactId"] == contact["id"]), None)
                if not target or not target.get("_localPath") or not os.path.exists(target["_localPath"]):
                    self._send_json(404, {"ok": False, "error": "文件不存在"})
                    return
                data = Path(target["_localPath"]).read_bytes()
                disp = "inline" if query.get("inline", ["0"])[0] == "1" else "attachment"
                enc_name = urllib.parse.quote(target["fileName"])
                self._send_bytes(
                    200,
                    target["mimeType"],
                    data,
                    {"Content-Disposition": f"{disp}; filename*=UTF-8''{enc_name}"},
                )
                return

            self._send_json(404, {"ok": False, "error": "Not Found"})

        def do_POST(self):
            parsed = urllib.parse.urlsplit(self.path)
            path = parsed.path
            query = urllib.parse.parse_qs(parsed.query)
            length = int(self.headers.get("Content-Length", "0"))
            ip = get_lan_ip()
            mdns_url = f"http://{state.mdns_host}:{state.port}"
            ip_url = f"http://{ip}:{state.port}"

            if path == "/api/pair/complete":
                body = json.loads(self.rfile.read(length).decode("utf-8"))
                contact = state.pair(
                    body.get("code", ""),
                    body.get("deviceName", "我的设备"),
                    body.get("deviceModel", "Apple Device"),
                )
                if not contact:
                    self._send_json(403, {"ok": False, "error": "配对码无效或已过期"})
                    return
                print(f"✅ 新联络人已登记: {contact['name']} ({contact['deviceModel']})")
                print(f"🔑 下一个设备的配对码已刷新为: {state.pairing_code}")
                self._send_json(
                    200,
                    {
                        "ok": True,
                        "token": contact["token"],
                        "contactId": contact["id"],
                        "contactName": contact["name"],
                        "autoAccept": contact["autoAccept"],
                        "androidName": state.android_name,
                        "mdnsUrl": mdns_url,
                        "ipUrl": ip_url,
                        "shortcutUploadUrl": f"{ip_url}/api/quick-upload?token={urllib.parse.quote(contact['token'])}",
                    },
                    {"Set-Cookie": f"ab_token={urllib.parse.quote(contact['token'])}; Path=/; Max-Age=315360000; SameSite=Lax"},
                )
                return

            # Helper endpoint ONLY in preview_server for testing Android -> iPhone/Mac push!
            if path == "/api/preview/simulate-android-push":
                contact = state.find_contact(self._extract_token(query))
                if not contact:
                    self._send_json(401, {"ok": False, "error": "未登记设备"})
                    return
                body = json.loads(self.rfile.read(length).decode("utf-8"))
                kind = body.get("kind", "TEXT")
                if kind == "FILE":
                    fname = body.get("fileName", "android_sample.txt")
                    content = body.get("content", "Hello from Android AirBridge!").encode("utf-8")
                    item_id = str(uuid.uuid4())
                    out_path = OUTBOX_DIR / f"{item_id}_{fname}"
                    out_path.write_bytes(content)
                    item = {
                        "id": item_id,
                        "direction": "OUTGOING",
                        "kind": "FILE",
                        "contactId": contact["id"],
                        "contactName": contact["name"],
                        "fileName": fname,
                        "mimeType": body.get("mimeType", "text/plain"),
                        "sizeBytes": len(content),
                        "textContent": None,
                        "status": "READY_FOR_IPHONE",
                        "createdAt": int(time.time() * 1000),
                        "downloadedByPeer": False,
                        "_localPath": str(out_path),
                    }
                else:
                    text = body.get("text", "来自安卓的测试剪贴板内容")
                    item = {
                        "id": str(uuid.uuid4()),
                        "direction": "OUTGOING",
                        "kind": "TEXT",
                        "contactId": contact["id"],
                        "contactName": contact["name"],
                        "fileName": "文本消息",
                        "mimeType": "text/plain",
                        "sizeBytes": len(text.encode("utf-8")),
                        "textContent": text,
                        "status": "READY_FOR_IPHONE",
                        "createdAt": int(time.time() * 1000),
                        "downloadedByPeer": False,
                    }
                state.add_transfer(item)
                self._send_json(200, {"ok": True, "item": {k: v for k, v in item.items() if not k.startswith("_")}})
                return

            contact = state.find_contact(self._extract_token(query))
            if not contact:
                self._send_json(401, {"ok": False, "error": "未登记的设备或配对已失效"})
                return

            if path in ("/api/upload", "/api/quick-upload"):
                raw_name = self.headers.get("X-File-Name")
                file_name = urllib.parse.unquote(raw_name) if raw_name else (query.get("name", [f"upload_{int(time.time())}.bin"])[0])
                safe_name = os.path.basename(file_name)
                mime = self.headers.get("X-Mime-Type") or self.headers.get("Content-Type") or "application/octet-stream"
                dest = INCOMING_DIR / f"{int(time.time())}_{safe_name}"
                remaining = length
                total = 0
                with open(dest, "wb") as f:
                    while remaining > 0:
                        chunk = self.rfile.read(min(65536, remaining))
                        if not chunk:
                            break
                        f.write(chunk)
                        remaining -= len(chunk)
                        total += len(chunk)
                item = {
                    "id": str(uuid.uuid4()),
                    "direction": "INCOMING",
                    "kind": "FILE",
                    "contactId": contact["id"],
                    "contactName": contact["name"],
                    "fileName": safe_name,
                    "mimeType": mime,
                    "sizeBytes": total,
                    "textContent": None,
                    "status": "COMPLETED",
                    "createdAt": int(time.time() * 1000),
                    "downloadedByPeer": True,
                }
                state.add_transfer(item)
                print(f"📥 已免确认接收来自 [{contact['name']}] 的文件: {safe_name} ({total} bytes) -> {dest}")
                self._send_json(200, {"ok": True, "item": item})
                return

            if path == "/api/text":
                raw = self.rfile.read(length).decode("utf-8")
                try:
                    text = json.loads(raw).get("text", "").strip()
                except Exception:
                    text = raw.strip()
                if not text:
                    self._send_json(400, {"ok": False, "error": "文本为空"})
                    return
                item = {
                    "id": str(uuid.uuid4()),
                    "direction": "INCOMING",
                    "kind": "TEXT",
                    "contactId": contact["id"],
                    "contactName": contact["name"],
                    "fileName": "文本消息",
                    "mimeType": "text/plain",
                    "sizeBytes": len(text.encode("utf-8")),
                    "textContent": text,
                    "status": "COMPLETED",
                    "createdAt": int(time.time() * 1000),
                    "downloadedByPeer": True,
                }
                state.add_transfer(item)
                print(f"💬 已免确认接收来自 [{contact['name']}] 的文本: {text}")
                self._send_json(200, {"ok": True, "item": item})
                return

            if path.startswith("/api/items/") and path.endswith("/ack"):
                item_id = path[len("/api/items/") : -len("/ack")]
                with state.lock:
                    for t in state.transfers:
                        if t["id"] == item_id and t["contactId"] == contact["id"]:
                            t["downloadedByPeer"] = True
                            t["status"] = "COMPLETED"
                self._send_json(200, {"ok": True})
                return

            self._send_json(404, {"ok": False, "error": "Not Found"})

    return Handler


def main():
    parser = argparse.ArgumentParser(description="AirBridge 本地联调预览服务器")
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--host", default="0.0.0.0")
    args = parser.parse_args()

    state = BridgeState(args.port)
    server = ThreadingHTTPServer((args.host, args.port), create_handler(state))
    ip = get_lan_ip()
    print("=" * 60)
    print("🚀 灵犀隔空 (AirBridge) 本地联调服务器已启动")
    print(f"   本机预览地址: http://127.0.0.1:{args.port}/pair?code={state.pairing_code}")
    print(f"   局域网地址  : http://{ip}:{args.port}/pair?code={state.pairing_code}")
    print(f"   一次性配对码: {state.pairing_code}")
    print(f"   接收文件目录: {INCOMING_DIR}")
    print("=" * 60)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\n已停止预览服务器")


if __name__ == "__main__":
    main()
