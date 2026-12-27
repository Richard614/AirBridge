package com.airbridge.app.net

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Locale

object NetworkUtils {

    data class LocalInterfaceInfo(
        val name: String,
        val ip: String,
        val priority: Int
    )

    /**
     * Collects all usable local IPv4 addresses across Wi-Fi (wlan*),
     * Android personal hotspot (ap*/swlan*), and USB/Ethernet interfaces,
     * sorted so the best LAN/hotspot address comes first.
     */
    fun getLocalIpv4Addresses(): List<String> {
        val candidates = mutableListOf<LocalInterfaceInfo>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                val name = iface.name.lowercase(Locale.US)
                // Skip cellular data & VPN tunnel interfaces
                if (name.startsWith("rmnet") || name.startsWith("ccmni") ||
                    name.startsWith("tun") || name.startsWith("ppp") ||
                    name.startsWith("p2p") || name.startsWith("dummy")
                ) continue

                val priority = when {
                    name.startsWith("wlan") -> 1
                    name.startsWith("swlan") || name.startsWith("ap") -> 2
                    name.startsWith("eth") || name.startsWith("rndis") -> 3
                    else -> 4
                }

                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        val ip = addr.hostAddress ?: continue
                        candidates += LocalInterfaceInfo(name, ip, priority)
                    }
                }
            }
        }
        return candidates
            .sortedBy { it.priority }
            .map { it.ip }
            .distinct()
    }

    fun getPrimaryIpv4(): String? = getLocalIpv4Addresses().firstOrNull()

    fun generateQrBitmap(content: String, sizePx: Int = 560): Bitmap {
        val hints = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.MARGIN to 1
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val pixels = IntArray(sizePx * sizePx)
        for (y in 0 until sizePx) {
            val offset = y * sizePx
            for (x in 0 until sizePx) {
                pixels[offset + x] = if (matrix[x, y]) Color.parseColor("#0F172A") else Color.WHITE
            }
        }
        return Bitmap.createBitmap(pixels, sizePx, sizePx, Bitmap.Config.ARGB_8888)
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }
}
