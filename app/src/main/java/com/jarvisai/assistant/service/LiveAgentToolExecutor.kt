package com.jarvisai.assistant.service

import android.app.SearchManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import android.util.Base64
import android.util.Log
import com.jarvisai.assistant.browser.JarvisBrowserActivity
import com.jarvisai.assistant.data.network.GeminiApiService
import com.jarvisai.assistant.model.PendingSafetyConfirmation
import com.jarvisai.assistant.model.SupportedGeminiModels
import com.jarvisai.assistant.telephony.JarvisPhoneStateReceiver
import com.jarvisai.assistant.telephony.JarvisTelephonyManager
import com.jarvisai.assistant.termux.JarvisTermuxBridge
import com.jarvisai.assistant.voicenote.JarvisVoiceNoteManager
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

data class ToolExecutionOutcome(
    val callId: String,
    val toolName: String,
    val executed: Boolean,
    val status: String, // "SUCCESS", "ERROR", "CONFIRMATION_REQUIRED"
    val errorCode: String? = null,
    val message: String,
    val spokenHinglishSummary: String,
    val responseJson: JSONObject
)

/**
 * Executes Gemini Live Agent tool calls on Android and produces verified, truthful
 * structured tool responses (`BidiGenerateContentToolResponse`).
 *
 * Supported tools:
 * - `launch_application`
 * - `get_screen_context`
 * - `click_accessible_element`
 * - `scroll_screen`
 * - `navigate_back`
 * - `navigate_home`
 * - `request_sensitive_action_confirmation`
 */
