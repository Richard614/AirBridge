package com.airbridge.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.LaptopMac
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Notes
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.PhoneIphone
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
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
import com.airbridge.app.model.PairingSession
import com.airbridge.app.model.ServerRuntimeState
import com.airbridge.app.model.TransferDirection
import com.airbridge.app.model.TransferItem
import com.airbridge.app.model.TransferKind
import com.airbridge.app.model.TrustedContact
import com.airbridge.app.net.NetworkUtils
import com.airbridge.app.service.AirBridgeService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
    val transfers by repository.transfers.collectAsState()
    val settings by repository.settings.collectAsState()
    val pairingSession by repository.pairingSession.collectAsState()
    val pendingApprovals by repository.pendingApprovals.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }
    var showPairingDialog by remember { mutableStateOf(false) }
    var activePickerContact by remember { mutableStateOf<TrustedContact?>(null) }
    var textDialogContact by remember { mutableStateOf<TrustedContact?>(null) }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        val target = activePickerContact ?: repository.getDefaultContact()
        activePickerContact = null
        if (uris.isEmpty() || target == null) return@rememberLauncherForActivityResult
        scope.launch {
            var okCount = 0
            withContext(Dispatchers.IO) {
                uris.forEach { uri ->
                    if (repository.queueOutgoingUri(target, uri) != null) okCount++
                }
            }
            Toast.makeText(
                context,
                "已推送 $okCount 个文件给 ${target.name}",
                Toast.LENGTH_SHORT
            ).show()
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
                        Text(
                            text = if (runtimeState.isRunning) {
                                "${runtimeState.mdnsHost}:${runtimeState.port}"
                            } else {
                                "服务已暂停"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = {
                        repository.startPairingSession()
                        showPairingDialog = true
                    }) {
                        Icon(Icons.Rounded.QrCode2, contentDescription = "扫码登记联络人")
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
                    contacts = contacts,
                    onToggleService = { enabled ->
                        if (enabled) AirBridgeService.start(context) else AirBridgeService.stop(context)
                    },
                    onOpenPairing = {
                        repository.startPairingSession()
                        showPairingDialog = true
                    },
                    onSendFiles = { contact ->
                        activePickerContact = contact
                        filePicker.launch(arrayOf("*/*"))
                    },
                    onSendClipboard = { contact ->
                        val text = readClipboardText(context)
                        if (text.isNullOrBlank()) {
                            Toast.makeText(context, "剪贴板里暂时没有文本", Toast.LENGTH_SHORT).show()
                        } else {
                            repository.queueOutgoingText(contact, text)
                            Toast.makeText(context, "已推送剪贴板给 ${contact.name}", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onOpenTextComposer = { contact ->
                        textDialogContact = contact
                    }
                )

                1 -> HistoryTab(
                    transfers = transfers,
                    onCopyText = { text ->
                        copyToClipboard(context, text)
                        Toast.makeText(context, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
                    },
                    onOpenFile = { item ->
                        openReceivedItem(context, item)
                    },
                    onDelete = { id ->
                        repository.deleteTransfer(id)
                    }
                )

                2 -> ContactsAndSettingsTab(
                    contacts = contacts,
                    settings = settings,
                    runtimeState = runtimeState,
                    onToggleAutoAccept = { contact, enabled ->
                        repository.updateContact(contact.id) { it.copy(autoAccept = enabled) }
                    },
                    onSetDefault = { contact ->
                        repository.setDefaultContact(contact.id)
                    },
                    onCopyShortcutUrl = { contact ->
                        val url = "${runtimeState.mdnsUrl}/api/quick-upload?token=${
                            URLEncoder.encode(contact.token, "UTF-8")
                        }"
                        copyToClipboard(context, url)
                        Toast.makeText(context, "已复制 iOS 快捷指令直传链接", Toast.LENGTH_LONG).show()
                    },
                    onDeleteContact = { contact ->
                        repository.removeContact(contact.id)
                    },
                    onSaveSettings = { updated ->
                        repository.updateSettings { updated }
                        AirBridgeService.restart(context)
                        Toast.makeText(context, "设置已保存并刷新 Bonjour 广播", Toast.LENGTH_SHORT).show()
                    }
                )
            }
        }
    }

    // First-time Pairing QR Dialog
    if (showPairingDialog) {
        PairingDialog(
            session = pairingSession,
            runtimeState = runtimeState,
            onRefresh = { repository.startPairingSession() },
            onDismiss = {
                showPairingDialog = false
                repository.clearPairingSession()
            }
        )
    }

    // Quick Text Send Dialog
    textDialogContact?.let { contact ->
        SendTextDialog(
            contactName = contact.name,
            onSend = { text ->
                repository.queueOutgoingText(contact, text)
                Toast.makeText(context, "已发送给 ${contact.name}", Toast.LENGTH_SHORT).show()
                textDialogContact = null
            },
            onDismiss = { textDialogContact = null }
        )
    }

    // Incoming Manual Approval Dialog (only when autoAccept is OFF for a contact)
    pendingApprovals.firstOrNull()?.let { req ->
        AlertDialog(
            onDismissRequest = { repository.resolveIncomingApproval(req.id, false) },
            icon = { Icon(Icons.Rounded.PhoneIphone, contentDescription = null) },
            title = { Text("来自 ${req.contactName} 的传输请求") },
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

    // Android System Share Sheet Receiver Overlay
    if (pendingShare != null && !pendingShare.isEmpty) {
        ShareTargetDialog(
            payload = pendingShare,
            contacts = contacts,
            onConfirm = { target ->
                scope.launch {
                    var count = 0
                    withContext(Dispatchers.IO) {
                        pendingShare.text?.takeIf { it.isNotBlank() }?.let {
                            repository.queueOutgoingText(target, it)
                            count++
                        }
                        pendingShare.uris.forEach { uri ->
                            if (repository.queueOutgoingUri(target, uri) != null) count++
                        }
                    }
                    Toast.makeText(context, "已发送 $count 项给 ${target.name}", Toast.LENGTH_SHORT).show()
                    onClearPendingShare()
                }
            },
            onOpenPairing = {
                onClearPendingShare()
                repository.startPairingSession()
                showPairingDialog = true
            },
            onDismiss = onClearPendingShare
        )
    }
}

@Composable
private fun HomeTab(
    runtimeState: ServerRuntimeState,
    contacts: List<TrustedContact>,
    onToggleService: (Boolean) -> Unit,
    onOpenPairing: () -> Unit,
    onSendFiles: (TrustedContact) -> Unit,
    onSendClipboard: (TrustedContact) -> Unit,
    onOpenTextComposer: (TrustedContact) -> Unit
) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            ServiceStatusCard(
                runtimeState = runtimeState,
                onToggleService = onToggleService,
                onOpenPairing = onOpenPairing
            )
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "我的联络人（已登记设备）",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                TextButton(onClick = onOpenPairing) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("添加设备")
                }
            }
        }

        if (contacts.isEmpty()) {
            item {
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PhoneIphone,
                            contentDescription = null,
                            modifier = Modifier.size(44.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = "尚未登记你的 iPhone 或 Mac",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "iPhone 与 macOS 均无需安装 App，也无需切换隔空投送「所有人」。\n首次扫码或输入 6 位配对码即可永久登记为联络人，以后自动直连、免确认互传。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(16.dp))
                        Button(
                            onClick = onOpenPairing,
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Rounded.QrCode2, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("首次配对登记 iPhone / Mac")
                        }
                    }
                }
            }
        } else {
            items(contacts, key = { it.id }) { contact ->
                val isOnline = runtimeState.onlineContactIds.contains(contact.id)
                ContactActionCard(
                    contact = contact,
                    isOnline = isOnline,
                    onSendFiles = { onSendFiles(contact) },
                    onSendClipboard = { onSendClipboard(contact) },
                    onSendText = { onOpenTextComposer(contact) }
                )
            }
        }
    }
}

