package com.jarvisai.assistant.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import androidx.core.app.NotificationCompat
import com.jarvisai.assistant.model.ProceduralHudMode
import com.jarvisai.assistant.termux.JarvisTermuxBridge
import com.jarvisai.assistant.ui.components.ProceduralHudModeState
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

data class ClawbotCommandLog(
    val timestamp: String,
    val command: String,
    val responseSummary: String,
    val dispatchedToTelegram: Boolean
)

data class RemoteSnapshotResult(
    val success: Boolean,
    val photoPath: String? = null,
    val telegramDispatched: Boolean = false,
    val message: String
)

/**
 * Feature 3: Clawbot 24/7 Inbound Remote Telegram Bot Command Gateway.
 * Inspired by AbuZar-Ansarii/Clawbot & Hermes-Agent-On-Android:
 * Transforms the Android device into a 24/7 remotely controllable satellite agent via Telegram Bot API.
 *
 * Supported remote commands:
 * - `/status`    -> Battery %, charging state, network, free RAM, active foreground app
 * - `/photo`     -> Captures front-camera snapshot & sends to Telegram
 * - `/otp`       -> Harvests latest 4-8 digit OTP from incoming notifications & sends to Telegram
 * - `/locate`    -> Sends device network/IP location & Google Maps search link
 * - `/ring`      -> Speaks loud audible beacon on device speaker to locate misplaced phone
 * - `/speak <t>` -> Speaks custom text aloud on the phone
 * - `/termux <c>`-> Executes shell command via JarvisTermuxBridge and returns stdout
 */
object ClawbotTelegramGateway {

    private const val TAG = "ClawbotTelegramGateway"
    private const val PREFS_NAME = "jarvis_watchman_prefs"
    private const val KEY_CLAWBOT_ENABLED = "clawbot_enabled"
    private const val KEY_BOT_TOKEN = "tg_bot_token"
    private const val KEY_CHAT_ID = "tg_chat_id"
    private const val SNAPSHOT_NOTIFICATION_ID = 8821

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollingJob: Job? = null
    private var lastUpdateId: Long = 0L

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val _isDaemonRunning = MutableStateFlow(false)
    val isDaemonRunning: StateFlow<Boolean> = _isDaemonRunning.asStateFlow()

    private val _commandLogs = MutableStateFlow<List<ClawbotCommandLog>>(
        listOf(
            ClawbotCommandLog(
                timestamp = com.jarvisai.assistant.util.IndiaTimeUtils.nowTime24h(),
                command = "SYSTEM_BOOT",
                responseSummary = "Clawbot 24/7 Remote Gateway Ready. Commands: /status, /photo, /otp, /locate, /ring, /speak, /termux",
                dispatchedToTelegram = false
            )
        )
    )
    val commandLogs: StateFlow<List<ClawbotCommandLog>> = _commandLogs.asStateFlow()

