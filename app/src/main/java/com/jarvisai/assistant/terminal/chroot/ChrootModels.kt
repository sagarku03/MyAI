package com.jarvisai.assistant.terminal.chroot

import org.json.JSONArray
import org.json.JSONObject

enum class ChrootNsMode(val value: String, val label: String) {
    PRIVATE("private", "Private (only Agentra)"),
    GLOBAL("global", "Global (whole phone)");

    companion object {
        fun of(v: String?) = if (v == "global") GLOBAL else PRIVATE
    }
}

enum class ChrootDnsMode(val value: String) {
    AUTO("auto"),
    CUSTOM("custom");

    companion object {
        fun of(v: String?) = if (v == "custom") CUSTOM else AUTO
    }
}

enum class ChrootExitBehavior(val label: String, val description: String) {
    KEEP_RUNNING("Keep running", "The bridge and background work keep running until Android stops them or you tap Stop."),
    STOP_BRIDGE("Stop bridge, keep chroot", "Stops Agentra's bridge and its agents. Services you started inside Ubuntu keep running."),
    STOP_ALL("Stop everything", "Stops every process in the chroot and unmounts it when you exit Agentra.")
}

/** A folder from Android shared into a folder inside the chroot (`BINDS` in .agentra/chroot.conf). */
data class ChrootBind(val source: String, val target: String, val readOnly: Boolean = false)

/** Settings saved in the rootfs itself (.agentra/chroot.conf), read by chrootctl.sh. */
data class ChrootConfig(
    val nsMode: ChrootNsMode = ChrootNsMode.PRIVATE,
    val mountSdcard: Boolean = true,
    val sdcardReadOnly: Boolean = false,
    val mountStorage: Boolean = true,
    val shmMb: Int = 256,
    val dnsMode: ChrootDnsMode = ChrootDnsMode.AUTO,
    val customDns: List<String> = emptyList(),
    val binds: List<ChrootBind> = emptyList()
) {
    fun toConf(): String = buildString {
        appendLine("NS_MODE=${nsMode.value}")
        appendLine("SDCARD=${if (mountSdcard) 1 else 0}")
        appendLine("SDCARD_RO=${if (sdcardReadOnly) 1 else 0}")
        appendLine("STORAGE=${if (mountStorage) 1 else 0}")
        appendLine("SHM_MB=${shmMb.coerceIn(16, 8192)}")
        appendLine("DNS_MODE=${dnsMode.value}")
        appendLine("DNS_CUSTOM=${customDns.filter { ChrootManager.isDnsServer(it) }.joinToString(",")}")
        val cleanBinds = binds.filter { ChrootManager.isBindSource(it.source) && ChrootManager.bindTargetProblem(it.target, null) == null }
        appendLine("BINDS=${cleanBinds.joinToString(";") { "${it.source.trimEnd('/')}|${it.target.trimEnd('/')}|${if (it.readOnly) "ro" else "rw"}" }}")
    }

    companion object {
        fun parse(values: Map<String, String>) = ChrootConfig(
            nsMode = ChrootNsMode.of(values["NS_MODE"]),
            mountSdcard = values["SDCARD"] != "0",
            sdcardReadOnly = values["SDCARD_RO"] == "1",
            mountStorage = values["STORAGE"] != "0",
            shmMb = values["SHM_MB"]?.toIntOrNull()?.coerceIn(16, 8192) ?: 256,
            dnsMode = ChrootDnsMode.of(values["DNS_MODE"]),
            customDns = values["DNS_CUSTOM"].orEmpty().split(',').map { it.trim() }.filter { ChrootManager.isDnsServer(it) },
            binds = values["BINDS"].orEmpty().split(';').mapNotNull { entry ->
                val parts = entry.split('|')
                if (parts.size < 2 || parts[0].isBlank() || parts[1].isBlank()) null
                else ChrootBind(parts[0], parts[1], parts.getOrNull(2) == "ro")
            }
        )
    }
}

