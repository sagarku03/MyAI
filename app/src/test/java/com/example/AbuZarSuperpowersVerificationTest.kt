package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jarvisai.assistant.model.ProceduralHudMode
import com.jarvisai.assistant.service.ChronosFocusGuardian
import com.jarvisai.assistant.service.ClawbotTelegramGateway
import com.jarvisai.assistant.service.CyberSecuritySentry
import com.jarvisai.assistant.service.GhostPilotGestureEngine
import com.jarvisai.assistant.service.LiveAgentToolExecutor
import com.jarvisai.assistant.service.McpClientBridge
import com.jarvisai.assistant.service.NeuralImageStudioManager
import com.jarvisai.assistant.service.PhoneActionManager
import com.jarvisai.assistant.service.PhoneControlsManager
import com.jarvisai.assistant.service.PocketStrikeOfflineEngine
import com.jarvisai.assistant.service.PrometheusToolSynthesizer
import com.jarvisai.assistant.service.SwarmParallelCoordinator
import com.jarvisai.assistant.service.ToolRegistry
import com.jarvisai.assistant.service.WorkingMemoryBlackboard
import com.jarvisai.assistant.ui.components.ProceduralHudModeState
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AbuZarSuperpowersVerificationTest {

    private lateinit var context: Context
    private lateinit var phoneControlsManager: PhoneControlsManager
    private lateinit var liveExecutor: LiveAgentToolExecutor
    private lateinit var phoneActionManager: PhoneActionManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        phoneControlsManager = PhoneControlsManager(context)
        liveExecutor = LiveAgentToolExecutor(
            context = context,
            phoneControlsManager = phoneControlsManager,
            maxAutonomousStepsProvider = { 25 }
        )
        phoneActionManager = PhoneActionManager(context, phoneControlsManager)
    }

    @Test
    fun `test 1 Project Prometheus synthesizes safe tool blocks destructive AST and executes hot tool`() = runBlocking {
        // 1. Safe synthesis & hot-load
        val outcome = PrometheusToolSynthesizer.synthesizeAndHotLoadTool(
            context = context,
            rawNameOrTrigger = "Spotify Workout Boost",
            goalInstruction = "Open Spotify and search workout music"
        )
        assertTrue(outcome.success)
        assertNotNull(outcome.tool)
        assertTrue(PrometheusToolSynthesizer.hotLoadedTools.value.any { it.toolName == "spotify_workout_boost" })

        // 2. Destructive command blocked by AST Security Scanner
        val blocked = PrometheusToolSynthesizer.synthesizeAndHotLoadTool(
            context = context,
            rawNameOrTrigger = "bad_tool",
            goalInstruction = "run rm -rf / on system"
        )
        assertFalse(blocked.success)
        assertEquals(ProceduralHudMode.RED_ALERT, ProceduralHudModeState.currentMode.value)

        // 3. Execute hot-loaded tool
        val (executed, summary) = PrometheusToolSynthesizer.executeHotLoadedTool(
            context = context,
            nameOrTrigger = "morning_briefing_overdrive",
            phoneControlsManager = phoneControlsManager
        )
        assertTrue(executed)
        assertTrue(summary.contains("Morning Overdrive"))
    }

    @Test
    fun `test 2 PocketStrike Offline Engine handles math telemetry volume and GGUF presets`() = runBlocking {
        // Preset switching
        PocketStrikeOfflineEngine.selectSlmPreset("deepseek_r1_distill_1_5b")
        assertEquals("deepseek_r1_distill_1_5b", PocketStrikeOfflineEngine.selectedPresetId.value)

        // Offline math
        val mathRes = PocketStrikeOfflineEngine.executeOfflineCommand(context, "calculate 25 * 4", phoneControlsManager)
        assertTrue(mathRes.handledLocally)
        assertEquals("OFFLINE_MATH_ENGINE", mathRes.intentCategory)
        assertTrue(mathRes.spokenHinglishResponse.contains("100"))

        // Offline battery & RAM telemetry
        val batRes = PocketStrikeOfflineEngine.executeOfflineCommand(context, "battery status kitna hai", phoneControlsManager)
        assertTrue(batRes.handledLocally)
        assertEquals("OFFLINE_SYSTEM_TELEMETRY", batRes.intentCategory)
    }

    @Test
    fun `test 3 Clawbot 24_7 Remote Telegram Gateway executes inbound status otp locate and ring`() = runBlocking {
        val statusReply = ClawbotTelegramGateway.executeInboundRemoteCommand(context, "/status")
        assertTrue(statusReply.contains("Agentra Clawbot 24/7 Telemetry"))

        val locateReply = ClawbotTelegramGateway.executeInboundRemoteCommand(context, "/locate")
        assertTrue(locateReply.contains("Agentra Satellite Locator"))

        val ringReply = ClawbotTelegramGateway.executeInboundRemoteCommand(context, "/ring")
        assertTrue(ringReply.contains("acoustic beacon"))

        val logs = ClawbotTelegramGateway.commandLogs.value
        assertTrue(logs.any { it.command == "/ring" })
    }

    @Test
    fun `test 4 MCP JSON_RPC 2_0 Bridge invokes built_in Android and Cognitive Graph MCP tools`() = runBlocking {
        val telResult = McpClientBridge.invokeMcpTool(
            context = context,
            serverIdOrToolName = "mcp_android_os_telemetry",
            toolName = "get_device_telemetry"
        )
        assertTrue(telResult.success)
        assertTrue(telResult.outputText.contains("battery"))

        WorkingMemoryBlackboard.putScratchpadVariable("mcp_test_key", "verified_value")
        val bbResult = McpClientBridge.invokeMcpTool(
            context = context,
            serverIdOrToolName = "mcp_cognitive_graph",
            toolName = "inspect_working_blackboard"
        )
        assertTrue(bbResult.success)
        assertTrue(bbResult.outputText.contains("verified_value"))
    }

    @Test
    fun `test 5 Procedural 60 FPS HUD Modes switch cleanly across all 7 Ultron modes`() {
        for (mode in ProceduralHudMode.entries) {
            ProceduralHudModeState.setMode(mode)
            assertEquals(mode, ProceduralHudModeState.currentMode.value)
        }
    }

    @Test
    fun `test 6 Project Chronos Focus Guardian evaluates screen fatigue and toggles overdrive`() {
        val msgOn = ChronosFocusGuardian.toggleFocusOverdriveMode(context, true)
        assertTrue(ChronosFocusGuardian.overdriveModeActive.value)
        assertTrue(msgOn.contains("Overdrive"))
        assertEquals(ProceduralHudMode.CHRONOS_GUARDIAN, ProceduralHudModeState.currentMode.value)

        val report = ChronosFocusGuardian.evaluateScreenFatigueAndWellness(context)
        assertTrue(report.continuousSessionMinutes >= 1)
        assertTrue(report.spokenHinglishIntervention.isNotBlank())
    }

    @Test
    fun `test 7 Cyber Security Sentry audits IPv4 VPN DNS ARP and app permissions`() = runBlocking {
        val report = CyberSecuritySentry.runFullCyberSecurityAudit(context)
        assertTrue(report.securityScorePercent in 50..100)
        assertTrue(report.localIpv4Address.isNotBlank())
        assertTrue(report.spokenHinglishSummary.contains("Cyber Security Sentry"))
    }

    @Test
    fun `test 8 Neural Image Studio synthesizes cyberpunk artwork across aspect ratios`() = runBlocking {
        val artSquare = NeuralImageStudioManager.generateNeuralImage(context, "Stark Reactor", "1:1")
        assertEquals(768, artSquare.bitmap.width)
        assertEquals(768, artSquare.bitmap.height)

        val artTall = NeuralImageStudioManager.generateNeuralImage(context, "Cyberpunk Mumbai", "9:16")
        assertEquals(576, artTall.bitmap.width)
        assertEquals(1024, artTall.bitmap.height)
        assertTrue(NeuralImageStudioManager.generatedGallery.value.isNotEmpty())
    }

    @Test
    fun `test 9 Swarm Multi_Agent Parallel Coordinator runs 3 concurrent drones and merges into Blackboard`() = runBlocking {
        val bundle = SwarmParallelCoordinator.executeParallelSwarmMission(context, "Audit System & Screen")
        assertEquals(3, bundle.droneReports.size)
        assertEquals("DRONE-ALPHA", bundle.droneReports[0].droneId)
        assertEquals("DRONE-BETA", bundle.droneReports[1].droneId)
        assertEquals("DRONE-GAMMA", bundle.droneReports[2].droneId)
        assertNotNull(WorkingMemoryBlackboard.getScratchpadVariable("DRONE-ALPHA"))
        assertNotNull(WorkingMemoryBlackboard.getScratchpadVariable("DRONE-BETA"))
        assertNotNull(WorkingMemoryBlackboard.getScratchpadVariable("DRONE-GAMMA"))
    }

    @Test
    fun `test 10 Ghost Pilot executes Bezier curve drag and two_finger pinch zoom`() {
        val dragRes = GhostPilotGestureEngine.executeSubPixelGesture(
            context = context,
            gestureType = "BEZIER_DRAG",
            startXPct = 0.5f,
            startYPct = 0.8f,
            endXPct = 0.5f,
            endYPct = 0.2f
        )
        assertTrue(dragRes.executed)
        assertEquals("BEZIER_DRAG", dragRes.gestureType)

        val zoomRes = GhostPilotGestureEngine.executeSubPixelGesture(
            context = context,
            gestureType = "PINCH_ZOOM_IN",
            startXPct = 0.5f,
            startYPct = 0.5f
        )
        assertTrue(zoomRes.executed)
        assertEquals("PINCH_ZOOM_IN", zoomRes.gestureType)
    }

    @Test
    fun `test 11 ToolRegistry LiveAgentToolExecutor and PhoneActionManager end_to_end wiring`() = runBlocking {
        val registeredNames = ToolRegistry.ALL_TOOLS.map { it.name }.toSet()
        assertEquals(8, ToolRegistry.ALL_TOOLS.size)
        assertTrue(registeredNames.contains(ToolRegistry.TOOL_EXECUTE_SCREEN_OPERATOR_GOAL))
        assertTrue(registeredNames.contains(ToolRegistry.TOOL_LAUNCH_APPLICATION))
        assertTrue(registeredNames.contains(ToolRegistry.TOOL_CONTROL_DEVICE_HARDWARE))
        assertTrue(registeredNames.contains(ToolRegistry.TOOL_INSPECT_LIVE_SCREEN))
        assertTrue(registeredNames.contains(ToolRegistry.TOOL_SEND_COMMUNICATION_MESSAGE))
        assertTrue(registeredNames.contains(ToolRegistry.TOOL_TRIGGER_TACTICAL_SUPERPOWER))
        assertTrue(registeredNames.contains(ToolRegistry.TOOL_QUERY_MEMORY_VAULT))
        assertTrue(registeredNames.contains(ToolRegistry.TOOL_STOP_OR_UNDO_ACTION))

        // Execute trigger_tactical_superpower (optical_solver) via LiveAgentToolExecutor & ensure code_black/sentry_mode removed
        com.jarvisai.assistant.service.JarvisAccessibilityService.testOverrideEnabledState = true
        val superpowerCall = liveExecutor.executeToolCall(
            functionName = ToolRegistry.TOOL_TRIGGER_TACTICAL_SUPERPOWER,
            callId = "call_superpower_1",
            args = JSONObject().put("superpower", "optical_solver")
        )
        assertTrue(superpowerCall.executed)
        assertEquals("SUCCESS", superpowerCall.status)
        assertTrue(superpowerCall.responseJson.optBoolean("opened_ui_screen"))

        val removedCodeBlack = liveExecutor.executeToolCall(
            functionName = ToolRegistry.TOOL_TRIGGER_TACTICAL_SUPERPOWER,
            callId = "call_removed_code_black",
            args = JSONObject().put("superpower", "code_black")
        )
        assertFalse(removedCodeBlack.executed)
        com.jarvisai.assistant.service.JarvisAccessibilityService.testOverrideEnabledState = null

        // Verify find_tool discovers all registered extra superpowers (#3)
        val findCyber = liveExecutor.executeToolCall(
            functionName = ToolRegistry.TOOL_FIND_TOOL,
            callId = "call_find_cyber",
            args = JSONObject().put("query", "cyber security scan")
        )
        assertTrue(findCyber.executed)
        assertTrue(findCyber.message.contains(ToolRegistry.TOOL_CYBER_SECURITY_SENTRY))

        // Execute query_memory_vault via LiveAgentToolExecutor
        val vaultCall = liveExecutor.executeToolCall(
            functionName = ToolRegistry.TOOL_QUERY_MEMORY_VAULT,
            callId = "call_vault_1",
            args = JSONObject().put("query", "user profile")
        )
        assertTrue(vaultCall.executed)
        assertEquals("SUCCESS", vaultCall.status)

        // Execute control_device_hardware (volume with integer state) via LiveAgentToolExecutor
        val hwCall = liveExecutor.executeToolCall(
            functionName = ToolRegistry.TOOL_CONTROL_DEVICE_HARDWARE,
            callId = "call_hw_1",
            args = JSONObject().put("setting", "volume").put("state", 70)
        )
        assertTrue(hwCall.executed)
        assertEquals("SUCCESS", hwCall.status)

        // Execute via PhoneActionManager Hinglish voice/chat command
        val voiceCyber = phoneActionManager.detectAndExecuteCommand("Jarvis cyber security scan karo")
        assertTrue(voiceCyber.isPhoneCommand)
        assertTrue(voiceCyber.executedSuccessfully)
        assertTrue(voiceCyber.spokenHinglishResponse.contains("Cyber Security Sentry"))
    }

    @Test
    fun `test 12 Live 1_Second Screen Vision and Multi_Step Screen Control fixes`() = runBlocking {
        // 1. Verify 1-second (1000ms) live screen vision interval & adaptive WebSocket payloads
        assertEquals(1000L, com.jarvisai.assistant.service.GeminiLiveVoiceManager.LIVE_SCREEN_VISION_INTERVAL_MS)
        val liveManager = com.jarvisai.assistant.service.GeminiLiveVoiceManager(
            context = context,
            geminiApiService = com.jarvisai.assistant.data.network.GeminiApiService(),
            toolExecutor = liveExecutor
        )
        val v1betaFrame = liveManager.buildRealtimeScreenFramePayload("dGVzdA==", useMediaChunksFormat = false)
        assertTrue(v1betaFrame.getJSONObject("realtimeInput").has("video"))
        val v1alphaFrame = liveManager.buildRealtimeScreenFramePayload("dGVzdA==", useMediaChunksFormat = true)
        assertTrue(v1alphaFrame.getJSONObject("realtimeInput").has("mediaChunks"))

        // 2. Verify Hinglish Screen Vision ("screen me kya hai" / "screen dekho") in IntentRouter & PhoneActionManager
        val routedVision = com.jarvisai.assistant.service.IntentRouter.classifyCommand("Jarvis, screen me kya dikh raha hai")
        assertEquals(com.jarvisai.assistant.service.IntentCategory.SCREEN_VISION, routedVision.category)
        assertEquals("READ_SCREEN", routedVision.actionName)

        com.jarvisai.assistant.service.JarvisAccessibilityService.testOverrideEnabledState = true
        val rootNode = android.view.accessibility.AccessibilityNodeInfo.obtain().apply {
            packageName = "com.google.android.youtube"
            className = "android.widget.FrameLayout"
            isVisibleToUser = true
            text = "Arijit Singh Official Music Video"
            isClickable = true
        }
        com.jarvisai.assistant.service.JarvisAccessibilityService.testOverrideRootNodeProvider = { rootNode }
        try {
            val screenVisionOutcome = phoneActionManager.detectAndExecuteCommand("Jarvis, screen me kya hai")
            assertTrue(screenVisionOutcome.isPhoneCommand)
            assertTrue(screenVisionOutcome.executedSuccessfully)
            assertTrue(screenVisionOutcome.spokenHinglishResponse.contains("Arijit Singh Official Music Video"))

            // 3. Verify inspect_visual_screen succeeds via Live 1-Second Accessibility Hierarchy when bitmap is unavailable/throttled
            val inspectVisualOutcome = liveExecutor.executeToolCall(
                functionName = ToolRegistry.TOOL_INSPECT_VISUAL_SCREEN,
                callId = "call_inspect_visual_1",
                args = JSONObject().put("focus_query", "screen me kya dikh raha hai")
            )
            assertTrue(inspectVisualOutcome.executed)
            assertEquals("SUCCESS", inspectVisualOutcome.status)
            assertTrue(inspectVisualOutcome.spokenHinglishSummary.contains("Arijit Singh Official Music Video"))

            // 4. Verify transient SystemUI events never mark active target app as exited by Back
            com.jarvisai.assistant.service.ConversationContextManager.setActiveForegroundApp(
                appName = "YouTube",
                packageName = "com.google.android.youtube"
            )
            com.jarvisai.assistant.service.ConversationContextManager.syncWithScreenSnapshot(
                com.jarvisai.assistant.service.ScreenContextSnapshot(
                    serviceEnabled = true,
                    activePackageName = "com.android.systemui",
                    windowTitle = "Volume",
                    elements = emptyList()
                )
            )
            val ambiguityMsg = com.jarvisai.assistant.service.ConversationContextManager.checkAmbiguousScreenActionAfterBack("scroll")
            assertEquals(null, ambiguityMsg)

            // 5. Verify multi-step command and action verbs route directly to EXECUTE_AUTONOMOUS_OPERATOR
            val multiStepIntent = com.jarvisai.assistant.service.IntentRouter.classifyCommand(
                "Jarvis, YouTube par Arijit Singh search karo aur pehla video play karo"
            )
            assertEquals(com.jarvisai.assistant.service.IntentCategory.AGENTIC_GOAL, multiStepIntent.category)
            assertEquals("EXECUTE_AUTONOMOUS_OPERATOR", multiStepIntent.actionName)

            val orderIntent = com.jarvisai.assistant.service.IntentRouter.classifyCommand("Zomato se pizza order karo")
            assertEquals(com.jarvisai.assistant.service.IntentCategory.AGENTIC_GOAL, orderIntent.category)
            assertEquals("EXECUTE_AUTONOMOUS_OPERATOR", orderIntent.actionName)

            val settingBadloIntent = com.jarvisai.assistant.service.IntentRouter.classifyCommand("Dark mode setting badlo")
            assertEquals(com.jarvisai.assistant.service.IntentCategory.AGENTIC_GOAL, settingBadloIntent.category)
            assertEquals("EXECUTE_AUTONOMOUS_OPERATOR", settingBadloIntent.actionName)

            val knowledgeIntent = com.jarvisai.assistant.service.IntentRouter.classifyCommand("What is quantum computing?")
            assertEquals(com.jarvisai.assistant.service.IntentCategory.GENERAL_QUERY, knowledgeIntent.category)
            assertEquals("GENERAL_AI_QUERY", knowledgeIntent.actionName)

            val kavitaIntent = com.jarvisai.assistant.service.IntentRouter.classifyCommand("Kavita sunao")
            assertEquals(com.jarvisai.assistant.service.IntentCategory.GENERAL_QUERY, kavitaIntent.category)
            assertEquals("GENERAL_AI_QUERY", kavitaIntent.actionName)

            com.jarvisai.assistant.service.TaskExecutor.testDecisionOverride = { _, _, _, stepIndex ->
                when (stepIndex) {
                    1 -> """{"action": "click_text", "params": {"text": "Arijit Singh Official Music Video"}, "reasoning": "Clicking the target Arijit Singh video on screen.", "is_complete": false}"""
                    else -> """{"action": "done", "params": {"spoken_summary": "Sir, maine YouTube par Arijit Singh Official Music Video click karke play kar diya hai."}, "reasoning": "Target video is now playing.", "is_complete": true}"""
                }
            }
            val multiStepOutcome = phoneActionManager.detectAndExecuteCommand(
                "Jarvis, YouTube par Arijit Singh search karo aur pehla video play karo"
            )
            assertTrue(multiStepOutcome.isPhoneCommand)
            assertTrue(multiStepOutcome.executedSuccessfully)
            assertTrue(multiStepOutcome.spokenHinglishResponse.contains("Arijit Singh"))
        } finally {
            com.jarvisai.assistant.service.TaskExecutor.testDecisionOverride = null
            com.jarvisai.assistant.service.JarvisAccessibilityService.testOverrideRootNodeProvider = null
            com.jarvisai.assistant.service.JarvisAccessibilityService.testOverrideEnabledState = null
        }
    }

    @Test
    fun `test 13 AbuZar_Ansarii PrivateAgent 3D Hologram Air Gestures ADS_B Radar Sentry SOUL_md and Ollama Fusion`() = runBlocking {
        // 1. Dual 3D Hologram Engine & 3D Iron Man Suit Bust Projection
        assertTrue(com.jarvisai.assistant.service.Hologram3DEngine.mark85BustWireframeEdges.isNotEmpty())
        val (projectedOffset, depth) = com.jarvisai.assistant.service.Hologram3DEngine.project3DPoint(
            point = com.jarvisai.assistant.service.Vec3D(0.25f, -0.35f, 0.45f),
            center = androidx.compose.ui.geometry.Offset(100f, 100f),
            scaleRadius = 80f,
            pitchDeg = 12f,
            rollDeg = -8f,
            yawDeg = 15f
        )
        assertTrue(projectedOffset.x > 0f && projectedOffset.y > 0f)
        assertTrue(depth in 0.5f..1.8f)

        ProceduralHudModeState.setMode(ProceduralHudMode.IRON_MAN_BUST_3D)
        assertEquals(ProceduralHudMode.IRON_MAN_BUST_3D, ProceduralHudModeState.currentMode.value)

        // 2. Zero-Touch Optical Proximity Air Gestures (Single Wave, Double Wave, Palm Hover)
        com.jarvisai.assistant.service.ProximityAirGestureManager.setEnabled(context, true)
        assertTrue(com.jarvisai.assistant.service.ProximityAirGestureManager.state.value.isEnabled)
        val dblWaveSummary = com.jarvisai.assistant.service.ProximityAirGestureManager.triggerGestureManually(
            context,
            com.jarvisai.assistant.service.AirGestureType.DOUBLE_WAVE
        )
        assertTrue(dblWaveSummary.contains("Double Wave"))
        assertTrue(com.jarvisai.assistant.service.ProximityAirGestureManager.state.value.totalGesturesDetected >= 1)

        // 3. Real-Time ADS-B Overhead Aircraft Haversine & Bearing Math
        val distKm = com.jarvisai.assistant.service.AdsBAirspaceRadarManager.computeHaversineDistanceKm(
            28.6139, 77.2090, 28.5562, 77.1000
        )
        assertTrue(distKm in 10.0..15.0)
        val bearing = com.jarvisai.assistant.service.AdsBAirspaceRadarManager.computeBearingDegrees(
            28.6139, 77.2090, 28.5562, 77.1000
        )
        assertTrue(bearing in 0f..360f)

        // 5. Hermes Self-Evolving Consciousness Vault (SOUL.md, USER.md, AGENT.md & Macro Distiller)
        val vaultSnap = com.jarvisai.assistant.service.HermesConsciousnessVault.ensureInitialized(context)
        assertTrue(vaultSnap.soulMarkdown.contains("SOUL.md"))
        assertTrue(vaultSnap.userMarkdown.contains("USER.md"))
        assertTrue(vaultSnap.agentMarkdown.contains("AGENT.md"))

        com.jarvisai.assistant.service.HermesConsciousnessVault.updateMarkdownFile(
            context = context,
            targetDocument = "USER",
            content = "Operator prefers 1s live screen vision and Hinglish responses.",
            appendMode = true
        )
        val distilled = com.jarvisai.assistant.service.HermesConsciousnessVault.distillAndSaveMacroSkill(
            context = context,
            skillName = "Instagram Reel Auto Scroll",
            triggerPhrase = "insta reel macro",
            targetAppPackage = "com.instagram.android",
            steps = listOf("Launch Instagram", "Tap Reels Tab", "Swipe Up")
        )
        assertEquals("Instagram Reel Auto Scroll", distilled.skillName)
        val promptBlock = com.jarvisai.assistant.service.ConversationContextManager.buildSessionContextPromptBlock()
        assertTrue(promptBlock.contains("HERMES SELF-EVOLVING CONSCNESS VAULT") || promptBlock.contains("HERMES SELF-EVOLVING CONSCIOUSNESS VAULT"))

        // 6. Native Ollama Local LLM Bridge & LiveAgentToolExecutor Wiring
        val ollamaOutcome = liveExecutor.executeToolCall(
            functionName = ToolRegistry.TOOL_QUERY_OLLAMA_LOCAL_LLM,
            callId = "call_ollama_1",
            args = JSONObject().put("prompt", "calculate 12 + 8")
        )
        assertTrue(ollamaOutcome.executed)
        assertEquals("SUCCESS", ollamaOutcome.status)

        // 7. Auto-evolve Hermes Consciousness Vault + Clawbot Credentials + Chronos Usage Access check
        com.jarvisai.assistant.service.HermesConsciousnessVault.evolveFromConversation(
            context = context,
            userMessage = "Mera naam Sagar hai aur mujhe dark theme pasand hai",
            assistantReply = "Theek hai Sagar!"
        )
        val evolvedBlock = com.jarvisai.assistant.service.HermesConsciousnessVault.buildConsciousnessPromptBlock()
        assertTrue(evolvedBlock.contains("Sagar"))

        ClawbotTelegramGateway.saveCredentials(context, "123456:TESTTOKEN", "99887766")
        val (savedToken, savedChatId) = ClawbotTelegramGateway.getSavedCredentials(context)
        assertEquals("123456:TESTTOKEN", savedToken)
        assertEquals("99887766", savedChatId)

        val promOutcome = PrometheusToolSynthesizer.synthesizeWithGeminiOrHeuristic(
            context = context,
            rawNameOrTrigger = "Morning Youtube Briefing",
            goalInstruction = "Open YouTube and search news"
        )
        assertTrue(promOutcome.success)
    }

    @Test
    fun `test 14 TaskExecutor Observe Compress Think Act Verify loop and RecoveryEngine 3_turn escalation`() = runBlocking {
        // 1. Verify compact node compression format:
        // [#index] "text" | "contentDescription" | bounds(left,top,right,bottom) | clickable=true | editable=true
        val snapshot = com.jarvisai.assistant.service.ScreenContextSnapshot(
            serviceEnabled = true,
            activePackageName = "com.google.android.youtube",
            windowTitle = "YouTube",
            elements = listOf(
                com.jarvisai.assistant.service.ScreenElementSnapshot(
                    index = 0,
                    packageName = "com.google.android.youtube",
                    className = "android.widget.ImageView",
                    text = "Search",
                    contentDescription = "Search YouTube",
                    viewIdResourceName = "com.google.android.youtube:id/menu_item_1",
                    isClickable = true,
                    isEditable = false,
                    isScrollable = false,
                    isFocusable = true,
                    boundsInScreen = "[900,80][1040,200]"
                ),
                com.jarvisai.assistant.service.ScreenElementSnapshot(
                    index = 1,
                    packageName = "com.google.android.youtube",
                    className = "android.widget.EditText",
                    text = "",
                    contentDescription = "Search query input",
                    viewIdResourceName = "com.google.android.youtube:id/search_edit_text",
                    isClickable = true,
                    isEditable = true,
                    isScrollable = false,
                    isFocusable = true,
                    boundsInScreen = "[120,80][880,200]"
                )
            )
        )
        val compressed = com.jarvisai.assistant.service.TaskExecutor.compressScreenHierarchy(snapshot)
        assertTrue(compressed.contains("""[#0] "Search""""))
        assertTrue(compressed.contains("""[#1] "Search query input""""))

        // 2. Verify JSON decision parsing
        val parsed = com.jarvisai.assistant.service.TaskExecutor.parseAgentDecisionJson(
            """{"action": "type_text", "params": {"text": "MrBeast", "submit": true}, "reasoning": "Typing MrBeast into search bar", "is_complete": false}"""
        )
        assertNotNull(parsed)
        assertEquals("type_text", parsed?.action)
        assertEquals("MrBeast", parsed?.params?.optString("text"))
        assertEquals(true, parsed?.params?.optBoolean("submit"))
        assertEquals(false, parsed?.isComplete)

        // 3. Verify RecoveryEngine 3-turn stuck/repeat detection and escalation (Scroll down -> Wait 2000ms -> Press back)
        val recoveryEngine = com.jarvisai.assistant.service.RecoveryEngine()
        recoveryEngine.recordActionSignature("click_text(subscribe)")
        recoveryEngine.recordScreenHash(111222)
        assertFalse(recoveryEngine.shouldIntervene())
        recoveryEngine.recordActionSignature("click_text(subscribe)")
        recoveryEngine.recordScreenHash(111222)
        assertFalse(recoveryEngine.shouldIntervene())
        recoveryEngine.recordActionSignature("click_text(subscribe)")
        recoveryEngine.recordScreenHash(111222)
        assertTrue(recoveryEngine.shouldIntervene())

        val rec1 = recoveryEngine.executeRecovery(context)
        assertEquals("RECOVERY_SCROLL_DOWN", rec1.strategyName)
        assertEquals(1, rec1.recoveryStage)

        // Repeat to trigger Stage 2 (RECOVERY_WAIT_SETTLE)
        recoveryEngine.recordActionSignature("click_text(subscribe)")
        recoveryEngine.recordScreenHash(111222)
        val rec2 = recoveryEngine.executeRecovery(context)
        assertEquals("RECOVERY_WAIT_SETTLE", rec2.strategyName)
        assertEquals(2, rec2.recoveryStage)

        // Repeat to trigger Stage 3 (RECOVERY_PRESS_BACK)
        recoveryEngine.recordActionSignature("click_text(subscribe)")
        recoveryEngine.recordScreenHash(111222)
        val rec3 = recoveryEngine.executeRecovery(context)
        assertEquals("RECOVERY_PRESS_BACK", rec3.strategyName)
        assertEquals(3, rec3.recoveryStage)
    }

    @Test
    fun `test 15 Live Accessibility Grounding prevents false OFF claims and TaskExecutor runs fast with snapshot carryover`() = runBlocking {
        com.jarvisai.assistant.service.JarvisAccessibilityService.testOverrideEnabledState = true
        val liveManager = com.jarvisai.assistant.service.GeminiLiveVoiceManager(
            context = context,
            geminiApiService = com.jarvisai.assistant.data.network.GeminiApiService(),
            toolExecutor = liveExecutor
        )
        try {
            liveManager.appendSystemNotice("old notice")
            val setup = liveManager.buildSetupMessage(
                modelPath = "models/gemini-2.5-flash-native-audio-preview-12-2025",
                voicePersona = "Puck",
                voiceGender = com.jarvisai.assistant.model.VoiceGender.MALE,
                assistantName = "JARVIS",
                language = com.jarvisai.assistant.model.SupportedLanguage.HINGLISH,
                memories = emptyList()
            )
            val sysText = setup.getJSONObject("setup")
                .getJSONObject("systemInstruction")
                .getJSONArray("parts")
                .getJSONObject(0)
                .getString("text")
            assertTrue(sysText.contains("ACCESSIBILITY SERVICE (Screen Automation & Live UI Control): ON AND ACTIVE"))
            assertTrue(sysText.contains("NEVER claim or say that Accessibility or Screen Automation is OFF"))

            // When root node is transiently null while Accessibility is ON, inspect_visual_screen must succeed & NEVER claim Accessibility is OFF
            com.jarvisai.assistant.service.JarvisAccessibilityService.testOverrideRootNodeProvider = { null }
            val visualOutcome = liveExecutor.executeToolCall(
                functionName = ToolRegistry.TOOL_INSPECT_VISUAL_SCREEN,
                callId = "call_visual_blank_1",
                args = JSONObject().put("focus_query", "screen")
            )
            assertTrue(visualOutcome.executed)
            assertEquals("SUCCESS", visualOutcome.status)
            assertFalse(visualOutcome.spokenHinglishSummary.contains("Accessibility permission", ignoreCase = true))
            assertFalse(visualOutcome.spokenHinglishSummary.contains("Accessibility Service OFF", ignoreCase = true))

            // Verify TaskExecutor runs multiple steps cleanly with carryOverSnapshot reuse
            val rootNode = android.view.accessibility.AccessibilityNodeInfo.obtain().apply {
                packageName = "com.google.android.youtube"
                className = "android.widget.FrameLayout"
                isVisibleToUser = true
                text = "MrBeast"
                isClickable = true
            }
            com.jarvisai.assistant.service.JarvisAccessibilityService.testOverrideRootNodeProvider = { rootNode }
            com.jarvisai.assistant.service.TaskExecutor.testDecisionOverride = { _, _, _, stepIndex ->
                when (stepIndex) {
                    1 -> """{"action": "click_text", "params": {"text": "MrBeast"}, "reasoning": "Clicking MrBeast.", "is_complete": false}"""
                    else -> """{"action": "done", "params": {"spoken_summary": "Done."}, "reasoning": "Completed.", "is_complete": true}"""
                }
            }
            val result = com.jarvisai.assistant.service.TaskExecutor.executeTask(
                context = context,
                goal = "Open channel MrBeast",
                maxSteps = 4
            )
            assertTrue(result.completed)
            assertEquals(1, result.stepsExecuted)
        } finally {
            com.jarvisai.assistant.service.TaskExecutor.testDecisionOverride = null
            com.jarvisai.assistant.service.JarvisAccessibilityService.testOverrideRootNodeProvider = null
            com.jarvisai.assistant.service.JarvisAccessibilityService.testOverrideEnabledState = null
        }
    }

    @Test
    fun `test 16 ResilientGitHubDns DoH fallback and AppUpdateManager assetApiUrl error mapping`() {
        // 1. Verify DoH JSON parser orders IPv4 ahead of IPv6 and skips CNAME / invalid entries
        val dohJson = """
            {
              "Status": 0,
              "Answer": [
                {"name": "github.com.", "type": 5, "TTL": 300, "data": "alias.github.com."},
                {"name": "github.com.", "type": 28, "TTL": 60, "data": "2606:50c0:8000::154"},
                {"name": "github.com.", "type": 1, "TTL": 60, "data": "140.82.114.4"}
              ]
            }
        """.trimIndent()
        val parsedAddresses = com.jarvisai.assistant.ui.updater.ResilientGitHubDns.parseDohAddresses("github.com", dohJson)
        assertEquals(2, parsedAddresses.size)
        assertEquals("140.82.114.4", parsedAddresses[0].hostAddress)
        assertEquals("github.com", parsedAddresses[0].hostName)
        assertTrue(parsedAddresses[1].hostAddress?.contains(":") == true)

        // 2. Verify lookup falls back to DoH when System DNS throws UnknownHostException and caches result
        var dohEnabled = true
        val failingSystemDns = object : okhttp3.Dns {
            override fun lookup(hostname: String): List<java.net.InetAddress> {
                throw java.net.UnknownHostException("Unable to resolve host \"$hostname\": No address associated with hostname")
            }
        }
        val mockDohClient = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                val bodyText = if (dohEnabled) {
                    """{"Status":0,"Answer":[{"name":"github.com","type":1,"TTL":60,"data":"140.82.112.4"}]}"""
                } else {
                    """{"Status":2,"Answer":[]}"""
                }
                okhttp3.Response.Builder()
                    .request(chain.request())
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(if (dohEnabled) 200 else 503)
                    .message("OK")
                    .body(
                        bodyText.toResponseBody("application/dns-json".toMediaType())
                    )
                    .build()
            }
            .build()

        val resilientDns = com.jarvisai.assistant.ui.updater.ResilientGitHubDns(
            systemDns = failingSystemDns,
            dohHttpClient = mockDohClient,
            extraDohUrls = listOf("https://1.1.1.1/dns-query")
        )
        val firstLookup = resilientDns.lookup("github.com")
        assertEquals(listOf("140.82.112.4"), firstLookup.map { it.hostAddress })

        // Even if DoH fails later, session cache still resolves github.com
        dohEnabled = false
        val cachedLookup = resilientDns.lookup("github.com")
        assertEquals(listOf("140.82.112.4"), cachedLookup.map { it.hostAddress })

        // 3. Verify parseReleaseJson extracts both browser_download_url and assetApiUrl
        val offlineClient = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                okhttp3.Response.Builder()
                    .request(chain.request())
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(404)
                    .message("Not Found")
                    .body("".toResponseBody(null))
                    .build()
            }
            .build()
        val manager = com.jarvisai.assistant.ui.updater.AppUpdateManager(offlineClient)
        val releaseJson = JSONObject(
            """
            {
              "tag_name": "v4.0.116",
              "html_url": "https://github.com/sagarku03/MyAI/releases/tag/v4.0.116",
              "body": "- feat(agent): optimize latency and accessibility",
              "assets": [
                {
                  "name": "Agentra-v4.0.116.apk",
                  "url": "https://api.github.com/repos/sagarku03/MyAI/releases/assets/998877",
                  "browser_download_url": "https://github.com/sagarku03/MyAI/releases/download/v4.0.116/Agentra-v4.0.116.apk"
                }
              ]
            }
            """.trimIndent()
        )
        val parsedRelease = manager.parseReleaseJson(releaseJson, localVersion = "4.0.115")
        assertTrue(parsedRelease.isNewer)
        assertEquals("v4.0.115", parsedRelease.currentVersion)
        assertEquals("v4.0.116", parsedRelease.newVersion)
        assertEquals(
            "https://github.com/sagarku03/MyAI/releases/download/v4.0.116/Agentra-v4.0.116.apk",
            parsedRelease.downloadUrl
        )
        assertEquals(
            "https://api.github.com/repos/sagarku03/MyAI/releases/assets/998877",
            parsedRelease.assetApiUrl
        )

        // 4. Verify friendly error translation hides raw Java DNS stack trace
        val friendly = manager.formatFriendlyNetworkError(
            context,
            java.net.UnknownHostException("Unable to resolve host \"github.com\"")
        )
        assertFalse(friendly.contains("No address associated with hostname"))
        assertTrue(friendly.contains("DNS", ignoreCase = true) || friendly.contains("Internet", ignoreCase = true))
    }

    @Test
    fun `test 17 Observe-Think-Act parity SkillMemory replay goal-scored hierarchy parse retry swipe press_home and live event queue`() = runBlocking {
        com.jarvisai.assistant.service.JarvisAccessibilityService.testOverrideEnabledState = true
        com.jarvisai.assistant.service.TaskSkillMemoryStore.clearLearnedSkills(context)
        val originalKeyProvider = com.jarvisai.assistant.service.TaskExecutor.defaultApiKeyProvider
        try {
            // 1. Verify Goal-Relevance Node Scoring in compressScreenHierarchy preserves deep goal-matching node
            val manyElements = (0 until 20).map { idx ->
                val isTarget = idx == 18
                com.jarvisai.assistant.service.ScreenElementSnapshot(
                    index = idx,
                    text = if (isTarget) "Dark Mode" else "Generic Row $idx",
                    contentDescription = "",
                    viewIdResourceName = if (isTarget) "com.android.settings:id/dark_mode_switch" else "com.android.settings:id/row_$idx",
                    className = "android.widget.TextView",
                    packageName = "com.android.settings",
                    isClickable = true,
                    isEditable = false,
                    isScrollable = false,
                    isFocusable = true,
                    boundsInScreen = "[40,${idx * 80}][800,${idx * 80 + 70}]"
                )
            }
            val denseSnapshot = com.jarvisai.assistant.service.ScreenContextSnapshot(
                activePackageName = "com.android.settings",
                windowTitle = "Display",
                serviceEnabled = true,
                elements = manyElements
            )
            val compressedGoalScreen = com.jarvisai.assistant.service.TaskExecutor.compressScreenHierarchy(
                snapshot = denseSnapshot,
                maxNodes = 8,
                goal = "Turn on Dark Mode toggle"
            )
            assertTrue(
                "Goal-scored compression must preserve deep node #18 'Dark Mode' when maxNodes=8",
                compressedGoalScreen.contains("[#18] \"Dark Mode\"")
            )

            // 2. Verify swipe + press_home JSON normalization & execution + 3-attempt parse error self-correction
            val parsedFlatSwipe = com.jarvisai.assistant.service.TaskExecutor.parseAgentDecisionJson(
                """{"action":"swipe","startX":120,"startY":900,"endX":120,"endY":300,"reasoning":"swipe up"}"""
            )
            assertNotNull(parsedFlatSwipe)
            assertEquals("swipe", parsedFlatSwipe?.action)
            assertEquals(900, parsedFlatSwipe?.params?.optInt("startY"))

            val parsedHome = com.jarvisai.assistant.service.TaskExecutor.parseAgentDecisionJson(
                """{"action":"go_home","reasoning":"return home"}"""
            )
            assertEquals("press_home", parsedHome?.action)

            var swipedCoords: List<Int>? = null
            var homeGlobalPressed = false
            com.jarvisai.assistant.service.JarvisAccessibilityService.testSwipeHandler = { sx, sy, ex, ey ->
                swipedCoords = listOf(sx, sy, ex, ey)
                true
            }
            com.jarvisai.assistant.service.JarvisAccessibilityService.testGlobalActionHandler = { code ->
                if (code == android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME) {
                    homeGlobalPressed = true
                    true
                } else {
                    false
                }
            }
            val mockRoot = android.view.accessibility.AccessibilityNodeInfo.obtain().apply {
                packageName = "com.example.demo"
                className = "android.widget.FrameLayout"
                isVisibleToUser = true
                text = "Continue"
                isClickable = true
            }
            com.jarvisai.assistant.service.JarvisAccessibilityService.testOverrideRootNodeProvider = { mockRoot }

            val observedHistoryAtStep3 = mutableListOf<String>()
            com.jarvisai.assistant.service.TaskExecutor.testDecisionOverride = { _, _, history, stepIndex ->
                when (stepIndex) {
                    1 -> "I will swipe now without JSON."
                    2 -> "{not_valid_json"
                    3 -> {
                        observedHistoryAtStep3.addAll(history)
                        """{"action":"swipe","params":{"startX":540,"startY":1600,"endX":540,"endY":600},"reasoning":"Swipe up","is_complete":false}"""
                    }
                    4 -> """{"action":"press_home","params":{},"reasoning":"Go home","is_complete":false}"""
                    else -> """{"action":"done","params":{"spoken_summary":"Swiped and returned home."},"reasoning":"Complete","is_complete":true}"""
                }
            }
            val retryAndActionResult = com.jarvisai.assistant.service.TaskExecutor.executeTask(
                context = context,
                goal = "Swipe feed and return home",
                maxSteps = 8
            )
            assertTrue("Loop must recover after 2 malformed JSON outputs", retryAndActionResult.completed)
            assertEquals(listOf(540, 1600, 540, 600), swipedCoords)
            assertTrue("press_home must trigger GLOBAL_ACTION_HOME", homeGlobalPressed)
            assertTrue(observedHistoryAtStep3.any { it.contains("FORMAT_ERROR #1") })
            assertTrue(observedHistoryAtStep3.any { it.contains("FORMAT_ERROR #2") })
            assertEquals(2, retryAndActionResult.stepLogs.count { it.actionName == "JSON_PARSE_RETRY" })

            // 3. Verify TaskSkillMemoryStore entity safety guard + zero-LLM auto-replay + stale skill pruning
            com.jarvisai.assistant.service.TaskExecutor.testDecisionOverride = null
            com.jarvisai.assistant.service.TaskSkillMemoryStore.saveLearnedSkill(
                context = context,
                goal = "Open YouTube and subscribe to MrBeast channel",
                targetPackage = "com.google.android.youtube",
                steps = listOf(
                    com.jarvisai.assistant.service.SkillStepRecord(
                        action = "click_text",
                        params = JSONObject().put("text", "Continue")
                    ),
                    com.jarvisai.assistant.service.SkillStepRecord(
                        action = "swipe",
                        params = JSONObject().put("startX", 500).put("startY", 1500).put("endX", 500).put("endY", 500)
                    )
                )
            )
            // Entity-safe fuzzy matcher must NEVER falsely match a different channel name!
            val wrongChannelMatch = com.jarvisai.assistant.service.TaskSkillMemoryStore.findMatchingSkill(
                context,
                "Open YouTube and subscribe to CarryMinati channel"
            )
            assertEquals(null, wrongChannelMatch)

            // Exact repeat goal replays directly from Skill Memory with ZERO LLM calls
            swipedCoords = null
            com.jarvisai.assistant.service.TaskSkillMemoryStore.saveLearnedSkill(
                context = context,
                goal = "Tap Continue and swipe feed",
                targetPackage = "com.example.demo",
                steps = listOf(
                    com.jarvisai.assistant.service.SkillStepRecord(
                        action = "click_text",
                        params = JSONObject().put("text", "Continue")
                    ),
                    com.jarvisai.assistant.service.SkillStepRecord(
                        action = "swipe",
                        params = JSONObject().put("startX", 540).put("startY", 1400).put("endX", 540).put("endY", 400)
                    )
                )
            )
            val replayResult = com.jarvisai.assistant.service.TaskExecutor.executeTask(
                context = context,
                goal = "Tap Continue and swipe feed",
                maxSteps = 6
            )
            assertTrue("Skill memory replay must complete with testDecisionOverride == null", replayResult.completed)
            assertEquals(2, replayResult.stepsExecuted)
            assertEquals(listOf(540, 1400, 540, 400), swipedCoords)
            assertTrue(replayResult.stepLogs.any { it.actionName == "SKILL_MEMORY_HIT" })

            // Stale skill whose UI target is missing must fail replay, prune itself, and log SKILL_REPLAY_FALLBACK
            com.jarvisai.assistant.service.TaskSkillMemoryStore.clearLearnedSkills(context)
            com.jarvisai.assistant.service.TaskSkillMemoryStore.saveLearnedSkill(
                context = context,
                goal = "Click Missing Stale Toggle",
                targetPackage = "com.example.demo",
                steps = listOf(
                    com.jarvisai.assistant.service.SkillStepRecord(
                        action = "click_text",
                        params = JSONObject().put("text", "NonExistentStaleButtonXYZ")
                    )
                )
            )
            val staleReplayResult = com.jarvisai.assistant.service.TaskExecutor.executeTask(
                context = context,
                goal = "Click Missing Stale Toggle",
                maxSteps = 2,
                apiKey = ""
            )
            assertFalse(staleReplayResult.completed)
            assertTrue(staleReplayResult.stepLogs.any { it.actionName == "SKILL_REPLAY_FALLBACK" })
            assertEquals(0, com.jarvisai.assistant.service.TaskSkillMemoryStore.getLearnedSkillCount(context))

            // 4. Verify GeminiLiveVoiceManager queues background/fallback events during active setup/reconnect window
            val liveManager = com.jarvisai.assistant.service.GeminiLiveVoiceManager(
                context = context,
                geminiApiService = com.jarvisai.assistant.data.network.GeminiApiService(),
                toolExecutor = liveExecutor
            )
            liveManager.setSessionActiveForTest(true)
            assertTrue(liveManager.injectBackgroundAgentEventToLive("[BACKGROUND SCREEN OPERATOR COMPLETED]: Done."))
            assertTrue(liveManager.notifyExternalFallbackResult("flashlight on", "Flashlight ON kar di hai.", true))
            assertEquals(2, liveManager.getPendingBackgroundEventsCount())
            liveManager.setSessionActiveForTest(false)
            assertEquals(0, liveManager.getPendingBackgroundEventsCount())

            // 5. Verify AgenticMobileEngine preserves TaskExecutor.defaultApiKeyProvider instead of overwriting with blank
            com.jarvisai.assistant.service.TaskExecutor.defaultApiKeyProvider = { "AIzaPreservedKey123" }
            val mobileEngine = com.jarvisai.assistant.service.AgenticMobileEngine(
                context = context,
                phoneActionManager = phoneActionManager,
                phoneControlsManager = phoneControlsManager
            )
            com.jarvisai.assistant.service.TaskExecutor.testDecisionOverride = { _, _, _, _ ->
                """{"action":"done","params":{"spoken_summary":"Done"},"is_complete":true}"""
            }
            val engineRes = mobileEngine.runAutonomousGoal("Check current screen")
            assertTrue(engineRes.completed)
            assertEquals("AIzaPreservedKey123", com.jarvisai.assistant.service.TaskExecutor.defaultApiKeyProvider())
        } finally {
            com.jarvisai.assistant.service.TaskSkillMemoryStore.clearLearnedSkills(context)
            com.jarvisai.assistant.service.TaskExecutor.defaultApiKeyProvider = originalKeyProvider
            com.jarvisai.assistant.service.TaskExecutor.testDecisionOverride = null
            com.jarvisai.assistant.service.JarvisAccessibilityService.testSwipeHandler = null
            com.jarvisai.assistant.service.JarvisAccessibilityService.testGlobalActionHandler = null
            com.jarvisai.assistant.service.JarvisAccessibilityService.testOverrideRootNodeProvider = null
            com.jarvisai.assistant.service.JarvisAccessibilityService.testOverrideEnabledState = null
        }
    }

    @Test
    fun `test 18 YouTube search extraction browser fallback omnibox guard playback verification and fresh Live session`() = runBlocking {
        com.jarvisai.assistant.service.JarvisAccessibilityService.testOverrideEnabledState = true
        try {
            // 1. Search extraction must NEVER emit 'any trending browser' or 'trending browser verify playback'
            assertEquals(
                "trending songs",
                com.jarvisai.assistant.service.TaskExecutor.extractCompactSearchQuery(
                    "Play any trending song on YouTube in browser",
                    "youtube"
                )
            )
            assertEquals(
                "trending songs",
                com.jarvisai.assistant.service.TaskExecutor.extractCompactSearchQuery(
                    "Play a trending song on YouTube in browser and verify playback",
                    "youtube"
                )
            )
            assertEquals(
                "trending songs",
                com.jarvisai.assistant.service.TaskExecutor.extractCompactSearchQuery(
                    "Mere liye YouTube par ek song play kar do",
                    "youtube"
                )
            )
            assertEquals(
                "Arijit Singh",
                com.jarvisai.assistant.service.TaskExecutor.extractCompactSearchQuery(
                    "YouTube par Arijit Singh search karo aur pehla video play karo",
                    "youtube"
                )
            )

            // 2. AppLauncherManager.launchAppWithSearch opens YouTube search URL in browser when native package is absent
            val launcher = com.jarvisai.assistant.service.AppLauncherManager(context, phoneControlsManager)
            val webSearchOutcome = launcher.launchAppWithSearch(
                appName = "YouTube",
                searchQuery = "trending songs",
                allowBrowserFallback = true
            )
            assertTrue(webSearchOutcome.executed)
            assertTrue(webSearchOutcome.isPwaOrWeb)
            val launchedIntent = org.robolectric.Shadows.shadowOf(context as android.app.Application).nextStartedActivity
            assertNotNull(launchedIntent)
            assertTrue(launchedIntent.dataString?.contains("youtube.com/results?search_query=trending") == true)

            // 3. verifyGroundTruthGoalCompletion rejects premature 'done' on play-song goals when nothing is playing
            com.jarvisai.assistant.service.TaskExecutor.testDecisionOverride = null
            val googleSearchSnapshot = com.jarvisai.assistant.service.ScreenContextSnapshot(
                activePackageName = "com.android.chrome",
                windowTitle = "any trending browser - Google Search",
                serviceEnabled = true,
                elements = listOf(
                    com.jarvisai.assistant.service.ScreenElementSnapshot(
                        index = 0,
                        text = "WEB BROWSERS",
                        contentDescription = "",
                        viewIdResourceName = "",
                        className = "android.widget.TextView",
                        packageName = "com.android.chrome",
                        isClickable = true,
                        isEditable = false,
                        isScrollable = false,
                        isFocusable = true,
                        boundsInScreen = "[40,400][680,800]"
                    )
                )
            )
            val verifyMedia = com.jarvisai.assistant.service.TaskExecutor.verifyGroundTruthGoalCompletion(
                goal = "Play any trending song on YouTube in browser",
                currentSnapshot = googleSearchSnapshot,
                history = listOf("Step 1: open_app(YouTube)"),
                stepIndex = 2,
                maxSteps = 12,
                context = context
            )
            assertFalse("Must reject premature DONE on non-player browser search screen", verifyMedia.first)

            // 4. type_text must NOT clobber Chrome/Browser URL omnibox when no in-page search EditText exists
            val browserOmniboxNode = android.view.accessibility.AccessibilityNodeInfo.obtain().apply {
                packageName = "com.android.chrome"
                className = "android.widget.EditText"
                viewIdResourceName = "com.android.chrome:id/url_bar"
                text = "https://m.youtube.com"
                isEditable = true
                isVisibleToUser = true
            }
            com.jarvisai.assistant.service.JarvisAccessibilityService.testOverrideRootNodeProvider = { browserOmniboxNode }
            com.jarvisai.assistant.service.TaskExecutor.testDecisionOverride = { _, _, _, stepIndex ->
                if (stepIndex >= 2) {
                    """{"action":"done","params":{"spoken_summary":"Stopped safely."},"is_complete":true}"""
                } else {
                    """{"action":"type_text","params":{"text":"trending songs"},"reasoning":"Type query","is_complete":false}"""
                }
            }
            val guardedRun = com.jarvisai.assistant.service.TaskExecutor.executeTask(
                context = context,
                goal = "Type query inside page",
                maxSteps = 4
            )
            assertTrue(guardedRun.completed)
            assertTrue(
                "type_text on omnibox-only screen must refuse typing query into browser URL bar",
                guardedRun.stepLogs.any { it.phase == "ACT_VERIFY" && !it.succeeded && it.summary.contains("omnibox", ignoreCase = true) }
            )
            com.jarvisai.assistant.service.TaskExecutor.testDecisionOverride = null

            // 5. GeminiLiveVoiceManager clears old ended-session transcripts on brand-new startLiveSession
            val liveManager = com.jarvisai.assistant.service.GeminiLiveVoiceManager(
                context = context,
                geminiApiService = com.jarvisai.assistant.data.network.GeminiApiService(),
                toolExecutor = liveExecutor
            )
            liveManager.appendTranscript("USER", "Flipkart par 50,000 laptop")
            assertTrue(liveManager.transcripts.value.isNotEmpty())
            liveManager.clearTranscripts()
            assertTrue(liveManager.transcripts.value.isEmpty())

            // 6. Verify LiveAgentToolExecutor.buildToolResponseWebSocketMessage uses WHEN_IDLE for pending STARTED outcomes
            val startedOutcome = com.jarvisai.assistant.service.ToolExecutionOutcome(
                callId = "bg_call_1",
                toolName = ToolRegistry.TOOL_EXECUTE_SCREEN_OPERATOR_GOAL,
                executed = false,
                status = "STARTED",
                message = "PENDING",
                spokenHinglishSummary = "Starting",
                responseJson = JSONObject().put("status", "STARTED").put("completed", false).put("executed", false)
            )
            val wsMsg = com.jarvisai.assistant.service.LiveAgentToolExecutor.buildToolResponseWebSocketMessage(
                outcomes = listOf(startedOutcome),
                includeScheduling = true
            )
            val fnResp = wsMsg.getJSONObject("toolResponse").getJSONArray("functionResponses").getJSONObject(0)
            assertEquals("WHEN_IDLE", fnResp.getString("scheduling"))
            assertFalse(fnResp.getJSONObject("response").getBoolean("completed"))
            assertFalse(fnResp.getJSONObject("response").getBoolean("executed"))
        } finally {
            com.jarvisai.assistant.service.TaskExecutor.testDecisionOverride = null
            com.jarvisai.assistant.service.JarvisAccessibilityService.testOverrideRootNodeProvider = null
            com.jarvisai.assistant.service.JarvisAccessibilityService.testOverrideEnabledState = null
        }
    }
}
