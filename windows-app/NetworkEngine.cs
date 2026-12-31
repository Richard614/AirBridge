using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;

namespace AirBridgeWin;

public class NetworkEngine
{
    public static NetworkEngine Shared { get; } = new();

    private const int UdpDiscoveryPort = 45876;
    private static readonly Regex UrlRegex = new(@"https?://[^\s<>""']+", RegexOptions.IgnoreCase | RegexOptions.Compiled);
    private static readonly byte[] CachedTouchIconPng = RenderTouchIconPng();

    private readonly AppStore _store = AppStore.Shared;
    private CancellationTokenSource _cts;
    private TcpListener _tcpListener;
    private UdpClient _udpClient;

    public Action<string, string> OnNotification;
    public Action<string> OnCopyToClipboard;

    public void Start()
    {
        Stop();
        _cts = new CancellationTokenSource();
        var ct = _cts.Token;
        RefreshIp();

        Task.Run(() => RunHttpServerAsync(_store.Settings.Port, ct), ct);
        Task.Run(() => RunUdpDiscoveryAsync(ct), ct);
        Task.Run(() => RunIpMonitorAsync(ct), ct);
    }

    public void Stop()
    {
        try { _cts?.Cancel(); } catch { }
        try { _tcpListener?.Stop(); } catch { }
        try { _udpClient?.Close(); } catch { }
        _store.IsServerRunning = false;
        _store.NotifyStateChanged();
    }

    public void RefreshIp()
    {
        _store.PrimaryIp = DetectPrimaryLanIp();
        _store.NotifyStateChanged();
    }

    public void BroadcastNow()
    {
        Task.Run(() =>
        {
            var lanIps = DetectAllLanIps();
            if (lanIps.Count == 0)
            {
                SendUdpAnnouncement(null, "255.255.255.255");
                return;
            }
            foreach (var ip in lanIps)
            {
                SendUdpAnnouncement(ip, "255.255.255.255");
                var parts = ip.Split('.');
                if (parts.Length == 4)
                    SendUdpAnnouncement(ip, $"{parts[0]}.{parts[1]}.{parts[2]}.255");
            }
        });
    }

    private async Task RunIpMonitorAsync(CancellationToken ct)
    {
        while (!ct.IsCancellationRequested)
        {
            try
            {
                await Task.Delay(5000, ct);
                RefreshIp();
                _store.PruneStalePeers(45);
            }
            catch { }
        }
    }

    // MARK: - UDP Discovery (Port 45876)

    private async Task RunUdpDiscoveryAsync(CancellationToken ct)
    {
        try
        {
            _udpClient = new UdpClient();
            _udpClient.Client.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
            _udpClient.EnableBroadcast = true;
            try
            {
                _udpClient.Client.Bind(new IPEndPoint(IPAddress.Any, UdpDiscoveryPort));
            }
            catch
            {
                _udpClient.Client.Bind(new IPEndPoint(IPAddress.Any, 0));
            }

            _ = Task.Run(async () =>
            {
                while (!ct.IsCancellationRequested)
                {
                    BroadcastNow();
                    try { await Task.Delay(4000, ct); } catch { break; }
                }
            }, ct);

            while (!ct.IsCancellationRequested)
            {
                var result = await _udpClient.ReceiveAsync(ct);
                var senderIp = result.RemoteEndPoint.Address.ToString();
                if (senderIp == _store.PrimaryIp) continue;

                var text = Encoding.UTF8.GetString(result.Buffer).Trim();
                HandleUdpMessage(text, senderIp);
            }
        }
        catch { }
    }

    private void SendUdpAnnouncement(string localBindIp, string targetIp)
    {
        try
        {
            var id = "win_" + Environment.MachineName;
            var json = $"{{\"type\":\"airbridge_agent\",\"id\":\"{AppStore.EscapeJson(id)}\",\"name\":\"{AppStore.EscapeJson(_store.Settings.DeviceName)}\",\"model\":\"Windows · 灵犀接收端\",\"port\":{_store.Settings.Port}}}";
            var bytes = Encoding.UTF8.GetBytes(json);
            var dest = new IPEndPoint(IPAddress.Parse(targetIp), UdpDiscoveryPort);

            if (!string.IsNullOrEmpty(localBindIp))
            {
                // Bind explicitly to the physical LAN IP so Windows doesn't route broadcast into WSL/Hyper-V/VPN adapters!
                using var sender = new UdpClient(new IPEndPoint(IPAddress.Parse(localBindIp), 0));
                sender.EnableBroadcast = true;
                sender.Send(bytes, bytes.Length, dest);
            }
            else if (_udpClient != null)
            {
                _udpClient.Send(bytes, bytes.Length, dest);
            }
        }
        catch { }
    }

    private void HandleUdpMessage(string raw, string senderIp)
    {
        try
        {
            using var doc = JsonDocument.Parse(raw);
            var root = doc.RootElement;
            if (!root.TryGetProperty("type", out var typeProp) || typeProp.GetString() != "airbridge_hello")
                return;

            // Reply immediately so Android discovers Windows PC in <50ms
            SendUdpAnnouncement(_store.PrimaryIp, senderIp);

            var name = root.TryGetProperty("name", out var n) ? (n.GetString() ?? "安卓手机") : "安卓手机";
            var port = root.TryGetProperty("port", out var p) ? p.GetInt32() : 8765;
            var peerId = $"android_{senderIp}";
            _store.UpsertNearbyPeer(new WinNearbyPeer
            {
                Id = peerId,
                Name = name,
                DeviceModel = "Android · 灵犀隔空",
                Ip = senderIp,
                Port = port,
                Kind = WinPeerKind.AndroidApp,
                Token = peerId,
                LastSeenAt = DateTime.UtcNow
            });
        }
        catch { }
    }

