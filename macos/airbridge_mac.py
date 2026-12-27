#!/usr/bin/env python3
"""
灵犀隔空 (AirBridge) macOS 局域网自动发现接收端（零第三方依赖，Mac 自带 Python 3 直接运行）

作用：
  1. 在局域网自动通过 UDP 广播 + macOS Bonjour (_airbridge._tcp.) 宣告自己在线；
  2. 安卓端「灵犀隔空」首页会立刻自动搜到你的 Mac（无需扫码、无需开浏览器、无需输 IP！）；
  3. 安卓直接把照片/视频/文件满速推到 ~/Downloads/AirBridge，文字自动写入 Mac 剪贴板并弹出系统通知；
  4. 传输完成后安卓端可直接一键把你的 Mac 添加为永久联络人！

用法：
  python3 macos/airbridge_mac.py
"""

import argparse
import json
import os
import platform
import re
import socket
import subprocess
import threading
import time
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

URL_PATTERN = re.compile(r"https?://[^\s<>\"']+", re.IGNORECASE)

UDP_DISCOVERY_PORT = 45876
DEFAULT_HTTP_PORT = 8766
SAVE_DIR = Path.home() / "Downloads" / "AirBridge"


def get_mac_friendly_name() -> str:
    try:
        out = subprocess.check_output(["scutil", "--get", "ComputerName"], text=True).strip()
        if out:
            return out
    except Exception:
        pass
    return socket.gethostname().split(".")[0] or "我的 Mac"


def get_lan_ip() -> str:
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("8.8.8.8", 80))
        ip = s.getsockname()[0]
        s.close()
        return ip
    except Exception:
        return "127.0.0.1"


def notify_macos(title: str, subtitle: str):
    if platform.system() != "Darwin":
        return
    t = title.replace('"', '\\"')
    s = subtitle.replace('"', '\\"')
    subprocess.Popen(
        ["osascript", "-e", f'display notification "{s}" with title "{t}"'],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )


def unique_path(directory: Path, filename: str) -> Path:
    safe = os.path.basename(filename).replace("/", "_").replace("\\", "_") or f"file_{int(time.time())}"
    candidate = directory / safe
    if not candidate.exists():
        return candidate
    stem, suffix = os.path.splitext(safe)
    i = 1
    while candidate.exists():
        candidate = directory / f"{stem}_{i}{suffix}"
        i += 1
    return candidate


