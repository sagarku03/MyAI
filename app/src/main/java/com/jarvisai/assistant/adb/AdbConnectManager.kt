package com.jarvisai.assistant.adb

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import com.jarvisai.assistant.data.preferences.AuthPreferences
import com.jarvisai.assistant.terminal.CommandExecutionResult
import com.jarvisai.assistant.terminal.LocalEnvironmentManager
import com.jarvisai.assistant.terminal.LocalTerminalBridge
import com.jarvisai.assistant.terminal.chroot.ChrootInstall
import com.jarvisai.assistant.terminal.chroot.ChrootSetup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress
import java.net.NetworkInterface
import kotlin.coroutines.resume

sealed class AdbPairingState {
    data object Idle : AdbPairingState()
    data object Searching : AdbPairingState()
    data class Ready(val port: Int) : AdbPairingState()
    data class InProgress(val port: Int) : AdbPairingState()
    data object Paired : AdbPairingState()
    data class Failed(val message: String) : AdbPairingState()
}

data class AdbDeviceState(
    val isConnected: Boolean = false,
    val deviceSerial: String? = null,
    val isAdbInstalled: Boolean = false,
    val pairingState: AdbPairingState = AdbPairingState.Idle,
    val activePort: Int? = null,
    val statusMessage: String = "Disconnected"
)

/**
 * Connects the terminal's adb to this device over Wireless debugging via mDNS (`_adb-tls-pairing._tcp` and
 * `_adb-tls-connect._tcp`), notification-shade code entry, automatic reconnection, and optional
 * `WRITE_SECURE_SETTINGS` auto-enable for Wireless debugging. Also exposes legacy [deviceState] for compatibility.
 */
object AdbConnectManager {

    private const val TAG = "AdbConnectManager"
    private const val PREFS = "adb_connect"
    const val PAIRING_SERVICE = "_adb-tls-pairing._tcp"
    const val CONNECT_SERVICE = "_adb-tls-connect._tcp"
    private const val ADB_WIFI_ENABLED = "adb_wifi_enabled"
    const val DEFAULT_HOST = "127.0.0.1"

    private const val WRITE_SECURE_SETTINGS = "android.permission.WRITE_SECURE_SETTINGS"
    private const val WIRELESS_BY_AGENTRA = "wireless_turned_on_by_antigem"
    private const val WIRELESS_IDLE_OFF_KEY = "wireless_idle_off_min"
    const val DEFAULT_WIRELESS_IDLE_OFF_MIN = 10
    val WIRELESS_IDLE_OFF_CHOICES = listOf(0, 5, 10, 15, 30, 60)

    sealed interface Pairing {
        data object Idle : Pairing
        data object Searching : Pairing
        data class Ready(val port: Int) : Pairing
        data class InProgress(val port: Int) : Pairing
        data object Paired : Pairing
        data class Failed(val message: String, val port: Int?) : Pairing
    }

    data class Device(val serial: String, val state: String)

    data class State(
        val adbInstalled: Boolean? = null,
        val adbVersion: String? = null,
        val adbBroken: String? = null,
        val refreshing: Boolean = false,
        val installing: Boolean = false,
        val installLog: List<String> = emptyList(),
        val installError: String? = null,
        val devices: List<Device> = emptyList(),
        val busy: String? = null,
        val message: String? = null,
        val isError: Boolean = false,
        val pairing: Pairing = Pairing.Idle,
        val host: String = DEFAULT_HOST,
        val autoReconnect: Boolean = true,
        val pairedOnce: Boolean = false,
        val autoWireless: Boolean = false,
        val wirelessIdleOffMin: Int = DEFAULT_WIRELESS_IDLE_OFF_MIN,
        val secureSettings: Boolean = false,
        val grantingSecureSettings: Boolean = false
    ) {
        val connectedDevice: Device? get() = devices.firstOrNull { it.state == "device" }
    }

    private lateinit var appContext: Context
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val prefs get() = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val _deviceState = MutableStateFlow(AdbDeviceState())
    val deviceState: StateFlow<AdbDeviceState> = _deviceState.asStateFlow()

