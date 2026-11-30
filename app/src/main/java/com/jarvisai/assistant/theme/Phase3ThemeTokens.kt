package com.jarvisai.assistant.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.example.ui.theme.JarvisHudTheme
import com.jarvisai.assistant.data.preferences.AuthPreferences
import com.jarvisai.assistant.ui.settings.AgySettingsColors

val ClaudeTerracotta: Color get() = AgySettingsColors.Terracotta
val QuotaGreen: Color get() = AgySettingsColors.QuotaGreen
val QuotaRed: Color get() = AgySettingsColors.Danger

/**
 * Shared color tokens bridging AntiGem Phase 3 UI surfaces with Agentra's palette.
 */
object AppColors {
    val primary: Color get() = AgySettingsColors.GeminiBlue
    val secondary: Color get() = AgySettingsColors.AccentTeal
    val tertiary: Color get() = AgySettingsColors.GeminiPurple
    val background: Color get() = AgySettingsColors.BgCanvas
    val surface: Color get() = AgySettingsColors.CardBg
    val onBackground: Color get() = AgySettingsColors.TextPrimary
    val card: Color get() = AgySettingsColors.CardBg
    val textSecondary: Color get() = AgySettingsColors.TextSecondary
    val userBubble: Color get() = AgySettingsColors.CardBgElevated
    val thinkingBg: Color get() = AgySettingsColors.CardBgElevated
    val codeBg: Color get() = Color(0xFF0D1117)
    val codeText: Color get() = Color(0xFFE6EDF3)
    val success: Color get() = AgySettingsColors.QuotaGreen
    val warning: Color get() = AgySettingsColors.Warning
    val danger: Color get() = AgySettingsColors.Danger
    val info: Color get() = AgySettingsColors.Info
    val accentAlt: Color get() = AgySettingsColors.Terracotta
    val syntaxKeyword: Color get() = Color(0xFFC792EA)
    val syntaxType: Color get() = Color(0xFFFFCB6B)
    val syntaxString: Color get() = Color(0xFFC3E88D)
    val syntaxNumber: Color get() = Color(0xFFF78C6C)
    val syntaxComment: Color get() = Color(0xFF6B7388)
    val syntaxFunction: Color get() = Color(0xFF82AAFF)
    val syntaxAnnotation: Color get() = Color(0xFFFFCB6B)
    val syntaxPunctuation: Color get() = Color(0xFF89DDFF)
    val syntaxControl: Color get() = Color(0xFFC792EA)
    val syntaxTag: Color get() = Color(0xFFF07178)
    val syntaxAttribute: Color get() = Color(0xFFC792EA)
    val border: Color get() = AgySettingsColors.CardBorder
    val fill: Color get() = AgySettingsColors.CardBgElevated
    val successContainer: Color get() = AgySettingsColors.QuotaGreen.copy(alpha = 0.14f)
    val warningContainer: Color get() = AgySettingsColors.Warning.copy(alpha = 0.14f)
    val dangerContainer: Color get() = AgySettingsColors.Danger.copy(alpha = 0.14f)
    val infoContainer: Color get() = AgySettingsColors.Info.copy(alpha = 0.14f)
    val accentIndigo: Color get() = AgySettingsColors.AccentIndigo
    val accentTeal: Color get() = AgySettingsColors.AccentTeal
    val accentPink: Color get() = AgySettingsColors.AccentPink
    val editorBg: Color get() = Color(0xFF0D0E13)
    val editorPanel: Color get() = Color(0xFF161925)
    val editorText: Color get() = Color(0xFFE6EDF3)
    val editorMuted: Color get() = Color(0xFF565E73)
    val editorBorder: Color get() = Color(0xFF232738)
    val editorSelection: Color get() = Color(0xFF283A5E)
    val editorLine: Color get() = Color(0xFF1E2231)
    val editorAddedBg: Color get() = Color(0xFF132E1F)
    val editorAddedText: Color get() = Color(0xFF4ADE80)
    val editorRemovedBg: Color get() = Color(0xFF34161A)
    val editorRemovedText: Color get() = Color(0xFFF87171)
    val editorInfoBg: Color get() = Color(0xFF172554)
    val editorInfoText: Color get() = Color(0xFF93C5FD)
    val terminalBg: Color get() = Color(0xFF0D1117)
    val terminalFg: Color get() = Color(0xFFE6EDF3)
    val terminalCursor: Color get() = Color(0xFFD97757)
    val inverseSurface: Color get() = Color(0xFFECEEF2)
    val inverseOnSurface: Color get() = Color(0xFF15171C)
}

