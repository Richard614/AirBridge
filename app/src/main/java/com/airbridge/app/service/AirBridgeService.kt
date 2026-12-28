package com.airbridge.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.airbridge.app.AirBridgeApp
import com.airbridge.app.MainActivity
import com.airbridge.app.model.TransferItem
import com.airbridge.app.model.TransferKind
import com.airbridge.app.net.HttpBridgeServer
import com.airbridge.app.net.LanDiscoveryManager
import com.airbridge.app.net.MacHubSyncClient
import com.airbridge.app.net.MdnsResponder
import com.airbridge.app.net.NetworkUtils
import com.airbridge.app.net.WifiNetworkBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class AirBridgeService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var httpServer: HttpBridgeServer
    private lateinit var mdnsResponder: MdnsResponder
    private lateinit var lanDiscovery: LanDiscoveryManager
    private lateinit var macHubSync: MacHubSyncClient
    private var wifiLock: WifiManager.WifiLock? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        val app = application as AirBridgeApp
        mdnsResponder = MdnsResponder(this, scope)
        lanDiscovery = LanDiscoveryManager(this, app.repository, scope)
        macHubSync = MacHubSyncClient(
            context = this,
            repository = app.repository,
            scope = scope,
            onIncomingSaved = { item -> postReceivedNotification(item) }
        )
        httpServer = HttpBridgeServer(
            context = this,
            repository = app.repository,
            scope = scope,
            onIncomingTransferSaved = { item -> postReceivedNotification(item) }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopAll()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RESTART -> {
                stopAll()
                startAll()
            }
            ACTION_SCAN_NOW -> {
                if (::lanDiscovery.isInitialized) {
                    lanDiscovery.triggerScanNow()
                }
                refreshNetworkState()
            }
            else -> {
                startAll()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stopAll()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startAll() {
        val repo = (application as AirBridgeApp).repository
        val settings = repo.settings.value

        val notif = buildForegroundNotification("局域网已就绪 · 端口 ${settings.port}")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID_SERVICE, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID_SERVICE, notif)
        }

        acquireWifiLock()
        WifiNetworkBinder.refreshAndBindProcess(this)
        httpServer.start(settings.port)
        mdnsResponder.start(settings.mdnsHost, settings.port, settings.deviceName)
        lanDiscovery.start()
        macHubSync.start()
        registerNetworkWatcher()
        refreshNetworkState()

        scope.launch {
            while (isActive) {
                delay(5_000L)
                refreshNetworkState()
            }
        }
    }

    private fun stopAll() {
        unregisterNetworkWatcher()
        releaseWifiLock()
        WifiNetworkBinder.clearProcessBinding(this)
        if (::macHubSync.isInitialized) macHubSync.stop()
        if (::lanDiscovery.isInitialized) lanDiscovery.stop()
        if (::httpServer.isInitialized) httpServer.stop()
        if (::mdnsResponder.isInitialized) mdnsResponder.stop()
        val repo = (application as AirBridgeApp).repository
        repo.updateRuntimeState {
            it.copy(isRunning = false, mdnsActive = false, isScanningLan = false, onlineContactIds = emptySet())
        }
    }

    private fun refreshNetworkState() {
        WifiNetworkBinder.refreshAndBindProcess(this)
        val repo = (application as AirBridgeApp).repository
        val settings = repo.settings.value
        val ifaces = NetworkUtils.getLocalInterfaces()
        val ips = ifaces.map { it.ip }
        val labels = ifaces.associate { it.ip to it.label }
        val primary = ips.firstOrNull()
        val prevIp = repo.runtimeState.value.primaryIp

        repo.updateRuntimeState {
            it.copy(
                isRunning = true,
                mdnsActive = mdnsResponder.isResponderActive,
                isVpnActive = WifiNetworkBinder.isVpnDetected,
                isWifiBypassActive = WifiNetworkBinder.isBoundToWifi,
                isHotspotActive = ifaces.any { info -> info.isHotspot },
                primaryIp = primary,
                allIps = ips,
                interfaceLabels = labels,
                port = settings.port,
                mdnsHost = settings.mdnsHost,
                lastError = if (primary == null) "未检测到局域网或热点 IP，请连接 Wi-Fi 或开启个人热点" else null
            )
        }

        if (primary != null && primary != prevIp) {
            mdnsResponder.announceNow()
            lanDiscovery.triggerScanNow()
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(
                NOTIF_ID_SERVICE,
                buildForegroundNotification("在线 · http://$primary:${settings.port}")
            )
        }
    }

    private fun registerNetworkWatcher() {
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    refreshNetworkState()
                    mdnsResponder.announceNow()
                    lanDiscovery.triggerScanNow()
                }

                override fun onLost(network: Network) {
                    refreshNetworkState()
                }
            }
            networkCallback = cb
            cm.registerNetworkCallback(req, cb)
        }
    }

    private fun unregisterNetworkWatcher() {
        runCatching {
            val cb = networkCallback ?: return
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.unregisterNetworkCallback(cb)
        }
        networkCallback = null
    }

    private fun acquireWifiLock() {
        runCatching {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            @Suppress("DEPRECATION")
            val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm?.createWifiLock(lockMode, "AirBridgeWifiLock")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseWifiLock() {
        runCatching {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
        wifiLock = null
    }

    private fun createNotificationChannels() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_SERVICE,
                "灵犀隔空常驻服务",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "保持局域网设备发现与隔空传输服务在线"
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_TRANSFERS,
                "隔空接收提醒",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "收到照片、文件或文本时通知"
            }
        )
    }

    private fun buildForegroundNotification(content: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, AirBridgeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_SERVICE)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle("灵犀隔空在线")
            .setContentText(content)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "停止", stopIntent)
            .build()
    }

    private fun postReceivedNotification(item: TransferItem) {
        val openIntent = PendingIntent.getActivity(
            this,
            item.id.hashCode(),
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val title = if (item.kind == TransferKind.TEXT) {
            "收到来自 ${item.contactName} 的文本（已复制）"
        } else {
            "已保存来自 ${item.contactName} 的文件"
        }
        val body = if (item.kind == TransferKind.TEXT) {
            item.textContent.orEmpty().take(80)
        } else {
            "${item.fileName} · ${NetworkUtils.formatBytes(item.sizeBytes)}"
        }
        val notif = NotificationCompat.Builder(this, CHANNEL_TRANSFERS)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(openIntent)
            .setAutoCancel(true)
            .build()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(item.id.hashCode(), notif)
    }

    companion object {
        const val ACTION_START = "com.airbridge.app.START"
        const val ACTION_STOP = "com.airbridge.app.STOP"
        const val ACTION_RESTART = "com.airbridge.app.RESTART"
        const val ACTION_SCAN_NOW = "com.airbridge.app.SCAN_NOW"

        private const val CHANNEL_SERVICE = "airbridge_service"
        private const val CHANNEL_TRANSFERS = "airbridge_transfers"
        private const val NOTIF_ID_SERVICE = 1001

        fun start(context: Context) {
            context.startForegroundService(Intent(context, AirBridgeService::class.java).setAction(ACTION_START))
        }

        fun restart(context: Context) {
            context.startForegroundService(Intent(context, AirBridgeService::class.java).setAction(ACTION_RESTART))
        }

        fun scanNow(context: Context) {
            context.startForegroundService(Intent(context, AirBridgeService::class.java).setAction(ACTION_SCAN_NOW))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, AirBridgeService::class.java).setAction(ACTION_STOP))
        }
    }
}
