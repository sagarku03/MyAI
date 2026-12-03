package com.jarvisai.assistant.service

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ApplicationProvider
import com.jarvisai.assistant.audio.AdaptiveEchoCanceller
import com.jarvisai.assistant.audio.FullDuplexVoiceEngine
import com.jarvisai.assistant.audio.LiveSpeechTurnDetector
import com.jarvisai.assistant.audio.SileroVadManager
import com.jarvisai.assistant.data.network.GeminiApiService
import com.jarvisai.assistant.model.SupportedLanguage
import com.jarvisai.assistant.model.VoiceGender
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MayaParityControlAndVoiceTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        JarvisAccessibilityService.testOverrideEnabledState = null
        JarvisAccessibilityService.testOverrideRootNodeProvider = null
        JarvisAccessibilityService.testCoordinateTapHandler = null
        JarvisAccessibilityService.testGlobalActionHandler = null
        JarvisAccessibilityService.testSimulateUnchangedScrollContent = false
    }

    @After
    fun tearDown() {
        JarvisAccessibilityService.testOverrideEnabledState = null
        JarvisAccessibilityService.testOverrideRootNodeProvider = null
        JarvisAccessibilityService.testCoordinateTapHandler = null
        JarvisAccessibilityService.testGlobalActionHandler = null
        JarvisAccessibilityService.testSimulateUnchangedScrollContent = false
    }

    @Test
    fun adaptiveEchoCanceller_suppressesAlignedSpeakerEchoAndDetectsPitch() {
        val aec = AdaptiveEchoCanceller()
        val farSamples = 960 // 40ms @ 24kHz
        val farPcm = ByteArray(farSamples * 2)
        for (i in 0 until farSamples) {
            val s = (sin(2.0 * PI * 440.0 * i / 24000.0) * 14000.0).toInt().toShort()
            farPcm[i * 2] = (s.toInt() and 0xFF).toByte()
            farPcm[i * 2 + 1] = ((s.toInt() shr 8) and 0xFF).toByte()
        }

        // Fill render ring so acoustic delay window (~60ms = 960 samples @ 16kHz) has history
        repeat(5) {
            aec.pushFarEndPcm(farPcm, farPcm.size, sampleRate = 24000)
        }

        val nearSamples = 640 // 40ms @ 16kHz
        val voicedNearPcm = ByteArray(nearSamples * 2)
        for (i in 0 until nearSamples) {
            val humanVoice = sin(2.0 * PI * 180.0 * i / 16000.0) * 6000.0
            val s = humanVoice.toInt().toShort()
            voicedNearPcm[i * 2] = (s.toInt() and 0xFF).toByte()
            voicedNearPcm[i * 2 + 1] = ((s.toInt() shr 8) and 0xFF).toByte()
        }

        val metrics = aec.processCaptureFrame(voicedNearPcm, voicedNearPcm.size, applyEchoSubtraction = true)
        assertTrue("Voiced 180Hz signal should show clear periodicity", metrics.harmonicity > 0.35f)
        assertTrue("Pitch estimator should lock near 180Hz (${metrics.pitchHz})", metrics.pitchHz in 140f..220f)
        assertTrue("Voice-band energy should dominate over rumble/hiss", metrics.voiceBandRatio > 0.45f)
    }

    @Test
    fun fullDuplexEngine_usesTwoStageBargeInAndRetainsCleanedPreRoll() {
        val engine = FullDuplexVoiceEngine(
            SileroVadManager(energyThreshold = 150.0, speechConfidenceThreshold = 0.38f)
        )
        engine.onPlaybackTurnStarted()

        val farPcm = ByteArray(1920)
        for (i in 0 until 960) {
            val s = (sin(2.0 * PI * 300.0 * i / 24000.0) * 8000.0).toInt().toShort()
            farPcm[i * 2] = (s.toInt() and 0xFF).toByte()
            farPcm[i * 2 + 1] = ((s.toInt() shr 8) and 0xFF).toByte()
        }
        repeat(4) {
            engine.reportFarEndPlaybackFrame(farPcm, farPcm.size, sampleRate = 24000)
        }

        // Calibration frames (quiet ambient)
        val quietMic = ByteArray(1280)
        repeat(5) {
            engine.evaluateDuringPlayback(quietMic, quietMic.size, ambientNoiseRms = 0.008f, isExternalHeadset = false)
        }

        // Loud human vocal barge-in (220Hz vowel-like periodic signal)
        val userSpeech = ByteArray(1280)
        for (i in 0 until 640) {
            val s = (sin(2.0 * PI * 220.0 * i / 16000.0) * 9500.0).toInt().toShort()
            userSpeech[i * 2] = (s.toInt() and 0xFF).toByte()
            userSpeech[i * 2 + 1] = ((s.toInt() shr 8) and 0xFF).toByte()
        }

        val stage1 = engine.evaluateDuringPlayback(userSpeech, userSpeech.size, ambientNoiseRms = 0.008f, isExternalHeadset = false)
        assertEquals(FullDuplexVoiceEngine.BargeInStage.PAUSED, stage1.bargeInStage)
        assertTrue("Stage 1 should pause/duck local speaker first", stage1.shouldPausePlayback)
        assertFalse("Stage 1 alone should wait for confirmation before full barge-in", stage1.shouldTriggerBargeIn)

        val stage2 = engine.evaluateDuringPlayback(userSpeech, userSpeech.size, ambientNoiseRms = 0.008f, isExternalHeadset = false)
        assertEquals(FullDuplexVoiceEngine.BargeInStage.COMMITTED, stage2.bargeInStage)
        assertTrue("Stage 2 sustained double-talk should commit barge-in", stage2.shouldTriggerBargeIn)

        val preRoll = engine.drainPreRollFrames()
        assertTrue("Pre-roll buffer should contain opening speech frames", preRoll.size >= 2)
    }

    @Test
    fun toolRegistry_keepsBaseTestsGreenAndExposesInteractiveToolsToLiveVoice() {
        assertEquals(8, ToolRegistry.ALL_TOOLS.size)
        assertEquals(14, ToolRegistry.buildDeclarationsJsonArray().length())

        val liveArray = ToolRegistry.buildLiveVoiceDeclarationsJsonArray(
            includeNonBlockingBehavior = true,
            includeInteractiveScreenTools = true
        )
        val liveNames = (0 until liveArray.length()).map { liveArray.getJSONObject(it).getString("name") }.toSet()
        assertTrue(liveNames.contains(JarvisCodingToolsProvider.TOOL_CHECK_ACTIVE_AGENT_STATUS))
        assertTrue(liveNames.contains(JarvisCodingToolsProvider.TOOL_STOP_ACTIVE_AGENT_TASK))
        assertTrue(liveNames.contains(ToolRegistry.TOOL_READ_SCREEN_ELEMENTS))
        assertTrue(liveNames.contains(ToolRegistry.TOOL_TAP_ELEMENT))
        assertTrue(liveNames.contains(ToolRegistry.TOOL_TAP_TEXT))
        assertTrue(liveNames.contains(ToolRegistry.TOOL_TAP_COORDINATES))
        assertTrue(liveNames.contains(ToolRegistry.TOOL_WAIT_FOR_SCREEN_TEXT))
        assertTrue(liveNames.contains(ToolRegistry.TOOL_GO_BACK))
        assertTrue(liveNames.contains(ToolRegistry.TOOL_FIND_TOOL))
        assertTrue(liveNames.contains(ToolRegistry.TOOL_RUN_TOOL))
    }

    @Test
    fun letterboxCoordinateMappingAndRedRingOverlayWorkAccurately() {
        val metrics = context.resources.displayMetrics
        val physW = metrics.widthPixels.toFloat().coerceAtLeast(360f)
        val physH = metrics.heightPixels.toFloat().coerceAtLeast(640f)

        // Create a square 1000x1000 letterboxed image containing the portrait screen centered horizontally
        val imgSize = 1000
        val centerCheck = JarvisAccessibilityService.isCoordinateInLetterboxBorder(context, 500f, 500f, imgSize, imgSize)
        assertFalse("Center of preview must not be flagged as black letterbox border", centerCheck)
        val leftBorderCheck = JarvisAccessibilityService.isCoordinateInLetterboxBorder(context, 10f, 500f, imgSize, imgSize)
        assertTrue("Left black letterbox bar must be detected", leftBorderCheck)

        val (mappedX, mappedY) = JarvisAccessibilityService.resolvePhysicalScreenCoordinates(
            context = context,
            rawX = 500f,
            rawY = 500f,
            streamCaptureWidth = imgSize,
            streamCaptureHeight = imgSize,
            space = "image"
        )
        assertEquals(physW / 2f, mappedX, 20f)
        assertEquals(physH / 2f, mappedY, 20f)

        // Render Red-Ring proof onto a dark bitmap and verify red pixels appear around tap center
        val src = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888)
        src.eraseColor(Color.BLACK)
        val overlaid = JarvisAccessibilityService.renderRedRingTapOverlay(
            sourceBitmap = src,
            physX = (physW / 2f).toInt(),
            physY = (physH / 2f).toInt(),
            physW = physW.toInt(),
            physH = physH.toInt()
        )
        val centerPixel = overlaid.getPixel(overlaid.width / 2, overlaid.height / 2)
        assertTrue("Center tap proof dot must be red", Color.red(centerPixel) > 200 && Color.blue(centerPixel) < 50)
    }

    @Test
    fun elementCacheDriftDetectionAndRepeatRefusalGateProtectActions() = runBlocking {
        JarvisAccessibilityService.testOverrideEnabledState = true

        val button1 = AccessibilityNodeInfo.obtain().apply {
            text = "Subscribe"
            className = "android.widget.Button"
            packageName = "com.example.testapp"
            isClickable = true
            isVisibleToUser = true
            @Suppress("DEPRECATION")
            setBoundsInScreen(android.graphics.Rect(100, 200, 350, 280))
        }
        val root1 = AccessibilityNodeInfo.obtain().apply {
            className = "android.widget.FrameLayout"
            packageName = "com.example.testapp"
            isVisibleToUser = true
        }
        Shadows.shadowOf(root1).addChild(button1)
        JarvisAccessibilityService.testOverrideRootNodeProvider = { root1 }

        val readRes = JarvisAccessibilityService.readScreenElementsIndexed(context)
        assertTrue(readRes.elements.isNotEmpty())
        val firstId = readRes.elements.first { it.text == "Subscribe" }.id

        // Now simulate UI drifting/changing under cached #id before tap_element runs
        val buttonChanged = AccessibilityNodeInfo.obtain().apply {
            text = "Delete Account"
            className = "android.widget.Button"
            packageName = "com.example.testapp"
            isClickable = true
            isVisibleToUser = true
            @Suppress("DEPRECATION")
            setBoundsInScreen(android.graphics.Rect(100, 200, 350, 280))
        }
        val rootChanged = AccessibilityNodeInfo.obtain().apply {
            className = "android.widget.FrameLayout"
            packageName = "com.example.testapp"
            isVisibleToUser = true
        }
        Shadows.shadowOf(rootChanged).addChild(buttonChanged)
        JarvisAccessibilityService.testOverrideRootNodeProvider = { rootChanged }

        val driftedTap = JarvisAccessibilityService.tapCachedElement(context, firstId)
        assertFalse("Drifted element label must fail safely instead of misclicking", driftedTap.executed)
        assertEquals("STALE_ELEMENT_DRIFT", driftedTap.errorCode)

        // Verify find_tool + P90 Repeat-Refusal Gate in LiveAgentToolExecutor
        val executor = LiveAgentToolExecutor(context)
        val findRes = executor.executeToolCall(
            ToolRegistry.TOOL_FIND_TOOL,
            "c_find",
            JSONObject().put("query", "alarm timer")
        )
        assertTrue(findRes.executed)
        assertTrue(findRes.responseJson.getJSONArray("matches").toString().contains(ToolRegistry.TOOL_SET_ALARM_OR_TIMER))

        // Repeat identical failing tap_text twice -> 3rd call must be refused with EXACT_REPEAT_REFUSED
        val missingArgs = JSONObject().put("text", "NonExistentGhostButton")
        val fail1 = executor.executeToolCall(ToolRegistry.TOOL_TAP_TEXT, "c1", missingArgs)
        val fail2 = executor.executeToolCall(ToolRegistry.TOOL_TAP_TEXT, "c2", missingArgs)
        val refused3 = executor.executeToolCall(ToolRegistry.TOOL_TAP_TEXT, "c3", missingArgs)
        assertFalse(fail1.executed)
        assertFalse(fail2.executed)
        assertFalse(refused3.executed)
        assertEquals("EXACT_REPEAT_REFUSED", refused3.errorCode)
    }

    @Test
    fun recoveryEngine_executesSmartThreeTierRecoveryEscalation() = runBlocking {
        JarvisAccessibilityService.testOverrideEnabledState = true
        val engine = RecoveryEngine()
        val launcher = AppLauncherManager(context)

        // Stage 1 -> Vision corrective action
        repeat(3) {
            engine.recordActionSignature("click_text(Missing)")
            engine.recordScreenHash(778899)
        }
        val tier1 = engine.executeSmartThreeTierRecovery(
            context = context,
            goal = "Open YouTube and subscribe",
            targetAppName = "YouTube",
            targetPackageName = "com.google.android.youtube",
            appLauncher = launcher,
            history = listOf("Step 1 failed"),
            onVisionCorrectiveDecision = { _ -> true to "Tapped corrective badge" }
        )
        assertEquals(1, tier1.recoveryStage)
        assertEquals("RECOVERY_TIER1_VISION_CORRECTIVE", tier1.strategyName)
        assertTrue(tier1.succeeded)

        // Stage 2 -> Back + 700ms + Reopen app
        engine.recordActionSignature("click_text(Missing)")
        engine.recordScreenHash(778899)
        var backPressed = false
        JarvisAccessibilityService.testGlobalActionHandler = { _ ->
            backPressed = true
            true
        }
        val tier2 = engine.executeSmartThreeTierRecovery(
            context = context,
            goal = "Open YouTube and subscribe",
            targetAppName = "YouTube",
            targetPackageName = "com.google.android.youtube",
            appLauncher = launcher,
            history = listOf("Step 1 failed", "Step 2 failed")
        )
        assertEquals(2, tier2.recoveryStage)
        assertEquals("RECOVERY_TIER2_BACK_REOPEN_APP", tier2.strategyName)
        assertTrue(backPressed)

        // Stage 3 -> LLM Replan
        engine.recordActionSignature("click_text(Missing)")
        engine.recordScreenHash(778899)
        val tier3 = engine.executeSmartThreeTierRecovery(
            context = context,
            goal = "Open YouTube and subscribe",
            targetAppName = "YouTube",
            targetPackageName = "com.google.android.youtube",
            appLauncher = launcher,
            history = listOf("Step 1 failed", "Step 2 failed", "Step 3 failed"),
            onLlmReplan = { _ -> "Use search icon top right instead of home feed" }
        )
        assertEquals(3, tier3.recoveryStage)
        assertEquals("RECOVERY_TIER3_LLM_REPLAN", tier3.strategyName)
        assertTrue(tier3.summary.contains("Use search icon"))
    }

    @Test
    fun liveSpeechTurnDetector_calibratesNoisyRoom_finalizesTurnFast_andReleasesFlatNoise() {
        val detector = LiveSpeechTurnDetector()

        // 1. Steady 60Hz + 5.5kHz room fan/TV background hum (~0.024 normalized RMS, above legacy 0.010f cap)
        val noisyIdlePcm = ByteArray(1280)
        for (i in 0 until 640) {
            val hum = sin(2.0 * PI * 60.0 * i / 16000.0) * 180.0 +
                sin(2.0 * PI * 5500.0 * i / 16000.0) * 160.0
            val s = hum.toInt().toShort()
            noisyIdlePcm[i * 2] = (s.toInt() and 0xFF).toByte()
            noisyIdlePcm[i * 2 + 1] = ((s.toInt() shr 8) and 0xFF).toByte()
        }
        val noisyRms = 0.024f

        var stuckSpeakingCount = 0
        var lastAmbient = 0f
        repeat(20) {
            val res = detector.processFrame(
                gainedPcm = noisyIdlePcm,
                bytesRead = noisyIdlePcm.size,
                rawRms = noisyRms,
                interimTranscript = ""
            )
            lastAmbient = res.ambientNoiseRms
            if (res.isUserSpeaking) stuckSpeakingCount++
            assertFalse("Idle noisy room frames must stay attenuated", res.sendUnattenuatedSpeech)
        }
        assertTrue("Ambient floor should adapt above legacy 0.015f (was $lastAmbient)", lastAmbient >= 0.017f)
        assertEquals("Noisy idle hum must never lock on User Speaking...", 0, stuckSpeakingCount)

        // Check comfort attenuation helper produces ~20x quieter idle signal
        val attenuated = LiveSpeechTurnDetector.scalePcmInto(
            source = noisyIdlePcm,
            dest = ByteArray(noisyIdlePcm.size),
            bytesRead = noisyIdlePcm.size,
            gainFactor = LiveSpeechTurnDetector.IDLE_NOISE_ATTENUATION_FACTOR
        )
        val maxAbsAttenuated = (0 until 640).maxOf { idx ->
            kotlin.math.abs(((attenuated[idx * 2 + 1].toInt() shl 8) or (attenuated[idx * 2].toInt() and 0xFF)).toShort().toInt())
        }
        assertTrue("Comfort attenuation must attenuate idle noise significantly ($maxAbsAttenuated)", maxAbsAttenuated <= 85)

        // 2. Genuine human speech burst (240Hz formant vowel @ high SNR) -> should finalize cleanly in ~520ms
        val speechPcm = ByteArray(1280)
        for (i in 0 until 640) {
            val s = (sin(2.0 * PI * 240.0 * i / 16000.0) * 1800.0).toInt().toShort()
            speechPcm[i * 2] = (s.toInt() and 0xFF).toByte()
            speechPcm[i * 2 + 1] = ((s.toInt() shr 8) and 0xFF).toByte()
        }
        var onsetSeen = false
        var flushedPreRoll = 0
        repeat(8) {
            val res = detector.processFrame(
                gainedPcm = speechPcm,
                bytesRead = speechPcm.size,
                rawRms = 0.13f,
                interimTranscript = ""
            )
            if (res.justStartedSpeaking) {
                onsetSeen = true
                flushedPreRoll = res.preRollFramesToFlush.size
            }
        }
        assertTrue("Human utterance must enter User Speaking", onsetSeen)
        assertTrue("Speech onset must flush buffered pre-roll frames", flushedPreRoll >= 2)

        // Trailing silence with transcript "Hello" -> Hybrid VAD should emit audioStreamEnd quickly (< 400ms)
        var emittedStreamEnd = false
        var transitionedToProcessing = false
        for (step in 1..15) {
            val endRes = detector.processFrame(
                gainedPcm = noisyIdlePcm,
                bytesRead = noisyIdlePcm.size,
                rawRms = noisyRms,
                interimTranscript = "Hello"
            )
            if (endRes.shouldEmitAudioStreamEnd) {
                emittedStreamEnd = true
                transitionedToProcessing = endRes.shouldTransitionToProcessing
                break
            }
        }
        assertTrue("Completed user utterance must emit Hybrid VAD audioStreamEnd", emittedStreamEnd)
        assertTrue("Completed turn must transition UI to Processing...", transitionedToProcessing)

        // 3. Anti-stick recovery: even if forced into speaking by a sudden click, flat low-contrast hum must auto-release
        detector.reset()
        detector.notifyExternalBargeInStarted(nowMs = 1000L, initialFrames = 2)
        val flatHum = ByteArray(1280)
        for (i in 0 until 640) {
            val s = (sin(2.0 * PI * 120.0 * i / 16000.0) * 195.0).toInt().toShort()
            flatHum[i * 2] = (s.toInt() and 0xFF).toByte()
            flatHum[i * 2 + 1] = ((s.toInt() shr 8) and 0xFF).toByte()
        }
        var released = false
        repeat(60) { idx ->
            val r = detector.processFrame(
                gainedPcm = flatHum,
                bytesRead = flatHum.size,
                rawRms = 0.016f,
                interimTranscript = "",
                nowMs = 1000L + (idx + 1) * 40L
            )
            if (r.noiseFalseAlarmReleased) {
                released = true
            }
        }
        assertTrue("Sustained flat low-SNR hum must auto-release via anti-stick guard", released)
    }

    @Test
    fun liveManager_blocksVietnameseHallucinations_andEnablesFastVadInEchoGuard() {
        val manager = GeminiLiveVoiceManager(context, GeminiApiService())

        // Regression test from device screen recording: Vietnamese hallucination "Chào mí ngụi." must be blocked
        assertEquals("", manager.sanitizeTranscriptChunkScript("Chào mí ngụi."))
        assertEquals("", manager.sanitizeTranscriptChunkScript("Cảm ơn các bạn"))

        // Valid Hinglish & Hindi Devanagari user speech must remain intact
        assertEquals("Hello sun raha hai?", manager.sanitizeTranscriptChunkScript("Hello sun raha hai?"))
        assertEquals("कनेक्ट हो गया", manager.sanitizeTranscriptChunkScript("कनेक्ट हो गया"))
        assertEquals("Hello.", manager.sanitizeTranscriptChunkScript("<noise> Hello.").trim())
        assertEquals("", manager.sanitizeTranscriptChunkScript("."))
        assertEquals("", manager.sanitizeTranscriptChunkScript("<noise>"))

        // Official Hybrid VAD audioStreamEnd payload format
        val endPayload = manager.buildRealtimeAudioStreamEndPayload()
        assertTrue(endPayload.getJSONObject("realtimeInput").getBoolean("audioStreamEnd"))

        // Echo-Guard Safe Mode (fullDuplex=false) must STILL send fast realtimeInputConfig.automaticActivityDetection
        val setup = manager.buildSetupMessage(
            modelPath = "models/gemini-2.5-flash-native-audio-latest",
            voicePersona = "Puck",
            voiceGender = VoiceGender.MALE,
            assistantName = "Agentra",
            language = SupportedLanguage.HINGLISH,
            memories = emptyList(),
            includeAffectiveDialog = false
        )
        val vad = setup.getJSONObject("setup")
            .getJSONObject("realtimeInputConfig")
            .getJSONObject("automaticActivityDetection")
        assertFalse(vad.getBoolean("disabled"))
        assertEquals("END_SENSITIVITY_HIGH", vad.getString("endOfSpeechSensitivity"))
    }

    @Test
    fun shortHelloUtterance_emitsAudioStreamEnd_andYouTubeAlreadySubscribedDoesNotClickShorts() {
        // 1. Short word ("Hello", just 2 active high-SNR vocal frames) MUST commit audioStreamEnd cleanly!
        val detector = LiveSpeechTurnDetector()
        val quietPcm = ByteArray(1280)
        repeat(5) {
            detector.processFrame(quietPcm, quietPcm.size, 0.005f, "")
        }
        val helloPcm = ByteArray(1280)
        for (i in 0 until 640) {
            val s = (sin(2.0 * PI * 240.0 * i / 16000.0) * 1600.0).toInt().toShort()
            helloPcm[i * 2] = (s.toInt() and 0xFF).toByte()
            helloPcm[i * 2 + 1] = ((s.toInt() shr 8) and 0xFF).toByte()
        }
        val d1 = detector.processFrame(helloPcm, helloPcm.size, 0.055f, "")
        val d2 = detector.processFrame(helloPcm, helloPcm.size, 0.055f, "")
        assertTrue("Short word onset must start User Speaking", d1.isUserSpeaking || d2.isUserSpeaking)

        var finalized = false
        var droppedAsFalseAlarm = false
        for (step in 1..16) {
            val tail = detector.processFrame(quietPcm, quietPcm.size, 0.005f, "")
            if (tail.shouldEmitAudioStreamEnd) {
                finalized = true
                break
            }
            if (tail.noiseFalseAlarmReleased) droppedAsFalseAlarm = true
        }
        assertFalse("Short spoken 'Hello' must NOT be dropped as noise false alarm", droppedAsFalseAlarm)
        assertTrue("Short spoken 'Hello' must emit Hybrid VAD audioStreamEnd", finalized)

        // 2. YouTube MrBeast already-subscribed screen MUST conclude honestly instead of tapping Shorts or lying
        val alreadySubscribedSnapshot = ScreenContextSnapshot(
            activePackageName = "com.google.android.youtube",
            windowTitle = "YouTube",
            serviceEnabled = true,
            elements = listOf(
                ScreenElementSnapshot(
                    index = 0,
                    text = "SUBSCRIBE FOR A COOKIE!",
                    contentDescription = "",
                    viewIdResourceName = "bio",
                    className = "android.widget.TextView",
                    packageName = "com.google.android.youtube",
                    isClickable = false,
                    isEditable = false,
                    isScrollable = false,
                    isFocusable = false,
                    boundsInScreen = "[40,200][500,260]"
                ),
                ScreenElementSnapshot(
                    index = 1,
                    text = "Subscribed",
                    contentDescription = "Unsubscribe from MrBeast",
                    viewIdResourceName = "subscribe_button",
                    className = "android.widget.Button",
                    packageName = "com.google.android.youtube",
                    isClickable = true,
                    isEditable = false,
                    isScrollable = false,
                    isFocusable = true,
                    boundsInScreen = "[40,340][280,420]"
                )
            )
        )
        val decision = TaskExecutor.tryDeterministicYouTubeSubscribeDecision(
            goal = "Mere liye YouTube par MrBeast channel ko subscribe kar do",
            snapshot = alreadySubscribedSnapshot,
            history = listOf("Step 1: action=open_app, target=\"YouTube\", executed=true, ui_changed=true")
        )
        assertTrue("Must resolve deterministically as done", decision != null && decision.action == "done" && decision.isComplete)
        val spoken = decision!!.params.optString("spoken_summary", "")
        assertTrue("Summary must state channel was already subscribed", spoken.contains("pehle se hi", ignoreCase = true))
        assertFalse("Summary must NOT falsely claim bell notification changed", spoken.contains("on kar diya", ignoreCase = true))

        // 3. Transient overlay filter must block 7-item screen-recorder pill ("00:02") & Control Center
        val manager = GeminiLiveVoiceManager(context, GeminiApiService())
        val recorder7Items = ScreenContextSnapshot(
            serviceEnabled = true,
            activePackageName = "com.vivo.floatingwindow",
            windowTitle = "00:02",
            elements = listOf(
                ScreenElementSnapshot(0, "00:02", "", "", "android.widget.TextView", "com.vivo.floatingwindow", false, false, false, false, "[10,10][80,40]"),
                ScreenElementSnapshot(1, "Pause", "", "", "android.widget.Button", "com.vivo.floatingwindow", true, false, false, true, "[85,10][120,40]"),
                ScreenElementSnapshot(2, "Stop", "", "", "android.widget.Button", "com.vivo.floatingwindow", true, false, false, true, "[125,10][160,40]"),
                ScreenElementSnapshot(3, "Draw", "", "", "android.widget.Button", "com.vivo.floatingwindow", true, false, false, true, "[165,10][200,40]"),
                ScreenElementSnapshot(4, "Settings", "", "", "android.widget.Button", "com.vivo.floatingwindow", true, false, false, true, "[205,10][240,40]"),
                ScreenElementSnapshot(5, "Mic", "", "", "android.widget.Button", "com.vivo.floatingwindow", true, false, false, true, "[245,10][280,40]"),
                ScreenElementSnapshot(6, "Close", "", "", "android.widget.Button", "com.vivo.floatingwindow", true, false, false, true, "[285,10][320,40]")
            )
        )
        assertTrue("7-item screen-recorder pill must be treated as transient overlay", manager.isTransientSystemOverlaySnapshot(recorder7Items))
    }

    @Test
    fun intentRouter_ignoresConversationalAawazQuestion_andSetupDisablesThinkingDelayOn25() {
        // Must NEVER adjust media volume when user asks if their voice is audible
        val conversational = IntentRouter.classifyCommand("मेरा आवाज आपको सही से आ रहा है क्या")
        assertFalse(
            "Conversational audio-check must never route to VOLUME_CONTROL",
            conversational.actionName == "VOLUME_CONTROL"
        )
        assertFalse(IntentRouter.isExplicitVolumeCommand("mera aawaz aapko sahi se aa raha hai kya"))

        // Real volume adjustments MUST still match cleanly
        val explicitVol = IntentRouter.classifyCommand("media volume 70% karo")
        assertEquals("VOLUME_CONTROL", explicitVol.actionName)
        assertTrue(IntentRouter.isExplicitVolumeCommand("आवाज कम करो"))

        // Gemini 2.5 Native Audio setup must set thinkingBudget=0 to cut response latency
        val manager = GeminiLiveVoiceManager(context, GeminiApiService())
        val setup = manager.buildSetupMessage(
            modelPath = "models/gemini-2.5-flash-native-audio-latest",
            voicePersona = "Aoede",
            voiceGender = VoiceGender.FEMALE,
            assistantName = "Agentra",
            language = SupportedLanguage.HINGLISH,
            memories = emptyList()
        )
        val thinkingCfg = setup.getJSONObject("setup")
            .getJSONObject("generationConfig")
            .getJSONObject("thinkingConfig")
        assertEquals(0, thinkingCfg.getInt("thinkingBudget"))
    }
}