    // MARK: - TCP HTTP/1.1 + SSE Server (No Admin/UAC required!)

    private async Task RunHttpServerAsync(int port, CancellationToken ct)
    {
        try
        {
            _tcpListener = new TcpListener(IPAddress.Any, port);
            _tcpListener.Server.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
            _tcpListener.Start(64);
            _store.IsServerRunning = true;
            _store.NotifyStateChanged();

            while (!ct.IsCancellationRequested)
            {
                var client = await _tcpListener.AcceptTcpClientAsync(ct);
                _ = Task.Run(() => HandleClientAsync(client, ct), ct);
            }
        }
        catch
        {
            _store.IsServerRunning = false;
            _store.NotifyStateChanged();
        }
    }

    private class ParsedRequest
    {
        public string Method;
        public string Path;
        public Dictionary<string, string> Query = new(StringComparer.OrdinalIgnoreCase);
        public Dictionary<string, string> Headers = new(StringComparer.OrdinalIgnoreCase);
        public byte[] InitialBody = Array.Empty<byte>();

        public long ContentLength => Headers.TryGetValue("content-length", out var v) && long.TryParse(v, out var n) ? n : -1;
        public bool IsChunked => Headers.TryGetValue("transfer-encoding", out var v) && v.Contains("chunked", StringComparison.OrdinalIgnoreCase);

        public string ExtractToken()
        {
            if (Headers.TryGetValue("x-contact-token", out var h) && !string.IsNullOrWhiteSpace(h)) return h.Trim();
            if (Query.TryGetValue("token", out var q) && !string.IsNullOrWhiteSpace(q)) return q.Trim();
            if (Headers.TryGetValue("authorization", out var a) && a.StartsWith("Bearer ", StringComparison.OrdinalIgnoreCase))
                return a[7..].Trim();
            if (Headers.TryGetValue("cookie", out var cookie))
            {
                foreach (var part in cookie.Split(';'))
                {
                    var kv = part.Trim().Split('=', 2);
                    if (kv.Length == 2 && kv[0] == "ab_token" && !string.IsNullOrWhiteSpace(kv[1]))
                        return Uri.UnescapeDataString(kv[1]);
                }
            }
            return null;
        }

        public bool IsSameOriginOrNonBrowser()
        {
            if (!Headers.TryGetValue("origin", out var originRaw) || string.IsNullOrWhiteSpace(originRaw))
                return true;
            if (!Headers.TryGetValue("host", out var hostRaw) || string.IsNullOrWhiteSpace(hostRaw))
                return false;
            var lowOrigin = originRaw.Trim().ToLowerInvariant();
            bool isHttps = lowOrigin.StartsWith("https://");
            var originHost = lowOrigin.Replace("https://", "").Replace("http://", "").Split('/')[0];
            var hostNorm = hostRaw.Trim().ToLowerInvariant();
            string StripDefault(string a) =>
                (isHttps && a.EndsWith(":443")) ? a[..^4] : ((!isHttps && a.EndsWith(":80")) ? a[..^3] : a);
            return StripDefault(originHost) == StripDefault(hostNorm);
        }
    }

