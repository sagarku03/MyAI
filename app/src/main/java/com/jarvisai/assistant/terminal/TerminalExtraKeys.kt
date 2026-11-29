package com.jarvisai.assistant.terminal

import android.view.KeyEvent
import com.termux.terminal.KeyHandler
import org.json.JSONArray
import org.json.JSONObject

/**
 * Specification of a single extra-key button in the terminal toolbar.
 */
data class ExtraKeySpec(
    val key: String,
    val popup: ExtraKeySpec? = null,
    val display: String? = null,
    val macro: Boolean = false
) {
    fun effectiveLabel(): String = display?.takeIf { it.isNotBlank() } ?: TerminalExtraKeys.labelOf(key)

    fun testTagSuffix(): String = when (key.uppercase()) {
        "ESC" -> "esc"
        "/" -> "slash"
        "-" -> "dash"
        "HOME" -> "home"
        "UP" -> "up"
        "END" -> "end"
        "PGUP" -> "pgup"
        "TAB" -> "tab"
        "CTRL" -> "ctrl"
        "ALT" -> "alt"
        "SHIFT" -> "shift"
        "LEFT" -> "left"
        "DOWN" -> "down"
        "RIGHT" -> "right"
        "PGDN" -> "pgdn"
        else -> key.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifEmpty { "custom" }
    }
}

enum class SessionShortcutAction(val propKey: String, val label: String) {
    CREATE_SESSION("shortcut.create-session", "New session"),
    NEXT_SESSION("shortcut.next-session", "Next session"),
    PREVIOUS_SESSION("shortcut.previous-session", "Previous session"),
    RENAME_SESSION("shortcut.rename-session", "Rename session")
}

data class SessionShortcut(
    val action: SessionShortcutAction,
    val combo: String // e.g. "ctrl+t", "ctrl+n", "ctrl+p"
)

/**
 * Serializer, parser, keycode mapper, and `termux.properties` importer for customizable
 * terminal extra keys, swipe-up popups, macros, and hardware keyboard session shortcuts.
 */
object TerminalExtraKeys {

    val DEFAULT_ROWS: List<List<ExtraKeySpec>> = listOf(
        listOf(
            ExtraKeySpec("ESC"),
            ExtraKeySpec("/"),
            ExtraKeySpec("-", popup = ExtraKeySpec("|")),
            ExtraKeySpec("HOME"),
            ExtraKeySpec("UP"),
            ExtraKeySpec("END"),
            ExtraKeySpec("PGUP")
        ),
        listOf(
            ExtraKeySpec("TAB"),
            ExtraKeySpec("CTRL"),
            ExtraKeySpec("ALT"),
            ExtraKeySpec("LEFT"),
            ExtraKeySpec("DOWN"),
            ExtraKeySpec("RIGHT"),
            ExtraKeySpec("PGDN")
        )
    )

    val DEFAULT_SHORTCUTS: List<SessionShortcut> = listOf(
        SessionShortcut(SessionShortcutAction.CREATE_SESSION, "ctrl+t"),
        SessionShortcut(SessionShortcutAction.NEXT_SESSION, "ctrl+2"),
        SessionShortcut(SessionShortcutAction.PREVIOUS_SESSION, "ctrl+1"),
        SessionShortcut(SessionShortcutAction.RENAME_SESSION, "ctrl+r")
    )

    data class Imported(
        val rows: List<List<ExtraKeySpec>>,
        val shortcuts: List<SessionShortcut>
    )

    val KEY_GROUPS: List<Pair<String, List<String>>> = listOf(
        "Modifiers & Actions" to listOf("CTRL", "ALT", "SHIFT", "FN", "DRAWER", "KEYBOARD", "PASTE"),
        "Navigation" to listOf("ESC", "TAB", "HOME", "END", "PGUP", "PGDN", "UP", "DOWN", "LEFT", "RIGHT"),
        "Editing & Control" to listOf("ENTER", "BKSP", "DEL", "INS", "SPACE"),
        "Symbols" to listOf("/", "-", "|", "~", "$", "&", "_", "\\", "\"", "'", ";", ":", "<", ">", "{", "}", "[", "]"),
        "Function Keys" to listOf("F1", "F2", "F3", "F4", "F5", "F6", "F7", "F8", "F9", "F10", "F11", "F12")
    )

