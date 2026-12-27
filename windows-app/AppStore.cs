using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace AirBridgeWin;

public class PeerIdentity
{
    public string Id { get; set; } = "";
    public string Name { get; set; } = "";
    public string Model { get; set; } = "";
    public string Token { get; set; } = "";
    public string Ip { get; set; }
    public bool IsTrusted { get; set; }
}

public class AppStore
{
    public static AppStore Shared { get; } = new();

    private readonly object _lock = new();
    private readonly string _stateFilePath;
    private readonly ConcurrentDictionary<string, WinNearbyPeer> _guestsByToken = new();
    private readonly ConcurrentDictionary<Guid, Action<string, string>> _sseListeners = new();
    private readonly ConcurrentDictionary<string, bool> _onlinePeerIds = new();

    public string DownloadsDir { get; }
    public WinAppSettings Settings { get; private set; } = new();
    public List<WinTrustedContact> Contacts { get; } = new();
    public List<WinNearbyPeer> NearbyPeers { get; } = new();
    public List<WinTransferItem> Transfers { get; } = new();

    public string PrimaryIp { get; set; }
    public bool IsServerRunning { get; set; }

    public event Action StateChanged;
    public event Action<WinNearbyPeer> PostTransferContactOffer;

    public string BestUrl => string.IsNullOrEmpty(PrimaryIp)
        ? $"http://127.0.0.1:{Settings.Port}"
        : $"http://{PrimaryIp}:{Settings.Port}";