    private async Task HandleClientAsync(TcpClient client, CancellationToken ct)
    {
        using (client)
        {
            client.NoDelay = true;
            var remoteIp = (client.Client.RemoteEndPoint as IPEndPoint)?.Address.ToString() ?? "unknown";
            var stream = client.GetStream();

            try
            {
                var req = await ReadHttpHeaderAsync(stream, ct);
                if (req == null) return;

                if (req.Method == "OPTIONS")
                {
                    await SendResponseAsync(stream, 403, "Forbidden", "text/plain", Array.Empty<byte>());
                    return;
                }

                if (req.Method == "POST" && !req.IsSameOriginOrNonBrowser())
                {
                    await SendJsonAsync(stream, 403, "{\"ok\":false,\"error\":\"已拦截跨站请求\"}");
                    return;
                }

                if (req.Method == "GET" && (req.Path == "/" || req.Path == "/index.html" || req.Path == "/pair"))
                {
                    await SendResponseAsync(stream, 200, "OK", "text/html; charset=utf-8", Encoding.UTF8.GetBytes(WebClientHtml.Html));
                }
                else if (req.Method == "GET" && req.Path == "/manifest.webmanifest")
                {
                    var mf = $"{{\"name\":\"灵犀隔空 · {AppStore.EscapeJson(_store.Settings.DeviceName)}\",\"short_name\":\"灵犀隔空\",\"start_url\":\"/\",\"display\":\"standalone\",\"background_color\":\"#0B1120\",\"theme_color\":\"#0A84FF\",\"icons\":[{{\"src\":\"/apple-touch-icon.png\",\"sizes\":\"180x180\",\"type\":\"image/png\"}}]}}";
                    await SendResponseAsync(stream, 200, "OK", "application/manifest+json; charset=utf-8", Encoding.UTF8.GetBytes(mf),
                        new Dictionary<string, string> { ["Cache-Control"] = "public, max-age=3600" });
                }
                else if (req.Method == "GET" && req.Path == "/apple-touch-icon.png")
                {
                    await SendResponseAsync(stream, 200, "OK", "image/png", CachedTouchIconPng,
                        new Dictionary<string, string> { ["Cache-Control"] = "public, max-age=3600" });
                }
                else if (req.Method == "GET" && (req.Path == "/ping" || req.Path == "/api/ping"))
                {
                    var json = $"{{\"ok\":true,\"deviceName\":\"{AppStore.EscapeJson(_store.Settings.DeviceName)}\",\"url\":\"{AppStore.EscapeJson(_store.BestUrl)}\"}}";
                    await SendJsonAsync(stream, 200, json);
                }
                else if (req.Method == "POST" && req.Path == "/receive/file")
                {
                    await HandleDirectAndroidFileAsync(stream, req, remoteIp, ct);
                }
                else if (req.Method == "POST" && req.Path == "/receive/text")
                {
                    await HandleDirectAndroidTextAsync(stream, req, remoteIp, ct);
                }
                else if (req.Method == "POST" && req.Path == "/api/guest/hello")
                {
                    await HandleGuestHelloAsync(stream, req, remoteIp, ct);
                }
                else if (req.Method == "GET" && req.Path == "/api/status")
                {
                    await HandleWebStatusAsync(stream, req);
                }
                else if (req.Method == "GET" && req.Path == "/api/events")
                {
                    await HandleSseAsync(stream, req, ct);
                }
                else if (req.Method == "POST" && (req.Path == "/api/upload" || req.Path == "/api/quick-upload"))
                {
                    await HandleWebUploadAsync(stream, req, remoteIp, ct);
                }
                else if (req.Method == "POST" && req.Path == "/api/text")
                {
                    await HandleWebTextAsync(stream, req, remoteIp, ct);
                }
                else if (req.Method == "GET" && req.Path.StartsWith("/api/download/"))
                {
                    var itemId = req.Path["/api/download/".Length..];
                    await HandleWebDownloadAsync(stream, req, itemId, ct);
                }
                else if (req.Method == "POST" && req.Path.StartsWith("/api/items/") && req.Path.EndsWith("/ack"))
                {
                    var peer = _store.ResolveToken(req.ExtractToken());
                    if (peer == null)
                    {
                        await SendJsonAsync(stream, 401, "{\"ok\":false,\"error\":\"会话失效\"}");
                        return;
                    }
                    var itemId = req.Path["/api/items/".Length..^"/ack".Length];
                    _store.MarkDownloaded(itemId);
                    await SendJsonAsync(stream, 200, "{\"ok\":true}");
                }
                else
                {
                    await SendJsonAsync(stream, 404, "{\"ok\":false,\"error\":\"Not Found\"}");
                }
            }
            catch { }
        }
    }

    private async Task HandleDirectAndroidFileAsync(NetworkStream stream, ParsedRequest req, string remoteIp, CancellationToken ct)
    {
        var sender = req.Headers.TryGetValue("x-sender-name", out var s) ? Uri.UnescapeDataString(s) : "安卓手机";
        var rawName = req.Headers.TryGetValue("x-file-name", out var fn) ? Uri.UnescapeDataString(fn) : $"android_{DateTimeOffset.UtcNow.ToUnixTimeSeconds()}.bin";
        var destPath = UniqueFilePath(_store.DownloadsDir, rawName);
        var bytes = await StreamRequestBodyToFileAsync(stream, req, destPath, ct);

        if (bytes <= 0)
        {
            try { File.Delete(destPath); } catch { }
            await SendJsonAsync(stream, 400, "{\"ok\":false,\"error\":\"空文件\"}");
            return;
        }

        var peerId = $"android_{remoteIp}";
        var savedName = Path.GetFileName(destPath);
        var (contacts, _, _) = _store.Snapshot();
        var existing = contacts.FirstOrDefault(c => c.Id == peerId || c.LastIp == remoteIp);

        var item = new WinTransferItem
        {
            Id = Guid.NewGuid().ToString(),
            Direction = WinTransferDirection.Incoming,
            Kind = WinTransferKind.File,
            ContactId = existing?.Id ?? peerId,
            ContactName = existing?.Name ?? sender,
            PeerModel = "Android · 灵犀隔空",
            PeerIp = remoteIp,
            PeerPort = 8765,
            PeerKind = WinPeerKind.AndroidApp,
            PeerToken = existing?.Token ?? peerId,
            IsFromTrustedContact = existing != null,
            IsShared = true,
            FileName = savedName,
            MimeType = AppStore.GuessMime(savedName),
            SizeBytes = bytes,
            LocalPath = destPath,
            CreatedAt = DateTime.UtcNow,
            DownloadedByPeer = true
        };
        _store.RecordTransfer(item, broadcastToAll: true);
        if (existing == null)
            _store.OfferAddContactIfUntrusted(peerId, sender, "Android · 灵犀隔空", peerId, remoteIp, 8765, WinPeerKind.AndroidApp);

        OnNotification?.Invoke("灵犀隔空 · 收到文件", $"{item.ContactName}: {savedName}（已存入 下载\\AirBridge）");
        await SendJsonAsync(stream, 200, $"{{\"ok\":true,\"fileName\":\"{AppStore.EscapeJson(savedName)}\"}}");
    }