/** An installed rootfs Agentra knows about. */
data class ChrootInstall(
    val path: String,
    val name: String,
    val os: String = "Ubuntu",
    val arch: String = ChrootManager.defaultArch(),
    val user: String = "ubuntu",
    /** The normal user's uid inside the chroot: Agentra's own uid; -1 when unknown (legacy install). */
    val uid: Int = -1,
    val source: String = "",
    val createdAt: Long = 0L,
    /** No Agentra manifest yet: installed by an earlier version (or another tool) and not adopted. */
    val legacy: Boolean = false
) {
    val id: String get() = path

    fun toJson(): JSONObject = JSONObject()
        .put("path", path).put("name", name).put("os", os).put("arch", arch).put("user", user).put("uid", uid)
        .put("source", source).put("createdAt", createdAt).put("legacy", legacy)

    /** .agentra/manifest */
    fun toManifest(): String = buildString {
        appendLine("AGENTRA_MANIFEST=1")
        appendLine("NAME=$name")
        appendLine("OS=${os.replace('\n', ' ')}")
        appendLine("ARCH=$arch")
        appendLine("USER=$user")
        appendLine("UID=$uid")
        appendLine("SOURCE=${source.replace('\n', ' ')}")
        appendLine("CREATED=$createdAt")
    }

    companion object {
        fun fromJson(o: JSONObject) = ChrootInstall(
            path = o.optString("path"),
            name = o.optString("name"),
            os = o.optString("os", "Ubuntu"),
            arch = o.optString("arch", ChrootManager.defaultArch()),
            user = o.optString("user", "ubuntu"),
            uid = o.optInt("uid", -1),
            source = o.optString("source"),
            createdAt = o.optLong("createdAt"),
            legacy = o.optBoolean("legacy")
        )

        fun listToJson(list: List<ChrootInstall>): String = JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()

        fun listFromJson(text: String?): List<ChrootInstall> = try {
            val a = JSONArray(text ?: "[]")
            (0 until a.length()).map { fromJson(a.getJSONObject(it)) }.filter { it.path.isNotBlank() }
        } catch (_: Exception) {
            emptyList()
        }
    }
}

/** A rootfs found on the phone by `chrootctl scan`. */
data class ChrootFound(
    val path: String,
    val os: String,
    val arch: String,
    val manifest: Map<String, String>,
    val legacyUser: String?,
    /** Processes run inside it. */
    val running: Boolean,
    /** Something is mounted in it (with nothing running: leftover mounts from another launcher). */
    val mounted: Boolean = running,
    val processes: Int = 0,
    /** It carries its own settings (.agentra/chroot.conf): an Agentra/AntiGem install or backup. */
    val hasConf: Boolean = false
) {
    val hasManifest: Boolean get() = manifest["AGENTRA_MANIFEST"] == "1" || manifest["ANTIGEM_MANIFEST"] == "1"

    fun toInstall(): ChrootInstall = ChrootInstall(
        path = path,
        name = manifest["NAME"] ?: path.substringAfterLast('/'),
        os = manifest["OS"]?.takeIf { it.isNotBlank() } ?: os,
        arch = manifest["ARCH"]?.takeIf { it.isNotBlank() } ?: arch,
        user = manifest["USER"]?.takeIf { it.isNotBlank() } ?: legacyUser ?: "ubuntu",
        uid = manifest["UID"]?.toIntOrNull() ?: -1,
        source = manifest["SOURCE"] ?: "Found on this phone",
        createdAt = manifest["CREATED"]?.toLongOrNull() ?: 0L,
        legacy = !hasManifest
    )
}

/** What the root manager and the phone offer (`chrootctl probe`). */
data class ChrootProbe(
    val rootOk: Boolean,
    val rootManager: String?,
    val busybox: String?,
    val canPrivateNs: Boolean,
    val selinux: String?,
    val kernel: String?,
    val machine: String?,
    val error: String? = null
)

data class ChrootMount(val mountPoint: String, val fsType: String, val source: String, val options: String) {
    val readOnly: Boolean get() = options.split(',').contains("ro")
}

data class ChrootProcess(val pid: Int, val uid: Int, val command: String)

data class ChrootStatus(
    val running: Boolean,
    val nsMode: ChrootNsMode,
    val holderPid: Int?,
    val sinceEpochSec: Long?,
    val bridgePid: Int?,
    val processCount: Int,
    val mounts: List<ChrootMount>,
    val processes: List<ChrootProcess>,
    val config: ChrootConfig,
    val manifest: Map<String, String>,
    val error: String? = null,
    val path: String = ""
)

data class ChrootUsage(val totalKb: Long, val partsKb: Map<String, Long>)

/** A root task started from the chroot page (packages, repair, backup...): its live log. */
data class ChrootTask(
    val title: String,
    val lines: List<String> = emptyList(),
    val running: Boolean = true,
    val exitCode: Int? = null
)

typealias ChrootSuResult = ChrootManager.SuResult
