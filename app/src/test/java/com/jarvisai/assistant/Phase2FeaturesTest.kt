package com.jarvisai.assistant

import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import com.jarvisai.assistant.agent.AgentKind
import com.jarvisai.assistant.crash.CrashBreadcrumbs
import com.jarvisai.assistant.crash.CrashReportScrubber
import com.jarvisai.assistant.data.checkpoint.CheckpointSettings
import com.jarvisai.assistant.data.checkpoint.ProjectCheckpoints
import com.jarvisai.assistant.data.debug.Troubleshoot
import com.jarvisai.assistant.data.files.AgentraDocumentsProvider
import com.jarvisai.assistant.data.homescreen.HomeActionId
import com.jarvisai.assistant.data.homescreen.HomeActionItem
import com.jarvisai.assistant.data.homescreen.HomeLaunchers
import com.jarvisai.assistant.data.homescreen.HomePrefs
import com.jarvisai.assistant.data.preferences.AuthPreferences
import com.jarvisai.assistant.data.security.AppIntentKey
import com.jarvisai.assistant.terminal.ExtraKeySpec
import com.jarvisai.assistant.terminal.SessionShortcut
import com.jarvisai.assistant.terminal.SessionShortcutAction
import com.jarvisai.assistant.terminal.TerminalExtraKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase2FeaturesTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun terminalExtraKeys_roundTripAndImportProperties() {
        val custom = listOf(
            listOf(
                ExtraKeySpec("ESC"),
                ExtraKeySpec("CTRL c", display = "^C", macro = true),
                ExtraKeySpec("-", popup = ExtraKeySpec("|")),
                ExtraKeySpec("DRAWER")
            )
        )
        val encoded = TerminalExtraKeys.encodeRows(custom)
        val parsed = TerminalExtraKeys.parseRows(encoded)
        assertEquals(1, parsed.size)
        assertEquals(4, parsed[0].size)
        assertTrue(parsed[0][1].macro)
        assertEquals("^C", parsed[0][1].effectiveLabel())
        assertEquals("|", parsed[0][2].popup?.key)

        val propText = """
            # Sample termux.properties
            extra-keys = [['ESC','/','HOME','UP'], \
                          ['TAB','CTRL','LEFT','DOWN']]
            shortcut.create-session = ctrl+t
            shortcut.next-session = ctrl+n
        """.trimIndent()
        val imported = TerminalExtraKeys.importText(propText)
        assertEquals(2, imported.rows.size)
        assertEquals("ESC", imported.rows[0][0].key)
        assertEquals("DOWN", imported.rows[1][3].key)
        assertTrue(imported.shortcuts.any { it.action == SessionShortcutAction.CREATE_SESSION && it.combo == "ctrl+t" })

        val shortcuts = listOf(SessionShortcut(SessionShortcutAction.NEXT_SESSION, "ctrl+n"))
        assertEquals(
            SessionShortcutAction.NEXT_SESSION,
            TerminalExtraKeys.matchShortcut(shortcuts, KeyEvent.KEYCODE_N, ctrl = true, alt = false)
        )
        assertNull(
            TerminalExtraKeys.matchShortcut(shortcuts, KeyEvent.KEYCODE_N, ctrl = false, alt = false)
        )
        assertEquals("esc", ExtraKeySpec("ESC").testTagSuffix())
        assertEquals("pgdn", ExtraKeySpec("PGDN").testTagSuffix())
    }

    @Test
    fun appIntentKey_signsAndRejectsTamperedIntents() {
        val intent = Intent("ai.agentra.TEST")
        AppIntentKey.sign(context, intent)
        assertTrue(AppIntentKey.verify(context, intent))

        val forged = Intent("ai.agentra.TEST").putExtra("agentra.intent_key", "00".repeat(16))
        assertFalse(AppIntentKey.verify(context, forged))
        assertFalse(AppIntentKey.verify(context, null))
    }

    @Test
    fun crashScrubber_and_breadcrumbs_workCleanly() {
        val raw = """
            Package: ${context.packageName}
            Home: /data/user/0/${context.packageName}/files/home/project
            Token: token=supersecret123456 email=user@example.com ip=203.0.113.42
            Url: https://secret.example.org/callback?t=abcdef12345
            java.lang.IllegalStateException: boom
                at com.jarvisai.assistant.MainActivity.onCreate(MainActivity.kt:42)
        """.trimIndent()
        val scrubbed = CrashReportScrubber.scrub(context, raw)
        assertFalse(scrubbed.contains("supersecret123456"))
        assertFalse(scrubbed.contains("user@example.com"))
        assertFalse(scrubbed.contains("203.0.113.42"))
        assertFalse(scrubbed.contains("secret.example.org"))
        assertTrue(scrubbed.contains("java.lang.IllegalStateException: boom"))

        for (i in 1..20) CrashBreadcrumbs.add("Screen $i")
        val lines = CrashBreadcrumbs.lines()
        assertEquals(15, lines.size)
        assertTrue(lines.first().endsWith("Screen 6"))
        assertTrue(lines.last().endsWith("Screen 20"))
    }

    @Test
    fun troubleshoot_masksTokensAndScrubsShareText() {
        val masked = Troubleshoot.mask("agy --token mysecret987654 http://localhost:41100/#t=abc999def")
        assertFalse(masked.contains("mysecret987654"))
        assertFalse(masked.contains("abc999def"))

        val shared = Troubleshoot.scrubForShare(
            context,
            "api_key=sk-test1234567890123456 from alice@dev.io at 198.51.100.9 or 127.0.0.1"
        )
        assertFalse(shared.contains("alice@dev.io"))
        assertFalse(shared.contains("198.51.100.9"))
        assertTrue(shared.contains("127.0.0.1"))
    }

    @Test
    fun homeActions_prefs_and_documentsProvider_metadata() {
        val act = HomeActionItem(HomeActionId.NEW_CHAT, agent = AgentKind.CLAUDE)
        val round = HomeActionItem.parse(act.storageKey())
        assertNotNull(round)
        assertEquals(AgentKind.CLAUDE, round?.agent)

        HomePrefs.saveQuickActions(context, listOf(HomeActionItem(HomeActionId.TERMINAL), act))
        assertEquals(2, HomePrefs.quickActions(context).size)
        HomePrefs.setChatsLimit(context, 8)
        assertEquals(8, HomePrefs.chatsLimit(context))

        val signed = HomeLaunchers.openChatIntent(context, 42L, "cid_42")
        assertTrue(AppIntentKey.verify(context, signed))

        AuthPreferences.getInstance(context).saveTerminalExtraKeys(TerminalExtraKeys.encodeRows(TerminalExtraKeys.DEFAULT_ROWS))
        assertNotNull(AuthPreferences.getInstance(context).getTerminalExtraKeysSync())

        AgentraDocumentsProvider.setHiddenShown(context, true)
        assertTrue(AgentraDocumentsProvider.isHiddenShown(context))
        assertEquals("/root", AgentraDocumentsProvider.chrootHome("root"))
        assertEquals("/home/ubuntu", AgentraDocumentsProvider.chrootHome("ubuntu"))
        assertEquals("/my/proj", ProjectCheckpoints.pathOf("file:///my/proj/"))
        assertFalse(CheckpointSettings().isOn)
    }
}