@Composable
private fun ServiceStatusCard(
    runtimeState: ServerRuntimeState,
    onToggleService: (Boolean) -> Unit,
    onOpenPairing: () -> Unit
) {
    val statusColor = if (runtimeState.isRunning && runtimeState.primaryIp != null) {
        Color(0xFF22C55E)
    } else if (runtimeState.isRunning) {
        Color(0xFFF59E0B)
    } else {
        Color(0xFF94A3B8)
    }

    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(statusColor)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(
                            text = if (runtimeState.isRunning) "隔空通道在线（后台常驻）" else "隔空通道已关闭",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (runtimeState.mdnsActive) {
                                "Bonjour 固定域名已激活 · 换 IP 自动可达"
                            } else {
                                "局域网 HTTP 通道"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Switch(
                    checked = runtimeState.isRunning,
                    onCheckedChange = onToggleService
                )
            }

            Spacer(Modifier.height(14.dp))
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "固定地址：${runtimeState.mdnsUrl}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "当前 IP：${runtimeState.ipUrl ?: "未连接到 Wi-Fi 或个人热点"}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    runtimeState.lastError?.let { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            FilledTonalButton(
                onClick = onOpenPairing,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(Icons.Rounded.QrCode2, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("生成首次配对二维码")
            }
        }
    }
}

@Composable
private fun ContactActionCard(
    contact: TrustedContact,
    isOnline: Boolean,
    onSendFiles: () -> Unit,
    onSendClipboard: () -> Unit,
    onSendText: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(44.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        val isMac = contact.deviceModel.contains("mac", ignoreCase = true) ||
                            contact.name.contains("mac", ignoreCase = true)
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
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (contact.isDefaultTarget) {
                            Spacer(Modifier.width(6.dp))
                            Icon(
                                imageVector = Icons.Rounded.Star,
                                contentDescription = "默认联络人",
                                tint = Color(0xFFF59E0B),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(if (isOnline) Color(0xFF22C55E) else Color(0xFF94A3B8))
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (isOnline) {
                                "设备实时在线 · 秒级推送"
                            } else {
                                "已登记联络人 · 上次活跃 ${formatTime(contact.lastSeenAt)}"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (contact.autoAccept) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Bolt,
                        contentDescription = null,
                        tint = Color(0xFF22C55E),
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "已开启免确认自动接收（对方发来照片/文件直接落盘）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onSendFiles,
                    modifier = Modifier.weight(1.3f),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Icon(Icons.Rounded.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("发照片/文件")
                }
                FilledTonalButton(
                    onClick = onSendClipboard,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp)
                ) {
                    Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("发剪贴板")
                }
                OutlinedButton(
                    onClick = onSendText,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp)
                ) {
                    Icon(Icons.Rounded.Notes, contentDescription = null, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

@Composable
private fun HistoryTab(
    transfers: List<TransferItem>,
    onCopyText: (String) -> Unit,
    onOpenFile: (TransferItem) -> Unit,
    onDelete: (String) -> Unit
) {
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
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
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
                        modifier = Modifier.size(42.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (item.kind == TransferKind.TEXT) {
                                item.textContent.orEmpty()
                            } else {
                                item.fileName
                            },
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(3.dp))
                        val dirLabel = if (item.direction == TransferDirection.INCOMING) {
                            "${item.contactName} → 安卓"
                        } else {
                            if (item.downloadedByPeer) "安卓 → ${item.contactName}（已签收）"
                            else "安卓 → ${item.contactName}（待接收）"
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
            }
        }
    }
}

@Composable
private fun ContactsAndSettingsTab(
    contacts: List<TrustedContact>,
    settings: AppSettings,
    runtimeState: ServerRuntimeState,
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
            Text(
                text = "已登记联络人管理",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        }

        if (contacts.isEmpty()) {
            item {
                Text(
                    text = "暂无已登记设备，请在首页点击扫码配对。",
                    style = MaterialTheme.typography.bodyMedium,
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
                                    contact.deviceModel,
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
                                Icon(Icons.Rounded.Delete, contentDescription = "解除绑定", tint = MaterialTheme.colorScheme.error)
                            }
                        }
                        HorizontalDivider()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("免确认自动接收", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "来自该设备的文件直接保存，不再弹窗询问",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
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
                            Text("复制 iOS 快捷指令直传接口 URL")
                        }
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(4.dp))
            Text(
                text = "本机与发现设置",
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
                        label = { Text("本机显示名称（iPhone 端可见）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = mdnsAlias,
                        onValueChange = { mdnsAlias = it },
                        label = { Text("固定 Bonjour 域名前缀（例如 airbridge）") },
                        supportingText = { Text("iPhone 永久访问地址：http://${mdnsAlias.ifBlank { "airbridge" }}.local:${settings.port}") },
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
                        Text("保存设置并刷新广播")
                    }
                    Text(
                        text = "当前可用网络 IP：${runtimeState.allIps.joinToString(", ").ifBlank { "无" }}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun PairingDialog(
    session: PairingSession?,
    runtimeState: ServerRuntimeState,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit
) {
    var useDirectIp by remember { mutableStateOf(false) }
    val code = session?.code ?: "------"
    val baseUrl = if (useDirectIp && runtimeState.ipUrl != null) {
        runtimeState.ipUrl!!
    } else {
        runtimeState.mdnsUrl
    }
    val ipParam = runtimeState.primaryIp?.let { "&ip=$it" }.orEmpty()
    val pairUrl = "$baseUrl/pair?code=$code$ipParam"
    val qrBitmap = remember(pairUrl) { NetworkUtils.generateQrBitmap(pairUrl, 540) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Shield, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("首次配对 · 登记联络人")
            }
        },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "用 iPhone 相机扫码，或在 Mac 浏览器打开 ${runtimeState.mdnsUrl} 输入配对码；一次登记为联络人后，以后无需再配对。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color.White,
                    shadowElevation = 2.dp
                ) {
                    Image(
                        bitmap = qrBitmap.asImageBitmap(),
                        contentDescription = "配对二维码",
                        modifier = Modifier
                            .size(220.dp)
                            .padding(10.dp)
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "一次性配对码：$code",
                    style = MaterialTheme.typography.titleMedium,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(6.dp))
                AssistChip(
                    onClick = { useDirectIp = !useDirectIp },
                    label = {
                        Text(
                            if (useDirectIp) "当前：直连 IP 模式（切换回 .local）"
                            else "当前：.local 固定域名（路由器拦截可切 IP）"
                        )
                    }
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("完成")
            }
        },
        dismissButton = {
            TextButton(onClick = onRefresh) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("刷新码")
            }
        }
    )
}

@Composable
private fun SendTextDialog(
    contactName: String,
    onSend: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("发送文字给 $contactName") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = { Text("输入链接、验证码或任意文本...") },
                minLines = 3,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(
                onClick = { if (text.isNotBlank()) onSend(text.trim()) },
                enabled = text.isNotBlank()
            ) {
                Text("发送")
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
    onConfirm: (TrustedContact) -> Unit,
    onOpenPairing: () -> Unit,
    onDismiss: () -> Unit
) {
    val itemCount = payload.uris.size + if (payload.text.isNullOrBlank()) 0 else 1
    var selectedId by remember(contacts) {
        mutableStateOf(
            contacts.firstOrNull { it.isDefaultTarget }?.id ?: contacts.firstOrNull()?.id
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("隔空发送 $itemCount 个项目") },
        text = {
            if (contacts.isEmpty()) {
                Text("你还没有登记过 iPhone 联络人，请先扫码配对一次。")
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "选择接收的已登记设备：",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    contacts.forEach { contact ->
                        val selected = contact.id == selectedId
                        Surface(
                            onClick = { selectedId = contact.id },
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val isMac = contact.deviceModel.contains("mac", ignoreCase = true) ||
                                    contact.name.contains("mac", ignoreCase = true)
                                Icon(
                                    if (isMac) Icons.Rounded.LaptopMac else Icons.Rounded.PhoneIphone,
                                    contentDescription = null
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(contact.name, modifier = Modifier.weight(1f), fontWeight = FontWeight.Medium)
                                if (selected) {
                                    Icon(
                                        Icons.Rounded.CheckCircle,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (contacts.isEmpty()) {
                Button(onClick = onOpenPairing) { Text("去配对") }
            } else {
                Button(
                    onClick = {
                        contacts.firstOrNull { it.id == selectedId }?.let(onConfirm)
                    },
                    enabled = selectedId != null
                ) {
                    Text("立即发送")
                }
            }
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
