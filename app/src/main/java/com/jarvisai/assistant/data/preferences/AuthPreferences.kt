package com.jarvisai.assistant.data.preferences

import android.content.Context
import android.content.SharedPreferences
import com.jarvisai.assistant.data.remote.AntigravityModelInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persistent Store for Google Antigravity, Agent Credentials, Model Catalog,
 * and AntiGem-style Terminal Customization Preferences.
 */
class AuthPreferences private constructor(context: Context) {

    companion object {
        private const val PREFS_NAME = "jarvis_antigravity_auth_prefs"
        private const val KEY_ACCESS_TOKEN = "antigravity_access_token"
        private const val KEY_REFRESH_TOKEN = "antigravity_refresh_token"
        private const val KEY_EXPIRES_AT = "antigravity_expires_at_ms"
        private const val KEY_EMAIL = "antigravity_email"
        private const val KEY_USER_NAME = "antigravity_user_name"
        private const val KEY_PICTURE_URL = "antigravity_picture_url"
        private const val KEY_PROJECT_ID = "antigravity_project_id"
        private const val KEY_TIER = "antigravity_tier"
        private const val KEY_GRANTED_SCOPES = "antigravity_granted_scopes"
        private const val KEY_CACHED_MODELS = "antigravity_cached_models_json"

        // Terminal Customization Keys
        private const val KEY_TERMINAL_FONT_SIZE = "terminal_font_size"
        private const val KEY_TERMINAL_CURSOR_STYLE = "terminal_cursor_style"
        private const val KEY_TERMINAL_BUFFER_SIZE = "terminal_buffer_size"
        private const val KEY_TERMINAL_THEME = "terminal_theme"
        private const val KEY_TERMINAL_LAUNCHER_ONBOARDED = "terminal_launcher_onboarded"

        // SSH & Tmux Control Mode Keys
        private const val KEY_USE_SSH_TERMINAL = "terminal_use_ssh"
        private const val KEY_SSH_HOST = "terminal_ssh_host"
        private const val KEY_SSH_PORT = "terminal_ssh_port"
        private const val KEY_SSH_USER = "terminal_ssh_user"
        private const val KEY_SSH_PASS = "terminal_ssh_pass"
        private const val KEY_SSH_PRIVATE_KEY = "terminal_ssh_private_key"
        private const val KEY_SSH_KEY_PASSPHRASE = "terminal_ssh_key_passphrase"

        // Bootstrap Mirror & Termux:API Provider Keys
        private const val KEY_ROOTFS_MIRROR = "env_rootfs_mirror"
        private const val KEY_TERMUX_API_PROVIDER = "env_termux_api_provider"

        // Multi-Agent Binary Paths & Bridge Runtime Keys
        const val TOKEN_LENGTH = 12
        const val HEADER_PREFIX = "x-ag"
        const val HEADER_SUFFIX = "_9qx"
        const val DEFAULT_EDGE_HEADER_NAME = "X-Agentra-Key"
        const val CHROOT_PORT_OFFSET = 100

        const val DEFAULT_BRIDGE_BINARY_PATH = "~/../usr/bin/agy_ide_bridge"
        const val DEFAULT_AGY_BINARY_PATH = "~/.local/bin/agy"
        const val DEFAULT_CLAUDE_BINARY_PATH = "~/../usr/bin/claude"
        const val DEFAULT_OPENCODE_BINARY_PATH = "~/.opencode/bin/opencode"
        const val DEFAULT_CODEX_BINARY_PATH = "~/../usr/bin/codex"

        val DEFAULT_HUB_URL = "http://127.0.0.1:${com.example.BuildConfig.HUB_PORT}"
        val DEFAULT_BRIDGE_HTTP_URL = "http://127.0.0.1:${com.example.BuildConfig.BRIDGE_PORT}"
        val DEFAULT_CHROOT_HUB_URL = "http://127.0.0.1:${com.example.BuildConfig.HUB_PORT + CHROOT_PORT_OFFSET}"
        val DEFAULT_CHROOT_BRIDGE_HTTP_URL = "http://127.0.0.1:${com.example.BuildConfig.BRIDGE_PORT + CHROOT_PORT_OFFSET}"

        fun defaultLocalHubUrl(chroot: Boolean): String = if (chroot) DEFAULT_CHROOT_HUB_URL else DEFAULT_HUB_URL
        fun defaultLocalBridgeUrl(chroot: Boolean): String = if (chroot) DEFAULT_CHROOT_BRIDGE_HTTP_URL else DEFAULT_BRIDGE_HTTP_URL

        private val secureRandom = java.security.SecureRandom()

        fun generateRandomToken(): String {
            val chars = "0123456789abcdefghijklmnopqrstuvwxyz"
            val sb = StringBuilder(TOKEN_LENGTH)
            for (i in 0 until TOKEN_LENGTH) sb.append(chars[secureRandom.nextInt(chars.length)])
            return sb.toString()
        }

        fun buildFramedHeader(token: String): String {
            val clean = token.trim().let {
                when {
                    it.length > TOKEN_LENGTH -> it.substring(0, TOKEN_LENGTH)
                    it.length < TOKEN_LENGTH -> it.padEnd(TOKEN_LENGTH, '0')
                    else -> it
                }
            }
            return "$HEADER_PREFIX$clean$HEADER_SUFFIX"
        }

        @Volatile
        var currentSecurityToken: String = ""

        @Volatile
        var currentEdgeHeaderName: String = DEFAULT_EDGE_HEADER_NAME

        @Volatile
        var currentEdgeHeaderValue: String = ""

        @Volatile
        var currentRemoteMode: Boolean = false

        @Volatile
        var currentRemoteTunnel: Boolean = false

        @Volatile
        var currentHubUrl: String = DEFAULT_HUB_URL

        @Volatile
        var currentBridgeHttpUrl: String = DEFAULT_BRIDGE_HTTP_URL

        val currentBridgeWsUrl: String
            get() = toWsUrl(currentBridgeHttpUrl)

        val currentFramedHeader: String
            get() = buildFramedHeader(currentSecurityToken)

        fun edgeHeader(): Pair<String, String>? {
            val n = currentEdgeHeaderName.trim()
            val v = currentEdgeHeaderValue
            return if (currentRemoteMode && !currentRemoteTunnel && n.isNotEmpty() && v.isNotEmpty()) n to v else null
        }

        fun isLoopbackHost(host: String): Boolean {
            val h = host.lowercase()
            return h == "localhost" || h == "127.0.0.1" || h == "::1" || h == "0.0.0.0"
        }

        fun hostOf(url: String): String = try {
            java.net.URI(url).host.orEmpty().removePrefix("[").removeSuffix("]")
        } catch (_: Exception) { "" }

        fun isRemoteEndpoint(): Boolean =
            currentRemoteMode || !isLoopbackHost(hostOf(currentBridgeHttpUrl)) || !isLoopbackHost(hostOf(currentHubUrl))

        fun isBridgeUrl(url: String): Boolean {
            val a = runCatching { java.net.URI(url) }.getOrNull() ?: return false
            val b = runCatching { java.net.URI(currentBridgeHttpUrl) }.getOrNull() ?: return false
            val portA = if (a.port > 0) a.port else if (a.scheme == "https") 443 else 80
            val portB = if (b.port > 0) b.port else if (b.scheme == "https") 443 else 80
            return a.host.equals(b.host, ignoreCase = true) && portA == portB
        }

        fun rebaseBridgeUrl(url: String): String {
            val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return url
            val host = uri.host ?: return url
            if (!isLoopbackHost(host)) return url
            val bridge = currentBridgeHttpUrl.trimEnd('/')
            if (isLoopbackHost(hostOf(bridge))) return url
            val tail = (uri.rawPath ?: "") + (uri.rawQuery?.let { "?$it" } ?: "")
            return bridge + tail
        }

        fun toWsUrl(httpUrl: String): String = when {
            httpUrl.startsWith("https://") -> httpUrl.replaceFirst("https://", "wss://")
            httpUrl.startsWith("http://") -> httpUrl.replaceFirst("http://", "ws://")
            else -> "ws://$httpUrl"
        }

        fun normalizeServerUrl(raw: String, defaultPort: Int): String? {
            var text = raw.trim()
            if (text.isEmpty()) return null
            val hasScheme = text.startsWith("http://", ignoreCase = true) || text.startsWith("https://", ignoreCase = true)
            if (text.contains("://") && !hasScheme) return null
            if (!hasScheme) text = "http://$text"
            val uri = try { java.net.URI(text) } catch (_: Exception) { return null }
            val scheme = uri.scheme?.lowercase() ?: return null
            val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
            if (uri.userInfo != null) return null
            val portPart = when {
                uri.port > 0 -> ":${uri.port}"
                !hasScheme -> ":$defaultPort"
                else -> ""
            }
            val hostPart = if (host.contains(":") && !host.startsWith("[")) "[$host]" else host
            val path = (uri.rawPath ?: "").trimEnd('/')
            return "$scheme://$hostPart$portPart$path"
        }

        @Volatile
        private var INSTANCE: AuthPreferences? = null

        fun getInstance(context: Context): AuthPreferences =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: AuthPreferences(context.applicationContext).also { INSTANCE = it }
            }

