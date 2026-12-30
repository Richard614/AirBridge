package com.airbridge.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.LaptopMac
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Notes
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PhoneIphone
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.airbridge.app.data.ContactRepository
import com.airbridge.app.model.AppSettings
import com.airbridge.app.model.NearbyPeer
import com.airbridge.app.model.NearbyPeerKind
import com.airbridge.app.model.PostTransferContactPrompt
import com.airbridge.app.model.ServerRuntimeState
import com.airbridge.app.model.TransferDirection
import com.airbridge.app.model.TransferItem
import com.airbridge.app.model.TransferKind
import com.airbridge.app.model.TransferStatus
import com.airbridge.app.model.TrustedContact
import com.airbridge.app.net.LanDiscoveryManager
import com.airbridge.app.net.NetworkUtils
import com.airbridge.app.service.AirBridgeService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class PendingSharePayload(
    val uris: List<Uri> = emptyList(),
    val text: String? = null
) {
    val isEmpty: Boolean get() = uris.isEmpty() && text.isNullOrBlank()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AirBridgeScreen(
    repository: ContactRepository,
    pendingShare: PendingSharePayload?,
    onClearPendingShare: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val runtimeState by repository.runtimeState.collectAsState()
    val contacts by repository.contacts.collectAsState()
    val nearbyPeers by repository.nearbyPeers.collectAsState()
    val transfers by repository.transfers.collectAsState()
    val settings by repository.settings.collectAsState()
    val pendingApprovals by repository.pendingApprovals.collectAsState()
    val postTransferPrompt by repository.postTransferPrompt.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }
    var showQrFallbackDialog by remember { mutableStateOf(false) }
    var showManualConnectDialog by remember { mutableStateOf(false) }
    var showRemoteConfigDialog by remember { mutableStateOf(false) }
    var showTextComposer by remember { mutableStateOf(false) }
    var passivePeerHelpTarget by remember { mutableStateOf<NearbyPeer?>(null) }

    fun openRemoteControlUrl(host: String, port: Int) {
        val url = "http://$host:$port/remote"
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            context.startActivity(intent)
        }.onFailure {
            Toast.makeText(context, "无法打开浏览器：$url", Toast.LENGTH_SHORT).show()
        }
    }

    // Staged files/media/text picked right from the Home screen before picking a device
    var stagedUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var stagedText by remember { mutableStateOf<String?>(null) }
    var isSending by remember { mutableStateOf(false) }

    val mediaPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia()
    ) { uris ->
        if (uris.isNotEmpty()) {
            stagedUris = (stagedUris + uris).distinct()
            Toast.makeText(context, "已选 ${stagedUris.size} 个媒体/文件，请点击下方设备发送", Toast.LENGTH_SHORT).show()
        }
    }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            stagedUris = (stagedUris + uris).distinct()
            Toast.makeText(context, "已选 ${stagedUris.size} 个媒体/文件，请点击下方设备发送", Toast.LENGTH_SHORT).show()
        }
    }

    fun sendToPeer(
        peerId: String,
        peerName: String,
        peerModel: String,
        peerKind: NearbyPeerKind,
        peerIp: String?,
        peerPort: Int?,
        peerToken: String?,
        isTrusted: Boolean,
        uris: List<Uri>,
        text: String?
    ) {
        if (uris.isEmpty() && text.isNullOrBlank()) {
            Toast.makeText(context, "请先在上方选择「媒体」「文件」或「文字」", Toast.LENGTH_SHORT).show()
            return
        }
        if (peerKind == NearbyPeerKind.APPLE_MDNS) {
            passivePeerHelpTarget = NearbyPeer(
                id = peerId,
                name = peerName,
                deviceModel = peerModel,
                ip = peerIp ?: "",
                port = peerPort ?: 0,
                kind = peerKind
            )
            return
        }

        scope.launch {
            isSending = true
            var okCount = 0
            var failReason: String? = null

            withContext(Dispatchers.IO) {
                if (peerKind == NearbyPeerKind.MAC_AGENT && !peerIp.isNullOrBlank() && peerPort != null && peerPort > 0) {
                    val agentPeer = NearbyPeer(
                        id = peerId,
                        name = peerName,
                        deviceModel = peerModel,
                        ip = peerIp,
                        port = peerPort,
                        kind = NearbyPeerKind.MAC_AGENT,
                        token = peerToken,
                        isTrustedContact = isTrusted
                    )
                    if (!text.isNullOrBlank()) {
                        if (LanDiscoveryManager.pushTextToMacAgent(agentPeer, text, settings.deviceName)) {
                            repository.addTransfer(
                                TransferItem(
                                    id = UUID.randomUUID().toString(),
                                    direction = TransferDirection.OUTGOING,
                                    kind = TransferKind.TEXT,
                                    contactId = peerId,
                                    contactName = peerName,
                                    peerModel = peerModel,
                                    peerIp = peerIp,
                                    peerPort = peerPort,
                                    peerKind = NearbyPeerKind.MAC_AGENT,
                                    peerToken = peerToken,
                                    isFromTrustedContact = isTrusted,
                                    fileName = "文本消息",
                                    mimeType = "text/plain",
                                    sizeBytes = text.toByteArray(Charsets.UTF_8).size.toLong(),
                                    textContent = text,
                                    status = TransferStatus.COMPLETED,
                                    downloadedByPeer = true
                                )
                            )
                            okCount++
                        } else {
                            failReason = "Mac 接收端未响应"
                        }
                    }
                    uris.forEach { uri ->
                        val (ok, resultName) = LanDiscoveryManager.pushUriToMacAgent(
                            context,
                            agentPeer,
                            uri,
                            settings.deviceName
                        )
                        if (ok) {
                            repository.addTransfer(
                                TransferItem(
                                    id = UUID.randomUUID().toString(),
                                    direction = TransferDirection.OUTGOING,
                                    kind = TransferKind.FILE,
                                    contactId = peerId,
                                    contactName = peerName,
                                    peerModel = peerModel,
                                    peerIp = peerIp,
                                    peerPort = peerPort,
                                    peerKind = NearbyPeerKind.MAC_AGENT,
                                    peerToken = peerToken,
                                    isFromTrustedContact = isTrusted,
                                    fileName = resultName,
                                    mimeType = ContactRepository.guessMimeFromName(resultName),
                                    sizeBytes = 0L,
                                    status = TransferStatus.COMPLETED,
                                    downloadedByPeer = true
                                )
                            )
                            okCount++
                        } else {
                            failReason = resultName
                        }
                    }
                } else {
                    // WEB_SESSION or TrustedContact over SSE/HTTP outbox
                    if (!text.isNullOrBlank()) {
                        repository.queueOutgoingText(peerId, peerName, text, isTrusted)
                        okCount++
                    }
                    uris.forEach { uri ->
                        if (repository.queueOutgoingUri(peerId, peerName, uri, isTrusted) != null) {
                            okCount++
                        }
                    }
                }
            }

            isSending = false
            if (okCount > 0) {
                stagedUris = emptyList()
                stagedText = null
                Toast.makeText(context, "已发送 $okCount 项给 $peerName", Toast.LENGTH_SHORT).show()
                if (!isTrusted) {
                    repository.offerAddContactAfterTransfer(
                        PostTransferContactPrompt(
                            peerId = peerId,
                            peerName = peerName,
                            deviceModel = peerModel,
                            token = peerToken ?: peerId,
                            ip = peerIp,
                            port = peerPort,
                            peerKind = peerKind
                        )
                    )
                }
            } else {
                Toast.makeText(context, failReason ?: "发送失败，请确认设备在线", Toast.LENGTH_LONG).show()
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "灵犀隔空",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        val subtitleText = buildString {
                            if (runtimeState.isHotspotActive) append("热点 · ")
                            append(runtimeState.ipUrl ?: "未连接 Wi-Fi / 热点")
                            if (runtimeState.isVpnActive) {
                                append(" · VPN 已开")
                            }
                        }
                        Text(
                            text = subtitleText,
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = {
                        AirBridgeService.scanNow(context)
                        Toast.makeText(context, "正在重新搜索局域网附近设备...", Toast.LENGTH_SHORT).show()
                    }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "扫描附近设备")
                    }
                    IconButton(onClick = { showQrFallbackDialog = true }) {
                        Icon(Icons.Rounded.QrCode2, contentDescription = "直连地址与二维码")
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Rounded.Wifi, contentDescription = null) },
                    label = { Text("隔空传输") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Rounded.History, contentDescription = null) },
                    label = { Text("记录") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Rounded.Settings, contentDescription = null) },
                    label = { Text("联络人与设置") }
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (selectedTab) {
                0 -> HomeTab(
                    runtimeState = runtimeState,
                    settings = settings,
                    contacts = contacts,
                    nearbyPeers = nearbyPeers,
                    stagedUris = stagedUris,
                    stagedText = stagedText,
                    isSending = isSending,
                    onPickMedia = {
                        mediaPicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                        )
                    },
                    onPickFiles = { filePicker.launch(arrayOf("*/*")) },
                    onOpenTextComposer = { showTextComposer = true },
                    onPasteClipboard = {
                        val txt = readClipboardText(context)
                        if (txt.isNullOrBlank()) {
                            Toast.makeText(context, "剪贴板里没有文字", Toast.LENGTH_SHORT).show()
                        } else {
                            stagedText = txt
                            Toast.makeText(context, "已载入剪贴板文字，点击下方设备即可发送", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onClearStaged = {
                        stagedUris = emptyList()
                        stagedText = null
                    },
                    onScanNow = {
                        AirBridgeService.scanNow(context)
                        Toast.makeText(context, "正在刷新局域网与 5G 远程设备...", Toast.LENGTH_SHORT).show()
                    },
                    onOpenManualConnect = { showManualConnectDialog = true },
                    onOpenRemoteConfig = { showRemoteConfigDialog = true },
                    onSendToRemoteHost = {
                        val rHost = settings.remoteHost.trim()
                        val rPort = settings.remotePort
                        if (rHost.isBlank()) {
                            showRemoteConfigDialog = true
                        } else {
                            sendToPeer(
                                peerId = "pc_$rHost",
                                peerName = settings.remoteName.ifBlank { "远程电脑 ($rHost)" },
                                peerModel = "5G 远程直连 · 灵犀电脑端",
                                peerKind = NearbyPeerKind.MAC_AGENT,
                                peerIp = rHost,
                                peerPort = rPort,
                                peerToken = "pc_$rHost",
                                isTrusted = true,
                                uris = stagedUris,
                                text = stagedText
                            )
                        }
                    },
                    onOpenRemoteControl = { host, port -> openRemoteControlUrl(host, port) },
                    onCopyAddress = {
                        copyToClipboard(context, runtimeState.bestReachableUrl)
                        Toast.makeText(context, "已复制局域网直连地址：${runtimeState.bestReachableUrl}", Toast.LENGTH_SHORT).show()
                    },
                    onShowQrFallback = { showQrFallbackDialog = true },
                    onSendToContact = { contact ->
                        val activePeer = nearbyPeers.firstOrNull {
                            it.contactId == contact.id || it.id == contact.id ||
                                (!contact.lastIp.isNullOrBlank() && it.ip == contact.lastIp && it.kind == NearbyPeerKind.MAC_AGENT)
                        }
                        val effectiveKind = activePeer?.kind ?: contact.peerKind
                        val effectiveIp = activePeer?.ip ?: contact.lastIp
                        val effectivePort = activePeer?.port?.takeIf { it > 0 } ?: contact.peerPort
                        sendToPeer(
                            peerId = contact.id,
                            peerName = contact.name,
                            peerModel = contact.deviceModel,
                            peerKind = effectiveKind,
                            peerIp = effectiveIp,
                            peerPort = effectivePort,
                            peerToken = contact.token,
                            isTrusted = true,
                            uris = stagedUris,
                            text = stagedText
                        )
                    },
                    onSendToNearbyPeer = { peer ->
                        sendToPeer(
                            peerId = peer.id,
                            peerName = peer.name,
                            peerModel = peer.deviceModel,
                            peerKind = peer.kind,
                            peerIp = peer.ip,
                            peerPort = peer.port.takeIf { it > 0 },
                            peerToken = peer.token,
                            isTrusted = peer.isTrustedContact,
                            uris = stagedUris,
                            text = stagedText
                        )
                    },
                    onQuickAddContact = { peer ->
                        repository.promoteToTrustedContact(
                            peerId = peer.id,
                            name = peer.name,
                            deviceModel = peer.deviceModel,
                            token = peer.token,
                            ip = peer.ip,
                            port = peer.port.takeIf { it > 0 },
                            peerKind = peer.kind
                        )
                        Toast.makeText(context, "已将 ${peer.name} 登记为永久联络人", Toast.LENGTH_SHORT).show()
                    }
                )

                1 -> HistoryTab(
                    transfers = transfers,
                    contacts = contacts,
                    onCopyText = { text ->
                        copyToClipboard(context, text)
                        Toast.makeText(context, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
                    },
                    onOpenFile = { item -> openReceivedItem(context, item) },
                    onPromoteFromHistory = { item ->
                        repository.promoteToTrustedContact(
                            peerId = item.contactId,
                            name = item.contactName,
                            deviceModel = item.peerModel,
                            token = item.peerToken,
                            ip = item.peerIp,
                            port = item.peerPort,
                            peerKind = item.peerKind
                        )
                        Toast.makeText(context, "已将 ${item.contactName} 添加为联络人", Toast.LENGTH_SHORT).show()
                    },
                    onDelete = { id -> repository.deleteTransfer(id) }
                )

                2 -> ContactsAndSettingsTab(
                    contacts = contacts,
                    settings = settings,
                    runtimeState = runtimeState,
                    onToggleService = { enabled ->
                        if (enabled) AirBridgeService.start(context) else AirBridgeService.stop(context)
                    },
                    onToggleAutoAccept = { contact, enabled ->
                        repository.updateContact(contact.id) { it.copy(autoAccept = enabled) }
                    },
                    onSetDefault = { contact -> repository.setDefaultContact(contact.id) },
                    onCopyShortcutUrl = { contact ->
                        val url = "${runtimeState.bestReachableUrl}/api/quick-upload?token=${
                            URLEncoder.encode(contact.token, "UTF-8")
                        }"
                        copyToClipboard(context, url)
                        Toast.makeText(context, "已复制 iOS/Mac 快捷指令直传链接", Toast.LENGTH_LONG).show()
                    },
                    onDeleteContact = { contact -> repository.removeContact(contact.id) },
                    onSaveSettings = { updated ->
                        repository.updateSettings { updated }
                        AirBridgeService.restart(context)
                        Toast.makeText(context, "设置已保存并刷新服务", Toast.LENGTH_SHORT).show()
                    }
                )
            }
        }
    }

    // Manual PC (Windows/Mac) IP Connect Dialog (100% fallback when router/firewall blocks UDP discovery!)
    if (showManualConnectDialog) {
        ManualPcConnectDialog(
            onConnect = { rawInput ->
                val cleaned = rawInput.trim()
                    .removePrefix("http://")
                    .removePrefix("https://")
                    .substringBefore('/')
                val host = cleaned.substringBefore(':').trim()
                val port = cleaned.substringAfter(':', "8766").toIntOrNull() ?: 8766
                if (host.isBlank()) {
                    Toast.makeText(context, "请输入电脑显示的局域网 IP，例如 192.168.1.10", Toast.LENGTH_SHORT).show()
                    return@ManualPcConnectDialog
                }
                showManualConnectDialog = false
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        LanDiscoveryManager.probePcHost(host, port)
                    }
                    if (result != null) {
                        repository.upsertNearbyPeer(result)
                        if (LanDiscoveryManager.isTailscaleIp(host)) {
                            repository.updateSettings {
                                it.copy(remoteHost = host, remotePort = port, remoteName = result.name)
                            }
                            Toast.makeText(context, "已绑定 5G 远程电脑：${result.name} (${result.ip})", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(context, "已连接电脑：${result.name} (${result.ip})", Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        Toast.makeText(context, "连不上 $host:$port，请确认电脑已放行防火墙（或双方已开启 Tailscale）", Toast.LENGTH_LONG).show()
                    }
                }
            },
            onDismiss = { showManualConnectDialog = false }
        )
    }

    // 5G Remote PC (Tailscale / Fixed IP) Config Dialog
    if (showRemoteConfigDialog) {
        RemoteHostConfigDialog(
            initialHost = settings.remoteHost,
            initialPort = settings.remotePort,
            onSaveAndConnect = { rawInput ->
                val cleaned = rawInput.trim()
                    .removePrefix("http://")
                    .removePrefix("https://")
                    .substringBefore('/')
                val host = cleaned.substringBefore(':').trim()
                val port = cleaned.substringAfter(':', "8766").toIntOrNull() ?: 8766
                if (host.isBlank()) {
                    Toast.makeText(context, "请输入电脑的 Tailscale IP，例如 100.117.108.82", Toast.LENGTH_SHORT).show()
                    return@RemoteHostConfigDialog
                }
                showRemoteConfigDialog = false
                repository.updateSettings { it.copy(remoteHost = host, remotePort = port) }
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        LanDiscoveryManager.probePcHost(host, port, timeoutMs = 4_000)
                    }
                    if (result != null) {
                        repository.updateSettings { it.copy(remoteHost = host, remotePort = port, remoteName = result.name) }
                        repository.upsertNearbyPeer(result)
                        Toast.makeText(context, "5G 远程电脑已连通：${result.name} ($host)", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, "已保存地址 $host:$port（暂未连上，请确认手机和电脑都已开启 Tailscale）", Toast.LENGTH_LONG).show()
                    }
                }
            },
            onClear = {
                showRemoteConfigDialog = false
                repository.updateSettings { it.copy(remoteHost = "", remoteName = "") }
                Toast.makeText(context, "已清除远程电脑配置", Toast.LENGTH_SHORT).show()
            },
            onDismiss = { showRemoteConfigDialog = false }
        )
    }

    // Optional Direct-IP Address & QR fallback dialog (NO pairing code needed!)
    if (showQrFallbackDialog) {
        DirectConnectDialog(
            runtimeState = runtimeState,
            onCopyUrl = { url ->
                copyToClipboard(context, url)
                Toast.makeText(context, "已复制：$url", Toast.LENGTH_SHORT).show()
            },
            onDismiss = { showQrFallbackDialog = false }
        )
    }

    // Text composer dialog
    if (showTextComposer) {
        ComposeTextDialog(
            initialText = stagedText.orEmpty(),
            onConfirm = { txt ->
                stagedText = txt
                showTextComposer = false
                Toast.makeText(context, "已备好文字，点击下方设备即可发送", Toast.LENGTH_SHORT).show()
            },
            onDismiss = { showTextComposer = false }
        )
    }

    // Helpful explanation when tapping a passive Apple Bonjour peer discovered on LAN
    passivePeerHelpTarget?.let { peer ->
        AlertDialog(
            onDismissRequest = { passivePeerHelpTarget = null },
            icon = {
                val isMac = peer.deviceModel.contains("mac", ignoreCase = true) ||
                    peer.name.contains("mac", ignoreCase = true)
                Icon(if (isMac) Icons.Rounded.LaptopMac else Icons.Rounded.PhoneIphone, contentDescription = null)
            },
            title = { Text("已发现附近设备：${peer.name}") },
            text = {
                val isMac = peer.deviceModel.contains("mac", ignoreCase = true) ||
                    peer.name.contains("mac", ignoreCase = true)
                val tip = if (isMac) {
                    "已在当前 Wi-Fi 搜到你的 Mac (${peer.ip})。\n\n• 方式 1（免开浏览器，推荐）：在 Mac 终端运行项目里的 python3 macos/airbridge_mac.py，之后安卓可直接一键推送文件到 Mac 下载目录。\n• 方式 2：在 Mac 浏览器直接打开 ${runtimeState.bestReachableUrl}，无需扫码即可立刻直传。"
                } else {
                    "已在当前 Wi-Fi 搜到该 iPhone (${peer.ip})。\n\n受限于 iOS 系统安全机制，未装 App 时只需在 iPhone Safari 打开一次 ${runtimeState.bestReachableUrl}（无需扫码和配对码），打开后它就会自动变成「可直接发送」状态，传完还能一键添加为联络人！"
                }
                Text(tip, style = MaterialTheme.typography.bodyMedium)
            },
            confirmButton = {
                Button(onClick = {
                    copyToClipboard(context, runtimeState.bestReachableUrl)
                    Toast.makeText(context, "已复制直连地址", Toast.LENGTH_SHORT).show()
                    passivePeerHelpTarget = null
                }) {
                    Text("复制直连地址")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    passivePeerHelpTarget = null
                    showQrFallbackDialog = true
                }) {
                    Text("查看直连二维码")
                }
            }
        )
    }

    // Incoming approval dialog for non-trusted guests (or contacts with autoAccept = false)
    pendingApprovals.firstOrNull()?.let { req ->
        AlertDialog(
            onDismissRequest = { repository.resolveIncomingApproval(req.id, false) },
            icon = { Icon(Icons.Rounded.PhoneIphone, contentDescription = null) },
            title = { Text("来自 ${req.contactName} 的传输") },
            text = {
                val desc = if (req.kind == TransferKind.TEXT) {
                    "文本内容：${req.fileName}"
                } else {
                    "文件：${req.fileName} (${NetworkUtils.formatBytes(req.sizeBytes)})"
                }
                Text(desc)
            },
            confirmButton = {
                Button(onClick = { repository.resolveIncomingApproval(req.id, true) }) {
                    Text("接收")
                }
            },
            dismissButton = {
                TextButton(onClick = { repository.resolveIncomingApproval(req.id, false) }) {
                    Text("拒绝")
                }
            }
        )
    }

    // Post-transfer "Add as Trusted Contact?" prompt!
    postTransferPrompt?.let { prompt ->
        PostTransferAddContactDialog(
            prompt = prompt,
            onConfirm = { customName ->
                repository.promoteToTrustedContact(
                    peerId = prompt.peerId,
                    name = customName,
                    deviceModel = prompt.deviceModel,
                    token = prompt.token,
                    ip = prompt.ip,
                    port = prompt.port,
                    peerKind = prompt.peerKind
                )
                Toast.makeText(context, "已登记「$customName」为永久联络人，以后免确认自动收发！", Toast.LENGTH_LONG).show()
            },
            onDismiss = { repository.dismissPostTransferPrompt() }
        )
    }

    // Android System Share Sheet Receiver
    if (pendingShare != null && !pendingShare.isEmpty) {
        ShareTargetDialog(
            payload = pendingShare,
            contacts = contacts,
            nearbyPeers = nearbyPeers.filter { it.kind != NearbyPeerKind.APPLE_MDNS && !it.isTrustedContact },
            onSelectContact = { target ->
                onClearPendingShare()
                sendToPeer(
                    peerId = target.id,
                    peerName = target.name,
                    peerModel = target.deviceModel,
                    peerKind = target.peerKind,
                    peerIp = target.lastIp,
                    peerPort = target.peerPort,
                    peerToken = target.token,
                    isTrusted = true,
                    uris = pendingShare.uris,
                    text = pendingShare.text
                )
            },
            onSelectNearby = { peer ->
                onClearPendingShare()
                sendToPeer(
                    peerId = peer.id,
                    peerName = peer.name,
                    peerModel = peer.deviceModel,
                    peerKind = peer.kind,
                    peerIp = peer.ip,
                    peerPort = peer.port.takeIf { it > 0 },
                    peerToken = peer.token,
                    isTrusted = false,
                    uris = pendingShare.uris,
                    text = pendingShare.text
                )
            },
            onStageInstead = {
                stagedUris = (stagedUris + pendingShare.uris).distinct()
                if (!pendingShare.text.isNullOrBlank()) stagedText = pendingShare.text
                onClearPendingShare()
            },
            onDismiss = onClearPendingShare
        )
    }
}

