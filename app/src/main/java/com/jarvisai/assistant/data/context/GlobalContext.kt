package com.jarvisai.assistant.data.context

import android.content.Context
import android.content.SharedPreferences
import com.example.BuildConfig
import com.jarvisai.assistant.data.pc.PcConnect
import com.jarvisai.assistant.data.preferences.AuthPreferences
import com.jarvisai.assistant.data.remote.PromptExpansion
import com.jarvisai.assistant.data.render.RenderBundle
import com.jarvisai.assistant.terminal.chroot.ChrootManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Hidden app context injected automatically in front of coding-agent prompts (`claude`, `codex`, `opencode`, `agy`).
 * Tracks per-chat fingerprints so the full first-message block is sent once per conversation (and refreshed automatically
 * when rebuilt or edited).
 */
object GlobalContext {

    data class Entry(
        val id: String = UUID.randomUUID().toString(),
        val title: String,
        val text: String,
        val enabled: Boolean = true,
        /** Sent with every message instead of only the first one of a chat. */
        val everyMessage: Boolean = false,
        /** Also included for Jarvis companion/task orchestration prompts. */
        val forJarvis: Boolean = false
    )

    private const val MAX_REMEMBERED_CHATS = 600
    private const val RESTARTED = "restart"

    private var sp: SharedPreferences? = null
    private var filesDir: String = "/data/data/${BuildConfig.APPLICATION_ID}/files"

    private val _builtInEnabled = MutableStateFlow(true)
    val builtInEnabled: StateFlow<Boolean> = _builtInEnabled.asStateFlow()

    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    private val sent = LinkedHashMap<String, String>()

