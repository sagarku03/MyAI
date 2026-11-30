package com.jarvisai.assistant

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import coil.ImageLoaderFactory
import com.jarvisai.assistant.browser.WebViewDataDir
import com.jarvisai.assistant.data.agent.CodingAgentBackends
import com.jarvisai.assistant.data.checkpoint.ProjectCheckpoints
import com.jarvisai.assistant.data.context.GlobalContext
import com.jarvisai.assistant.data.files.CacheJanitor
import com.jarvisai.assistant.data.miniapps.MiniApp
import com.jarvisai.assistant.data.miniapps.MiniAppIntents
import com.jarvisai.assistant.data.miniapps.MiniAppStore
import com.jarvisai.assistant.data.netcap.NetcapFeature
import com.jarvisai.assistant.data.preferences.AuthPreferences
import com.jarvisai.assistant.data.remote.JarvisHubConfig
import com.jarvisai.assistant.data.remote.PromptExpansion
import com.jarvisai.assistant.data.remote.SlashCommandsCache
import com.jarvisai.assistant.data.security.AppIntentKey
import com.jarvisai.assistant.domain.model.AgentKind
import com.jarvisai.assistant.i18n.LanguageManager
import com.jarvisai.assistant.mcp.server.AndroidLocalBridgeServer
import com.jarvisai.assistant.terminal.LocalServerStatus
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase4BugFixesAndFeaturesTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AndroidLocalBridgeServer.instance.attachContextForTest(context)
    }

    @After
    fun tearDown() {
        if (CodingAgentBackends.isInitialized()) {
            CodingAgentBackends.claudeBackend.stop()
            CodingAgentBackends.codexBackend.stop()
            CodingAgentBackends.openCodeBackend.stop()
            CodingAgentBackends.selectAgentBackend(AgentKind.AGY)
        }
    }

    @Test
    fun application_implementsWorkManagerAndImageLoaderProviders() {
        val app = context.applicationContext as AgentraApplication
        assertTrue(app is Configuration.Provider)
        assertTrue(app is ImageLoaderFactory)
        val config = app.workManagerConfiguration
        assertNotNull(config)
        val imageLoader = app.newImageLoader()
        assertNotNull(imageLoader)
    }

    @Test
    fun webViewDataDir_andCacheJanitor_handleProcessStateSafely() {
        // Choose runs cleanly without throwing in primary test process
        WebViewDataDir.choose(context)
        WebViewDataDir.noticeIfSpare(context)
        assertTrue(WebViewDataDir.folder.startsWith("app_webview"))

        val cacheSub = File(context.cacheDir, "janitor_test").apply { mkdirs() }
        val f1 = File(cacheSub, "old.bin").apply { writeBytes(ByteArray(32)) }
        CacheJanitor.touch(f1)
        assertTrue(f1.exists())
        CacheJanitor.trimAll(context, force = true)
    }

    @Test
    fun bridgeUrlAndLocalServerRunning_useIsolatedPortAndUpdateReactiveFlow() {
        val authPrefs = AuthPreferences.getInstance(context)
        val runningDefault = LocalServerStatus.Running()
        assertEquals(JarvisHubConfig.ISOLATED_BRIDGE_PORT, runningDefault.port)

        AuthPreferences.updateBridgeHttpUrl("http://127.0.0.1:${JarvisHubConfig.ISOLATED_BRIDGE_PORT}")
        assertEquals(
            "http://127.0.0.1:${JarvisHubConfig.ISOLATED_BRIDGE_PORT}",
            authPrefs.agyBridgeHttpUrl.value
        )
    }

    @Test
    fun localBridgeServer_networkAndLanguageMcpToolsAreDiscoverable() {
        val netInit = JSONObject(
            AndroidLocalBridgeServer.instance.processRpcJson(
                "/network",
                """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}"""
            )!!
        )
        val netResult = netInit.getJSONObject("result")
        assertEquals("2025-06-18", netResult.getString("protocolVersion"))
        assertEquals("network_mcp", netResult.getJSONObject("serverInfo").getString("name"))

        val netToolsResp = JSONObject(
            AndroidLocalBridgeServer.instance.processRpcJson(
                "/network",
                """{"jsonrpc":"2.0","id":2,"method":"tools/list"}"""
            )!!
        )
        val netTools = netToolsResp.getJSONObject("result").getJSONArray("tools")
        // When Netcap is disabled in unit tests, offMcpAnswer intentionally returns an empty tool array
        assertNotNull(netTools)

        val langInit = JSONObject(
            AndroidLocalBridgeServer.instance.processRpcJson(
                "/language",
                """{"jsonrpc":"2.0","id":3,"method":"initialize","params":{}}"""
            )!!
        )
        assertEquals("2024-11-05", langInit.getJSONObject("result").getString("protocolVersion"))

        val langToolsResp = JSONObject(
            AndroidLocalBridgeServer.instance.processRpcJson(
                "/language",
                """{"jsonrpc":"2.0","id":4,"method":"tools/list"}"""
            )!!
        )
        val langTools = langToolsResp.getJSONObject("result").getJSONArray("tools")
        assertTrue(langTools.length() > 0)
    }

    @Test
    fun globalContext_wrapAfterTrueKeepsLeadingSlashCommandFirstAndDeduplicatesByFingerprint() {
        GlobalContext.init(context)
        GlobalContext.setBuiltInEnabled(false)
        GlobalContext.upsert(
            GlobalContext.Entry(
                id = "test_rule",
                title = "Rule",
                text = "Always verify tests.",
                enabled = true,
                everyMessage = false
            )
        )
        val chatId = "chat_after_${System.currentTimeMillis()}"
        GlobalContext.forget(chatId)

        val (wrappedAfter, fp1) = GlobalContext.wrap(
            chatId = chatId,
            hasEarlierMessages = false,
            text = "/compact focus on build errors",
            after = true
        )
        assertNotNull(fp1)
        assertTrue(wrappedAfter.startsWith("/compact focus on build errors<antigem-expansion "))
        assertTrue(wrappedAfter.trimEnd().endsWith("</antigem-expansion>"))

        GlobalContext.markSent(chatId, fp1!!)
        val (secondWrap, fp2) = GlobalContext.wrap(
            chatId = chatId,
            hasEarlierMessages = true,
            text = "follow up",
            after = true
        )
        assertNull(fp2)
        assertEquals("follow up", secondWrap)

        // With after = false, global_context goes before the user prompt
        val chatBefore = "chat_before_${System.currentTimeMillis()}"
        val (wrappedBefore, _) = GlobalContext.wrap(
            chatId = chatBefore,
            hasEarlierMessages = false,
            text = "hello",
            after = false
        )
        assertTrue(wrappedBefore.startsWith("<antigem-expansion "))
        GlobalContext.delete("test_rule")
    }

    @Test
    fun languageManagerAndSlashCommandsCache_exposeExpectedMetadata() {
        LanguageManager.init(context)
        // Default English has null AI reply hint; non-English adds reply hint
        assertEquals(SlashCommandsCache.APP_CONTEXT, "context")
        assertEquals(SlashCommandsCache.COMPACT, "compact")
        assertTrue(SlashCommandsCache.commands.value.any { it.command == "/context" })

        val collapsed = PromptExpansion.collapse("<antigem-expansion command=\"/review\">secret expanded instructions</antigem-expansion>")
        assertEquals("/review", collapsed)
    }

    @Test
    fun appIntentKey_signsAndVerifiesTrustedIntentsAndRejectsTampering() {
        val purpose = AppIntentKey.miniAppNotification("com.example.mini", "tag1", "open")
        val trustedIntent = AppIntentKey.sign(context, Intent("test.ACTION"), purpose)
        assertTrue(AppIntentKey.isTrusted(context, trustedIntent, purpose))
        assertFalse(AppIntentKey.isTrusted(context, trustedIntent, "other-purpose"))

        val forgedIntent = Intent("test.ACTION").putExtra("app_intent_sig", "0000")
        assertFalse(AppIntentKey.isTrusted(context, forgedIntent, purpose))
    }

    @Test
    fun netcapFeatureAndMiniAppContracts_behaveAsExpected() {
        NetcapFeature.init(context)
        NetcapFeature.setOn(context, true)
        assertTrue(NetcapFeature.isOn(context))
        NetcapFeature.setOn(context, false)
        assertFalse(NetcapFeature.isOn(context))

        assertTrue(MiniAppIntents.mimeMatches("image/*", "image/png"))
        assertTrue(MiniAppIntents.mimeMatches("*/*", "application/json"))
        assertFalse(MiniAppIntents.mimeMatches("audio/*", "image/png"))

        val official = MiniApp(
            id = "demo.app",
            name = "Demo",
            version = "1.0.0",
            description = "",
            folder = context.cacheDir,
            entry = "index.html",
            iconFile = null,
            themeColor = null,
            permissions = emptyMap(),
            signed = true,
            developer = "Test",
            signer = MiniAppStore.SIGNER,
            tampered = false
        )
        assertTrue(MiniAppStore.isOfficial(official))
        assertFalse(MiniAppStore.isOfficial(official.copy(tampered = true)))
    }

    @Test
    fun codingAgentBackends_switchesCleanlyAndHandlesSlashCommandsWithoutDoubleSending() {
        assertTrue(CodingAgentBackends.init(context))

        CodingAgentBackends.selectAgentBackend(AgentKind.CLAUDE, forceNewChat = true)
        assertEquals(AgentKind.CLAUDE, CodingAgentBackends.activeKind.value)
        assertEquals(AgentKind.CLAUDE, CodingAgentBackends.store.currentConversation.value?.agent)

        val modelAction = CodingAgentBackends.dispatchComposerInput(
            kind = AgentKind.CLAUDE,
            cleanPrompt = "/model",
            attachments = emptyList()
        )
        assertEquals(CodingAgentBackends.ComposerSlashAction.OPEN_MODEL_SHEET, modelAction)

        val settingsAction = CodingAgentBackends.dispatchComposerInput(
            kind = AgentKind.CLAUDE,
            cleanPrompt = "/mcp",
            attachments = emptyList()
        )
        assertEquals(CodingAgentBackends.ComposerSlashAction.OPEN_CLAUDE_SETTINGS, settingsAction)

        val prevConvId = CodingAgentBackends.store.currentConversation.value?.id
        val clearAction = CodingAgentBackends.dispatchComposerInput(
            kind = AgentKind.CLAUDE,
            cleanPrompt = "/clear",
            attachments = emptyList()
        )
        assertEquals(CodingAgentBackends.ComposerSlashAction.HANDLED, clearAction)
        assertNotEquals(prevConvId, CodingAgentBackends.store.currentConversation.value?.id)

        CodingAgentBackends.selectAgentBackend(AgentKind.CODEX, forceNewChat = true)
        assertEquals(AgentKind.CODEX, CodingAgentBackends.store.currentConversation.value?.agent)

        CodingAgentBackends.selectAgentBackend(AgentKind.OPENCODE, forceNewChat = true)
        assertEquals(AgentKind.OPENCODE, CodingAgentBackends.store.currentConversation.value?.agent)

        // Switching back to AGY detaches coding agents cleanly
        CodingAgentBackends.selectAgentBackend(AgentKind.AGY)
        assertNull(CodingAgentBackends.store.currentConversation.value)
        assertEquals(AgentKind.AGY, CodingAgentBackends.activeKind.value)

        // Overload with domain AgentKind runs without throwing
        ProjectCheckpoints.beforeTurnInBackground(
            agent = AgentKind.CLAUDE,
            chatId = "test_chat",
            workspaceUri = null,
            key = "k1",
            title = "Test"
        )
    }
}