    private async Task HandleDirectAndroidTextAsync(NetworkStream stream, ParsedRequest req, string remoteIp, CancellationToken ct)
    {
        var bodyBytes = await ReadRequestBodyBytesAsync(stream, req, 2 * 1024 * 1024, ct);
        var rawStr = Encoding.UTF8.GetString(bodyBytes);
        string text = rawStr.Trim();
        string sender = req.Headers.TryGetValue("x-sender-name", out var s) ? Uri.UnescapeDataString(s) : "安卓手机";
        try
        {
            using var doc = JsonDocument.Parse(rawStr);
            if (doc.RootElement.TryGetProperty("text", out var t)) text = (t.GetString() ?? "").Trim();
            if (doc.RootElement.TryGetProperty("senderName", out var sn) && !string.IsNullOrWhiteSpace(sn.GetString()))
                sender = sn.GetString();
        }
        catch { }

        if (string.IsNullOrWhiteSpace(text))
        {
            await SendJsonAsync(stream, 400, "{\"ok\":false,\"error\":\"文本为空\"}");
            return;
        }

        var peerId = $"android_{remoteIp}";
        var (contacts, _, _) = _store.Snapshot();
        var existing = contacts.FirstOrDefault(c => c.Id == peerId || c.LastIp == remoteIp || (c.PeerKind == WinPeerKind.AndroidApp && c.Name == sender));
        HandleIncomingTextSideEffects(text, existing?.Name ?? sender, allowAutoOpen: existing != null || IsTailscaleIp(remoteIp));

        var item = new WinTransferItem
        {
            Id = Guid.NewGuid().ToString(),
            Direction = WinTransferDirection.Incoming,
            Kind = WinTransferKind.Text,
            ContactId = existing?.Id ?? peerId,
            ContactName = existing?.Name ?? sender,
            PeerModel = "Android · 灵犀隔空",
            PeerIp = remoteIp,
            PeerPort = 8765,
            PeerKind = WinPeerKind.AndroidApp,
            PeerToken = existing?.Token ?? peerId,
            IsFromTrustedContact = existing != null,
            IsShared = true,
            FileName = "文本消息",
            MimeType = "text/plain",
            SizeBytes = Encoding.UTF8.GetByteCount(text),
            TextContent = text,
            CreatedAt = DateTime.UtcNow,
            DownloadedByPeer = true
        };
        _store.RecordTransfer(item, broadcastToAll: true);
        if (existing == null)
            _store.OfferAddContactIfUntrusted(peerId, sender, "Android · 灵犀隔空", peerId, remoteIp, 8765, WinPeerKind.AndroidApp);

        await SendJsonAsync(stream, 200, "{\"ok\":true}");
    }

    private async Task HandleGuestHelloAsync(NetworkStream stream, ParsedRequest req, string remoteIp, CancellationToken ct)
    {
        var bodyBytes = await ReadRequestBodyBytesAsync(stream, req, 64 * 1024, ct);
        string deviceName = "我的手机";
        string deviceModel = "iPhone / 手机";
        try
        {
            using var doc = JsonDocument.Parse(bodyBytes);
            if (doc.RootElement.TryGetProperty("deviceName", out var dn) && !string.IsNullOrWhiteSpace(dn.GetString()))
                deviceName = dn.GetString();
            if (doc.RootElement.TryGetProperty("deviceModel", out var dm) && !string.IsNullOrWhiteSpace(dm.GetString()))
                deviceModel = dm.GetString();
        }
        catch { }

        var peer = _store.RegisterOrRefreshGuest(req.ExtractToken(), deviceName, deviceModel, remoteIp);
        var encTok = Uri.EscapeDataString(peer.Token);
        var resp = $"{{\"ok\":true,\"token\":\"{AppStore.EscapeJson(peer.Token)}\",\"contactId\":\"{AppStore.EscapeJson(peer.Id)}\",\"contactName\":\"{AppStore.EscapeJson(peer.Name)}\",\"isTrusted\":{(peer.IsTrusted ? "true" : "false")},\"autoAccept\":true,\"macName\":\"{AppStore.EscapeJson(_store.Settings.DeviceName)}\",\"shortcutUploadUrl\":\"{AppStore.EscapeJson(_store.BestUrl)}/api/quick-upload?token={encTok}\"}}";
        await SendResponseAsync(stream, 200, "OK", "application/json; charset=utf-8", Encoding.UTF8.GetBytes(resp),
            new Dictionary<string, string> { ["Set-Cookie"] = $"ab_token={encTok}; Path=/; Max-Age=315360000; SameSite=Lax" });
    }

    private async Task HandleWebStatusAsync(NetworkStream stream, ParsedRequest req)
    {
        var peer = _store.ResolveToken(req.ExtractToken());
        if (peer == null)
        {
            await SendJsonAsync(stream, 401, "{\"ok\":false,\"error\":\"会话失效\"}");
            return;
        }
        var items = _store.GetHubItemsForPeer(peer.Id);
        var itemsJson = string.Join(",", items.Select(AppStore.TransferToJsonString));
        var resp = $"{{\"ok\":true,\"macName\":\"{AppStore.EscapeJson(_store.Settings.DeviceName)}\",\"contact\":{{\"id\":\"{AppStore.EscapeJson(peer.Id)}\",\"name\":\"{AppStore.EscapeJson(peer.Name)}\",\"isTrusted\":{(peer.IsTrusted ? "true" : "false")},\"autoAccept\":true}},\"items\":[{itemsJson}]}}";
        await SendJsonAsync(stream, 200, resp);
    }