    private var pairingJob: Job? = null
    private var autoConnectJob: Job? = null
    private var installJob: Job? = null
    private var connectJob: Job? = null
    private var wirelessOffJob: Job? = null

    @Volatile private var pairingServiceRunning = false
    @Volatile private var discoveredConnectPort: Int? = null

    private fun updateState(transform: (State) -> State) {
        val updated = _state.updateAndGetCompat(transform)
        syncLegacyDeviceState(updated)
    }

    private fun MutableStateFlow<State>.updateAndGetCompat(transform: (State) -> State): State {
        while (true) {
            val cur = value
            val next = transform(cur)
            if (compareAndSet(cur, next)) return next
        }
    }

    private fun syncLegacyDeviceState(s: State) {
        val conn = s.connectedDevice
        val legacyPairing = when (val p = s.pairing) {
            Pairing.Idle -> AdbPairingState.Idle
            Pairing.Searching -> AdbPairingState.Searching
            is Pairing.Ready -> AdbPairingState.Ready(p.port)
            is Pairing.InProgress -> AdbPairingState.InProgress(p.port)
            Pairing.Paired -> AdbPairingState.Paired
            is Pairing.Failed -> AdbPairingState.Failed(p.message)
        }
        val port = conn?.serial?.substringAfter(":", "")?.toIntOrNull() ?: discoveredConnectPort
        val statusMsg = s.message ?: s.busy ?: if (conn != null) "Connected (${conn.serial})" else "Disconnected"
        _deviceState.value = AdbDeviceState(
            isConnected = conn != null,
            deviceSerial = conn?.serial,
            isAdbInstalled = s.adbInstalled == true,
            pairingState = legacyPairing,
            activePort = port,
            statusMessage = statusMsg
        )
    }

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        LocalTerminalBridge.instance.init(appContext)
        DeviceAccess.init(appContext)

        updateState {
            it.copy(
                host = prefs.getString("host", DEFAULT_HOST) ?: DEFAULT_HOST,
                autoReconnect = prefs.getBoolean("auto_reconnect", true),
                pairedOnce = prefs.getBoolean("paired_once", false),
                autoWireless = prefs.getBoolean("auto_wireless", false),
                wirelessIdleOffMin = prefs.getInt(WIRELESS_IDLE_OFF_KEY, DEFAULT_WIRELESS_IDLE_OFF_MIN),
                secureSettings = hasSecureSettings()
            )
        }
        if (prefs.getBoolean(WIRELESS_BY_AGENTRA, false)) scheduleWirelessOff()

