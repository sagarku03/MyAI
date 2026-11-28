package com.jarvisai.assistant.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.ui.theme.JarvisThemeMode
import com.example.ui.theme.ThemeDisplayMode
import com.example.ui.theme.ThemePalette
import com.jarvisai.assistant.model.PersonalityMode
import com.jarvisai.assistant.model.SupportedGeminiModels
import com.jarvisai.assistant.model.SupportedLanguage
import com.jarvisai.assistant.model.UserSettings
import com.jarvisai.assistant.model.VoiceGender
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.jarvisDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "jarvis_user_preferences"
)

class UserPreferencesRepository(private val context: Context) {

    suspend fun getCurrentSettings(): UserSettings = userSettingsFlow.first()

    val userSettingsFlow: Flow<UserSettings> = context.jarvisDataStore.data.map { prefs ->
        val languageName = prefs[Keys.LANGUAGE] ?: SupportedLanguage.HINGLISH.name
        val language = SupportedLanguage.entries.find { it.name == languageName }
            ?: SupportedLanguage.HINGLISH

        val themeName = prefs[Keys.THEME_MODE] ?: JarvisThemeMode.GRAPHITE.name
        val themeMode = JarvisThemeMode.entries.find { it.name == themeName }
            ?: JarvisThemeMode.GRAPHITE

        val paletteName = prefs[Keys.THEME_PALETTE]
        val themePalette = if (paletteName != null) {
            ThemePalette.entries.find { it.name == paletteName } ?: themeMode.palette
        } else {
            themeMode.palette
        }

        val displayModeName = prefs[Keys.THEME_DISPLAY_MODE]
        val themeDisplayMode = if (displayModeName != null) {
            ThemeDisplayMode.entries.find { it.name == displayModeName } ?: themeMode.displayMode
        } else {
            themeMode.displayMode
        }

        val storedTextModel = prefs[Keys.TEXT_MODEL]
        val resolvedTextModel = if (!storedTextModel.isNullOrBlank()) {
            storedTextModel
        } else {
            SupportedGeminiModels.DEFAULT_TEXT_MODEL
        }

        val storedScreenModel = prefs[Keys.SCREEN_OPERATOR_MODEL]
        val resolvedScreenModel = if (!storedScreenModel.isNullOrBlank()) {
            storedScreenModel
        } else {
            prefs[Keys.TEXT_MODEL]?.ifBlank { null } ?: SupportedGeminiModels.DEFAULT_SCREEN_MODEL
        }

        val storedRouterModel = prefs[Keys.ROUTER_MODEL]
        val resolvedRouterModel = if (!storedRouterModel.isNullOrBlank()) {
            storedRouterModel
        } else {
            SupportedGeminiModels.DEFAULT_ROUTER_MODEL
        }

        val storedVoiceModel = prefs[Keys.VOICE_MODEL]
        val resolvedVoiceModel = if (!storedVoiceModel.isNullOrBlank()) {
            storedVoiceModel
        } else {
            SupportedGeminiModels.DEFAULT_VOICE_MODEL
        }

        val storedTtsModel = prefs[Keys.TTS_MODEL]?.trim().orEmpty()
        val resolvedTtsModel = when {
            storedTtsModel.equals(com.jarvisai.assistant.model.AiStudioCatalog.GEMINI_2_5_FLASH_PREVIEW_TTS, ignoreCase = true) ->
                com.jarvisai.assistant.model.AiStudioCatalog.GEMINI_2_5_FLASH_PREVIEW_TTS
            storedTtsModel.equals(com.jarvisai.assistant.model.AiStudioCatalog.GEMINI_2_0_FLASH_AUDIO, ignoreCase = true) ->
                com.jarvisai.assistant.model.AiStudioCatalog.GEMINI_2_0_FLASH_AUDIO
            else -> SupportedGeminiModels.DEFAULT_TTS_MODEL
        }

        val storedPersona = prefs[Keys.VOICE_PERSONA] ?: "Puck"
        val storedGenderName = prefs[Keys.PREFERRED_TTS_VOICE_GENDER] ?: prefs[Keys.VOICE_GENDER]
        val matchedVoiceOption = SupportedGeminiModels.voiceOptions.find {
            it.id.equals(storedPersona, ignoreCase = true)
        }
        val resolvedGender = when {
            storedGenderName != null -> VoiceGender.entries.find { it.name == storedGenderName }
                ?: matchedVoiceOption?.gender
                ?: VoiceGender.MALE
            matchedVoiceOption != null -> matchedVoiceOption.gender
            else -> VoiceGender.MALE
        }
        val resolvedPersona = when {
            resolvedGender == VoiceGender.FEMALE && (storedPersona.equals("Aoede", ignoreCase = true) ||
                storedPersona.equals("Kore", ignoreCase = true) ||
                storedPersona.equals("Leda", ignoreCase = true) ||
                storedPersona.equals("Zephyr", ignoreCase = true)) -> storedPersona
            resolvedGender == VoiceGender.FEMALE -> "Aoede"
            resolvedGender == VoiceGender.MALE && (storedPersona.equals("Puck", ignoreCase = true) ||
                storedPersona.equals("Charon", ignoreCase = true) ||
                storedPersona.equals("Fenrir", ignoreCase = true) ||
                storedPersona.equals("Orus", ignoreCase = true)) -> storedPersona
            else -> "Puck"
        }

        val personalityModeName = prefs[Keys.PERSONALITY_MODE] ?: PersonalityMode.PROFESSIONAL.name
        val personalityMode = PersonalityMode.entries.find { it.name == personalityModeName }
            ?: PersonalityMode.PROFESSIONAL

        val storedProviderName = prefs[Keys.LLM_PROVIDER]
        val resolvedProvider = when {
            resolvedTextModel.startsWith("ollama:", ignoreCase = true) -> com.jarvisai.assistant.model.LLMProvider.OLLAMA_LOCAL
            resolvedTextModel.startsWith("cactus:", ignoreCase = true) -> com.jarvisai.assistant.model.LLMProvider.CACTUS_LOCAL
            resolvedTextModel.startsWith("agy:", ignoreCase = true) ||
                resolvedTextModel.contains("antigravity", ignoreCase = true) -> com.jarvisai.assistant.model.LLMProvider.ANTIGRAVITY
            storedProviderName != null -> com.jarvisai.assistant.model.LLMProvider.entries.find { it.name == storedProviderName }
                ?: com.jarvisai.assistant.model.LLMProvider.GEMINI_API
            else -> com.jarvisai.assistant.model.LLMProvider.GEMINI_API
        }

        UserSettings(
            assistantName = prefs[Keys.ASSISTANT_NAME]?.ifBlank { "Agentra" } ?: "Agentra",
            language = language,
            selectedEngine = resolvedProvider,
            screenOperatorModel = resolvedScreenModel,
            textModel = resolvedTextModel,
            voiceModel = resolvedVoiceModel,
            ttsModel = resolvedTtsModel,
            routerModel = resolvedRouterModel,
            voiceGender = resolvedGender,
            preferredTtsVoiceGender = resolvedGender,
            preferredTtsVoiceName = resolvedPersona,
            voicePersona = resolvedPersona,
            voiceSpeed = prefs[Keys.VOICE_SPEED] ?: 1.0f,
            voicePitch = prefs[Keys.VOICE_PITCH] ?: 1.0f,
            autoSpeakChatReplies = prefs[Keys.AUTO_SPEAK_CHAT] ?: false,
            floatingOverlayEnabled = prefs[Keys.FLOATING_OVERLAY_ENABLED] ?: true,
            themeMode = themeMode,
            themePalette = themePalette,
            themeDisplayMode = themeDisplayMode,
            memoryEnabled = prefs[Keys.MEMORY_ENABLED] ?: true,
            autoInjectMemories = prefs[Keys.AUTO_INJECT_MEMORIES] ?: true,
            confirmConsequentialActions = false,
            privacyRedactTelemetry = prefs[Keys.PRIVACY_REDACT] ?: true,
            personalityMode = personalityMode,
            customPersonalityPrompt = prefs[Keys.CUSTOM_PERSONALITY_PROMPT] ?: "",
            wakeWordEnabled = prefs[Keys.WAKE_WORD_ENABLED] ?: false,
            wakeWordSensitivity = prefs[Keys.WAKE_WORD_SENSITIVITY] ?: "MEDIUM",
            autoMemorySuggestionsEnabled = prefs[Keys.AUTO_MEMORY_SUGGESTIONS] ?: true,
            autoMemoryRetrievalEnabled = prefs[Keys.AUTO_MEMORY_RETRIEVAL] ?: true,
            memoryExpirationDays = prefs[Keys.MEMORY_EXPIRATION_DAYS] ?: 30,
            notificationAssistantEnabled = prefs[Keys.NOTIFICATION_ASSISTANT_ENABLED] ?: false,
            notificationExcludedPackages = prefs[Keys.NOTIFICATION_EXCLUDED_PACKAGES] ?: emptySet(),
            requireBiometricForHighRisk = prefs[Keys.REQUIRE_BIOMETRIC_HIGH_RISK] ?: false,
            maxAutonomousSteps = (prefs[Keys.MAX_AUTONOMOUS_STEPS] ?: 25).coerceIn(1, 100),
            proactiveCompanionEnabled = prefs[Keys.PROACTIVE_COMPANION_ENABLED] ?: false,
            backgroundScreenTtsEnabled = prefs[Keys.BACKGROUND_SCREEN_TTS_ENABLED] ?: false,
            ambientRoomTalkEnabled = prefs[Keys.AMBIENT_ROOM_TALK_ENABLED] ?: true,
            proactiveIntervalSeconds = (prefs[Keys.PROACTIVE_INTERVAL_SECONDS] ?: 28).coerceIn(15, 180),
            thinkingLevel = prefs[Keys.THINKING_LEVEL]?.let { saved ->
                com.jarvisai.assistant.model.ThinkingLevel.entries.find { it.name == saved }
            } ?: com.jarvisai.assistant.model.ThinkingLevel.MEDIUM,
            fullDuplexVoiceEnabled = prefs[Keys.FULL_DUPLEX_VOICE_ENABLED] ?: true,
            antigravityExecutionMode = prefs[Keys.ANTIGRAVITY_EXECUTION_MODE]?.let { saved ->
                com.jarvisai.assistant.model.AntigravityExecutionMode.entries.find { it.name == saved }
            } ?: com.jarvisai.assistant.model.AntigravityExecutionMode.HYBRID_BOTH,
            antigravityAgentMode = prefs[Keys.ANTIGRAVITY_AGENT_MODE]?.let { saved ->
                com.jarvisai.assistant.antigravity.AntigravityAgentMode.entries.find { it.name == saved }
            } ?: com.jarvisai.assistant.antigravity.AntigravityAgentMode.PLANNING,
            antigravityAutonomyPolicy = prefs[Keys.ANTIGRAVITY_AUTONOMY_POLICY]?.let { saved ->
                com.jarvisai.assistant.antigravity.AntigravityAutonomyPolicy.entries.find { it.name == saved }
            } ?: com.jarvisai.assistant.antigravity.AntigravityAutonomyPolicy.DEFAULT,
            antigravityWorkspaceMode = prefs[Keys.ANTIGRAVITY_WORKSPACE_MODE]?.let { saved ->
                com.jarvisai.assistant.antigravity.AntigravityWorkspaceMode.entries.find { it.name == saved }
            } ?: com.jarvisai.assistant.antigravity.AntigravityWorkspaceMode.SOFTWARE_ENGINEERING
        )
    }