@Composable
private fun HomeTab(
    runtimeState: ServerRuntimeState,
    settings: AppSettings,
    contacts: List<TrustedContact>,
    nearbyPeers: List<NearbyPeer>,
    stagedUris: List<Uri>,
    stagedText: String?,
    isSending: Boolean,
    onPickMedia: () -> Unit,
    onPickFiles: () -> Unit,
    onOpenTextComposer: () -> Unit,
    onPasteClipboard: () -> Unit,
    onClearStaged: () -> Unit,
    onScanNow: () -> Unit,
    onOpenManualConnect: () -> Unit,
    onOpenRemoteConfig: () -> Unit,
    onSendToRemoteHost: () -> Unit,
    onOpenRemoteControl: (String, Int) -> Unit,
    onCopyAddress: () -> Unit,
    onShowQrFallback: () -> Unit,
    onSendToContact: (TrustedContact) -> Unit,
    onSendToNearbyPeer: (NearbyPeer) -> Unit,
    onQuickAddContact: (NearbyPeer) -> Unit
) {
    val stagedCount = stagedUris.size + if (stagedText.isNullOrBlank()) 0 else 1
    // Nearby peers not already listed in Trusted Contacts
    val contactIds = contacts.map { it.id }.toSet()
    val nonContactPeers = nearbyPeers.filterNot { it.isTrustedContact || it.contactId in contactIds || it.id in contactIds }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Always-visible Media / File / Text Picker Card
        item {
            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "选择要发送的内容",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        if (stagedCount > 0) {
                            TextButton(onClick = onClearStaged, contentPadding = PaddingValues(horizontal = 8.dp)) {
                                Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("清空 ($stagedCount)")
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        FilledTonalButton(
                            onClick = onPickMedia,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(14.dp),
                            contentPadding = PaddingValues(vertical = 14.dp)
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(Icons.Rounded.PhotoLibrary, contentDescription = null)
                                Spacer(Modifier.height(4.dp))
                                Text("媒体", fontWeight = FontWeight.SemiBold)
                            }
                        }
                        FilledTonalButton(
                            onClick = onPickFiles,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(14.dp),
                            contentPadding = PaddingValues(vertical = 14.dp)
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(Icons.Rounded.Folder, contentDescription = null)
                                Spacer(Modifier.height(4.dp))
                                Text("文件", fontWeight = FontWeight.SemiBold)
                            }
                        }
                        FilledTonalButton(
                            onClick = onOpenTextComposer,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(14.dp),
                            contentPadding = PaddingValues(vertical = 14.dp)
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(Icons.Rounded.Notes, contentDescription = null)
                                Spacer(Modifier.height(4.dp))
                                Text("文字", fontWeight = FontWeight.SemiBold)
                            }
                        }
                        FilledTonalButton(
                            onClick = onPasteClipboard,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(14.dp),
                            contentPadding = PaddingValues(vertical = 14.dp)
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(Icons.Rounded.ContentPaste, contentDescription = null)
                                Spacer(Modifier.height(4.dp))
                                Text("剪贴板", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }

                    if (stagedCount > 0) {
                        Spacer(Modifier.height(12.dp))
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                val summary = buildString {
                                    if (stagedUris.isNotEmpty()) append("${stagedUris.size} 个媒体/文件")
                                    if (stagedUris.isNotEmpty() && !stagedText.isNullOrBlank()) append(" + ")
                                    if (!stagedText.isNullOrBlank()) append("1 段文字")
                                }
                                Text(
                                    text = if (isSending) "正在发送..." else "已备好 $summary · 点击下方任意设备立即发送",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        }
                    }
                }
            }
        }

        // 1.5. 5G Remote Transfer & Remote Control Card (Tailscale / Fixed Remote PC!)
        item {
            val rHost = settings.remoteHost.trim()
            val rPort = settings.remotePort
            val isRemoteOnline = rHost.isNotBlank() && nearbyPeers.any { it.ip == rHost && it.kind == NearbyPeerKind.MAC_AGENT }
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (isRemoteOnline) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
                    else MaterialTheme.colorScheme.surface
                )
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = if (isRemoteOnline) Color(0xFFDCFCE7) else MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.size(40.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Rounded.Bolt,
                                    contentDescription = null,
                                    tint = if (isRemoteOnline) Color(0xFF15803D) else MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (rHost.isNotBlank()) "5G 远程电脑 · ${settings.remoteName.ifBlank { rHost }}" else "5G 远程传输 & 远程控制",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (rHost.isNotBlank()) {
                                    if (isRemoteOnline) "5G 专网已在线 ($rHost:$rPort) · 双向无损互传"
                                    else "已绑定 $rHost:$rPort · 出门开 Tailscale 即可 5G 直传"
                                } else {
                                    "绑定家里 Mac 的 Tailscale 地址后，出门 5G 也能无损传图/视频和远程控屏"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isRemoteOnline) Color(0xFF15803D) else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TextButton(onClick = onOpenRemoteConfig, contentPadding = PaddingValues(horizontal = 8.dp)) {
                            Text(if (rHost.isNotBlank()) "修改" else "配置")
                        }
                    }

                    if (rHost.isNotBlank()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = onSendToRemoteHost,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(vertical = 9.dp)
                            ) {
                                Icon(Icons.Rounded.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(5.dp))
                                Text(if (stagedCount > 0) "5G 远程发送 ($stagedCount)" else "5G 远程传文件")
                            }
                            OutlinedButton(
                                onClick = { onOpenRemoteControl(rHost, rPort) },
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp)
                            ) {
                                Icon(Icons.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("远程控制")
                            }
                        }
                    } else {
                        FilledTonalButton(
                            onClick = onOpenRemoteConfig,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Rounded.LaptopMac, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("一键绑定 5G 远程电脑（Tailscale IP）")
                        }
                    }
                }
            }
        }

        // 2. Trusted Contacts Section
        if (contacts.isNotEmpty()) {
            item {
                Text(
                    text = "我的联络人（免确认直传）",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }
            items(contacts, key = { "c_${it.id}" }) { contact ->
                val activePeer = nearbyPeers.firstOrNull { (it.contactId == contact.id || it.ip == contact.lastIp) && it.kind == NearbyPeerKind.MAC_AGENT }
                val isOnline = runtimeState.onlineContactIds.contains(contact.id) || activePeer != null
                val remoteIp = activePeer?.ip ?: contact.lastIp
                val remotePort = activePeer?.port?.takeIf { it > 0 } ?: contact.peerPort ?: 8766
                val canRemoteControl = (contact.peerKind == NearbyPeerKind.MAC_AGENT || activePeer?.kind == NearbyPeerKind.MAC_AGENT) && !remoteIp.isNullOrBlank()
                ContactSendCard(
                    contact = contact,
                    isOnline = isOnline,
                    hasStaged = stagedCount > 0,
                    onSend = { onSendToContact(contact) },
                    onRemoteControl = if (canRemoteControl) ({ onOpenRemoteControl(remoteIp!!, remotePort) }) else null
                )
            }
        }

        // 3. Nearby LAN Devices Radar Section
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(if (runtimeState.isScanningLan) Color(0xFF22C55E) else Color(0xFF94A3B8))
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "当前网络附近设备 (${nonContactPeers.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Row {
                    TextButton(onClick = onOpenManualConnect, contentPadding = PaddingValues(horizontal = 6.dp)) {
                        Text("+ 输电脑IP")
                    }
                    TextButton(onClick = onScanNow, contentPadding = PaddingValues(horizontal = 6.dp)) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(2.dp))
                        Text("刷新")
                    }
                }
            }
        }

        if (nonContactPeers.isEmpty()) {
            item {
                Card(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "正在当前 Wi-Fi 自动搜索附近设备...",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "• Mac：运行项目里的 python3 macos/airbridge_mac.py 会自动出现在这里，免开浏览器直传。\n• iPhone / Mac 零安装：在浏览器直接输入下方局域网地址即可上线直传（无需扫码、无需配对码，传完可一键存为联络人）。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = runtimeState.bestReachableUrl,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Row {
                                    IconButton(onClick = onCopyAddress, modifier = Modifier.size(32.dp)) {
                                        Icon(Icons.Rounded.ContentCopy, contentDescription = "复制", modifier = Modifier.size(18.dp))
                                    }
                                    IconButton(onClick = onShowQrFallback, modifier = Modifier.size(32.dp)) {
                                        Icon(Icons.Rounded.QrCode2, contentDescription = "二维码", modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            items(nonContactPeers, key = { "p_${it.id}" }) { peer ->
                NearbyPeerCard(
                    peer = peer,
                    hasStaged = stagedCount > 0,
                    onSend = { onSendToNearbyPeer(peer) },
                    onAddContact = { onQuickAddContact(peer) },
                    onRemoteControl = if (peer.kind == NearbyPeerKind.MAC_AGENT && peer.ip.isNotBlank()) {
                        { onOpenRemoteControl(peer.ip, peer.port.takeIf { it > 0 } ?: 8766) }
                    } else null
                )
            }
        }

        // Compact bottom LAN address bar when peers exist
        if (nonContactPeers.isNotEmpty() || contacts.isNotEmpty()) {
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "本机直连地址（免扫码打开即连）",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = runtimeState.bestReachableUrl,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        TextButton(onClick = onCopyAddress) { Text("复制") }
                    }
                }
            }
        }
    }
}