    private async Task HandleSseAsync(NetworkStream stream, ParsedRequest req, CancellationToken ct)
    {
        var peer = _store.ResolveToken(req.ExtractToken());
        if (peer == null)
        {
            await SendJsonAsync(stream, 401, "{\"ok\":false,\"error\":\"会话失效\"}");
            return;
        }

        var head = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream; charset=utf-8\r\nCache-Control: no-cache\r\nConnection: keep-alive\r\nX-Content-Type-Options: nosniff\r\n\r\n";
        await stream.WriteAsync(Encoding.UTF8.GetBytes(head), ct);
        var hello = $"data: {{\"type\":\"connected\",\"contactId\":\"{AppStore.EscapeJson(peer.Id)}\",\"isTrusted\":{(peer.IsTrusted ? "true" : "false")}}}\n\n";
        await stream.WriteAsync(Encoding.UTF8.GetBytes(hello), ct);
        await stream.FlushAsync(ct);

        _store.MarkOnline(peer.Id, true);
        var writeLock = new SemaphoreSlim(1, 1);
        var closed = false;

        var listenerId = _store.AddSseListener((targetId, payload) =>
        {
            if (targetId != "*" && targetId != peer.Id) return;
            _ = Task.Run(async () =>
            {
                await writeLock.WaitAsync();
                try
                {
                    if (!closed)
                    {
                        var bytes = Encoding.UTF8.GetBytes($"data: {payload}\n\n");
                        await stream.WriteAsync(bytes);
                        await stream.FlushAsync();
                    }
                }
                catch { closed = true; }
                finally { writeLock.Release(); }
            });
        });

        try
        {
            while (!ct.IsCancellationRequested && !closed)
            {
                await Task.Delay(15000, ct);
                await writeLock.WaitAsync(ct);
                try
                {
                    if (!closed)
                    {
                        await stream.WriteAsync(Encoding.UTF8.GetBytes(": ping\n\n"), ct);
                        await stream.FlushAsync(ct);
                    }
                }
                catch { closed = true; }
                finally { writeLock.Release(); }
            }
        }
        catch { }
        finally
        {
            closed = true;
            _store.RemoveSseListener(listenerId);
            _store.MarkOnline(peer.Id, false);
        }
    }

    private async Task HandleWebUploadAsync(NetworkStream stream, ParsedRequest req, string remoteIp, CancellationToken ct)
    {
        var peer = _store.ResolveToken(req.ExtractToken());
        if (peer == null)
        {
            await SendJsonAsync(stream, 401, "{\"ok\":false,\"error\":\"请刷新页面重新连接\"}");
            return;
        }
        var rawName = req.Headers.TryGetValue("x-file-name", out var fn) ? Uri.UnescapeDataString(fn)
            : (req.Query.TryGetValue("name", out var qn) ? qn : $"phone_{DateTimeOffset.UtcNow.ToUnixTimeSeconds()}.bin");
        var destPath = UniqueFilePath(_store.DownloadsDir, rawName);
        var bytes = await StreamRequestBodyToFileAsync(stream, req, destPath, ct);

        if (bytes <= 0)
        {
            try { File.Delete(destPath); } catch { }
            await SendJsonAsync(stream, 400, "{\"ok\":false,\"error\":\"空文件\"}");
            return;
        }

        var savedName = Path.GetFileName(destPath);
        var mime = req.Headers.TryGetValue("x-mime-type", out var mt) && !string.IsNullOrWhiteSpace(mt) ? mt : AppStore.GuessMime(savedName);
        var item = new WinTransferItem
        {
            Id = Guid.NewGuid().ToString(),
            Direction = WinTransferDirection.Incoming,
            Kind = WinTransferKind.File,
            ContactId = peer.Id,
            ContactName = peer.Name,
            PeerModel = peer.Model,
            PeerIp = peer.Ip ?? remoteIp,
            PeerKind = WinPeerKind.WebSession,
            PeerToken = peer.Token,
            IsFromTrustedContact = peer.IsTrusted,
            IsShared = true,
            FileName = savedName,
            MimeType = mime,
            SizeBytes = bytes,
            LocalPath = destPath,
            CreatedAt = DateTime.UtcNow,
            DownloadedByPeer = true
        };
        _store.RecordTransfer(item, broadcastToAll: true);
        if (!peer.IsTrusted)
            _store.OfferAddContactIfUntrusted(peer.Id, peer.Name, peer.Model, peer.Token, peer.Ip ?? remoteIp, null, WinPeerKind.WebSession);

        OnNotification?.Invoke("灵犀隔空 · 收到文件", $"{peer.Name}: {savedName}（已存入 下载\\AirBridge）");
        await SendJsonAsync(stream, 200, $"{{\"ok\":true,\"item\":{AppStore.TransferToJsonString(item)}}}");
    }

    private async Task HandleWebTextAsync(NetworkStream stream, ParsedRequest req, string remoteIp, CancellationToken ct)
    {
        var peer = _store.ResolveToken(req.ExtractToken());
        if (peer == null)
        {
            await SendJsonAsync(stream, 401, "{\"ok\":false,\"error\":\"请刷新页面重新连接\"}");
            return;
        }
        var bodyBytes = await ReadRequestBodyBytesAsync(stream, req, 2 * 1024 * 1024, ct);
        var rawStr = Encoding.UTF8.GetString(bodyBytes);
        string text = rawStr.Trim();
        try
        {
            using var doc = JsonDocument.Parse(rawStr);
            if (doc.RootElement.TryGetProperty("text", out var t)) text = (t.GetString() ?? "").Trim();
        }
        catch { }

        if (string.IsNullOrWhiteSpace(text))
        {
            await SendJsonAsync(stream, 400, "{\"ok\":false,\"error\":\"文本为空\"}");
            return;
        }

        HandleIncomingTextSideEffects(text, peer.Name, allowAutoOpen: peer.IsTrusted || IsTailscaleIp(remoteIp));

        var item = new WinTransferItem
        {
            Id = Guid.NewGuid().ToString(),
            Direction = WinTransferDirection.Incoming,
            Kind = WinTransferKind.Text,
            ContactId = peer.Id,
            ContactName = peer.Name,
            PeerModel = peer.Model,
            PeerIp = peer.Ip ?? remoteIp,
            PeerKind = WinPeerKind.WebSession,
            PeerToken = peer.Token,
            IsFromTrustedContact = peer.IsTrusted,
            IsShared = true,
            FileName = "文本消息",
            MimeType = "text/plain",
            SizeBytes = Encoding.UTF8.GetByteCount(text),
            TextContent = text,
            CreatedAt = DateTime.UtcNow,
            DownloadedByPeer = true
        };
        _store.RecordTransfer(item, broadcastToAll: true);
        if (!peer.IsTrusted)
            _store.OfferAddContactIfUntrusted(peer.Id, peer.Name, peer.Model, peer.Token, peer.Ip ?? remoteIp, null, WinPeerKind.WebSession);

        await SendJsonAsync(stream, 200, $"{{\"ok\":true,\"item\":{AppStore.TransferToJsonString(item)}}}");
    }

