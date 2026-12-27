using System;
using System.Collections.Generic;

namespace AirBridgeWin;

public enum WinTransferDirection
{
    Incoming,
    Outgoing
}

public enum WinTransferKind
{
    File,
    Text
}

public enum WinPeerKind
{
    AndroidApp,
    WebSession
}

public class WinNearbyPeer
{
    public string Id { get; set; } = "";
    public string Name { get; set; } = "";
    public string DeviceModel { get; set; } = "";
    public string Ip { get; set; } = "";
    public int Port { get; set; }
    public WinPeerKind Kind { get; set; } = WinPeerKind.WebSession;
    public string Token { get; set; } = "";
    public bool IsTrustedContact { get; set; }
    public DateTime LastSeenAt { get; set; } = DateTime.UtcNow;
}

public class WinTrustedContact
{
    public string Id { get; set; } = "";
    public string Name { get; set; } = "";
    public string DeviceModel { get; set; } = "";
    public string Token { get; set; } = "";
    public string LastIp { get; set; }
    public int? PeerPort { get; set; }
    public WinPeerKind PeerKind { get; set; } = WinPeerKind.WebSession;
    public bool AutoAccept { get; set; } = true;
    public DateTime CreatedAt { get; set; } = DateTime.UtcNow;
    public DateTime LastSeenAt { get; set; } = DateTime.UtcNow;
}

public class WinTransferItem
{
    public string Id { get; set; } = "";
    public WinTransferDirection Direction { get; set; }
    public WinTransferKind Kind { get; set; }
    public string ContactId { get; set; } = "";
    public string ContactName { get; set; } = "";
    public string PeerModel { get; set; } = "Mobile";
    public string PeerIp { get; set; }
    public int? PeerPort { get; set; }
    public WinPeerKind PeerKind { get; set; } = WinPeerKind.WebSession;
    public string PeerToken { get; set; }
    public bool IsFromTrustedContact { get; set; }
    public bool IsShared { get; set; } = true;
    public string FileName { get; set; } = "";
    public string MimeType { get; set; } = "application/octet-stream";
    public long SizeBytes { get; set; }
    public string TextContent { get; set; }
    public string LocalPath { get; set; }
    public DateTime CreatedAt { get; set; } = DateTime.UtcNow;
    public bool DownloadedByPeer { get; set; }
}

public class WinAppSettings
{
    public string DeviceName { get; set; } = Environment.MachineName;
    public int Port { get; set; } = 8766;
    public bool AutoCopyText { get; set; } = true;
    public bool AutoOpenUrls { get; set; } = true;
    public bool ShowNotifications { get; set; } = true;
}

public class PersistedWinState
{
    public WinAppSettings Settings { get; set; } = new();
    public List<WinTrustedContact> Contacts { get; set; } = new();
    public List<WinTransferItem> Transfers { get; set; } = new();
}