@Composable
private fun ContactSendCard(
    contact: TrustedContact,
    isOnline: Boolean,
    hasStaged: Boolean,
    onSend: () -> Unit,
    onRemoteControl: (() -> Unit)? = null
) {
    val isMac = contact.deviceModel.contains("mac", ignoreCase = true) ||
        contact.name.contains("mac", ignoreCase = true)

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(44.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (isMac) Icons.Rounded.LaptopMac else Icons.Rounded.PhoneIphone,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = contact.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        Icons.Rounded.Star,
                        contentDescription = null,
                        tint = Color(0xFFF59E0B),
                        modifier = Modifier.size(15.dp)
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (isOnline) Color(0xFF22C55E) else Color(0xFF94A3B8))
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = if (isOnline) "在线直连 · 免确认" else "已登记联络人 · ${contact.lastIp ?: "局域网"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (onRemoteControl != null) {
                IconButton(onClick = onRemoteControl) {
                    Icon(Icons.Rounded.OpenInNew, contentDescription = "远程控制", tint = MaterialTheme.colorScheme.primary)
                }
            }
            Button(
                onClick = onSend,
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Icon(Icons.Rounded.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(5.dp))
                Text(if (hasStaged) "发送" else "去发送")
            }
        }
    }
}

@Composable
private fun NearbyPeerCard(
    peer: NearbyPeer,
    hasStaged: Boolean,
    onSend: () -> Unit,
    onAddContact: () -> Unit,
    onRemoteControl: (() -> Unit)? = null
) {
    val isMac = peer.deviceModel.contains("mac", ignoreCase = true) ||
        peer.name.contains("mac", ignoreCase = true) ||
        peer.kind == NearbyPeerKind.MAC_AGENT
    val isReadyDirect = peer.kind != NearbyPeerKind.APPLE_MDNS

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = CircleShape,
                    color = if (isReadyDirect) Color(0xFFDCFCE7) else MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.size(42.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (isMac) Icons.Rounded.LaptopMac else Icons.Rounded.PhoneIphone,
                            contentDescription = null,
                            tint = if (isReadyDirect) Color(0xFF15803D) else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = peer.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val statusDesc = when (peer.kind) {
                        NearbyPeerKind.MAC_AGENT -> "Mac 接收端在线 (${peer.ip}) · 可直接推送"
                        NearbyPeerKind.WEB_SESSION -> "已连入局域网 (${peer.ip}) · 可直接发送"
                        NearbyPeerKind.APPLE_MDNS -> "局域网已发现 (${peer.ip}) · 点击查看接收方式"
                    }
                    Text(
                        text = statusDesc,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isReadyDirect) Color(0xFF16A34A) else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onSend,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(11.dp),
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                    Icon(Icons.Rounded.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(
                        when {
                            !isReadyDirect -> "连接并发送"
                            hasStaged -> "立即发送"
                            else -> "发送文件/媒体"
                        }
                    )
                }
                if (onRemoteControl != null) {
                    OutlinedButton(
                        onClick = onRemoteControl,
                        shape = RoundedCornerShape(11.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("远控")
                    }
                }
                if (isReadyDirect) {
                    OutlinedButton(
                        onClick = onAddContact,
                        shape = RoundedCornerShape(11.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Rounded.PersonAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("加联络人")
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryTab(
    transfers: List<TransferItem>,
    contacts: List<TrustedContact>,
    onCopyText: (String) -> Unit,
    onOpenFile: (TransferItem) -> Unit,
    onPromoteFromHistory: (TransferItem) -> Unit,
    onDelete: (String) -> Unit
) {
    val trustedIds = contacts.map { it.id }.toSet()

    if (transfers.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = Icons.Rounded.History,
                    contentDescription = null,
                    modifier = Modifier.size(48.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Text("暂无传输记录", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        return
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(transfers, key = { it.id }) { item ->
            val canAddContact = !item.isFromTrustedContact && item.contactId !in trustedIds
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val icon = when {
                            item.kind == TransferKind.TEXT -> Icons.Rounded.Notes
                            item.mimeType.startsWith("image/") -> Icons.Rounded.Image
                            item.mimeType.startsWith("video/") -> Icons.Rounded.Movie
                            else -> Icons.Rounded.Description
                        }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.size(40.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (item.kind == TransferKind.TEXT) item.textContent.orEmpty() else item.fileName,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            val dirLabel = if (item.direction == TransferDirection.INCOMING) {
                                "${item.contactName} → 安卓"
                            } else {
                                if (item.downloadedByPeer) "安卓 → ${item.contactName}（已送达）"
                                else "安卓 → ${item.contactName}（待签收）"
                            }
                            Text(
                                text = "$dirLabel · ${NetworkUtils.formatBytes(item.sizeBytes)} · ${formatTime(item.createdAt)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (item.kind == TransferKind.TEXT && !item.textContent.isNullOrBlank()) {
                            IconButton(onClick = { onCopyText(item.textContent) }) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = "复制")
                            }
                        } else if (item.direction == TransferDirection.INCOMING && item.contentUri != null) {
                            IconButton(onClick = { onOpenFile(item) }) {
                                Icon(Icons.Rounded.OpenInNew, contentDescription = "打开")
                            }
                        }
                        IconButton(onClick = { onDelete(item.id) }) {
                            Icon(Icons.Rounded.Delete, contentDescription = "删除")
                        }
                    }

                    if (canAddContact) {
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { onPromoteFromHistory(item) },
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Rounded.PersonAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("将 ${item.contactName} 添加为联络人（以后免确认）")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ContactsAndSettingsTab(
    contacts: List<TrustedContact>,
    settings: AppSettings,
    runtimeState: ServerRuntimeState,
    onToggleService: (Boolean) -> Unit,
    onToggleAutoAccept: (TrustedContact, Boolean) -> Unit,
    onSetDefault: (TrustedContact) -> Unit,
    onCopyShortcutUrl: (TrustedContact) -> Unit,
    onDeleteContact: (TrustedContact) -> Unit,
    onSaveSettings: (AppSettings) -> Unit
) {
    var deviceName by remember(settings.deviceName) { mutableStateOf(settings.deviceName) }
    var mdnsAlias by remember(settings.mdnsAlias) { mutableStateOf(settings.mdnsAlias) }
    var autoGallery by remember(settings.autoSavePhotosToGallery) { mutableStateOf(settings.autoSavePhotosToGallery) }
    var autoCopy by remember(settings.autoCopyIncomingText) { mutableStateOf(settings.autoCopyIncomingText) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("局域网常驻服务", fontWeight = FontWeight.SemiBold)
                        Text(
                            text = if (runtimeState.isRunning) "在线 · ${runtimeState.bestReachableUrl}" else "已暂停",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = runtimeState.isRunning, onCheckedChange = onToggleService)
                }
            }
        }

        item {
            Text(
                text = "已登记联络人 (${contacts.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        }

        if (contacts.isEmpty()) {
            item {
                Text(
                    text = "暂无已登记联络人。传输完任意文件后会自动弹出「添加为联络人」选项，或在首页附近设备列表点「加联络人」。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            items(contacts, key = { it.id }) { contact ->
                Card(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(contact.name, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "${contact.deviceModel}${contact.lastIp?.let { " · $it" }.orEmpty()}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = { onSetDefault(contact) }) {
                                Icon(
                                    imageVector = if (contact.isDefaultTarget) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                    contentDescription = "设为默认",
                                    tint = if (contact.isDefaultTarget) Color(0xFFF59E0B) else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = { onDeleteContact(contact) }) {
                                Icon(Icons.Rounded.Delete, contentDescription = "移除", tint = MaterialTheme.colorScheme.error)
                            }
                        }
                        HorizontalDivider()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                Icon(Icons.Rounded.Bolt, contentDescription = null, tint = Color(0xFF22C55E), modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("免确认自动接收", style = MaterialTheme.typography.bodyMedium)
                            }
                            Switch(
                                checked = contact.autoAccept,
                                onCheckedChange = { onToggleAutoAccept(contact, it) }
                            )
                        }
                        OutlinedButton(
                            onClick = { onCopyShortcutUrl(contact) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Rounded.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("复制 iOS / Mac 快捷指令直传链接")
                        }
                    }
                }
            }
        }

        item {
            Text(
                text = "本机设置",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        }

        item {
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = deviceName,
                        onValueChange = { deviceName = it },
                        label = { Text("本机显示名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = mdnsAlias,
                        onValueChange = { mdnsAlias = it },
                        label = { Text("Bonjour 备用域名前缀") },
                        supportingText = { Text("备用地址：http://${mdnsAlias.ifBlank { "airbridge" }}.local:${settings.port}") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("照片/视频自动存入系统相册")
                        Switch(checked = autoGallery, onCheckedChange = { autoGallery = it })
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("收到文本自动写入剪贴板")
                        Switch(checked = autoCopy, onCheckedChange = { autoCopy = it })
                    }
                    Button(
                        onClick = {
                            onSaveSettings(
                                settings.copy(
                                    deviceName = deviceName.trim().ifBlank { settings.deviceName },
                                    mdnsAlias = mdnsAlias.trim().ifBlank { "airbridge" },
                                    autoSavePhotosToGallery = autoGallery,
                                    autoCopyIncomingText = autoCopy
                                )
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("保存设置并刷新")
                    }
                }
            }
        }
    }
}

@Composable
private fun RemoteHostConfigDialog(
    initialHost: String,
    initialPort: Int,
    onSaveAndConnect: (String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit
) {
    var input by remember(initialHost, initialPort) {
        mutableStateOf(
            if (initialHost.isBlank()) ""
            else if (initialPort == 8766) initialHost else "$initialHost:$initialPort"
        )
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Bolt, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("配置 5G 远程电脑（Tailscale）") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "填入电脑「灵犀隔空 → 远程控制」页面显示的 Tailscale 永久 IP（例如 100.117.108.82）。绑定后出门用 5G 打开 Tailscale 即可双向无损传文件并一键远程控制电脑：",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    placeholder = { Text("例如：100.117.108.82") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = { onSaveAndConnect(input) }, enabled = input.isNotBlank()) {
                Text("保存并测试连接")
            }
        },
        dismissButton = {
            Row {
                if (initialHost.isNotBlank()) {
                    TextButton(onClick = onClear) { Text("清除") }
                }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        }
    )
}

@Composable
private fun ManualPcConnectDialog(
    onConnect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var input by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("手动直连 Windows / Mac 电脑") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "如果路由器或防火墙拦截了局域网广播，可直接输入电脑端「灵犀隔空」左侧显示的 IP 地址（如 192.168.1.10 或 192.168.1.10:8766）：",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    placeholder = { Text("例如：192.168.31.38") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = { onConnect(input) }, enabled = input.isNotBlank()) {
                Text("连接电脑")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun DirectConnectDialog(
    runtimeState: ServerRuntimeState,
    onCopyUrl: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val ipOptions = runtimeState.allIps.ifEmpty { listOfNotNull(runtimeState.primaryIp) }
    var selectedIdx by remember(ipOptions) { mutableIntStateOf(0) }
    val selectedIp = ipOptions.getOrNull(selectedIdx)
    val targetUrl = selectedIp?.let { "http://$it:${runtimeState.port}" } ?: runtimeState.mdnsUrl
    val selectedLabel = selectedIp?.let { runtimeState.interfaceLabels[it] ?: "局域网" } ?: ".local"
    val qrBitmap = remember(targetUrl) { NetworkUtils.generateQrBitmap(targetUrl, 520) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("手机直连地址（$selectedLabel）") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = if (runtimeState.isVpnActive) {
                        "⚠️ 检测到本机正开着 VPN：无电脑纯手机直连/开热点时，请先临时关闭本机 VPN（或在 VPN 里放行「灵犀隔空」），否则 iPhone 连不进来。"
                    } else {
                        "在 iPhone Safari 打开下方地址（或用系统相机扫码），打开即自动上线直接互传！"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (runtimeState.isVpnActive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                Surface(shape = RoundedCornerShape(16.dp), color = Color.White, shadowElevation = 2.dp) {
                    Image(
                        bitmap = qrBitmap.asImageBitmap(),
                        contentDescription = "直连二维码",
                        modifier = Modifier
                            .size(200.dp)
                            .padding(10.dp)
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = targetUrl,
                    style = MaterialTheme.typography.titleSmall,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold
                )
                if (ipOptions.size > 1) {
                    Spacer(Modifier.height(8.dp))
                    AssistChip(
                        onClick = { selectedIdx = (selectedIdx + 1) % ipOptions.size },
                        label = {
                            Text("切换网卡 ($selectedLabel · ${selectedIdx + 1}/${ipOptions.size})")
                        }
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = { onCopyUrl(targetUrl) }) {
                Text("复制地址")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}

@Composable
private fun PostTransferAddContactDialog(
    prompt: PostTransferContactPrompt,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember(prompt.peerId) { mutableStateOf(prompt.peerName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.PersonAdd, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("传输完成 · 添加为联络人？") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "将这台设备登记为「我的联络人」后，以后它发来的照片/文件会自动免确认直接保存到相册，并在首页置顶方便一键发送。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("联络人备注名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(name.trim().ifBlank { prompt.peerName }) }) {
                Text("登记为联络人")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("暂不") }
        }
    )
}

@Composable
private fun ComposeTextDialog(
    initialText: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var text by remember { mutableStateOf(initialText) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("输入要发送的文字 / 链接") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = { Text("粘贴链接、验证码或任意文字...") },
                minLines = 3,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(onClick = { if (text.isNotBlank()) onConfirm(text.trim()) }, enabled = text.isNotBlank()) {
                Text("确定")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun ShareTargetDialog(
    payload: PendingSharePayload,
    contacts: List<TrustedContact>,
    nearbyPeers: List<NearbyPeer>,
    onSelectContact: (TrustedContact) -> Unit,
    onSelectNearby: (NearbyPeer) -> Unit,
    onStageInstead: () -> Unit,
    onDismiss: () -> Unit
) {
    val itemCount = payload.uris.size + if (payload.text.isNullOrBlank()) 0 else 1
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("隔空发送 $itemCount 个项目") },
        text = {
            if (contacts.isEmpty() && nearbyPeers.isEmpty()) {
                Text("已准备好发送这 $itemCount 个项目，点击「回到首页选设备」即可发给附近设备。")
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    contacts.forEach { contact ->
                        Surface(
                            onClick = { onSelectContact(contact) },
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.Star, contentDescription = null, tint = Color(0xFFF59E0B))
                                Spacer(Modifier.width(10.dp))
                                Text(contact.name, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                Icon(Icons.Rounded.Send, contentDescription = null)
                            }
                        }
                    }
                    nearbyPeers.forEach { peer ->
                        Surface(
                            onClick = { onSelectNearby(peer) },
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.Wifi, contentDescription = null)
                                Spacer(Modifier.width(10.dp))
                                Text("${peer.name} (附近)", modifier = Modifier.weight(1f))
                                Icon(Icons.Rounded.Send, contentDescription = null)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onStageInstead) { Text("放进首页待发栏") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

private fun readClipboardText(context: Context): String? {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
    val clip = cm.primaryClip ?: return null
    if (clip.itemCount <= 0) return null
    return clip.getItemAt(0).coerceToText(context)?.toString()
}

private fun copyToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText("AirBridge", text))
}

private fun openReceivedItem(context: Context, item: TransferItem) {
    val uriStr = item.contentUri ?: return
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(uriStr), item.mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }.onFailure {
        Toast.makeText(context, "已保存在 ${item.localPath ?: "系统相册/下载目录"}", Toast.LENGTH_SHORT).show()
    }
}

private fun formatTime(epochMs: Long): String {
    val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    return fmt.format(Date(epochMs))
}