    fun init(context: Context) {
        if (sp != null) return
        val app = context.applicationContext
        val p = app.getSharedPreferences("global_context", Context.MODE_PRIVATE)
        filesDir = app.filesDir.absolutePath
        RenderBundle.init(app)
        _builtInEnabled.value = p.getBoolean("builtin_enabled", true)
        _entries.value = runCatching {
            val arr = JSONArray(p.getString("entries", "[]"))
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Entry(
                    id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                    title = o.optString("title"),
                    text = o.optString("text"),
                    enabled = o.optBoolean("enabled", true),
                    everyMessage = o.optBoolean("everyMessage", false),
                    forJarvis = o.optBoolean("forJarvis", false)
                )
            }
        }.getOrDefault(emptyList())
        runCatching {
            val o = JSONObject(p.getString("sent", "{}") ?: "{}")
            synchronized(sent) { o.keys().forEach { k -> sent[k] = o.getString(k) } }
        }
        sp = p
    }

    fun setBuiltInEnabled(on: Boolean) {
        _builtInEnabled.value = on
        sp?.edit()?.putBoolean("builtin_enabled", on)?.apply()
    }

    fun upsert(entry: Entry) {
        val list = _entries.value.toMutableList()
        val i = list.indexOfFirst { it.id == entry.id }
        if (i >= 0) list[i] = entry else list += entry
        saveEntries(list)
    }

    fun delete(id: String) = saveEntries(_entries.value.filter { it.id != id })

    private fun saveEntries(list: List<Entry>) {
        _entries.value = list
        val arr = JSONArray()
        list.forEach { e ->
            arr.put(
                JSONObject()
                    .put("id", e.id)
                    .put("title", e.title)
                    .put("text", e.text)
                    .put("enabled", e.enabled)
                    .put("everyMessage", e.everyMessage)
                    .put("forJarvis", e.forJarvis)
            )
        }
        sp?.edit()?.putString("entries", arr.toString())?.apply()
    }

    enum class RunPlace { AGENTRA, CHROOT, SERVER, PC }

    val runPlace: RunPlace
        get() = when {
            PcConnect.activePcId.value != null -> RunPlace.PC
            AuthPreferences.isRemoteEndpoint() -> RunPlace.SERVER
            ChrootManager.isActiveNow() -> RunPlace.CHROOT
            else -> RunPlace.AGENTRA
        }

    val runsOnPhone: Boolean
        get() = runPlace == RunPlace.AGENTRA || runPlace == RunPlace.CHROOT

    val canReadAppFiles: Boolean
        get() = runPlace == RunPlace.AGENTRA

    private const val ROOT_RULE =
        "- Root: never use `sudo`, `su` or any other root access on your own. Only when the user asks you to; if a task needs it, ask the user first.\n"

    fun builtInText(h: String = "##"): String = buildString {
        append("$h Where you run\n")
        when (runPlace) {
            RunPlace.AGENTRA -> {
                append("- Android, in Agentra's built-in Linux environment (Termux packages), as the app's own user. There is no sudo; /tmp, /usr and /etc are not usable.\n")
                append("- Temporary files: use \$TMPDIR ($filesDir/usr/tmp), never /tmp. Install packages with `pkg install <name>`.\n")
                append("- Home is \$HOME ($filesDir/home); phone storage is /sdcard.\n")
                append("- Root & phone access: the phone may be rooted (`su -c '...'`), connected to adb (`adb shell ...`) or have Shizuku (`rish -c '...'`). Never use any of them on your own; only when the user asks you to.\n\n")
            }
            RunPlace.CHROOT -> {
                val inst = ChrootManager.activeInstallNow()
                val user = inst?.user ?: "ubuntu"
                append("- An Android phone, inside a rooted Linux chroot (${inst?.os?.takeIf { it.isNotBlank() } ?: "Ubuntu"}): a normal glibc distro where apt, /tmp, /usr and /etc work. It shares Android's kernel and has no systemd (`systemctl` does not work): start services yourself.\n")
                append("- You run as user `$user` (home /home/$user). `sudo` gives root of the phone, not only of the chroot.\n")
                append("- Root: never use `sudo`, `su` or root on your own; only when the user asks you to. If a task needs `sudo apt install <name>`, ask the user first.\n")
                append("- Phone storage is /sdcard and USB drives are under /storage when shared into the chroot. Shared folders mirror the phone's real files.\n")
                append("- Android's own tools (`termux-*`, `am`, `pm`) are not available here. Use `adb shell`, `rish -c`, or `android-su -c` only when the user asks you to.\n\n")
            }
            RunPlace.SERVER -> {
                append("- On the user's remote server (not the phone): the user reads and answers in the Agentra app. Paths are paths on that server.\n")
                append(ROOT_RULE)
                append("\n")
            }
            RunPlace.PC -> {
                val pcId = PcConnect.activePcId.value
                val pcName = PcConnect.pairedPcs.value.firstOrNull { it.id == pcId }?.name
                append("- On the user's computer${pcName?.let { " ($it)" } ?: ""}, via Agentra Connect to PC: paths are paths on that computer.\n")
                append(ROOT_RULE)
                append("\n")
            }
        }
        append("$h Showing things in this chat (paths absolute, no spaces, each on its own line)\n")
        append("- Image: `![caption](/abs/path/pic.png)` · Video: `![caption](/abs/path/clip.mp4)` (plays inline)\n")
        append("- File: `[name](/abs/path/file.ext)` (tappable link)\n")
        append("- Live web page / mini app: a ```html_app block runs in the chat (or multi-file ```html_app:index.html, ```css:style.css, ```js:app.js).\n")
        append("Show images, videos and documents you create this way instead of only naming the path.\n\n")
        append("$h Asking the user\n")
        append("Request vague or ambiguous? Ask cleanly with all clarifying questions together and concrete options.\n\n")
        append("$h Node projects\n")
        append("New Node projects: prefer `pnpm` unless the project already has `package-lock.json` or the user specifies `npm`.")
    }.trimEnd()

    private fun active(): List<Entry> = _entries.value.filter { it.enabled && it.text.isNotBlank() }

    private fun entriesBlock(list: List<Entry>): String = list.joinToString("\n\n") { e ->
        (if (e.title.isNotBlank()) "### ${e.title.trim()}\n" else "") + e.text.trim()
    }

    fun firstMessageBody(): String? {
        val parts = mutableListOf<String>()
        if (_builtInEnabled.value) parts += builtInText()
        com.jarvisai.assistant.i18n.LanguageManager.aiReplyContext()?.let { parts += it }
        RenderBundle.promptSection(canReadFiles = canReadAppFiles)?.let { parts += it }
        val own = active().filter { !it.everyMessage }
        if (own.isNotEmpty()) parts += "## The user's own instructions\n" + entriesBlock(own)
        return parts.takeIf { it.isNotEmpty() }?.joinToString("\n\n")
    }

    fun everyMessageBody(): String? {
        val own = active().filter { it.everyMessage }
        if (own.isEmpty()) return null
        return "[The user's standing instructions, sent with every message]\n" + entriesBlock(own)
    }

    fun fingerprint(): String = Integer.toHexString((firstMessageBody() ?: "").hashCode())

    fun wrap(chatId: String?, hasEarlierMessages: Boolean, text: String, after: Boolean = false): Pair<String, String?> {
        val first = firstMessageBody()
        val fp = fingerprint()
        val known = chatId?.takeIf { it.isNotBlank() }?.let { id -> synchronized(sent) { sent[id] } }
        val fresh = !hasEarlierMessages || known == RESTARTED
        val sendFirst = first != null && (fresh || known != fp)
        val every = everyMessageBody()
        if (!sendFirst && every == null) return text to null
        val note = buildString {
            if (sendFirst) {
                append(
                    when {
                        fresh -> "[Agentra app context: from the app the user chats through, not written by the user. Follow it for this whole chat; it is not repeated.]"
                        known != null -> "[Agentra app context, updated: it replaces the earlier copy in this chat. Follow it from now on.]"
                        else -> "[Agentra app context: from the app the user chats through. Follow it from now on in this chat.]"
                    }
                ).append("\n\n").append(first)
            }
            if (every != null) {
                if (sendFirst) append("\n\n")
                append(every)
            }
        }
        if (sendFirst && !chatId.isNullOrBlank()) markSent(chatId, fp)
        return (if (after) text + PromptExpansion.hidden(note) else PromptExpansion.hidden(note) + text) to (if (sendFirst) fp else null)
    }

    fun markSent(chatId: String, fp: String) {
        if (chatId.isBlank()) return
        synchronized(sent) {
            sent.remove(chatId)
            sent[chatId] = fp
            while (sent.size > MAX_REMEMBERED_CHATS) sent.remove(sent.keys.first())
        }
        persistSent()
    }

    fun restart(chatId: String?) {
        if (chatId.isNullOrBlank()) return
        markSent(chatId, RESTARTED)
    }

    fun forget(chatId: String?) {
        if (chatId.isNullOrBlank()) return
        val removed = synchronized(sent) { sent.remove(chatId) } != null
        if (removed) persistSent()
    }

    private fun persistSent() {
        val o = JSONObject()
        synchronized(sent) { sent.forEach { (k, v) -> o.put(k, v) } }
        sp?.edit()?.putString("sent", o.toString())?.apply()
    }

    private const val JARVIS_PRIORITY =
        "These are the user's notes for normal chats, shared with Jarvis. Follow them where they fit; if one conflicts with core instructions above, the core rules win."

    fun jarvisGuideSection(): String? {
        val parts = mutableListOf<String>()
        if (_builtInEnabled.value) parts += "## Agentra app context\n" + builtInText("###")
        val own = active().filter { it.forJarvis && !it.everyMessage }
        if (own.isNotEmpty()) parts += "## The user's own instructions\n$JARVIS_PRIORITY\n\n" + entriesBlock(own)
        return parts.takeIf { it.isNotEmpty() }?.joinToString("\n\n")
    }

    fun jarvisEveryMessage(): String? {
        val own = active().filter { it.forJarvis && it.everyMessage }
        if (own.isEmpty()) return null
        return "user's standing instructions (core Jarvis rules win on conflict): " + own.joinToString(" | ") { e ->
            (if (e.title.isNotBlank()) "${e.title.trim()}: " else "") + e.text.trim().replace("\n", " ")
        }
    }
}