        operator fun invoke(context: Context): AuthPreferences = getInstance(context)

        fun isConsumerOrPlaceholderProject(projectId: String): Boolean {
            val p = projectId.trim().lowercase()
            return p.isEmpty() ||
                p == "aicode-consumers" ||
                p == "rising-fact-p41fc" ||
                p == "cloudcode-default" ||
                p == "none"
        }

        private val _agyBridgeHttpUrl = MutableStateFlow(DEFAULT_BRIDGE_HTTP_URL)

        fun updateBridgeHttpUrl(url: String) {
            currentBridgeHttpUrl = url
            _agyBridgeHttpUrl.value = url
        }
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _isLoggedIn = MutableStateFlow(getAccessToken().isNotBlank())
    val isLoggedIn: StateFlow<Boolean> = _isLoggedIn.asStateFlow()

    private val _userEmail = MutableStateFlow(getUserEmail())
    val userEmail: StateFlow<String> = _userEmail.asStateFlow()

    private val _tier = MutableStateFlow(getTier())
    val tier: StateFlow<String> = _tier.asStateFlow()

    // Reactive Terminal Preferences (14sp, BAR cursor, 20000 lines)
    private val _terminalFontSize = MutableStateFlow(getTerminalFontSizeSync())
    val terminalFontSize: StateFlow<Int> = _terminalFontSize.asStateFlow()

