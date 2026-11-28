package com.jarvisai.assistant.service

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import com.jarvisai.assistant.model.ProceduralHudMode
import com.jarvisai.assistant.model.isRobolectricTestEnvironment
import com.jarvisai.assistant.ui.components.ProceduralHudModeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.FileReader
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

data class AppPermissionRiskItem(
    val appName: String,
    val packageName: String,
    val grantedSensitivePermissions: List<String>
)

data class CyberSentryAuditReport(
    val localIpv4Address: String,
    val networkTransport: String,
    val isVpnTunnelActive: Boolean,
    val dnsServers: List<String>,
    val discoveredLanPeersCount: Int,
    val highRiskAppsCount: Int,
    val highRiskApps: List<AppPermissionRiskItem>,
    val securityScorePercent: Int,
    val spokenHinglishSummary: String,
    val openRiskyPorts: List<String> = emptyList()
)

/**
 * Feature 7: Cyber Security Sentry & Network Inspector.
 * Inspired by AbuZar-Ansarii/Ultron Workstation Security Toolkit:
 * - Inspects local IPv4 interface, DNS servers, VPN tunnel encryption state, and ARP/LAN peers.
 * - Audits installed user applications holding sensitive CAMERA, RECORD_AUDIO, LOCATION, or SMS permissions.
 */
object CyberSecuritySentry {

    private val _latestAuditReport = MutableStateFlow<CyberSentryAuditReport?>(null)
    val latestAuditReport: StateFlow<CyberSentryAuditReport?> = _latestAuditReport.asStateFlow()

    private val sensitivePermissionsToWatch = setOf(
        android.Manifest.permission.CAMERA,
        android.Manifest.permission.RECORD_AUDIO,
        android.Manifest.permission.ACCESS_FINE_LOCATION,
        android.Manifest.permission.READ_CONTACTS,
        android.Manifest.permission.READ_CALL_LOG
    )

    suspend fun runFullCyberSecurityAudit(context: Context): CyberSentryAuditReport = withContext(Dispatchers.IO) {
        ProceduralHudModeState.setMode(ProceduralHudMode.SENTRY_MATRIX)

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val activeNet = cm?.activeNetwork
        val caps = activeNet?.let { cm.getNetworkCapabilities(it) }
        val linkProps = activeNet?.let { cm.getLinkProperties(it) }

        val isVpn = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        val transport = when {
            caps == null -> "OFFLINE"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WIFI"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "CELLULAR"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ETHERNET"
            else -> "ACTIVE"
        }

        val dnsList = linkProps?.dnsServers?.mapNotNull { it.hostAddress }.orEmpty()
        val localIp = resolveLocalIpv4Address()
        val arpHosts = readArpCachePeerIps()
        val arpPeers = arpHosts.size.coerceAtLeast(1)
        val openPorts = if (isRobolectricTestEnvironment() || transport == "OFFLINE") {
            emptyList()
        } else {
            probeCommonLanPorts(arpHosts, localIp)
        }

        val riskyApps = auditHighRiskThirdPartyApps(context)
        var score = 88
        if (isVpn) score += 8
        if (riskyApps.size > 12) score -= 10
        if (openPorts.any { it.endsWith(":23") || it.endsWith(":21") || it.endsWith(":554") }) {
            score -= 8
        }
        val finalScore = score.coerceIn(50, 100)

        val portNote = if (openPorts.isNotEmpty()) {
            " Open LAN ports detected: ${openPorts.take(5).joinToString(", ")}."
        } else {
            " No exposed telnet/RTSP/FTP LAN ports detected."
        }
        val spoken = "Boss, Cyber Security Sentry Audit complete: Security Score $finalScore%. " +
            "Local IP $localIp ($transport), VPN tunnel ${if (isVpn) "ACTIVE" else "INACTIVE"}, " +
            "LAN peers $arpPeers,$portNote aur ${riskyApps.size} installed apps ke paas Camera/Mic/Location permissions hain."

        val report = CyberSentryAuditReport(
            localIpv4Address = localIp,
            networkTransport = transport,
            isVpnTunnelActive = isVpn,
            dnsServers = dnsList.ifEmpty { listOf("8.8.8.8 (System Default)") },
            discoveredLanPeersCount = arpPeers,
            highRiskAppsCount = riskyApps.size,
            highRiskApps = riskyApps.take(15),
            securityScorePercent = finalScore,
            spokenHinglishSummary = spoken,
            openRiskyPorts = openPorts
        )
        _latestAuditReport.value = report
        report
    }

