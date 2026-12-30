package com.airbridge.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.airbridge.app.net.LanDiscoveryManager
import com.airbridge.app.service.AirBridgeService
import com.airbridge.app.ui.AirBridgeScreen
import com.airbridge.app.ui.PendingSharePayload
import com.airbridge.app.ui.theme.AirBridgeTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private val pendingShareState = mutableStateOf<PendingSharePayload?>(null)

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        AirBridgeService.start(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        ensureNotificationPermissionAndStartService()
        handleShareIntent(intent)

        val repository = (application as AirBridgeApp).repository

        setContent {
            AirBridgeTheme {
                AirBridgeScreen(
                    repository = repository,
                    pendingShare = pendingShareState.value,
                    onClearPendingShare = { pendingShareState.value = null }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    private fun ensureNotificationPermissionAndStartService() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        AirBridgeService.start(this)
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action == Intent.ACTION_VIEW && intent.data?.scheme == "airbridge") {
            val uri = intent.data ?: return
            val host = uri.getQueryParameter("host")?.trim().orEmpty()
            val port = uri.getQueryParameter("port")?.toIntOrNull() ?: 8766
            if (host.isNotBlank()) {
                val repo = (application as AirBridgeApp).repository
                lifecycleScope.launch {
                    val peer = withContext(Dispatchers.IO) {
                        LanDiscoveryManager.probePcHost(host, port)
                    }
                    if (peer != null) {
                        repo.upsertNearbyPeer(peer)
                        if (LanDiscoveryManager.isTailscaleIp(host)) {
                            repo.updateSettings {
                                it.copy(remoteHost = host, remotePort = port, remoteName = peer.name)
                            }
                            Toast.makeText(this@MainActivity, "已绑定 5G 远程电脑：${peer.name}", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(this@MainActivity, "已自动直连电脑：${peer.name}", Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        Toast.makeText(this@MainActivity, "无法连接 $host:$port，请确认电脑已放行防火墙", Toast.LENGTH_LONG).show()
                    }
                }
            }
            return
        }
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                val payload = PendingSharePayload(
                    uris = listOfNotNull(uri),
                    text = if (uri == null) text else null
                )
                if (!payload.isEmpty) {
                    pendingShareState.value = payload
                }
            }

            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                } ?: emptyList()
                if (uris.isNotEmpty()) {
                    pendingShareState.value = PendingSharePayload(uris = uris)
                }
            }
        }
    }
}