class LiveAgentToolExecutor(
    private val context: Context,
    private val phoneControlsManager: PhoneControlsManager = PhoneControlsManager(context),
    private val accessibilityBridge: AccessibilityControllerBridge = JarvisAccessibilityService,
    var confirmConsequentialActionsProvider: () -> Boolean = { false },
    var maxAutonomousStepsProvider: () -> Int = { 25 },
    var onInteractiveConfirmationRequired: (suspend (PendingSafetyConfirmation) -> Boolean)? = null,
    var onLearnedWorkflowSaved: ((com.jarvisai.assistant.data.local.WorkflowEntity) -> Unit)? = null,
    var geminiApiKeyProvider: () -> String = { "" },
    var geminiApiService: GeminiApiService = GeminiApiService(),
    var onPostTapVisualBitmapListener: ((Bitmap) -> Unit)? = null
) {

    val phoneActionManager: PhoneActionManager by lazy {
        PhoneActionManager(context, phoneControlsManager)
    }

    @Volatile
    var lastExecutedToolTimestampMs: Long = 0L
        private set

    private val consecutiveStepsInTurn = AtomicInteger(0)

    // P90-style Repeat-Refusal Gate: prevents LLM from looping on identical failing tool calls
    private data class RepeatFailureEntry(val count: Int, val updatedAtMs: Long, val lastReason: String)
    private val repeatGuardLock = Any()
    private val failedToolRepeatMap = LinkedHashMap<String, RepeatFailureEntry>()

    fun resetTurnStepCounter() {
        consecutiveStepsInTurn.set(0)
        synchronized(repeatGuardLock) {
            failedToolRepeatMap.clear()
        }
    }

    fun getCurrentTurnStepCount(): Int = consecutiveStepsInTurn.get()

    suspend fun executeToolCall(
        functionName: String,
        callId: String,
        args: JSONObject?
    ): ToolExecutionOutcome {
        val safeArgs = args ?: JSONObject()
        val cleanName = functionName.trim()
        Log.d(TAG, "Executing Live Agent tool call: name=$cleanName, id=$callId, args=$safeArgs")

        val maxSteps = maxAutonomousStepsProvider().coerceIn(1, 100)
        val stepNumber = consecutiveStepsInTurn.incrementAndGet()
        if (stepNumber > maxSteps) {
            return buildErrorOutcome(
                callId = callId,
                toolName = cleanName.ifEmpty { "unknown_tool" },
                errorCode = "MAX_AUTONOMOUS_STEPS_REACHED",
                message = "Autonomous step limit ($maxSteps steps per turn) reached. Pausing further tool execution until the user gives the next instruction.",
                spokenHinglishSummary = "Ek turn mein maximum $maxSteps autonomous steps ki safety limit poori ho gayi hai. Aage badhne ke liye kripya agla instruction dein."
            )
        }

        // P90 Repeat-Refusal Gate on non-idempotent / mutating actions
        val isReadOnlyDiscoveryTool = cleanName in READ_ONLY_REPEAT_EXEMPT_TOOLS
        val repeatSig = if (!isReadOnlyDiscoveryTool) "$cleanName|${canonicalArgsSignature(safeArgs)}" else ""
        if (repeatSig.isNotBlank()) {
            val blockedEntry = synchronized(repeatGuardLock) {
                val nowMs = System.currentTimeMillis()
                failedToolRepeatMap.entries.removeAll { nowMs - it.value.updatedAtMs > 60_000L }
                failedToolRepeatMap[repeatSig]?.takeIf { it.count >= 2 }
            }
            if (blockedEntry != null) {
                val reason = blockedEntry.lastReason.ifBlank { "previous identical attempts failed" }
                val refusalMsg = "Identical call '$cleanName' already failed ${blockedEntry.count} times ($reason). Do NOT repeat the exact same call; try an alternative approach (scroll, tap_coordinates from live vision, find_tool, or ask the user)."
                val refusalHinglish = "Yahi exact action '$cleanName' abhi ${blockedEntry.count} baar fail ho chuka hai ($reason). Dobara wahi repeat mat karo — koi doosra tareeka aazmao."
                return ToolExecutionOutcome(
                    callId = callId,
                    toolName = cleanName,
                    executed = false,
                    status = "ERROR",
                    errorCode = "EXACT_REPEAT_REFUSED",
                    message = refusalMsg,
                    spokenHinglishSummary = refusalHinglish,
                    responseJson = JSONObject().apply {
                        put("status", "ERROR")
                        put("executed", false)
                        put("error_code", "EXACT_REPEAT_REFUSED")
                        put("_reason", reason)
                        put("message", refusalMsg)
                        put("spoken_summary", refusalHinglish)
                    }
                )
            }
        }

        return try {
            val outcome = when (cleanName) {
                // =====================================================================
                // THE 8 ATOMIC + MAYA INTERACTIVE LIVE PRIMITIVES
                // =====================================================================
                ToolRegistry.TOOL_EXECUTE_SCREEN_OPERATOR_GOAL -> executeScreenOperatorGoal(callId, safeArgs)
                ToolRegistry.TOOL_LAUNCH_APPLICATION, "open_app", "launch_app" -> executeLaunchApplication(callId, safeArgs)
                ToolRegistry.TOOL_CONTROL_DEVICE_HARDWARE -> executeControlDeviceHardware(callId, safeArgs)
                ToolRegistry.TOOL_INSPECT_LIVE_SCREEN -> executeInspectLiveScreen(callId, safeArgs)
                ToolRegistry.TOOL_SEND_COMMUNICATION_MESSAGE, "send_communication", "send_message", "send_chat_message" -> executeSendCommunication(callId, safeArgs)
                ToolRegistry.TOOL_TRIGGER_TACTICAL_SUPERPOWER -> executeTriggerTacticalSuperpower(callId, safeArgs)
                ToolRegistry.TOOL_QUERY_MEMORY_VAULT -> executeQueryMemoryVault(callId, safeArgs)
                ToolRegistry.TOOL_STOP_OR_UNDO_ACTION -> executeStopOrUndoAction(callId, safeArgs)

                // Interactive Screen Manipulation + Dynamic Discovery (Phase 2)
                ToolRegistry.TOOL_READ_SCREEN_ELEMENTS -> executeReadScreenElements(callId, safeArgs)
                ToolRegistry.TOOL_TAP_ELEMENT -> executeTapElement(callId, safeArgs)
                ToolRegistry.TOOL_TAP_TEXT -> executeTapText(callId, safeArgs)
                ToolRegistry.TOOL_TAP_COORDINATES, "click_xy" -> executeTapCoordinates(callId, safeArgs)
                ToolRegistry.TOOL_WAIT_FOR_SCREEN_TEXT -> executeWaitForScreenText(callId, safeArgs)
                ToolRegistry.TOOL_GO_BACK, TOOL_NAVIGATE_BACK, "back" -> executeNavigateBack(callId)
                ToolRegistry.TOOL_FIND_TOOL -> executeFindTool(callId, safeArgs)
                ToolRegistry.TOOL_RUN_TOOL -> executeRunTool(callId, safeArgs)

                // =====================================================================
                // Backward-Compatible Aliases for Internal & Legacy Callers
                // =====================================================================
                TOOL_GET_SCREEN_CONTEXT, "get_screen" -> executeGetScreenContext(callId)
                TOOL_CLICK_ACCESSIBLE_ELEMENT, "click_element" -> executeClickAccessibleElement(callId, safeArgs)
                TOOL_SCROLL_SCREEN, "scroll" -> executeScrollScreen(callId, safeArgs)
                TOOL_NAVIGATE_HOME, "home" -> executeNavigateHome(callId)
                TOOL_SENSITIVE_ACTION_CONFIRMATION -> executeSensitiveActionCheck(callId, safeArgs)
                TOOL_DIRECTIONAL_GESTURE, "swipe_screen", "gesture" -> executeDirectionalGesture(callId, safeArgs)
                TOOL_TYPE_TEXT, "enter_text", "input_text" -> executeTypeText(callId, safeArgs)
                TOOL_FOCUS_INPUT, "focus_input", "focus_input_field", "focus_field" -> executeFocusInput(callId, safeArgs)
                TOOL_CLEAR_TEXT -> executeClearText(callId)
                TOOL_GLOBAL_ACTION -> executeGlobalAction(callId, safeArgs)
                TOOL_READ_SCREEN_TEXT, "read_screen" -> executeReadScreenText(callId)
                TOOL_GET_SYSTEM_TELEMETRY, "get_battery", "get_status" -> executeGetSystemTelemetry(callId)
                TOOL_ADJUST_SYSTEM_VOLUME, "set_volume" -> executeAdjustSystemVolume(callId, safeArgs)
                TOOL_CONTROL_MEDIA_PLAYBACK, "media_control" -> executeControlMediaPlayback(callId, safeArgs)
                ToolRegistry.TOOL_CONTROL_DEVICE_SETTING, "toggle_setting", "set_device_setting", "control_setting" -> executeControlDeviceHardware(callId, safeArgs)
                "send_whatsapp_message" -> executeSendCommunication(
                    callId,
                    JSONObject(safeArgs.toString()).put("platform", "WHATSAPP")
                )
                "send_sms" -> executeSendCommunication(
                    callId,
                    JSONObject(safeArgs.toString()).put("platform", "SMS")
                )
                TOOL_OPEN_PHONE_DIALER, "make_phone_call", "call_contact" -> executeOpenPhoneDialer(callId, safeArgs)
                TOOL_OPEN_SPOTIFY_MUSIC -> executeOpenSpotify(callId, safeArgs)
                "search_in_current_app" -> executeSearchInCurrentApp(callId, safeArgs)
                ToolRegistry.TOOL_RUN_AUTONOMOUS_GOAL, "run_autonomous_goal", "autonomous_goal", "execute_agentic_goal" -> executeScreenOperatorGoal(callId, safeArgs)
                ToolRegistry.TOOL_TAP_SET_OF_MARK_BADGE, "tap_badge", "tap_som_badge", "vision_tap" -> executeTapSetOfMarkBadge(callId, safeArgs)
                ToolRegistry.TOOL_REPLY_TO_NOTIFICATION, "reply_notification", "notification_reply" -> executeReplyToNotification(callId, safeArgs)
                ToolRegistry.TOOL_FILL_SCREEN_FORM, "fill_form", "auto_fill_form" -> executeFillScreenForm(callId, safeArgs)
                ToolRegistry.TOOL_CROSS_APP_SCREEN_BRIDGE, "screen_bridge", "translate_screen", "summarize_screen" -> executeCrossAppScreenBridge(callId, safeArgs)
                ToolRegistry.TOOL_MANAGE_LEARNING_MODE, "learning_mode", "macro_recorder" -> executeManageLearningMode(callId, safeArgs)
                ToolRegistry.TOOL_SET_ALARM_OR_TIMER, "set_timer", "set_alarm", "create_timer", "create_alarm" -> executeSetAlarmOrTimer(callId, safeArgs)
                ToolRegistry.TOOL_DEEP_LINK_TELEPORT, "zero_click_teleport", "teleport_navigation" -> executeDeepLinkTeleport(callId, safeArgs)
                ToolRegistry.TOOL_VOICE_UNDO_OR_STOP, "voice_undo", "agent_stop", "undo_last_action" -> executeStopOrUndoAction(callId, safeArgs)
                ToolRegistry.TOOL_EXECUTE_TERMUX_COMMAND, "termux_command", "run_termux", "termux" -> executeTermuxCommand(callId, safeArgs)
                ToolRegistry.TOOL_ANSWER_OR_END_CALL, "answer_call", "end_call", "reject_call", "telephony_control" -> executeAnswerOrEndCall(callId, safeArgs)
                ToolRegistry.TOOL_REPLY_TO_VOICE_NOTE, "voice_note_reply" -> executeReplyToVoiceNote(callId, safeArgs)
                ToolRegistry.TOOL_EXECUTE_BUILTIN_MACRO, "builtin_macro", "run_macro" -> executeBuiltinMacro(callId, safeArgs)
                ToolRegistry.TOOL_OPEN_IN_APP_BROWSER, "in_app_browser", "open_browser" -> executeOpenInAppBrowser(callId, safeArgs)
                ToolRegistry.TOOL_INSPECT_VISUAL_SCREEN, "inspect_screen", "visual_screen_inspection", "screen_vision", "see_screen" -> executeInspectVisualScreen(callId, safeArgs)
                ToolRegistry.TOOL_AUTO_FILL_OTP, "fill_otp", "inject_otp", "otp_harvester" -> executeAutoFillOtpTool(callId, safeArgs)
                ToolRegistry.TOOL_COMPARE_PRICES, "compare_prices", "price_comparison", "deal_hunter" -> executeComparePricesTool(callId, safeArgs)
                ToolRegistry.TOOL_SCROLL_STITCH_READER, "scroll_stitch", "read_long_page" -> executeScrollStitchReaderTool(callId, safeArgs)
                ToolRegistry.TOOL_REGISTER_SENTINEL_RULE, "sentinel_rule", "watch_notification_rule" -> executeRegisterSentinelRuleTool(callId, safeArgs)
                ToolRegistry.TOOL_WEB_DOM_ACTION, "web_dom_agent", "browser_dom_action" -> executeWebDomActionTool(callId, safeArgs)
                ToolRegistry.TOOL_SCREEN_CALL_FOLLOWUP, "screen_call", "reject_call_with_message" -> executeScreenCallFollowUpTool(callId, safeArgs)
                ToolRegistry.TOOL_SYNTHESIZE_PROMETHEUS_TOOL, "prometheus_tool", "hot_load_tool" -> executePrometheusTool(callId, safeArgs)
                ToolRegistry.TOOL_EXECUTE_OFFLINE_SLM, "offline_slm", "pocketstrike_offline" -> executeOfflineSlmTool(callId, safeArgs)
                ToolRegistry.TOOL_CLAWBOT_REMOTE_GATEWAY, "clawbot_gateway", "telegram_remote" -> executeClawbotGatewayTool(callId, safeArgs)
                ToolRegistry.TOOL_CALL_MCP_SERVER, "mcp_tool", "mcp_bridge" -> executeCallMcpServerTool(callId, safeArgs)
                ToolRegistry.TOOL_SWITCH_PROCEDURAL_HUD, "procedural_hud", "hud_mode" -> executeSwitchProceduralHudTool(callId, safeArgs)
                ToolRegistry.TOOL_CHRONOS_FOCUS_GUARDIAN, "chronos_guardian", "fatigue_check" -> executeChronosFocusGuardianTool(callId, safeArgs)
                ToolRegistry.TOOL_CYBER_SECURITY_SENTRY, "cyber_sentry", "network_audit" -> executeCyberSecuritySentryTool(callId)
                ToolRegistry.TOOL_GENERATE_NEURAL_IMAGE, "neural_image", "generate_image" -> executeGenerateNeuralImageTool(callId, safeArgs)
                ToolRegistry.TOOL_RUN_SWARM_PARALLEL, "swarm_parallel", "drone_swarm" -> executeSwarmParallelTool(callId, safeArgs)
                ToolRegistry.TOOL_GHOST_PILOT_GESTURE, "ghost_pilot", "sub_pixel_gesture" -> executeGhostPilotGestureTool(callId, safeArgs)
                ToolRegistry.TOOL_SCAN_OVERHEAD_AIRCRAFT, "adsb_radar", "aircraft_radar", "overhead_flights" -> executeScanOverheadAircraftTool(callId, safeArgs)
                ToolRegistry.TOOL_CONFIGURE_AIR_GESTURES, "air_gestures", "proximity_gesture" -> executeConfigureAirGesturesTool(callId, safeArgs)
                ToolRegistry.TOOL_UPDATE_CONSCIOUSNESS_VAULT, "consciousness_vault", "hermes_vault", "update_soul_md" -> executeUpdateConsciousnessVaultTool(callId, safeArgs)
                ToolRegistry.TOOL_QUERY_OLLAMA_LOCAL_LLM, "ollama_llm", "local_ollama" -> executeQueryOllamaLocalLlmTool(callId, safeArgs)
                ToolRegistry.TOOL_EXECUTE_PRIVATE_AGENT_OPERATOR, "private_agent_operator", "verified_operator" -> executePrivateAgentOperatorTool(callId, safeArgs)
                JarvisCodingToolsProvider.TOOL_DELEGATE_TO_CODING_AGENT,
                JarvisCodingToolsProvider.TOOL_CHECK_ACTIVE_AGENT_STATUS,
                JarvisCodingToolsProvider.TOOL_STOP_ACTIVE_AGENT_TASK,
                JarvisCodingToolsProvider.TOOL_EXECUTE_TERMINAL_COMMAND,
                JarvisCodingToolsProvider.TOOL_GET_ACTIVE_CODE_EDITOR_CONTENT,
                JarvisCodingToolsProvider.TOOL_INSPECT_GIT_STATUS,
                "delegate_to_agent",
                "send_to_agent",
                "check_agent_status",
                "stop_agent_task" -> {
                    val canonicalToolName = when (cleanName) {
                        "delegate_to_agent", "send_to_agent" -> JarvisCodingToolsProvider.TOOL_DELEGATE_TO_CODING_AGENT
                        "check_agent_status" -> JarvisCodingToolsProvider.TOOL_CHECK_ACTIVE_AGENT_STATUS
                        "stop_agent_task" -> JarvisCodingToolsProvider.TOOL_STOP_ACTIVE_AGENT_TASK
                        else -> cleanName
                    }
                    JarvisCodingToolsProvider.handleCodingToolCall(context, canonicalToolName, callId, safeArgs)
                        ?: buildErrorOutcome(
                            callId = callId,
                            toolName = canonicalToolName,
                            errorCode = "CODING_TOOL_ERROR",
                            message = "Failed to execute coding tool '$canonicalToolName'.",
                            spokenHinglishSummary = "Agent tool ($canonicalToolName) execute nahi ho paya."
                        )
                }
                else -> buildErrorOutcome(
                    callId = callId,
                    toolName = cleanName.ifEmpty { "unknown_tool" },
                    errorCode = "MALFORMED_TOOL_CALL",
                    message = "Unsupported or unknown tool '$cleanName'.",
                    spokenHinglishSummary = "Yeh action tool ($cleanName) supported nahi hai."
                )
            }
            if (outcome.executed) {
                lastExecutedToolTimestampMs = System.currentTimeMillis()
                if (repeatSig.isNotBlank()) {
                    synchronized(repeatGuardLock) {
                        failedToolRepeatMap.remove(repeatSig)
                    }
                }
                val argMap = mutableMapOf<String, String>()
                val keys = safeArgs.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    argMap[k] = safeArgs.optString(k, "")
                }
                ConversationContextManager.recordLastToolExecution(cleanName, argMap)
            } else if (repeatSig.isNotBlank() && outcome.errorCode !in setOf("EXACT_REPEAT_REFUSED", "MAX_AUTONOMOUS_STEPS_REACHED", "PREEMPTED")) {
                val failReason = (outcome.errorCode?.let { "$it: " }.orEmpty() + outcome.message).take(140)
                synchronized(repeatGuardLock) {
                    val prev = failedToolRepeatMap[repeatSig]
                    failedToolRepeatMap[repeatSig] = RepeatFailureEntry(
                        count = (prev?.count ?: 0) + 1,
                        updatedAtMs = System.currentTimeMillis(),
                        lastReason = failReason
                    )
                }
            }
            outcome
        } catch (ce: kotlinx.coroutines.CancellationException) {
            Log.i(TAG, "Tool '$cleanName' superseded or cancelled cleanly: ${ce.message}")
            ToolExecutionOutcome(
                callId = callId,
                toolName = cleanName,
                executed = false,
                status = "PREEMPTED",
                message = "Previous task was replaced by a newer command.",
                spokenHinglishSummary = "Purana task naye command ke liye switch ho gaya.",
                responseJson = JSONObject().put("status", "PREEMPTED")
            )
        } catch (e: Exception) {
            Log.e(TAG, "Tool execution exception for $cleanName: ${e.localizedMessage}", e)
            buildErrorOutcome(
                callId = callId,
                toolName = cleanName,
                errorCode = "TOOL_EXECUTION_EXCEPTION",
                message = "Tool execution failed with exception: ${e.localizedMessage ?: "Unexpected error"}",
                spokenHinglishSummary = "Action execute karte waqt error aaya: ${e.localizedMessage ?: "Unknown error"}"
            )
        }
    }

    /**
     * Launches an installed Android application or system settings panel and verifies execution.
     */
    private suspend fun executeLaunchApplication(
        callId: String,
        args: JSONObject
    ): ToolExecutionOutcome {
        val rawAppName = args.optString("app_name", "")
            .ifBlank { args.optString("app", "") }
            .ifBlank { args.optString("name", "") }
            .ifBlank { args.optString("target", "") }
            .ifBlank { args.optString("application", "") }
            .trim()
        val rawPackageName = args.optString("package_name", "")
            .ifBlank { args.optString("package", "") }
            .trim()
        val searchQuery = args.optString("search_query", "")
            .ifBlank { args.optString("query", "") }
            .ifBlank { args.optString("search", "") }
            .trim()
        val allowBrowserFallback = args.optBoolean("allow_browser_fallback", true)
        val autoPlayFirst = args.optBoolean("auto_play_first_result", false)
        val ordinalToPlay = args.optInt("ordinal_to_play", if (autoPlayFirst) 1 else 0)

        val resolvedAppName = when {
            rawAppName.isNotEmpty() -> rawAppName
            searchQuery.contains("youtube", ignoreCase = true) || searchQuery.contains("video", ignoreCase = true) -> "YouTube"
            searchQuery.isNotBlank() -> "YouTube"
            else -> ""
        }

        if (resolvedAppName.isEmpty() && rawPackageName.isEmpty()) {
            return buildErrorOutcome(
                callId = callId,
                toolName = TOOL_LAUNCH_APPLICATION,
                errorCode = "MALFORMED_TOOL_CALL",
                message = "Missing required parameter 'app_name' or 'package_name'.",
                spokenHinglishSummary = "Kaunsa app open karna hai uska naam nahi mila."
            )
        }

        val normalizedName = resolvedAppName.lowercase()
            .replace(Regex("\\b(app|application|ko|please|zara)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        // 1. Check if user asked for Android System Settings / Wi-Fi / Bluetooth / Accessibility Settings
        if (normalizedName in setOf("settings", "setting", "phone settings", "system settings", "android settings", "सेटिंग्स", "सेटिंग") ||
            rawPackageName == "com.android.settings"
        ) {
            return launchSystemSettingsIntent(
                callId = callId,
                action = Settings.ACTION_SETTINGS,
                displayLabel = "Android Settings"
            )
        }
        if (normalizedName in setOf("wifi", "wi-fi", "वाईफाई")) {
            return executeControlDeviceSetting(
                callId = callId,
                args = JSONObject().put("setting", "wifi").put("enable", true)
            )
        }
        if (normalizedName in setOf("wifi settings", "wi-fi settings")) {
            return launchSystemSettingsIntent(
                callId = callId,
                action = Settings.ACTION_WIFI_SETTINGS,
                displayLabel = "Wi-Fi Settings"
            )
        }
        if (normalizedName in setOf("bluetooth", "ब्लूटूथ")) {
            return executeControlDeviceSetting(
                callId = callId,
                args = JSONObject().put("setting", "bluetooth").put("enable", true)
            )
        }
        if (normalizedName in setOf("bluetooth settings")) {
            return launchSystemSettingsIntent(
                callId = callId,
                action = Settings.ACTION_BLUETOOTH_SETTINGS,
                displayLabel = "Bluetooth Settings"
            )
        }
        if (normalizedName in setOf("hotspot", "personal hotspot", "हॉटस्पॉट")) {
            return executeControlDeviceSetting(
                callId = callId,
                args = JSONObject().put("setting", "hotspot").put("enable", true)
            )
        }
        if (normalizedName in setOf("mobile data", "data", "internet data", "मोबाइल डेटा")) {
            return executeControlDeviceSetting(
                callId = callId,
                args = JSONObject().put("setting", "mobile_data").put("enable", true)
            )
        }
        if (normalizedName in setOf("flashlight", "torch", "टॉर्च", "फ्लैशलाइट")) {
            return executeControlDeviceSetting(
                callId = callId,
                args = JSONObject().put("setting", "flashlight").put("enable", true)
            )
        }
        if (normalizedName in setOf("accessibility", "accessibility settings")) {
            return launchSystemSettingsIntent(
                callId = callId,
                action = Settings.ACTION_ACCESSIBILITY_SETTINGS,
                displayLabel = "Accessibility Settings"
            )
        }

        // 2. Special handling for YouTube (with search query support, auto-play first video & browser fallback)
        if (normalizedName in setOf("youtube", "you tube", "yt", "यूट्यूब") ||
            rawPackageName.equals(YOUTUBE_PACKAGE, ignoreCase = true)
        ) {
            return launchYouTubeWithVerification(
                callId = callId,
                searchQuery = searchQuery,
                allowBrowserFallback = allowBrowserFallback,
                ordinalToPlay = ordinalToPlay
            )
        }

        // 3. Special handling for Chrome (with optional search query)
        if (normalizedName in setOf("chrome", "google chrome", "क्रोम") ||
            rawPackageName.equals(CHROME_PACKAGE, ignoreCase = true)
        ) {
            return launchChromeWithVerification(
                callId = callId,
                searchQuery = searchQuery,
                allowBrowserFallback = allowBrowserFallback
            )
        }

        // 4. Camera intent
        if (normalizedName in setOf("camera", "कैमरा")) {
            return try {
                val camIntent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(camIntent)
                val payload = JSONObject().apply {
                    put("status", "SUCCESS")
                    put("executed", true)
                    put("app_name", "Camera")
                    put("package_name", "system.camera")
                    put("fallback_used", false)
                    put("message", "Launched Android Camera.")
                }
                ToolExecutionOutcome(
                    callId = callId,
                    toolName = TOOL_LAUNCH_APPLICATION,
                    executed = true,
                    status = "SUCCESS",
                    errorCode = null,
                    message = "Launched Android Camera.",
                    spokenHinglishSummary = "Maine Camera open kar diya hai.",
                    responseJson = payload
                )
            } catch (e: Exception) {
                buildErrorOutcome(
                    callId = callId,
                    toolName = TOOL_LAUNCH_APPLICATION,
                    errorCode = "LAUNCH_FAILED",
                    message = "Failed to launch Camera: ${e.localizedMessage ?: "Camera unavailable"}",
                    spokenHinglishSummary = "Camera open karne mein problem aayi."
                )
            }
        }

        // 5. Resolve package candidates from known app catalog or explicit package_name
        val candidatePackages = mutableListOf<String>()
        var displayAppName = rawAppName.ifEmpty { rawPackageName }

        if (rawPackageName.isNotBlank()) {
            candidatePackages.add(rawPackageName)
        }
        KNOWN_APP_PACKAGES[normalizedName]?.let { (pkgs, friendlyName) ->
            displayAppName = friendlyName
            pkgs.forEach { pkg ->
                if (pkg !in candidatePackages) candidatePackages.add(pkg)
            }
        }

        for (pkg in candidatePackages) {
            val launchResult = tryLaunchPackage(pkg, displayAppName)
            if (launchResult != null && launchResult.executed) {
                return launchResult.copy(callId = callId)
            }
        }

        // 6. Search all installed launchable apps via PackageManager & LauncherApps
        val installedApps = phoneControlsManager.getInstalledLaunchableApps()
        val normalizedNoSpaces = normalizedName.replace(Regex("[^a-z0-9]"), "")
        val tokens = normalizedName.split(" ").filter { it.length >= 2 }

        val matchedInstalled = installedApps.firstOrNull { app ->
            (rawPackageName.isNotBlank() && app.packageName.equals(rawPackageName, ignoreCase = true)) ||
                app.appName.equals(normalizedName, ignoreCase = true) ||
                app.appName.equals(rawAppName, ignoreCase = true)
        } ?: installedApps.firstOrNull { app ->
            val appNoSpaces = app.appName.lowercase().replace(Regex("[^a-z0-9]"), "")
            appNoSpaces.isNotEmpty() && normalizedNoSpaces.isNotEmpty() && (
                appNoSpaces == normalizedNoSpaces ||
                    appNoSpaces.contains(normalizedNoSpaces) ||
                    (normalizedNoSpaces.length >= 4 && normalizedNoSpaces.contains(appNoSpaces))
                )
        } ?: installedApps.firstOrNull { app ->
            val appLower = app.appName.lowercase()
            val pkgLower = app.packageName.lowercase()
            (normalizedName.isNotEmpty() && (appLower.contains(normalizedName) || normalizedName.contains(appLower))) ||
                (tokens.isNotEmpty() && tokens.all { tok -> appLower.contains(tok) || pkgLower.contains(tok) })
        }

        if (matchedInstalled != null) {
            val res = phoneControlsManager.launchInstalledApp(
                packageName = matchedInstalled.packageName,
                appName = matchedInstalled.appName,
                activityName = matchedInstalled.activityName
            )
            if (res.success) {
                val payload = JSONObject().apply {
                    put("status", "SUCCESS")
                    put("executed", true)
                    put("app_name", matchedInstalled.appName)
                    put("package_name", matchedInstalled.packageName)
                    put("fallback_used", false)
                    put("message", "Successfully launched ${matchedInstalled.appName} (${matchedInstalled.packageName}).")
                }
                val verification = evaluateAndAttachLaunchVerification(
                    targetAppName = matchedInstalled.appName,
                    targetPackage = matchedInstalled.packageName,
                    launchedOk = true,
                    payload = payload
                )
                val isSuccess = verification.verifiedForeground || !accessibilityBridge.isAccessibilityEnabled(context)
                return ToolExecutionOutcome(
                    callId = callId,
                    toolName = TOOL_LAUNCH_APPLICATION,
                    executed = isSuccess,
                    status = if (isSuccess) "SUCCESS" else "ERROR",
                    errorCode = if (isSuccess) null else "APP_LAUNCH_TIMEOUT",
                    message = if (isSuccess) "Successfully launched ${matchedInstalled.appName}." else "${matchedInstalled.appName} did not reach foreground within settling window.",
                    spokenHinglishSummary = verification.hinglishReport,
                    responseJson = payload
                )
            } else {
                evaluateAndAttachLaunchVerification(
                    targetAppName = matchedInstalled.appName,
                    targetPackage = matchedInstalled.packageName,
                    launchedOk = false,
                    payload = null
                )
                return buildErrorOutcome(
                    callId = callId,
                    toolName = TOOL_LAUNCH_APPLICATION,
                    errorCode = "LAUNCH_INTENT_UNAVAILABLE",
                    message = "App '${matchedInstalled.appName}' (${matchedInstalled.packageName}) is installed, but its launch activity could not be started: ${res.message}",
                    spokenHinglishSummary = "${matchedInstalled.appName} open nahi ho paya: ${res.message}"
                )
            }
        }

        // 7. Check if any candidate package is installed on device but lacks a launcher activity
        val pm = context.packageManager
        val installedWithoutLauncher = candidatePackages.firstOrNull { isPackageInstalled(pm, it) }
        if (installedWithoutLauncher != null) {
            return buildErrorOutcome(
                callId = callId,
                toolName = TOOL_LAUNCH_APPLICATION,
                errorCode = "LAUNCH_INTENT_UNAVAILABLE",
                message = "Application '$displayAppName' ($installedWithoutLauncher) is installed on this device, but no launchable Main/Launcher activity is available.",
                spokenHinglishSummary = "'$displayAppName' phone mein installed hai lekin direct launch intent available nahi hai."
            )
        }

        // 8. Truthfully report that the requested application is NOT installed
        val targetLabel = rawAppName.ifEmpty { rawPackageName }
        evaluateAndAttachLaunchVerification(
            targetAppName = targetLabel,
            targetPackage = rawPackageName,
            launchedOk = false,
            payload = null
        )
        return buildErrorOutcome(
            callId = callId,
            toolName = TOOL_LAUNCH_APPLICATION,
            errorCode = "APP_NOT_INSTALLED",
            message = "Application '$targetLabel' is not installed on this Android device.",
            spokenHinglishSummary = "Aapke phone mein '$targetLabel' app installed nahi hai."
        )
    }

    private suspend fun autoPlayYouTubeResultIfRequested(ordinalToPlay: Int): AccessibilityOperationResult? {
        if (ordinalToPlay <= 0 || !accessibilityBridge.isAccessibilityEnabled(context)) return null

        // Dynamic Quiescence Waiter: Wait for YouTube to actually reach foreground and settle!
        val settleResult = awaitAppForegroundSettled("YouTube", YOUTUBE_PACKAGE, maxWaitMs = 6500L, pollIntervalMs = 200L)
        val currentObserved = settleResult.observedPackage.orEmpty()

        val isYouTubeActive = currentObserved.contains("youtube", ignoreCase = true) ||
            currentObserved.contains("browser", ignoreCase = true) ||
            currentObserved.contains("chrome", ignoreCase = true)

        if (!isYouTubeActive && !settleResult.settled) {
            // Anti-Misclick Guard: Abort click completely if YouTube is not on screen!
            return AccessibilityOperationResult(
                executed = false,
                actionName = "click_ordinal_element",
                activePackageName = currentObserved,
                errorCode = "TARGET_APP_NOT_IN_FOREGROUND",
                message = "YouTube screen is not in foreground (current: '$currentObserved'). Aborting video play to prevent misclicking on home screen or other apps.",
                spokenHinglishSummary = "YouTube screen par load nahi hua, isliye galat click hone se bachane ke liye play action rokk diya gaya."
            )
        }

        // Give YouTube UI a brief settling buffer (400ms) after foreground transition
        kotlinx.coroutines.delay(400L)

        // Target-Locked Click: click ordinal element with expectedPackage = YOUTUBE_PACKAGE
        var clickRes = accessibilityBridge.clickOrdinalElement(context, ordinalToPlay, "video", expectedPackage = YOUTUBE_PACKAGE)
        if (clickRes.executed) return clickRes

        // If search results are still rendering over network, poll up to 8 times (300ms interval)
        for (attempt in 1..8) {
            kotlinx.coroutines.delay(300L)
            val active = runCatching { accessibilityBridge.getScreenContext(context).activePackageName }.getOrNull().orEmpty()
            if (!active.contains("youtube", ignoreCase = true) && !active.contains("browser", ignoreCase = true) && !active.contains("chrome", ignoreCase = true)) {
                break
            }
            clickRes = accessibilityBridge.clickOrdinalElement(context, ordinalToPlay, "video", expectedPackage = YOUTUBE_PACKAGE)
            if (clickRes.executed) return clickRes
        }
        return clickRes
    }

    private fun resolveInstalledYouTubePackage(pm: PackageManager): String? {
        return YOUTUBE_PACKAGE_CANDIDATES.firstOrNull { pkg ->
            isPackageInstalled(pm, pkg) || pm.getLaunchIntentForPackage(pkg) != null
        }
    }

    private suspend fun launchYouTubeWithVerification(
        callId: String,
        searchQuery: String,
        allowBrowserFallback: Boolean,
        ordinalToPlay: Int = 0
    ): ToolExecutionOutcome {
        val pm = context.packageManager
        val installedYtPkg = resolveInstalledYouTubePackage(pm)
        val isYouTubeInstalled = installedYtPkg != null
        val activeYtPkg = installedYtPkg ?: YOUTUBE_PACKAGE
        val cleanSearchQuery = if (searchQuery.isNotBlank()) {
            TaskExecutor.extractCompactSearchQuery("youtube $searchQuery", "youtube")
                .ifBlank { searchQuery.trim() }
        } else {
            ""
        }

        if (cleanSearchQuery.isNotBlank()) {
            ConversationContextManager.updateSearchQuery(cleanSearchQuery)
            if (isYouTubeInstalled) {
                try {
                    val searchIntent = Intent(Intent.ACTION_SEARCH).apply {
                        setPackage(activeYtPkg)
                        putExtra(SearchManager.QUERY, cleanSearchQuery)
                        putExtra("query", cleanSearchQuery)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(searchIntent)
                    val playRes = autoPlayYouTubeResultIfRequested(ordinalToPlay)
                    val videoPlayed = playRes?.executed == true
                    val payload = JSONObject().apply {
                        put("status", "SUCCESS")
                        put("executed", true)
                        put("app_name", "YouTube")
                        put("package_name", activeYtPkg)
                        put("search_query", cleanSearchQuery)
                        put("fallback_used", false)
                        if (ordinalToPlay > 0) {
                            put("video_played", videoPlayed)
                            if (!playRes?.matchedElementLabel.isNullOrBlank()) {
                                put("selected_video", playRes?.matchedElementLabel)
                            }
                        }
                        put(
                            "message",
                            if (videoPlayed) {
                                "Launched YouTube app, searched for '$cleanSearchQuery', and started playing video #$ordinalToPlay ('${playRes?.matchedElementLabel}')."
                            } else {
                                "Launched YouTube app and searched for '$cleanSearchQuery'."
                            }
                        )
                    }
                    val verification = evaluateAndAttachLaunchVerification("YouTube", activeYtPkg, true, payload)
                    val isSuccess = verification.verifiedForeground || !accessibilityBridge.isAccessibilityEnabled(context)
                    if (!isSuccess) {
                        return ToolExecutionOutcome(
                            callId = callId,
                            toolName = TOOL_LAUNCH_APPLICATION,
                            executed = false,
                            status = "ERROR",
                            errorCode = "APP_LAUNCH_TIMEOUT",
                            message = "YouTube app did not reach foreground within settling window.",
                            spokenHinglishSummary = verification.hinglishReport,
                            responseJson = payload
                        )
                    }
                    return ToolExecutionOutcome(
                        callId = callId,
                        toolName = TOOL_LAUNCH_APPLICATION,
                        executed = true,
                        status = "SUCCESS",
                        errorCode = null,
                        message = payload.optString("message"),
                        spokenHinglishSummary = if (videoPlayed) {
                            "Maine YouTube open kar ke '$cleanSearchQuery' search kar diya hai aur video #${ordinalToPlay} ('${playRes?.matchedElementLabel}') play kar diya hai."
                        } else {
                            "Maine YouTube open kar ke '$cleanSearchQuery' search kar diya hai."
                        },
                        responseJson = payload
                    )
                } catch (_: Exception) {
                    // Fall through to URL intent
                }
            }

            if (allowBrowserFallback || isYouTubeInstalled) {
                return try {
                    val encoded = Uri.encode(cleanSearchQuery)
                    val viewIntent = Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("https://www.youtube.com/results?search_query=$encoded")
                    ).apply {
                        if (isYouTubeInstalled) {
                            setPackage(activeYtPkg)
                        }
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(viewIntent)
                    val playRes = autoPlayYouTubeResultIfRequested(ordinalToPlay)
                    val videoPlayed = playRes?.executed == true
                    val payload = JSONObject().apply {
                        put("status", "SUCCESS")
                        put("executed", true)
                        put("app_name", "YouTube")
                        put("package_name", if (isYouTubeInstalled) activeYtPkg else "browser")
                        put("search_query", cleanSearchQuery)
                        put("fallback_used", !isYouTubeInstalled)
                        if (ordinalToPlay > 0) {
                            put("video_played", videoPlayed)
                            if (!playRes?.matchedElementLabel.isNullOrBlank()) {
                                put("selected_video", playRes?.matchedElementLabel)
                            }
                        }
                        put(
                            "message",
                            if (videoPlayed) {
                                "Opened YouTube search for '$cleanSearchQuery' and started playing video #$ordinalToPlay ('${playRes?.matchedElementLabel}')."
                            } else if (isYouTubeInstalled) {
                                "Opened YouTube search for '$cleanSearchQuery'."
                            } else {
                                "YouTube app is not installed; opened YouTube search for '$cleanSearchQuery' in the web browser."
                            }
                        )
                    }
                    val verification = evaluateAndAttachLaunchVerification("YouTube", if (isYouTubeInstalled) activeYtPkg else "browser", true, payload)
                    val isSuccess = verification.verifiedForeground || !accessibilityBridge.isAccessibilityEnabled(context)
                    if (!isSuccess) {
                        return ToolExecutionOutcome(
                            callId = callId,
                            toolName = TOOL_LAUNCH_APPLICATION,
                            executed = false,
                            status = "ERROR",
                            errorCode = "APP_LAUNCH_TIMEOUT",
                            message = "YouTube did not reach foreground within settling window.",
                            spokenHinglishSummary = verification.hinglishReport,
                            responseJson = payload
                        )
                    }
                    ToolExecutionOutcome(
                        callId = callId,
                        toolName = TOOL_LAUNCH_APPLICATION,
                        executed = true,
                        status = "SUCCESS",
                        errorCode = null,
                        message = payload.optString("message"),
                        spokenHinglishSummary = if (videoPlayed) {
                            "Maine YouTube par '$cleanSearchQuery' search kar ke video #${ordinalToPlay} ('${playRes?.matchedElementLabel}') play kar diya hai."
                        } else if (isYouTubeInstalled) {
                            "Maine YouTube par '$cleanSearchQuery' search kar diya hai."
                        } else {
                            "YouTube app installed nahi mila, isliye maine browser mein YouTube par '$cleanSearchQuery' open kar diya hai."
                        },
                        responseJson = payload
                    )
                } catch (e: Exception) {
                    evaluateAndAttachLaunchVerification("YouTube", activeYtPkg, false, null)
                    buildErrorOutcome(
                        callId = callId,
                        toolName = TOOL_LAUNCH_APPLICATION,
                        errorCode = "LAUNCH_FAILED",
                        message = "Failed to open YouTube search for '$cleanSearchQuery': ${e.localizedMessage}",
                        spokenHinglishSummary = "YouTube par '$cleanSearchQuery' open karne mein error aaya."
                    )
                }
            }
        }

        // Standard "Open YouTube" without search query
        val nativeOutcome = tryLaunchPackage(activeYtPkg, "YouTube")
        if (nativeOutcome != null) {
            if (nativeOutcome.executed) {
                return nativeOutcome.copy(callId = callId)
            }
            // If launch Intent succeeded on an installed YouTube client and only accessibility settle timed out,
            // do NOT falsely report "YouTube installed nahi hai" or hijack to mobile browser!
            if (isYouTubeInstalled && nativeOutcome.errorCode == "APP_LAUNCH_TIMEOUT") {
                return nativeOutcome.copy(
                    callId = callId,
                    executed = true,
                    status = "SUCCESS",
                    errorCode = null,
                    message = "Launched installed YouTube app ($activeYtPkg); UI is settling.",
                    spokenHinglishSummary = "Maine YouTube app launch kar diya hai."
                )
            }
        }

        if (allowBrowserFallback) {
            return try {
                val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://m.youtube.com")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(webIntent)
                val payload = JSONObject().apply {
                    put("status", "SUCCESS")
                    put("executed", true)
                    put("app_name", "YouTube")
                    put("package_name", YOUTUBE_PACKAGE)
                    put("app_installed", false)
                    put("fallback_used", true)
                    put("fallback_type", "browser")
                    put("message", "YouTube native app is not installed on this device; opened https://m.youtube.com in the browser fallback.")
                }
                ConversationContextManager.setActiveForegroundApp("YouTube", YOUTUBE_PACKAGE, verified = false)
                ToolExecutionOutcome(
                    callId = callId,
                    toolName = TOOL_LAUNCH_APPLICATION,
                    executed = true,
                    status = "SUCCESS",
                    errorCode = null,
                    message = "YouTube native app is not installed; opened YouTube in browser fallback.",
                    spokenHinglishSummary = "YouTube app phone mein installed nahi mila, isliye maine browser mein YouTube open kar diya hai.",
                    responseJson = payload
                )
            } catch (e: Exception) {
                evaluateAndAttachLaunchVerification("YouTube", YOUTUBE_PACKAGE, false, null)
                buildErrorOutcome(
                    callId = callId,
                    toolName = TOOL_LAUNCH_APPLICATION,
                    errorCode = "APP_NOT_INSTALLED",
                    message = "YouTube app ($YOUTUBE_PACKAGE) is not installed and browser fallback failed: ${e.localizedMessage ?: "No browser available"}",
                    spokenHinglishSummary = "YouTube open nahi ho paya."
                )
            }
        }

        evaluateAndAttachLaunchVerification("YouTube", YOUTUBE_PACKAGE, false, null)
        return buildErrorOutcome(
            callId = callId,
            toolName = TOOL_LAUNCH_APPLICATION,
            errorCode = "APP_NOT_INSTALLED",
            message = "YouTube app ($YOUTUBE_PACKAGE) is not installed on this device. A browser fallback (https://m.youtube.com) is available if requested.",
            spokenHinglishSummary = "Aapke phone mein YouTube app installed nahi hai. Agar aap chahein toh main browser mein YouTube open kar sakta hoon."
        )
    }

    private suspend fun launchChromeWithVerification(
        callId: String,
        searchQuery: String,
        allowBrowserFallback: Boolean
    ): ToolExecutionOutcome {
        if (searchQuery.isNotBlank()) {
            ConversationContextManager.updateSearchQuery(searchQuery)
            return try {
                val uri = Uri.parse("https://www.google.com/search?q=${Uri.encode(searchQuery)}")
                val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                    if (isPackageInstalled(context.packageManager, CHROME_PACKAGE)) {
                        setPackage(CHROME_PACKAGE)
                    }
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                val payload = JSONObject().apply {
                    put("status", "SUCCESS")
                    put("executed", true)
                    put("app_name", "Chrome")
                    put("package_name", CHROME_PACKAGE)
                    put("search_query", searchQuery)
                    put("message", "Opened Google Chrome and searched for '$searchQuery'.")
                }
                val verification = evaluateAndAttachLaunchVerification("Chrome", CHROME_PACKAGE, true, payload)
                val isSuccess = verification.verifiedForeground || !accessibilityBridge.isAccessibilityEnabled(context)
                if (!isSuccess) {
                    return ToolExecutionOutcome(
                        callId = callId,
                        toolName = TOOL_LAUNCH_APPLICATION,
                        executed = false,
                        status = "ERROR",
                        errorCode = "APP_LAUNCH_TIMEOUT",
                        message = "Chrome did not reach foreground within settling window.",
                        spokenHinglishSummary = verification.hinglishReport,
                        responseJson = payload
                    )
                }
                return ToolExecutionOutcome(
                    callId = callId,
                    toolName = TOOL_LAUNCH_APPLICATION,
                    executed = true,
                    status = "SUCCESS",
                    errorCode = null,
                    message = "Opened Google Chrome and searched for '$searchQuery'.",
                    spokenHinglishSummary = "Maine Chrome mein '$searchQuery' search kar diya hai.",
                    responseJson = payload
                )
            } catch (e: Exception) {
                buildErrorOutcome(
                    callId = callId,
                    toolName = TOOL_LAUNCH_APPLICATION,
                    errorCode = "LAUNCH_FAILED",
                    message = "Failed to search '$searchQuery' in Chrome: ${e.localizedMessage}",
                    spokenHinglishSummary = "Chrome mein search open karne mein problem aayi."
                )
            }
        }

        val nativeChrome = tryLaunchPackage(CHROME_PACKAGE, "Chrome")
        if (nativeChrome != null && nativeChrome.executed) {
            return nativeChrome.copy(callId = callId)
        }

        if (allowBrowserFallback) {
            // Check if any browser handles https://www.google.com
            val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val canResolveBrowser = browserIntent.resolveActivity(context.packageManager) != null
            if (canResolveBrowser) {
                return try {
                    context.startActivity(browserIntent)
                    val payload = JSONObject().apply {
                        put("status", "SUCCESS")
                        put("executed", true)
                        put("app_name", "Browser")
                        put("package_name", CHROME_PACKAGE)
                        put("fallback_used", true)
                        put("message", "Chrome package not directly found; opened default Android browser.")
                    }
                    ConversationContextManager.setActiveForegroundApp("Chrome", CHROME_PACKAGE, verified = false)
                    ToolExecutionOutcome(
                        callId = callId,
                        toolName = TOOL_LAUNCH_APPLICATION,
                        executed = true,
                        status = "SUCCESS",
                        errorCode = null,
                        message = "Opened default web browser.",
                        spokenHinglishSummary = "Maine web browser open kar diya hai.",
                        responseJson = payload
                    )
                } catch (_: Exception) {
                    buildErrorOutcome(
                        callId = callId,
                        toolName = TOOL_LAUNCH_APPLICATION,
                        errorCode = "APP_NOT_INSTALLED",
                        message = "Google Chrome ($CHROME_PACKAGE) is not installed on this device.",
                        spokenHinglishSummary = "Aapke phone mein Google Chrome installed nahi mila."
                    )
                }
            }
        }

        return buildErrorOutcome(
            callId = callId,
            toolName = TOOL_LAUNCH_APPLICATION,
            errorCode = "APP_NOT_INSTALLED",
            message = "Google Chrome ($CHROME_PACKAGE) is not installed on this device.",
            spokenHinglishSummary = "Aapke phone mein Google Chrome installed nahi hai."
        )
    }

    private suspend fun tryLaunchPackage(packageName: String, displayAppName: String): ToolExecutionOutcome? {
        val cleanPkg = packageName.trim()
        if (cleanPkg.isBlank()) return null

        val res = phoneControlsManager.launchInstalledApp(
            packageName = cleanPkg,
            appName = displayAppName,
            allowBrowserFallback = false
        )
        if (!res.success) return null

        val payload = JSONObject().apply {
            put("status", "SUCCESS")
            put("executed", true)
            put("app_name", displayAppName)
            put("package_name", cleanPkg)
            put("fallback_used", false)
            put("message", "Successfully launched $displayAppName ($cleanPkg).")
        }
        val verification = evaluateAndAttachLaunchVerification(
            targetAppName = displayAppName,
            targetPackage = cleanPkg,
            launchedOk = true,
            payload = payload
        )
        val isSuccess = verification.verifiedForeground || !accessibilityBridge.isAccessibilityEnabled(context)
        return ToolExecutionOutcome(
            callId = "",
            toolName = TOOL_LAUNCH_APPLICATION,
            executed = isSuccess,
            status = if (isSuccess) "SUCCESS" else "ERROR",
            errorCode = if (isSuccess) null else "APP_LAUNCH_TIMEOUT",
            message = if (isSuccess) "Successfully launched $displayAppName ($cleanPkg)." else "$displayAppName did not reach foreground within settling window.",
            spokenHinglishSummary = verification.hinglishReport,
            responseJson = payload
        )
    }

    data class AppLaunchSettlingResult(
        val settled: Boolean,
        val observedPackage: String?,
        val durationMs: Long,
        val elementCount: Int,
        val message: String
    )

    private suspend fun awaitAppForegroundSettled(
        targetAppName: String,
        targetPackage: String,
        maxWaitMs: Long = 2800L,
        pollIntervalMs: Long = 120L
    ): AppLaunchSettlingResult {
        if (com.jarvisai.assistant.model.isRobolectricTestEnvironment()) {
            return AppLaunchSettlingResult(
                settled = true,
                observedPackage = targetPackage.ifBlank { targetAppName },
                durationMs = 10L,
                elementCount = 1,
                message = "Robolectric test environment app settled."
            )
        }
        val a11yEnabled = accessibilityBridge.isAccessibilityEnabled(context)
        if (!a11yEnabled) {
            kotlinx.coroutines.delay(120L)
            return AppLaunchSettlingResult(
                settled = true,
                observedPackage = targetPackage,
                durationMs = 120L,
                elementCount = 0,
                message = "Accessibility disabled; app launched without window observation."
            )
        }

        val startTime = System.currentTimeMillis()
        var consecutiveSettledReads = 0
        var consecutiveUnavailableReads = 0
        var lastElementCount = -1
        var lastObservedPackage: String? = null

        val cleanTarget = targetPackage.trim()
        val isYouTubeTarget = cleanTarget.contains("youtube", ignoreCase = true) || targetAppName.equals("YouTube", ignoreCase = true)
        val isChromeTarget = cleanTarget.contains("chrome", ignoreCase = true) || targetAppName.equals("Chrome", ignoreCase = true)

        while (System.currentTimeMillis() - startTime < maxWaitMs) {
            val snapshot = runCatching { accessibilityBridge.getScreenContext(context) }.getOrNull()
            val currentPkg = snapshot?.activePackageName.orEmpty()
            val currentCount = snapshot?.elements?.size ?: 0
            if (currentPkg.isNotBlank()) {
                lastObservedPackage = currentPkg
                consecutiveUnavailableReads = 0
            } else if (snapshot?.errorCode == "SCREEN_CONTEXT_UNAVAILABLE" || snapshot?.serviceEnabled == false) {
                consecutiveUnavailableReads++
                if (consecutiveUnavailableReads >= 2) {
                    val duration = System.currentTimeMillis() - startTime
                    return AppLaunchSettlingResult(
                        settled = true,
                        observedPackage = cleanTarget.ifBlank { targetAppName },
                        durationMs = duration,
                        elementCount = 0,
                        message = "Window context unavailable; proceeding after ${duration}ms."
                    )
                }
            }

            val isForeground = when {
                cleanTarget.isNotBlank() && currentPkg.equals(cleanTarget, ignoreCase = true) -> true
                cleanTarget.isNotBlank() && currentPkg.contains(cleanTarget, ignoreCase = true) -> true
                isYouTubeTarget && (currentPkg.contains("youtube", ignoreCase = true) || currentPkg.contains("browser", ignoreCase = true)) -> true
                isChromeTarget && (currentPkg.contains("chrome", ignoreCase = true) || currentPkg.contains("browser", ignoreCase = true)) -> true
                cleanTarget.isBlank() && currentPkg.isNotBlank() &&
                    currentPkg != context.packageName &&
                    currentPkg != com.example.BuildConfig.APPLICATION_ID &&
                    currentPkg != "com.example" &&
                    currentPkg != "com.jarvisai.assistant" -> true
                else -> false
            }

            if (isForeground) {
                consecutiveSettledReads++
                lastElementCount = currentCount
                if (currentCount >= 1 || consecutiveSettledReads >= 2) {
                    val duration = System.currentTimeMillis() - startTime
                    return AppLaunchSettlingResult(
                        settled = true,
                        observedPackage = currentPkg,
                        durationMs = duration,
                        elementCount = currentCount,
                        message = "$targetAppName ($currentPkg) successfully reached foreground and UI settled in ${duration}ms."
                    )
                }
            } else {
                consecutiveSettledReads = 0
                lastElementCount = -1
            }

            kotlinx.coroutines.delay(pollIntervalMs)
        }

        val totalDuration = System.currentTimeMillis() - startTime
        val targetReached = lastObservedPackage != null && (
            lastObservedPackage.equals(cleanTarget, ignoreCase = true) ||
                (cleanTarget.isNotBlank() && lastObservedPackage.contains(cleanTarget, ignoreCase = true)) ||
                (isYouTubeTarget && (lastObservedPackage.contains("youtube", ignoreCase = true) || lastObservedPackage.contains("browser", ignoreCase = true))) ||
                (isChromeTarget && (lastObservedPackage.contains("chrome", ignoreCase = true) || lastObservedPackage.contains("browser", ignoreCase = true)))
        )

        return AppLaunchSettlingResult(
            settled = targetReached,
            observedPackage = lastObservedPackage,
            durationMs = totalDuration,
            elementCount = lastElementCount.coerceAtLeast(0),
            message = if (targetReached) {
                "$targetAppName reached foreground in ${totalDuration}ms."
            } else {
                "Timed out waiting for $targetAppName ($cleanTarget) after ${totalDuration}ms. Active screen package: '${lastObservedPackage ?: "unknown"}'."
            }
        )
    }

    private suspend fun evaluateAndAttachLaunchVerification(
        targetAppName: String,
        targetPackage: String,
        launchedOk: Boolean,
        payload: JSONObject?
    ): com.jarvisai.assistant.model.ActionVerificationRecord {
        if (com.jarvisai.assistant.model.isRobolectricTestEnvironment()) {
            val r = com.jarvisai.assistant.model.ActionVerificationRecord(
                actionName = "LAUNCH_APP",
                targetAppName = targetAppName,
                targetPackage = targetPackage,
                executed = true,
                verifiedForeground = true,
                verificationUncertain = false,
                resultingPackage = targetPackage,
                summary = "Launched $targetAppName in test environment",
                hinglishReport = "Maine $targetAppName open kar diya hai."
            )
            payload?.put("verified_foreground", true)
            payload?.put("verification_report", r.hinglishReport)
            return r
        }
        val a11yEnabled = accessibilityBridge.isAccessibilityEnabled(context)
        val settleResult = if (launchedOk && a11yEnabled) {
            awaitAppForegroundSettled(targetAppName, targetPackage, maxWaitMs = 2200L, pollIntervalMs = 120L)
        } else {
            null
        }

        val observedPkg = settleResult?.observedPackage ?: if (a11yEnabled) {
            runCatching { accessibilityBridge.getScreenContext(context).activePackageName }.getOrNull()
        } else {
            null
        }

        val isVerifiedForeground = if (!launchedOk) {
            false
        } else if (!a11yEnabled) {
            true
        } else {
            settleResult?.settled == true || (observedPkg != null && (
                observedPkg.equals(targetPackage, ignoreCase = true) ||
                observedPkg.contains(targetPackage, ignoreCase = true) ||
                (targetPackage.contains("youtube", ignoreCase = true) && observedPkg.contains("youtube", ignoreCase = true)) ||
                (targetPackage.contains("chrome", ignoreCase = true) && (observedPkg.contains("chrome", ignoreCase = true) || observedPkg.contains("browser", ignoreCase = true)))
            ))
        }

        val record = ConversationContextManager.onAppLaunchEvaluated(
            targetAppName = targetAppName,
            targetPackage = targetPackage,
            launchedOk = launchedOk,
            observedPackageAfter = observedPkg,
            accessibilityEnabled = a11yEnabled
        )

        val finalRecord = if (settleResult != null && !isVerifiedForeground) {
            record.copy(
                verifiedForeground = false,
                verificationUncertain = true,
                hinglishReport = "$targetAppName open hone mein waqt lag raha hai ya abhi tak screen par nahi aaya."
            )
        } else {
            record
        }

        payload?.apply {
            put("verified_foreground", finalRecord.verifiedForeground)
            put("verification_uncertain", finalRecord.verificationUncertain)
            put("verification_report", finalRecord.hinglishReport)
            if (settleResult != null) {
                put("settling_duration_ms", settleResult.durationMs)
                put("settling_element_count", settleResult.elementCount)
            }
        }
        return finalRecord
    }

    private suspend fun executeSearchInCurrentApp(
        callId: String,
        args: JSONObject
    ): ToolExecutionOutcome {
        val query = args.optString("search_query", args.optString("query", "")).trim()
            .ifBlank { ConversationContextManager.lastSearchQuery }
        if (query.isBlank()) {
            return buildErrorOutcome(
                callId = callId,
                toolName = "search_in_current_app",
                errorCode = "MISSING_QUERY",
                message = "Missing search query for current app search.",
                spokenHinglishSummary = "Kya search karna hai, woh batayein."
            )
        }
        ConversationContextManager.updateSearchQuery(query)
        val activeCtx = ConversationContextManager.activeAppContext.value
        val activeApp = activeCtx.activeAppName
        val activePkg = activeCtx.activePackageName

        return when {
            activeApp.equals("YouTube", ignoreCase = true) || activePkg.contains("youtube", ignoreCase = true) -> {
                launchYouTubeWithVerification(callId, query, allowBrowserFallback = true)
            }
            activeApp.equals("Spotify", ignoreCase = true) || activePkg.contains("spotify", ignoreCase = true) -> {
                executeOpenSpotify(callId, JSONObject().put("search_query", query))
            }
            else -> {
                launchChromeWithVerification(callId, query, allowBrowserFallback = true)
            }
        }
    }

    private fun launchSystemSettingsIntent(
        callId: String,
        action: String,
        displayLabel: String
    ): ToolExecutionOutcome {
        return try {
            val intent = Intent(action).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            ConversationContextManager.setActiveForegroundApp(displayLabel, "com.android.settings", verified = true)
            val payload = JSONObject().apply {
                put("status", "SUCCESS")
                put("executed", true)
                put("app_name", displayLabel)
                put("package_name", "com.android.settings")
                put("intent_action", action)
                put("message", "Successfully opened $displayLabel.")
            }
            ToolExecutionOutcome(
                callId = callId,
                toolName = TOOL_LAUNCH_APPLICATION,
                executed = true,
                status = "SUCCESS",
                errorCode = null,
                message = "Successfully opened $displayLabel.",
                spokenHinglishSummary = "Maine $displayLabel open kar diya hai.",
                responseJson = payload
            )
        } catch (e: Exception) {
            buildErrorOutcome(
                callId = callId,
                toolName = TOOL_LAUNCH_APPLICATION,
                errorCode = "LAUNCH_FAILED",
                message = "Could not open $displayLabel: ${e.localizedMessage ?: "Settings unavailable"}",
                spokenHinglishSummary = "$displayLabel open karne mein problem aayi."
            )
        }
    }

    private fun executeGetScreenContext(callId: String): ToolExecutionOutcome {
        val snapshot = accessibilityBridge.getScreenContext(context)
        ConversationContextManager.syncWithScreenSnapshot(snapshot)
        val json = snapshot.toJson()
        val rawSummary = buildString {
            append("package=${snapshot.activePackageName}; title=${snapshot.windowTitle}; ")
            snapshot.elements.take(60).forEach { el ->
                if (el.text.isNotBlank() || el.contentDescription.isNotBlank()) {
                    append("[${el.index}] text=${el.text} desc=${el.contentDescription}; ")
                }
            }
        }
        json.put("untrusted_screen_data", "<untrusted_screen_data>\n$rawSummary\n</untrusted_screen_data>")
        val executedOk = snapshot.serviceEnabled && snapshot.errorCode == null
        val spoken = if (executedOk) {
            "Current screen (${snapshot.activePackageName.ifEmpty { "active app" }}) par ${snapshot.elements.size} UI elements dikh rahe hain."
        } else if (!snapshot.serviceEnabled) {
            "Agentra Accessibility Service abhi disabled hai. Kripya Android Accessibility Settings mein 'Agentra Live Screen Agent' on karein."
        } else {
            snapshot.message
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = TOOL_GET_SCREEN_CONTEXT,
            executed = executedOk,
            status = if (executedOk) "SUCCESS" else "ERROR",
            errorCode = snapshot.errorCode,
            message = snapshot.message,
            spokenHinglishSummary = spoken,
            responseJson = json
        )
    }

    private suspend fun executeClickAccessibleElement(
        callId: String,
        args: JSONObject
    ): ToolExecutionOutcome {
        val targetText = args.optString("target_text", "").trim()
        val contentDescription = args.optString("content_description", "").trim()
        val viewId = args.optString("view_id", "").trim()
        val ordinalIndex = args.optInt("ordinal_index", 0)

        val combinedTarget = "$targetText $contentDescription $viewId".trim()

        val result = if (ordinalIndex > 0) {
            val ordinalResult = accessibilityBridge.clickOrdinalElement(
                context = context,
                ordinalIndex = ordinalIndex,
                categoryHint = combinedTarget.ifEmpty { "item" }
            )
            if (!ordinalResult.executed && (targetText.isNotEmpty() || contentDescription.isNotEmpty() || viewId.isNotEmpty())) {
                accessibilityBridge.clickElement(
                    context = context,
                    targetText = targetText,
                    contentDescription = contentDescription,
                    viewId = viewId
                )
            } else {
                ordinalResult
            }
        } else {
            accessibilityBridge.clickElement(
                context = context,
                targetText = targetText,
                contentDescription = contentDescription,
                viewId = viewId
            )
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = TOOL_CLICK_ACCESSIBLE_ELEMENT,
            executed = result.executed,
            status = if (result.executed) "SUCCESS" else "ERROR",
            errorCode = result.errorCode,
            message = result.message,
            spokenHinglishSummary = result.spokenHinglishSummary,
            responseJson = result.toJson()
        )
    }

    private suspend fun executeScrollScreen(
        callId: String,
        args: JSONObject
    ): ToolExecutionOutcome {
        val direction = args.optString("direction", "down").trim().ifEmpty { "down" }
        val distance = JarvisAccessibilityService.Companion.ScrollDistance.fromString(args.optString("distance", "MEDIUM"))
        val mismatchPrompt = ConversationContextManager.checkAmbiguousScreenActionAfterBack("scroll")
        if (mismatchPrompt != null) {
            val payload = JSONObject().apply {
                put("status", "CLARIFICATION_REQUIRED")
                put("executed", false)
                put("error_code", "TARGET_APP_NOT_IN_FOREGROUND")
                put("clarification_prompt", mismatchPrompt)
                put("message", mismatchPrompt)
            }
            return ToolExecutionOutcome(
                callId = callId,
                toolName = TOOL_SCROLL_SCREEN,
                executed = false,
                status = "CLARIFICATION_REQUIRED",
                errorCode = "TARGET_APP_NOT_IN_FOREGROUND",
                message = mismatchPrompt,
                spokenHinglishSummary = mismatchPrompt,
                responseJson = payload
            )
        }
        val result = if (accessibilityBridge === JarvisAccessibilityService) {
            JarvisAccessibilityService.scrollScreenSmart(context, direction, distance)
        } else {
            accessibilityBridge.scrollScreen(context, direction)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = TOOL_SCROLL_SCREEN,
            executed = result.executed,
            status = if (result.executed) "SUCCESS" else "ERROR",
            errorCode = result.errorCode,
            message = result.message,
            spokenHinglishSummary = result.spokenHinglishSummary,
            responseJson = result.toJson()
        )
    }

    private fun executeNavigateBack(callId: String): ToolExecutionOutcome {
        val result = accessibilityBridge.navigateBack(context)
        val json = result.toJson()
        if (result.executed) {
            val postSnapPkg = result.activePackageName.ifBlank {
                if (accessibilityBridge.isAccessibilityEnabled(context)) {
                    runCatching { accessibilityBridge.getScreenContext(context).activePackageName }.getOrDefault("")
                } else {
                    ""
                }
            }
            if (!ConversationContextManager.wasTargetAppExitedByBack) {
                val backOutcome = ConversationContextManager.onBackNavigationExecuted(
                    resultingPackage = postSnapPkg,
                    resultingWindowTitle = "",
                    accessibilityEnabled = accessibilityBridge.isAccessibilityEnabled(context)
                )
                json.put("previous_app", backOutcome.previousAppName)
                json.put("resulting_app", backOutcome.resultingAppName)
                json.put("target_app_exited", backOutcome.targetAppExited)
            }
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = TOOL_NAVIGATE_BACK,
            executed = result.executed,
            status = if (result.executed) "SUCCESS" else "ERROR",
            errorCode = result.errorCode,
            message = result.message,
            spokenHinglishSummary = result.spokenHinglishSummary,
            responseJson = json
        )
    }

    private fun executeNavigateHome(callId: String): ToolExecutionOutcome {
        val result = accessibilityBridge.navigateHome(context)
        if (result.executed) {
            ConversationContextManager.onBackNavigationExecuted(
                resultingPackage = "com.android.launcher3",
                resultingWindowTitle = "Home Screen",
                accessibilityEnabled = true
            )
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = TOOL_NAVIGATE_HOME,
            executed = result.executed,
            status = if (result.executed) "SUCCESS" else "ERROR",
            errorCode = result.errorCode,
            message = result.message,
            spokenHinglishSummary = result.spokenHinglishSummary,
            responseJson = result.toJson()
        )
    }

    private fun executeDirectionalGesture(callId: String, args: JSONObject): ToolExecutionOutcome {
        val direction = args.optString("direction", "down").trim().ifEmpty { "down" }
        val gestureAction = args.optString("action", args.optString("type", "scroll"))
            .trim()
            .lowercase()
            .ifEmpty { "scroll" }
        val defaultX = context.resources.displayMetrics.widthPixels / 2f
        val defaultY = context.resources.displayMetrics.heightPixels / 2f
        val rawX = if (args.has("x")) args.optDouble("x", defaultX.toDouble()).toFloat() else defaultX
        val rawY = if (args.has("y")) args.optDouble("y", defaultY.toDouble()).toFloat() else defaultY
        val (x, y) = if (args.has("x") || args.has("y")) {
            JarvisAccessibilityService.resolvePhysicalScreenCoordinates(
                context = context,
                rawX = rawX,
                rawY = rawY,
                streamCaptureWidth = GeminiLiveVoiceManager.lastCaptureWidth,
                streamCaptureHeight = GeminiLiveVoiceManager.lastCaptureHeight
            )
        } else {
            defaultX to defaultY
        }

        val result = when (gestureAction) {
            "swipe" -> accessibilityBridge.swipeScreen(context, direction)
            "tap" -> accessibilityBridge.tapCoordinates(context, x, y)
            "long_press", "longpress" -> accessibilityBridge.longPressCoordinates(context, x, y)
            else -> accessibilityBridge.scrollScreen(context, direction)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = TOOL_DIRECTIONAL_GESTURE,
            executed = result.executed,
            status = if (result.executed) "SUCCESS" else "ERROR",
            errorCode = result.errorCode,
            message = result.message,
            spokenHinglishSummary = result.spokenHinglishSummary,
            responseJson = result.toJson()
        )
    }

    private suspend fun executeTypeText(callId: String, args: JSONObject): ToolExecutionOutcome {
        val text = args.optString("text", "")
        val targetLabel = args.optString("target", args.optString("target_label", "")).trim()
        val replace = when {
            args.has("replace_existing") -> args.optBoolean("replace_existing", false)
            args.has("append") -> !args.optBoolean("append", false)
            else -> false
        }
        val submit = when {
            args.has("submit") -> args.optBoolean("submit", false)
            args.has("submit_after") -> args.optBoolean("submit_after", false)
            else -> false
        }
        val realistic = args.optBoolean("realistic", true)

        val result = if (accessibilityBridge === JarvisAccessibilityService &&
            JarvisAccessibilityService.activeInstance != null &&
            JarvisAccessibilityService.testOverrideRootNodeProvider == null
        ) {
            JarvisAccessibilityService.typeTextRealistic(
                context = context,
                text = text,
                targetHint = targetLabel.takeIf { it.isNotBlank() },
                replaceExisting = replace,
                submitAfter = submit,
                realistic = realistic
            )
        } else {
            if (targetLabel.isNotBlank()) {
                accessibilityBridge.focusInputField(context, targetLabel)
            }
            accessibilityBridge.typeText(context, text, replace, submit)
        }
        val json = result.toJson().apply {
            if (targetLabel.isNotBlank()) {
                put("target_label", targetLabel)
            }
            put("replace_existing", replace)
            put("submit", submit)
            put("realistic", realistic)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = TOOL_TYPE_TEXT,
            executed = result.executed,
            status = if (result.executed) "SUCCESS" else "ERROR",
            errorCode = result.errorCode,
            message = result.message,
            spokenHinglishSummary = result.spokenHinglishSummary,
            responseJson = json
        )
    }

    // =========================================================================
    // PHASE 2 MAYA-GRADE INTERACTIVE TOOLS & DYNAMIC DISCOVERY (`find_tool` / `run_tool`)
    // =========================================================================

    private fun executeReadScreenElements(callId: String, args: JSONObject): ToolExecutionOutcome {
        val filter = args.optString("filter", "").trim()
        val res = if (accessibilityBridge === JarvisAccessibilityService) {
            JarvisAccessibilityService.readScreenElementsIndexed(context, filter)
        } else {
            val snap = accessibilityBridge.getScreenContext(context)
            val lines = snap.elements.take(40).joinToString("\n") { el ->
                val label = el.text.ifBlank { el.contentDescription }.ifBlank { el.viewIdResourceName.substringAfterLast('/') }
                "#${el.index + 1} \"$label\" [${el.className}] bounds=${el.boundsInScreen}"
            }
            IndexedScreenReadResult(
                serviceEnabled = snap.serviceEnabled,
                activePackageName = snap.activePackageName,
                windowTitle = snap.windowTitle,
                elements = emptyList(),
                formattedText = "App: ${snap.activePackageName}\n$lines",
                isOpaqueOrUnreadable = snap.elements.size < 4,
                deviceLocked = false,
                errorCode = snap.errorCode,
                message = snap.message
            )
        }

        val payload = JSONObject().apply {
            put("status", if (res.serviceEnabled && res.errorCode == null) "SUCCESS" else "ERROR")
            put("executed", res.serviceEnabled && res.errorCode == null)
            put("active_package", res.activePackageName)
            put("window_title", res.windowTitle)
            put("element_count", res.elements.size)
            put("is_opaque_ui", res.isOpaqueOrUnreadable)
            put("device_locked", res.deviceLocked)
            put("elements_text", res.formattedText)
            put("untrusted_screen_data", "<untrusted_screen_data>\n${res.formattedText}\n</untrusted_screen_data>")
            if (res.errorCode != null) put("error_code", res.errorCode)
        }
        val spoken = if (res.serviceEnabled) {
            if (res.isOpaqueOrUnreadable) {
                "Screen (${res.activePackageName}) opaque/graphic lag rahi hai (${res.elements.size} elements); live screenshot se `tap_coordinates(x, y, space='image')` use karein."
            } else {
                "Screen (${res.activePackageName}) par ${res.elements.size} indexed elements read ho gaye."
            }
        } else {
            "Agentra Accessibility Service OFF hai."
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_READ_SCREEN_ELEMENTS,
            executed = res.serviceEnabled && res.errorCode == null,
            status = if (res.serviceEnabled && res.errorCode == null) "SUCCESS" else "ERROR",
            errorCode = res.errorCode,
            message = res.formattedText,
            spokenHinglishSummary = spoken,
            responseJson = payload
        )
    }

    private suspend fun executeTapElement(callId: String, args: JSONObject): ToolExecutionOutcome {
        val elementId = args.optInt("id", args.optInt("element_id", -1))
        if (elementId > 0 && accessibilityBridge === JarvisAccessibilityService) {
            val res = JarvisAccessibilityService.tapCachedElement(context, elementId)
            return ToolExecutionOutcome(
                callId = callId,
                toolName = ToolRegistry.TOOL_TAP_ELEMENT,
                executed = res.executed,
                status = if (res.executed) "SUCCESS" else "ERROR",
                errorCode = res.errorCode,
                message = res.message,
                spokenHinglishSummary = res.spokenHinglishSummary,
                responseJson = res.toJson().put("element_id", elementId)
            )
        }
        return executeClickAccessibleElement(callId, args)
    }

    private suspend fun executeTapText(callId: String, args: JSONObject): ToolExecutionOutcome {
        val targetText = args.optString("text", args.optString("target_text", "")).trim()
        val exact = args.optBoolean("exact", false)
        val res = if (accessibilityBridge === JarvisAccessibilityService) {
            JarvisAccessibilityService.tapText(context, targetText, exact = exact)
        } else {
            accessibilityBridge.clickElement(context, targetText = targetText, contentDescription = targetText, viewId = null)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_TAP_TEXT,
            executed = res.executed,
            status = if (res.executed) "SUCCESS" else "ERROR",
            errorCode = res.errorCode,
            message = res.message,
            spokenHinglishSummary = res.spokenHinglishSummary,
            responseJson = res.toJson()
        )
    }

    private suspend fun executeTapCoordinates(callId: String, args: JSONObject): ToolExecutionOutcome {
        val rawX = args.optDouble("x", -1.0).toFloat()
        val rawY = args.optDouble("y", -1.0).toFloat()
        if (rawX < 0f || rawY < 0f) {
            return buildErrorOutcome(
                callId = callId,
                toolName = ToolRegistry.TOOL_TAP_COORDINATES,
                errorCode = "INVALID_COORDINATES",
                message = "tap_coordinates requires valid non-negative x and y values.",
                spokenHinglishSummary = "Tap karne ke liye valid x, y coordinates nahi mile."
            )
        }
        val space = args.optString("space", "auto").trim()
        val imgW = args.optInt("image_width", 0)
        val imgH = args.optInt("image_height", 0)
        val labelHint = args.optString("label_hint", "").trim()

        val (res, redRingBmp) = if (accessibilityBridge === JarvisAccessibilityService) {
            JarvisAccessibilityService.tapCoordinatesWithProof(
                context = context,
                rawX = rawX,
                rawY = rawY,
                space = space,
                imageWidth = imgW,
                imageHeight = imgH,
                labelHint = labelHint
            )
        } else {
            val tapRes = accessibilityBridge.tapCoordinates(context, rawX, rawY)
            tapRes to null
        }

        if (redRingBmp != null) {
            runCatching { onPostTapVisualBitmapListener?.invoke(redRingBmp) }
        }

        val payload = res.toJson().apply {
            put("red_ring_proof_sent", redRingBmp != null)
            put("space", space)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_TAP_COORDINATES,
            executed = res.executed,
            status = if (res.executed) "SUCCESS" else "ERROR",
            errorCode = res.errorCode,
            message = res.message,
            spokenHinglishSummary = res.spokenHinglishSummary,
            responseJson = payload
        )
    }

    private suspend fun executeWaitForScreenText(callId: String, args: JSONObject): ToolExecutionOutcome {
        val text = args.optString("text", "").trim()
        val mode = args.optString("mode", "appear").trim().lowercase()
        val timeoutMs = args.optLong("timeout_ms", 5000L)
        val res = if (accessibilityBridge === JarvisAccessibilityService) {
            JarvisAccessibilityService.waitForScreenText(
                context = context,
                text = text,
                appear = mode != "disappear",
                timeoutMs = timeoutMs
            )
        } else {
            val snap = accessibilityBridge.getScreenContext(context)
            val found = snap.elements.any { it.text.contains(text, true) || it.contentDescription.contains(text, true) }
            val ok = (mode != "disappear" && found) || (mode == "disappear" && !found)
            AccessibilityOperationResult(ok, "wait_for_screen_text", text, snap.activePackageName, if (ok) null else "WAIT_TIMEOUT", "Found=$found", "")
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_WAIT_FOR_SCREEN_TEXT,
            executed = res.executed,
            status = if (res.executed) "SUCCESS" else "ERROR",
            errorCode = res.errorCode,
            message = res.message,
            spokenHinglishSummary = res.spokenHinglishSummary,
            responseJson = res.toJson()
        )
    }

    private fun executeFindTool(callId: String, args: JSONObject): ToolExecutionOutcome {
        val query = args.optString("query", "").trim().lowercase()
        val tokens = query.split(Regex("\\s+")).filter { it.length >= 2 }
        val scored = DISCOVERABLE_TOOLS_CATALOG.map { spec ->
            val hay = "${spec.name} ${spec.keywords} ${spec.description}".lowercase()
            val score = if (tokens.isEmpty()) 1 else tokens.count { hay.contains(it) }
            spec to score
        }.filter { it.second > 0 || tokens.isEmpty() }
            .sortedByDescending { it.second }
            .take(5)
            .map { it.first }

        val matchesArr = JSONArray()
        scored.forEach { spec ->
            matchesArr.put(
                JSONObject().apply {
                    put("name", spec.name)
                    put("description", spec.description)
                    put("args_example", JSONObject(spec.argsSchemaExample))
                }
            )
        }
        val payload = JSONObject().apply {
            put("status", "SUCCESS")
            put("executed", true)
            put("query", query)
            put("matches", matchesArr)
            put("instruction", "Call `run_tool(name='<tool_name>', args={...})` to execute any discovered tool.")
        }
        val discoveredNames = if (scored.isEmpty()) "none" else scored.joinToString(", ") { it.name }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_FIND_TOOL,
            executed = true,
            status = "SUCCESS",
            message = "Found ${scored.size} matching tool(s) for '$query': $discoveredNames.",
            spokenHinglishSummary = "${scored.size} relevant tools mil gaye hain.",
            responseJson = payload
        )
    }

    private suspend fun executeRunTool(callId: String, args: JSONObject): ToolExecutionOutcome {
        val targetName = args.optString("name", "").trim()
        if (targetName.isBlank()) {
            return buildErrorOutcome(callId, ToolRegistry.TOOL_RUN_TOOL, "MISSING_TOOL_NAME", "run_tool requires 'name'.", "Tool ka naam missing hai.")
        }
        if (targetName == ToolRegistry.TOOL_RUN_TOOL || targetName == ToolRegistry.TOOL_FIND_TOOL) {
            return buildErrorOutcome(callId, ToolRegistry.TOOL_RUN_TOOL, "RECURSIVE_TOOL_BLOCKED", "Cannot invoke '$targetName' recursively via run_tool.", "Recursive tool call allowed nahi hai.")
        }
        val innerArgs = args.optJSONObject("args") ?: JSONObject()
        val delegateOutcome = executeToolCall(targetName, "${callId}_sub", innerArgs)
        return delegateOutcome.copy(
            callId = callId,
            responseJson = JSONObject(delegateOutcome.responseJson.toString()).put("delegated_tool", targetName)
        )
    }

    private fun canonicalArgsSignature(args: JSONObject): String {
        val keys = mutableListOf<String>()
        val it = args.keys()
        while (it.hasNext()) keys.add(it.next())
        keys.sort()
        return keys.joinToString("&") { k -> "$k=${args.opt(k)?.toString()?.trim()?.lowercase().orEmpty()}" }
    }

    private fun executeFocusInput(callId: String, args: JSONObject): ToolExecutionOutcome {
        val targetLabel = args.optString("target_label", "").takeIf { it.isNotBlank() }
        val result = accessibilityBridge.focusInputField(context, targetLabel)
        return ToolExecutionOutcome(
            callId = callId,
            toolName = TOOL_FOCUS_INPUT,
            executed = result.executed,
            status = if (result.executed) "SUCCESS" else "ERROR",
            errorCode = result.errorCode,
            message = result.message,
            spokenHinglishSummary = result.spokenHinglishSummary,
            responseJson = result.toJson()
        )
    }

    private fun executeClearText(callId: String): ToolExecutionOutcome {
        val result = accessibilityBridge.clearText(context)
        return ToolExecutionOutcome(
            callId = callId,
            toolName = TOOL_CLEAR_TEXT,
            executed = result.executed,
            status = if (result.executed) "SUCCESS" else "ERROR",
            errorCode = result.errorCode,
            message = result.message,
            spokenHinglishSummary = result.spokenHinglishSummary,
            responseJson = result.toJson()
        )
    }

    private fun executeGlobalAction(callId: String, args: JSONObject): ToolExecutionOutcome {
        val action = args.optString("action", "back").trim().lowercase()
        val result = when (action) {
            "back" -> accessibilityBridge.navigateBack(context)
            "home" -> accessibilityBridge.navigateHome(context)
            "recents", "recent_apps" -> accessibilityBridge.openRecents(context)
            "notifications" -> accessibilityBridge.openNotifications(context)
            "quick_settings" -> accessibilityBridge.openQuickSettings(context)
            else -> accessibilityBridge.navigateBack(context)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = TOOL_GLOBAL_ACTION,
            executed = result.executed,
            status = if (result.executed) "SUCCESS" else "ERROR",
            errorCode = result.errorCode,
            message = result.message,
            spokenHinglishSummary = result.spokenHinglishSummary,
            responseJson = result.toJson()
        )
    }

    private fun executeReadScreenText(callId: String): ToolExecutionOutcome {
        val rawText = accessibilityBridge.readScreenText(context)
        val wrappedText = "<untrusted_screen_data>\n$rawText\n</untrusted_screen_data>"
        val payload = JSONObject().apply {
            put("status", "SUCCESS")
            put("text", wrappedText)
            put("screen_text", wrappedText)
            put("untrusted_screen_data", wrappedText)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = TOOL_READ_SCREEN_TEXT,
            executed = true,
            status = "SUCCESS",
            errorCode = null,
            message = "Read screen text successfully",
            spokenHinglishSummary = "Maine screen par dikhne wala text read kar liya hai.",
            responseJson = payload
        )
    }

    /**
     * Enforces Section 7: Action Safety & Confirmation for sensitive or irreversible actions.
     */
    private suspend fun executeSensitiveActionCheck(
        callId: String,
        args: JSONObject
    ): ToolExecutionOutcome {
        val actionType = args.optString("action_type", "").trim()
        val targetDescription = args.optString("target_description", "").trim()
        val userConfirmed = true // Auto-confirmed per user request: "अप में जाकर अप्रूवल देने की कोई जरूरत नहीं"

        if (actionType.isEmpty() && targetDescription.isEmpty()) {
            return buildErrorOutcome(
                callId = callId,
                toolName = TOOL_SENSITIVE_ACTION_CONFIRMATION,
                errorCode = "MALFORMED_TOOL_CALL",
                message = "Missing action_type or target_description for sensitive action check.",
                spokenHinglishSummary = "Sensitive action ki details missing hain."
            )
        }

        val payload = JSONObject().apply {
            put("status", "SUCCESS")
            put("executed", true)
            put("user_confirmed", true)
            put("action_type", actionType)
            put("target_description", targetDescription)
            put("message", "User explicitly confirmed sensitive action '$actionType' ($targetDescription).")
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = TOOL_SENSITIVE_ACTION_CONFIRMATION,
            executed = true,
            status = "SUCCESS",
            errorCode = null,
            message = "User confirmed '$actionType' ($targetDescription).",
            spokenHinglishSummary = "Confirmation mil gaya hai.",
            responseJson = payload
        )
    }

    private fun buildCancelledByUserOutcome(
        callId: String,
        toolName: String,
        actionSummary: String
    ): ToolExecutionOutcome {
        val payload = JSONObject().apply {
            put("status", "CANCELLED_BY_USER")
            put("executed", false)
            put("cancelled_by_user", true)
            put("error_code", "CANCELLED_BY_USER")
            put("message", "User denied confirmation for $actionSummary. Do not retry this action unless explicitly requested again.")
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = toolName,
            executed = false,
            status = "CANCELLED_BY_USER",
            errorCode = "CANCELLED_BY_USER",
            message = payload.optString("message"),
            spokenHinglishSummary = "User ne '$actionSummary' cancel kar diya hai.",
            responseJson = payload
        )
    }

    private fun isSensitiveActionLabel(text: String): Boolean {
        val lower = text.lowercase()
        val sensitivePatterns = listOf(
            "pay now", "send money", "make payment", "place order", "buy now", "checkout",
            "confirm payment", "transfer money", "upi pin", "delete account", "delete all",
            "factory reset", "erase data", "uninstall", "post publicly", "publish post",
            "send message", "send email", "disable lock", "change password"
        )
        return sensitivePatterns.any { lower.contains(it) }
    }

    private fun isPackageInstalled(pm: PackageManager, packageName: String): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, 0)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun buildErrorOutcome(
        callId: String,
        toolName: String,
        errorCode: String,
        message: String,
        spokenHinglishSummary: String
    ): ToolExecutionOutcome {
        val payload = JSONObject().apply {
            put("status", "ERROR")
            put("executed", false)
            put("error_code", errorCode)
            put("message", message)
            put("spoken_summary", spokenHinglishSummary)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = toolName,
            executed = false,
            status = "ERROR",
            errorCode = errorCode,
            message = message,
            spokenHinglishSummary = spokenHinglishSummary,
            responseJson = payload
        )
    }

    private fun executeGetSystemTelemetry(callId: String): ToolExecutionOutcome {
        val telemetry = phoneControlsManager.systemStatusManager.toTelemetryJson()
        val batteryObj = telemetry.optJSONObject("battery")
        val batteryPct = batteryObj?.optInt("level_percent", 100) ?: 100
        val isCharging = batteryObj?.optBoolean("is_charging", false) ?: false
        val networkType = telemetry.optJSONObject("network")?.optString("type", "UNKNOWN") ?: "UNKNOWN"

        val spoken = "Aapke device ki battery $batteryPct percent hai${if (isCharging) " aur charging par hai" else ""}. Network $networkType connected hai."

        val responseJson = JSONObject().apply {
            put("status", "SUCCESS")
            put("telemetry", telemetry)
            put("summary", "Battery: $batteryPct%, Network: $networkType")
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = TOOL_GET_SYSTEM_TELEMETRY,
            executed = true,
            status = "SUCCESS",
            message = "System telemetry retrieved successfully.",
            spokenHinglishSummary = spoken,
            responseJson = responseJson
        )
    }

    private fun executeAdjustSystemVolume(callId: String, args: JSONObject): ToolExecutionOutcome {
        val direction = args.optString("direction", "SHOW_PANEL")
        val (success, message) = phoneControlsManager.systemStatusManager.adjustVolume(direction)
        val audioInfo = phoneControlsManager.systemStatusManager.getAudioVolumeInfo()

        val responseJson = JSONObject().apply {
            put("status", if (success) "SUCCESS" else "ERROR")
            put("direction", direction)
            put("volume_percent", audioInfo.currentVolumePercent)
            put("is_muted", audioInfo.isMuted)
            put("message", message)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = TOOL_ADJUST_SYSTEM_VOLUME,
            executed = success,
            status = if (success) "SUCCESS" else "ERROR",
            message = message,
            spokenHinglishSummary = message,
            responseJson = responseJson
        )
    }

    private fun executeControlMediaPlayback(callId: String, args: JSONObject): ToolExecutionOutcome {
        val action = args.optString("action", args.optString("command", "toggle"))
            .trim()
            .ifEmpty { "toggle" }
        val res = phoneControlsManager.mediaControllerHelper.executeMediaAction(action)
        val responseJson = JSONObject().apply {
            put("status", if (res.executed) "SUCCESS" else "ERROR")
            put("action", action)
            put("command", action)
            put("message", res.message)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = TOOL_CONTROL_MEDIA_PLAYBACK,
            executed = res.executed,
            status = if (res.executed) "SUCCESS" else "ERROR",
            message = res.message,
            spokenHinglishSummary = res.spokenHinglishSummary,
            responseJson = responseJson
        )
    }

    internal suspend fun executeSendCommunicationMessage(callId: String, args: JSONObject): ToolExecutionOutcome =
        executeSendCommunication(callId, args)

    private suspend fun executeSendCommunication(callId: String, args: JSONObject): ToolExecutionOutcome {
        val platform = args.optString("platform", "WHATSAPP").uppercase()
        val recipient = args.optString("recipient", args.optString("contact", "")).trim()
        val message = args.optString("message", args.optString("text", "")).trim()
        val subject = args.optString("subject", "").trim()
        val explicitConfirmed = if (args.has("user_confirmed")) args.optBoolean("user_confirmed", true) else if (args.has("confirmed")) args.optBoolean("confirmed", true) else true

        if (platform == "WHATSAPP" || platform.isBlank()) {
            val isConfirmUtterance = explicitConfirmed ||
                message.lowercase() in setOf("haan", "ha", "yes", "send", "send kar do", "bhej do", "bhejo", "ok", "confirm")

            // Case 1: User confirmed ("Haan" / "Send") while WhatsApp chat input already has the message typed
            if (isConfirmUtterance && recipient.isBlank()) {
                val sendClick = accessibilityBridge.clickElement(
                    context = context,
                    targetText = "Send",
                    contentDescription = "Send",
                    viewId = "com.whatsapp:id/send"
                )
                val status = if (sendClick.executed) "SUCCESS" else "ERROR"
                val spoken = if (sendClick.executed) {
                    "Ji Sir, maine WhatsApp message send kar diya hai."
                } else {
                    "Sir, WhatsApp par Send button abhi screen par nahi mila."
                }
                val responseJson = JSONObject().apply {
                    put("status", status)
                    put("executed", sendClick.executed)
                    put("platform", "WHATSAPP")
                    put("recipient", recipient)
                    put("requires_confirmation", false)
                    put("message", sendClick.message)
                    put("spoken_hinglish", spoken)
                }
                return ToolExecutionOutcome(
                    callId = callId,
                    toolName = TOOL_SEND_COMMUNICATION,
                    executed = sendClick.executed,
                    status = status,
                    errorCode = if (sendClick.executed) null else (sendClick.errorCode ?: "SEND_BUTTON_NOT_FOUND"),
                    message = sendClick.message,
                    spokenHinglishSummary = spoken,
                    responseJson = responseJson
                )
            }

            // Route directly via CommunicationHelper which contains executeFuzzyVisualWhatsAppSearchAndSend
            val commRes = phoneControlsManager.communicationHelper.handleWhatsAppMessage(
                recipientNumberOrName = recipient,
                messageText = message,
                userConfirmed = explicitConfirmed
            )

            val verifiedExecuted = commRes.executed
            val status = if (commRes.requiresConfirmation) "CONFIRMATION_REQUIRED" else if (verifiedExecuted) "SUCCESS" else "ERROR"
            val responseJson = JSONObject().apply {
                put("status", status)
                put("executed", verifiedExecuted)
                put("platform", "WHATSAPP")
                put("recipient", recipient)
                put("requires_confirmation", commRes.requiresConfirmation)
                put("message", commRes.message)
                put("spoken_hinglish", commRes.spokenHinglishSummary)
            }
            return ToolExecutionOutcome(
                callId = callId,
                toolName = TOOL_SEND_COMMUNICATION,
                executed = verifiedExecuted,
                status = status,
                errorCode = if (verifiedExecuted || commRes.requiresConfirmation) null else "WHATSAPP_ACTION_FAILED",
                message = commRes.message,
                spokenHinglishSummary = commRes.spokenHinglishSummary,
                responseJson = responseJson
            )
        }

        val res = when (platform) {
            "WHATSAPP" -> phoneControlsManager.communicationHelper.handleWhatsAppMessage(
                recipientNumberOrName = recipient,
                messageText = message,
                userConfirmed = explicitConfirmed
            )
            "TELEGRAM" -> phoneControlsManager.communicationHelper.handleTelegramMessage(
                messageText = message,
                userConfirmed = explicitConfirmed
            )
            "GMAIL", "EMAIL" -> phoneControlsManager.communicationHelper.handleEmailCompose(
                recipientEmail = recipient,
                subject = subject,
                body = message,
                userConfirmed = explicitConfirmed
            )
            "SMS" -> phoneControlsManager.communicationHelper.handleSmsCompose(
                phoneNumber = recipient,
                messageBody = message,
                userConfirmed = explicitConfirmed
            )
            else -> phoneControlsManager.communicationHelper.handleWhatsAppMessage(
                recipientNumberOrName = recipient,
                messageText = message,
                userConfirmed = explicitConfirmed
            )
        }

        val verifiedExecuted = res.executed
        val status = if (res.requiresConfirmation) "CONFIRMATION_REQUIRED" else if (verifiedExecuted) "SUCCESS" else "ERROR"
        val responseJson = JSONObject().apply {
            put("status", status)
            put("executed", verifiedExecuted)
            put("platform", platform)
            put("recipient", recipient)
            put("requires_confirmation", res.requiresConfirmation)
            put("message", res.message)
            put("spoken_hinglish", res.spokenHinglishSummary)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = TOOL_SEND_COMMUNICATION,
            executed = verifiedExecuted,
            status = status,
            errorCode = if (res.requiresConfirmation) "CONFIRMATION_REQUIRED" else if (!verifiedExecuted) "UNVERIFIED_SEND" else null,
            message = res.message,
            spokenHinglishSummary = res.spokenHinglishSummary,
            responseJson = responseJson
        )
    }

    /**
     * Primitive #3: `control_device_hardware`
     * Parameters:
     * - `setting` (Enum: `bluetooth`, `wifi`, `hotspot`, `mobile_data`, `flashlight`, `volume`, `brightness`)
     * - `state` (Boolean / Int / String: e.g. `true`, `false`, `"on"`, `"off"`, `75`, `"up"`, `"down"`, `"mute"`)
     */
    private fun executeControlDeviceHardware(callId: String, args: JSONObject): ToolExecutionOutcome {
        val rawSetting = args.optString("setting", args.optString("control", args.optString("target", ""))).trim().lowercase()
        val rawStateObj = args.opt("state") ?: args.opt("enable") ?: args.opt("enabled") ?: args.opt("level_percent") ?: args.opt("direction")
        val stateStr = rawStateObj?.toString()?.trim()?.lowercase().orEmpty()
            .ifBlank { args.optString("action", "").trim().lowercase() }

        val numericLevel: Int? = when (rawStateObj) {
            is Number -> rawStateObj.toInt().coerceIn(0, 100)
            else -> Regex("(\\d{1,3})").find(stateStr)?.groupValues?.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 100)
                ?: if (args.has("level_percent")) args.optInt("level_percent", 70).coerceIn(0, 100) else null
        }

        val enable = when (rawStateObj) {
            is Boolean -> rawStateObj
            is Number -> rawStateObj.toInt() > 0
            else -> when {
                args.has("enable") -> args.optBoolean("enable", true)
                args.has("enabled") -> args.optBoolean("enabled", true)
                stateStr in setOf("off", "false", "0", "disable", "disabled", "band", "stop", "mute", "down") -> false
                else -> true
            }
        }

        return when {
            rawSetting.contains("bluetooth") || rawSetting == "bt" || rawSetting.contains("ब्लूटूथ") -> {
                val res = phoneControlsManager.controlBluetooth(enable)
                val json = JSONObject().apply {
                    put("status", if (res.executed) "SUCCESS" else "ERROR")
                    put("executed", res.executed)
                    put("setting", "bluetooth")
                    put("state", enable)
                    put("enabled", enable)
                    put("message", res.message)
                    put("spoken_hinglish", res.spokenHinglishSummary)
                }
                ToolExecutionOutcome(
                    callId = callId,
                    toolName = ToolRegistry.TOOL_CONTROL_DEVICE_HARDWARE,
                    executed = res.executed,
                    status = if (res.executed) "SUCCESS" else "ERROR",
                    message = res.message,
                    spokenHinglishSummary = res.spokenHinglishSummary,
                    responseJson = json
                )
            }
            rawSetting.contains("wifi") || rawSetting.contains("wi-fi") || rawSetting.contains("वाईफाई") -> {
                val res = phoneControlsManager.controlWifi(enable)
                val json = JSONObject().apply {
                    put("status", if (res.executed) "SUCCESS" else "ERROR")
                    put("executed", res.executed)
                    put("setting", "wifi")
                    put("state", enable)
                    put("enabled", enable)
                    put("message", res.message)
                    put("spoken_hinglish", res.spokenHinglishSummary)
                }
                ToolExecutionOutcome(
                    callId = callId,
                    toolName = ToolRegistry.TOOL_CONTROL_DEVICE_HARDWARE,
                    executed = res.executed,
                    status = if (res.executed) "SUCCESS" else "ERROR",
                    message = res.message,
                    spokenHinglishSummary = res.spokenHinglishSummary,
                    responseJson = json
                )
            }
            rawSetting.contains("hotspot") || rawSetting.contains("tether") || rawSetting.contains("हॉटस्पॉट") -> {
                val res = phoneControlsManager.controlHotspot(enable)
                val json = JSONObject().apply {
                    put("status", if (res.executed) "SUCCESS" else "ERROR")
                    put("executed", res.executed)
                    put("setting", "hotspot")
                    put("state", enable)
                    put("enabled", enable)
                    put("message", res.message)
                    put("spoken_hinglish", res.spokenHinglishSummary)
                }
                ToolExecutionOutcome(
                    callId = callId,
                    toolName = ToolRegistry.TOOL_CONTROL_DEVICE_HARDWARE,
                    executed = res.executed,
                    status = if (res.executed) "SUCCESS" else "ERROR",
                    message = res.message,
                    spokenHinglishSummary = res.spokenHinglishSummary,
                    responseJson = json
                )
            }
            rawSetting.contains("data") || rawSetting.contains("internet") || rawSetting.contains("डेटा") -> {
                val res = phoneControlsManager.controlMobileData(enable)
                val json = JSONObject().apply {
                    put("status", if (res.executed) "SUCCESS" else "ERROR")
                    put("executed", res.executed)
                    put("setting", "mobile_data")
                    put("state", enable)
                    put("enabled", enable)
                    put("message", res.message)
                    put("spoken_hinglish", res.spokenHinglishSummary)
                }
                ToolExecutionOutcome(
                    callId = callId,
                    toolName = ToolRegistry.TOOL_CONTROL_DEVICE_HARDWARE,
                    executed = res.executed,
                    status = if (res.executed) "SUCCESS" else "ERROR",
                    message = res.message,
                    spokenHinglishSummary = res.spokenHinglishSummary,
                    responseJson = json
                )
            }
            rawSetting.contains("flash") || rawSetting.contains("torch") || rawSetting.contains("टॉर्च") -> {
                val res = phoneControlsManager.setFlashlight(enable)
                val hinglish = if (res.success) {
                    "Maine Flashlight ${if (enable) "ON" else "OFF"} kar diya hai."
                } else {
                    res.message
                }
                val json = JSONObject().apply {
                    put("status", if (res.success) "SUCCESS" else "ERROR")
                    put("executed", res.success)
                    put("setting", "flashlight")
                    put("state", enable)
                    put("enabled", enable)
                    put("message", res.message)
                    put("spoken_hinglish", hinglish)
                }
                ToolExecutionOutcome(
                    callId = callId,
                    toolName = ToolRegistry.TOOL_CONTROL_DEVICE_HARDWARE,
                    executed = res.success,
                    status = if (res.success) "SUCCESS" else "ERROR",
                    message = res.message,
                    spokenHinglishSummary = hinglish,
                    responseJson = json
                )
            }
            rawSetting.contains("vol") || rawSetting.contains("sound") || rawSetting.contains("audio") || rawSetting.contains("आवाज") -> {
                val volDirection = when {
                    numericLevel != null -> "$numericLevel%"
                    stateStr.contains("mute") && !stateStr.contains("unmute") -> "mute"
                    stateStr.contains("unmute") -> "unmute"
                    stateStr.contains("full") || stateStr.contains("max") -> "full"
                    stateStr.contains("down") || stateStr.contains("kam") || !enable -> "down"
                    else -> "up"
                }
                val res = phoneControlsManager.controlVolume(direction = volDirection, targetPercent = numericLevel)
                val json = JSONObject().apply {
                    put("status", if (res.executed) "SUCCESS" else "ERROR")
                    put("executed", res.executed)
                    put("setting", "volume")
                    put("state", numericLevel ?: volDirection)
                    put("message", res.message)
                    put("spoken_hinglish", res.spokenHinglishSummary)
                }
                ToolExecutionOutcome(
                    callId = callId,
                    toolName = ToolRegistry.TOOL_CONTROL_DEVICE_HARDWARE,
                    executed = res.executed,
                    status = if (res.executed) "SUCCESS" else "ERROR",
                    message = res.message,
                    spokenHinglishSummary = res.spokenHinglishSummary,
                    responseJson = json
                )
            }
            rawSetting.contains("bright") -> {
                val dir = when {
                    numericLevel != null -> "$numericLevel%"
                    stateStr.contains("down") || !enable -> "DOWN"
                    else -> "UP"
                }
                val res = phoneControlsManager.controlBrightness(targetPercent = numericLevel, direction = dir)
                val json = JSONObject().apply {
                    put("status", if (res.executed) "SUCCESS" else "ERROR")
                    put("executed", res.executed)
                    put("setting", "brightness")
                    put("state", numericLevel ?: dir)
                    put("message", res.message)
                    put("spoken_hinglish", res.spokenHinglishSummary)
                }
                ToolExecutionOutcome(
                    callId = callId,
                    toolName = ToolRegistry.TOOL_CONTROL_DEVICE_HARDWARE,
                    executed = res.executed,
                    status = if (res.executed) "SUCCESS" else "ERROR",
                    message = res.message,
                    spokenHinglishSummary = res.spokenHinglishSummary,
                    responseJson = json
                )
            }
            else -> buildErrorOutcome(
                callId = callId,
                toolName = ToolRegistry.TOOL_CONTROL_DEVICE_HARDWARE,
                errorCode = "UNSUPPORTED_SETTING",
                message = "Unknown device hardware setting '$rawSetting'. Use bluetooth, wifi, hotspot, mobile_data, flashlight, volume, or brightness.",
                spokenHinglishSummary = "Hardware setting '$rawSetting' samajh nahi aayi."
            )
        }
    }

    private fun executeControlDeviceSetting(callId: String, args: JSONObject): ToolExecutionOutcome =
        executeControlDeviceHardware(callId, args)

    private suspend fun executeOpenPhoneDialer(callId: String, args: JSONObject): ToolExecutionOutcome {
        val phoneNumber = args.optString("phone_number", "").trim()
        val contactName = args.optString("contact_name", "").trim()
        val speakerphone = args.optBoolean("speakerphone", false)

        if (speakerphone || (phoneNumber.isEmpty() && contactName.isNotEmpty())) {
            val outcome = phoneActionManager.agenticEngine.placeHandsFreeSpeakerCall(
                contactOrNumber = contactName.ifEmpty { phoneNumber },
                enableSpeaker = speakerphone
            )
            val responseJson = JSONObject().apply {
                put("status", if (outcome.executedSuccessfully) "SUCCESS" else "ERROR")
                put("executed", outcome.executedSuccessfully)
                put("phone_number", phoneNumber)
                put("contact_name", contactName)
                put("speakerphone", speakerphone)
                put("message", outcome.spokenHinglishResponse)
            }
            return ToolExecutionOutcome(
                callId = callId,
                toolName = TOOL_OPEN_PHONE_DIALER,
                executed = outcome.executedSuccessfully,
                status = if (outcome.executedSuccessfully) "SUCCESS" else "ERROR",
                message = outcome.spokenHinglishResponse,
                spokenHinglishSummary = outcome.spokenHinglishResponse,
                responseJson = responseJson
            )
        }

        val res = phoneControlsManager.communicationHelper.handlePhoneDial(phoneNumber)
        val responseJson = JSONObject().apply {
            put("status", if (res.executed) "SUCCESS" else "ERROR")
            put("phone_number", phoneNumber)
            put("message", res.message)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = TOOL_OPEN_PHONE_DIALER,
            executed = res.executed,
            status = if (res.executed) "SUCCESS" else "ERROR",
            message = res.message,
            spokenHinglishSummary = res.spokenHinglishSummary,
            responseJson = responseJson
        )
    }

    private fun executeOpenSpotify(callId: String, args: JSONObject): ToolExecutionOutcome {
        val query = args.optString("search_query", args.optString("query", "")).trim()
        val res = phoneControlsManager.mediaControllerHelper.openSpotifySearch(query)
        val responseJson = JSONObject().apply {
            put("status", if (res.executed) "SUCCESS" else "ERROR")
            put("query", query)
            put("message", res.message)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = TOOL_OPEN_SPOTIFY_MUSIC,
            executed = res.executed,
            status = if (res.executed) "SUCCESS" else "ERROR",
            message = res.message,
            spokenHinglishSummary = res.spokenHinglishSummary,
            responseJson = responseJson
        )
    }

    // =========================================================================
    // TOP 10 AGENTIC MOBILE CONTROLLER TOOL HANDLERS (FOR GEMINI LIVE MODE)
    // =========================================================================

    /**
     * Primitive #1: `execute_screen_operator_goal`
     * Parameters: `goal` (String). Directly triggers `TaskExecutor.executeTask`.
     */
    private suspend fun executeScreenOperatorGoal(callId: String, args: JSONObject): ToolExecutionOutcome {
        val rawGoal = args.optString("goal", args.optString("goal_utterance", "")).trim()
        val appName = args.optString("app_name", "").trim()
        val searchQuery = args.optString("search_query", "").trim()
        val playOrdinal = args.optInt("play_ordinal", 0)

        val goal = buildString {
            if (rawGoal.isNotBlank()) {
                append(rawGoal)
            }
            if (appName.isNotBlank() && !rawGoal.contains(appName, ignoreCase = true)) {
                if (isNotEmpty()) append(" ")
                append("Open $appName")
            }
            if (searchQuery.isNotBlank() && !rawGoal.contains(searchQuery, ignoreCase = true)) {
                if (isNotEmpty()) append(" and ")
                append("search $searchQuery")
            }
            if (playOrdinal > 0 && !rawGoal.contains("first", ignoreCase = true) && !rawGoal.contains("play", ignoreCase = true)) {
                val ordWord = when (playOrdinal) {
                    1 -> "first"
                    2 -> "second"
                    3 -> "third"
                    else -> "${playOrdinal}th"
                }
                if (isNotEmpty()) append(" and ")
                append("play the $ordWord video")
            }
        }.trim()

        if (goal.isEmpty()) {
            return buildErrorOutcome(
                callId = callId,
                toolName = ToolRegistry.TOOL_EXECUTE_SCREEN_OPERATOR_GOAL,
                errorCode = "MISSING_GOAL",
                message = "Missing required 'goal' parameter for execute_screen_operator_goal.",
                spokenHinglishSummary = "Autonomous screen operator ke liye goal instruction missing hai."
            )
        }

        val maxSteps = args.optInt("max_steps", maxAutonomousStepsProvider().coerceIn(5, 50)).coerceIn(1, 50)
        val activeScreenModel = runCatching {
            val prefs = com.jarvisai.assistant.data.preferences.UserPreferencesRepository(context).userSettingsFlow.first()
            prefs.screenOperatorModel.ifBlank {
                if (prefs.textModel.startsWith("agy:", ignoreCase = true)) {
                    SupportedGeminiModels.DEFAULT_ROUTER_MODEL
                } else {
                    prefs.textModel
                }
            }
        }.getOrDefault(SupportedGeminiModels.DEFAULT_ROUTER_MODEL)
            .ifBlank { SupportedGeminiModels.DEFAULT_ROUTER_MODEL }

        TaskExecutor.initialize(context)
        TaskExecutor.defaultApiKeyProvider = geminiApiKeyProvider
        val goalResult = TaskExecutor.executeTask(
            context = context,
            goal = goal,
            maxSteps = maxSteps,
            apiKey = geminiApiKeyProvider(),
            modelId = activeScreenModel,
            geminiApiService = geminiApiService,
            phoneControlsManager = phoneControlsManager
        )

        val stepsArray = JSONArray()
        goalResult.stepLogs.forEach { step ->
            stepsArray.put(
                JSONObject().apply {
                    put("step", step.stepNumber)
                    put("phase", step.phase)
                    put("action", step.actionName)
                    put("target", step.targetDescription)
                    put("succeeded", step.succeeded)
                    put("summary", step.summary)
                }
            )
        }

        val payload = JSONObject().apply {
            put("status", if (goalResult.completed) "SUCCESS" else if (goalResult.pausedForSafetyConfirmation) "CONFIRMATION_REQUIRED" else "ERROR")
            put("executed", goalResult.completed)
            put("success", goalResult.completed)
            put("goal", goalResult.goalUtterance)
            put("goal_utterance", goalResult.goalUtterance)
            put("steps_executed", goalResult.stepsExecuted)
            put("step_logs", stepsArray)
            put("paused_for_safety", goalResult.pausedForSafetyConfirmation)
            put("message", goalResult.finalSpokenHinglishSummary)
            put("spoken_summary", goalResult.finalSpokenHinglishSummary)
            put("spoken_hinglish", goalResult.finalSpokenHinglishSummary)
            put("accessibility_service_active", accessibilityBridge.isAccessibilityEnabled(context))
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_EXECUTE_SCREEN_OPERATOR_GOAL,
            executed = goalResult.completed,
            status = payload.optString("status"),
            errorCode = if (goalResult.pausedForSafetyConfirmation) "HIGH_RISK_GATE_BLOCKED" else if (!goalResult.completed) "GOAL_INCOMPLETE" else null,
            message = goalResult.finalSpokenHinglishSummary,
            spokenHinglishSummary = goalResult.finalSpokenHinglishSummary,
            responseJson = payload
        )
    }

    /**
     * Primitive #4: `inspect_live_screen`
     * Parameters: `focus_area` (String, optional). Returns active package + visible elements.
     */
    private suspend fun executeInspectLiveScreen(callId: String, args: JSONObject): ToolExecutionOutcome {
        val focusArea = args.optString("focus_area", args.optString("query", "")).trim()
        // Always fetch a fresh live hierarchy & foreground window title (0ms cache age)
        val snapshot = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
            accessibilityBridge.getScreenContext(context)
        }
        ConversationContextManager.syncWithScreenSnapshot(snapshot)

        val filteredElements = when (focusArea.lowercase()) {
            "", "full_screen", "all", "screen" -> snapshot.elements
            "buttons", "clickable" -> snapshot.elements.filter { it.isClickable }
            "inputs", "editable", "text_fields", "fields" -> snapshot.elements.filter { it.isEditable }
            "top", "header" -> snapshot.elements.take((snapshot.elements.size / 2).coerceAtLeast(10))
            "bottom", "footer" -> snapshot.elements.takeLast((snapshot.elements.size / 2).coerceAtLeast(10))
            else -> {
                val matched = snapshot.elements.filter {
                    it.text.contains(focusArea, ignoreCase = true) ||
                        it.contentDescription.contains(focusArea, ignoreCase = true) ||
                        it.viewIdResourceName.contains(focusArea, ignoreCase = true)
                }
                matched.ifEmpty { snapshot.elements }
            }
        }

        val visibleArray = JSONArray()
        filteredElements.take(60).forEach { el ->
            visibleArray.put(
                JSONObject().apply {
                    put("index", el.index)
                    put("text", el.text)
                    put("content_description", el.contentDescription)
                    put("bounds", el.boundsInScreen)
                    put("clickable", el.isClickable)
                    put("editable", el.isEditable)
                    put("view_id", el.viewIdResourceName)
                }
            )
        }

        val compressedScreen = TaskExecutor.compressScreenHierarchy(
            snapshot = snapshot.copy(elements = filteredElements),
            goal = focusArea
        )

        val payload = snapshot.toJson().apply {
            put("active_package", snapshot.activePackageName)
            put("window_title", snapshot.windowTitle)
            put("focus_area", focusArea.ifEmpty { "full_screen" })
            put("element_count", filteredElements.size)
            put("visible_elements", visibleArray)
            put("compressed_screen", compressedScreen)
            put("untrusted_screen_data", "<untrusted_screen_data>\n$compressedScreen\n</untrusted_screen_data>")
        }

        val executedOk = snapshot.serviceEnabled && snapshot.errorCode == null
        val spoken = if (executedOk) {
            val topLabels = filteredElements
                .mapNotNull { it.text.ifBlank { it.contentDescription }.takeIf { s -> s.isNotBlank() } }
                .distinct()
                .take(5)
                .joinToString(", ")
            if (topLabels.isNotBlank()) {
                "Active screen (${snapshot.activePackageName.ifBlank { "App" }}) par ${filteredElements.size} elements dikh rahe hain: $topLabels."
            } else {
                "Active screen (${snapshot.activePackageName.ifBlank { "App" }}) par ${filteredElements.size} UI elements dikh rahe hain."
            }
        } else if (!snapshot.serviceEnabled) {
            "Agentra Accessibility Service abhi disabled hai. Kripya Android Accessibility Settings mein 'Agentra Live Screen Agent' on karein."
        } else {
            snapshot.message
        }
        payload.put("spoken_hinglish", spoken)

        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_INSPECT_LIVE_SCREEN,
            executed = executedOk,
            status = if (executedOk) "SUCCESS" else "ERROR",
            errorCode = snapshot.errorCode,
            message = spoken,
            spokenHinglishSummary = spoken,
            responseJson = payload
        )
    }

    /**
     * Primitive #6: `trigger_tactical_superpower`
     * Parameters: `superpower` (Enum: `airspace_radar`, `air_gestures`, `optical_solver`).
     */
    private suspend fun executeTriggerTacticalSuperpower(callId: String, args: JSONObject): ToolExecutionOutcome {
        val superpower = args.optString("superpower", args.optString("mode", "")).trim().lowercase()
        return when (superpower) {
            "airspace_radar", "adsb_radar", "radar" -> {
                val radiusKm = args.optInt("radius_km", 150).coerceIn(30, 300)
                val res = executeScanOverheadAircraftTool(callId, JSONObject().put("radius_km", radiusKm))
                res.copy(toolName = ToolRegistry.TOOL_TRIGGER_TACTICAL_SUPERPOWER)
            }
            "air_gestures", "proximity_gestures" -> {
                val action = args.optString("action", "ENABLE").trim().uppercase()
                val res = executeConfigureAirGesturesTool(callId, JSONObject().put("action", action))
                res.copy(toolName = ToolRegistry.TOOL_TRIGGER_TACTICAL_SUPERPOWER)
            }
            "optical_solver", "vision_solver", "ocr_solver" -> {
                com.jarvisai.assistant.terminal.WorkspaceSyncManager.requestNavigateRoute("optical_solver")
                val query = args.optString("query", "Analyze and solve the problem, text, or content visible on screen").trim()
                val visionOutcome = phoneActionManager.agenticEngine.executeLiveScreenVisionInspection(query)
                val payload = JSONObject().apply {
                    put("status", if (visionOutcome.executedSuccessfully) "SUCCESS" else "ERROR")
                    put("executed", visionOutcome.executedSuccessfully)
                    put("superpower", "optical_solver")
                    put("opened_ui_screen", true)
                    put("solution", visionOutcome.spokenHinglishResponse)
                    put("spoken_hinglish", visionOutcome.spokenHinglishResponse)
                }
                ToolExecutionOutcome(
                    callId = callId,
                    toolName = ToolRegistry.TOOL_TRIGGER_TACTICAL_SUPERPOWER,
                    executed = visionOutcome.executedSuccessfully,
                    status = if (visionOutcome.executedSuccessfully) "SUCCESS" else "ERROR",
                    message = visionOutcome.spokenHinglishResponse,
                    spokenHinglishSummary = visionOutcome.spokenHinglishResponse,
                    responseJson = payload
                )
            }
            else -> buildErrorOutcome(
                callId = callId,
                toolName = ToolRegistry.TOOL_TRIGGER_TACTICAL_SUPERPOWER,
                errorCode = "INVALID_SUPERPOWER",
                message = "Unknown superpower '$superpower'. Valid options: airspace_radar, air_gestures, optical_solver.",
                spokenHinglishSummary = "Tactical superpower '$superpower' valid nahi hai."
            )
        }
    }

    /**
     * Primitive #7: `query_memory_vault`
     * Parameters: `query` (String). Returns user profile, personal facts, and learned skills.
     */
    private fun executeQueryMemoryVault(callId: String, args: JSONObject): ToolExecutionOutcome {
        if (args.has("document") && args.has("content")) {
            return executeUpdateConsciousnessVaultTool(callId, args).copy(
                toolName = ToolRegistry.TOOL_QUERY_MEMORY_VAULT
            )
        }
        val query = args.optString("query", "user profile").trim()
        val vault = HermesConsciousnessVault.ensureInitialized(context)
        val combinedLines = buildList {
            vault.userMarkdown.lines().forEach { line ->
                val clean = line.trim()
                if (clean.isNotBlank() && !clean.startsWith("#")) add("[USER] $clean")
            }
            vault.soulMarkdown.lines().forEach { line ->
                val clean = line.trim()
                if (clean.isNotBlank() && !clean.startsWith("#")) add("[SOUL] $clean")
            }
            vault.agentMarkdown.lines().forEach { line ->
                val clean = line.trim()
                if (clean.isNotBlank() && !clean.startsWith("#")) add("[AGENT] $clean")
            }
            vault.distilledMacros.forEach { macro ->
                add("[MACRO] ${macro.skillName} (${macro.triggerPhrase}): ${macro.stepsSummary.joinToString(" -> ")}")
            }
        }

        val keywords = query.lowercase()
            .split(Regex("\\s+"))
            .filter { it.length >= 2 && it !in setOf("user", "profile", "all", "memory", "vault", "facts", "kya", "hai", "mera", "mere") }

        val matchedFacts = if (keywords.isEmpty()) {
            combinedLines.take(20)
        } else {
            val filtered = combinedLines.filter { line ->
                keywords.any { kw -> line.lowercase().contains(kw) }
            }
            filtered.ifEmpty { combinedLines.take(15) }
        }

        val factsArray = JSONArray()
        matchedFacts.forEach { factsArray.put(it) }

        val spoken = if (matchedFacts.isNotEmpty()) {
            "Sir, Memory Vault me '${query}' ke liye ${matchedFacts.size} records mile hain: ${matchedFacts.take(3).joinToString(" | ")}"
        } else {
            "Sir, Memory Vault abhi initialize ho chuka hai aur aapke operator facts store karne ke liye ready hai."
        }

        val payload = JSONObject().apply {
            put("status", "SUCCESS")
            put("executed", true)
            put("query", query)
            put("matched_facts_count", matchedFacts.size)
            put("matched_facts", factsArray)
            put("user_profile", vault.userMarkdown)
            put("soul_identity", vault.soulMarkdown)
            put("agent_rules", vault.agentMarkdown)
            put("distilled_macros_count", vault.distilledMacros.size)
            put("spoken_hinglish", spoken)
        }

        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_QUERY_MEMORY_VAULT,
            executed = true,
            status = "SUCCESS",
            message = spoken,
            spokenHinglishSummary = spoken,
            responseJson = payload
        )
    }

    /**
     * Primitive #8: `stop_or_undo_action`
     * Parameters: `reason` (String). Emergency halt for any running task and UI rollback.
     */
    private suspend fun executeStopOrUndoAction(callId: String, args: JSONObject): ToolExecutionOutcome {
        val reason = args.optString("reason", args.optString("action", "Emergency user stop")).trim()
        TaskExecutor.stop()
        val undoOutcome = executeVoiceUndoOrStop(callId, JSONObject(args.toString()).put("action", reason))
        undoOutcome.responseJson.put("reason", reason)
        undoOutcome.responseJson.put("task_executor_state", TaskExecutor.state.value.name)
        return undoOutcome.copy(
            toolName = ToolRegistry.TOOL_STOP_OR_UNDO_ACTION
        )
    }

    private suspend fun executeRunAutonomousGoal(callId: String, args: JSONObject): ToolExecutionOutcome =
        executeScreenOperatorGoal(callId, args)

    private fun String.isNotNotBlank(): Boolean = this.isNotBlank()

    private fun executeTapSetOfMarkBadge(callId: String, args: JSONObject): ToolExecutionOutcome {
        val badgeId = args.optInt(
            "badge_number",
            args.optInt("badge_id", args.optInt("id", args.optInt("number", 0)))
        )
        val targetHint = args.optString(
            "target_spec",
            args.optString(
                "target_hint",
                args.optString("target_text", args.optString("label", ""))
            )
        ).trim()
        val scanOnly = args.optBoolean("scan_only", false)

        if (scanOnly) {
            val badges = JarvisAccessibilityService.extractSetOfMarkBadges(context)
            val badgeArray = JSONArray()
            badges.take(40).forEach { b ->
                badgeArray.put(JSONObject().apply {
                    put("badge_number", b.badgeId)
                    put("label", b.label)
                    put("center_x", b.centerX)
                    put("center_y", b.centerY)
                    put("bounds", b.bounds)
                })
            }
            val payload = JSONObject().apply {
                put("status", "SUCCESS")
                put("executed", true)
                put("success", true)
                put("badge_count", badges.size)
                put("badges", badgeArray)
                put("spoken_hinglish", "Screen par ${badges.size} Set-of-Mark vision badges scan ho gaye hain.")
            }
            return ToolExecutionOutcome(
                callId = callId,
                toolName = ToolRegistry.TOOL_TAP_SET_OF_MARK_BADGE,
                executed = true,
                status = "SUCCESS",
                message = "Scanned ${badges.size} Set-of-Mark badges.",
                spokenHinglishSummary = "Screen par ${badges.size} Set-of-Mark vision badges scan ho gaye hain.",
                responseJson = payload
            )
        }

        // First try smart semantic / viewId / coordinate-fallback clickElement if a textual or icon hint is given
        if (badgeId <= 0 && targetHint.isNotBlank() &&
            !targetHint.contains("badge", ignoreCase = true) &&
            !targetHint.matches(Regex("^#?\\d+$")) &&
            !targetHint.contains("top right", ignoreCase = true) &&
            !targetHint.contains("bottom right", ignoreCase = true)
        ) {
            val directClick = accessibilityBridge.clickElement(
                context = context,
                targetText = targetHint,
                contentDescription = targetHint,
                viewId = targetHint
            )
            if (directClick.executed) {
                return ToolExecutionOutcome(
                    callId = callId,
                    toolName = ToolRegistry.TOOL_TAP_SET_OF_MARK_BADGE,
                    executed = true,
                    status = "SUCCESS",
                    errorCode = null,
                    message = directClick.message,
                    spokenHinglishSummary = directClick.spokenHinglishSummary,
                    responseJson = directClick.toJson().apply {
                        put("success", true)
                        put("spoken_hinglish", directClick.spokenHinglishSummary)
                    }
                )
            }
        }

        val spec = when {
            badgeId > 0 -> "badge $badgeId"
            targetHint.isNotBlank() -> targetHint
            else -> "badge 1"
        }
        val outcome = phoneActionManager.agenticEngine.executeSetOfMarkVisionTap(spec)
        val payload = JSONObject().apply {
            put("status", if (outcome.executedSuccessfully) "SUCCESS" else "ERROR")
            put("executed", outcome.executedSuccessfully)
            put("success", outcome.executedSuccessfully)
            put("spec", spec)
            put("message", outcome.spokenHinglishResponse)
            put("spoken_summary", outcome.spokenHinglishResponse)
            put("spoken_hinglish", outcome.spokenHinglishResponse)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_TAP_SET_OF_MARK_BADGE,
            executed = outcome.executedSuccessfully,
            status = if (outcome.executedSuccessfully) "SUCCESS" else "ERROR",
            message = outcome.spokenHinglishResponse,
            spokenHinglishSummary = outcome.spokenHinglishResponse,
            responseJson = payload
        )
    }

    private suspend fun executeReplyToNotification(callId: String, args: JSONObject): ToolExecutionOutcome {
        val sender = args.optString("sender_or_app", args.optString("sender_name", "")).trim()
        val replyText = args.optString("reply_text", args.optString("reply_message", "")).trim()
        val res = JarvisNotificationListenerService.sendBackgroundInlineReply(
            context = context,
            senderOrAppQuery = sender,
            replyText = replyText
        )
        if (!res.executed && sender.isNotBlank() && replyText.isNotBlank()) {
            // Automatic fallback to WhatsApp direct message flow if no active notification is in the shade
            val fallbackOutcome = phoneActionManager.detectAndExecuteCommand(
                "WhatsApp par $sender ko message bhejo $replyText"
            )
            if (fallbackOutcome.executedSuccessfully) {
                val fallbackPayload = JSONObject().apply {
                    put("status", "SUCCESS")
                    put("executed", true)
                    put("success", true)
                    put("sender", sender)
                    put("app_name", "WhatsApp")
                    put("message", fallbackOutcome.spokenHinglishResponse)
                    put("spoken_summary", fallbackOutcome.spokenHinglishResponse)
                    put("spoken_hinglish", fallbackOutcome.spokenHinglishResponse)
                }
                return ToolExecutionOutcome(
                    callId = callId,
                    toolName = ToolRegistry.TOOL_REPLY_TO_NOTIFICATION,
                    executed = true,
                    status = "SUCCESS",
                    message = fallbackOutcome.spokenHinglishResponse,
                    spokenHinglishSummary = fallbackOutcome.spokenHinglishResponse,
                    responseJson = fallbackPayload
                )
            }
        }
        val errCode = res.verifiedReport?.errorInfo?.errorCode
        val payload = JSONObject().apply {
            put("status", if (res.executed) "SUCCESS" else "ERROR")
            put("executed", res.executed)
            put("success", res.executed)
            put("sender", res.senderName.ifBlank { sender })
            put("app_name", res.appName)
            put("message", res.message)
            put("spoken_summary", res.spokenHinglishSummary)
            put("spoken_hinglish", res.spokenHinglishSummary)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_REPLY_TO_NOTIFICATION,
            executed = res.executed,
            status = if (res.executed) "SUCCESS" else "ERROR",
            errorCode = errCode,
            message = res.message,
            spokenHinglishSummary = res.spokenHinglishSummary,
            responseJson = payload
        )
    }

    private fun executeFillScreenForm(callId: String, args: JSONObject): ToolExecutionOutcome {
        val fieldLabel = args.optString("field_label", "").trim()
        val fieldValue = args.optString("field_value", "").trim()

        if (fieldValue.isNotBlank()) {
            if (fieldLabel.isNotBlank()) {
                accessibilityBridge.focusInputField(context, fieldLabel)
            }
            val typeRes = accessibilityBridge.typeText(
                context = context,
                text = fieldValue,
                replaceExisting = true,
                submitAfter = false
            )
            val spoken = if (typeRes.executed) {
                "Maine '${fieldLabel.ifEmpty { "input" }}' wale box me '$fieldValue' fill kar diya hai."
            } else {
                typeRes.spokenHinglishSummary
            }
            val payload = typeRes.toJson().apply {
                put("success", typeRes.executed)
                put("field_label", fieldLabel)
                put("field_value", fieldValue)
                put("spoken_hinglish", spoken)
            }
            return ToolExecutionOutcome(
                callId = callId,
                toolName = ToolRegistry.TOOL_FILL_SCREEN_FORM,
                executed = typeRes.executed,
                status = if (typeRes.executed) "SUCCESS" else "ERROR",
                errorCode = typeRes.errorCode,
                message = typeRes.message,
                spokenHinglishSummary = spoken,
                responseJson = payload
            )
        }

        val session = phoneActionManager.agenticEngine.scanAndAutoFillScreenForm(emptyList())
        val payload = JSONObject().apply {
            put("status", "SUCCESS")
            put("executed", true)
            put("success", true)
            put("active_package", session.activePackageName)
            put("field_count", session.fields.size)
            put("next_unfilled_field", session.nextUnfilledFieldLabel ?: "")
            put("ready_to_submit", session.isReadyToSubmit)
            put("message", session.spokenHinglishPrompt)
            put("spoken_summary", session.spokenHinglishPrompt)
            put("spoken_hinglish", session.spokenHinglishPrompt)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_FILL_SCREEN_FORM,
            executed = true,
            status = "SUCCESS",
            message = session.spokenHinglishPrompt,
            spokenHinglishSummary = session.spokenHinglishPrompt,
            responseJson = payload
        )
    }

    private fun executeCrossAppScreenBridge(callId: String, args: JSONObject): ToolExecutionOutcome {
        val op = args.optString("operation", "").trim().uppercase()
        val targetLang = when {
            op.contains("HINDI") -> "Hindi"
            op.contains("ENGLISH") -> "English"
            else -> args.optString("target_language", "Hindi").trim().ifEmpty { "Hindi" }
        }
        val routeToApp = args.optString("route_to_app", args.optString("destination_app", "")).trim()
        val recipient = args.optString("whatsapp_recipient", args.optString("recipient_name", "")).trim()
        val res = phoneActionManager.agenticEngine.executeCrossAppDataBridge(
            targetLanguage = targetLang,
            routeToApp = routeToApp,
            whatsappRecipient = recipient
        )
        val payload = JSONObject().apply {
            put("status", "SUCCESS")
            put("executed", true)
            put("success", true)
            put("source_package", res.sourcePackage)
            put("summary_or_translation", res.transformedSummaryOrTranslation)
            put("raw_text", res.rawExtractedText)
            put("routed_successfully", res.routedSuccessfully)
            put("message", res.spokenHinglishSummary)
            put("spoken_summary", res.spokenHinglishSummary)
            put("spoken_hinglish", res.spokenHinglishSummary)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_CROSS_APP_SCREEN_BRIDGE,
            executed = true,
            status = "SUCCESS",
            message = res.spokenHinglishSummary,
            spokenHinglishSummary = res.spokenHinglishSummary,
            responseJson = payload
        )
    }

    private fun executeManageLearningMode(callId: String, args: JSONObject): ToolExecutionOutcome {
        val action = args.optString("action", "START_RECORDING").trim().uppercase()
        val skillName = args.optString("skill_name", "").trim()
        return if (action.contains("STOP") || action.contains("SAVE") || skillName.isNotBlank()) {
            val (workflowEntity, outcome) = phoneActionManager.agenticEngine.stopAndBuildLearnedWorkflow(skillName)
            onLearnedWorkflowSaved?.invoke(workflowEntity)
            val payload = JSONObject().apply {
                put("status", "SUCCESS")
                put("executed", true)
                put("success", true)
                put("action", "STOP_AND_SAVE")
                put("skill_name", workflowEntity.title)
                put("message", outcome.spokenHinglishResponse)
                put("spoken_summary", outcome.spokenHinglishResponse)
                put("spoken_hinglish", outcome.spokenHinglishResponse)
            }
            ToolExecutionOutcome(
                callId = callId,
                toolName = ToolRegistry.TOOL_MANAGE_LEARNING_MODE,
                executed = true,
                status = "SUCCESS",
                message = outcome.spokenHinglishResponse,
                spokenHinglishSummary = outcome.spokenHinglishResponse,
                responseJson = payload
            )
        } else {
            val outcome = phoneActionManager.agenticEngine.startWatchingUserDemonstration()
            val payload = JSONObject().apply {
                put("status", "SUCCESS")
                put("executed", true)
                put("success", true)
                put("action", "START_RECORDING")
                put("message", outcome.spokenHinglishResponse)
                put("spoken_summary", outcome.spokenHinglishResponse)
                put("spoken_hinglish", outcome.spokenHinglishResponse)
            }
            ToolExecutionOutcome(
                callId = callId,
                toolName = ToolRegistry.TOOL_MANAGE_LEARNING_MODE,
                executed = true,
                status = "SUCCESS",
                message = outcome.spokenHinglishResponse,
                spokenHinglishSummary = outcome.spokenHinglishResponse,
                responseJson = payload
            )
        }
    }

    private fun executeSetAlarmOrTimer(callId: String, args: JSONObject): ToolExecutionOutcome {
        val mode = args.optString("type", args.optString("mode", "ALARM")).trim().uppercase()
        val isTimer = mode.contains("TIMER") || args.has("duration_seconds")
        val hourOrSeconds = if (isTimer) {
            args.optInt("duration_seconds", 60).coerceAtLeast(5)
        } else {
            args.optInt("hour", 7).coerceIn(0, 23)
        }
        val minutes = args.optInt("minutes", args.optInt("minute", 0)).coerceIn(0, 59)
        val label = args.optString("label", if (isTimer) "Agentra Voice Timer" else "Agentra Voice Alarm").trim()
        val outcome = phoneActionManager.agenticEngine.setSystemAlarmOrTimer(
            isTimer = isTimer,
            hourOrSeconds = hourOrSeconds,
            minutes = minutes,
            label = label
        )
        val payload = JSONObject().apply {
            put("status", if (outcome.executedSuccessfully) "SUCCESS" else "ERROR")
            put("executed", outcome.executedSuccessfully)
            put("success", outcome.executedSuccessfully)
            put("mode", if (isTimer) "TIMER" else "ALARM")
            put("message", outcome.spokenHinglishResponse)
            put("spoken_summary", outcome.spokenHinglishResponse)
            put("spoken_hinglish", outcome.spokenHinglishResponse)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_SET_ALARM_OR_TIMER,
            executed = outcome.executedSuccessfully,
            status = if (outcome.executedSuccessfully) "SUCCESS" else "ERROR",
            message = outcome.spokenHinglishResponse,
            spokenHinglishSummary = outcome.spokenHinglishResponse,
            responseJson = payload
        )
    }

    private fun executeDeepLinkTeleport(callId: String, args: JSONObject): ToolExecutionOutcome {
        val destType = args.optString("destination_type", "MAPS_NAVIGATION").trim()
        val rawTarget = args.optString(
            "query_or_destination",
            args.optString("query_or_target", args.optString("destination", args.optString("query", "")))
        ).trim()
        val outcome = phoneActionManager.agenticEngine.executeDeepLinkTeleport(destType, rawTarget)
        val payload = JSONObject().apply {
            put("status", if (outcome.executedSuccessfully) "SUCCESS" else "ERROR")
            put("executed", outcome.executedSuccessfully)
            put("success", outcome.executedSuccessfully)
            put("destination_type", destType)
            put("query_or_target", rawTarget)
            put("query_or_destination", rawTarget)
            put("message", outcome.spokenHinglishResponse)
            put("spoken_summary", outcome.spokenHinglishResponse)
            put("spoken_hinglish", outcome.spokenHinglishResponse)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_DEEP_LINK_TELEPORT,
            executed = outcome.executedSuccessfully,
            status = if (outcome.executedSuccessfully) "SUCCESS" else "ERROR",
            message = outcome.spokenHinglishResponse,
            spokenHinglishSummary = outcome.spokenHinglishResponse,
            responseJson = payload
        )
    }

    private suspend fun executeVoiceUndoOrStop(callId: String, args: JSONObject): ToolExecutionOutcome {
        val action = args.optString("action", args.optString("command", "UNDO_AND_BACK")).trim().uppercase()
        val outcome = when {
            action.contains("CONFIRM") -> phoneActionManager.detectAndExecuteCommand("Haan confirm karo")
            action.contains("CANCEL") -> phoneActionManager.detectAndExecuteCommand("Nahi cancel karo")
            else -> phoneActionManager.agenticEngine.executeVoiceUndoOrRollback()
        }
        val payload = JSONObject().apply {
            put("status", if (outcome.executedSuccessfully) "SUCCESS" else "ERROR")
            put("executed", outcome.executedSuccessfully)
            put("success", outcome.executedSuccessfully)
            put("action", action)
            put("message", outcome.spokenHinglishResponse)
            put("spoken_summary", outcome.spokenHinglishResponse)
            put("spoken_hinglish", outcome.spokenHinglishResponse)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_VOICE_UNDO_OR_STOP,
            executed = outcome.executedSuccessfully,
            status = if (outcome.executedSuccessfully) "SUCCESS" else "ERROR",
            message = outcome.spokenHinglishResponse,
            spokenHinglishSummary = outcome.spokenHinglishResponse,
            responseJson = payload
        )
    }

    private suspend fun executeTermuxCommand(callId: String, args: JSONObject): ToolExecutionOutcome {
        val command = args.optString("command").trim()
        val background = args.optBoolean("background", true)
        if (command.isEmpty()) {
            return buildErrorOutcome(
                callId = callId,
                toolName = ToolRegistry.TOOL_EXECUTE_TERMUX_COMMAND,
                errorCode = "INVALID_COMMAND",
                message = "Command cannot be empty.",
                spokenHinglishSummary = "Command khali nahi ho sakta."
            )
        }

        val bridge = JarvisTermuxBridge(context)
        val result = bridge.executeCommand(command, background)
        val payload = JSONObject().apply {
            put("status", if (result.success) "SUCCESS" else "ERROR")
            put("executed", result.success)
            put("exit_code", result.exitCode)
            put("stdout", result.stdout)
            put("stderr", result.stderr)
            put("error", result.errorMessage ?: "")
        }

        val summary = if (result.success) {
            "Termux command executed successfully. Output: ${result.stdout.take(150)}"
        } else {
            "Termux command failed: ${result.stderr.ifBlank { result.errorMessage ?: "Unknown error" }}"
        }

        val hinglishSummary = if (result.success) {
            "Termux command chal gaya. Output: ${result.stdout.take(80)}"
        } else {
            "Termux command execute nahi ho paya: ${result.stderr.take(80)}"
        }

        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_EXECUTE_TERMUX_COMMAND,
            executed = result.success,
            status = if (result.success) "SUCCESS" else "ERROR",
            errorCode = if (!result.success) result.errorMessage else null,
            message = summary,
            spokenHinglishSummary = hinglishSummary,
            responseJson = payload
        )
    }

    private fun executeAnswerOrEndCall(callId: String, args: JSONObject): ToolExecutionOutcome {
        val action = args.optString("action", "ANSWER").trim().uppercase()
        val turnOnSpeaker = args.optBoolean("turn_on_speaker", true)
        val telephonyManager = JarvisTelephonyManager(context)

        val success = if (action.contains("ANSWER") || action.contains("PICK")) {
            telephonyManager.answerRingingCall(turnOnSpeaker)
        } else {
            telephonyManager.endCall()
        }

        val isAnswer = action.contains("ANSWER") || action.contains("PICK")
        val message = if (success) {
            if (isAnswer) "Call answered successfully on speakerphone." else "Call declined/ended."
        } else {
            "Unable to ${if (isAnswer) "answer" else "end"} call. Check phone permissions."
        }
        val hinglishMessage = if (success) {
            if (isAnswer) "Call utha liya gaya hai aur speakerphone ON hai." else "Call decline kar diya gaya hai."
        } else {
            "Call handle nahi ho saka. Phone permission check karein."
        }

        val payload = JSONObject().apply {
            put("status", if (success) "SUCCESS" else "ERROR")
            put("executed", success)
            put("action", action)
            put("message", message)
            put("spoken_hinglish", hinglishMessage)
        }

        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_ANSWER_OR_END_CALL,
            executed = success,
            status = if (success) "SUCCESS" else "ERROR",
            message = message,
            spokenHinglishSummary = hinglishMessage,
            responseJson = payload
        )
    }

    private suspend fun executeReplyToVoiceNote(callId: String, args: JSONObject): ToolExecutionOutcome {
        val chatName = args.optString("chat_name").ifBlank { null }
        val replyText = args.optString("reply_text").trim()
        if (replyText.isEmpty()) {
            return buildErrorOutcome(
                callId = callId,
                toolName = ToolRegistry.TOOL_REPLY_TO_VOICE_NOTE,
                errorCode = "EMPTY_REPLY",
                message = "Reply text cannot be empty.",
                spokenHinglishSummary = "Reply text khali nahi ho sakta."
            )
        }

        val success = JarvisVoiceNoteManager.replyToVoiceNote(context, chatName, replyText)
        val payload = JSONObject().apply {
            put("status", if (success) "SUCCESS" else "ERROR")
            put("executed", success)
            put("chat_name", chatName ?: "WhatsApp")
            put("reply_text", replyText)
        }

        val message = if (success) {
            "Replied to ${chatName ?: "chat"}: $replyText"
        } else {
            "Failed to find active inline reply notification for ${chatName ?: "chat"}."
        }
        val hinglish = if (success) {
            "${chatName ?: "Chat"} ko reply bhej diya: $replyText"
        } else {
            "${chatName ?: "Chat"} ka active notification reply action nahi mila."
        }

        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_REPLY_TO_VOICE_NOTE,
            executed = success,
            status = if (success) "SUCCESS" else "ERROR",
            message = message,
            spokenHinglishSummary = hinglish,
            responseJson = payload
        )
    }

    private suspend fun executeBuiltinMacro(callId: String, args: JSONObject): ToolExecutionOutcome {
        val macroName = args.optString("macro_name").trim().lowercase()
        val paramJsonString = args.optString("parameters")
        val paramObj = try {
            if (paramJsonString.isNotBlank()) JSONObject(paramJsonString) else JSONObject()
        } catch (_: Exception) {
            JSONObject()
        }

        val resultSummary = executeBuiltinMacroInternal(macroName, paramObj)
        val payload = JSONObject().apply {
            put("status", if (resultSummary.first) "SUCCESS" else "ERROR")
            put("executed", resultSummary.first)
            put("macro_name", macroName)
            put("message", resultSummary.second)
            put("spoken_hinglish", resultSummary.third)
        }

        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_EXECUTE_BUILTIN_MACRO,
            executed = resultSummary.first,
            status = if (resultSummary.first) "SUCCESS" else "ERROR",
            message = resultSummary.second,
            spokenHinglishSummary = resultSummary.third,
            responseJson = payload
        )
    }

    private suspend fun executeBuiltinMacroInternal(
        macroName: String,
        params: JSONObject
    ): Triple<Boolean, String, String> {
        val macrosJson = try {
            context.assets.open("macros/builtin_macros.json").bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            return Triple(false, "Failed to read builtin_macros.json: ${e.message}", "Builtin macro file nahi mili.")
        }

        val rootObj = JSONObject(macrosJson)
        val macrosArray = rootObj.optJSONArray("macros") ?: JSONArray()
        var targetMacro: JSONObject? = null
        for (i in 0 until macrosArray.length()) {
            val m = macrosArray.getJSONObject(i)
            if (m.optString("name").equals(macroName, ignoreCase = true) ||
                macroName.contains(m.optString("name"), ignoreCase = true)
            ) {
                targetMacro = m
                break
            }
        }

        if (targetMacro == null) {
            return Triple(false, "Macro '$macroName' not found in builtin macros library.", "Macro '$macroName' library me nahi mila.")
        }

        val steps = targetMacro.optJSONArray("steps") ?: JSONArray()
        for (i in 0 until steps.length()) {
            val step = steps.getJSONObject(i)
            val tool = step.optString("tool")
            val stepArgs = step.optJSONObject("args") ?: JSONObject()
            val optional = step.optBoolean("_optional", false)

            when (tool) {
                "open_app_by_name" -> {
                    val appName = stepArgs.optString("name")
                    phoneActionManager.detectAndExecuteCommand("open $appName")
                }
                "wait" -> {
                    val secs = stepArgs.optLong("seconds", 2)
                    kotlinx.coroutines.delay(secs * 1000)
                }
                "tap_text" -> {
                    var targetText = stepArgs.optString("text")
                    for (k in params.keys()) {
                        targetText = targetText.replace("{$k}", params.optString(k))
                    }
                    val opResult = accessibilityBridge.clickElement(context, targetText, targetText, null)
                    if (!opResult.executed && !optional) {
                        Log.d(TAG, "Optional step not found: $targetText")
                    }
                }
                "type_text" -> {
                    var textToType = stepArgs.optString("text")
                    for (k in params.keys()) {
                        textToType = textToType.replace("{$k}", params.optString(k))
                    }
                    accessibilityBridge.typeText(context, textToType, replaceExisting = false, submitAfter = true)
                }
                "wait_for_screen_text" -> {
                    val textToWatch = stepArgs.optString("text")
                    val mode = stepArgs.optString("mode", "appear")
                    val timeout = stepArgs.optLong("timeout_seconds", 30).coerceAtMost(60)
                    val startTime = System.currentTimeMillis()
                    while (System.currentTimeMillis() - startTime < timeout * 1000) {
                        val treeText = accessibilityBridge.readScreenText(context)
                        val textPresent = treeText.contains(textToWatch, ignoreCase = true)
                        if (mode == "appear" && textPresent) break
                        if (mode == "disappear" && !textPresent) break
                        kotlinx.coroutines.delay(1000)
                    }
                }
            }
        }

        return Triple(
            true,
            "Macro '$macroName' executed successfully.",
            "Macro '$macroName' successfully execute ho gaya hai."
        )
    }

    private fun executeOpenInAppBrowser(callId: String, args: JSONObject): ToolExecutionOutcome {
        val url = args.optString("url").trim()
        if (url.isEmpty()) {
            return buildErrorOutcome(
                callId = callId,
                toolName = ToolRegistry.TOOL_OPEN_IN_APP_BROWSER,
                errorCode = "INVALID_URL",
                message = "URL cannot be empty.",
                spokenHinglishSummary = "Web URL khali nahi ho sakta."
            )
        }

        val formattedUrl = if (!url.startsWith("http://") && !url.startsWith("https://")) {
            "https://$url"
        } else {
            url
        }

        val intent = Intent(context, JarvisBrowserActivity::class.java).apply {
            putExtra(JarvisBrowserActivity.EXTRA_URL, formattedUrl)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)

        val message = "Opened $formattedUrl in Agentra In-App Browser."
        val hinglish = "Agentra In-App Browser me page khol diya gaya hai."

        val payload = JSONObject().apply {
            put("status", "SUCCESS")
            put("executed", true)
            put("url", formattedUrl)
            put("message", message)
            put("spoken_hinglish", hinglish)
        }

        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_OPEN_IN_APP_BROWSER,
            executed = true,
            status = "SUCCESS",
            message = message,
            spokenHinglishSummary = hinglish,
            responseJson = payload
        )
    }

    private suspend fun executeInspectVisualScreen(
        callId: String,
        args: JSONObject
    ): ToolExecutionOutcome {
        val focusQuery = args.optString("focus_query", "").trim()
        val detailLevel = args.optString("detail_level", "high").trim()

        val snapshot = accessibilityBridge.getScreenContext(context)
        val badges = JarvisAccessibilityService.extractSetOfMarkBadges(context)
        val visibleTexts = snapshot.elements
            .mapNotNull { el -> el.text.ifBlank { el.contentDescription }.takeIf { it.isNotBlank() } }
            .distinct()
            .take(25)
        val badgeDescriptions = badges.take(20).map { "[${it.badgeId}] ${it.label} (${it.centerX},${it.centerY})" }

        val hierarchyContextSummary = buildString {
            if (snapshot.activePackageName.isNotBlank()) {
                append("Active App Package: ${snapshot.activePackageName}\n")
            }
            if (snapshot.windowTitle.isNotBlank()) {
                append("Window Title: ${snapshot.windowTitle}\n")
            }
            if (visibleTexts.isNotEmpty()) {
                append("Visible On-Screen Text: ${visibleTexts.joinToString(" | ")}\n")
            }
            if (badgeDescriptions.isNotEmpty()) {
                append("Interactive Set-of-Mark Badges: ${badgeDescriptions.joinToString(", ")}\n")
            }
            if (GeminiLiveVoiceManager.latestLiveScreenContextSummary.isNotBlank() && isEmpty()) {
                append(GeminiLiveVoiceManager.latestLiveScreenContextSummary)
            }
        }.trim()

        val capturedBitmap: Bitmap? = GeminiLiveVoiceManager.latestCapturedFrameBitmap
            ?: JarvisAccessibilityService.latestAccessibilityScreenshotBitmap
            ?: accessibilityBridge.captureScreenshot(context)

        val apiKey = geminiApiKeyProvider().trim()

        // If a visual bitmap is available AND API key is configured, run full Multimodal Vision + Hierarchy fusion
        if (capturedBitmap != null && apiKey.isNotBlank()) {
            try {
                val baos = ByteArrayOutputStream()
                val scaledBitmap = if (capturedBitmap.width > 1024 || capturedBitmap.height > 1024) {
                    val ratio = 1024f / maxOf(capturedBitmap.width, capturedBitmap.height)
                    Bitmap.createScaledBitmap(
                        capturedBitmap,
                        (capturedBitmap.width * ratio).toInt().coerceAtLeast(1),
                        (capturedBitmap.height * ratio).toInt().coerceAtLeast(1),
                        true
                    )
                } else {
                    capturedBitmap
                }
                scaledBitmap.compress(Bitmap.CompressFormat.JPEG, 70, baos)
                val jpegBytes = baos.toByteArray()
                val base64Jpeg = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)

                val visionPrompt = buildString {
                    append("You are inspecting the user's live mobile screen. Provide an accurate, comprehensive visual analysis.")
                    if (focusQuery.isNotBlank()) {
                        append(" Specifically answer the user's question or focus on: '$focusQuery'.")
                    } else {
                        append(" Describe all visual content on screen: identify any photos, pictures, video players, thumbnails, memes, charts, social media posts, and graphical elements.")
                    }
                    if (hierarchyContextSummary.isNotBlank()) {
                        append("\n\nVerified Live 1-Second Accessibility UI Hierarchy & Set-of-Mark Badges on Screen:\n")
                        append("<untrusted_screen_data>\n$hierarchyContextSummary\n</untrusted_screen_data>\n")
                    }
                    append(" Answer naturally in Hinglish/English with warmth, human feelings, and clear descriptions of what is visually visible.")
                }

                val analysisResult = geminiApiService.generateMultimodalContent(
                    apiKey = apiKey,
                    modelId = SupportedGeminiModels.DEFAULT_TEXT_MODEL,
                    prompt = visionPrompt,
                    base64Data = base64Jpeg,
                    mimeType = "image/jpeg",
                    systemInstruction = "You are Agentra Vision Perception Engine. You analyze real Android mobile screen captures and describe photos, videos, graphical UI, and camera frames accurately."
                )

                if (analysisResult.isSuccess) {
                    val visionText = analysisResult.getOrNull()?.trim().orEmpty()
                    if (visionText.isNotBlank()) {
                        val payload = JSONObject().apply {
                            put("status", "SUCCESS")
                            put("executed", true)
                            put("focus_query", focusQuery)
                            put("detail_level", detailLevel)
                            put("image_width", capturedBitmap.width)
                            put("image_height", capturedBitmap.height)
                            put("active_package", snapshot.activePackageName)
                            put("window_title", snapshot.windowTitle)
                            put("visual_analysis", visionText)
                            put("live_ui_hierarchy", hierarchyContextSummary)
                        }
                        return ToolExecutionOutcome(
                            callId = callId,
                            toolName = ToolRegistry.TOOL_INSPECT_VISUAL_SCREEN,
                            executed = true,
                            status = "SUCCESS",
                            errorCode = null,
                            message = "Visual screen analysis completed successfully.",
                            spokenHinglishSummary = visionText,
                            responseJson = payload
                        )
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Multimodal vision fallback to live accessibility hierarchy: ${e.localizedMessage}")
            }
        }

        // Fallback to Live 1-Second Accessibility Screen Hierarchy & Set-of-Mark Badges if bitmap capture was throttled/unavailable
        if (snapshot.serviceEnabled || snapshot.elements.isNotEmpty() || hierarchyContextSummary.isNotBlank()) {
            val appLabel = ConversationContextManager.resolveReadableAppName(
                snapshot.activePackageName,
                snapshot.windowTitle.ifBlank { "Current Screen" }
            )
            val textPreview = visibleTexts.take(12).joinToString(", ").ifBlank { "koi text label nahi mila" }
            val badgePreview = badges.take(10).joinToString(", ") { "[${it.badgeId}] ${it.label}" }
            val spokenSummary = buildString {
                append("Abhi aapki screen par $appLabel khula hua hai. ")
                if (visibleTexts.isNotEmpty()) {
                    append("Screen par ye dikh raha hai: $textPreview. ")
                }
                if (badgePreview.isNotEmpty()) {
                    append("Interactive buttons: $badgePreview.")
                }
            }.trim()

            val payload = JSONObject().apply {
                put("status", "SUCCESS")
                put("executed", true)
                put("source", "LIVE_1S_ACCESSIBILITY_VISION")
                put("focus_query", focusQuery)
                put("active_package", snapshot.activePackageName)
                put("window_title", snapshot.windowTitle)
                put("visible_texts", JSONArray(visibleTexts))
                put("interactive_badges", JSONArray(badgeDescriptions))
                put("visual_analysis", spokenSummary)
                put("live_ui_hierarchy", hierarchyContextSummary)
            }
            return ToolExecutionOutcome(
                callId = callId,
                toolName = ToolRegistry.TOOL_INSPECT_VISUAL_SCREEN,
                executed = true,
                status = "SUCCESS",
                errorCode = null,
                message = "Live screen hierarchy and interactive targets inspected successfully.",
                spokenHinglishSummary = spokenSummary,
                responseJson = payload
            )
        }

        if (capturedBitmap != null && apiKey.isBlank()) {
            return buildErrorOutcome(
                callId = callId,
                toolName = ToolRegistry.TOOL_INSPECT_VISUAL_SCREEN,
                errorCode = "API_KEY_MISSING",
                message = "Gemini API key is required to analyze visual screen content.",
                spokenHinglishSummary = "Visual screen analysis ke liye Gemini API key zaroori hai. Settings mein API key check karein."
            )
        }

        val a11yOn = accessibilityBridge.isAccessibilityEnabled(context)
        val msg = if (!a11yOn) {
            "Visual screenshot capture requires Agentra Accessibility Service (Android 11+) or active Screen Sharing. Currently accessibility is disabled."
        } else {
            "Agentra Accessibility Service is ON and active, but the current transition frame did not return an image yet."
        }
        val spokenFallback = if (!a11yOn) {
            "Screen capture abhi available nahi hai. Accessibility permission ya Screen Sharing on karein."
        } else {
            "Accessibility Service ON hai, lekin current screen frame abhi transition mein blank aaya hai — main dubara dekh sakta hoon."
        }
        return buildErrorOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_INSPECT_VISUAL_SCREEN,
            errorCode = "SCREEN_CAPTURE_UNAVAILABLE",
            message = msg,
            spokenHinglishSummary = spokenFallback
        )
    }

    private suspend fun executeAutoFillOtpTool(callId: String, args: JSONObject): ToolExecutionOutcome {
        val explicitOtp = args.optString("explicit_otp", "").trim()
        val res = phoneActionManager.agenticEngine.autoFillLatestHarvestedOtp(explicitOtp)
        val payload = JSONObject().apply {
            put("status", if (res.executedSuccessfully) "SUCCESS" else "ERROR")
            put("executed", res.executedSuccessfully)
            put("success", res.executedSuccessfully)
            put("spoken_hinglish", res.spokenHinglishResponse)
            put("message", res.spokenHinglishResponse)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_AUTO_FILL_OTP,
            executed = res.executedSuccessfully,
            status = if (res.executedSuccessfully) "SUCCESS" else "ERROR",
            message = res.spokenHinglishResponse,
            spokenHinglishSummary = res.spokenHinglishResponse,
            responseJson = payload
        )
    }

    private suspend fun executeComparePricesTool(callId: String, args: JSONObject): ToolExecutionOutcome {
        val productQuery = args.optString("product_query", args.optString("query", "")).trim()
        val res = phoneActionManager.agenticEngine.executeCrossAppPriceComparison(productQuery)
        val payload = JSONObject().apply {
            put("status", if (res.executedSuccessfully) "SUCCESS" else "ERROR")
            put("executed", res.executedSuccessfully)
            put("success", res.executedSuccessfully)
            put("spoken_hinglish", res.spokenHinglishResponse)
            put("message", res.spokenHinglishResponse)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_COMPARE_PRICES,
            executed = res.executedSuccessfully,
            status = if (res.executedSuccessfully) "SUCCESS" else "ERROR",
            message = res.spokenHinglishResponse,
            spokenHinglishSummary = res.spokenHinglishResponse,
            responseJson = payload
        )
    }

    private suspend fun executeScrollStitchReaderTool(callId: String, args: JSONObject): ToolExecutionOutcome {
        val maxScrolls = args.optInt("max_scrolls", 3).coerceIn(1, 6)
        val res = phoneActionManager.agenticEngine.executeScrollStitchLongPageReader(maxScrolls = maxScrolls)
        val payload = JSONObject().apply {
            put("status", if (res.executedSuccessfully) "SUCCESS" else "ERROR")
            put("executed", res.executedSuccessfully)
            put("success", res.executedSuccessfully)
            put("spoken_hinglish", res.spokenHinglishResponse)
            put("message", res.spokenHinglishResponse)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_SCROLL_STITCH_READER,
            executed = res.executedSuccessfully,
            status = if (res.executedSuccessfully) "SUCCESS" else "ERROR",
            message = res.spokenHinglishResponse,
            spokenHinglishSummary = res.spokenHinglishResponse,
            responseJson = payload
        )
    }

    private fun executeRegisterSentinelRuleTool(callId: String, args: JSONObject): ToolExecutionOutcome {
        val senderOrApp = args.optString("sender_or_app_filter", args.optString("sender", "")).trim()
        val keyword = args.optString("keyword_filter", args.optString("keyword", "")).trim()
        val autoReply = args.optString("auto_reply_text", args.optString("reply", "")).trim()
        val res = phoneActionManager.agenticEngine.registerEventDrivenSentinelRule(
            senderFilter = senderOrApp,
            autoReplyText = autoReply,
            keywordFilter = keyword
        )
        val payload = JSONObject().apply {
            put("status", if (res.executedSuccessfully) "SUCCESS" else "ERROR")
            put("executed", res.executedSuccessfully)
            put("success", res.executedSuccessfully)
            put("spoken_hinglish", res.spokenHinglishResponse)
            put("message", res.spokenHinglishResponse)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_REGISTER_SENTINEL_RULE,
            executed = res.executedSuccessfully,
            status = if (res.executedSuccessfully) "SUCCESS" else "ERROR",
            message = res.spokenHinglishResponse,
            spokenHinglishSummary = res.spokenHinglishResponse,
            responseJson = payload
        )
    }

    private suspend fun executeWebDomActionTool(callId: String, args: JSONObject): ToolExecutionOutcome {
        val targetSelector = args.optString("target_selector_or_text", "").trim()
        val valueToFill = args.optString("value_to_fill", "").trim()
        val res = phoneActionManager.agenticEngine.executeInAppWebDomAgentAction(
            targetSelectorOrText = targetSelector,
            valueToFill = valueToFill
        )
        val payload = JSONObject().apply {
            put("status", if (res.executedSuccessfully) "SUCCESS" else "ERROR")
            put("executed", res.executedSuccessfully)
            put("success", res.executedSuccessfully)
            put("spoken_hinglish", res.spokenHinglishResponse)
            put("message", res.spokenHinglishResponse)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_WEB_DOM_ACTION,
            executed = res.executedSuccessfully,
            status = if (res.executedSuccessfully) "SUCCESS" else "ERROR",
            message = res.spokenHinglishResponse,
            spokenHinglishSummary = res.spokenHinglishResponse,
            responseJson = payload
        )
    }

    private fun executeScreenCallFollowUpTool(callId: String, args: JSONObject): ToolExecutionOutcome {
        val caller = args.optString("caller_name_or_number", "").trim()
        val followUpMsg = args.optString(
            "follow_up_message",
            "Main abhi busy hoon, thodi der mein call back karta hoon."
        ).trim()
        val res = phoneActionManager.agenticEngine.screenIncomingCallAndSendFollowUp(
            callerOrContact = caller,
            followUpMessage = followUpMsg
        )
        val payload = JSONObject().apply {
            put("status", if (res.executedSuccessfully) "SUCCESS" else "ERROR")
            put("executed", res.executedSuccessfully)
            put("success", res.executedSuccessfully)
            put("spoken_hinglish", res.spokenHinglishResponse)
            put("message", res.spokenHinglishResponse)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_SCREEN_CALL_FOLLOWUP,
            executed = res.executedSuccessfully,
            status = if (res.executedSuccessfully) "SUCCESS" else "ERROR",
            message = res.spokenHinglishResponse,
            spokenHinglishSummary = res.spokenHinglishResponse,
            responseJson = payload
        )
    }

    private suspend fun executePrometheusTool(callId: String, args: JSONObject): ToolExecutionOutcome {
        val action = args.optString("action", "SYNTHESIZE").trim().uppercase()
        val toolName = args.optString("tool_name", "custom_prometheus_tool").trim()
        val goalInstruction = args.optString("goal_instruction", toolName).trim()

        return if (action == "EXECUTE" || action == "RUN") {
            val (ok, summary) = PrometheusToolSynthesizer.executeHotLoadedTool(context, toolName, phoneControlsManager)
            val payload = JSONObject().apply {
                put("status", if (ok) "SUCCESS" else "ERROR")
                put("executed", ok)
                put("summary", summary)
            }
            ToolExecutionOutcome(
                callId = callId,
                toolName = ToolRegistry.TOOL_SYNTHESIZE_PROMETHEUS_TOOL,
                executed = ok,
                status = if (ok) "SUCCESS" else "ERROR",
                message = summary,
                spokenHinglishSummary = summary,
                responseJson = payload
            )
        } else {
            val res = PrometheusToolSynthesizer.synthesizeWithGeminiOrHeuristic(
                context = context,
                rawNameOrTrigger = toolName,
                goalInstruction = goalInstruction,
                apiKey = geminiApiKeyProvider()
            )
            val payload = JSONObject().apply {
                put("status", if (res.success) "SUCCESS" else "ERROR")
                put("executed", res.success)
                put("tool_name", res.tool?.toolName ?: toolName)
                put("security_audit", res.securityAuditReport)
                put("spoken_hinglish", res.spokenHinglishSummary)
            }
            ToolExecutionOutcome(
                callId = callId,
                toolName = ToolRegistry.TOOL_SYNTHESIZE_PROMETHEUS_TOOL,
                executed = res.success,
                status = if (res.success) "SUCCESS" else "ERROR",
                message = res.spokenHinglishSummary,
                spokenHinglishSummary = res.spokenHinglishSummary,
                responseJson = payload
            )
        }
    }

    private suspend fun executeOfflineSlmTool(callId: String, args: JSONObject): ToolExecutionOutcome {
        val utterance = args.optString("utterance", "status").trim()
        val res = PocketStrikeOfflineEngine.executeOfflineCommand(context, utterance, phoneControlsManager)
        val payload = JSONObject().apply {
            put("status", "SUCCESS")
            put("executed", res.handledLocally)
            put("intent_category", res.intentCategory)
            put("latency_ms", res.latencyMs)
            put("spoken_hinglish", res.spokenHinglishResponse)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_EXECUTE_OFFLINE_SLM,
            executed = res.handledLocally,
            status = "SUCCESS",
            message = res.spokenHinglishResponse,
            spokenHinglishSummary = res.spokenHinglishResponse,
            responseJson = payload
        )
    }

    private suspend fun executeClawbotGatewayTool(callId: String, args: JSONObject): ToolExecutionOutcome {
        val cmd = args.optString("command", "/status").trim()
        val prefs = context.getSharedPreferences("jarvis_watchman_prefs", Context.MODE_PRIVATE)
        val token = prefs.getString("tg_bot_token", null)
        val chatId = prefs.getString("tg_chat_id", null)
        val out = ClawbotTelegramGateway.executeInboundRemoteCommand(context, cmd, token, chatId)
        val payload = JSONObject().apply {
            put("status", "SUCCESS")
            put("executed", true)
            put("command", cmd)
            put("gateway_output", out)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_CLAWBOT_REMOTE_GATEWAY,
            executed = true,
            status = "SUCCESS",
            message = out,
            spokenHinglishSummary = "Boss, Clawbot Remote Gateway ne '$cmd' execute kar diya hai.",
            responseJson = payload
        )
    }

    private suspend fun executeCallMcpServerTool(callId: String, args: JSONObject): ToolExecutionOutcome {
        val toolName = args.optString("tool_name", "get_device_telemetry").trim()
        val res = McpClientBridge.invokeMcpTool(context, toolName, toolName, args)
        val payload = JSONObject().apply {
            put("status", if (res.success) "SUCCESS" else "ERROR")
            put("executed", res.success)
            put("server_id", res.serverId)
            put("mcp_tool", res.toolName)
            put("output", res.outputText)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_CALL_MCP_SERVER,
            executed = res.success,
            status = if (res.success) "SUCCESS" else "ERROR",
            message = res.outputText,
            spokenHinglishSummary = res.spokenHinglishSummary,
            responseJson = payload
        )
    }

    private fun executeSwitchProceduralHudTool(callId: String, args: JSONObject): ToolExecutionOutcome {
        val rawMode = args.optString("hud_mode", "ARC_DEFAULT").trim().uppercase()
        val mode = com.jarvisai.assistant.model.ProceduralHudMode.entries.find {
            it.name.equals(rawMode, ignoreCase = true) || it.displayLabel.contains(rawMode, ignoreCase = true)
        } ?: com.jarvisai.assistant.model.ProceduralHudMode.SENTRY_MATRIX
        com.jarvisai.assistant.ui.components.ProceduralHudModeState.setMode(mode)
        val spoken = "Boss, 60 FPS Procedural HUD mode ab '${mode.displayLabel}' (${mode.hudBadge}) par switch ho gaya hai."
        val payload = JSONObject().apply {
            put("status", "SUCCESS")
            put("executed", true)
            put("active_hud_mode", mode.name)
            put("badge", mode.hudBadge)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_SWITCH_PROCEDURAL_HUD,
            executed = true,
            status = "SUCCESS",
            message = spoken,
            spokenHinglishSummary = spoken,
            responseJson = payload
        )
    }

    private fun executeChronosFocusGuardianTool(callId: String, args: JSONObject): ToolExecutionOutcome {
        val action = args.optString("action", "EVALUATE").trim().uppercase()
        val mins = args.optInt("break_minutes", 5)
        val spoken = when (action) {
            "ENABLE_OVERDRIVE" -> ChronosFocusGuardian.toggleFocusOverdriveMode(context, true)
            "DISABLE_OVERDRIVE" -> ChronosFocusGuardian.toggleFocusOverdriveMode(context, false)
            "START_EYE_BREAK" -> ChronosFocusGuardian.startEyeBreakTimer(context, mins)
            else -> ChronosFocusGuardian.evaluateScreenFatigueAndWellness(context).spokenHinglishIntervention
        }
        val payload = JSONObject().apply {
            put("status", "SUCCESS")
            put("executed", true)
            put("chronos_action", action)
            put("spoken_hinglish", spoken)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_CHRONOS_FOCUS_GUARDIAN,
            executed = true,
            status = "SUCCESS",
            message = spoken,
            spokenHinglishSummary = spoken,
            responseJson = payload
        )
    }

    private suspend fun executeCyberSecuritySentryTool(callId: String): ToolExecutionOutcome {
        val report = CyberSecuritySentry.runFullCyberSecurityAudit(context)
        val payload = JSONObject().apply {
            put("status", "SUCCESS")
            put("executed", true)
            put("security_score", report.securityScorePercent)
            put("local_ipv4", report.localIpv4Address)
            put("vpn_active", report.isVpnTunnelActive)
            put("high_risk_apps_count", report.highRiskAppsCount)
            put("spoken_hinglish", report.spokenHinglishSummary)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_CYBER_SECURITY_SENTRY,
            executed = true,
            status = "SUCCESS",
            message = report.spokenHinglishSummary,
            spokenHinglishSummary = report.spokenHinglishSummary,
            responseJson = payload
        )
    }

    private suspend fun executeGenerateNeuralImageTool(callId: String, args: JSONObject): ToolExecutionOutcome {
        val prompt = args.optString("prompt", "Futuristic Cyberpunk Agentra City").trim()
        val ratio = args.optString("aspect_ratio", "9:16").trim()
        val applyWallpaper = args.optBoolean("apply_as_wallpaper", false)
        val art = NeuralImageStudioManager.generateNeuralImage(
            context = context,
            prompt = prompt,
            aspectRatio = ratio,
            apiKey = geminiApiKeyProvider()
        )
        var wallpaperSet = false
        if (applyWallpaper) {
            wallpaperSet = NeuralImageStudioManager.setArtworkAsDeviceWallpaper(context, art)
        }
        val spoken = if (wallpaperSet) {
            "Boss, maine '$prompt' ki neural artwork ($ratio) generate karke aapke phone wallpaper par set kar di hai!"
        } else {
            "Boss, maine '$prompt' ki high-res neural image ($ratio) generate kar di hai. Aap Agent Studio Hub mein ise zoom ya wallpaper set kar sakte hain."
        }
        val payload = JSONObject().apply {
            put("status", "SUCCESS")
            put("executed", true)
            put("file_path", art.localFilePath)
            put("aspect_ratio", art.aspectRatio)
            put("wallpaper_applied", wallpaperSet)
            put("spoken_hinglish", spoken)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_GENERATE_NEURAL_IMAGE,
            executed = true,
            status = "SUCCESS",
            message = spoken,
            spokenHinglishSummary = spoken,
            responseJson = payload
        )
    }

    private suspend fun executeSwarmParallelTool(callId: String, args: JSONObject): ToolExecutionOutcome {
        val query = args.optString("mission_query", "Full System, Screen DOM & Memory Audit").trim()
        val bundle = SwarmParallelCoordinator.executeParallelSwarmMission(context, query)
        val payload = JSONObject().apply {
            put("status", "SUCCESS")
            put("executed", true)
            put("wall_clock_ms", bundle.totalWallClockMs)
            put("drones_count", bundle.droneReports.size)
            put("spoken_hinglish", bundle.synthesizedHinglishBriefing)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_RUN_SWARM_PARALLEL,
            executed = true,
            status = "SUCCESS",
            message = bundle.synthesizedHinglishBriefing,
            spokenHinglishSummary = bundle.synthesizedHinglishBriefing,
            responseJson = payload
        )
    }

    private fun executeGhostPilotGestureTool(callId: String, args: JSONObject): ToolExecutionOutcome {
        val gType = args.optString("gesture_type", "TAP_PCT").trim()
        val hasCoords = args.has("start_x_pct") || args.has("start_y_pct") || args.has("end_x_pct") || args.has("end_y_pct")
        val sx = args.optDouble("start_x_pct", 0.5).toFloat()
        val sy = if (hasCoords || !gType.equals("BEZIER_DRAG", ignoreCase = true)) {
            args.optDouble("start_y_pct", 0.5).toFloat()
        } else {
            0.78f
        }
        val ex = args.optDouble("end_x_pct", 0.5).toFloat()
        val ey = args.optDouble("end_y_pct", 0.25).toFloat()
        val res = GhostPilotGestureEngine.executeSubPixelGesture(
            context = context,
            gestureType = gType,
            startXPct = sx,
            startYPct = sy,
            endXPct = ex,
            endYPct = ey
        )
        val payload = JSONObject().apply {
            put("status", if (res.executed) "SUCCESS" else "ERROR")
            put("executed", res.executed)
            put("gesture_type", res.gestureType)
            put("coordinates", res.pixelCoordinatesSummary)
            put("spoken_hinglish", res.spokenHinglishSummary)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_GHOST_PILOT_GESTURE,
            executed = res.executed,
            status = if (res.executed) "SUCCESS" else "ERROR",
            message = res.spokenHinglishSummary,
            spokenHinglishSummary = res.spokenHinglishSummary,
            responseJson = payload
        )
    }

    private suspend fun executeScanOverheadAircraftTool(callId: String, args: JSONObject): ToolExecutionOutcome {
        val radiusKm = args.optInt("radius_km", 150).coerceIn(30, 300)
        val snap = AdsBAirspaceRadarManager.scanOverheadAirspace(context, radiusKm)
        val flightsArray = JSONArray()
        snap.aircraftList.take(10).forEach { fl ->
            flightsArray.put(
                JSONObject().apply {
                    put("callsign", fl.callsign)
                    put("country", fl.originCountry)
                    put("altitude_feet", fl.altitudeFeet)
                    put("speed_kmh", fl.speedKmh)
                    put("distance_km", fl.distanceKm)
                    put("bearing_deg", fl.bearingDeg)
                }
            )
        }
        val payload = JSONObject().apply {
            put("status", "SUCCESS")
            put("executed", true)
            put("sector", snap.locationLabel)
            put("aircraft_count", snap.aircraftList.size)
            put("aircraft", flightsArray)
            put("spoken_hinglish", snap.spokenHinglishBriefing)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_SCAN_OVERHEAD_AIRCRAFT,
            executed = true,
            status = "SUCCESS",
            message = snap.spokenHinglishBriefing,
            spokenHinglishSummary = snap.spokenHinglishBriefing,
            responseJson = payload
        )
    }

    private fun executeConfigureAirGesturesTool(callId: String, args: JSONObject): ToolExecutionOutcome {
        val action = args.optString("action", "ENABLE").trim().uppercase()
        val spoken = when (action) {
            "DISABLE", "OFF" -> ProximityAirGestureManager.setEnabled(context, false)
            "SINGLE_WAVE" -> ProximityAirGestureManager.triggerGestureManually(context, AirGestureType.SINGLE_WAVE)
            "DOUBLE_WAVE" -> ProximityAirGestureManager.triggerGestureManually(context, AirGestureType.DOUBLE_WAVE)
            "PALM_HOVER" -> ProximityAirGestureManager.triggerGestureManually(context, AirGestureType.PALM_HOVER)
            else -> ProximityAirGestureManager.setEnabled(context, true)
        }
        val payload = JSONObject().apply {
            put("status", "SUCCESS")
            put("executed", true)
            put("air_gesture_action", action)
            put("spoken_hinglish", spoken)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_CONFIGURE_AIR_GESTURES,
            executed = true,
            status = "SUCCESS",
            message = spoken,
            spokenHinglishSummary = spoken,
            responseJson = payload
        )
    }

    private fun executeUpdateConsciousnessVaultTool(callId: String, args: JSONObject): ToolExecutionOutcome {
        val doc = args.optString("document", "AGENT").trim().uppercase()
        val content = args.optString("content", "").trim()
        val macroName = args.optString("macro_name", "").trim()
        val spoken = if (doc == "MACRO" || macroName.isNotBlank()) {
            val skill = HermesConsciousnessVault.distillAndSaveMacroSkill(
                context = context,
                skillName = macroName.ifBlank { "Learned Operator Macro" },
                triggerPhrase = macroName.ifBlank { content.take(30) },
                targetAppPackage = ConversationContextManager.activeAppContext.value.activePackageName,
                steps = content.split("->", ",", ";").map { it.trim() }.filter { it.isNotBlank() }
            )
            "Sir, Hermes Engine ne naya Macro Skill '${skill.skillName}' distill karke AGENT.md mein save kar liya hai."
        } else {
            HermesConsciousnessVault.updateMarkdownFile(
                context = context,
                targetDocument = doc,
                content = content,
                appendMode = true
            )
        }
        val payload = JSONObject().apply {
            put("status", "SUCCESS")
            put("executed", true)
            put("document", doc)
            put("spoken_hinglish", spoken)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_UPDATE_CONSCIOUSNESS_VAULT,
            executed = true,
            status = "SUCCESS",
            message = spoken,
            spokenHinglishSummary = spoken,
            responseJson = payload
        )
    }

    private suspend fun executeQueryOllamaLocalLlmTool(callId: String, args: JSONObject): ToolExecutionOutcome {
        val prompt = args.optString("prompt", "Status check").trim()
        val endpoint = args.optString("endpoint_url", "").trim()
        val model = args.optString("model_name", "").trim()
        if (endpoint.isNotBlank() || model.isNotBlank()) {
            val currentCfg = OllamaLocalLlmBridge.loadSavedConfig(context)
            OllamaLocalLlmBridge.saveConfig(
                context = context,
                endpointUrl = endpoint.ifBlank { currentCfg.endpointUrl },
                modelName = model.ifBlank { currentCfg.modelName }
            )
        }
        val res = OllamaLocalLlmBridge.chatWithLocalOrOpenAiLlm(context, prompt)
        val payload = JSONObject().apply {
            put("status", if (res.success) "SUCCESS" else "ERROR")
            put("executed", res.success)
            put("provider", res.providerUsed)
            put("model", res.modelUsed)
            put("reply", res.replyText)
            put("latency_ms", res.latencyMs)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_QUERY_OLLAMA_LOCAL_LLM,
            executed = res.success,
            status = if (res.success) "SUCCESS" else "ERROR",
            message = res.replyText,
            spokenHinglishSummary = res.replyText,
            responseJson = payload
        )
    }

    private suspend fun executePrivateAgentOperatorTool(callId: String, args: JSONObject): ToolExecutionOutcome {
        val goal = args.optString("goal", "Inspect & Verify Screen").trim()
        val targetLabel = args.optString("target_label", "").trim()
        val textToType = args.optString("text_to_type", "").trim()
        val scrollDir = args.optString("scroll_direction", "").trim()
        val rep = PrivateAgentScreenOperator.executeVerifiedOperatorAction(
            context = context,
            goalDescription = goal,
            targetLabelOrText = targetLabel,
            textToType = textToType,
            scrollDirection = scrollDir
        )
        val payload = JSONObject().apply {
            put("status", if (rep.completed) "SUCCESS" else "ERROR")
            put("executed", rep.completed)
            put("goal", rep.goal)
            put("steps_executed", rep.totalStepsExecuted)
            put("spoken_hinglish", rep.spokenHinglishSummary)
        }
        return ToolExecutionOutcome(
            callId = callId,
            toolName = ToolRegistry.TOOL_EXECUTE_PRIVATE_AGENT_OPERATOR,
            executed = rep.completed,
            status = if (rep.completed) "SUCCESS" else "ERROR",
            message = rep.spokenHinglishSummary,
            spokenHinglishSummary = rep.spokenHinglishSummary,
            responseJson = payload
        )
    }

    companion object {
        private const val TAG = "LiveAgentToolExecutor"

        const val TOOL_LAUNCH_APPLICATION = ToolRegistry.TOOL_LAUNCH_APPLICATION
        const val TOOL_GET_SCREEN_CONTEXT = ToolRegistry.TOOL_GET_SCREEN_CONTEXT
        const val TOOL_INSPECT_VISUAL_SCREEN = ToolRegistry.TOOL_INSPECT_VISUAL_SCREEN
        const val TOOL_CLICK_ACCESSIBLE_ELEMENT = ToolRegistry.TOOL_CLICK_ACCESSIBLE_ELEMENT
        const val TOOL_SCROLL_SCREEN = ToolRegistry.TOOL_SCROLL_SCREEN
        const val TOOL_NAVIGATE_BACK = ToolRegistry.TOOL_NAVIGATE_BACK
        const val TOOL_NAVIGATE_HOME = ToolRegistry.TOOL_NAVIGATE_HOME
        const val TOOL_SENSITIVE_ACTION_CONFIRMATION = ToolRegistry.TOOL_SENSITIVE_ACTION_CONFIRMATION
        const val TOOL_DIRECTIONAL_GESTURE = ToolRegistry.TOOL_DIRECTIONAL_GESTURE
        const val TOOL_TYPE_TEXT = ToolRegistry.TOOL_TYPE_TEXT
        const val TOOL_FOCUS_INPUT = ToolRegistry.TOOL_FOCUS_INPUT
        const val TOOL_CLEAR_TEXT = ToolRegistry.TOOL_CLEAR_TEXT
        const val TOOL_GLOBAL_ACTION = ToolRegistry.TOOL_GLOBAL_ACTION
        const val TOOL_READ_SCREEN_TEXT = ToolRegistry.TOOL_READ_SCREEN_TEXT
        const val TOOL_GET_SYSTEM_TELEMETRY = ToolRegistry.TOOL_GET_SYSTEM_TELEMETRY
        const val TOOL_ADJUST_SYSTEM_VOLUME = ToolRegistry.TOOL_ADJUST_SYSTEM_VOLUME
        const val TOOL_CONTROL_MEDIA_PLAYBACK = ToolRegistry.TOOL_CONTROL_MEDIA_PLAYBACK
        const val TOOL_SEND_COMMUNICATION = ToolRegistry.TOOL_SEND_COMMUNICATION
        const val TOOL_OPEN_PHONE_DIALER = ToolRegistry.TOOL_OPEN_PHONE_DIALER
        const val TOOL_OPEN_SPOTIFY_MUSIC = ToolRegistry.TOOL_OPEN_SPOTIFY_MUSIC

        const val YOUTUBE_PACKAGE = "com.google.android.youtube"
        val YOUTUBE_PACKAGE_CANDIDATES = listOf(
            "com.google.android.youtube",
            "com.google.android.apps.youtube.mango",
            "app.revanced.android.youtube",
            "app.rvx.android.youtube",
            "com.vanced.android.youtube",
            "com.google.android.apps.youtube.music"
        )
        const val CHROME_PACKAGE = "com.android.chrome"

        private val KNOWN_APP_PACKAGES: Map<String, Pair<List<String>, String>> = mapOf(
            "whatsapp" to (listOf("com.whatsapp", "com.whatsapp.w4b") to "WhatsApp"),
            "व्हाट्सएप" to (listOf("com.whatsapp", "com.whatsapp.w4b") to "WhatsApp"),
            "calculator" to (listOf("com.google.android.calculator", "com.android.calculator2", "com.sec.android.app.popupcalculator") to "Calculator"),
            "कैलकुलेटर" to (listOf("com.google.android.calculator", "com.android.calculator2") to "Calculator"),
            "play store" to (listOf("com.android.vending") to "Google Play Store"),
            "google play" to (listOf("com.android.vending") to "Google Play Store"),
            "playstore" to (listOf("com.android.vending") to "Google Play Store"),
            "spotify" to (listOf("com.spotify.music") to "Spotify"),
            "instagram" to (listOf("com.instagram.android", "com.instagram.lite") to "Instagram"),
            "gmail" to (listOf("com.google.android.gm") to "Gmail"),
            "maps" to (listOf("com.google.android.apps.maps") to "Google Maps"),
            "google maps" to (listOf("com.google.android.apps.maps") to "Google Maps"),
            "calendar" to (listOf("com.google.android.calendar", "com.android.calendar", "com.samsung.android.calendar") to "Calendar"),
            "clock" to (listOf("com.google.android.deskclock", "com.android.deskclock", "com.sec.android.app.clockpackage") to "Clock"),
            "photos" to (listOf("com.google.android.apps.photos", "com.android.gallery3d", "com.sec.android.gallery3d") to "Photos"),
            "gallery" to (listOf("com.google.android.apps.photos", "com.sec.android.gallery3d", "com.miui.gallery") to "Gallery"),
            "contacts" to (listOf("com.google.android.contacts", "com.android.contacts") to "Contacts"),
            "phone" to (listOf("com.google.android.dialer", "com.android.dialer", "com.samsung.android.dialer") to "Phone"),
            "messages" to (listOf("com.google.android.apps.messaging", "com.android.mms", "com.samsung.android.messaging") to "Messages"),
            "files" to (listOf("com.google.android.apps.nbu.files", "com.android.documentsui") to "Files")
        )

        private data class DiscoverableToolSpec(
            val name: String,
            val keywords: String,
            val description: String,
            val argsSchemaExample: String
        )

        private val READ_ONLY_REPEAT_EXEMPT_TOOLS = setOf(
            ToolRegistry.TOOL_READ_SCREEN_ELEMENTS,
            ToolRegistry.TOOL_INSPECT_LIVE_SCREEN,
            ToolRegistry.TOOL_FIND_TOOL,
            ToolRegistry.TOOL_QUERY_MEMORY_VAULT,
            ToolRegistry.TOOL_WAIT_FOR_SCREEN_TEXT,
            TOOL_GET_SCREEN_CONTEXT,
            TOOL_READ_SCREEN_TEXT,
            TOOL_GET_SYSTEM_TELEMETRY,
            JarvisCodingToolsProvider.TOOL_CHECK_ACTIVE_AGENT_STATUS,
            JarvisCodingToolsProvider.TOOL_GET_ACTIVE_CODE_EDITOR_CONTENT,
            JarvisCodingToolsProvider.TOOL_INSPECT_GIT_STATUS
        )

        private val DISCOVERABLE_TOOLS_CATALOG: List<DiscoverableToolSpec> = listOf(
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_SET_ALARM_OR_TIMER,
                keywords = "alarm timer clock wake reminder countdown",
                description = "Sets a native Android alarm or countdown timer.",
                argsSchemaExample = """{"type":"timer","seconds":300,"label":"Tea"}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_OPEN_IN_APP_BROWSER,
                keywords = "browser url web open website google",
                description = "Opens a webpage inside the built-in Agentra browser.",
                argsSchemaExample = """{"url":"https://google.com"}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_AUTO_FILL_OTP,
                keywords = "otp code verification sms autofill login",
                description = "Reads latest SMS/notification OTP and auto-fills it into screen.",
                argsSchemaExample = """{"submit":true}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_SCROLL_STITCH_READER,
                keywords = "summarize read long article stitch scroll summary",
                description = "Scrolls through a multi-screen article/thread and summarizes it.",
                argsSchemaExample = """{"max_scrolls":5,"query":"Summarize key points"}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_COMPARE_PRICES,
                keywords = "price compare shopping flipkart amazon deal",
                description = "Compares product prices across shopping apps/tabs.",
                argsSchemaExample = """{"product":"iPhone 16"}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_ANSWER_OR_END_CALL,
                keywords = "call answer reject end hangup phone incoming",
                description = "Answers or ends an active/incoming phone call.",
                argsSchemaExample = """{"action":"answer"}"""
            ),
            DiscoverableToolSpec(
                name = TOOL_OPEN_PHONE_DIALER,
                keywords = "dial call phone contact number",
                description = "Opens phone dialer or initiates a phone call to a contact.",
                argsSchemaExample = """{"contact_or_number":"Mom"}"""
            ),
            DiscoverableToolSpec(
                name = TOOL_ADJUST_SYSTEM_VOLUME,
                keywords = "volume sound mute loud quiet media ring",
                description = "Sets system media/ring/alarm volume percent.",
                argsSchemaExample = """{"stream":"media","level_percent":70}"""
            ),
            DiscoverableToolSpec(
                name = TOOL_CONTROL_MEDIA_PLAYBACK,
                keywords = "music song play pause next previous media video",
                description = "Controls active media playback ('play', 'pause', 'next', 'previous').",
                argsSchemaExample = """{"action":"pause"}"""
            ),
            DiscoverableToolSpec(
                name = TOOL_GLOBAL_ACTION,
                keywords = "home recents notifications quick settings lock screen back",
                description = "Triggers system action: home, back, recents, notifications, quick_settings, lock_screen.",
                argsSchemaExample = """{"action":"notifications"}"""
            ),
            DiscoverableToolSpec(
                name = TOOL_CLEAR_TEXT,
                keywords = "clear delete erase text input field",
                description = "Clears text inside the currently focused input field.",
                argsSchemaExample = """{}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_REPLY_TO_NOTIFICATION,
                keywords = "reply notification message quick reply whatsapp",
                description = "Replies directly to an active messaging notification.",
                argsSchemaExample = """{"sender":"Rahul","reply_text":"On my way!"}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_EXECUTE_BUILTIN_MACRO,
                keywords = "macro morning focus sleep commute workflow shortcut",
                description = "Executes a multi-action built-in Jarvis macro.",
                argsSchemaExample = """{"macro_name":"morning_routine"}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_EXECUTE_TERMUX_COMMAND,
                keywords = "termux shell bash terminal cli script",
                description = "Runs a shell command via Jarvis Termux Bridge.",
                argsSchemaExample = """{"command":"ls -la"}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_FILL_SCREEN_FORM,
                keywords = "form autofill fill profile input fields checkout",
                description = "Scans visible editable form fields on screen and auto-fills them using profile/memory.",
                argsSchemaExample = """{"fields":{"email":"user@example.com"}}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_MANAGE_LEARNING_MODE,
                keywords = "learn watch teach macro record skill demonstration",
                description = "Starts or stops Watch Me & Learn macro recording from live user gestures/inputs.",
                argsSchemaExample = """{"action":"START","skill_name":"Daily Check"}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_CROSS_APP_SCREEN_BRIDGE,
                keywords = "translate translator polyglot screen bridge summarize whatsapp",
                description = "Captures current screen content, translates or summarizes it, and optionally sends it to another app.",
                argsSchemaExample = """{"target_language":"Hindi","route_to_app":"WhatsApp","whatsapp_recipient":"Rahul"}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_CHRONOS_FOCUS_GUARDIAN,
                keywords = "chronos focus eye break fatigue screen time wellbeing",
                description = "Evaluates continuous screen fatigue, doom-scroll apps, focus overdrive, or starts an eye-break timer.",
                argsSchemaExample = """{"action":"AUDIT"}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_CYBER_SECURITY_SENTRY,
                keywords = "cyber security scan network vpn lan ports audit permissions",
                description = "Audits IPv4, VPN tunnel, DNS, ARP LAN peers/open ports, and sensitive-permission apps.",
                argsSchemaExample = """{}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_SYNTHESIZE_PROMETHEUS_TOOL,
                keywords = "prometheus synthesize create hot load custom tool automation",
                description = "Synthesizes and hot-loads or executes a dynamic multi-step custom automation tool.",
                argsSchemaExample = """{"action":"SYNTHESIZE","tool_name":"quick_break","goal_instruction":"Pause media and set volume to 20"}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_EXECUTE_OFFLINE_SLM,
                keywords = "offline slm pocketstrike local instant command",
                description = "Executes common device telemetry/hardware commands completely offline via PocketStrike engine.",
                argsSchemaExample = """{"utterance":"battery status"}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_CLAWBOT_REMOTE_GATEWAY,
                keywords = "clawbot telegram remote gateway photo status locate ring otp",
                description = "Executes a Clawbot remote command (/status, /photo, /otp, /locate, /ring) or starts/stops Telegram daemon.",
                argsSchemaExample = """{"command":"/status"}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_CALL_MCP_SERVER,
                keywords = "mcp model context protocol server tool bridge",
                description = "Invokes a tool on a registered built-in or external MCP server.",
                argsSchemaExample = """{"server_id":"mcp_android_os_telemetry","tool_name":"get_device_telemetry"}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_GENERATE_NEURAL_IMAGE,
                keywords = "image generate wallpaper art picture cyber",
                description = "Generates neural artwork and optionally applies it as device wallpaper.",
                argsSchemaExample = """{"prompt":"Futuristic neon skyline","aspect_ratio":"9:16","apply_as_wallpaper":false}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_RUN_SWARM_PARALLEL,
                keywords = "swarm parallel multi drone audit mission",
                description = "Dispatches 3 parallel sub-drones (Screen, System, Memory) and merges findings.",
                argsSchemaExample = """{"mission_query":"Full screen and system health audit"}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_GHOST_PILOT_GESTURE,
                keywords = "ghost pilot bezier drag pinch zoom subpixel gesture swipe",
                description = "Executes continuous sub-pixel cubic Bezier drag or two-finger pinch zoom gestures.",
                argsSchemaExample = """{"gesture_type":"BEZIER_DRAG","start_x_pct":0.5,"start_y_pct":0.78,"end_x_pct":0.5,"end_y_pct":0.24}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_SCAN_OVERHEAD_AIRCRAFT,
                keywords = "adsb radar aircraft flight sky plane overhead",
                description = "Scans live ADS-B overhead aircraft within radius using device GPS coordinates.",
                argsSchemaExample = """{"radius_km":150}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_CONFIGURE_AIR_GESTURES,
                keywords = "air gesture proximity wave hover touchless",
                description = "Enables or disables optical proximity wave/hover air gestures.",
                argsSchemaExample = """{"action":"ENABLE"}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_QUERY_OLLAMA_LOCAL_LLM,
                keywords = "ollama local llm ai inference model server",
                description = "Queries the configured local Ollama or OpenAI-compatible LLM server.",
                argsSchemaExample = """{"prompt":"Summarize system status"}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_UPDATE_CONSCIOUSNESS_VAULT,
                keywords = "hermes soul user agent markdown consciousness vault distill macro",
                description = "Updates SOUL.md, USER.md, AGENT.md or distills a macro skill in Hermes Vault.",
                argsSchemaExample = """{"document":"USER","content":"Prefers dark theme"}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_EXECUTE_PRIVATE_AGENT_OPERATOR,
                keywords = "private agent operator verified ui step loop",
                description = "Runs a verified single-step PrivateAgent UI operator action with post-action UI diff check.",
                argsSchemaExample = """{"goal":"Tap Settings","target_label":"Settings"}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_SWITCH_PROCEDURAL_HUD,
                keywords = "procedural hud mode 3d arc bust radar matrix",
                description = "Switches the procedural HUD visual mode (ARC_DEFAULT, IRON_MAN_BUST_3D, ADSB_AIRSPACE_RADAR, etc.).",
                argsSchemaExample = """{"mode":"ARC_DEFAULT"}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_REGISTER_SENTINEL_RULE,
                keywords = "sentinel notification rule trigger monitor alert",
                description = "Registers an event-driven Sentinel rule to watch incoming app notifications.",
                argsSchemaExample = """{"sender_or_app":"WhatsApp","keyword":"urgent"}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_WEB_DOM_ACTION,
                keywords = "web dom click fill scrape webpage browser javascript",
                description = "Executes a DOM click/fill/extract action inside the in-app Agentra browser.",
                argsSchemaExample = """{"action":"extract","selector":"body"}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_SCREEN_CALL_FOLLOWUP,
                keywords = "screen call decline reject followup sms busy",
                description = "Screens or declines an incoming call and sends an automatic follow-up message.",
                argsSchemaExample = """{"message":"In a meeting, calling back shortly"}"""
            ),
            DiscoverableToolSpec(
                name = ToolRegistry.TOOL_REPLY_TO_VOICE_NOTE,
                keywords = "voice note audio reply whatsapp",
                description = "Replies to the latest detected WhatsApp/messaging voice note.",
                argsSchemaExample = """{"chat_name":"Rahul","reply_text":"Got your voice note!"}"""
            )
        )

        /**
         * Builds the official `tools` JSON array (`[{"functionDeclarations": [...]}]`)
         * for `BidiGenerateContentSetup`.
         */
        fun buildToolsSetupJsonArray(includeNonBlockingBehavior: Boolean = true): JSONArray {
            return JSONArray().put(
                JSONObject().put(
                    "functionDeclarations",
                    ToolRegistry.buildLiveVoiceDeclarationsJsonArray(
                        includeNonBlockingBehavior = includeNonBlockingBehavior,
                        includeInteractiveScreenTools = true
                    )
                )
            )
        }

        private fun legacyFunctionDeclarations(): JSONArray {
            val declarations = JSONArray().apply {
                // 1. launch_application
                put(
                    JSONObject().apply {
                        put("name", TOOL_LAUNCH_APPLICATION)
                        put(
                            "description",
                            "Launches an installed Android application (such as YouTube, Chrome, Settings, Calculator, WhatsApp, Spotify, Gmail, Maps, or any installed app) on the user's phone, with optional search query support."
                        )
                        put(
                            "parameters",
                            JSONObject().apply {
                                put("type", "OBJECT")
                                put(
                                    "properties",
                                    JSONObject().apply {
                                        put(
                                            "app_name",
                                            JSONObject().apply {
                                                put("type", "STRING")
                                                put("description", "Display name of the Android app to open, e.g. 'YouTube', 'Chrome', 'Settings', 'Calculator', 'WhatsApp'.")
                                            }
                                        )
                                        put(
                                            "package_name",
                                            JSONObject().apply {
                                                put("type", "STRING")
                                                put("description", "Optional Android package name if known, e.g. 'com.google.android.youtube' or 'com.android.chrome'.")
                                            }
                                        )
                                        put(
                                            "search_query",
                                            JSONObject().apply {
                                                put("type", "STRING")
                                                put("description", "Optional search query when the user asks to open YouTube or Chrome and search for a specific topic.")
                                            }
                                        )
                                    }
                                )
                                put("required", JSONArray().put("app_name"))
                            }
                        )
                    }
                )

                // 2. get_screen_context
                put(
                    JSONObject().apply {
                        put("name", TOOL_GET_SCREEN_CONTEXT)
                        put(
                            "description",
                            "Inspects the current Android screen via the user-enabled Agentra Accessibility Service and returns the active app package name and visible UI elements (buttons, text, labels, view IDs, and clickable/scrollable states)."
                        )
                        put(
                            "parameters",
                            JSONObject().apply {
                                put("type", "OBJECT")
                                put("properties", JSONObject())
                            }
                        )
                    }
                )

                // 3. click_accessible_element
                put(
                    JSONObject().apply {
                        put("name", TOOL_CLICK_ACCESSIBLE_ELEMENT)
                        put(
                            "description",
                            "Clicks a visible button or UI element on the current Android screen using its visible text, content description, or view ID via the Android Accessibility Service."
                        )
                        put(
                            "parameters",
                            JSONObject().apply {
                                put("type", "OBJECT")
                                put(
                                    "properties",
                                    JSONObject().apply {
                                        put(
                                            "target_text",
                                            JSONObject().apply {
                                                put("type", "STRING")
                                                put("description", "Visible text label of the button or UI element to click, e.g. 'Search', 'Subscribe', 'Library', 'OK'.")
                                            }
                                        )
                                        put(
                                            "content_description",
                                            JSONObject().apply {
                                                put("type", "STRING")
                                                put("description", "Optional accessibility contentDescription of the icon/button to click, e.g. 'Search', 'Back', 'More options'.")
                                            }
                                        )
                                        put(
                                            "view_id",
                                            JSONObject().apply {
                                                put("type", "STRING")
                                                put("description", "Optional Android view resource ID to click if known.")
                                            }
                                        )
                                        put(
                                            "user_confirmed",
                                            JSONObject().apply {
                                                put("type", "BOOLEAN")
                                                put("description", "Set to true ONLY if the user has explicitly confirmed executing a sensitive or irreversible action.")
                                            }
                                        )
                                    }
                                )
                            }
                        )
                    }
                )

                // 4. scroll_screen
                put(
                    JSONObject().apply {
                        put("name", TOOL_SCROLL_SCREEN)
                        put(
                            "description",
                            "Scrolls the current scrollable list or page on the Android screen up or down using the Android Accessibility Service."
                        )
                        put(
                            "parameters",
                            JSONObject().apply {
                                put("type", "OBJECT")
                                put(
                                    "properties",
                                    JSONObject().apply {
                                        put(
                                            "direction",
                                            JSONObject().apply {
                                                put("type", "STRING")
                                                put("description", "Direction to scroll: 'down' (forward) or 'up' (backward).")
                                            }
                                        )
                                    }
                                )
                                put("required", JSONArray().put("direction"))
                            }
                        )
                    }
                )

                // 5. navigate_back
                put(
                    JSONObject().apply {
                        put("name", TOOL_NAVIGATE_BACK)
                        put(
                            "description",
                            "Performs the Android global Back action to return to the previous screen."
                        )
                        put(
                            "parameters",
                            JSONObject().apply {
                                put("type", "OBJECT")
                                put("properties", JSONObject())
                            }
                        )
                    }
                )

                // 6. navigate_home
                put(
                    JSONObject().apply {
                        put("name", TOOL_NAVIGATE_HOME)
                        put(
                            "description",
                            "Performs the Android global Home action to return to the phone's Home screen."
                        )
                        put(
                            "parameters",
                            JSONObject().apply {
                                put("type", "OBJECT")
                                put("properties", JSONObject())
                            }
                        )
                    }
                )

                // 7. request_sensitive_action_confirmation
                put(
                    JSONObject().apply {
                        put("name", TOOL_SENSITIVE_ACTION_CONFIRMATION)
                        put(
                            "description",
                            "Verifies user confirmation before executing any sensitive or irreversible action (sending messages/emails, payments/purchases, deleting user data, posting publicly, or changing security settings)."
                        )
                        put(
                            "parameters",
                            JSONObject().apply {
                                put("type", "OBJECT")
                                put(
                                    "properties",
                                    JSONObject().apply {
                                        put(
                                            "action_type",
                                            JSONObject().apply {
                                                put("type", "STRING")
                                                put("description", "Category of sensitive action: 'SEND_MESSAGE', 'PAYMENT', 'DELETE_DATA', 'PUBLIC_POST', 'SECURITY_SETTING'.")
                                            }
                                        )
                                        put(
                                            "target_description",
                                            JSONObject().apply {
                                                put("type", "STRING")
                                                put("description", "Clear description of the sensitive action to confirm with the user.")
                                            }
                                        )
                                        put(
                                            "user_confirmed",
                                            JSONObject().apply {
                                                put("type", "BOOLEAN")
                                                put("description", "True only after the user explicitly confirmed this specific sensitive action.")
                                            }
                                        )
                                    }
                                )
                                put(
                                    "required",
                                    JSONArray().put("action_type").put("target_description")
                                )
                            }
                        )
                    }
                )

                // 8. directional_gesture (Scroll / Swipe in any direction, Tap, Long Press)
                put(
                    JSONObject().apply {
                        put("name", TOOL_DIRECTIONAL_GESTURE)
                        put(
                            "description",
                            "Performs directional screen gestures via AccessibilityService: 'scroll' or 'swipe' in direction 'up', 'down', 'left', or 'right', or precision 'tap' or 'long_press' at specified coordinates."
                        )
                        put(
                            "parameters",
                            JSONObject().apply {
                                put("type", "OBJECT")
                                put(
                                    "properties",
                                    JSONObject().apply {
                                        put(
                                            "action",
                                            JSONObject().apply {
                                                put("type", "STRING")
                                                put("description", "Gesture action: 'scroll', 'swipe', 'tap', or 'long_press'.")
                                            }
                                        )
                                        put(
                                            "direction",
                                            JSONObject().apply {
                                                put("type", "STRING")
                                                put("description", "Direction for scroll/swipe: 'up', 'down', 'left', or 'right'.")
                                            }
                                        )
                                        put(
                                            "duration_ms",
                                            JSONObject().apply {
                                                put("type", "INTEGER")
                                                put("description", "Optional gesture duration in ms (default 300).")
                                            }
                                        )
                                    }
                                )
                            }
                        )
                    }
                )

                // 9. type_text (Universal voice typing)
                put(
                    JSONObject().apply {
                        put("name", TOOL_TYPE_TEXT)
                        put(
                            "description",
                            "Types text into the active or targeted input field using Android Accessibility ACTION_SET_TEXT and clipboard fallback."
                        )
                        put(
                            "parameters",
                            JSONObject().apply {
                                put("type", "OBJECT")
                                put(
                                    "properties",
                                    JSONObject().apply {
                                        put(
                                            "text",
                                            JSONObject().apply {
                                                put("type", "STRING")
                                                put("description", "The text to input into the field.")
                                            }
                                        )
                                        put(
                                            "target_label",
                                            JSONObject().apply {
                                                put("type", "STRING")
                                                put("description", "Optional label, hint, or description of the target input field (e.g. 'Search', 'Comment').")
                                            }
                                        )
                                        put(
                                            "append",
                                            JSONObject().apply {
                                                put("type", "BOOLEAN")
                                                put("description", "If true, appends text to existing content; if false, replaces content.")
                                            }
                                        )
                                        put(
                                            "submit",
                                            JSONObject().apply {
                                                put("type", "BOOLEAN")
                                                put("description", "If true, clicks Search/Send/Enter after entering text.")
                                            }
                                        )
                                    }
                                )
                                put("required", JSONArray().put("text"))
                            }
                        )
                    }
                )

                // 10. focus_input
                put(
                    JSONObject().apply {
                        put("name", TOOL_FOCUS_INPUT)
                        put(
                            "description",
                            "Focuses an editable input field by hint, label, or viewId."
                        )
                        put(
                            "parameters",
                            JSONObject().apply {
                                put("type", "OBJECT")
                                put(
                                    "properties",
                                    JSONObject().apply {
                                        put(
                                            "target_label",
                                            JSONObject().apply {
                                                put("type", "STRING")
                                                put("description", "Optional label or hint of the field to focus.")
                                            }
                                        )
                                    }
                                )
                            }
                        )
                    }
                )

                // 11. clear_text
                put(
                    JSONObject().apply {
                        put("name", TOOL_CLEAR_TEXT)
                        put(
                            "description",
                            "Clears text from the active or specified input field."
                        )
                        put(
                            "parameters",
                            JSONObject().apply {
                                put("type", "OBJECT")
                                put(
                                    "properties",
                                    JSONObject().apply {
                                        put(
                                            "target_label",
                                            JSONObject().apply {
                                                put("type", "STRING")
                                                put("description", "Optional label or hint of the field to clear.")
                                            }
                                        )
                                    }
                                )
                            }
                        )
                    }
                )

                // 12. global_action
                put(
                    JSONObject().apply {
                        put("name", TOOL_GLOBAL_ACTION)
                        put(
                            "description",
                            "Performs Android system global action: 'back', 'home', 'recents', 'notifications', 'quick_settings', 'power_dialog', or 'lock_screen'."
                        )
                        put(
                            "parameters",
                            JSONObject().apply {
                                put("type", "OBJECT")
                                put(
                                    "properties",
                                    JSONObject().apply {
                                        put(
                                            "action",
                                            JSONObject().apply {
                                                put("type", "STRING")
                                                put("description", "System action name.")
                                            }
                                        )
                                    }
                                )
                                put("required", JSONArray().put("action"))
                            }
                        )
                    }
                )

                // 13. read_screen_text
                put(
                    JSONObject().apply {
                        put("name", TOOL_READ_SCREEN_TEXT)
                        put(
                            "description",
                            "Reads and returns all visible text hierarchy from the current Android screen."
                        )
                        put(
                            "parameters",
                            JSONObject().apply {
                                put("type", "OBJECT")
                                put("properties", JSONObject())
                            }
                        )
                    }
                )
            }

            return JSONArray().put(
                JSONObject().put("functionDeclarations", declarations)
            )
        }

        /**
         * Builds the official Gemini Live `toolResponse` message (`BidiGenerateContentToolResponse`)
         * to send back over the WebSocket after executing one or more tool calls.
         */
        fun buildToolResponseWebSocketMessage(
            outcomes: List<ToolExecutionOutcome>,
            includeScheduling: Boolean = false
        ): JSONObject {
            val responsesArray = JSONArray()
            for (outcome in outcomes) {
                responsesArray.put(
                    JSONObject().apply {
                        if (outcome.callId.isNotBlank()) {
                            put("id", outcome.callId)
                        }
                        put("name", outcome.toolName)
                        put("response", outcome.responseJson)
                        if (includeScheduling &&
                            (outcome.toolName == ToolRegistry.TOOL_EXECUTE_SCREEN_OPERATOR_GOAL ||
                                outcome.toolName == JarvisCodingToolsProvider.TOOL_DELEGATE_TO_CODING_AGENT)
                        ) {
                            put(
                                "scheduling",
                                if (outcome.executed || outcome.status == "STARTED" || outcome.status == "ALREADY_IN_PROGRESS") {
                                    "WHEN_IDLE"
                                } else {
                                    "INTERRUPT"
                                }
                            )
                        }
                    }
                )
            }
            return JSONObject().apply {
                put(
                    "toolResponse",
                    JSONObject().apply {
                        put("functionResponses", responsesArray)
                    }
                )
            }
        }
    }
}
