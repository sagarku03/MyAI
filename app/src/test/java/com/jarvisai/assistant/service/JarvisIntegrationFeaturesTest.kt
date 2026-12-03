package com.jarvisai.assistant.service

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jarvisai.assistant.audio.SileroVadManager
import com.jarvisai.assistant.telephony.JarvisTelephonyManager
import com.jarvisai.assistant.termux.JarvisTermuxBridge
import com.jarvisai.assistant.voicenote.JarvisVoiceNoteManager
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
class JarvisIntegrationFeaturesTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun testToolRegistry_includesAllSuperchargedTools() {
        val toolNames = ToolRegistry.ALL_TOOLS.map { it.name }
        assertEquals(8, ToolRegistry.ALL_TOOLS.size)

        assertTrue(toolNames.contains(ToolRegistry.TOOL_EXECUTE_SCREEN_OPERATOR_GOAL))
        assertTrue(toolNames.contains(ToolRegistry.TOOL_LAUNCH_APPLICATION))
        assertTrue(toolNames.contains(ToolRegistry.TOOL_CONTROL_DEVICE_HARDWARE))
        assertTrue(toolNames.contains(ToolRegistry.TOOL_INSPECT_LIVE_SCREEN))
        assertTrue(toolNames.contains(ToolRegistry.TOOL_SEND_COMMUNICATION_MESSAGE))
        assertTrue(toolNames.contains(ToolRegistry.TOOL_TRIGGER_TACTICAL_SUPERPOWER))
        assertTrue(toolNames.contains(ToolRegistry.TOOL_QUERY_MEMORY_VAULT))
        assertTrue(toolNames.contains(ToolRegistry.TOOL_STOP_OR_UNDO_ACTION))

        val declarations = ToolRegistry.buildDeclarationsJsonArray()
        assertEquals(
            ToolRegistry.ALL_TOOLS.size + JarvisCodingToolsProvider.getCodingToolDeclarations().length(),
            declarations.length()
        )
        assertEquals(14, declarations.length())

        val declarationNames = (0 until declarations.length()).map {
            declarations.getJSONObject(it).getString("name")
        }.toSet()
        assertTrue(declarationNames.contains(JarvisCodingToolsProvider.TOOL_DELEGATE_TO_CODING_AGENT))
        assertTrue(declarationNames.contains(JarvisCodingToolsProvider.TOOL_CHECK_ACTIVE_AGENT_STATUS))
        assertTrue(declarationNames.contains(JarvisCodingToolsProvider.TOOL_STOP_ACTIVE_AGENT_TASK))
        assertTrue(declarationNames.contains(JarvisCodingToolsProvider.TOOL_EXECUTE_TERMINAL_COMMAND))
        assertTrue(declarationNames.contains(JarvisCodingToolsProvider.TOOL_GET_ACTIVE_CODE_EDITOR_CONTENT))
        assertTrue(declarationNames.contains(JarvisCodingToolsProvider.TOOL_INSPECT_GIT_STATUS))
    }

    @Test
    fun testSileroVadManager_classifiesSilenceVsAcousticEnergy() {
        val vad = SileroVadManager(energyThreshold = 200.0, speechConfidenceThreshold = 0.4f)

        // Flat silence buffer (all zeros)
        val silenceBuffer = ByteArray(1024)
        val silenceResult = vad.processFrame(silenceBuffer)
        assertFalse("Pure silence should not be classified as speech", silenceResult.isSpeech)
        assertEquals(0.0, silenceResult.energyRms, 0.001)

        // Simulated alternating speech waveform (500Hz sine approximation with energy)
        val speechBuffer = ByteArray(1024)
        for (i in 0 until 512) {
            val sample = (kotlin.math.sin(i.toDouble() * 0.2) * 1500).toInt().toShort()
            speechBuffer[i * 2] = (sample.toInt() and 0xFF).toByte()
            speechBuffer[i * 2 + 1] = ((sample.toInt() shr 8) and 0xFF).toByte()
        }

        val speechResult1 = vad.processFrame(speechBuffer)
        val speechResult2 = vad.processFrame(speechBuffer)
        assertTrue("Speech frame with sustained energy should be classified as active speech", speechResult2.isSpeech)
        assertTrue("Speech frame should have RMS above energyThreshold", speechResult2.energyRms > 200.0)
    }

    @Test
    fun testTermuxBridge_handlesUninstalledAppGracefully() {
        val bridge = JarvisTermuxBridge(context)
        val isInstalled = bridge.isTermuxInstalled()
        assertNotNull(isInstalled)

        // Calling hasRunCommandPermission should not throw an exception
        val hasPermission = bridge.hasRunCommandPermission()
        assertNotNull(hasPermission)
    }

    @Test
    fun testTelephonyManager_resolvesCallerSafely() {
        val telephonyManager = JarvisTelephonyManager(context)
        val resolvedUnknown = telephonyManager.resolveCallerName(null)
        assertEquals("Unknown Caller", resolvedUnknown)

        val resolvedBlank = telephonyManager.resolveCallerName("")
        assertEquals("Unknown Caller", resolvedBlank)

        val resolvedNumber = telephonyManager.resolveCallerName("+919876543210")
        assertNotNull(resolvedNumber)
    }

    @Test
    fun testVoiceNoteManager_recordsAndTracksContext() {
        JarvisVoiceNoteManager.recordVoiceNoteDetected(
            senderName = "Alex",
            chatName = "Project Alpha",
            detectedLanguage = "English",
            meaning = "Meeting scheduled at 4 PM"
        )

        val current = JarvisVoiceNoteManager.lastVoiceNote
        assertNotNull(current)
        assertEquals("Alex", current?.senderName)
        assertEquals("Project Alpha", current?.chatName)
        assertEquals("English", current?.detectedLanguage)
        assertEquals("Meeting scheduled at 4 PM", current?.transcribedMeaning)
    }

    @Test
    fun testJarvisDestinations_includesBrowserAndAgentHub() {
        val destRoutes = com.jarvisai.assistant.ui.JarvisDestination.entries.map { it.route }
        assertTrue("JarvisDestination should contain browser", destRoutes.contains("browser"))
        assertTrue("JarvisDestination should contain agent_hub", destRoutes.contains("agent_hub"))
    }

    @Test
    fun testAntiMisclickGuard_handlesDisabledOrPackageMismatch() {
        val result = JarvisAccessibilityService.clickOrdinalElement(
            context = context,
            ordinalIndex = 1,
            categoryHint = "video",
            expectedPackage = "com.google.android.youtube"
        )
        assertNotNull(result)
        // In Robolectric without enabled a11y service, it safely returns executed=false without crashing or clicking
        assertFalse("Should not click when accessibility service is disabled", result.executed)
    }
}