@Composable
fun GeminiTheme(content: @Composable () -> Unit) {
    JarvisHudTheme(content = content)
}

val LocalIsDarkTheme = staticCompositionLocalOf { true }

@Composable
fun isSystemInDarkThemeRobust(): Boolean = androidx.compose.foundation.isSystemInDarkTheme()

@Composable
fun GeminiTheme(
    darkTheme: Boolean,
    content: @Composable () -> Unit
) {
    ThemeManager.setEffectiveDark(darkTheme)
    androidx.compose.runtime.CompositionLocalProvider(LocalIsDarkTheme provides darkTheme) {
        JarvisHudTheme(content = content)
    }
}

/**
 * Scales the app's own chrome and text sizes independently of Android system display scaling.
 */
object AppFontScale {
    const val MIN = 0.75f
    const val MAX = 1.30f

    private const val PREFS = "jarvis_antigravity_auth_prefs"
    const val KEY = "app_font_scale"

    fun read(context: Context): Float =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getFloat(KEY, 1f).coerceIn(MIN, MAX)

    fun save(context: Context, scale: Float) {
        val clamped = scale.coerceIn(MIN, MAX)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putFloat(KEY, clamped).apply()
        runCatching { AuthPreferences.getInstance(context).saveAppFontScale(clamped) }
    }

    fun applyTo(activity: Activity, base: Context): Float {
        val scale = read(base)
        if (scale == 1f) return 1f
        return try {
            activity.applyOverrideConfiguration(Configuration().apply {
                fontScale = base.resources.configuration.fontScale * scale
            })
            scale
        } catch (_: IllegalStateException) {
            1f
        }
    }

    private var reopenSettingsIn: String? = null

    fun restart(context: Context) {
        val activity = activityOf(context) ?: return
        reopenSettingsIn = activity.javaClass.name
        activity.recreate()
    }

    fun consumeReopenSettings(context: Context): Boolean {
        val activity = activityOf(context) ?: return false
        if (reopenSettingsIn != activity.javaClass.name) return false
        reopenSettingsIn = null
        return true
    }

    private fun activityOf(context: Context): Activity? {
        var c: Context? = context
        while (c is ContextWrapper) {
            if (c is Activity) return c
            c = c.baseContext
        }
        return null
    }
}

val LocalAppFontScale = staticCompositionLocalOf { 1f }

@androidx.compose.runtime.Composable
fun isAppInDarkTheme(): Boolean = LocalIsDarkTheme.current

val ClaudeTerracottaDark: Color get() = AppColors.secondary
val ClaudeCream: Color get() = AppColors.background
val ClaudeWarmSurface: Color get() = AppColors.background
val ClaudeUserBubbleLight: Color get() = AppColors.userBubble
val ClaudeThinkingLight: Color get() = AppColors.thinkingBg
val ClaudeDarkBg: Color get() = AppColors.background
val ClaudeDarkSurface: Color get() = AppColors.card
val ClaudeUserBubbleDark: Color get() = AppColors.userBubble
val ClaudeThinkingDark: Color get() = AppColors.thinkingBg
val CodeBlockBgDark: Color get() = AppColors.codeBg
val TextPrimaryLight: Color get() = AppColors.onBackground
val TextSecondaryLight: Color get() = AppColors.textSecondary
val TextPrimaryDark: Color get() = AppColors.onBackground
val TextSecondaryDark: Color get() = AppColors.textSecondary
val QuotaAmber: Color get() = AppColors.warning
val GeminiBlue: Color get() = AppColors.info
val GeminiPurple: Color get() = AppColors.accentAlt