    private async Task HandleWebDownloadAsync(NetworkStream stream, ParsedRequest req, string itemId, CancellationToken ct)
    {
        var peer = _store.ResolveToken(req.ExtractToken());
        if (peer == null)
        {
            await SendJsonAsync(stream, 401, "{\"ok\":false,\"error\":\"未授权\"}");
            return;
        }
        var item = _store.GetTransferById(itemId);
        if (item == null || (!item.IsShared && item.ContactId != peer.Id && item.ContactId != "*") ||
            string.IsNullOrEmpty(item.LocalPath) || !File.Exists(item.LocalPath))
        {
            await SendJsonAsync(stream, 404, "{\"ok\":false,\"error\":\"文件不存在或已被移动\"}");
            return;
        }

        using var fs = new FileStream(item.LocalPath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite);
        long totalLen = fs.Length;
        long start = 0;
        long end = Math.Max(0, totalLen - 1);
        bool partial = false;

        if (req.Headers.TryGetValue("range", out var range) && range.StartsWith("bytes=", StringComparison.OrdinalIgnoreCase) && totalLen > 0)
        {
            var parts = range[6..].Split('-');
            if (long.TryParse(parts[0], out var s))
            {
                start = Math.Clamp(s, 0, totalLen - 1);
                if (parts.Length > 1 && long.TryParse(parts[1], out var e))
                    end = Math.Clamp(e, start, totalLen - 1);
                partial = true;
            }
        }

        long contentLen = Math.Max(0, end - start + 1);
        var encName = Uri.EscapeDataString(item.FileName);
        var disp = req.Query.TryGetValue("inline", out var inl) && inl == "1" ? "inline" : "attachment";

        var sb = new StringBuilder();
        if (partial)
        {
            sb.Append("HTTP/1.1 206 Partial Content\r\n");
            sb.Append($"Content-Range: bytes {start}-{end}/{totalLen}\r\n");
        }
        else
        {
            sb.Append("HTTP/1.1 200 OK\r\n");
        }
        sb.Append($"Content-Type: {item.MimeType}\r\n");
        sb.Append($"Content-Length: {contentLen}\r\n");
        sb.Append("Accept-Ranges: bytes\r\n");
        sb.Append($"Content-Disposition: {disp}; filename*=UTF-8''{encName}\r\n");
        sb.Append("X-Content-Type-Options: nosniff\r\n");
        sb.Append("Connection: close\r\n\r\n");

        await stream.WriteAsync(Encoding.UTF8.GetBytes(sb.ToString()), ct);

        fs.Seek(start, SeekOrigin.Begin);
        var buf = new byte[64 * 1024];
        long remaining = contentLen;
        while (remaining > 0)
        {
            int toRead = (int)Math.Min(buf.Length, remaining);
            int r = await fs.ReadAsync(buf.AsMemory(0, toRead), ct);
            if (r <= 0) break;
            await stream.WriteAsync(buf.AsMemory(0, r), ct);
            remaining -= r;
        }
        await stream.FlushAsync(ct);
    }

    private static bool IsTailscaleIp(string ip)
    {
        if (string.IsNullOrWhiteSpace(ip)) return false;
        var parts = ip.Split('.');
        return parts.Length == 4 && int.TryParse(parts[0], out var a) && int.TryParse(parts[1], out var b) && a == 100 && b >= 64 && b <= 127;
    }

    private void HandleIncomingTextSideEffects(string text, string sender, bool allowAutoOpen)
    {
        if (_store.Settings.AutoCopyText)
            OnCopyToClipboard?.Invoke(text);

        var url = ExtractFirstUrl(text);
        if (_store.Settings.AutoOpenUrls && url != null)
        {
            if (allowAutoOpen)
            {
                try
                {
                    Process.Start(new ProcessStartInfo(url) { UseShellExecute = true });
                }
                catch { }
                OnNotification?.Invoke("灵犀隔空 · 已自动打开网页", $"{sender}: {url}");
            }
            else
            {
                OnNotification?.Invoke("灵犀隔空 · 收到未登记设备的链接", $"{sender} 发来链接（已存入记录，请确认后点击打开）");
            }
        }
        else
        {
            OnNotification?.Invoke("灵犀隔空 · 已复制到剪贴板", $"{sender}: {(text.Length > 60 ? text[..60] + "..." : text)}");
        }
    }

