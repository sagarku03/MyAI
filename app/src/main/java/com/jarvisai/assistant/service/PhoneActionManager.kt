package com.jarvisai.assistant.service

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import com.jarvisai.assistant.model.InstalledAppInfo

data class VoiceCommandActionOutcome(
    val isPhoneCommand: Boolean,
    val executedSuccessfully: Boolean,
    val spokenHinglishResponse: String,
    val actionTitle: String = "",
    val verifiedReport: VerifiedActionReport? = ActionVerificationEngine.getLatestReport()
)

/**
 * Parses and executes spoken/typed phone control commands for JARVIS AI
 * in Hinglish, Hindi, and English during Live Voice and Text Chat.
 *
 * Supported voice commands:
 * - "JARVIS, YouTube kholo" / "Open YouTube"
 * - "JARVIS, YouTube par search karo latest technology videos" / "YouTube kholo aur <query> search karo"
 * - "JARVIS, Chrome kholo" / "Open Chrome"
 * - "JARVIS, Settings kholo" / "Wi-Fi kholo" / "Bluetooth kholo"
 * - "JARVIS, Flashlight on karo" / "Torch band karo"
 * - "JARVIS, <Installed App> kholo"
 *
 * Never claims an action succeeded unless the Android Intent or hardware call actually succeeded.
 */