    fun labelOf(name: String): String = when (name.trim().uppercase()) {
        "UP" -> "↑"
        "DOWN" -> "↓"
        "LEFT" -> "←"
        "RIGHT" -> "→"
        "TAB" -> "↹"
        "ENTER" -> "⏎"
        "BKSP", "BACKSPACE" -> "⌫"
        "DEL", "DELETE" -> "⌦"
        "DRAWER" -> "☰"
        "KEYBOARD" -> "⌨"
        "PASTE" -> "⎘"
        "SPACE" -> "␣"
        else -> name
    }

    fun isModifier(name: String): Boolean = name.uppercase() in setOf("CTRL", "ALT", "SHIFT", "FN")
    fun isUiAction(name: String): Boolean = name.uppercase() in setOf("DRAWER", "KEYBOARD", "PASTE")

    fun keyCodeOf(name: String): Int? = when (name.trim().uppercase()) {
        "ESC", "ESCAPE" -> KeyEvent.KEYCODE_ESCAPE
        "TAB" -> KeyEvent.KEYCODE_TAB
        "HOME" -> KeyEvent.KEYCODE_MOVE_HOME
        "END" -> KeyEvent.KEYCODE_MOVE_END
        "PGUP", "PAGE_UP" -> KeyEvent.KEYCODE_PAGE_UP
        "PGDN", "PAGE_DOWN" -> KeyEvent.KEYCODE_PAGE_DOWN
        "UP", "DPAD_UP" -> KeyEvent.KEYCODE_DPAD_UP
        "DOWN", "DPAD_DOWN" -> KeyEvent.KEYCODE_DPAD_DOWN
        "LEFT", "DPAD_LEFT" -> KeyEvent.KEYCODE_DPAD_LEFT
        "RIGHT", "DPAD_RIGHT" -> KeyEvent.KEYCODE_DPAD_RIGHT
        "ENTER", "RETURN" -> KeyEvent.KEYCODE_ENTER
        "BKSP", "BACKSPACE" -> KeyEvent.KEYCODE_DEL
        "DEL", "DELETE" -> KeyEvent.KEYCODE_FORWARD_DEL
        "INS", "INSERT" -> KeyEvent.KEYCODE_INSERT
        "SPACE" -> KeyEvent.KEYCODE_SPACE
        "F1" -> KeyEvent.KEYCODE_F1
        "F2" -> KeyEvent.KEYCODE_F2
        "F3" -> KeyEvent.KEYCODE_F3
        "F4" -> KeyEvent.KEYCODE_F4
        "F5" -> KeyEvent.KEYCODE_F5
        "F6" -> KeyEvent.KEYCODE_F6
        "F7" -> KeyEvent.KEYCODE_F7
        "F8" -> KeyEvent.KEYCODE_F8
        "F9" -> KeyEvent.KEYCODE_F9
        "F10" -> KeyEvent.KEYCODE_F10
        "F11" -> KeyEvent.KEYCODE_F11
        "F12" -> KeyEvent.KEYCODE_F12
        else -> null
    }

    fun modifierBits(ctrl: Boolean, alt: Boolean, shift: Boolean): Int {
        var mod = 0
        if (ctrl) mod = mod or KeyHandler.KEYMOD_CTRL
        if (alt) mod = mod or KeyHandler.KEYMOD_ALT
        if (shift) mod = mod or KeyHandler.KEYMOD_SHIFT
        return mod
    }