    public static string ExtractFirstUrl(string text)
    {
        if (string.IsNullOrWhiteSpace(text)) return null;
        var m = UrlRegex.Match(text);
        return m.Success ? m.Value.TrimEnd('.', ',', ')', ';', '!', '？', '。', '，', '）') : null;
    }

    // MARK: - Low-level HTTP parsing & streaming

    private static async Task<ParsedRequest> ReadHttpHeaderAsync(NetworkStream stream, CancellationToken ct)
    {
        using var ms = new MemoryStream();
        var buf = new byte[8192];
        byte[] sep = Encoding.ASCII.GetBytes("\r\n\r\n");

        while (ms.Length < 65536)
        {
            int n = await stream.ReadAsync(buf, ct);
            if (n <= 0) break;
            ms.Write(buf, 0, n);
            var arr = ms.ToArray();
            int idx = IndexOf(arr, sep);
            if (idx >= 0)
            {
                var headStr = Encoding.UTF8.GetString(arr, 0, idx);
                var bodyStart = idx + 4;
                var extraBody = new byte[arr.Length - bodyStart];
                Array.Copy(arr, bodyStart, extraBody, 0, extraBody.Length);

                var lines = headStr.Split("\r\n");
                if (lines.Length == 0) return null;
                var parts = lines[0].Split(' ');
                if (parts.Length < 2) return null;

                var req = new ParsedRequest
                {
                    Method = parts[0].ToUpperInvariant(),
                    InitialBody = extraBody
                };
                var rawTarget = parts[1];
                int qIdx = rawTarget.IndexOf('?');
                if (qIdx >= 0)
                {
                    req.Path = rawTarget[..qIdx];
                    foreach (var pair in rawTarget[(qIdx + 1)..].Split('&'))
                    {
                        var kv = pair.Split('=', 2);
                        if (!string.IsNullOrEmpty(kv[0]))
                            req.Query[Uri.UnescapeDataString(kv[0])] = kv.Length > 1 ? Uri.UnescapeDataString(kv[1]) : "";
                    }
                }
                else
                {
                    req.Path = rawTarget;
                }

                for (int i = 1; i < lines.Length; i++)
                {
                    int colon = lines[i].IndexOf(':');
                    if (colon > 0)
                        req.Headers[lines[i][..colon].Trim().ToLowerInvariant()] = lines[i][(colon + 1)..].Trim();
                }
                return req;
            }
        }
        return null;
    }

    private static async Task<long> StreamRequestBodyToFileAsync(NetworkStream stream, ParsedRequest req, string destPath, CancellationToken ct)
    {
        using var fs = new FileStream(destPath, FileMode.Create, FileAccess.Write, FileShare.None, 64 * 1024);
        long total = 0;

        if (req.IsChunked)
        {
            var pending = new List<byte>(req.InitialBody);
            byte[] tmp = new byte[64 * 1024];
            byte[] crlf = { 13, 10 };

            async Task<bool> FillAsync(int needed)
            {
                while (pending.Count < needed)
                {
                    int n = await stream.ReadAsync(tmp, ct);
                    if (n <= 0) return false;
                    for (int i = 0; i < n; i++) pending.Add(tmp[i]);
                }
                return true;
            }

            while (true)
            {
                int nl = IndexOf(pending.ToArray(), crlf);
                while (nl < 0)
                {
                    int n = await stream.ReadAsync(tmp, ct);
                    if (n <= 0) return total;
                    for (int i = 0; i < n; i++) pending.Add(tmp[i]);
                    nl = IndexOf(pending.ToArray(), crlf);
                }
                var sizeHex = Encoding.ASCII.GetString(pending.Take(nl).ToArray()).Split(';')[0].Trim();
                pending.RemoveRange(0, nl + 2);
                if (!int.TryParse(sizeHex, System.Globalization.NumberStyles.HexNumber, null, out int chunkLen) || chunkLen <= 0)
                    break;
                if (!await FillAsync(chunkLen + 2)) break;
                var chunkBytes = pending.Take(chunkLen).ToArray();
                await fs.WriteAsync(chunkBytes, ct);
                total += chunkLen;
                pending.RemoveRange(0, chunkLen + 2);
            }
        }
        else if (req.ContentLength > 0)
        {
            long remaining = req.ContentLength;
            if (req.InitialBody.Length > 0)
            {
                int take = (int)Math.Min(req.InitialBody.Length, remaining);
                await fs.WriteAsync(req.InitialBody.AsMemory(0, take), ct);
                total += take;
                remaining -= take;
            }
            var buf = new byte[64 * 1024];
            while (remaining > 0)
            {
                int toRead = (int)Math.Min(buf.Length, remaining);
                int n = await stream.ReadAsync(buf.AsMemory(0, toRead), ct);
                if (n <= 0) break;
                await fs.WriteAsync(buf.AsMemory(0, n), ct);
                total += n;
                remaining -= n;
            }
        }
        await fs.FlushAsync(ct);
        return total;
    }

    private static async Task<byte[]> ReadRequestBodyBytesAsync(NetworkStream stream, ParsedRequest req, int maxBytes, CancellationToken ct)
    {
        using var ms = new MemoryStream();
        if (req.ContentLength > 0)
        {
            int target = (int)Math.Min(req.ContentLength, maxBytes);
            if (req.InitialBody.Length > 0)
                ms.Write(req.InitialBody, 0, Math.Min(req.InitialBody.Length, target));
            var buf = new byte[8192];
            while (ms.Length < target)
            {
                int n = await stream.ReadAsync(buf.AsMemory(0, Math.Min(buf.Length, target - (int)ms.Length)), ct);
                if (n <= 0) break;
                ms.Write(buf, 0, n);
            }
        }
        else if (req.InitialBody.Length > 0)
        {
            ms.Write(req.InitialBody, 0, Math.Min(req.InitialBody.Length, maxBytes));
        }
        return ms.ToArray();
    }