    private val _terminalCursorStyle = MutableStateFlow(getTerminalCursorStyleSync())
    val terminalCursorStyle: StateFlow<String> = _terminalCursorStyle.asStateFlow()

    private val _terminalBufferSize = MutableStateFlow(getTerminalBufferSizeSync())
    val terminalBufferSize: StateFlow<Int> = _terminalBufferSize.asStateFlow()

    private val _terminalTheme = MutableStateFlow(getTerminalThemeSync())
    val terminalTheme: StateFlow<String> = _terminalTheme.asStateFlow()

    private val _hasSeenTerminalLauncherOnboarding = MutableStateFlow(hasSeenTerminalLauncherOnboardingSync())
    val hasSeenTerminalLauncherOnboarding: StateFlow<Boolean> = _hasSeenTerminalLauncherOnboarding.asStateFlow()

    private val _useSshTerminal = MutableStateFlow(isUseSshTerminalSync())
    val useSshTerminal: StateFlow<Boolean> = _useSshTerminal.asStateFlow()

    private val _rootfsMirror = MutableStateFlow(getRootfsMirrorSync())
    val rootfsMirror: StateFlow<String> = _rootfsMirror.asStateFlow()

    private val _termuxApiProvider = MutableStateFlow(getTermuxApiProviderSync())
    val termuxApiProvider: StateFlow<String> = _termuxApiProvider.asStateFlow()

    fun getTerminalFontSizeSync(): Int = prefs.getInt(KEY_TERMINAL_FONT_SIZE, 14).coerceIn(8, 28)
    fun getTerminalCursorStyleSync(): String = prefs.getString(KEY_TERMINAL_CURSOR_STYLE, "BAR") ?: "BAR"
    fun getTerminalBufferSizeSync(): Int = prefs.getInt(KEY_TERMINAL_BUFFER_SIZE, 20000)
    fun getTerminalThemeSync(): String = prefs.getString(KEY_TERMINAL_THEME, "DEFAULT") ?: "DEFAULT"
    fun hasSeenTerminalLauncherOnboardingSync(): Boolean = prefs.getBoolean(KEY_TERMINAL_LAUNCHER_ONBOARDED, false)

    fun isUseSshTerminalSync(): Boolean = prefs.getBoolean(KEY_USE_SSH_TERMINAL, false)
    fun getSshHostSync(): String = prefs.getString(KEY_SSH_HOST, "127.0.0.1") ?: "127.0.0.1"
    fun getSshPortSync(): Int = prefs.getInt(KEY_SSH_PORT, 8022).coerceIn(1, 65535)
    fun getSshUserSync(): String = prefs.getString(KEY_SSH_USER, "root") ?: "root"
    fun getSshPassSync(): String = com.jarvisai.assistant.security.SecurePrefsCipher.decrypt(prefs.getString(KEY_SSH_PASS, ""))
    fun getSshPrivateKeySync(): String = com.jarvisai.assistant.security.SecurePrefsCipher.decrypt(prefs.getString(KEY_SSH_PRIVATE_KEY, ""))
    fun getSshKeyPassphraseSync(): String = com.jarvisai.assistant.security.SecurePrefsCipher.decrypt(prefs.getString(KEY_SSH_KEY_PASSPHRASE, ""))

    fun getRootfsMirrorSync(): String = prefs.getString(KEY_ROOTFS_MIRROR, "GITHUB_MAIN") ?: "GITHUB_MAIN"
    fun getTermuxApiProviderSync(): String = prefs.getString(KEY_TERMUX_API_PROVIDER, "builtin") ?: "builtin"

    fun saveSshConfigSync(
        enabled: Boolean,
        host: String,
        port: Int,
        user: String,
        pass: String,
        privateKey: String = getSshPrivateKeySync(),
        passphrase: String = getSshKeyPassphraseSync()
    ) {
        val cleanHost = host.trim().ifBlank { "127.0.0.1" }
        val cleanPort = port.coerceIn(1, 65535)
        val cleanUser = user.trim().ifBlank { "root" }
        prefs.edit().apply {
            putBoolean(KEY_USE_SSH_TERMINAL, enabled)
            putString(KEY_SSH_HOST, cleanHost)
            putInt(KEY_SSH_PORT, cleanPort)
            putString(KEY_SSH_USER, cleanUser)
            putString(KEY_SSH_PASS, com.jarvisai.assistant.security.SecurePrefsCipher.encrypt(pass))
            putString(KEY_SSH_PRIVATE_KEY, com.jarvisai.assistant.security.SecurePrefsCipher.encrypt(privateKey))
            putString(KEY_SSH_KEY_PASSPHRASE, com.jarvisai.assistant.security.SecurePrefsCipher.encrypt(passphrase))
            apply()
        }
        _useSshTerminal.value = enabled
    }

