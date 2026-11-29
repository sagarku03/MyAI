package com.jarvisai.assistant.terminal

import android.os.Environment
import android.os.StatFs
import android.system.ErrnoException
import android.system.OsConstants
import java.io.File

/**
 * Checks available disk space before heavy component installs and translates ENOSPC failures.
 */
object StorageSpace {
    const val MARGIN_BYTES = 200L * 1024 * 1024

    fun freeBytes(dir: File): Long =
        runCatching { StatFs(dir.absolutePath).availableBytes }
            .recoverCatching { StatFs(Environment.getDataDirectory().absolutePath).availableBytes }
            .getOrDefault(-1L)

    fun shortage(dir: File, needed: Long, what: String, reclaimable: Long = 0L): String? {
        val free = freeBytes(dir)
        if (free < 0 || free + reclaimable >= needed) return null
        val have = free + reclaimable
        return "Not enough storage for $what: needs ${format(needed)}, have ${format(have)} (free up ${format(needed - have)})."
    }

    fun isOutOfSpace(e: Throwable?): Boolean = generateSequence(e) { it.cause }.take(8).any {
        (it is ErrnoException && it.errno == OsConstants.ENOSPC) || isOutOfSpaceLine(it.message)
    }

    fun isOutOfSpaceLine(line: String?): Boolean = line != null && (
        line.contains("ENOSPC") ||
            line.contains("No space left on device", ignoreCase = true) ||
            line.contains("You don't have enough free space", ignoreCase = true)
        )

    fun outOfSpaceMessage(what: String? = null): String =
        what?.let { "The phone ran out of storage while installing $it." }
            ?: "The phone ran out of storage."

    fun parseSize(label: String): Long {
        val m = Regex("([0-9]+(?:[.][0-9]+)?) *(KB|MB|GB)", RegexOption.IGNORE_CASE).find(label) ?: return 0L
        val unit = when (m.groupValues[2].uppercase()) {
            "GB" -> 1024.0 * 1024 * 1024
            "MB" -> 1024.0 * 1024
            else -> 1024.0
        }
        return (m.groupValues[1].toDouble() * unit).toLong()
    }

    fun format(bytes: Long): String = LocalEnvironmentManager.formatFileSize(bytes)
}