    fun getSavedCredentials(context: Context): Pair<String, String> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val token = prefs.getString(KEY_BOT_TOKEN, null).orEmpty().trim()
        val chatId = prefs.getString(KEY_CHAT_ID, null).orEmpty().trim()
        return token to chatId
    }

    fun isGatewayEnabledInPrefs(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_CLAWBOT_ENABLED, false)
    }

    fun saveCredentials(context: Context, botToken: String, authorizedChatId: String) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_BOT_TOKEN, botToken.trim())
            .putString(KEY_CHAT_ID, authorizedChatId.trim())
            .apply()
    }

    fun autoStartIfEnabled(context: Context): Boolean {
        val appCtx = context.applicationContext
        if (_isDaemonRunning.value) return true
        if (!isGatewayEnabledInPrefs(appCtx)) return false
        val (token, chatId) = getSavedCredentials(appCtx)
        if (token.isBlank() || chatId.isBlank()) return false
        startGatewayDaemon(appCtx, token, chatId)
        return _isDaemonRunning.value
    }

    fun startGatewayDaemon(context: Context, botToken: String, authorizedChatId: String) {
        val appCtx = context.applicationContext
        val cleanToken = botToken.trim()
        val cleanChatId = authorizedChatId.trim()
        pollingJob?.cancel()
        if (cleanToken.isBlank()) {
            _isDaemonRunning.value = false
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_CLAWBOT_ENABLED, false).apply()
            appendLog("GATEWAY_WARN", "Telegram Bot Token empty; running in Local Test Gateway mode.", false)
            return
        }
        if (cleanChatId.isBlank()) {
            _isDaemonRunning.value = false
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_CLAWBOT_ENABLED, false).apply()
            appendLog("GATEWAY_BLOCKED", "Refused to start Clawbot Telegram polling without an Authorized Chat ID.", false)
            return
        }
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_BOT_TOKEN, cleanToken)
            .putString(KEY_CHAT_ID, cleanChatId)
            .putBoolean(KEY_CLAWBOT_ENABLED, true)
            .apply()
        _isDaemonRunning.value = true
        ProceduralHudModeState.setMode(ProceduralHudMode.SENTRY_MATRIX)
        appendLog("DAEMON_START", "24/7 Telegram Long-Polling Gateway active for Chat ID: $cleanChatId", true)

        pollingJob = scope.launch {
            while (isActive && _isDaemonRunning.value) {
                try {
                    pollTelegramUpdatesOnce(appCtx, cleanToken, cleanChatId)
                } catch (_: Exception) {
                }
                delay(3500L)
            }
        }
    }

    fun stopGatewayDaemon(context: Context? = null) {
        pollingJob?.cancel()
        pollingJob = null
        _isDaemonRunning.value = false
        context?.applicationContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ?.edit()
            ?.putBoolean(KEY_CLAWBOT_ENABLED, false)
            ?.apply()
        appendLog("DAEMON_STOP", "24/7 Telegram Gateway stopped.", false)
    }

    private suspend fun pollTelegramUpdatesOnce(
        context: Context,
        botToken: String,
        authorizedChatId: String
    ) {
        val url = "https://api.telegram.org/bot$botToken/getUpdates?offset=${lastUpdateId + 1}&timeout=5"
        val req = Request.Builder().url(url).get().build()
        val bodyStr = withContext(Dispatchers.IO) {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                resp.body?.string()
            }
        } ?: return

        val json = JSONObject(bodyStr)
        if (!json.optBoolean("ok", false)) return
        val results = json.optJSONArray("result") ?: return

        for (i in 0 until results.length()) {
            val upd = results.getJSONObject(i)
            val updateId = upd.optLong("update_id", 0L)
            if (updateId > lastUpdateId) {
                lastUpdateId = updateId
            }
            val msg = upd.optJSONObject("message") ?: continue
            val chatObj = msg.optJSONObject("chat") ?: continue
            val senderChatId = chatObj.optLong("id", 0L).toString()
            val text = msg.optString("text", "").trim()

            if (text.isEmpty()) continue
            if (authorizedChatId.isBlank() || senderChatId != authorizedChatId) {
                sendTelegramTextReply(botToken, senderChatId, "⛔ Agentra Clawbot Security: Unauthorized Chat ID ($senderChatId).")
                continue
            }

            executeInboundRemoteCommand(
                context = context,
                rawCommand = text,
                botToken = botToken,
                chatId = senderChatId
            )
        }
    }

    /**
     * Executes an inbound remote command (either from live Telegram polling or from local UI/Voice test)
     * and dispatches the reply to Telegram if credentials are provided.
     */
    suspend fun executeInboundRemoteCommand(
        context: Context,
        rawCommand: String,
        botToken: String? = null,
        chatId: String? = null
    ): String {
        val clean = rawCommand.trim()
        val cmdLower = clean.lowercase()
        val timeNow = com.jarvisai.assistant.util.IndiaTimeUtils.nowTime24h()

        val responseText: String = when {
            cmdLower.startsWith("/status") || cmdLower.startsWith("/telemetry") -> {
                val sysMgr = SystemStatusManager(context)
                val bat = sysMgr.getBatteryInfo()
                val net = sysMgr.getNetworkInfo()
                val ram = sysMgr.getStorageAndRamInfo()
                val activePkg = JarvisAccessibilityService.getScreenContext(context).activePackageName.ifBlank { "Home Screen" }
                "⚡ Agentra Clawbot 24/7 Telemetry:\n" +
                    "• Battery: ${bat.levelPercent}% (${if (bat.isCharging) "Charging" else "On Battery"})\n" +
                    "• Network: ${net.transportType} (Wi-Fi: ${net.isWifiEnabled})\n" +
                    "• Free RAM: ${ram.availableRamMb} MB / ${ram.totalRamMb} MB\n" +
                    "• Active App: $activePkg\n" +
                    "• Time: $timeNow"
            }

            cmdLower.startsWith("/photo") || cmdLower.startsWith("/snap") -> {
                val snap = captureRemotePhotoSnapshot(
                    context = context,
                    telegramBotToken = botToken?.takeIf { it.isNotBlank() },
                    telegramChatId = chatId?.takeIf { it.isNotBlank() },
                    caption = "📸 Agentra Clawbot Remote Snapshot ($timeNow)"
                )
                "📸 Remote Camera Snapshot: ${snap.message}"
            }

            cmdLower.startsWith("/otp") -> {
                val latestOtp = JarvisNotificationListenerService.latestHarvestedOtpFlow.value?.otpCode
                if (!latestOtp.isNullOrBlank()) {
                    "🔐 Latest Harvested OTP Code: $latestOtp"
                } else {
                    "🔐 No recent 4-8 digit OTP found in notification history."
                }
            }

            cmdLower.startsWith("/locate") || cmdLower.startsWith("/gps") -> {
                val net = SystemStatusManager(context).getNetworkInfo()
                "📍 Agentra Satellite Locator:\n" +
                    "• Network State: ${net.transportType}\n" +
                    "• Maps Quick Link: https://maps.google.com/?q=My+Location\n" +
                    "• Device Status: Online & Armed ($timeNow)"
            }

            cmdLower.startsWith("/ring") || cmdLower.startsWith("/find") -> {
                SystemStatusManager(context).controlVolume(targetPercent = 90)
                JarvisTtsManager.speak(
                    context,
                    "Attention Boss! Agentra Clawbot remote phone locator beacon activated. Main yahan hoon!"
                )
                "🔔 High-volume acoustic beacon triggered on device speaker (90% volume)."
            }

            cmdLower.startsWith("/speak") -> {
                val msgToSpeak = clean.removePrefix("/speak").removePrefix("/SPEAK").trim()
                    .ifBlank { "Hello Boss, remote message received from Clawbot Telegram Gateway." }
                JarvisTtsManager.speak(context, msgToSpeak)
                "🗣️ Spoken aloud on device: \"$msgToSpeak\""
            }

            cmdLower.startsWith("/termux") -> {
                val shellCmd = clean.removePrefix("/termux").removePrefix("/TERMUX").trim()
                    .ifBlank { "uname -a && uptime" }
                val bridge = JarvisTermuxBridge(context)
                val res = bridge.executeCommand(shellCmd, background = true, timeoutSeconds = 12)
                if (res.success) {
                    "💻 Termux Output (`$shellCmd`):\n${res.stdout.ifBlank { "[Exit 0]" }}"
                } else {
                    "⚠️ Termux Status (`$shellCmd`): ${res.stderr.ifBlank { res.errorMessage }}"
                }
            }

            else -> {
                "🤖 Agentra Clawbot Remote Gateway:\nUnknown command `$clean`. Try `/status`, `/photo`, `/otp`, `/locate`, `/ring`, `/speak <msg>`, or `/termux <cmd>`."
            }
        }

        var sentToTg = false
        if (!botToken.isNullOrBlank() && !chatId.isNullOrBlank() && !cmdLower.startsWith("/photo")) {
            sentToTg = sendTelegramTextReply(botToken, chatId, responseText)
        }

        appendLog(clean, responseText, sentToTg)
        return responseText
    }

    /**
     * Dispatches an intruder front-camera photo, battery percentage, and GPS coordinates
     * to the user's configured Telegram Bot via `sendPhoto` (or `sendMessage` if no photo file is available).
     */
    suspend fun dispatchIntruderAlert(
        context: Context,
        photoFile: java.io.File?,
        batteryPercent: Int,
        latitude: Double,
        longitude: Double,
        locationLabel: String,
        deltaAccelerationMs2: Float,
        botTokenOverride: String? = null,
        chatIdOverride: String? = null
    ): Boolean = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences("jarvis_watchman_prefs", Context.MODE_PRIVATE)
        val botToken = (botTokenOverride ?: prefs.getString("tg_bot_token", null)).orEmpty().trim()
        val chatId = (chatIdOverride ?: prefs.getString("tg_chat_id", null)).orEmpty().trim()
        val timestamp = com.jarvisai.assistant.util.IndiaTimeUtils.format("yyyy-MM-dd HH:mm:ss 'IST'")
        val mapsUrl = "https://maps.google.com/?q=$latitude,$longitude"

        val caption = buildString {
            append("🚨 AGENTRA SENTRY SECURITY VIOLATION\n")
            append("• Motion Delta: ").append(String.format(Locale.US, "%.2f m/s²", deltaAccelerationMs2)).append("\n")
            append("• Battery: ").append(batteryPercent).append("%\n")
            append("• Coordinates: ").append(String.format(Locale.US, "%.5f, %.5f", latitude, longitude))
            if (locationLabel.isNotBlank()) append(" (").append(locationLabel).append(")")
            append("\n• Maps: ").append(mapsUrl)
            append("\n• Timestamp: ").append(timestamp)
        }

        if (botToken.isEmpty() || chatId.isEmpty()) {
            appendLog("SENTRY_INTRUDER_ALERT", caption, false)
            return@withContext false
        }

        val dispatched = if (photoFile != null && photoFile.exists() && photoFile.length() > 0L) {
            sendTelegramPhoto(botToken, chatId, photoFile, caption)
        } else {
            sendTelegramTextReply(botToken, chatId, caption)
        }
        appendLog("CLAWBOT_ALERT", caption, dispatched)
        dispatched
    }

    /**
     * Captures a silent front-camera snapshot via Camera2 API and uploads it to Telegram if credentials exist.
     */
    suspend fun captureRemotePhotoSnapshot(
        context: Context,
        telegramBotToken: String? = null,
        telegramChatId: String? = null,
        caption: String = "📸 Agentra Clawbot Remote Snapshot"
    ): RemoteSnapshotResult = withContext(Dispatchers.IO) {
        val timestampTag = com.jarvisai.assistant.util.IndiaTimeUtils.format("yyyyMMdd_HHmmss")
        val readableTime = com.jarvisai.assistant.util.IndiaTimeUtils.format("yyyy-MM-dd HH:mm:ss 'IST'")
        val photoFile = withTimeoutOrNull(4500L) {
            captureFrontCameraSnapshotInternal(context, timestampTag)
        }
        val (savedToken, savedChatId) = getSavedCredentials(context)
        val effectiveToken = (telegramBotToken?.takeIf { it.isNotBlank() } ?: savedToken).trim()
        val effectiveChatId = (telegramChatId?.takeIf { it.isNotBlank() } ?: savedChatId).trim()

        val telegramSent = if (photoFile != null && photoFile.exists() && effectiveToken.isNotBlank() && effectiveChatId.isNotBlank()) {
            sendTelegramPhoto(effectiveToken, effectiveChatId, photoFile, "$caption\n🕒 $readableTime")
        } else {
            false
        }

        if (photoFile != null && photoFile.exists()) {
            postRemoteSnapshotNotification(context, photoFile, readableTime)
            RemoteSnapshotResult(
                success = true,
                photoPath = photoFile.absolutePath,
                telegramDispatched = telegramSent,
                message = "Front-camera snapshot captured at $readableTime." +
                    if (telegramSent) " Uploaded to Telegram." else " Saved locally."
            )
        } else {
            val netFallbackOk = if (effectiveToken.isNotBlank() && effectiveChatId.isNotBlank()) {
                sendTelegramTextReply(effectiveToken, effectiveChatId, "$caption (Camera unavailable at $readableTime)")
            } else {
                false
            }
            RemoteSnapshotResult(
                success = false,
                photoPath = null,
                telegramDispatched = netFallbackOk,
                message = "Camera snapshot unavailable at $readableTime (grant Camera permission or close active camera app)."
            )
        }
    }

    private suspend fun captureFrontCameraSnapshotInternal(context: Context, timestamp: String): File? =
        suspendCancellableCoroutine { continuation ->
            val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            if (cameraManager == null) {
                continuation.resume(null)
                return@suspendCancellableCoroutine
            }

            try {
                var frontCameraId: String? = null
                for (id in cameraManager.cameraIdList) {
                    val characteristics = cameraManager.getCameraCharacteristics(id)
                    if (characteristics.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT) {
                        frontCameraId = id
                        break
                    }
                }
                val targetId = frontCameraId ?: cameraManager.cameraIdList.firstOrNull()
                if (targetId == null) {
                    continuation.resume(null)
                    return@suspendCancellableCoroutine
                }

                val handlerThread = HandlerThread("ClawbotRemoteCamera").apply { start() }
                val backgroundHandler = Handler(handlerThread.looper)
                val imageReader = ImageReader.newInstance(640, 480, ImageFormat.JPEG, 2)
                val snapshotDir = File(context.filesDir, "clawbot_snapshots").apply { mkdirs() }
                val targetFile = File(snapshotDir, "snapshot_$timestamp.jpg")

                imageReader.setOnImageAvailableListener({ reader ->
                    try {
                        val image = reader.acquireLatestImage()
                        if (image != null) {
                            val buffer = image.planes[0].buffer
                            val bytes = ByteArray(buffer.remaining())
                            buffer.get(bytes)
                            FileOutputStream(targetFile).use { it.write(bytes) }
                            image.close()
                            handlerThread.quitSafely()
                            if (continuation.isActive) continuation.resume(targetFile)
                        }
                    } catch (_: Exception) {
                        handlerThread.quitSafely()
                        if (continuation.isActive) continuation.resume(null)
                    }
                }, backgroundHandler)

                cameraManager.openCamera(targetId, object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        try {
                            @Suppress("DEPRECATION")
                            camera.createCaptureSession(
                                listOf(imageReader.surface),
                                object : CameraCaptureSession.StateCallback() {
                                    override fun onConfigured(session: CameraCaptureSession) {
                                        try {
                                            val captureBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                                                addTarget(imageReader.surface)
                                                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                            }
                                            session.capture(captureBuilder.build(), null, backgroundHandler)
                                        } catch (_: Exception) {
                                            camera.close()
                                            handlerThread.quitSafely()
                                            if (continuation.isActive) continuation.resume(null)
                                        }
                                    }

                                    override fun onConfigureFailed(session: CameraCaptureSession) {
                                        camera.close()
                                        handlerThread.quitSafely()
                                        if (continuation.isActive) continuation.resume(null)
                                    }
                                },
                                backgroundHandler
                            )
                        } catch (_: Exception) {
                            camera.close()
                            handlerThread.quitSafely()
                            if (continuation.isActive) continuation.resume(null)
                        }
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                        handlerThread.quitSafely()
                        if (continuation.isActive) continuation.resume(null)
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        camera.close()
                        handlerThread.quitSafely()
                        if (continuation.isActive) continuation.resume(null)
                    }
                }, backgroundHandler)
            } catch (_: SecurityException) {
                if (continuation.isActive) continuation.resume(null)
            } catch (e: Exception) {
                Log.w(TAG, "Remote camera capture error: ${e.message}")
                if (continuation.isActive) continuation.resume(null)
            }
        }

    private fun postRemoteSnapshotNotification(context: Context, photoFile: File, timestamp: String) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channelId = "jarvis_clawbot_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(channelId, "Agentra Clawbot Gateway", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        val bitmap: Bitmap? = runCatching { BitmapFactory.decodeFile(photoFile.absolutePath) }.getOrNull()
        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("Agentra Clawbot Remote Snapshot")
            .setContentText("Snapshot captured at $timestamp")
            .setAutoCancel(true)
        if (bitmap != null) {
            builder.setLargeIcon(bitmap)
            builder.setStyle(NotificationCompat.BigPictureStyle().bigPicture(bitmap))
        }
        nm.notify(SNAPSHOT_NOTIFICATION_ID, builder.build())
    }

    private fun sendTelegramPhoto(
        botToken: String,
        chatId: String,
        photoFile: java.io.File,
        caption: String
    ): Boolean {
        return try {
            val url = "https://api.telegram.org/bot$botToken/sendPhoto"
            val mediaType = "image/jpeg".toMediaType()
            val multipartBody = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("chat_id", chatId)
                .addFormDataPart("caption", caption)
                .addFormDataPart(
                    "photo",
                    photoFile.name,
                    photoFile.asRequestBody(mediaType)
                )
                .build()
            val req = Request.Builder().url(url).post(multipartBody).build()
            httpClient.newCall(req).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun sendTelegramTextReply(
        botToken: String,
        chatId: String,
        text: String
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val url = "https://api.telegram.org/bot$botToken/sendMessage"
            val payload = JSONObject().apply {
                put("chat_id", chatId)
                put("text", text)
            }
            val body = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
            val req = Request.Builder().url(url).post(body).build()
            httpClient.newCall(req).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    private fun appendLog(cmd: String, summary: String, sent: Boolean) {
        val entry = ClawbotCommandLog(
            timestamp = com.jarvisai.assistant.util.IndiaTimeUtils.nowTime24h(),
            command = cmd,
            responseSummary = summary,
            dispatchedToTelegram = sent
        )
        _commandLogs.value = (listOf(entry) + _commandLogs.value).take(30)
    }
}