        runCatching {
            appContext.contentResolver.registerContentObserver(
                Settings.Global.getUriFor(ADB_WIFI_ENABLED),
                false,
                object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) {
                        if (isWirelessDebuggingOn(appContext)) maybeAutoConnect()
                        else prefs.edit().putBoolean(WIRELESS_BY_AGENTRA, false).apply()
                    }
                }
            )
        }.onFailure { Log.w(TAG, "Cannot watch Wireless debugging: ${it.message}") }

        runCatching {
            appContext.getSystemService(ConnectivityManager::class.java)?.registerNetworkCallback(
                NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(),
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        scope.launch {
                            delay(3000)
                            maybeTurnOnWireless()
                        }
                    }
                }
            )
        }.onFailure { Log.w(TAG, "Cannot watch Wi-Fi: ${it.message}") }

        if (isWirelessDebuggingOn(appContext)) maybeAutoConnect()
        else scope.launch {
            delay(2000)
            maybeTurnOnWireless()
        }
    }

    fun connectPorts(): Flow<Int> = localServicePorts(CONNECT_SERVICE)
    fun pairingPorts(): Flow<Int> = localServicePorts(PAIRING_SERVICE)

    fun isDeveloperOptionsEnabled(context: Context): Boolean = isDeveloperOptionsOn(context)

    fun isDeveloperOptionsOn(context: Context): Boolean =
        Settings.Global.getInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1

    fun isWirelessDebuggingOn(context: Context): Boolean =
        Settings.Global.getInt(context.contentResolver, ADB_WIFI_ENABLED, 0) == 1

    fun isWirelessDebuggingSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    fun openWirelessDebuggingSettings(context: Context) {
        val intent = if (isDeveloperOptionsOn(context)) {
            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
                putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
                putExtra(
                    ":settings:show_fragment_args",
                    Bundle().apply { putString(":settings:fragment_args_key", "toggle_adb_wireless") }
                )
            }
        } else {
            Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)
        }
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure {
                runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
    }

    fun setHost(host: String) {
        val value = host.trim().ifBlank { DEFAULT_HOST }
        if (::appContext.isInitialized) prefs.edit().putString("host", value).apply()
        updateState { it.copy(host = value) }
    }

    fun setAutoReconnect(enabled: Boolean) {
        if (::appContext.isInitialized) prefs.edit().putBoolean("auto_reconnect", enabled).apply()
        updateState { it.copy(autoReconnect = enabled) }
        if (enabled && ::appContext.isInitialized && isWirelessDebuggingOn(appContext)) maybeAutoConnect()
    }

    fun clearMessage() = updateState { it.copy(message = null, isError = false) }

    // ---------------- WRITE_SECURE_SETTINGS auto-wireless ----------------

    fun hasSecureSettings(): Boolean =
        ::appContext.isInitialized &&
            appContext.checkSelfPermission(WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    fun setAutoWireless(enabled: Boolean) = scope.launch {
        if (!::appContext.isInitialized) return@launch
        if (!enabled) {
            prefs.edit().putBoolean("auto_wireless", false).apply()
            updateState { it.copy(autoWireless = false) }
            return@launch
        }
        if (!hasSecureSettings()) {
            updateState { it.copy(grantingSecureSettings = true) }
            val error = try {
                grantSecureSettings()
            } finally {
                updateState { it.copy(grantingSecureSettings = false) }
            }
            if (error != null) {
                report(error, true)
                return@launch
            }
        }
        prefs.edit().putBoolean("auto_wireless", true).apply()
        updateState { it.copy(autoWireless = true, secureSettings = true) }
        report("Wireless debugging will be turned back on automatically on Wi-Fi.")
        maybeTurnOnWireless()
    }

    private suspend fun grantSecureSettings(): String? {
        val command = "pm grant ${appContext.packageName} $WRITE_SECURE_SETTINGS"
        refreshNow()
        val device = _state.value.connectedDevice
        val tried = mutableListOf<String>()
        if (device != null) {
            tried += "adb: " + deviceShell(device, command, 20).output.trim().ifBlank { "(no output)" }
        }
        if (!hasSecureSettings() && ShizukuShell.status.value.ready) {
            tried += "Shizuku: " + DeviceAccess.shell(command, 20, DeviceAccess.Mode.SHIZUKU).output.trim().ifBlank { "(no output)" }
        }
        if (!hasSecureSettings() && RootShell.state.value.check == RootShell.Check.GRANTED) {
            tried += "root: " + DeviceAccess.shell(command, 20, DeviceAccess.Mode.ROOT).output.trim().ifBlank { "(no output)" }
        }
        if (hasSecureSettings()) return null
        return if (tried.isEmpty()) {
            "Connect ADB first (or set up Shizuku or Root in the other tab) so Agentra can grant WRITE_SECURE_SETTINGS once."
        } else {
            "Couldn't grant WRITE_SECURE_SETTINGS (${tried.joinToString("; ")})"
        }
    }

    private fun onWifi(): Boolean = runCatching {
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return false
        @Suppress("DEPRECATION")
        cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
    }.getOrDefault(false)

    private fun maybeTurnOnWireless(): Boolean {
        if (!::appContext.isInitialized || !isWirelessDebuggingSupported()) return false
        if (isWirelessDebuggingOn(appContext)) return true
        val s = _state.value
        if (!s.autoWireless || !isDeveloperOptionsOn(appContext) || !onWifi()) return false
        if (!hasSecureSettings()) {
            updateState { it.copy(secureSettings = false) }
            return false
        }
        return runCatching { Settings.Global.putInt(appContext.contentResolver, ADB_WIFI_ENABLED, 1) }
            .onSuccess {
                Log.d(TAG, "Turned Wireless debugging on")
                prefs.edit().putBoolean(WIRELESS_BY_AGENTRA, true).apply()
                scheduleWirelessOff()
            }
            .onFailure { Log.w(TAG, "Turning Wireless debugging on failed: ${it.message}") }
            .isSuccess
    }

    fun setWirelessIdleOff(minutes: Int) {
        if (!::appContext.isInitialized) return
        prefs.edit().putInt(WIRELESS_IDLE_OFF_KEY, minutes).apply()
        updateState { it.copy(wirelessIdleOffMin = minutes) }
        if (prefs.getBoolean(WIRELESS_BY_AGENTRA, false)) scheduleWirelessOff() else cancelWirelessOff()
    }

    @Synchronized
    private fun cancelWirelessOff() {
        wirelessOffJob?.cancel()
        wirelessOffJob = null
    }

    @Synchronized
    private fun scheduleWirelessOff() {
        wirelessOffJob?.cancel()
        wirelessOffJob = null
        if (!::appContext.isInitialized) return
        val minutes = prefs.getInt(WIRELESS_IDLE_OFF_KEY, DEFAULT_WIRELESS_IDLE_OFF_MIN)
        if (minutes <= 0) return
        wirelessOffJob = scope.launch {
            delay(minutes * 60_000L)
            if (!prefs.getBoolean(WIRELESS_BY_AGENTRA, false)) return@launch
            prefs.edit().putBoolean(WIRELESS_BY_AGENTRA, false).apply()
            if (isWirelessDebuggingOn(appContext) && hasSecureSettings()) {
                runCatching { Settings.Global.putInt(appContext.contentResolver, ADB_WIFI_ENABLED, 0) }
                    .onSuccess { Log.d(TAG, "Turned Wireless debugging off again (idle)") }
                    .onFailure { Log.w(TAG, "Turning Wireless debugging off failed: ${it.message}") }
            }
        }
    }

    private fun report(message: String, isError: Boolean = false) =
        updateState { it.copy(message = message, isError = isError) }

    // ---------------- shell / adb ----------------

    private val chroot: ChrootInstall? get() = ChrootSetup.install()
    val inChroot: Boolean get() = chroot != null

    private suspend fun shell(
        command: String,
        timeoutSeconds: Long = 30,
        onLine: ((String) -> Unit)? = null
    ): CommandExecutionResult {
        chroot?.let { install ->
            val started = System.currentTimeMillis()
            val r = ChrootSetup.asUser(
                appContext,
                install,
                "( $command ) < /dev/null 2>&1",
                timeoutMs = (timeoutSeconds + 15) * 1000,
                onLine = onLine
            )
            val output = r.out.joinToString("\n").ifBlank { if (r.ok) "" else r.message() }
            return CommandExecutionResult(r.exitCode, output, System.currentTimeMillis() - started)
        }
        return if (onLine != null) {
            val started = System.currentTimeMillis()
            val lines = StringBuilder()
            val code = LocalEnvironmentManager.executeCommandLive(
                context = appContext,
                command = "( $command ) < /dev/null",
                timeoutMs = timeoutSeconds * 1000L
            ) { line ->
                lines.appendLine(line)
                onLine(line)
            }
            CommandExecutionResult(code, lines.toString().trim(), System.currentTimeMillis() - started)
        } else {
            LocalTerminalBridge.instance.executeCommand("( $command ) < /dev/null", timeoutMs = timeoutSeconds * 1000L)
        }
    }

    private suspend fun adb(args: String, seconds: Int = 20): CommandExecutionResult =
        shell("timeout $seconds adb $args", seconds + 5L)

    fun checkAdbInstalled() {
        refresh(quiet = true)
    }

    suspend fun refreshConnectedDevices() {
        if (!::appContext.isInitialized) return
        refreshNow()
    }

    fun refresh(quiet: Boolean = false) = scope.launch {
        if (!::appContext.isInitialized) return@launch
        if (!quiet) updateState { it.copy(refreshing = true) }
        try {
            refreshNow()
        } finally {
            updateState { it.copy(refreshing = false) }
        }
    }

    fun refreshAndConnect(quiet: Boolean = true) = scope.launch {
        if (!::appContext.isInitialized) return@launch
        updateState { it.copy(refreshing = true) }
        try {
            refreshNow()
        } finally {
            updateState { it.copy(refreshing = false) }
        }
        val s = _state.value
        if (s.adbInstalled != true || s.connectedDevice != null || !s.pairedOnce || s.busy != null) return@launch
        if (pairingJob?.isActive == true || autoConnectJob?.isActive == true || connectJob?.isActive == true) return@launch
        if (!isWirelessDebuggingOn(appContext)) {
            if (!maybeTurnOnWireless() && !quiet) report("Wireless debugging is off. Turn it on to connect.", true)
            return@launch
        }
        connectJob = scope.launch { connectNow(null, quiet) }
    }

    private suspend fun refreshNow() {
        if (!::appContext.isInitialized) return
        val found = shell("command -v adb >/dev/null 2>&1 || exit 127; adb version", 15)
        val output = found.output.trim()
        val works = found.exitCode == 0 && output.startsWith("Android Debug Bridge")
        val broken = if (!works && found.exitCode != 127) {
            output.ifBlank { "adb exited with code ${found.exitCode}" }.take(600)
        } else null
        updateState {
            it.copy(
                adbInstalled = works,
                adbBroken = broken,
                adbVersion = output.lineSequence().firstOrNull()?.takeIf { works }
            )
        }
        if (!works) {
            updateState { it.copy(devices = emptyList()) }
            return
        }
        shell("adb start-server >/dev/null 2>&1; true", 20)
        val devs = listDevices()
        updateState { it.copy(devices = devs) }
    }

    private suspend fun listDevices(): List<Device> =
        adb("devices").output.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("List of devices") && !it.startsWith("*") }
            .mapNotNull { line -> line.split(Regex("\\s+")).takeIf { it.size >= 2 }?.let { Device(it[0], it[1]) } }
            .toList()

    fun installAdb() {
        if (!::appContext.isInitialized || installJob?.isActive == true) return
        installJob = scope.launch {
            updateState { it.copy(installing = true, installLog = emptyList(), installError = null) }
            chroot?.let { install ->
                appendInstallLog("Installing adb and fastboot in the Ubuntu chroot...")
                val keep = "-o Dpkg::Options::=--force-confdef -o Dpkg::Options::=--force-confold"
                val command = "export DEBIAN_FRONTEND=noninteractive; dpkg --configure -a >/dev/null 2>&1; " +
                    "apt-get update -q && apt-get install -y -q --no-install-recommends $keep adb fastboot"
                appendInstallLog("$ apt-get install adb fastboot")
                val r = ChrootSetup.asRoot(appContext, install, "( $command ) 2>&1", timeoutMs = 900_000L) { line ->
                    if (line.isNotBlank()) appendInstallLog(line)
                }
                refreshNow()
                val ok = _state.value.adbInstalled == true
                updateState {
                    it.copy(
                        installing = false,
                        installError = if (ok) null else "Install failed (exit ${r.exitCode}). Check the log above."
                    )
                }
                if (ok) appendInstallLog("✓ ${_state.value.adbVersion ?: "adb installed"}")
                return@launch
            }

            val keepConfigs = "-o Dpkg::Options::=--force-confdef -o Dpkg::Options::=--force-confold"
            val pkg = "android-tools"
            val command = "apt-get update && apt-get install -y $keepConfigs $pkg && " +
                "apt-get install -y $keepConfigs \$(apt-cache depends $pkg | awk '/Depends:/ && \$2 !~ /^</ {print \$2}')"
            appendInstallLog("$ $command")
            val result = shell(command, 900) { line -> if (line.isNotBlank()) appendInstallLog(line) }
            refreshNow()
            val ok = _state.value.adbInstalled == true
            updateState {
                it.copy(
                    installing = false,
                    installError = if (ok) null else "Install failed (exit ${result.exitCode}). Check the log above."
                )
            }
            if (ok) appendInstallLog("✓ ${_state.value.adbVersion ?: "adb installed"}")
        }
    }

    private fun appendInstallLog(line: String) =
        updateState { it.copy(installLog = (it.installLog + line).takeLast(400)) }

    fun connect(port: Int?) {
        if (!::appContext.isInitialized || _state.value.busy != null) return
        connectJob = scope.launch { connectNow(port, quiet = false) }
    }

    fun cancelConnect() {
        connectJob?.cancel()
        autoConnectJob?.cancel()
        updateState { it.copy(busy = null) }
        report("Cancelled")
    }

    fun disconnectAll() = scope.launch {
        if (!::appContext.isInitialized) return@launch
        adb("disconnect", 10)
        val devs = listDevices()
        updateState { it.copy(devices = devs) }
        report("Disconnected")
    }

    suspend fun connectToPort(port: Int): Boolean = withContext(Dispatchers.IO) {
        if (!::appContext.isInitialized) return@withContext false
        connectNow(port, quiet = false)
    }

    private suspend fun connectNow(port: Int?, quiet: Boolean): Boolean {
        val host = _state.value.host
        try {
            val target = port ?: run {
                updateState { it.copy(busy = "Looking for the Wireless debugging port...") }
                withTimeoutOrNull(25_000) { localServicePorts(CONNECT_SERVICE).first() }
            }
            if (target == null) {
                if (!quiet) report("Couldn't find the Wireless debugging port. Is Wireless debugging on?", true)
                return false
            }
            discoveredConnectPort = target
            updateState { it.copy(busy = "Connecting to $host:$target...") }
            listDevices().filter { it.state == "offline" }.forEach { adb("disconnect ${it.serial}", 10) }
            val out = adb("connect $host:$target").output.trim()
            val ok = (out.contains("connected", ignoreCase = true) || out.contains("already connected", ignoreCase = true)) &&
                !out.contains("failed", ignoreCase = true) &&
                !out.contains("cannot", ignoreCase = true)
            if (ok) report("Connected to $host:$target")
            else if (!quiet) report(out.ifBlank { "adb connect failed" }, true)
            val devs = listDevices()
            updateState { it.copy(devices = devs) }
            return ok
        } finally {
            updateState { it.copy(busy = null) }
        }
    }

    fun disconnect(serial: String) = scope.launch {
        if (!::appContext.isInitialized) return@launch
        adb("disconnect $serial", 10)
        val devs = listDevices()
        updateState { it.copy(devices = devs) }
        report("Disconnected $serial")
    }

    // ---------------- DeviceAccess integration ----------------

    suspend fun ensureConnected(): Device? {
        if (!::appContext.isInitialized) return null
        if (prefs.getBoolean(WIRELESS_BY_AGENTRA, false)) scheduleWirelessOff()
        refreshNow()
        _state.value.connectedDevice?.let { return it }
        if (_state.value.adbInstalled != true || !_state.value.pairedOnce) return null
        if (!isWirelessDebuggingOn(appContext)) {
            if (!maybeTurnOnWireless()) return null
            scheduleWirelessOff()
            withTimeoutOrNull(8_000) { while (!isWirelessDebuggingOn(appContext)) delay(250) } ?: return null
            delay(1500)
        }
        connectNow(null, quiet = true)
        return _state.value.connectedDevice
    }

    suspend fun runAdb(device: Device, args: String, seconds: Int = 30): CommandExecutionResult =
        adb("-s ${device.serial} $args", seconds)

    suspend fun deviceShell(device: Device, command: String, seconds: Int = 30): CommandExecutionResult =
        adb("-s ${device.serial} shell ${shellQuote(command)}", seconds)

    fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private fun maybeAutoConnect() {
        val s = _state.value
        if (!s.autoReconnect || !s.pairedOnce || autoConnectJob?.isActive == true || pairingJob?.isActive == true) return
        autoConnectJob = scope.launch {
            delay(1500)
            refreshNow()
            if (_state.value.adbInstalled != true || _state.value.connectedDevice != null) return@launch
            Log.d(TAG, "Wireless debugging is on, reconnecting")
            connectNow(null, quiet = true)
        }
    }

    // ---------------- pairing ----------------

    fun startPairing(context: Context) = startPairingDiscovery(context)

    fun startPairingDiscovery(context: Context) {
        init(context)
        if (pairingJob?.isActive == true) return
        updateState { it.copy(pairing = Pairing.Searching, message = null) }
        pairingServiceRunning = true
        AdbPairingService.start(context)
        pairingJob = scope.launch {
            launch {
                delay(10 * 60_000L)
                if (_state.value.pairing !is Pairing.InProgress) stopPairing(context)
            }
            launch {
                runCatching {
                    localServicePorts(CONNECT_SERVICE).collect { discoveredConnectPort = it }
                }
            }
            runCatching {
                localServicePorts(PAIRING_SERVICE).collect { port ->
                    if (_state.value.pairing !is Pairing.InProgress) {
                        updateState { it.copy(pairing = Pairing.Ready(port)) }
                        AdbPairingService.updateNotification(
                            context,
                            title = "Pairing Service Found (127.0.0.1:$port)",
                            text = "Enter the 6-digit Wireless Debugging pairing code below.",
                            showInput = true
                        )
                    }
                }
            }.onFailure {
                if (it !is CancellationException) {
                    val msg = it.message ?: "mDNS discovery failed"
                    updateState { s -> s.copy(pairing = Pairing.Failed(msg, null), message = msg, isError = true) }
                }
            }
        }
    }

    fun stopPairing() {
        stopPairing(if (::appContext.isInitialized) appContext else null)
    }

    fun stopPairing(context: Context? = null) {
        pairingServiceRunning = false
        pairingJob?.cancel()
        pairingJob = null
        updateState { if (it.pairing is Pairing.Paired) it else it.copy(pairing = Pairing.Idle) }
        val ctx = context ?: if (::appContext.isInitialized) appContext else null
        ctx?.let { AdbPairingService.stop(it) }
    }

    fun submitPairingCode(input: String) {
        if (::appContext.isInitialized) submitPairingCode(appContext, input)
    }

    fun submitPairingCode(context: Context, input: String) {
        val numbers = Regex("\\d+").findAll(input).map { it.value }.toList()
        val current = _state.value.pairing
        val knownPort = (current as? Pairing.Ready)?.port ?: (current as? Pairing.Failed)?.port
        val (port, code) = when {
            numbers.size >= 2 -> numbers[0].toIntOrNull() to numbers[1]
            numbers.size == 1 -> knownPort to numbers[0]
            else -> knownPort to ""
        }
        if (code.length != 6) {
            val msg = "The pairing code has 6 digits."
            updateState { it.copy(pairing = Pairing.Failed(msg, knownPort), message = msg, isError = true) }
            AdbPairingService.updateNotification(context, "Invalid Pairing Code", msg, showInput = true)
            return
        }
        if (port == null) {
            val msg = "Pairing port not found yet. Open Wireless debugging -> Pair device with pairing code, or enter 'port code'."
            updateState { it.copy(pairing = Pairing.Failed(msg, null), message = msg, isError = true) }
            AdbPairingService.updateNotification(context, "Pairing Port Not Found", msg, showInput = true)
            return
        }
        pair(context, port, code)
    }

    fun pairManually(context: Context, port: Int, code: String) {
        init(context)
        if (_state.value.pairing is Pairing.InProgress) return
        pair(context, port, code.trim())
    }

    private fun pair(context: Context, port: Int, code: String) = scope.launch {
        updateState { it.copy(pairing = Pairing.InProgress(port)) }
        val host = _state.value.host
        val out = adb("pair $host:$port $code", 25).output.trim()
        if (!out.contains("Successfully paired", ignoreCase = true)) {
            if (out.contains("unknown command", ignoreCase = true)) {
                val msg = "This adb is too old to pair over Wi-Fi."
                updateState { it.copy(pairing = Pairing.Failed(msg, port), message = msg, isError = true) }
                return@launch
            }
            val reason = out.lineSequence().lastOrNull { it.isNotBlank() }?.removePrefix("error: ") ?: "No response from adb"
            val msg = "$reason — check the code and try again."
            updateState { it.copy(pairing = Pairing.Failed(msg, port), message = msg, isError = true) }
            AdbPairingService.updateNotification(context, "Pairing Failed — Try Again", msg, showInput = true)
            return@launch
        }
        prefs.edit().putBoolean("paired_once", true).apply()
        updateState { it.copy(pairedOnce = true, pairing = Pairing.Paired) }
        pairingJob?.cancel()
        pairingJob = null
        val connected = connectNow(discoveredConnectPort, quiet = true)
        val device = _state.value.connectedDevice?.serial
        AdbPairingService.updateNotification(
            context,
            title = if (connected) "ADB Connected ($device)" else "Wireless ADB Paired",
            text = if (connected) "Connected to $device." else "Paired! Turn on Wireless debugging to connect.",
            showInput = false
        )
        if (!connected) report("Paired, but couldn't find the Wireless debugging connect port yet.", true)
        delay(2000)
        if (pairingServiceRunning) stopPairing(context)
    }

    // ---------------- mDNS ----------------

    private fun localServicePorts(type: String): Flow<Int> = callbackFlow {
        val nsd = appContext.getSystemService(android.net.nsd.NsdManager::class.java)
        if (nsd == null) {
            close(IllegalStateException("NsdManager unavailable"))
            return@callbackFlow
        }
        val resolving = Mutex()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                launch {
                    val resolved = resolving.withLock { resolve(nsd, info) } ?: return@launch
                    @Suppress("DEPRECATION")
                    if (isLocalAddress(resolved.host)) trySend(resolved.port)
                }
            }
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                close(IllegalStateException("mDNS discovery failed ($errorCode)"))
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
        nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
        awaitClose { runCatching { nsd.stopServiceDiscovery(listener) } }
    }

    @Suppress("DEPRECATION")
    private suspend fun resolve(nsd: NsdManager, info: NsdServiceInfo): NsdServiceInfo? = withTimeoutOrNull(5_000) {
        suspendCancellableCoroutine { cont ->
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    if (cont.isActive) cont.resume(null)
                }
                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    if (cont.isActive) cont.resume(serviceInfo)
                }
            })
        }
    }

    private fun isLocalAddress(address: InetAddress?): Boolean =
        address != null && (address.isLoopbackAddress || runCatching { NetworkInterface.getByInetAddress(address) != null }.getOrDefault(false))

    // ---------------- God-mode Accessibility Unblocker (via DeviceAccess) ----------------

    /**
     * Automatically unblocks and enables unified JarvisAccessibilityService + WRITE_SECURE_SETTINGS + Termux RUN_COMMAND
     * via whichever [DeviceAccess] mode is active (ADB, Shizuku, or Root).
     */
    suspend fun unblockAndEnableAccessibility(context: Context): Result<String> = withContext(Dispatchers.IO) {
        init(context)
        val pkg = context.packageName
        val primaryService = "$pkg/com.jarvisai.assistant.service.JarvisAccessibilityService"

        try {
            val mode = DeviceAccess.mode.value
            val currentServices = DeviceAccess.shell(
                "settings get secure enabled_accessibility_services",
                seconds = 20,
                mode = mode
            )
            if (currentServices.exitCode != 0 && mode != DeviceAccess.Mode.ADB) {
                return@withContext Result.failure(IllegalStateException(currentServices.output.ifBlank { "Device shell unavailable" }))
            }

            val list = currentServices.output.trim()
                .split(':')
                .filter { it.isNotBlank() && it != "null" && !it.endsWith("AutomationAccessibilityService", ignoreCase = true) }
                .toMutableList()

            if (list.none { it.equals(primaryService, ignoreCase = true) }) {
                list.add(primaryService)
            }

            val updated = list.joinToString(":")
            DeviceAccess.shell("settings put secure enabled_accessibility_services \"$updated\"", 15, mode)
            DeviceAccess.shell("settings put secure accessibility_enabled 1", 15, mode)
            DeviceAccess.shell("appops set $pkg ACCESS_RESTRICTED_SETTINGS allow", 15, mode)
            DeviceAccess.shell("pm grant $pkg $WRITE_SECURE_SETTINGS", 15, mode)
            DeviceAccess.shell("pm grant $pkg com.termux.permission.RUN_COMMAND", 15, mode)
            if (::appContext.isInitialized) {
                updateState { it.copy(secureSettings = hasSecureSettings()) }
            }

            Result.success("Accessibility Services, Restricted Settings & Termux RUN_COMMAND unlocked via ${mode.label}!")
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