def make_handler(save_dir: Path, auto_open_url: bool = True):
    class MacReceiveHandler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, fmt, *args):
            pass

        def _send_json(self, code: int, obj: dict):
            raw = json.dumps(obj, ensure_ascii=False).encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.send_header("Connection", "close")
            self.end_headers()
            self.wfile.write(raw)

        def _read_body_to_stream(self, out_file) -> int:
            te = (self.headers.get("Transfer-Encoding") or "").lower()
            total = 0
            if "chunked" in te:
                while True:
                    line = self.rfile.readline().strip()
                    if not line:
                        break
                    chunk_size = int(line.split(b";")[0], 16)
                    if chunk_size == 0:
                        self.rfile.readline()
                        break
                    remaining = chunk_size
                    while remaining > 0:
                        buf = self.rfile.read(min(65536, remaining))
                        if not buf:
                            break
                        out_file.write(buf)
                        remaining -= len(buf)
                        total += len(buf)
                    self.rfile.readline()
            else:
                remaining = int(self.headers.get("Content-Length", "0"))
                while remaining > 0:
                    buf = self.rfile.read(min(65536, remaining))
                    if not buf:
                        break
                    out_file.write(buf)
                    remaining -= len(buf)
                    total += len(buf)
            return total

        def do_GET(self):
            if self.path == "/ping":
                self._send_json(200, {"ok": True, "name": get_mac_friendly_name()})
                return
            self._send_json(404, {"ok": False})

        def do_POST(self):
            sender = urllib.parse.unquote(self.headers.get("X-Sender-Name") or "安卓设备")
            if self.path == "/receive/file":
                raw_name = self.headers.get("X-File-Name") or f"android_{int(time.time())}.bin"
                file_name = urllib.parse.unquote(raw_name)
                dest = unique_path(save_dir, file_name)
                with open(dest, "wb") as f:
                    size = self._read_body_to_stream(f)
                print(f"📥 已接收来自 [{sender}] 的文件: {dest.name} ({size} bytes) -> {dest}")
                notify_macos("灵犀隔空 · 已收到文件", f"{sender}: {dest.name}（已存入 下载/AirBridge）")
                self._send_json(200, {"ok": True, "savedPath": str(dest)})
                return

            if self.path == "/receive/text":
                length = int(self.headers.get("Content-Length", "0"))
                body = json.loads(self.rfile.read(length).decode("utf-8"))
                text = (body.get("text") or "").strip()
                sender = body.get("senderName") or sender
                if text and platform.system() == "Darwin":
                    p = subprocess.Popen(["pbcopy"], stdin=subprocess.PIPE)
                    p.communicate(text.encode("utf-8"))
                url_match = URL_PATTERN.search(text) if text else None
                if url_match and auto_open_url and platform.system() == "Darwin":
                    url = url_match.group(0).rstrip(".,);!？。，）")
                    subprocess.Popen(["open", url], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                    print(f"🌐 已接收来自 [{sender}] 的网页并自动在 Mac 打开: {url}")
                    notify_macos("灵犀隔空 · 已自动打开网页", f"{sender}: {url[:70]}")
                else:
                    print(f"💬 已接收来自 [{sender}] 的文字（已写入剪贴板）: {text}")
                    notify_macos("灵犀隔空 · 已复制文字", f"{sender}: {text[:60]}")
                self._send_json(200, {"ok": True})
                return

            self._send_json(404, {"ok": False})

    return MacReceiveHandler


def start_udp_announcer(mac_name: str, http_port: int, stop_event: threading.Event):
    agent_id = f"mac_{socket.gethostname().split('.')[0]}"
    payload = json.dumps(
        {
            "type": "airbridge_agent",
            "id": agent_id,
            "name": mac_name,
            "model": "macOS · 灵犀接收端",
            "port": http_port,
        },
        ensure_ascii=False,
    ).encode("utf-8")

    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    try:
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEPORT, 1)
    except Exception:
        pass
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    sock.settimeout(1.0)
    try:
        sock.bind(("", UDP_DISCOVERY_PORT))
    except OSError:
        sock.bind(("", 0))

    last_bcast = 0.0
    while not stop_event.is_set():
        now = time.time()
        if now - last_bcast >= 4.0:
            try:
                sock.sendto(payload, ("255.255.255.255", UDP_DISCOVERY_PORT))
            except Exception:
                pass
            last_bcast = now

        try:
            data, addr = sock.recvfrom(2048)
            msg = json.loads(data.decode("utf-8", errors="ignore"))
            if msg.get("type") == "airbridge_hello":
                # Immediately reply unicast to the Android device so it finds this Mac in <100ms!
                sock.sendto(payload, (addr[0], UDP_DISCOVERY_PORT))
        except socket.timeout:
            continue
        except Exception:
            continue

    sock.close()


def main():
    parser = argparse.ArgumentParser(description="灵犀隔空 macOS 自动发现接收端")
    parser.add_argument("--port", type=int, default=DEFAULT_HTTP_PORT)
    parser.add_argument("--name", default=get_mac_friendly_name())
    parser.add_argument("--no-auto-open", action="store_true", help="收到网页链接时只写入剪贴板，不自动在浏览器打开")
    args = parser.parse_args()

    SAVE_DIR.mkdir(parents=True, exist_ok=True)
    stop_event = threading.Event()

    # Register Bonjour _airbridge._tcp. via macOS built-in dns-sd so Android NsdManager sees it too
    dns_sd_proc = None
    if platform.system() == "Darwin":
        try:
            dns_sd_proc = subprocess.Popen(
                ["dns-sd", "-R", args.name, "_airbridge._tcp", "local", str(args.port)],
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
            )
        except Exception:
            dns_sd_proc = None

    udp_thread = threading.Thread(target=start_udp_announcer, args=(args.name, args.port, stop_event), daemon=True)
    udp_thread.start()

    httpd = ThreadingHTTPServer(("0.0.0.0", args.port), make_handler(SAVE_DIR, auto_open_url=not args.no_auto_open))
    ip = get_lan_ip()
    print("=" * 60)
    print(f"🍏 灵犀隔空 macOS 接收端已上线：{args.name}")
    print(f"   局域网地址 : http://{ip}:{args.port}")
    print(f"   文件保存至 : {SAVE_DIR}")
    print("   现在打开安卓「灵犀隔空」，会自动在附近设备列表里搜到本 Mac！")
    print("   按 Ctrl+C 停止服务")
    print("=" * 60)

    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        print("\n已停止灵犀隔空 macOS 接收端")
    finally:
        stop_event.set()
        if dns_sd_proc:
            dns_sd_proc.terminate()
        httpd.server_close()


if __name__ == "__main__":
    main()