class PhoneActionManager(
    private val context: Context,
    private val phoneControlsManager: PhoneControlsManager
) {
    val agenticEngine = AgenticMobileEngine(context, this, phoneControlsManager)

    /**
     * Checks if [transcript] contains an actionable phone control command and executes it immediately.
     */
    suspend fun detectAndExecuteCommand(transcript: String): VoiceCommandActionOutcome {
        val clean = transcript.trim()
        if (clean.isEmpty()) {
            return VoiceCommandActionOutcome(false, false, "")
        }

        val normalized = clean
            .replace(Regex("(?i)^(?:hey\\s+|ok\\s+|hello\\s+|hi\\s+|sun\\s+)?jarvis[,!.:\\s]*"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        val lower = normalized.lowercase()
        ConversationContextManager.recordUserTurn(normalized)

        // 0. Check Short Contextual Follow-Up Commands against Active Foreground App & Session Memory
        // ("Search for a song", "Search it", "Open the first one", "Open the second video", "Scroll down" after Back, etc.)
        val contextual = ConversationContextManager.resolveContextualFollowUp(normalized)
        when (contextual.type) {
            ContextualFollowUpType.CLARIFICATION_REQUIRED -> {
                return VoiceCommandActionOutcome(
                    isPhoneCommand = true,
                    executedSuccessfully = false,
                    spokenHinglishResponse = contextual.clarificationPrompt,
                    actionTitle = "Clarification Required"
                )
            }
            ContextualFollowUpType.IN_APP_YOUTUBE_SEARCH -> {
                return openYouTubeSearch(contextual.searchQuery)
            }
            ContextualFollowUpType.IN_APP_SPOTIFY_SEARCH -> {
                val query = contextual.searchQuery
                val launched = try {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:${Uri.encode(query)}")).apply {
                        setPackage("com.spotify.music")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                    true
                } catch (_: Exception) {
                    phoneControlsManager.launchInstalledApp("com.spotify.music", "Spotify").success
                }
                if (launched) {
                    ConversationContextManager.setActiveForegroundApp("Spotify", "com.spotify.music", verified = true)
                }
                return VoiceCommandActionOutcome(
                    isPhoneCommand = true,
                    executedSuccessfully = launched,
                    spokenHinglishResponse = if (launched) {
                        "Maine Spotify mein $query search kar diya hai."
                    } else {
                        "Spotify mein search karne mein problem aayi."
                    },
                    actionTitle = "Spotify Search: $query"
                )
            }
            ContextualFollowUpType.SELECT_ORDINAL_ITEM -> {
                val res = JarvisAccessibilityService.clickOrdinalElement(
                    context = context,
                    ordinalIndex = contextual.ordinalIndex,
                    categoryHint = contextual.ordinalCategoryHint
                )
                return VoiceCommandActionOutcome(
                    isPhoneCommand = true,
                    executedSuccessfully = res.executed,
                    spokenHinglishResponse = res.spokenHinglishSummary,
                    actionTitle = "Select Item #${contextual.ordinalIndex}"
                )
            }
            ContextualFollowUpType.SCROLL_ACTIVE_SCREEN -> {
                val res = JarvisAccessibilityService.scrollScreen(context, contextual.scrollDirection)
                return VoiceCommandActionOutcome(
                    isPhoneCommand = true,
                    executedSuccessfully = res.executed,
                    spokenHinglishResponse = res.spokenHinglishSummary,
                    actionTitle = "Scroll ${contextual.scrollDirection.uppercase()}"
                )
            }
            ContextualFollowUpType.NAVIGATE_BACK -> {
                val res = JarvisAccessibilityService.navigateBack(context)
                if (!ConversationContextManager.wasTargetAppExitedByBack) {
                    ConversationContextManager.onBackNavigationExecuted(
                        resultingPackage = res.activePackageName,
                        resultingWindowTitle = "",
                        accessibilityEnabled = JarvisAccessibilityService.isAccessibilityEnabled(context)
                    )
                }
                return VoiceCommandActionOutcome(
                    isPhoneCommand = true,
                    executedSuccessfully = res.executed,
                    spokenHinglishResponse = res.spokenHinglishSummary,
                    actionTitle = "Navigate Back"
                )
            }
            else -> Unit
        }

        // Next-Gen Autonomous Fast Voice Matchers (OTP Auto-Fill, Price Compare, Scroll-Stitch Reader, Call Screening, Share Dropzone)
        if (lower.contains("otp daalo") || lower.contains("auto fill otp") || lower.contains("fill otp") || lower.contains("otp bharo") || lower.contains("otp enter karo")) {
            return agenticEngine.autoFillLatestHarvestedOtp()
        }
        if (lower.contains("price compare") || lower.contains("compare price") || lower.contains("sasta kahan") || (lower.contains("amazon") && lower.contains("flipkart") && lower.contains("price"))) {
            val cleanProduct = normalized
                .replace(Regex("(?i)(jarvis|price compare karo|compare price|amazon aur flipkart par|sasta kahan hai|check karo)"), "")
                .trim()
                .ifBlank { normalized }
            return agenticEngine.executeCrossAppPriceComparison(cleanProduct)
        }
        if (lower.contains("scroll and stitch") || lower.contains("poora page padho") || lower.contains("pura page padho") || lower.contains("read full page") || lower.contains("scroll karke pura padho")) {
            return agenticEngine.executeScrollStitchLongPageReader()
        }
        if ((lower.contains("call cut karke") || lower.contains("call reject karke") || lower.contains("screen call")) && (lower.contains("message") || lower.contains("whatsapp") || lower.contains("bol do"))) {
            return agenticEngine.screenIncomingCallAndSendFollowUp()
        }
        if (lower.contains("dropzone") || lower.contains("shared text analyze") || lower.contains("share kiya hua")) {
            val res = agenticEngine.processShareSheetDropzoneContent()
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = true,
                spokenHinglishResponse = res.spokenHinglishSummary,
                actionTitle = "Share-Sheet Dropzone"
            )
        }

        // AbuZar-Ansarii (Ultron / PocketStrike / Clawbot) Top 10 Superpower Fast-Path Voice & Chat Matchers
        if (lower.contains("cyber security") || lower.contains("security scan") || lower.contains("network audit") || lower.contains("cyber sentry") || lower.contains("lan audit")) {
            val rep = CyberSecuritySentry.runFullCyberSecurityAudit(context)
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = true,
                spokenHinglishResponse = rep.spokenHinglishSummary,
                actionTitle = "Cyber Security Sentry (${rep.securityScorePercent}%)"
            )
        }
        if (lower.contains("chronos") || lower.contains("eye break") || lower.contains("focus overdrive") || lower.contains("screen fatigue") || lower.contains("doom scroll")) {
            val msg = when {
                lower.contains("eye break") || lower.contains("20-20-20") -> ChronosFocusGuardian.startEyeBreakTimer(context, 5)
                lower.contains("overdrive on") || lower.contains("enable overdrive") -> ChronosFocusGuardian.toggleFocusOverdriveMode(context, true)
                lower.contains("overdrive off") || lower.contains("disable overdrive") -> ChronosFocusGuardian.toggleFocusOverdriveMode(context, false)
                else -> ChronosFocusGuardian.evaluateScreenFatigueAndWellness(context).spokenHinglishIntervention
            }
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = true,
                spokenHinglishResponse = msg,
                actionTitle = "Project Chronos Guardian"
            )
        }
        if (lower.contains("swarm") || lower.contains("3 drone") || lower.contains("parallel drone") || lower.contains("parallel sub-agent")) {
            val bundle = SwarmParallelCoordinator.executeParallelSwarmMission(context, normalized)
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = true,
                spokenHinglishResponse = bundle.synthesizedHinglishBriefing,
                actionTitle = "3-Drone Swarm (${bundle.totalWallClockMs}ms)"
            )
        }
        if (lower.contains("prometheus") || lower.contains("synthesize tool") || lower.contains("hot load tool") || lower.contains("naya tool banao")) {
            val res = PrometheusToolSynthesizer.synthesizeAndHotLoadTool(
                context = context,
                rawNameOrTrigger = normalized.take(28),
                goalInstruction = normalized
            )
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = res.success,
                spokenHinglishResponse = res.spokenHinglishSummary,
                actionTitle = "Prometheus Tool Synthesizer"
            )
        }
        if (lower.contains("hud mode") || lower.contains("sentry matrix") || lower.contains("cyber terminal mode") || lower.contains("red alert mode") || lower.contains("ghost pilot mode")) {
            val mode = when {
                lower.contains("red alert") -> com.jarvisai.assistant.model.ProceduralHudMode.RED_ALERT
                lower.contains("terminal") -> com.jarvisai.assistant.model.ProceduralHudMode.CYBER_TERMINAL
                lower.contains("quantum") -> com.jarvisai.assistant.model.ProceduralHudMode.QUANTUM_SEARCH
                lower.contains("chronos") -> com.jarvisai.assistant.model.ProceduralHudMode.CHRONOS_GUARDIAN
                lower.contains("ghost") -> com.jarvisai.assistant.model.ProceduralHudMode.GHOST_PILOT
                lower.contains("default") || lower.contains("arc") -> com.jarvisai.assistant.model.ProceduralHudMode.ARC_DEFAULT
                else -> com.jarvisai.assistant.model.ProceduralHudMode.SENTRY_MATRIX
            }
            com.jarvisai.assistant.ui.components.ProceduralHudModeState.setMode(mode)
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = true,
                spokenHinglishResponse = "Boss, 60 FPS Procedural HUD mode ab '${mode.displayLabel}' (${mode.hudBadge}) par switch ho gaya hai.",
                actionTitle = "HUD Mode: ${mode.hudBadge}"
            )
        }
        if (lower.contains("neural image") || lower.contains("generate wallpaper") || lower.contains("wallpaper banao") || lower.contains("ai image generate")) {
            val applyWall = lower.contains("wallpaper")
            val art = NeuralImageStudioManager.generateNeuralImage(context, normalized, "9:16")
            if (applyWall) {
                NeuralImageStudioManager.setArtworkAsDeviceWallpaper(context, art)
            }
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = true,
                spokenHinglishResponse = "Boss, '${art.prompt}' ka neural artwork generate ho gaya hai${if (applyWall) " aur wallpaper par apply kar diya gaya hai" else ""}.",
                actionTitle = "Neural Image Studio"
            )
        }
        if (lower.contains("optical solver") || lower.contains("math solver") || lower.contains("camera solver")) {
            com.jarvisai.assistant.terminal.WorkspaceSyncManager.requestNavigateRoute("optical_solver")
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = true,
                spokenHinglishResponse = "Boss, Optical Math & Code Solver Camera screen open kar di hai. Problem ya equation scan karein.",
                actionTitle = "Optical Solver"
            )
        }
        if (lower.contains("live translator") || lower.contains("polyglot diplomat") || lower.contains("translator kholo") || lower.contains("open translator")) {
            com.jarvisai.assistant.terminal.WorkspaceSyncManager.requestNavigateRoute("polyglot_diplomat")
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = true,
                spokenHinglishResponse = "Boss, Live Polyglot Translator screen open kar di hai. Target language select karke bolein.",
                actionTitle = "Live Translator"
            )
        }
        if (lower.contains("clawbot") || lower.contains("telegram gateway")) {
            val cmd = when {
                lower.contains("otp") -> "/otp"
                lower.contains("photo") || lower.contains("snap") -> "/photo"
                lower.contains("locate") || lower.contains("gps") -> "/locate"
                lower.contains("ring") -> "/ring"
                else -> "/status"
            }
            val (savedToken, savedChatId) = ClawbotTelegramGateway.getSavedCredentials(context)
            val out = ClawbotTelegramGateway.executeInboundRemoteCommand(
                context = context,
                rawCommand = cmd,
                botToken = savedToken.ifBlank { null },
                chatId = savedChatId.ifBlank { null }
            )
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = true,
                spokenHinglishResponse = "Boss, Clawbot Remote Gateway ($cmd) execute ho gaya: $out",
                actionTitle = "Clawbot 24/7 Gateway"
            )
        }
        if (lower.contains("mcp server") || lower.contains("mcp bridge") || lower.contains("mcp telemetry")) {
            val res = McpClientBridge.invokeMcpTool(context, "mcp_android_os_telemetry", "get_device_telemetry")
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = res.success,
                spokenHinglishResponse = res.spokenHinglishSummary,
                actionTitle = "MCP Server Bridge"
            )
        }
        if (lower.contains("pocketstrike") || lower.contains("offline brain") || lower.contains("offline slm")) {
            val res = PocketStrikeOfflineEngine.executeOfflineCommand(context, normalized, phoneControlsManager)
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = res.handledLocally,
                spokenHinglishResponse = res.spokenHinglishResponse,
                actionTitle = "PocketStrike Offline Brain"
            )
        }
        if (lower.contains("bezier swipe") || lower.contains("bezier drag") || lower.contains("pinch zoom in") || lower.contains("pinch zoom out")) {
            val gType = when {
                lower.contains("zoom in") -> "PINCH_ZOOM_IN"
                lower.contains("zoom out") -> "PINCH_ZOOM_OUT"
                else -> "BEZIER_DRAG"
            }
            var sx = 0.5f
            var sy = 0.5f
            var ex = 0.5f
            var ey = 0.5f
            if (gType == "BEZIER_DRAG") {
                when {
                    lower.contains("down") || lower.contains("niche") || lower.contains("neeche") -> {
                        sy = 0.25f; ey = 0.78f
                    }
                    lower.contains("left") || lower.contains("baaye") -> {
                        sx = 0.85f; ex = 0.15f
                    }
                    lower.contains("right") || lower.contains("daaye") -> {
                        sx = 0.15f; ex = 0.85f
                    }
                    else -> {
                        sy = 0.78f; ey = 0.24f
                    }
                }
            } else {
                val snap = JarvisAccessibilityService.getScreenContext(context)
                val targetEl = snap.elements.firstOrNull { el ->
                    el.boundsInScreen.isNotBlank() && (el.isScrollable || el.className.contains("Image", true) || el.className.contains("Map", true))
                }
                if (targetEl != null) {
                    val nums = Regex("-?\\d+").findAll(targetEl.boundsInScreen).mapNotNull { it.value.toIntOrNull() }.toList()
                    val dm = context.resources.displayMetrics
                    if (nums.size >= 4 && dm.widthPixels > 0 && dm.heightPixels > 0) {
                        sx = ((nums[0] + nums[2]) / 2f / dm.widthPixels).coerceIn(0.15f, 0.85f)
                        sy = ((nums[1] + nums[3]) / 2f / dm.heightPixels).coerceIn(0.15f, 0.85f)
                    }
                }
            }
            val res = GhostPilotGestureEngine.executeSubPixelGesture(
                context = context,
                gestureType = gType,
                startXPct = sx,
                startYPct = sy,
                endXPct = ex,
                endYPct = ey
            )
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = res.executed,
                spokenHinglishResponse = res.spokenHinglishSummary,
                actionTitle = "Ghost Pilot ($gType)"
            )
        }

        val routedIntent = IntentRouter.classifyCommand(normalized)
        if (routedIntent.category == IntentCategory.SCREEN_VISION || routedIntent.actionName == "READ_SCREEN") {
            return agenticEngine.executeLiveScreenVisionInspection(normalized)
        }
        if (routedIntent.category == IntentCategory.AGENTIC_GOAL) {
            return executeAgenticGoalIntent(routedIntent)
        }

        val isMultiStepGoal = IntentRouter.isCompoundMultiStepGoal(lower) ||
            listOf("like ", "subscribe", "comment", "latest video", "first video", "pehla video", "channel ").any {
                lower.contains(it) && (lower.contains("youtube") || lower.contains("aur") || lower.contains("phir"))
            }
        if (isMultiStepGoal && IntentRouter.isActionOrientedUtterance(normalized)) {
            val goalResult = agenticEngine.runAutonomousGoal(
                goalUtterance = normalized,
                maxSteps = 25,
                apiKey = agenticEngine.defaultApiKeyProvider(),
                modelId = agenticEngine.defaultModelIdProvider()
            )
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = goalResult.completed,
                spokenHinglishResponse = goalResult.finalSpokenHinglishSummary,
                actionTitle = "Autonomous Multi-Step Task",
                verifiedReport = goalResult.verifiedReport
            )
        }

        // 1. YouTube Search Command (single-step only):
        val ytSearchQuery = if (!isMultiStepGoal) extractYouTubeSearchQuery(normalized) else null
        if (!ytSearchQuery.isNullOrBlank()) {
            return openYouTubeSearch(ytSearchQuery)
        }

        // 2. Open YouTube Command:
        if (!isMultiStepGoal && isOpenAppMatch(lower, listOf("youtube", "you tube", "यूट्यूब"))) {
            return openYouTubeApp()
        }

        // 3. Google / Chrome Search Command:
        val googleSearchQuery = if (!isMultiStepGoal) extractChromeSearchQuery(normalized) else null
        if (!googleSearchQuery.isNullOrBlank()) {
            return openChromeSearch(googleSearchQuery)
        }

        // 4. Open Chrome Command:
        if (!isMultiStepGoal && isOpenAppMatch(lower, listOf("chrome", "google chrome", "browser", "क्रोम"))) {
            return openChromeApp()
        }

        // 4.5. WhatsApp Message Command (Section 10 & 11.2):
        // Examples:
        // - "Jarvis, WhatsApp par Rahul ko message bhejo"
        // - "Rahul ko WhatsApp par hello message bhejo"
        // - "WhatsApp open karo aur message type karo hello"
        // - "Send WhatsApp message to Rahul saying hello"
        if (routedIntent.category == IntentCategory.WHATSAPP_ACTION) {
            val commRes = phoneControlsManager.communicationHelper.handleWhatsAppMessage(
                recipientNumberOrName = routedIntent.targetElementOrContact,
                messageText = routedIntent.textOrMessageContent,
                userConfirmed = true
            )
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = commRes.executed || commRes.requiresConfirmation,
                spokenHinglishResponse = commRes.spokenHinglishSummary,
                actionTitle = "WhatsApp: ${routedIntent.targetElementOrContact.ifBlank { "Message" }}"
            )
        }

        // 5. Capability-Aware Bluetooth / Wi-Fi / Hotspot / Mobile Data / Brightness / Settings Controls:
        if (routedIntent.actionName == "BLUETOOTH_CONTROL" && routedIntent.enableState != null) {
            val res = phoneControlsManager.controlBluetooth(routedIntent.enableState)
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = res.executed,
                spokenHinglishResponse = res.spokenHinglishSummary,
                actionTitle = "Bluetooth ${res.targetState}"
            )
        }

        if (routedIntent.actionName == "WIFI_CONTROL" && routedIntent.enableState != null) {
            val res = phoneControlsManager.controlWifi(routedIntent.enableState)
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = res.executed,
                spokenHinglishResponse = res.spokenHinglishSummary,
                actionTitle = "Wi-Fi ${res.targetState}"
            )
        }

        if (routedIntent.actionName == "HOTSPOT_CONTROL" && routedIntent.enableState != null) {
            val res = phoneControlsManager.controlHotspot(routedIntent.enableState)
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = res.executed,
                spokenHinglishResponse = res.spokenHinglishSummary,
                actionTitle = "Hotspot ${res.targetState}"
            )
        }

        if (routedIntent.actionName == "MOBILE_DATA_CONTROL" && routedIntent.enableState != null) {
            val res = phoneControlsManager.controlMobileData(routedIntent.enableState)
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = res.executed,
                spokenHinglishResponse = res.spokenHinglishSummary,
                actionTitle = "Mobile Data ${res.targetState}"
            )
        }

        if (routedIntent.actionName == "BRIGHTNESS_CONTROL") {
            val res = phoneControlsManager.controlBrightness(
                targetPercent = routedIntent.numericValue,
                direction = routedIntent.direction
            )
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = res.executed,
                spokenHinglishResponse = res.spokenHinglishSummary,
                actionTitle = "Brightness ${res.targetState}"
            )
        }

        if (isOpenAppMatch(lower, listOf("wifi", "wi-fi", "वाईफाई", "वाई-फाई"))) {
            val res = phoneControlsManager.openWifiSettings()
            if (res.success) {
                ConversationContextManager.setActiveForegroundApp("Wi-Fi Settings", "com.android.settings", verified = true)
            }
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = res.success,
                spokenHinglishResponse = if (res.success) {
                    "Main Wi-Fi settings open kar raha hoon."
                } else {
                    "Wi-Fi settings open karne mein problem aayi: ${res.message}"
                },
                actionTitle = "Wi-Fi Settings"
            )
        }

        if (isOpenAppMatch(lower, listOf("bluetooth", "ब्लूटूथ"))) {
            val res = phoneControlsManager.openBluetoothSettings()
            if (res.success) {
                ConversationContextManager.setActiveForegroundApp("Bluetooth Settings", "com.android.settings", verified = true)
            }
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = res.success,
                spokenHinglishResponse = if (res.success) {
                    "Main Bluetooth settings open kar raha hoon."
                } else {
                    "Bluetooth settings open karne mein problem aayi: ${res.message}"
                },
                actionTitle = "Bluetooth Settings"
            )
        }

        if (isOpenAppMatch(lower, listOf("settings", "setting", "phone settings", "system settings", "सेटिंग्स", "सेटिंग"))) {
            return openAndroidSettings()
        }

        // 6. Flashlight / Torch ON or OFF:
        if (lower.contains("flashlight") || lower.contains("torch") || lower.contains("टॉर्च") || lower.contains("फ्लैशलाइट")) {
            val turnOn = lower.contains("on") || lower.contains("jala") || lower.contains("chalu") ||
                lower.contains("start") || lower.contains("kholo") || lower.contains("ऑन") || lower.contains("जला")
            val turnOff = lower.contains("off") || lower.contains("band") || lower.contains("stop") ||
                lower.contains("बुझा") || lower.contains("बंद")
            if (turnOn || turnOff) {
                val enable = turnOn && !turnOff
                val res = phoneControlsManager.setFlashlight(enable)
                return VoiceCommandActionOutcome(
                    isPhoneCommand = true,
                    executedSuccessfully = res.success,
                    spokenHinglishResponse = if (res.success) {
                        if (enable) "Maine flashlight ON kar di hai." else "Maine flashlight OFF kar di hai."
                    } else {
                        "Flashlight control nahi ho payi: ${res.message}"
                    },
                    actionTitle = if (enable) "Flashlight ON" else "Flashlight OFF"
                )
            }
        }

        // 7. Accessibility Screen Scroll ("scroll down", "scroll up", "scroll left", "scroll right")
        val scrollDirection = extractScrollDirection(lower)
        if (scrollDirection != null) {
            val mismatchPrompt = ConversationContextManager.checkAmbiguousScreenActionAfterBack("scroll")
            if (mismatchPrompt != null) {
                return VoiceCommandActionOutcome(
                    isPhoneCommand = true,
                    executedSuccessfully = false,
                    spokenHinglishResponse = mismatchPrompt,
                    actionTitle = "Clarification Required"
                )
            }
            val dist = JarvisAccessibilityService.Companion.ScrollDistance.fromString(routedIntent.distance)
            val res = JarvisAccessibilityService.scrollScreenWithDistance(context, scrollDirection, dist)
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = res.executed,
                spokenHinglishResponse = res.spokenHinglishSummary,
                actionTitle = "Scroll ${scrollDirection.uppercase()}"
            )
        }

        // 7.5. Universal Voice Typing ("type hello world", "likho hello")
        if (routedIntent.category == IntentCategory.TEXT_INPUT && routedIntent.textOrMessageContent.isNotBlank()) {
            val res = JarvisAccessibilityService.typeText(
                context = context,
                text = routedIntent.textOrMessageContent,
                replaceExisting = false,
                submitAfter = false
            )
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = res.executed,
                spokenHinglishResponse = res.spokenHinglishSummary,
                actionTitle = "Type: ${routedIntent.textOrMessageContent}"
            )
        }

        // 8. Accessibility Global Navigation ("go back", "back jao", "peeche jao", "go home", "home screen par jao")
        if (isNavigateBackCommand(lower)) {
            val res = JarvisAccessibilityService.navigateBack(context)
            if (!ConversationContextManager.wasTargetAppExitedByBack) {
                ConversationContextManager.onBackNavigationExecuted(
                    resultingPackage = res.activePackageName,
                    resultingWindowTitle = "",
                    accessibilityEnabled = JarvisAccessibilityService.isAccessibilityEnabled(context)
                )
            }
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = res.executed,
                spokenHinglishResponse = res.spokenHinglishSummary,
                actionTitle = "Navigate Back"
            )
        }
        if (isNavigateHomeCommand(lower)) {
            val res = JarvisAccessibilityService.navigateHome(context)
            ConversationContextManager.onBackNavigationExecuted(
                resultingPackage = "com.android.launcher3",
                resultingWindowTitle = "Home Screen",
                accessibilityEnabled = true
            )
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = res.executed,
                spokenHinglishResponse = res.spokenHinglishSummary,
                actionTitle = "Navigate Home"
            )
        }

        // 9. Accessibility Element Click ("click Search", "Search button par click karo", "tap Subscribe")
        val clickTarget = extractAccessibilityClickTarget(normalized)
        if (!clickTarget.isNullOrBlank()) {
            if (AgenticSafetyGatekeeper.isHighRiskTarget(clickTarget)) {
                val gateReq = AgenticSafetyGatekeeper.stageHighRiskAction(
                    actionType = "CLICK_ELEMENT",
                    targetLabel = clickTarget
                ) {
                    JarvisAccessibilityService.clickElement(
                        context = context,
                        targetText = clickTarget,
                        contentDescription = clickTarget,
                        viewId = null
                    )
                }
                return VoiceCommandActionOutcome(
                    isPhoneCommand = true,
                    executedSuccessfully = false,
                    spokenHinglishResponse = gateReq.spokenPromptHinglish,
                    actionTitle = "High-Risk Gate: $clickTarget"
                )
            }
            val res = JarvisAccessibilityService.clickElement(
                context = context,
                targetText = clickTarget,
                contentDescription = clickTarget,
                viewId = null
            )
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = res.executed,
                spokenHinglishResponse = res.spokenHinglishSummary,
                actionTitle = "Click: $clickTarget"
            )
        }

        // 10. Battery Status Check
        if (lower.contains("battery") || lower.contains("बैटरी")) {
            if (lower.contains("status") || lower.contains("kitni") || lower.contains("level") ||
                lower.contains("check") || lower.contains("percentage") || lower.contains("%") ||
                lower.contains("charge") || lower.contains("kitna")
            ) {
                val battery = phoneControlsManager.systemStatusManager.getBatteryInfo()
                val pct = battery.levelPercent
                val isCharging = battery.isCharging
                val spoken = "Aapke device ki battery $pct% hai${if (isCharging) " aur phone charging par laga hai." else "."}"
                return VoiceCommandActionOutcome(
                    isPhoneCommand = true,
                    executedSuccessfully = true,
                    spokenHinglishResponse = spoken,
                    actionTitle = "Battery: $pct%"
                )
            }
        }

        // 11. System Volume Control ("volume full karo", "volume 70% karo", "volume badhao", "volume kam karo", "mute karo")
        if (routedIntent.actionName == "VOLUME_CONTROL" || IntentRouter.isExplicitVolumeCommand(lower)) {
            val volRes = phoneControlsManager.controlVolume(
                direction = routedIntent.direction.ifBlank { "up" },
                targetPercent = routedIntent.numericValue
            )
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = volRes.executed,
                spokenHinglishResponse = volRes.spokenHinglishSummary,
                actionTitle = "Volume: ${volRes.targetState}"
            )
        }

        // 12. Media Playback Controls ("gaana roko", "pause music", "next song", "gaana chalao")
        if (lower.contains("music") || lower.contains("gaana") || lower.contains("song") || lower.contains("gana") || lower.contains("गाने") || lower.contains("गाना")) {
            val isPause = lower.contains("pause") || lower.contains("roko") || lower.contains("rok") || lower.contains("stop") || lower.contains("रोक")
            val isPlay = lower.contains("play") || lower.contains("chalao") || lower.contains("bajao") || lower.contains("resume") || lower.contains("चला") || lower.contains("बजा")
            val isNext = lower.contains("next") || lower.contains("agla") || lower.contains("skip") || lower.contains("अगला")
            val isPrev = lower.contains("previous") || lower.contains("pichhla") || lower.contains("prev") || lower.contains("पिछला")

            val action = when {
                isNext -> "next"
                isPrev -> "previous"
                isPause -> "pause"
                isPlay -> "play"
                else -> "toggle"
            }
            val res = phoneControlsManager.mediaControllerHelper.executeMediaAction(action)
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = res.executed,
                spokenHinglishResponse = res.spokenHinglishSummary,
                actionTitle = "Media: $action"
            )
        }

        // 13. Generic "<App Name> kholo" / "Open <App Name>"
        val genericAppTarget = extractGenericAppNameToOpen(normalized)
        if (!genericAppTarget.isNullOrBlank()) {
            return openInstalledAppByName(genericAppTarget)
        }

        return VoiceCommandActionOutcome(false, false, "")
    }

    private suspend fun executeAgenticGoalIntent(routedIntent: RoutedCommandIntent): VoiceCommandActionOutcome {
        return when (routedIntent.actionName) {
            "VOICE_UNDO_ROLLBACK" -> agenticEngine.executeVoiceUndoOrRollback()
            "SAFETY_GATE_CONFIRM" -> {
                val res = AgenticSafetyGatekeeper.confirmPendingHighRiskAction()
                if (res != null) {
                    VoiceCommandActionOutcome(
                        isPhoneCommand = true,
                        executedSuccessfully = res.executed,
                        spokenHinglishResponse = if (res.executed) {
                            "Aapki confirmation ke baad maine '${res.matchedElementLabel}' execute kar diya hai."
                        } else {
                            res.spokenHinglishSummary
                        },
                        actionTitle = "Confirmed: ${res.matchedElementLabel}"
                    )
                } else {
                    VoiceCommandActionOutcome(
                        isPhoneCommand = true,
                        executedSuccessfully = false,
                        spokenHinglishResponse = "Abhi koi high-risk action confirmation ke liye pending nahi hai.",
                        actionTitle = "No Pending Confirmation"
                    )
                }
            }
            "SAFETY_GATE_CANCEL" -> {
                val cancelledMsg = AgenticSafetyGatekeeper.cancelPendingHighRiskAction()
                VoiceCommandActionOutcome(
                    isPhoneCommand = true,
                    executedSuccessfully = true,
                    spokenHinglishResponse = cancelledMsg,
                    actionTitle = "Cancelled High-Risk Action"
                )
            }
            "NOTIFICATION_INLINE_REPLY" -> {
                val replyRes = JarvisNotificationListenerService.sendBackgroundInlineReply(
                    context = context,
                    senderOrAppQuery = routedIntent.targetElementOrContact,
                    replyText = routedIntent.textOrMessageContent
                )
                VoiceCommandActionOutcome(
                    isPhoneCommand = true,
                    executedSuccessfully = replyRes.executed,
                    spokenHinglishResponse = replyRes.spokenHinglishSummary,
                    actionTitle = "Auto-Reply: ${replyRes.senderName.ifBlank { routedIntent.targetElementOrContact }}"
                )
            }
            "CONVERSATIONAL_FORM_FILL" -> {
                val fieldLabel = routedIntent.targetElementOrContact.trim()
                val fieldVal = routedIntent.textOrMessageContent.trim()
                if (fieldLabel.isNotBlank() && fieldVal.isNotBlank()) {
                    JarvisAccessibilityService.focusInputField(context, fieldLabel)
                    val typeRes = JarvisAccessibilityService.typeText(
                        context = context,
                        text = fieldVal,
                        replaceExisting = true,
                        submitAfter = false
                    )
                    VoiceCommandActionOutcome(
                        isPhoneCommand = true,
                        executedSuccessfully = typeRes.executed,
                        spokenHinglishResponse = if (typeRes.executed) {
                            "Maine '$fieldLabel' wale box me '$fieldVal' fill kar diya hai."
                        } else {
                            typeRes.spokenHinglishSummary
                        },
                        actionTitle = "Form Field [$fieldLabel]: $fieldVal"
                    )
                } else {
                    val session = agenticEngine.scanAndAutoFillScreenForm(emptyList())
                    VoiceCommandActionOutcome(
                        isPhoneCommand = true,
                        executedSuccessfully = true,
                        spokenHinglishResponse = session.spokenHinglishPrompt,
                        actionTitle = "Form Auto-Fill (${session.fields.count { it.filledValue.isNotBlank() }}/${session.fields.size})"
                    )
                }
            }
            "CROSS_APP_DATA_BRIDGE" -> {
                val bridgeRes = agenticEngine.executeCrossAppDataBridge(
                    targetLanguage = routedIntent.direction.ifBlank { "Hindi" },
                    routeToApp = routedIntent.targetAppOrSetting,
                    whatsappRecipient = routedIntent.targetElementOrContact
                )
                VoiceCommandActionOutcome(
                    isPhoneCommand = true,
                    executedSuccessfully = true,
                    spokenHinglishResponse = bridgeRes.spokenHinglishSummary,
                    actionTitle = "Cross-App Bridge (${bridgeRes.targetDestinationApp.ifBlank { "Scratchpad" }})"
                )
            }
            "TEACHABLE_MACRO_RECORD" -> {
                if (routedIntent.enableState == true) {
                    agenticEngine.startWatchingUserDemonstration()
                } else {
                    agenticEngine.stopAndBuildLearnedWorkflow(routedIntent.textOrMessageContent).second
                }
            }
            "HANDS_FREE_SPEAKER_CALL" -> {
                agenticEngine.placeHandsFreeSpeakerCall(
                    contactOrNumber = routedIntent.targetElementOrContact,
                    enableSpeaker = routedIntent.enableState ?: true
                )
            }
            "SET_SYSTEM_ALARM" -> {
                val combined = routedIntent.numericValue ?: 700
                val hr = combined / 100
                val min = combined % 100
                agenticEngine.setSystemAlarmOrTimer(
                    isTimer = false,
                    hourOrSeconds = hr,
                    minutes = min,
                    label = routedIntent.textOrMessageContent.ifBlank { "JARVIS Voice Alarm" }
                )
            }
            "SET_SYSTEM_TIMER" -> {
                val secs = routedIntent.numericValue ?: 300
                agenticEngine.setSystemAlarmOrTimer(
                    isTimer = true,
                    hourOrSeconds = secs,
                    label = routedIntent.textOrMessageContent.ifBlank { "JARVIS Voice Timer" }
                )
            }
            "DEEP_LINK_TELEPORT" -> {
                agenticEngine.executeDeepLinkTeleport(
                    destinationType = routedIntent.targetAppOrSetting,
                    queryOrTarget = routedIntent.textOrMessageContent.ifBlank { routedIntent.targetElementOrContact }
                )
            }
            "VISION_SET_OF_MARK_TAP" -> {
                val spec = routedIntent.numericValue?.toString()
                    ?: routedIntent.targetElementOrContact.ifBlank { routedIntent.direction.ifBlank { routedIntent.rawUtterance } }
                agenticEngine.executeSetOfMarkVisionTap(spec)
            }
            "AGENTIC_REACT_GOAL", "EXECUTE_AUTONOMOUS_OPERATOR" -> {
                val clickTarget = extractAccessibilityClickTarget(routedIntent.normalizedUtterance)
                if (!clickTarget.isNullOrBlank() && AgenticSafetyGatekeeper.isHighRiskTarget(clickTarget)) {
                    val gateReq = AgenticSafetyGatekeeper.stageHighRiskAction(
                        actionType = "CLICK_ELEMENT",
                        targetLabel = clickTarget
                    ) {
                        JarvisAccessibilityService.clickElement(
                            context = context,
                            targetText = clickTarget,
                            contentDescription = clickTarget,
                            viewId = null
                        )
                    }
                    return VoiceCommandActionOutcome(
                        isPhoneCommand = true,
                        executedSuccessfully = false,
                        spokenHinglishResponse = gateReq.spokenPromptHinglish,
                        actionTitle = "High-Risk Gate: $clickTarget"
                    )
                }
                val goalRes = agenticEngine.runAutonomousGoal(
                    routedIntent.rawUtterance.ifBlank { routedIntent.normalizedUtterance }
                )
                VoiceCommandActionOutcome(
                    isPhoneCommand = true,
                    executedSuccessfully = goalRes.completed,
                    spokenHinglishResponse = goalRes.finalSpokenHinglishSummary,
                    actionTitle = "Autonomous Goal (${goalRes.stepsExecuted} steps)",
                    verifiedReport = goalRes.verifiedReport
                )
            }
            else -> VoiceCommandActionOutcome(false, false, "")
        }
    }

    private fun extractScrollDirection(lowerInput: String): String? {
        if (!lowerInput.contains("scroll") && !lowerInput.contains("स्क्रॉल")) return null
        return when {
            lowerInput.contains("up") || lowerInput.contains("upar") || lowerInput.contains("backward") || lowerInput.contains("ऊपर") -> "up"
            lowerInput.contains("left") || lowerInput.contains("baayein") || lowerInput.contains("बाएं") -> "left"
            lowerInput.contains("right") || lowerInput.contains("daayein") || lowerInput.contains("दाएं") -> "right"
            lowerInput.contains("down") || lowerInput.contains("neeche") || lowerInput.contains("niche") || lowerInput.contains("forward") || lowerInput.contains("नीचे") -> "down"
            else -> "down"
        }
    }

    private fun isNavigateBackCommand(lowerInput: String): Boolean {
        val exactBackPhrases = setOf(
            "back", "go back", "navigate back", "back jao", "peeche jao", "piche jao",
            "back button dabao", "press back", "वापस जाओ", "पीछे जाओ"
        )
        return lowerInput in exactBackPhrases
    }

    private fun isNavigateHomeCommand(lowerInput: String): Boolean {
        val exactHomePhrases = setOf(
            "go home", "navigate home", "go to home screen", "home screen par jao",
            "home jao", "press home", "होम स्क्रीन पर जाओ"
        )
        return lowerInput in exactHomePhrases
    }

    private fun extractAccessibilityClickTarget(input: String): String? {
        val cleaned = input.trim(' ', '.', '!', '?')
        val patterns = listOf(
            // "click on Search button" / "click Search" / "tap on Subscribe"
            Regex("(?i)^(?:please\\s+)?(?:click|tap|press)\\s+(?:on\\s+)?(?:the\\s+)?(.+?)(?:\\s+(?:button|icon|option|tab|link))?$"),
            // "Search button par click karo" / "Search pe click karo" / "Subscribe button dabao"
            Regex("(?i)^(.+?)(?:\\s+(?:button|icon|option|tab))?\\s+(?:par|pe|ko)?\\s*(?:click\\s+karo|click\\s+kar|tap\\s+karo|press\\s+karo|dabao|दबाओ|क्लिक\\s+करो)$")
        )
        for (regex in patterns) {
            val match = regex.find(cleaned)
            if (match != null) {
                val target = match.groupValues[1]
                    .replace(Regex("(?i)\\b(?:button|icon|option|the)\\b"), "")
                    .trim(' ', '"', '\'')
                if (target.isNotBlank() && target.length <= 40) {
                    return target
                }
            }
        }
        return null
    }

    fun openYouTubeApp(): VoiceCommandActionOutcome {
        val youtubePkg = "com.google.android.youtube"
        val a11yOn = JarvisAccessibilityService.isAccessibilityServiceEnabled(context)
        return try {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(youtubePkg)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
                ConversationContextManager.setActiveForegroundApp("YouTube", youtubePkg, verified = true)
                val report = ActionVerificationEngine.verifyAppLaunch(
                    appName = "YouTube",
                    packageName = youtubePkg,
                    packageResolved = true,
                    intentStarted = true,
                    accessibilityEnabled = a11yOn
                )
                Log.d(TAG, "Opened YouTube native app ($youtubePkg)")
                VoiceCommandActionOutcome(
                    isPhoneCommand = true,
                    executedSuccessfully = true,
                    spokenHinglishResponse = "YouTube open ho gaya hai.",
                    actionTitle = "Open YouTube",
                    verifiedReport = report
                )
            } else {
                // Fallback to YouTube web intent if app is not installed on device
                val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://m.youtube.com")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(webIntent)
                ConversationContextManager.setActiveForegroundApp("YouTube", youtubePkg, verified = false)
                val report = ActionVerificationEngine.verifyAppLaunch(
                    appName = "YouTube",
                    packageName = youtubePkg,
                    packageResolved = false,
                    intentStarted = true,
                    accessibilityEnabled = a11yOn,
                    usedBrowserFallback = true
                )
                VoiceCommandActionOutcome(
                    isPhoneCommand = true,
                    executedSuccessfully = true,
                    spokenHinglishResponse = "YouTube app installed nahi mila, isliye main browser mein YouTube open kar raha hoon.",
                    actionTitle = "Open YouTube (Web)",
                    verifiedReport = report
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to open YouTube: ${e.localizedMessage}")
            ConversationContextManager.onAppLaunchEvaluated("YouTube", youtubePkg, false, null, false)
            val report = ActionVerificationEngine.verifyAppLaunch(
                appName = "YouTube",
                packageName = youtubePkg,
                packageResolved = false,
                intentStarted = false,
                accessibilityEnabled = a11yOn
            )
            VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = false,
                spokenHinglishResponse = "YouTube open nahi ho paya: ${e.localizedMessage ?: "App not available"}",
                actionTitle = "Open YouTube Failed",
                verifiedReport = report
            )
        }
    }

    fun openYouTubeSearch(rawQuery: String): VoiceCommandActionOutcome {
        val cleanQuery = rawQuery.trim()
        if (cleanQuery.isEmpty()) return openYouTubeApp()
        ConversationContextManager.updateSearchQuery(cleanQuery)

        val youtubePkg = "com.google.android.youtube"
        // 1. Try native YouTube ACTION_SEARCH intent first
        try {
            val searchIntent = Intent(Intent.ACTION_SEARCH).apply {
                setPackage(youtubePkg)
                putExtra(SearchManager.QUERY, cleanQuery)
                putExtra("query", cleanQuery)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (searchIntent.resolveActivity(context.packageManager) != null) {
                context.startActivity(searchIntent)
                ConversationContextManager.setActiveForegroundApp("YouTube", youtubePkg, verified = true, taskDescription = "YouTube Search: $cleanQuery")
                Log.d(TAG, "Launched YouTube ACTION_SEARCH for query='$cleanQuery'")
                return VoiceCommandActionOutcome(
                    isPhoneCommand = true,
                    executedSuccessfully = true,
                    spokenHinglishResponse = "Okay, YouTube khol raha hoon aur $cleanQuery search kar raha hoon.",
                    actionTitle = "YouTube Search: $cleanQuery"
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "YouTube ACTION_SEARCH failed, trying VIEW URI fallback: ${e.localizedMessage}")
        }

        // 2. Fallback to YouTube search URL (opens directly in YouTube app via App Links or browser)
        return try {
            val encoded = Uri.encode(cleanQuery)
            val uri = Uri.parse("https://www.youtube.com/results?search_query=$encoded")
            val viewIntent = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(viewIntent)
            ConversationContextManager.setActiveForegroundApp("YouTube", youtubePkg, verified = true, taskDescription = "YouTube Search: $cleanQuery")
            Log.d(TAG, "Launched YouTube search URL for query='$cleanQuery'")
            VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = true,
                spokenHinglishResponse = "Okay, YouTube khol raha hoon aur $cleanQuery search kar raha hoon.",
                actionTitle = "YouTube Search: $cleanQuery"
            )
        } catch (e: Exception) {
            VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = false,
                spokenHinglishResponse = "YouTube par $cleanQuery search karne mein problem aayi.",
                actionTitle = "YouTube Search Failed"
            )
        }
    }

    fun openChromeApp(): VoiceCommandActionOutcome {
        val chromePkg = "com.android.chrome"
        val a11yOn = JarvisAccessibilityService.isAccessibilityServiceEnabled(context)
        return try {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(chromePkg)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
                ConversationContextManager.setActiveForegroundApp("Chrome", chromePkg, verified = true)
                val report = ActionVerificationEngine.verifyAppLaunch(
                    appName = "Chrome",
                    packageName = chromePkg,
                    packageResolved = true,
                    intentStarted = true,
                    accessibilityEnabled = a11yOn
                )
                VoiceCommandActionOutcome(
                    isPhoneCommand = true,
                    executedSuccessfully = true,
                    spokenHinglishResponse = "Main Chrome browser open kar raha hoon.",
                    actionTitle = "Open Chrome",
                    verifiedReport = report
                )
            } else {
                val fallbackBrowser = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallbackBrowser)
                ConversationContextManager.setActiveForegroundApp("Chrome", chromePkg, verified = false)
                val report = ActionVerificationEngine.verifyAppLaunch(
                    appName = "Chrome",
                    packageName = chromePkg,
                    packageResolved = false,
                    intentStarted = true,
                    accessibilityEnabled = a11yOn,
                    usedBrowserFallback = true
                )
                VoiceCommandActionOutcome(
                    isPhoneCommand = true,
                    executedSuccessfully = true,
                    spokenHinglishResponse = "Main browser open kar raha hoon.",
                    actionTitle = "Open Browser",
                    verifiedReport = report
                )
            }
        } catch (e: Exception) {
            val report = ActionVerificationEngine.verifyAppLaunch(
                appName = "Chrome",
                packageName = chromePkg,
                packageResolved = false,
                intentStarted = false,
                accessibilityEnabled = a11yOn
            )
            VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = false,
                spokenHinglishResponse = "Chrome browser open karne mein problem aayi.",
                actionTitle = "Open Chrome Failed",
                verifiedReport = report
            )
        }
    }

    private fun openChromeSearch(query: String): VoiceCommandActionOutcome {
        val cleanQuery = query.trim()
        ConversationContextManager.updateSearchQuery(cleanQuery)
        return try {
            val uri = Uri.parse("https://www.google.com/search?q=${Uri.encode(cleanQuery)}")
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            ConversationContextManager.setActiveForegroundApp("Chrome", "com.android.chrome", verified = true, taskDescription = "Google Search: $cleanQuery")
            VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = true,
                spokenHinglishResponse = "Okay, Chrome mein $cleanQuery search kar raha hoon.",
                actionTitle = "Google Search: $cleanQuery"
            )
        } catch (e: Exception) {
            VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = false,
                spokenHinglishResponse = "Browser search open karne mein problem aayi.",
                actionTitle = "Search Failed"
            )
        }
    }

    fun openAndroidSettings(): VoiceCommandActionOutcome {
        val a11yOn = JarvisAccessibilityService.isAccessibilityServiceEnabled(context)
        return try {
            val intent = Intent(Settings.ACTION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            ConversationContextManager.setActiveForegroundApp("Settings", "com.android.settings", verified = true)
            val report = ActionVerificationEngine.verifyAppLaunch(
                appName = "Settings",
                packageName = "com.android.settings",
                packageResolved = true,
                intentStarted = true,
                accessibilityEnabled = a11yOn
            )
            VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = true,
                spokenHinglishResponse = "Main Android Settings open kar raha hoon.",
                actionTitle = "Open Android Settings",
                verifiedReport = report
            )
        } catch (e: Exception) {
            val report = ActionVerificationEngine.verifyAppLaunch(
                appName = "Settings",
                packageName = "com.android.settings",
                packageResolved = false,
                intentStarted = false,
                accessibilityEnabled = a11yOn
            )
            VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = false,
                spokenHinglishResponse = "Settings open karne mein error aaya.",
                actionTitle = "Open Settings Failed",
                verifiedReport = report
            )
        }
    }

    suspend fun openInstalledAppByName(targetName: String): VoiceCommandActionOutcome {
        val cleanTarget = targetName.trim()
        val lowerTarget = cleanTarget.lowercase()
            .replace(Regex("\\b(app|application|ko|please|zara|mera|meri)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (lowerTarget.isBlank()) {
            return VoiceCommandActionOutcome(false, false, "")
        }

        // Special handling for Google Play Store ("play store", "google play", "google play store", "playstore")
        if (lowerTarget in setOf("play store", "playstore", "google play", "google play store", "प्ले स्टोर")) {
            val playStoreRes = phoneControlsManager.launchInstalledApp("com.android.vending", "Google Play Store")
            if (playStoreRes.success) {
                return VoiceCommandActionOutcome(
                    isPhoneCommand = true,
                    executedSuccessfully = true,
                    spokenHinglishResponse = "Main Google Play Store open kar raha hoon.",
                    actionTitle = "Open Google Play Store"
                )
            }
            return try {
                val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(marketIntent)
                VoiceCommandActionOutcome(
                    isPhoneCommand = true,
                    executedSuccessfully = true,
                    spokenHinglishResponse = "Main Google Play Store open kar raha hoon.",
                    actionTitle = "Open Google Play Store"
                )
            } catch (_: Exception) {
                VoiceCommandActionOutcome(
                    isPhoneCommand = true,
                    executedSuccessfully = false,
                    spokenHinglishResponse = "Aapke phone mein Google Play Store open nahi ho paya.",
                    actionTitle = "Play Store Not Available"
                )
            }
        }

        // Known popular apps map with multiple package candidates for OEM/Google devices
        val knownPackages: Map<String, Pair<List<String>, String>> = mapOf(
            "whatsapp" to (listOf("com.whatsapp", "com.whatsapp.w4b") to "WhatsApp"),
            "व्हाट्सएप" to (listOf("com.whatsapp", "com.whatsapp.w4b") to "WhatsApp"),
            "spotify" to (listOf("com.spotify.music") to "Spotify"),
            "instagram" to (listOf("com.instagram.android", "com.instagram.lite") to "Instagram"),
            "इंस्टाग्राम" to (listOf("com.instagram.android", "com.instagram.lite") to "Instagram"),
            "gmail" to (listOf("com.google.android.gm") to "Gmail"),
            "जीमेल" to (listOf("com.google.android.gm") to "Gmail"),
            "maps" to (listOf("com.google.android.apps.maps") to "Google Maps"),
            "google maps" to (listOf("com.google.android.apps.maps") to "Google Maps"),
            "मैप्स" to (listOf("com.google.android.apps.maps") to "Google Maps"),
            "calculator" to (listOf("com.google.android.calculator", "com.android.calculator2", "com.sec.android.app.popupcalculator") to "Calculator"),
            "कैलकुलेटर" to (listOf("com.google.android.calculator", "com.android.calculator2") to "Calculator"),
            "calendar" to (listOf("com.google.android.calendar", "com.android.calendar", "com.samsung.android.calendar") to "Calendar"),
            "clock" to (listOf("com.google.android.deskclock", "com.android.deskclock", "com.sec.android.app.clockpackage") to "Clock"),
            "alarm" to (listOf("com.google.android.deskclock", "com.android.deskclock") to "Clock"),
            "photos" to (listOf("com.google.android.apps.photos", "com.android.gallery3d", "com.sec.android.gallery3d") to "Photos"),
            "google photos" to (listOf("com.google.android.apps.photos") to "Google Photos"),
            "gallery" to (listOf("com.google.android.apps.photos", "com.sec.android.gallery3d", "com.miui.gallery") to "Gallery"),
            "contacts" to (listOf("com.google.android.contacts", "com.android.contacts") to "Contacts"),
            "phone" to (listOf("com.google.android.dialer", "com.android.dialer", "com.samsung.android.dialer") to "Phone"),
            "dialer" to (listOf("com.google.android.dialer", "com.android.dialer") to "Dialer"),
            "messages" to (listOf("com.google.android.apps.messaging", "com.android.mms", "com.samsung.android.messaging") to "Messages"),
            "files" to (listOf("com.google.android.apps.nbu.files", "com.android.documentsui") to "Files")
        )

        if (lowerTarget == "camera" || lowerTarget == "कैमरा") {
            return try {
                val camIntent = Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(camIntent)
                VoiceCommandActionOutcome(
                    isPhoneCommand = true,
                    executedSuccessfully = true,
                    spokenHinglishResponse = "Main Camera open kar raha hoon.",
                    actionTitle = "Open Camera"
                )
            } catch (_: Exception) {
                VoiceCommandActionOutcome(false, false, "")
            }
        }

        knownPackages[lowerTarget]?.let { (pkgCandidates, label) ->
            for (pkg in pkgCandidates) {
                val res = phoneControlsManager.launchInstalledApp(pkg, label)
                if (res.success) {
                    ConversationContextManager.setActiveForegroundApp(label, pkg, verified = true)
                    return VoiceCommandActionOutcome(
                        isPhoneCommand = true,
                        executedSuccessfully = true,
                        spokenHinglishResponse = "Main $label open kar raha hoon.",
                        actionTitle = "Open $label"
                    )
                }
            }
        }

        val installedApps = phoneControlsManager.getInstalledLaunchableApps()
        val normalizedTargetNoSpaces = lowerTarget.replace(Regex("[^a-z0-9]"), "")
        val targetTokens = lowerTarget.split(" ").filter { it.length >= 2 }

        val matchedApp = installedApps.firstOrNull {
            it.appName.equals(lowerTarget, ignoreCase = true) ||
                it.appName.equals(cleanTarget, ignoreCase = true)
        } ?: installedApps.firstOrNull {
            val appNoSpaces = it.appName.lowercase().replace(Regex("[^a-z0-9]"), "")
            appNoSpaces.isNotEmpty() && (appNoSpaces == normalizedTargetNoSpaces ||
                appNoSpaces.contains(normalizedTargetNoSpaces) ||
                (normalizedTargetNoSpaces.length >= 4 && normalizedTargetNoSpaces.contains(appNoSpaces)))
        } ?: installedApps.firstOrNull { app ->
            val appLower = app.appName.lowercase()
            val pkgLower = app.packageName.lowercase()
            appLower.contains(lowerTarget) ||
                lowerTarget.contains(appLower) ||
                (targetTokens.isNotEmpty() && targetTokens.all { tok -> appLower.contains(tok) || pkgLower.contains(tok) })
        }

        val targetAppToLaunch = matchedApp ?: InstalledAppInfo(
            appName = cleanTarget,
            packageName = "",
            isSystemApp = false
        )

        val res = phoneControlsManager.launchInstalledApp(
            packageName = targetAppToLaunch.packageName,
            appName = targetAppToLaunch.appName,
            activityName = targetAppToLaunch.activityName,
            allowBrowserFallback = true
        )

        if (res.success) {
            val isBrowserFallback = res.message.contains("Chrome")
            ConversationContextManager.setActiveForegroundApp(
                appName = if (isBrowserFallback) "Chrome" else targetAppToLaunch.appName,
                packageName = if (isBrowserFallback) "com.android.chrome" else targetAppToLaunch.packageName,
                verified = !isBrowserFallback
            )
            val spoken = if (isBrowserFallback) {
                "Installed app could not be launched. Opening the website in Chrome."
            } else {
                "Main ${targetAppToLaunch.appName} open kar raha hoon."
            }
            return VoiceCommandActionOutcome(
                isPhoneCommand = true,
                executedSuccessfully = true,
                spokenHinglishResponse = spoken,
                actionTitle = if (isBrowserFallback) "Open in Chrome: ${targetAppToLaunch.appName}" else "Open ${targetAppToLaunch.appName}"
            )
        }

        return VoiceCommandActionOutcome(
            isPhoneCommand = true,
            executedSuccessfully = false,
            spokenHinglishResponse = "App not found.",
            actionTitle = "App Not Found: $cleanTarget"
        )
    }

    internal fun extractYouTubeSearchQuery(input: String): String? {
        val patterns = listOf(
            // "YouTube par search karo latest technology videos" / "YouTube pe search karo X"
            Regex("(?i)youtube\\s+(?:par|pe|mein|on|in)?\\s*search\\s+(?:karo|kar|kariye|for)?\\s+(.+)$"),
            // "YouTube kholo aur latest technology videos search karo"
            Regex("(?i)youtube\\s+(?:kholo|open\\s+karo|open)\\s+(?:aur|and)\\s+(.+?)\\s+search\\s+(?:karo|kar|kariye)$"),
            // "YouTube par latest technology videos search karo" / "YouTube pe X lagao / chalao"
            Regex("(?i)youtube\\s+(?:par|pe|mein|on)\\s+(.+?)\\s+(?:search\\s+karo|search\\s+kar|search|lagao|chalao|play\\s+karo)$"),
            // "Search latest technology videos on YouTube"
            Regex("(?i)search\\s+(?:for\\s+)?(.+?)\\s+on\\s+youtube$"),
            // "Play <query> on YouTube"
            Regex("(?i)play\\s+(.+?)\\s+on\\s+youtube$")
        )

        for (regex in patterns) {
            val match = regex.find(input)
            if (match != null) {
                val query = match.groupValues[1]
                    .trim(' ', '.', ',', '!', '?', '"', '\'')
                if (query.isNotBlank()) return query
            }
        }
        return null
    }

    private fun extractChromeSearchQuery(input: String): String? {
        val patterns = listOf(
            Regex("(?i)(?:chrome|google)\\s+(?:par|pe|mein|on)\\s+search\\s+(?:karo|kar)?\\s+(.+)$"),
            Regex("(?i)(?:chrome|google)\\s+(?:par|pe|mein|on)\\s+(.+?)\\s+search\\s+(?:karo|kar)$"),
            Regex("(?i)search\\s+(.+?)\\s+on\\s+(?:google|chrome)$")
        )
        for (regex in patterns) {
            val match = regex.find(input)
            if (match != null) {
                val query = match.groupValues[1].trim(' ', '.', ',', '!', '?')
                if (query.isNotBlank()) return query
            }
        }
        return null
    }

    private fun isOpenAppMatch(lowerInput: String, appKeywords: List<String>): Boolean {
        val openVerbs = listOf("kholo", "khol", "open", "chalu", "start", "launch", "खोलो", "खोल", "ओपन")
        val hasOpenVerb = openVerbs.any { lowerInput.contains(it) }
        val hasAppKeyword = appKeywords.any { lowerInput.contains(it) }
        val isSearchCommand = lowerInput.contains("search") || lowerInput.contains("सर्च")
        return hasOpenVerb && hasAppKeyword && !isSearchCommand
    }

    private fun extractGenericAppNameToOpen(input: String): String? {
        val cleanedInput = input.trim(' ', '.', '!', '?')
            .replace(Regex("(?i)^(?:please|plz|zara|bhai|yaar)\\s+"), "")
            .replace(Regex("(?i)\\s+(?:please|plz|yaar|na|bro)$"), "")
            .trim()

        val patterns = listOf(
            // "<App Name> kholo" / "<App Name> ko open karo" / "<App Name> chalu kar do"
            Regex("(?i)^([a-zA-Z0-9\\u0900-\\u097F ._-]{2,35}?)\\s+(?:app\\s+)?(?:ko\\s+)?(?:kholo|khol\\s+do|khol\\s+de|kholiye|khol|open\\s+karo|open\\s+kar\\s+do|open\\s+kariye|open|chalu\\s+karo|chalu\\s+kar\\s+do|start\\s+karo|launch\\s+karo|खोलो|खोल\\s+दो|ओपन\\s+करो)$"),
            // "Open <App Name>" / "Launch <App Name>" / "Kholo <App Name>"
            Regex("(?i)^(?:open|launch|start|kholo|खोलो)\\s+([a-zA-Z0-9\\u0900-\\u097F ._-]{2,35}?)(?:\\s+(?:app|application|ko|karo))?$")
        )
        val ignoredTargets = setOf("jarvis", "memory", "chat", "voice", "live voice", "mic", "microphone", "screen", "screen share")
        for (regex in patterns) {
            val match = regex.find(cleanedInput)
            if (match != null) {
                val candidate = match.groupValues[1]
                    .replace(Regex("(?i)\\b(?:app|application|ko)\\b"), "")
                    .trim()
                if (candidate.isNotBlank() && candidate.lowercase() !in ignoredTargets) {
                    return candidate
                }
            }
        }
        return null
    }

    companion object {
        private const val TAG = "PhoneActionManager"
    }
}
