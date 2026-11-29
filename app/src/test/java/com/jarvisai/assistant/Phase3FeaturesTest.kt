package com.jarvisai.assistant

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jarvisai.assistant.data.egm.EgmManager
import com.jarvisai.assistant.data.netcap.NetStore
import com.jarvisai.assistant.data.preferences.AuthPreferences
import com.jarvisai.assistant.data.privatespace.PasswordTools
import com.jarvisai.assistant.data.privatespace.SpaceCrypto
import com.jarvisai.assistant.data.privatespace.Totp
import com.jarvisai.assistant.data.remote.PromptExpansion
import com.jarvisai.assistant.data.updater.BetaUpdates
import com.jarvisai.assistant.i18n.I18n
import com.jarvisai.assistant.i18n.LanguageManager
import com.jarvisai.assistant.i18n.LanguageMcp
import com.jarvisai.assistant.i18n.ProtectedTexts
import com.jarvisai.assistant.theme.AppFontScale
import org.junit.Assert.assertArrayEquals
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
import javax.crypto.AEADBadTagException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase3FeaturesTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun spaceCrypto_sealOpenAndTamperRejection() {
        val key = SpaceCrypto.randomBytes(SpaceCrypto.KEY_BYTES)
        val plain = "agentra-secret-vault-payload".toByteArray(Charsets.UTF_8)
        val box = SpaceCrypto.seal(key, plain, "item:1")
        val decoded = SpaceCrypto.open(key, box, "item:1")
        assertArrayEquals(plain, decoded)

        var wrongAadFailed = false
        try {
            SpaceCrypto.open(key, box, "item:2")
        } catch (_: AEADBadTagException) {
            wrongAadFailed = true
        }
        assertTrue(wrongAadFailed)

        val kdf = SpaceCrypto.KdfParams(
            salt = SpaceCrypto.randomBytes(16),
            memoryKiB = 8 * 1024,
            iterations = 1,
            parallelism = 1
        )
        val restoredKdf = SpaceCrypto.KdfParams.fromJson(kdf.toJson())
        val pwKey1 = SpaceCrypto.passwordKey("master-pass".toCharArray(), kdf)
        val pwKey2 = SpaceCrypto.passwordKey("master-pass".toCharArray(), restoredKdf)
        assertEquals(SpaceCrypto.KEY_BYTES, pwKey1.size)
        assertArrayEquals(pwKey1, pwKey2)

        val recovery = SpaceCrypto.newRecoveryKey()
        val normalized = SpaceCrypto.normalizeRecoveryKey(recovery.lowercase().replace('-', ' '))
        assertNotNull(normalized)
        assertEquals(32, normalized!!.length)
        assertEquals(SpaceCrypto.KEY_BYTES, SpaceCrypto.recoveryKeyBytes(normalized, kdf.salt).size)
        assertNull(SpaceCrypto.normalizeRecoveryKey("too-short"))
    }

    @Test
    fun totpAndPasswordTools_generateValidOutputs() {
        val code = Totp.code("JBSWY3DPEHPK3PXP", nowMillis = 59_000L)
        assertNotNull(code)
        assertEquals(6, code!!.code.length)
        assertEquals(30, code.period)
        assertEquals(1, code.secondsLeft)

        val sha256Code = Totp.code(
            "otpauth://totp/Agentra:user?secret=JBSWY3DPEHPK3PXP&digits=8&period=60&algorithm=SHA256",
            nowMillis = 0L
        )
        assertNotNull(sha256Code)
        assertEquals(8, sha256Code!!.code.length)
        assertEquals(60, sha256Code.period)

        val generated = PasswordTools.generate(
            PasswordTools.GeneratorOptions(
                length = 24,
                upper = true,
                lower = true,
                digits = true,
                symbols = false,
                avoidSimilar = true
            )
        )
        assertEquals(24, generated.length)
        assertFalse(generated.any { it in "il1Lo0O" })
    }

    @Test
    fun i18nAndLanguageMcp_englishFormattingProtectedTextsAndTools() {
        I18n.table = null
        try {
            assertEquals("Hello", I18n.s(0, "Hello"))
            assertEquals("Hi Ada", I18n.f(0, "Hi {name}", "name", "Ada"))
            assertEquals("1 file", I18n.p(0, 1, "{count} file", "{count} files"))
            assertEquals("2 files", I18n.p(0, 2, "{count} file", "{count} files"))

            I18n.table = arrayOf<Any?>("Hola", "Hola {name}")
            assertEquals("Hola", I18n.s(0, "Hello"))
            assertEquals("Hola Ada", I18n.f(1, "Hi {name}", "name", "Ada"))
        } finally {
            I18n.table = null
        }

        assertTrue(ProtectedTexts.KEYS.contains("agents.agentApproval.deny"))
        assertTrue(ProtectedTexts.KEYS.contains("agents.agentApproval.always"))
        assertEquals("en", LanguageManager.ENGLISH)
        assertEquals("en", LanguageManager.currentId)
        assertFalse(LanguageManager.isRtl)

        val tools = LanguageMcp.tools()
        val names = (0 until tools.length()).map { tools.getJSONObject(it).getString("name") }.toSet()
        assertTrue(names.contains("language_list"))
        assertTrue(names.contains("language_apply"))
        assertTrue(names.contains("language_create"))
        assertTrue(names.contains("language_update"))
        assertTrue(names.contains("language_catalog"))
    }

    @Test
    fun egmAndPromptExpansion_presetsAvailabilityAndBlockCollapse() {
        EgmManager.init(context)
        assertEquals(2, EgmManager.Preset.QUICK.reviewers.size)
        assertEquals(3, EgmManager.Preset.STANDARD.reviewers.size)
        assertEquals(8, EgmManager.Preset.FULL.reviewers.size)

        val stateWithoutLite = EgmManager.State(version = "0.1.0", hasLite = false)
        assertTrue(EgmManager.available(EgmManager.Command.FULL, stateWithoutLite))
        assertFalse(EgmManager.available(EgmManager.Command.LITE, stateWithoutLite))
        assertTrue(EgmManager.available(EgmManager.Command.REVIEW, stateWithoutLite))

        val withLite = stateWithoutLite.copy(hasLite = true)
        assertTrue(EgmManager.available(EgmManager.Command.LITE, withLite))

        val hiddenAndPrompt = PromptExpansion.hidden("internal-instructions") + "hello user"
        assertEquals("hello user", PromptExpansion.collapse(hiddenAndPrompt))

        val labeled = PromptExpansion.labeled("/egm build auth", "long instructions")
        assertEquals("/egm build auth", PromptExpansion.collapse(labeled))

        assertEquals("Build app", PromptExpansion.cleanTitle("Build app\n<attached-files>foo.kt</attached-files>"))
    }

    @Test
    fun appFontScaleBetaUpdatesSwitcherOverviewAndNetStore_persistDefaultsAndBounds() {
        AppFontScale.save(context, 2.0f)
        assertEquals(AppFontScale.MAX, AppFontScale.read(context), 0.001f)
        AppFontScale.save(context, 0.2f)
        assertEquals(AppFontScale.MIN, AppFontScale.read(context), 0.001f)
        AppFontScale.save(context, 1.0f)
        assertEquals(1.0f, AppFontScale.read(context), 0.001f)

        BetaUpdates.setEnabled(context, true)
        assertTrue(BetaUpdates.isEnabled(context))
        BetaUpdates.setEnabled(context, false)

        val prefs = AuthPreferences.getInstance(context)
        assertFalse(prefs.isGemmyEnabled.value)
        assertTrue(prefs.hasSeenGemmyIntro.value)

        assertEquals("SWITCHER", prefs.getPageOverviewModeSync())
        prefs.savePageOverviewMode("OWN_PILL")
        assertEquals("OWN_PILL", prefs.getPageOverviewModeSync())
        prefs.savePageOverviewMode("SWITCHER")

        assertEquals("LARGE", prefs.getPageOverviewLayoutSync())
        prefs.savePageOverviewLayout("COMPACT")
        assertEquals("COMPACT", prefs.getPageOverviewLayoutSync())
        prefs.savePageOverviewLayout("LARGE")

        assertEquals(0, NetStore.total.value)
        assertTrue(NetStore.rows.value.isEmpty())
        assertEquals("", NetStore.filter.value)
        assertEquals("newest", NetStore.sort.value)
    }
}
