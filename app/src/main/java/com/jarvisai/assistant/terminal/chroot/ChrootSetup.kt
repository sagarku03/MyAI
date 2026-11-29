package com.jarvisai.assistant.terminal.chroot

import android.content.Context
import com.jarvisai.assistant.data.preferences.AuthPreferences
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import java.io.File
import java.io.InputStream

/**
 * Helpers shared by feature managers (REA, Android Dev, X11 Desktop, Device Access)
 * when the phone's active runtime is a rooted Ubuntu chroot.
 */
object ChrootSetup {
    const val OPT = "/opt/agentra"
    private const val PID_FILE = ".setup.pid"

    fun shareDir(name: String): String = "$OPT/share/$name"

    fun install(): ChrootInstall? =
        if (AuthPreferences.currentRemoteMode || !ChrootManager.isActiveNow()) null
        else ChrootManager.activeInstallNow()

    private fun quote(text: String): String = "'" + text.replace("'", "'\\''") + "'"

    private fun execArgs(install: ChrootInstall, asUser: Boolean, script: String): List<String> =
        listOf("exec", "--root", install.path) +
            (if (asUser) listOf("--user", install.user) else listOf("--as-root")) +
            listOf("--term", "dumb", "--cmd", ChrootManager.b64(script))

    /** Copies [names] from [srcDir] on the phone into [targetDir] inside the chroot (as root). */
    suspend fun copyIn(
        context: Context,
        install: ChrootInstall,
        srcDir: File,
        names: List<String>,
        targetDir: String,
        isExec: (String) -> Boolean = { it.endsWith(".sh") }
    ): ChrootManager.SuResult {
        val valid = names.filter { name ->
            name.isNotBlank() && !name.contains('/') && !name.contains('\\') && File(srcDir, name).isFile
        }.distinct()
        val chmods = valid.filter(isExec).joinToString(" ") { quote("$targetDir/$it") }
        val script = buildString {
            appendLine("set -e")
            appendLine("mkdir -p ${quote(targetDir)}")
            appendLine("tar -xf - -C ${quote(targetDir)}")
            if (chmods.isNotBlank()) appendLine("chmod 755 $chmods")
        }
        return ChrootManager.runCtl(
            context,
            execArgs(install, asUser = false, script = script),
            stdin = { out ->
                TarArchiveOutputStream(out).use { tar ->
                    tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                    valid.forEach { name ->
                        val file = File(srcDir, name)
                        val entry = TarArchiveEntry(file, name)
                        entry.mode = if (isExec(name)) 0b111_101_101 else 0b110_100_100
                        tar.putArchiveEntry(entry)
                        file.inputStream().use { it.copyTo(tar) }
                        tar.closeArchiveEntry()
                    }
                    tar.finish()
                }
            },
            timeoutMs = 120_000L
        )
    }

    /** Runs [script] inside [dir] of the chroot as root, recording its PID for [stopScript]. */
    suspend fun runScript(
        context: Context,
        install: ChrootInstall,
        dir: String,
        script: String,
        args: List<String>,
        timeoutMs: Long = 3_600_000L,
        onLine: ((String) -> Unit)? = null
    ): ChrootManager.SuResult {
        val qArgs = args.joinToString(" ") { quote(it) }
        val command = "set -e\n" +
            "cd ${quote(dir)}\n" +
            "echo \$\$ > ${quote("$dir/$PID_FILE")}\n" +
            "trap 'rm -f ${quote("$dir/$PID_FILE")}' EXIT\n" +
            "exec bash ${quote("$dir/$script")} $qArgs < /dev/null"
        return ChrootManager.runCtl(
            context,
            execArgs(install, asUser = false, script = command),
            onLine = onLine,
            timeoutMs = timeoutMs
        )
    }

    /** Stops the process tree started by [runScript] inside [dir]. */
    suspend fun stopScript(
        context: Context,
        install: ChrootInstall,
        dir: String
    ): ChrootManager.SuResult {
        val pf = quote("$dir/$PID_FILE")
        val bash = """
pid=${'$'}(cat $pf 2>/dev/null || true)
rm -f $pf
[ -n "${'$'}pid" ] || exit 0
kill_tree() {
    for c in ${'$'}(pgrep -P "${'$'}1" 2>/dev/null || true); do
        kill_tree "${'$'}c"
    done
    kill -TERM "${'$'}1" 2>/dev/null || true
}
kill_tree "${'$'}pid"
sleep 1
kill -KILL "${'$'}pid" 2>/dev/null || true
""".trimIndent()
        return ChrootManager.runCtl(
            context,
            execArgs(install, asUser = false, script = "exec /bin/bash -c ${quote(bash)} < /dev/null"),
            timeoutMs = 30_000L
        )
    }

    /** Runs `<dir>/<script> status` inside the chroot and parses `KEY=VALUE` lines, or null if unavailable. */
    suspend fun status(
        context: Context,
        install: ChrootInstall,
        dir: String,
        script: String
    ): Map<String, String>? {
        val target = "$dir/$script"
        val command = "[ -f ${quote(target)} ] || exit 3; exec bash ${quote(target)} status < /dev/null"
        val r = ChrootManager.runCtl(context, execArgs(install, asUser = false, script = command), timeoutMs = 30_000L)
        if (!r.ok) return null
        return r.values().takeIf { it.isNotEmpty() }
    }

    suspend fun asUser(
        context: Context,
        install: ChrootInstall,
        command: String,
        stdin: ByteArray? = null,
        timeoutMs: Long = 60_000L,
        onLine: ((String) -> Unit)? = null
    ): ChrootManager.SuResult =
        ChrootManager.runCtl(
            context,
            execArgs(install, asUser = true, script = command),
            stdin = stdin?.let { bytes -> { out -> out.write(bytes) } },
            onLine = onLine,
            timeoutMs = timeoutMs
        )

    suspend fun asRoot(
        context: Context,
        install: ChrootInstall,
        command: String,
        timeoutMs: Long = 60_000L,
        onLine: ((String) -> Unit)? = null
    ): ChrootManager.SuResult =
        ChrootManager.runCtl(
            context,
            execArgs(install, asUser = false, script = command),
            onLine = onLine,
            timeoutMs = timeoutMs
        )

    suspend fun streamAsRoot(
        context: Context,
        install: ChrootInstall,
        command: String,
        consumer: (InputStream) -> Unit
    ): ChrootManager.SuResult =
        ChrootManager.streamAsRoot(context, install, command, consumer)
}