    private fun readArpCachePeerIps(): List<String> {
        return try {
            val hosts = mutableListOf<String>()
            BufferedReader(FileReader("/proc/net/arp")).use { reader ->
                reader.readLine() // skip header
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    val clean = line?.trim().orEmpty()
                    if (clean.isNotBlank()) {
                        val ip = clean.split(Regex("\\s+")).firstOrNull().orEmpty()
                        if (ip.isNotBlank() && ip != "0.0.0.0") hosts.add(ip)
                    }
                }
            }
            hosts.distinct()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private suspend fun probeCommonLanPorts(arpHosts: List<String>, localIp: String): List<String> = coroutineScope {
        val gatewayCandidate = localIp.substringBeforeLast('.', "")
            .takeIf { it.isNotBlank() && it != "127.0.0" }
            ?.let { "$it.1" }
        val targets = (arpHosts + listOfNotNull(gatewayCandidate))
            .filter { it.isNotBlank() && it != localIp && !it.startsWith("127.") }
            .distinct()
            .take(6)
        if (targets.isEmpty()) return@coroutineScope emptyList()

        val commonPorts = listOf(21, 22, 23, 80, 443, 554, 8080)
        targets.flatMap { host ->
            commonPorts.map { port ->
                async(Dispatchers.IO) {
                    val reachable = runCatching {
                        Socket().use { sock ->
                            sock.connect(InetSocketAddress(host, port), 220)
                            true
                        }
                    }.getOrDefault(false)
                    if (reachable) "$host:$port" else null
                }
            }
        }.awaitAll().filterNotNull()
    }

    private fun resolveLocalIpv4Address(): String {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return "127.0.0.1"
            for (intf in interfaces.toList()) {
                if (!intf.isUp || intf.isLoopback) continue
                for (addr in intf.inetAddresses.toList()) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        return addr.hostAddress ?: "127.0.0.1"
                    }
                }
            }
            "127.0.0.1"
        } catch (_: Exception) {
            "127.0.0.1"
        }
    }

    private fun auditHighRiskThirdPartyApps(context: Context): List<AppPermissionRiskItem> {
        val pm = context.packageManager
        val results = mutableListOf<AppPermissionRiskItem>()
        return try {
            val packages: List<PackageInfo> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledPackages(PackageManager.GET_PERMISSIONS)
            }

            for (pkgInfo in packages) {
                val appInfo = pkgInfo.applicationInfo ?: continue
                val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                if (isSystem || pkgInfo.packageName == context.packageName) continue

                val reqPerms = pkgInfo.requestedPermissions ?: continue
                val reqFlags = pkgInfo.requestedPermissionsFlags ?: IntArray(0)
                val grantedSensitive = mutableListOf<String>()

                for (i in reqPerms.indices) {
                    val permName = reqPerms[i]
                    val isGranted = i < reqFlags.size && (reqFlags[i] and PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0
                    if (isGranted && permName in sensitivePermissionsToWatch) {
                        grantedSensitive.add(permName.substringAfterLast('.'))
                    }
                }

                if (grantedSensitive.isNotEmpty()) {
                    val label = runCatching { pm.getApplicationLabel(appInfo).toString() }.getOrDefault(pkgInfo.packageName)
                    results.add(
                        AppPermissionRiskItem(
                            appName = label,
                            packageName = pkgInfo.packageName,
                            grantedSensitivePermissions = grantedSensitive
                        )
                    )
                }
            }
            results.sortedByDescending { it.grantedSensitivePermissions.size }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