    private fun keyCodeLabel(keyCode: Int): String = when (keyCode) {
        in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z -> ('a' + (keyCode - KeyEvent.KEYCODE_A)).toString()
        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> ('0' + (keyCode - KeyEvent.KEYCODE_0)).toString()
        KeyEvent.KEYCODE_TAB -> "tab"
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> "enter"
        KeyEvent.KEYCODE_SPACE -> "space"
        KeyEvent.KEYCODE_ESCAPE -> "escape"
        KeyEvent.KEYCODE_DPAD_UP -> "up"
        KeyEvent.KEYCODE_DPAD_DOWN -> "down"
        KeyEvent.KEYCODE_DPAD_LEFT -> "left"
        KeyEvent.KEYCODE_DPAD_RIGHT -> "right"
        KeyEvent.KEYCODE_PAGE_UP -> "page_up"
        KeyEvent.KEYCODE_PAGE_DOWN -> "page_down"
        KeyEvent.KEYCODE_MOVE_HOME -> "home"
        KeyEvent.KEYCODE_MOVE_END -> "end"
        KeyEvent.KEYCODE_DEL -> "del"
        KeyEvent.KEYCODE_MINUS -> "-"
        KeyEvent.KEYCODE_EQUALS -> "="
        KeyEvent.KEYCODE_SLASH -> "/"
        KeyEvent.KEYCODE_COMMA -> ","
        KeyEvent.KEYCODE_PERIOD -> "."
        KeyEvent.KEYCODE_LEFT_BRACKET -> "["
        KeyEvent.KEYCODE_RIGHT_BRACKET -> "]"
        else -> KeyEvent.keyCodeToString(keyCode).removePrefix("KEYCODE_").lowercase()
    }

    /** Matches a key press + ctrl/alt state against configured session shortcuts. */
    fun matchShortcut(
        shortcuts: List<SessionShortcut>,
        keyCode: Int,
        ctrl: Boolean,
        alt: Boolean,
        shift: Boolean = false
    ): SessionShortcutAction? {
        val label = keyCodeLabel(keyCode)
        for (sc in shortcuts) {
            val parts = sc.combo.lowercase().split('+').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            val needCtrl = "ctrl" in parts || "control" in parts
            val needAlt = "alt" in parts
            val needShift = "shift" in parts
            val rawToken = parts.firstOrNull { it !in setOf("ctrl", "control", "alt", "shift") } ?: continue
            val keyToken = when (rawToken) {
                "esc" -> "escape"
                "pgup" -> "page_up"
                "pgdn" -> "page_down"
                "return" -> "enter"
                "dpad_up" -> "up"
                "dpad_down" -> "down"
                "dpad_left" -> "left"
                "dpad_right" -> "right"
                else -> rawToken
            }
            if (needCtrl == ctrl && needAlt == alt && (!needShift || shift) && keyToken == label) {
                return sc.action
            }
        }
        return null
    }

    fun encodeRows(rows: List<List<ExtraKeySpec>>): String {
        val root = JSONArray()
        rows.forEach { row ->
            val arr = JSONArray()
            row.forEach { spec -> arr.put(encodeSpec(spec)) }
            root.put(arr)
        }
        return root.toString()
    }

    private fun encodeSpec(s: ExtraKeySpec): JSONObject = JSONObject().apply {
        put("key", s.key)
        s.display?.let { put("display", it) }
        if (s.macro) put("macro", true)
        s.popup?.let { put("popup", encodeSpec(it)) }
    }

    fun parseRows(raw: String?): List<List<ExtraKeySpec>> {
        if (raw.isNullOrBlank()) return DEFAULT_ROWS
        return runCatching {
            val arr = JSONArray(raw)
            val rows = mutableListOf<List<ExtraKeySpec>>()
            for (r in 0 until arr.length()) {
                val rowArr = arr.optJSONArray(r) ?: continue
                val keys = mutableListOf<ExtraKeySpec>()
                for (c in 0 until rowArr.length()) {
                    parseElement(rowArr.opt(c))?.let { keys += it }
                }
                if (keys.isNotEmpty()) rows += keys
            }
            rows.ifEmpty { DEFAULT_ROWS }
        }.getOrDefault(DEFAULT_ROWS)
    }