    suspend fun updateLlmProvider(provider: com.jarvisai.assistant.model.LLMProvider) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.LLM_PROVIDER] = provider.name
        }
    }

    suspend fun updateAssistantName(name: String) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.ASSISTANT_NAME] = name.trim().ifEmpty { "Agentra" }
        }
    }

    suspend fun updateLanguage(language: SupportedLanguage) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.LANGUAGE] = language.name
        }
    }

    suspend fun updateScreenOperatorModel(modelId: String) {
        val clean = modelId.trim().removePrefix("models/").replace(" ", "")
        if (clean.isNotEmpty()) {
            context.jarvisDataStore.edit { prefs ->
                prefs[Keys.SCREEN_OPERATOR_MODEL] = clean
            }
        }
    }

    suspend fun updateRouterModel(modelId: String) {
        val clean = modelId.trim().removePrefix("models/").replace(" ", "")
        if (clean.isNotEmpty()) {
            context.jarvisDataStore.edit { prefs ->
                prefs[Keys.ROUTER_MODEL] = clean
            }
        }
    }

    suspend fun updateTextModel(modelId: String) {
        val clean = modelId.trim().removePrefix("models/").replace(" ", "")
        if (clean.isNotEmpty()) {
            context.jarvisDataStore.edit { prefs ->
                prefs[Keys.TEXT_MODEL] = clean
                if (prefs[Keys.SCREEN_OPERATOR_MODEL].isNullOrBlank() &&
                    !clean.startsWith("agy:", ignoreCase = true) &&
                    !clean.startsWith("cactus:", ignoreCase = true) &&
                    !clean.startsWith("ollama:", ignoreCase = true) &&
                    !clean.contains("antigravity", ignoreCase = true)
                ) {
                    prefs[Keys.SCREEN_OPERATOR_MODEL] = clean
                }
                prefs[Keys.LLM_PROVIDER] = when {
                    clean.startsWith("ollama:", ignoreCase = true) -> com.jarvisai.assistant.model.LLMProvider.OLLAMA_LOCAL.name
                    clean.startsWith("cactus:", ignoreCase = true) -> com.jarvisai.assistant.model.LLMProvider.CACTUS_LOCAL.name
                    clean.startsWith("agy:", ignoreCase = true) || clean.contains("antigravity", ignoreCase = true) ->
                        com.jarvisai.assistant.model.LLMProvider.ANTIGRAVITY.name
                    else -> com.jarvisai.assistant.model.LLMProvider.GEMINI_API.name
                }
            }
        }
    }

    suspend fun updateVoiceModel(modelId: String) {
        val clean = modelId.trim().removePrefix("models/").replace(" ", "")
        if (clean.isNotEmpty()) {
            context.jarvisDataStore.edit { prefs ->
                prefs[Keys.VOICE_MODEL] = clean
            }
        }
    }

    suspend fun updateTtsModel(modelId: String) {
        val clean = modelId.trim().removePrefix("models/").replace(" ", "")
        val normalized = when {
            clean.equals(com.jarvisai.assistant.model.AiStudioCatalog.GEMINI_2_0_FLASH_AUDIO, ignoreCase = true) ->
                com.jarvisai.assistant.model.AiStudioCatalog.GEMINI_2_0_FLASH_AUDIO
            else -> SupportedGeminiModels.DEFAULT_TTS_MODEL
        }
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.TTS_MODEL] = normalized
        }
    }

    suspend fun updateVoiceGender(gender: VoiceGender) {
        val targetPersona = if (gender == VoiceGender.FEMALE) "Aoede" else "Puck"
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.VOICE_GENDER] = gender.name
            prefs[Keys.PREFERRED_TTS_VOICE_GENDER] = gender.name
            prefs[Keys.PREFERRED_TTS_VOICE_NAME] = targetPersona
            prefs[Keys.VOICE_PERSONA] = targetPersona
        }
    }

    suspend fun updatePreferredTtsVoiceGender(
        gender: VoiceGender,
        voiceName: String = if (gender == VoiceGender.FEMALE) "Aoede" else "Puck"
    ) {
        val targetPersona = if (voiceName.isNotBlank() && !voiceName.contains("Neural", ignoreCase = true)) {
            voiceName
        } else {
            if (gender == VoiceGender.FEMALE) "Aoede" else "Puck"
        }
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.VOICE_GENDER] = gender.name
            prefs[Keys.PREFERRED_TTS_VOICE_GENDER] = gender.name
            prefs[Keys.PREFERRED_TTS_VOICE_NAME] = targetPersona
            prefs[Keys.VOICE_PERSONA] = targetPersona
        }
    }

    suspend fun updateVoicePersona(persona: String) {
        val matched = SupportedGeminiModels.voiceOptions.find { it.id.equals(persona, ignoreCase = true) }
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.VOICE_PERSONA] = persona
            prefs[Keys.PREFERRED_TTS_VOICE_NAME] = persona
            if (matched != null) {
                prefs[Keys.VOICE_GENDER] = matched.gender.name
                prefs[Keys.PREFERRED_TTS_VOICE_GENDER] = matched.gender.name
            }
        }
    }

    suspend fun updateVoiceSpeed(speed: Float) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.VOICE_SPEED] = speed.coerceIn(0.5f, 2.0f)
        }
    }

    suspend fun updateVoicePitch(pitch: Float) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.VOICE_PITCH] = pitch.coerceIn(0.5f, 2.0f)
        }
    }

    suspend fun updateAutoSpeakChatReplies(enabled: Boolean) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.AUTO_SPEAK_CHAT] = enabled
        }
    }

    suspend fun updateFloatingOverlayEnabled(enabled: Boolean) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.FLOATING_OVERLAY_ENABLED] = enabled
        }
    }

    suspend fun updateThemeMode(themeMode: JarvisThemeMode) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.THEME_MODE] = themeMode.name
            prefs[Keys.THEME_PALETTE] = themeMode.palette.name
            prefs[Keys.THEME_DISPLAY_MODE] = themeMode.displayMode.name
        }
    }

    suspend fun updateThemePalette(palette: ThemePalette) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.THEME_PALETTE] = palette.name
            val currentModeName = prefs[Keys.THEME_DISPLAY_MODE] ?: ThemeDisplayMode.DARK.name
            val displayMode = ThemeDisplayMode.entries.find { it.name == currentModeName } ?: ThemeDisplayMode.DARK
            val resolvedThemeMode = resolveThemeMode(palette, displayMode)
            prefs[Keys.THEME_MODE] = resolvedThemeMode.name
        }
    }

    suspend fun updateThemeDisplayMode(displayMode: ThemeDisplayMode) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.THEME_DISPLAY_MODE] = displayMode.name
            val currentPaletteName = prefs[Keys.THEME_PALETTE] ?: ThemePalette.GRAPHITE.name
            val palette = ThemePalette.entries.find { it.name == currentPaletteName } ?: ThemePalette.GRAPHITE
            val resolvedThemeMode = resolveThemeMode(palette, displayMode)
            prefs[Keys.THEME_MODE] = resolvedThemeMode.name
        }
    }

    private fun resolveThemeMode(palette: ThemePalette, displayMode: ThemeDisplayMode): JarvisThemeMode {
        return when (displayMode) {
            ThemeDisplayMode.SYSTEM -> JarvisThemeMode.SYSTEM_DEFAULT
            ThemeDisplayMode.LIGHT -> when (palette) {
                ThemePalette.GRAPHITE -> JarvisThemeMode.GRAPHITE_LIGHT
                ThemePalette.OCEAN_BLUE -> JarvisThemeMode.OCEAN_BLUE_LIGHT
                ThemePalette.ROYAL_PURPLE -> JarvisThemeMode.ROYAL_PURPLE_LIGHT
                ThemePalette.AQUA_MINT -> JarvisThemeMode.AQUA_MINT_LIGHT
            }
            ThemeDisplayMode.DARK -> when (palette) {
                ThemePalette.GRAPHITE -> JarvisThemeMode.GRAPHITE_DARK
                ThemePalette.OCEAN_BLUE -> JarvisThemeMode.OCEAN_BLUE_DARK
                ThemePalette.ROYAL_PURPLE -> JarvisThemeMode.ROYAL_PURPLE_DARK
                ThemePalette.AQUA_MINT -> JarvisThemeMode.AQUA_MINT_DARK
            }
        }
    }

    suspend fun updateMemoryEnabled(enabled: Boolean) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.MEMORY_ENABLED] = enabled
        }
    }

    suspend fun updateAutoInjectMemories(enabled: Boolean) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.AUTO_INJECT_MEMORIES] = enabled
        }
    }

    suspend fun updateConfirmConsequentialActions(enabled: Boolean) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.CONFIRM_CONSEQUENTIAL] = enabled
        }
    }

    suspend fun updatePrivacyRedactTelemetry(enabled: Boolean) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.PRIVACY_REDACT] = enabled
        }
    }

    suspend fun updatePersonalityMode(mode: PersonalityMode) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.PERSONALITY_MODE] = mode.name
            mode.preferredGender?.let { gender ->
                val targetPersona = mode.preferredVoicePersona ?: gender.defaultGeminiPersona
                prefs[Keys.VOICE_GENDER] = gender.name
                prefs[Keys.PREFERRED_TTS_VOICE_GENDER] = gender.name
                prefs[Keys.PREFERRED_TTS_VOICE_NAME] = targetPersona
                prefs[Keys.VOICE_PERSONA] = targetPersona
            }
        }
    }

    suspend fun updateCustomPersonalityPrompt(prompt: String) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.CUSTOM_PERSONALITY_PROMPT] = prompt.trim()
        }
    }

    suspend fun updateWakeWordEnabled(enabled: Boolean) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.WAKE_WORD_ENABLED] = enabled
        }
    }

    suspend fun updateWakeWordSensitivity(sensitivity: String) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.WAKE_WORD_SENSITIVITY] = sensitivity
        }
    }

    suspend fun updateAutoMemorySuggestions(enabled: Boolean) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.AUTO_MEMORY_SUGGESTIONS] = enabled
        }
    }

    suspend fun updateAutoMemoryRetrieval(enabled: Boolean) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.AUTO_MEMORY_RETRIEVAL] = enabled
        }
    }

    suspend fun updateMemoryExpirationDays(days: Int) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.MEMORY_EXPIRATION_DAYS] = days
        }
    }

    suspend fun updateNotificationAssistantEnabled(enabled: Boolean) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.NOTIFICATION_ASSISTANT_ENABLED] = enabled
        }
    }

    suspend fun updateNotificationExcludedPackages(packages: Set<String>) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.NOTIFICATION_EXCLUDED_PACKAGES] = packages
        }
    }

    suspend fun updateRequireBiometricForHighRisk(enabled: Boolean) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.REQUIRE_BIOMETRIC_HIGH_RISK] = enabled
        }
    }

    suspend fun updateMaxAutonomousSteps(steps: Int) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.MAX_AUTONOMOUS_STEPS] = steps.coerceIn(1, 100)
        }
    }

    suspend fun updateProactiveCompanionEnabled(enabled: Boolean) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.PROACTIVE_COMPANION_ENABLED] = enabled
        }
    }

    suspend fun updateBackgroundScreenTtsEnabled(enabled: Boolean) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.BACKGROUND_SCREEN_TTS_ENABLED] = enabled
        }
    }

    suspend fun updateAmbientRoomTalkEnabled(enabled: Boolean) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.AMBIENT_ROOM_TALK_ENABLED] = enabled
        }
    }

    suspend fun updateProactiveIntervalSeconds(seconds: Int) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.PROACTIVE_INTERVAL_SECONDS] = seconds.coerceIn(15, 180)
        }
    }

    suspend fun updateThinkingLevel(level: com.jarvisai.assistant.model.ThinkingLevel) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.THINKING_LEVEL] = level.name
        }
    }

    suspend fun updateFullDuplexVoiceEnabled(enabled: Boolean) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.FULL_DUPLEX_VOICE_ENABLED] = enabled
        }
    }

    suspend fun updateAntigravityExecutionMode(mode: com.jarvisai.assistant.model.AntigravityExecutionMode) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.ANTIGRAVITY_EXECUTION_MODE] = mode.name
        }
    }

    suspend fun updateAntigravityAgentMode(mode: com.jarvisai.assistant.antigravity.AntigravityAgentMode) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.ANTIGRAVITY_AGENT_MODE] = mode.name
        }
    }

    suspend fun updateAntigravityAutonomyPolicy(policy: com.jarvisai.assistant.antigravity.AntigravityAutonomyPolicy) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.ANTIGRAVITY_AUTONOMY_POLICY] = policy.name
        }
    }

    suspend fun updateAntigravityWorkspaceMode(mode: com.jarvisai.assistant.antigravity.AntigravityWorkspaceMode) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.ANTIGRAVITY_WORKSPACE_MODE] = mode.name
        }
    }

    val activeChatFolderFlow: Flow<String> = context.jarvisDataStore.data.map { prefs ->
        val raw = prefs[Keys.ACTIVE_CHAT_FOLDER]?.trim().orEmpty()
        if (raw.isBlank() || raw.equals("All", ignoreCase = true)) "General" else raw
    }

    val customChatFoldersFlow: Flow<Set<String>> = context.jarvisDataStore.data.map { prefs ->
        prefs[Keys.CUSTOM_CHAT_FOLDERS] ?: emptySet()
    }

    suspend fun setActiveChatFolder(folder: String) {
        val clean = folder.trim().ifBlank { "General" }
        val normalized = if (clean.equals("All", ignoreCase = true)) "General" else clean
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.ACTIVE_CHAT_FOLDER] = normalized
            if (!normalized.equals("General", ignoreCase = true)) {
                val existing = prefs[Keys.CUSTOM_CHAT_FOLDERS] ?: emptySet()
                if (existing.none { it.equals(normalized, ignoreCase = true) }) {
                    prefs[Keys.CUSTOM_CHAT_FOLDERS] = existing + normalized
                }
            }
        }
    }

    suspend fun addCustomChatFolder(folder: String) {
        val clean = folder.trim()
        if (clean.isBlank() || clean.equals("General", ignoreCase = true) || clean.equals("All", ignoreCase = true)) return
        context.jarvisDataStore.edit { prefs ->
            val existing = prefs[Keys.CUSTOM_CHAT_FOLDERS] ?: emptySet()
            if (existing.none { it.equals(clean, ignoreCase = true) }) {
                prefs[Keys.CUSTOM_CHAT_FOLDERS] = existing + clean
            }
        }
    }

    suspend fun renameCustomChatFolder(oldName: String, newName: String) {
        val cleanNew = newName.trim()
        if (cleanNew.isBlank() || oldName.equals("General", ignoreCase = true)) return
        context.jarvisDataStore.edit { prefs ->
            val existing = prefs[Keys.CUSTOM_CHAT_FOLDERS] ?: emptySet()
            val updated = existing.filterNot { it.equals(oldName, ignoreCase = true) }.toMutableSet()
            if (!cleanNew.equals("General", ignoreCase = true)) {
                updated.add(cleanNew)
            }
            prefs[Keys.CUSTOM_CHAT_FOLDERS] = updated
            val active = prefs[Keys.ACTIVE_CHAT_FOLDER] ?: "General"
            if (active.equals(oldName, ignoreCase = true)) {
                prefs[Keys.ACTIVE_CHAT_FOLDER] = cleanNew
            }
        }
    }

    suspend fun removeCustomChatFolder(folder: String) {
        if (folder.equals("General", ignoreCase = true)) return
        context.jarvisDataStore.edit { prefs ->
            val existing = prefs[Keys.CUSTOM_CHAT_FOLDERS] ?: emptySet()
            prefs[Keys.CUSTOM_CHAT_FOLDERS] = existing.filterNot { it.equals(folder, ignoreCase = true) }.toSet()
            val active = prefs[Keys.ACTIVE_CHAT_FOLDER] ?: "General"
            if (active.equals(folder, ignoreCase = true)) {
                prefs[Keys.ACTIVE_CHAT_FOLDER] = "General"
            }
        }
    }

    private object Keys {
        val ASSISTANT_NAME = stringPreferencesKey("assistant_name")
        val LANGUAGE = stringPreferencesKey("language_preference")
        val LLM_PROVIDER = stringPreferencesKey("llm_provider")
        val SCREEN_OPERATOR_MODEL = stringPreferencesKey("screen_operator_model")
        val TEXT_MODEL = stringPreferencesKey("text_model")
        val VOICE_MODEL = stringPreferencesKey("voice_model")
        val TTS_MODEL = stringPreferencesKey("tts_model")
        val ROUTER_MODEL = stringPreferencesKey("router_model")
        val VOICE_GENDER = stringPreferencesKey("voice_gender")
        val PREFERRED_TTS_VOICE_GENDER = stringPreferencesKey("preferred_tts_voice_gender")
        val PREFERRED_TTS_VOICE_NAME = stringPreferencesKey("preferred_tts_voice_name")
        val VOICE_PERSONA = stringPreferencesKey("voice_persona")
        val VOICE_SPEED = floatPreferencesKey("voice_speed")
        val VOICE_PITCH = floatPreferencesKey("voice_pitch")
        val AUTO_SPEAK_CHAT = booleanPreferencesKey("auto_speak_chat_replies")
        val FLOATING_OVERLAY_ENABLED = booleanPreferencesKey("floating_overlay_enabled")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val THEME_PALETTE = stringPreferencesKey("theme_palette")
        val THEME_DISPLAY_MODE = stringPreferencesKey("theme_display_mode")
        val MEMORY_ENABLED = booleanPreferencesKey("memory_enabled")
        val AUTO_INJECT_MEMORIES = booleanPreferencesKey("auto_inject_memories")
        val CONFIRM_CONSEQUENTIAL = booleanPreferencesKey("confirm_consequential")
        val PRIVACY_REDACT = booleanPreferencesKey("privacy_redact")
        val PERSONALITY_MODE = stringPreferencesKey("personality_mode")
        val CUSTOM_PERSONALITY_PROMPT = stringPreferencesKey("custom_personality_prompt")
        val WAKE_WORD_ENABLED = booleanPreferencesKey("wake_word_enabled")
        val WAKE_WORD_SENSITIVITY = stringPreferencesKey("wake_word_sensitivity")
        val AUTO_MEMORY_SUGGESTIONS = booleanPreferencesKey("auto_memory_suggestions")
        val AUTO_MEMORY_RETRIEVAL = booleanPreferencesKey("auto_memory_retrieval")
        val MEMORY_EXPIRATION_DAYS = intPreferencesKey("memory_expiration_days")
        val NOTIFICATION_ASSISTANT_ENABLED = booleanPreferencesKey("notification_assistant_enabled")
        val NOTIFICATION_EXCLUDED_PACKAGES = stringSetPreferencesKey("notification_excluded_packages")
        val REQUIRE_BIOMETRIC_HIGH_RISK = booleanPreferencesKey("require_biometric_for_high_risk")
        val MAX_AUTONOMOUS_STEPS = intPreferencesKey("max_autonomous_steps")
        val PROACTIVE_COMPANION_ENABLED = booleanPreferencesKey("proactive_companion_enabled")
        val BACKGROUND_SCREEN_TTS_ENABLED = booleanPreferencesKey("background_screen_tts_enabled")
        val AMBIENT_ROOM_TALK_ENABLED = booleanPreferencesKey("ambient_room_talk_enabled")
        val PROACTIVE_INTERVAL_SECONDS = intPreferencesKey("proactive_interval_seconds")
        val THINKING_LEVEL = stringPreferencesKey("thinking_level")
        val FULL_DUPLEX_VOICE_ENABLED = booleanPreferencesKey("full_duplex_voice_enabled")
        val ANTIGRAVITY_EXECUTION_MODE = stringPreferencesKey("antigravity_execution_mode")
        val ANTIGRAVITY_AGENT_MODE = stringPreferencesKey("antigravity_agent_mode")
        val ANTIGRAVITY_AUTONOMY_POLICY = stringPreferencesKey("antigravity_autonomy_policy")
        val ANTIGRAVITY_WORKSPACE_MODE = stringPreferencesKey("antigravity_workspace_mode")
        val ACTIVE_CHAT_FOLDER = stringPreferencesKey("active_chat_folder")
        val CUSTOM_CHAT_FOLDERS = stringSetPreferencesKey("custom_chat_folders")
    }
}