    private AppStore()
    {
        var appData = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData),
            "AirBridge"
        );
        Directory.CreateDirectory(appData);
        _stateFilePath = Path.Combine(appData, "state.json");

        var userProfile = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
        DownloadsDir = Path.Combine(userProfile, "Downloads", "AirBridge");
        Directory.CreateDirectory(DownloadsDir);

        LoadFromDisk();
    }

    public void NotifyStateChanged()
    {
        StateChanged?.Invoke();
    }

    public Guid AddSseListener(Action<string, string> callback)
    {
        var id = Guid.NewGuid();
        _sseListeners[id] = callback;
        return id;
    }

    public void RemoveSseListener(Guid id)
    {
        _sseListeners.TryRemove(id, out _);
    }

    public void EmitSse(string targetPeerId, string jsonPayload)
    {
        foreach (var cb in _sseListeners.Values)
        {
            try { cb(targetPeerId, jsonPayload); } catch { }
        }
    }

    public void MarkOnline(string peerId, bool online)
    {
        if (online) _onlinePeerIds[peerId] = true;
        else _onlinePeerIds.TryRemove(peerId, out _);
        NotifyStateChanged();
    }

    public bool IsOnline(string peerId) => _onlinePeerIds.ContainsKey(peerId);
    public bool HasAnyOnlinePeer() => !_onlinePeerIds.IsEmpty;

    public PeerIdentity RegisterOrRefreshGuest(string existingToken, string deviceName, string deviceModel, string remoteIp)
    {
        lock (_lock)
        {
            if (!string.IsNullOrEmpty(existingToken))
            {
                var contact = Contacts.FirstOrDefault(c => c.Token == existingToken);
                if (contact != null)
                {
                    contact.LastIp = remoteIp;
                    contact.LastSeenAt = DateTime.UtcNow;
                    SaveToDiskLocked();
                    UpsertNearbyPeerLocked(new WinNearbyPeer
                    {
                        Id = contact.Id,
                        Name = contact.Name,
                        DeviceModel = contact.DeviceModel,
                        Ip = remoteIp,
                        Port = 0,
                        Kind = WinPeerKind.WebSession,
                        Token = contact.Token,
                        IsTrustedContact = true,
                        LastSeenAt = DateTime.UtcNow
                    });
                    NotifyStateChanged();
                    return new PeerIdentity
                    {
                        Id = contact.Id,
                        Name = contact.Name,
                        Model = contact.DeviceModel,
                        Token = contact.Token,
                        Ip = remoteIp,
                        IsTrusted = true
                    };
                }
            }

            var cleanName = string.IsNullOrWhiteSpace(deviceName) ? "附近手机" : deviceName.Trim();
            var cleanModel = string.IsNullOrWhiteSpace(deviceModel) ? "iPhone / 手机" : deviceModel.Trim();

            if (!string.IsNullOrEmpty(existingToken) && _guestsByToken.TryGetValue(existingToken, out var guest))
            {
                guest.Name = cleanName;
                guest.DeviceModel = cleanModel;
                guest.Ip = remoteIp;
                guest.LastSeenAt = DateTime.UtcNow;
                UpsertNearbyPeerLocked(guest);
                NotifyStateChanged();
                return new PeerIdentity
                {
                    Id = guest.Id,
                    Name = guest.Name,
                    Model = guest.DeviceModel,
                    Token = guest.Token,
                    Ip = remoteIp,
                    IsTrusted = false
                };
            }

            var token = RandomToken();
            var newGuest = new WinNearbyPeer
            {
                Id = "guest_" + Guid.NewGuid().ToString("N")[..8],
                Name = cleanName,
                DeviceModel = cleanModel,
                Ip = remoteIp,
                Port = 0,
                Kind = WinPeerKind.WebSession,
                Token = token,
                IsTrustedContact = false,
                LastSeenAt = DateTime.UtcNow
            };
            _guestsByToken[token] = newGuest;
            UpsertNearbyPeerLocked(newGuest);
            NotifyStateChanged();
            return new PeerIdentity
            {
                Id = newGuest.Id,
                Name = newGuest.Name,
                Model = newGuest.DeviceModel,
                Token = token,
                Ip = remoteIp,
                IsTrusted = false
            };
        }
    }

    public PeerIdentity ResolveToken(string token)
    {
        if (string.IsNullOrWhiteSpace(token)) return null;
        lock (_lock)
        {
            var c = Contacts.FirstOrDefault(x => x.Token == token);
            if (c != null)
            {
                return new PeerIdentity
                {
                    Id = c.Id,
                    Name = c.Name,
                    Model = c.DeviceModel,
                    Token = c.Token,
                    Ip = c.LastIp,
                    IsTrusted = true
                };
            }
            if (_guestsByToken.TryGetValue(token, out var g))
            {
                return new PeerIdentity
                {
                    Id = g.Id,
                    Name = g.Name,
                    Model = g.DeviceModel,
                    Token = g.Token,
                    Ip = g.Ip,
                    IsTrusted = false
                };
            }
            return null;
        }
    }

    public void UpsertNearbyPeer(WinNearbyPeer peer)
    {
        lock (_lock)
        {
            UpsertNearbyPeerLocked(peer);
        }
        NotifyStateChanged();
    }

    private void UpsertNearbyPeerLocked(WinNearbyPeer peer)
    {
        var matched = Contacts.FirstOrDefault(c =>
            c.Id == peer.Id || c.Token == peer.Token || (c.LastIp == peer.Ip && c.PeerKind == peer.Kind));
        if (matched != null)
        {
            peer.IsTrustedContact = true;
            peer.Name = matched.Name;
        }

        var idx = NearbyPeers.FindIndex(p => p.Id == peer.Id || (p.Ip == peer.Ip && p.Kind == peer.Kind));
        if (idx >= 0) NearbyPeers[idx] = peer;
        else NearbyPeers.Insert(0, peer);
    }

    public void PruneStalePeers(int maxAgeSeconds = 45)
    {
        var cutoff = DateTime.UtcNow.AddSeconds(-maxAgeSeconds);
        bool changed;
        lock (_lock)
        {
            changed = NearbyPeers.RemoveAll(p => p.LastSeenAt < cutoff && !_onlinePeerIds.ContainsKey(p.Id)) > 0;
        }
        if (changed) NotifyStateChanged();
    }

    public void PromoteToContact(string peerId, string name, string model, string token, string ip, int? port, WinPeerKind kind)
    {
        var finalName = string.IsNullOrWhiteSpace(name) ? "我的手机" : name.Trim();
        var finalToken = string.IsNullOrWhiteSpace(token) ? RandomToken() : token;
        lock (_lock)
        {
            var existing = Contacts.FirstOrDefault(c => c.Id == peerId || c.Token == finalToken);
            if (existing != null)
            {
                existing.Name = finalName;
                existing.LastIp = ip ?? existing.LastIp;
                existing.PeerPort = port ?? existing.PeerPort;
                existing.PeerKind = kind;
                existing.LastSeenAt = DateTime.UtcNow;
            }
            else
            {
                Contacts.Add(new WinTrustedContact
                {
                    Id = string.IsNullOrWhiteSpace(peerId) ? Guid.NewGuid().ToString() : peerId,
                    Name = finalName,
                    DeviceModel = model ?? "Mobile",
                    Token = finalToken,
                    LastIp = ip,
                    PeerPort = port,
                    PeerKind = kind,
                    AutoAccept = true,
                    CreatedAt = DateTime.UtcNow,
                    LastSeenAt = DateTime.UtcNow
                });
            }

            foreach (var t in Transfers.Where(t => t.ContactId == peerId || t.PeerToken == finalToken))
            {
                t.ContactName = finalName;
                t.IsFromTrustedContact = true;
            }
            foreach (var p in NearbyPeers.Where(p => p.Id == peerId || p.Token == finalToken))
            {
                p.IsTrustedContact = true;
                p.Name = finalName;
            }
            SaveToDiskLocked();
        }
        EmitSse(peerId, $"{{\"type\":\"promoted\",\"contactName\":\"{EscapeJson(finalName)}\",\"autoAccept\":true}}");
        NotifyStateChanged();
    }

    public void RemoveContact(string contactId)
    {
        lock (_lock)
        {
            Contacts.RemoveAll(c => c.Id == contactId);
            foreach (var p in NearbyPeers.Where(p => p.Id == contactId))
                p.IsTrustedContact = false;
            SaveToDiskLocked();
        }
        NotifyStateChanged();
    }

    public void OfferAddContactIfUntrusted(string peerId, string name, string model, string token, string ip, int? port, WinPeerKind kind)
    {
        bool exists;
        lock (_lock)
        {
            exists = Contacts.Any(c => c.Id == peerId || c.Token == token || (ip != null && c.LastIp == ip && c.Name == name));
        }
        if (!exists)
        {
            PostTransferContactOffer?.Invoke(new WinNearbyPeer
            {
                Id = peerId,
                Name = name,
                DeviceModel = model,
                Token = token,
                Ip = ip ?? "",
                Port = port ?? 0,
                Kind = kind
            });
        }
    }

    /// <summary>
    /// Zero-copy outgoing file registration: points directly to original file path (0 extra disk space!).
    /// </summary>
    public WinTransferItem QueueOutgoingFile(string targetId, string targetName, bool isTrusted, string originalPath)
    {
        var info = new FileInfo(originalPath);
        if (!info.Exists) return null;

        var item = new WinTransferItem
        {
            Id = Guid.NewGuid().ToString(),
            Direction = WinTransferDirection.Outgoing,
            Kind = WinTransferKind.File,
            ContactId = targetId,
            ContactName = targetName,
            PeerModel = "Shared Hub",
            PeerKind = WinPeerKind.WebSession,
            IsFromTrustedContact = isTrusted,
            IsShared = true,
            FileName = info.Name,
            MimeType = GuessMime(info.Name),
            SizeBytes = info.Length,
            LocalPath = info.FullName,
            CreatedAt = DateTime.UtcNow,
            DownloadedByPeer = false
        };
        RecordTransfer(item, broadcastToAll: true);
        return item;
    }

    public WinTransferItem QueueOutgoingText(string targetId, string targetName, bool isTrusted, string text)
    {
        var item = new WinTransferItem
        {
            Id = Guid.NewGuid().ToString(),
            Direction = WinTransferDirection.Outgoing,
            Kind = WinTransferKind.Text,
            ContactId = targetId,
            ContactName = targetName,
            PeerModel = "Shared Hub",
            PeerKind = WinPeerKind.WebSession,
            IsFromTrustedContact = isTrusted,
            IsShared = true,
            FileName = "文本消息",
            MimeType = "text/plain",
            SizeBytes = Encoding.UTF8.GetByteCount(text),
            TextContent = text,
            CreatedAt = DateTime.UtcNow,
            DownloadedByPeer = false
        };
        RecordTransfer(item, broadcastToAll: true);
        return item;
    }

    public void RecordTransfer(WinTransferItem item, bool broadcastToAll = true)
    {
        lock (_lock)
        {
            Transfers.Insert(0, item);
            if (Transfers.Count > 200)
                Transfers.RemoveRange(200, Transfers.Count - 200);
            SaveToDiskLocked();
        }
        var json = TransferToJsonString(item);
        EmitSse(broadcastToAll ? "*" : item.ContactId, $"{{\"type\":\"new_item\",\"item\":{json}}}");
        NotifyStateChanged();
    }

    public void ForwardItemToAllPhones(WinTransferItem src)
    {
        var item = new WinTransferItem
        {
            Id = Guid.NewGuid().ToString(),
            Direction = WinTransferDirection.Outgoing,
            Kind = src.Kind,
            ContactId = "*",
            ContactName = "所有手机（共享池）",
            PeerModel = "Shared Hub",
            IsFromTrustedContact = true,
            IsShared = true,
            FileName = src.FileName,
            MimeType = src.MimeType,
            SizeBytes = src.SizeBytes,
            TextContent = src.TextContent,
            LocalPath = src.LocalPath,
            CreatedAt = DateTime.UtcNow,
            DownloadedByPeer = false
        };
        RecordTransfer(item, broadcastToAll: true);
    }

    public void MarkDownloaded(string itemId)
    {
        lock (_lock)
        {
            var t = Transfers.FirstOrDefault(x => x.Id == itemId);
            if (t != null)
            {
                t.DownloadedByPeer = true;
                SaveToDiskLocked();
            }
        }
        NotifyStateChanged();
    }

    /// <summary>
    /// Removes only the history entry; NEVER deletes user's local files on disk.
    /// </summary>
    public void DeleteTransferRecord(string itemId)
    {
        lock (_lock)
        {
            Transfers.RemoveAll(x => x.Id == itemId);
            SaveToDiskLocked();
        }
        NotifyStateChanged();
    }

    public List<WinTransferItem> GetHubItemsForPeer(string peerId)
    {
        lock (_lock)
        {
            return Transfers.Where(t => t.IsShared || t.ContactId == peerId || t.ContactId == "*").Take(50).ToList();
        }
    }

    public WinTransferItem GetTransferById(string itemId)
    {
        lock (_lock)
        {
            return Transfers.FirstOrDefault(x => x.Id == itemId);
        }
    }

    public (List<WinTrustedContact> contacts, List<WinNearbyPeer> peers, List<WinTransferItem> transfers) Snapshot()
    {
        lock (_lock)
        {
            return (Contacts.ToList(), NearbyPeers.ToList(), Transfers.ToList());
        }
    }

    public void UpdateSettings(Action<WinAppSettings> mutate)
    {
        lock (_lock)
        {
            mutate(Settings);
            SaveToDiskLocked();
        }
        NotifyStateChanged();
    }

    private void SaveToDiskLocked()
    {
        try
        {
            var state = new PersistedWinState
            {
                Settings = Settings,
                Contacts = Contacts,
                Transfers = Transfers
            };
            var json = JsonSerializer.Serialize(state, new JsonSerializerOptions { WriteIndented = true });
            File.WriteAllText(_stateFilePath, json, Encoding.UTF8);
        }
        catch { }
    }

    private void LoadFromDisk()
    {
        try
        {
            if (!File.Exists(_stateFilePath)) return;
            var json = File.ReadAllText(_stateFilePath, Encoding.UTF8);
            var state = JsonSerializer.Deserialize<PersistedWinState>(json);
            if (state == null) return;
            if (state.Settings != null) Settings = state.Settings;
            if (state.Contacts != null) Contacts.AddRange(state.Contacts);
            if (state.Transfers != null) Transfers.AddRange(state.Transfers);
        }
        catch { }
    }

    public static string RandomToken()
    {
        var bytes = RandomNumberGenerator.GetBytes(24);
        return Convert.ToBase64String(bytes).Replace("+", "-").Replace("/", "_").TrimEnd('=');
    }

    public static string GuessMime(string name)
    {
        return Path.GetExtension(name).ToLowerInvariant() switch
        {
            ".jpg" or ".jpeg" => "image/jpeg",
            ".png" => "image/png",
            ".heic" => "image/heic",
            ".gif" => "image/gif",
            ".webp" => "image/webp",
            ".mp4" or ".m4v" => "video/mp4",
            ".mov" => "video/quicktime",
            ".pdf" => "application/pdf",
            ".zip" => "application/zip",
            ".txt" => "text/plain",
            _ => "application/octet-stream"
        };
    }

    public static string FormatBytes(long bytes)
    {
        if (bytes < 1024) return $"{bytes} B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return $"{kb:F1} KB";
        double mb = kb / 1024.0;
        if (mb < 1024) return $"{mb:F1} MB";
        return $"{mb / 1024.0:F2} GB";
    }

    public static string EscapeJson(string s)
    {
        if (s == null) return "";
        return s.Replace("\\", "\\\\").Replace("\"", "\\\"").Replace("\n", "\\n").Replace("\r", "\\r").Replace("\t", "\\t");
    }

    public static string TransferToJsonString(WinTransferItem t)
    {
        var dir = t.Direction == WinTransferDirection.Incoming ? "INCOMING" : "OUTGOING";
        var kind = t.Kind == WinTransferKind.File ? "FILE" : "TEXT";
        var textField = t.TextContent != null ? $"\"{EscapeJson(t.TextContent)}\"" : "null";
        var ms = new DateTimeOffset(t.CreatedAt.Kind == DateTimeKind.Utc ? t.CreatedAt : t.CreatedAt.ToUniversalTime()).ToUnixTimeMilliseconds();
        return $"{{\"id\":\"{EscapeJson(t.Id)}\",\"direction\":\"{dir}\",\"kind\":\"{kind}\",\"contactId\":\"{EscapeJson(t.ContactId)}\",\"contactName\":\"{EscapeJson(t.ContactName)}\",\"fileName\":\"{EscapeJson(t.FileName)}\",\"mimeType\":\"{EscapeJson(t.MimeType)}\",\"sizeBytes\":{t.SizeBytes},\"textContent\":{textField},\"status\":\"COMPLETED\",\"createdAt\":{ms},\"downloadedByPeer\":{(t.DownloadedByPeer ? "true" : "false")}}}";
    }
}