    private static Task SendJsonAsync(NetworkStream stream, int status, string json)
    {
        return SendResponseAsync(stream, status, status < 300 ? "OK" : "Error", "application/json; charset=utf-8", Encoding.UTF8.GetBytes(json));
    }

    private static async Task SendResponseAsync(
        NetworkStream stream,
        int status,
        string reason,
        string contentType,
        byte[] body,
        Dictionary<string, string> extraHeaders = null)
    {
        var sb = new StringBuilder();
        sb.Append($"HTTP/1.1 {status} {reason}\r\n");
        sb.Append($"Content-Type: {contentType}\r\n");
        sb.Append($"Content-Length: {body.Length}\r\n");
        if (extraHeaders == null || !extraHeaders.ContainsKey("Cache-Control"))
            sb.Append("Cache-Control: no-store\r\n");
        sb.Append("X-Content-Type-Options: nosniff\r\n");
        sb.Append("X-Frame-Options: DENY\r\n");
        if (extraHeaders != null)
        {
            foreach (var kv in extraHeaders)
                sb.Append($"{kv.Key}: {kv.Value}\r\n");
        }
        sb.Append("Connection: close\r\n\r\n");

        await stream.WriteAsync(Encoding.UTF8.GetBytes(sb.ToString()));
        if (body.Length > 0)
            await stream.WriteAsync(body);
        await stream.FlushAsync();
    }

    private static int IndexOf(byte[] haystack, byte[] needle)
    {
        for (int i = 0; i <= haystack.Length - needle.Length; i++)
        {
            bool ok = true;
            for (int j = 0; j < needle.Length; j++)
            {
                if (haystack[i + j] != needle[j]) { ok = false; break; }
            }
            if (ok) return i;
        }
        return -1;
    }

    private static string UniqueFilePath(string dir, string rawName)
    {
        var safe = Path.GetFileName(rawName ?? "").Replace("..", "_").Replace("\"", "_");
        foreach (var c in Path.GetInvalidFileNameChars()) safe = safe.Replace(c, '_');
        if (string.IsNullOrWhiteSpace(safe) || safe == "." || safe == "..") safe = $"file_{DateTimeOffset.UtcNow.ToUnixTimeSeconds()}";
        var path = Path.Combine(dir, safe);
        if (!File.Exists(path)) return path;
        var stem = Path.GetFileNameWithoutExtension(safe);
        var ext = Path.GetExtension(safe);
        int i = 1;
        while (File.Exists(path))
        {
            path = Path.Combine(dir, $"{stem}_{i}{ext}");
            i++;
        }
        return path;
    }

    public static List<string> DetectAllLanIps()
    {
        var candidates = new List<(int prio, string ip)>();
        try
        {
            foreach (var nic in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (nic.OperationalStatus != OperationalStatus.Up) continue;
                if (nic.NetworkInterfaceType == NetworkInterfaceType.Loopback ||
                    nic.NetworkInterfaceType == NetworkInterfaceType.Tunnel) continue;
                var desc = (nic.Description + " " + nic.Name).ToLowerInvariant();
                if (desc.Contains("virtual") || desc.Contains("vmware") || desc.Contains("vbox") ||
                    desc.Contains("hyper-v") || desc.Contains("wintun") || desc.Contains("tap-") ||
                    desc.Contains("clash") || desc.Contains("mihomo") || desc.Contains("tailscale") ||
                    desc.Contains("wsl") || desc.Contains("vethernet"))
                    continue;

                int prio = nic.NetworkInterfaceType == NetworkInterfaceType.Wireless80211 ? 1
                    : (nic.NetworkInterfaceType == NetworkInterfaceType.Ethernet ? 2 : 3);

                foreach (var ua in nic.GetIPProperties().UnicastAddresses)
                {
                    if (ua.Address.AddressFamily == AddressFamily.InterNetwork)
                    {
                        var ip = ua.Address.ToString();
                        if (!ip.StartsWith("127.") && !ip.StartsWith("169.254."))
                            candidates.Add((prio, ip));
                    }
                }
            }
        }
        catch { }
        return candidates.OrderBy(c => c.prio).Select(c => c.ip).Distinct().ToList();
    }

    public static string DetectPrimaryLanIp() => DetectAllLanIps().FirstOrDefault();

    public static byte[] RenderTouchIconPng()
    {
        using var bmp = new Bitmap(180, 180);
        using var g = Graphics.FromImage(bmp);
        g.SmoothingMode = SmoothingMode.AntiAlias;
        using var brush = new LinearGradientBrush(
            new Rectangle(0, 0, 180, 180),
            Color.FromArgb(10, 132, 255),
            Color.FromArgb(37, 99, 235),
            45f);
        g.FillRectangle(brush, 0, 0, 180, 180);

        using var pen = new Pen(Color.White, 11f) { StartCap = LineCap.Round, EndCap = LineCap.Round };
        g.DrawArc(pen, 38, 38, 104, 104, 145, 250);
        g.DrawArc(pen, 58, 58, 64, 64, 145, 250);
        g.FillEllipse(Brushes.White, 78, 78, 24, 24);

        using var ms = new MemoryStream();
        bmp.Save(ms, ImageFormat.Png);
        return ms.ToArray();
    }
}