    fun setUseSshTerminal(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_USE_SSH_TERMINAL, enabled).apply()
        _useSshTerminal.value = enabled
    }

    fun setRootfsMirror(mirrorId: String) {
        prefs.edit().putString(KEY_ROOTFS_MIRROR, mirrorId).apply()
        _rootfsMirror.value = mirrorId
    }

    fun setTermuxApiProvider(provider: String) {
        val clean = if (provider.equals("external", ignoreCase = true)) "external" else "builtin"
        prefs.edit().putString(KEY_TERMUX_API_PROVIDER, clean).apply()
        _termuxApiProvider.value = clean
    }

    fun saveTerminalPreferencesSync(
        fontSize: Int,
        cursorStyle: String,
        bufferSize: Int,
        theme: String = getTerminalThemeSync()
    ) {
        val safeFont = fontSize.coerceIn(8, 28)
        prefs.edit().apply {
            putInt(KEY_TERMINAL_FONT_SIZE, safeFont)
            putString(KEY_TERMINAL_CURSOR_STYLE, cursorStyle)
            putInt(KEY_TERMINAL_BUFFER_SIZE, bufferSize)
            putString(KEY_TERMINAL_THEME, theme)
            apply()
        }
        _terminalFontSize.value = safeFont
        _terminalCursorStyle.value = cursorStyle
        _terminalBufferSize.value = bufferSize
        _terminalTheme.value = theme
    }

    suspend fun saveTerminalPreferences(
        fontSize: Int,
        cursorStyle: String,
        bufferSize: Int,
        theme: String = getTerminalThemeSync()
    ) {
        saveTerminalPreferencesSync(fontSize, cursorStyle, bufferSize, theme)
    }

    fun setHasSeenTerminalLauncherOnboarding(seen: Boolean = true) {
        prefs.edit().putBoolean(KEY_TERMINAL_LAUNCHER_ONBOARDED, seen).apply()
        _hasSeenTerminalLauncherOnboarding.value = seen
    }

    fun getAccessToken(): String = com.jarvisai.assistant.security.SecurePrefsCipher.decrypt(prefs.getString(KEY_ACCESS_TOKEN, ""))
    fun getRefreshToken(): String = com.jarvisai.assistant.security.SecurePrefsCipher.decrypt(prefs.getString(KEY_REFRESH_TOKEN, ""))
    fun getUserEmail(): String = prefs.getString(KEY_EMAIL, "").orEmpty()
    fun getUserName(): String = prefs.getString(KEY_USER_NAME, "Antigravity Dev").orEmpty()
    fun getPictureUrl(): String = prefs.getString(KEY_PICTURE_URL, "").orEmpty()

    fun getProjectId(): String {
        val p = prefs.getString(KEY_PROJECT_ID, "").orEmpty()
        return if (isConsumerOrPlaceholderProject(p)) "" else p
    }

    fun getRawProjectId(): String = prefs.getString(KEY_PROJECT_ID, "").orEmpty()

    fun getTier(): String = prefs.getString(KEY_TIER, "free").orEmpty()

    fun getExpiresAtMs(): Long = prefs.getLong(KEY_EXPIRES_AT, 0L)

    fun isTokenExpired(): Boolean {
        val expiresAt = getExpiresAtMs()
        return System.currentTimeMillis() >= (expiresAt - 180_000L)
    }

    fun getGrantedScopes(): Set<String> =
        com.jarvisai.assistant.data.remote.GoogleOAuthManager.parseScopes(
            prefs.getString(KEY_GRANTED_SCOPES, "")
        )

    fun setGrantedScopes(scopes: Collection<String>) {
        val cleaned = scopes.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(" ")
        prefs.edit().putString(KEY_GRANTED_SCOPES, cleaned).apply()
    }

    /** Returns null if granted scopes have not been recorded yet, or whether the `aicode` voice scope is present. */
    fun hasVoiceAiCodeScope(): Boolean? {
        val scopes = getGrantedScopes()
        if (scopes.isEmpty()) return null
        return com.jarvisai.assistant.data.remote.GoogleOAuthManager.hasVoiceScope(scopes)
    }

    fun saveTokens(
        accessToken: String,
        refreshToken: String?,
        email: String,
        name: String = "Antigravity Dev",
        pictureUrl: String? = null,
        expiresInSeconds: Long = 3600,
        grantedScopes: String? = null
    ) {
        val expiresAtMs = System.currentTimeMillis() + (expiresInSeconds * 1000L)
        prefs.edit().apply {
            putString(KEY_ACCESS_TOKEN, com.jarvisai.assistant.security.SecurePrefsCipher.encrypt(accessToken))
            if (!refreshToken.isNullOrBlank()) {
                putString(KEY_REFRESH_TOKEN, com.jarvisai.assistant.security.SecurePrefsCipher.encrypt(refreshToken))
            }
            if (!grantedScopes.isNullOrBlank()) {
                putString(KEY_GRANTED_SCOPES, grantedScopes.trim())
            }
            putLong(KEY_EXPIRES_AT, expiresAtMs)
            putString(KEY_EMAIL, email)
            putString(KEY_USER_NAME, name)
            putString(KEY_PICTURE_URL, pictureUrl.orEmpty())
            apply()
        }
        _isLoggedIn.value = true
        _userEmail.value = email
    }

    fun saveProjectInfo(projectId: String, tier: String) {
        val cleanProject = if (isConsumerOrPlaceholderProject(projectId)) "" else projectId
        prefs.edit().apply {
            putString(KEY_PROJECT_ID, cleanProject)
            putString(KEY_TIER, tier)
            apply()
        }
        _tier.value = tier
    }

    fun saveAvailableModels(models: List<AntigravityModelInfo>) {
        val arr = JSONArray()
        models.forEach { m ->
            arr.put(
                JSONObject().apply {
                    put("id", m.id)
                    put("displayName", m.displayName)
                    put("remainingFraction", m.remainingFraction)
                    put("resetTime", m.resetTime)
                    put("supportsThinking", m.supportsThinking)
                    put("isRecommended", m.isRecommended)
                    put("maxTokens", m.maxTokens)
                    put("tagTitle", m.tagTitle)
                    put("supportsImages", m.supportsImages)
                    put(
                        "thinkingVariantIds",
                        JSONObject().apply {
                            m.thinkingVariantIds.forEach { (k, v) -> put(k, v) }
                        }
                    )
                    put("supportedThinkingLevels", JSONArray(m.supportedThinkingLevels))
                }
            )
        }
        prefs.edit().putString(KEY_CACHED_MODELS, arr.toString()).apply()
    }

    fun getCachedAvailableModels(): List<AntigravityModelInfo> {
        val raw = prefs.getString(KEY_CACHED_MODELS, "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id", "").trim()
                    if (id.isNotBlank()) {
                        val variantObj = o.optJSONObject("thinkingVariantIds")
                        val variants = buildMap {
                            variantObj?.keys()?.forEach { key ->
                                val value = variantObj.optString(key, "").trim()
                                if (value.isNotBlank()) put(key, value)
                            }
                        }
                        val levelsArr = o.optJSONArray("supportedThinkingLevels")
                        val levels = buildList {
                            if (levelsArr != null) {
                                for (li in 0 until levelsArr.length()) {
                                    val lv = levelsArr.optString(li, "").trim()
                                    if (lv.isNotBlank()) add(lv)
                                }
                            }
                        }
                        add(
                            AntigravityModelInfo(
                                id = id,
                                displayName = o.optString("displayName", id),
                                remainingFraction = o.optDouble("remainingFraction", 1.0),
                                resetTime = o.optString("resetTime", ""),
                                supportsThinking = o.optBoolean("supportsThinking", true),
                                isRecommended = o.optBoolean("isRecommended", false),
                                maxTokens = o.optInt("maxTokens", 0),
                                tagTitle = o.optString("tagTitle", ""),
                                supportsImages = o.optBoolean("supportsImages", true),
                                thinkingVariantIds = variants,
                                supportedThinkingLevels = levels
                            )
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    fun clearAuth() {
        prefs.edit().clear().apply()
        _isLoggedIn.value = false
        _userEmail.value = ""
        _tier.value = "free"
    }

    init {
        val savedHub = prefs.getString("agy_hub_url", null)?.takeIf { it.isNotBlank() }
        val savedBridge = prefs.getString("agy_bridge_http_url", null)?.takeIf { it.isNotBlank() }
        currentHubUrl = savedHub ?: defaultLocalHubUrl(isChrootModeSync())
        updateBridgeHttpUrl(savedBridge ?: defaultLocalBridgeUrl(isChrootModeSync()))
        currentRemoteMode = prefs.getBoolean("remote_mode", false)
        currentRemoteTunnel = prefs.getBoolean("remote_tunnel", false)
        currentEdgeHeaderName = prefs.getString("edge_header_name", null)?.takeIf { it.isNotBlank() } ?: DEFAULT_EDGE_HEADER_NAME
        currentEdgeHeaderValue = prefs.getString("edge_header_value", "") ?: ""
        val tok = prefs.getString("security_token", null)
        if (!tok.isNullOrBlank() && tok.length == TOKEN_LENGTH) {
            currentSecurityToken = tok
        }
    }

    fun getSecurityTokenSync(): String {
        val cached = currentSecurityToken
        if (cached.length == TOKEN_LENGTH) return cached
        val saved = prefs.getString("security_token", null)?.trim().orEmpty()
        if (saved.length == TOKEN_LENGTH) {
            currentSecurityToken = saved
            return saved
        }
        val generated = generateRandomToken()
        prefs.edit().putString("security_token", generated).apply()
        currentSecurityToken = generated
        return generated
    }

    fun saveSecurityTokenSync(token: String) {
        val clean = token.trim()
        val valid = if (clean.length == TOKEN_LENGTH) clean else generateRandomToken()
        prefs.edit().putString("security_token", valid).apply()
        currentSecurityToken = valid
    }

    fun applyLocalRuntimeUrls(chroot: Boolean) {
        val hub = defaultLocalHubUrl(chroot)
        val bridge = defaultLocalBridgeUrl(chroot)
        currentHubUrl = hub
        updateBridgeHttpUrl(bridge)
        prefs.edit().putString("agy_hub_url", hub).putString("agy_bridge_http_url", bridge).apply()
    }

    fun isChrootModeSync(): Boolean = prefs.getBoolean("use_chroot_mode", false)
    fun setChrootModeSync(enabled: Boolean) {
        prefs.edit().putBoolean("use_chroot_mode", enabled).commit()
        applyLocalRuntimeUrls(enabled)
    }

    fun setEnvironmentType(type: String) {
        val chroot = type == "UBUNTU_CHROOT"
        prefs.edit()
            .putString("environment_type", type)
            .putBoolean("use_chroot_mode", chroot)
            .commit()
        applyLocalRuntimeUrls(chroot)
    }

    fun getChrootUsernameSync(): String = prefs.getString("chroot_username", "ubuntu") ?: "ubuntu"
    fun setChrootUsername(username: String) {
        prefs.edit().putString("chroot_username", username).commit()
    }

    fun setLocalToolsInstalled(installed: Boolean, version: String = "1.0.0") {
        prefs.edit()
            .putBoolean("local_tools_installed", installed)
            .putString("local_tools_version", version)
            .apply()
    }

    fun setLocalToolsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("local_tools_enabled", enabled).apply()
    }

    fun setTerminalToolEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("terminal_tool_enabled", enabled).apply()
    }

    fun flushSync() {
        prefs.edit().commit()
    }

    fun getChrootBridgeBinSync(): String = prefs.getString("chroot_bridge_bin", "") ?: ""
    fun getChrootAgyBinSync(): String = prefs.getString("chroot_agy_bin", "") ?: ""
    fun getChrootClaudeBinSync(): String = prefs.getString("chroot_claude_bin", "") ?: ""
    fun getChrootOpenCodeBinSync(): String = prefs.getString("chroot_opencode_bin", "") ?: ""
    fun getChrootCodexBinSync(): String = prefs.getString("chroot_codex_bin", "") ?: ""

    fun getAgyBridgeBinaryPathSync(): String =
        prefs.getString("agy_bridge_binary_path", DEFAULT_BRIDGE_BINARY_PATH) ?: DEFAULT_BRIDGE_BINARY_PATH

    fun saveAgyBridgeBinaryPathSync(path: String) {
        prefs.edit().putString("agy_bridge_binary_path", path.trim().ifBlank { DEFAULT_BRIDGE_BINARY_PATH }).apply()
    }

    fun getAgyBinaryPathSync(): String =
        prefs.getString("agy_binary_path", DEFAULT_AGY_BINARY_PATH) ?: DEFAULT_AGY_BINARY_PATH

    fun saveAgyBinaryPathSync(path: String) {
        prefs.edit().putString("agy_binary_path", path.trim().ifBlank { DEFAULT_AGY_BINARY_PATH }).apply()
    }

    fun getClaudeBinaryPathSync(): String =
        prefs.getString("claude_binary_path", DEFAULT_CLAUDE_BINARY_PATH) ?: DEFAULT_CLAUDE_BINARY_PATH

    fun saveClaudeBinaryPathSync(path: String) {
        prefs.edit().putString("claude_binary_path", path.trim().ifBlank { DEFAULT_CLAUDE_BINARY_PATH }).apply()
    }

    fun getOpenCodeBinaryPathSync(): String =
        prefs.getString("opencode_binary_path", DEFAULT_OPENCODE_BINARY_PATH) ?: DEFAULT_OPENCODE_BINARY_PATH

    fun saveOpenCodeBinaryPathSync(path: String) {
        prefs.edit().putString("opencode_binary_path", path.trim().ifBlank { DEFAULT_OPENCODE_BINARY_PATH }).apply()
    }

    fun getCodexBinaryPathSync(): String =
        prefs.getString("codex_binary_path", DEFAULT_CODEX_BINARY_PATH) ?: DEFAULT_CODEX_BINARY_PATH

    fun saveCodexBinaryPathSync(path: String) {
        prefs.edit().putString("codex_binary_path", path.trim().ifBlank { DEFAULT_CODEX_BINARY_PATH }).apply()
    }

    fun getDefaultApprovalScopeSync(): String =
        prefs.getString("default_approval_scope", "PERMISSION_SCOPE_ONCE") ?: "PERMISSION_SCOPE_ONCE"

    fun saveDefaultApprovalScopeSync(scope: String) {
        prefs.edit().putString("default_approval_scope", scope).apply()
    }

    private val _terminalExtraKeys by lazy { MutableStateFlow(getTerminalExtraKeysSync()) }
    val terminalExtraKeys: StateFlow<String?> get() = _terminalExtraKeys.asStateFlow()

    private val _terminalSessionShortcuts by lazy { MutableStateFlow(getTerminalSessionShortcutsSync()) }
    val terminalSessionShortcuts: StateFlow<String?> get() = _terminalSessionShortcuts.asStateFlow()

    fun getTerminalExtraKeysSync(): String? = prefs.getString("terminal_extra_keys", null)

    fun saveTerminalExtraKeys(json: String?) {
        prefs.edit().apply {
            if (json.isNullOrBlank()) remove("terminal_extra_keys") else putString("terminal_extra_keys", json)
        }.apply()
        _terminalExtraKeys.value = json?.takeIf { it.isNotBlank() }
    }

    fun getTerminalSessionShortcutsSync(): String? = prefs.getString("terminal_session_shortcuts", null)

    fun saveTerminalSessionShortcuts(json: String?) {
        prefs.edit().apply {
            if (json.isNullOrBlank()) remove("terminal_session_shortcuts") else putString("terminal_session_shortcuts", json)
        }.apply()
        _terminalSessionShortcuts.value = json?.takeIf { it.isNotBlank() }
    }

    fun getEdgeHeaderSync(): Pair<String, String> = currentEdgeHeaderName to currentEdgeHeaderValue

    fun saveEdgeHeaderSync(name: String, value: String) {
        currentEdgeHeaderName = name.trim().ifBlank { DEFAULT_EDGE_HEADER_NAME }
        currentEdgeHeaderValue = value.trim()
        prefs.edit()
            .putString("edge_header_name", currentEdgeHeaderName)
            .putString("edge_header_value", currentEdgeHeaderValue)
            .apply()
    }

    // --- Phase 3 Preferences: Pets, App Font Scale & Floating Switcher Overview ---

    private val _isGemmyEnabled by lazy { MutableStateFlow(prefs.getBoolean("is_gemmy_enabled", false)) }
    val isGemmyEnabled: StateFlow<Boolean> get() = _isGemmyEnabled.asStateFlow()

    fun getGemmyEnabledSync(): Boolean = prefs.getBoolean("is_gemmy_enabled", false)

    fun setGemmyEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("is_gemmy_enabled", enabled).apply()
        _isGemmyEnabled.value = enabled
    }

    private val _hasSeenGemmyIntro by lazy { MutableStateFlow(prefs.getBoolean("has_seen_gemmy_intro", true)) }
    val hasSeenGemmyIntro: StateFlow<Boolean> get() = _hasSeenGemmyIntro.asStateFlow()

    fun setHasSeenGemmyIntro(seen: Boolean) {
        prefs.edit().putBoolean("has_seen_gemmy_intro", seen).apply()
        _hasSeenGemmyIntro.value = seen
    }

    private val _petSettingsJson by lazy { MutableStateFlow(prefs.getString("pet_settings_json", "") ?: "") }
    val petSettingsJson: StateFlow<String> get() = _petSettingsJson.asStateFlow()

    @Synchronized
    fun updatePetSettingsJson(transform: (String) -> String) {
        val updated = transform(prefs.getString("pet_settings_json", "") ?: "")
        prefs.edit().putString("pet_settings_json", updated).apply()
        _petSettingsJson.value = updated
    }

    private val _pageOverviewMode by lazy { MutableStateFlow(getPageOverviewModeSync()) }
    val pageOverviewMode: StateFlow<String> get() = _pageOverviewMode.asStateFlow()
    fun getPageOverviewModeSync(): String = prefs.getString("page_overview_mode", "SWITCHER") ?: "SWITCHER"
    fun savePageOverviewMode(mode: String) {
        prefs.edit().putString("page_overview_mode", mode).apply()
        _pageOverviewMode.value = mode
    }

    private val _pageOverviewLayout by lazy { MutableStateFlow(getPageOverviewLayoutSync()) }
    val pageOverviewLayout: StateFlow<String> get() = _pageOverviewLayout.asStateFlow()
    fun getPageOverviewLayoutSync(): String = prefs.getString("page_overview_layout", "LARGE") ?: "LARGE"
    fun savePageOverviewLayout(layout: String) {
        prefs.edit().putString("page_overview_layout", layout).apply()
        _pageOverviewLayout.value = layout
    }

    private val _pageOverviewKeepScroll by lazy { MutableStateFlow(getPageOverviewKeepScrollSync()) }
    val pageOverviewKeepScroll: StateFlow<Boolean> get() = _pageOverviewKeepScroll.asStateFlow()
    fun getPageOverviewKeepScrollSync(): Boolean = prefs.getBoolean("page_overview_keep_scroll", true)
    fun savePageOverviewKeepScroll(keep: Boolean) {
        prefs.edit().putBoolean("page_overview_keep_scroll", keep).apply()
        _pageOverviewKeepScroll.value = keep
    }

    private val _floatingSwitcherScale by lazy { MutableStateFlow(getFloatingSwitcherScaleSync()) }
    val floatingSwitcherScale: StateFlow<Float> get() = _floatingSwitcherScale.asStateFlow()
    fun getFloatingSwitcherScaleSync(): Float = prefs.getFloat("floating_switcher_scale", 1f).coerceIn(0.6f, 1.4f)
    fun saveFloatingSwitcherScale(scale: Float) {
        val clamped = scale.coerceIn(0.6f, 1.4f)
        prefs.edit().putFloat("floating_switcher_scale", clamped).apply()
        _floatingSwitcherScale.value = clamped
    }

    private val _overviewPillScale by lazy { MutableStateFlow(getOverviewPillScaleSync()) }
    val overviewPillScale: StateFlow<Float> get() = _overviewPillScale.asStateFlow()
    fun getOverviewPillScaleSync(): Float = prefs.getFloat("overview_pill_scale", 1f).coerceIn(0.6f, 1.4f)
    fun saveOverviewPillScale(scale: Float) {
        val clamped = scale.coerceIn(0.6f, 1.4f)
        prefs.edit().putFloat("overview_pill_scale", clamped).apply()
        _overviewPillScale.value = clamped
    }

    private val _floatingSwitcherHandleIcon by lazy { MutableStateFlow(getFloatingSwitcherHandleIconSync()) }
    val floatingSwitcherHandleIcon: StateFlow<String> get() = _floatingSwitcherHandleIcon.asStateFlow()
    fun getFloatingSwitcherHandleIconSync(): String = prefs.getString("floating_switcher_handle_icon", "grid") ?: "grid"
    fun saveFloatingSwitcherHandleIcon(icon: String) {
        prefs.edit().putString("floating_switcher_handle_icon", icon).apply()
        _floatingSwitcherHandleIcon.value = icon
    }

    fun getAppFontScaleSync(): Float = prefs.getFloat("app_font_scale", 1f).coerceIn(0.75f, 1.30f)
    fun saveAppFontScale(scale: Float) {
        prefs.edit().putFloat("app_font_scale", scale.coerceIn(0.75f, 1.30f)).apply()
    }

    val agyBridgeHttpUrl: StateFlow<String> get() = _agyBridgeHttpUrl.asStateFlow()

    private val _preferredModelId by lazy { MutableStateFlow(prefs.getString("preferred_model_id", null)) }
    val preferredModelId: StateFlow<String?> get() = _preferredModelId.asStateFlow()

    private val _preferredModelKey by lazy { MutableStateFlow(prefs.getString("preferred_model_key", null)) }
    val preferredModelKey: StateFlow<String?> get() = _preferredModelKey.asStateFlow()

    private val _preferredModelName by lazy { MutableStateFlow(prefs.getString("preferred_model_name", null)) }
    val preferredModelName: StateFlow<String?> get() = _preferredModelName.asStateFlow()

    fun savePreferredModel(modelId: String?, modelKey: String?, displayName: String?) {
        prefs.edit().apply {
            if (modelId != null) putString("preferred_model_id", modelId) else remove("preferred_model_id")
            if (modelKey != null) putString("preferred_model_key", modelKey) else remove("preferred_model_key")
            if (displayName != null) putString("preferred_model_name", displayName) else remove("preferred_model_name")
            apply()
        }
        _preferredModelId.value = modelId
        _preferredModelKey.value = modelKey
        _preferredModelName.value = displayName
    }

    private val _enabledModelIds by lazy {
        MutableStateFlow(prefs.getStringSet("enabled_model_ids", emptySet())?.toSet() ?: emptySet())
    }
    val enabledModelIds: StateFlow<Set<String>> get() = _enabledModelIds.asStateFlow()

    fun saveEnabledModelIds(ids: Set<String>) {
        val copy = ids.toSet()
        prefs.edit().putStringSet("enabled_model_ids", copy).apply()
        _enabledModelIds.value = copy
    }

    private val _commandAutoExecutionPolicy by lazy {
        MutableStateFlow(
            prefs.getString("command_auto_execution_policy", "CASCADE_COMMANDS_AUTO_EXECUTION_EAGER")
                ?: "CASCADE_COMMANDS_AUTO_EXECUTION_EAGER"
        )
    }
    val commandAutoExecutionPolicy: StateFlow<String> get() = _commandAutoExecutionPolicy.asStateFlow()

    fun setCommandAutoExecutionPolicy(policy: String) {
        prefs.edit().putString("command_auto_execution_policy", policy).apply()
        _commandAutoExecutionPolicy.value = policy
    }

    private val _commandSandboxEnabled by lazy {
        MutableStateFlow(prefs.getBoolean("command_sandbox_enabled", false))
    }
    val commandSandboxEnabled: StateFlow<Boolean> get() = _commandSandboxEnabled.asStateFlow()

    fun setCommandSandboxEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("command_sandbox_enabled", enabled).apply()
        _commandSandboxEnabled.value = enabled
    }

    private val _requireApprovalForFileEdits by lazy {
        MutableStateFlow(prefs.getBoolean("require_approval_for_file_edits", false))
    }
    val requireApprovalForFileEdits: StateFlow<Boolean> get() = _requireApprovalForFileEdits.asStateFlow()

    fun setRequireApprovalForFileEdits(enabled: Boolean) {
        prefs.edit().putBoolean("require_approval_for_file_edits", enabled).apply()
        _requireApprovalForFileEdits.value = enabled
    }

    private val _defaultApprovalScope by lazy {
        MutableStateFlow(prefs.getString("default_approval_scope", "PERMISSION_SCOPE_ONCE") ?: "PERMISSION_SCOPE_ONCE")
    }
    val defaultApprovalScope: StateFlow<String> get() = _defaultApprovalScope.asStateFlow()

    fun setDefaultApprovalScope(scope: String) {
        prefs.edit().putString("default_approval_scope", scope).apply()
        _defaultApprovalScope.value = scope
    }

    private val _themeMode by lazy { MutableStateFlow(getThemeModeSync()) }
    val themeMode: StateFlow<String> get() = _themeMode.asStateFlow()
    fun getThemeModeSync(): String = prefs.getString("theme_mode", "DARK") ?: "DARK"
    fun saveThemeMode(mode: String) {
        val norm = if (mode in setOf("AUTO", "SYSTEM", "LIGHT", "DARK")) mode else "DARK"
        prefs.edit().putString("theme_mode", norm).apply()
        _themeMode.value = norm
    }
}