    private fun parseElement(el: Any?): ExtraKeySpec? = when (el) {
        is String -> ExtraKeySpec(el)
        is JSONObject -> {
            val key = el.optString("key").takeIf { it.isNotBlank() } ?: return null
            val display = el.optString("display").takeIf { it.isNotBlank() }
            val macro = el.optBoolean("macro", false)
            val popupObj = el.opt("popup")?.let { parseElement(it) }
            ExtraKeySpec(key = key, popup = popupObj, display = display, macro = macro)
        }
        else -> null
    }

    fun encodeShortcuts(shortcuts: List<SessionShortcut>): String {
        val arr = JSONArray()
        shortcuts.forEach { s ->
            arr.put(JSONObject().apply {
                put("action", s.action.name)
                put("combo", s.combo)
            })
        }
        return arr.toString()
    }

    fun parseShortcuts(raw: String?): List<SessionShortcut> {
        if (raw.isNullOrBlank()) return DEFAULT_SHORTCUTS
        return runCatching {
            val arr = JSONArray(raw)
            val list = mutableListOf<SessionShortcut>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val act = SessionShortcutAction.entries.firstOrNull { it.name == obj.optString("action") } ?: continue
                val combo = obj.optString("combo").trim()
                if (combo.isNotEmpty()) list += SessionShortcut(act, combo)
            }
            list.ifEmpty { DEFAULT_SHORTCUTS }
        }.getOrDefault(DEFAULT_SHORTCUTS)
    }

    /**
     * Parses `termux.properties` text or a raw `extra-keys = [[...]]` JSON array plus optional
     * `shortcut.*` bindings.
     */
    fun importText(text: String): Imported {
        val trimmed = text.trim()
        require(trimmed.isNotBlank()) { "Nothing to import" }

        val shortcuts = mutableListOf<SessionShortcut>()
        val extraKeysBlock = StringBuilder()
        var collectingExtra = false

        for (rawLine in trimmed.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            if (line.startsWith("extra-keys") && line.contains("=")) {
                collectingExtra = true
                extraKeysBlock.append(line.substringAfter("=").trim().removeSuffix("\\"))
                if (!line.endsWith("\\")) collectingExtra = false
                continue
            }
            if (collectingExtra) {
                extraKeysBlock.append(line.removeSuffix("\\"))
                if (!line.endsWith("\\")) collectingExtra = false
                continue
            }
            if (line.startsWith("shortcut.") && line.contains("=")) {
                val prop = line.substringBefore("=").trim()
                val combo = line.substringAfter("=").trim().lowercase()
                SessionShortcutAction.entries.firstOrNull { it.propKey == prop }?.let { act ->
                    if (combo.isNotBlank()) shortcuts += SessionShortcut(act, combo)
                }
            }
        }

        val jsonCandidate = extraKeysBlock.toString().trim().ifEmpty { trimmed }
        val normalizedJson = if (jsonCandidate.contains('\'') && !jsonCandidate.contains('"')) {
            jsonCandidate.replace('\'', '"')
        } else {
            jsonCandidate
        }
        val rows = if (normalizedJson.startsWith("[")) {
            val arr = JSONArray(normalizedJson)
            if (arr.length() > 0 && arr.opt(0) !is JSONArray) {
                listOf((0 until arr.length()).mapNotNull { parseElement(arr.opt(it)) })
            } else {
                parseRows(normalizedJson)
            }
        } else {
            error("Expected extra-keys = [[...]] or JSON array")
        }
        require(rows.isNotEmpty() && rows.any { it.isNotEmpty() }) { "No keys found in input" }
        return Imported(rows = rows, shortcuts = shortcuts.ifEmpty { DEFAULT_SHORTCUTS })
    }
}
