package com.jarvisai.assistant.data.remote

import android.content.Context
import com.jarvisai.assistant.extension.BrowserExtension
import com.jarvisai.assistant.extension.BrowserExtensionManager
import com.jarvisai.assistant.ui.settings.SlashCommandMacro
import com.jarvisai.assistant.ui.settings.SlashCommandStore

/**
 * Turns `/plu:<plugin>[:<skill>]` and custom slash commands into instructions for the model when a message
 * is sent. Each expansion is wrapped in `<antigem-expansion command="...">...</antigem-expansion>`;
 * [collapse] restores the short typed form or strips [hidden] blocks for UI display.
 */
object PromptExpansion {
    private const val TAG = "antigem-expansion"
    private val TOKEN = Regex("(?<=^|\\s)/(plu:[A-Za-z0-9_-]+(?::[A-Za-z0-9._-]*)?|[A-Za-z0-9][A-Za-z0-9_-]{0,47})(?=\\s|$)")
    private val BLOCK = Regex("<$TAG command=\"([^\"]*)\">[\\s\\S]*?</$TAG>\\n*")
    private val ATTACHED_FILES = Regex("<attached-files>[\\s\\S]*?</attached-files>")

    @Volatile
    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun expand(text: String, context: Context? = appContext, jarvis: Boolean = false): String {
        if (!text.contains('/')) return text
        val ctx = context?.applicationContext ?: appContext
        val macros: List<SlashCommandMacro> = if (ctx != null) SlashCommandStore.loadMacros(ctx) else SlashCommandStore.DEFAULT_MACROS
        val out = StringBuilder()
        var last = 0
        for (match in TOKEN.findAll(text)) {
            if (match.range.first < last) continue
            val token = match.groupValues[1]
            if (token.startsWith("plu:")) {
                val parts = token.removePrefix("plu:").split(':')
                val skill = parts.getOrNull(1)?.ifBlank { null }
                val guide = pluginGuide(parts[0], skill) ?: continue
                out.append(text, last, match.range.first)
                    .append(block(if (skill == null) "/plu:${parts[0]}" else match.value, guide))
                last = match.range.last + 1
                continue
            }
            val egm = com.jarvisai.assistant.data.egm.EgmManager.command(token)
            if (egm != null) {
                val args = text.substring(match.range.last + 1).trim()
                out.append(text, last, match.range.first)
                    .append(block(if (args.isEmpty()) match.value else "${match.value} $args", com.jarvisai.assistant.data.egm.EgmManager.expansion(egm, args, jarvis)))
                return out.toString()
            }
            val macro = macros.firstOrNull { it.command.removePrefix("/").equals(token, ignoreCase = true) } ?: continue
            out.append(text, last, match.range.first)
            if (macro.template.contains("\$ARGUMENTS")) {
                val args = text.substring(match.range.last + 1).trim()
                val body = macro.template.replace("\$ARGUMENTS", args)
                out.append(block(if (args.isEmpty()) match.value else "${match.value} $args", body))
                return out.toString()
            }
            out.append(block(match.value, macro.template))
            last = match.range.last + 1
        }
        if (last == 0) return text
        return out.append(text, last, text.length).toString()
    }

    fun commandRanges(text: String, context: Context? = appContext): List<IntRange> {
        if (!text.contains('/')) return emptyList()
        val ctx = context?.applicationContext ?: appContext
        val macros = if (ctx != null) SlashCommandStore.loadMacros(ctx) else SlashCommandStore.DEFAULT_MACROS
        return TOKEN.findAll(text).filter { match ->
            val token = match.groupValues[1]
            if (token.startsWith("plu:")) enabledPlugin(token.removePrefix("plu:").substringBefore(':')) != null
            else com.jarvisai.assistant.data.egm.EgmManager.command(token) != null || macros.any { it.command.removePrefix("/").equals(token, ignoreCase = true) }
        }.map { it.range }.toList()
    }

    fun collapse(text: String): String =
        if (!text.contains("<$TAG ")) text else BLOCK.replace(text) { unescape(it.groupValues[1]) }.trimStart()

    fun cleanTitle(title: String): String {
        if (!title.contains("<$TAG") && !title.contains("<attached-files>")) return title
        return collapse(title)
            .replace(ATTACHED_FILES, "")
            .substringBefore("<$TAG")
            .substringBefore("<attached-files>")
            .trim()
    }

    private fun block(command: String, body: String) =
        "<$TAG command=\"${escape(command)}\">\n$body\n</$TAG>\n"

    /** Instructions for the model that the chat UI hides when rendered via [collapse]. */
    fun hidden(body: String): String = block("", body)

    /** [body] goes to the model, while [collapse] shows [label]. */
    fun labeled(label: String, body: String): String =
        block(label, body.replace("</$TAG>", "</$TAG\u2060>"))

    private fun enabledPlugin(id: String): BrowserExtension? =
        BrowserExtensionManager.extensions.value.firstOrNull { it.isEnabled && it.id.equals(id, ignoreCase = true) }

    private fun pluginGuide(pluginId: String, skillName: String?): String? {
        val plugin = enabledPlugin(pluginId) ?: return null
        val server = "extension_${plugin.id}"
        val lines = mutableListOf<String>()
        val skill = skillName?.let { name -> plugin.skills.firstOrNull { it.name == name } }
        if (skill != null) {
            val name = skill.name
            lines += "The user wants you to use the custom Agentra plugin \"${plugin.name}\" (id: ${plugin.id}) and its skill \"$name\"."
            lines += "- Read the skill file fully before acting: ${skill.path}"
            skill.detailDir?.let { lines += "- Its detail files are in $it/ — open them only when the skill refers to them." }
            lines += "- If you cannot read that file directly but have the MCP server \"$server\", inspect or run its extension tools instead."
        } else {
            lines += "The user wants you to use the custom Agentra plugin \"${plugin.name}\" (id: ${plugin.id})" +
                (if (plugin.description.isNotBlank()) ": ${plugin.description}" else ".")
            val skills = plugin.skills.map { it.name }
            val skillsDir = plugin.skills.firstOrNull()?.path?.substringBeforeLast('/')
            if (skillsDir != null) {
                lines += "- Its skills (guides) are in $skillsDir/: ${skills.take(30).joinToString(", ")}${if (skills.size > 30) ", ..." else ""}. Read the matching one before acting."
            }
        }
        lines += if (plugin.toolCount > 0 || plugin.tools.isNotEmpty()) {
            "- The plugin's tools come from MCP server \"$server\" (and /extension/${plugin.id})."
        } else {
            "- This plugin has no tools of its own: follow its instructions with your available tools."
        }
        return lines.joinToString("\n")
    }

    private fun escape(value: String) =
        value.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")

    private fun unescape(value: String) =
        value.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&amp;", "&")
}
