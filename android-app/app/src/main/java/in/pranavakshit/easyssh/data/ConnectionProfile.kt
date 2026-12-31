package `in`.pranavakshit.easyssh.data

import java.util.UUID

enum class AuthMethod {
    PASSWORD,
    PRIVATE_KEY
}

enum class CustomTagColor(val id: String, val darkHex: Long, val lightHex: Long, val label: String) {
    AQUA("aqua", 0xFF24C2B2, 0xFF0B7A70, "Aqua"),
    CYAN("cyan", 0xFF38C6F4, 0xFF0A7396, "Cyan"),
    BLUE("blue", 0xFF58A6FF, 0xFF0969DA, "Blue"),
    INDIGO("indigo", 0xFF7B88FF, 0xFF3D4CD6, "Indigo"),
    VIOLET("violet", 0xFFA371F7, 0xFF6E40C9, "Violet"),
    PLUM("plum", 0xFFC366F5, 0xFF872BC0, "Plum"),
    ORCHID("orchid", 0xFFDF5FD9, 0xFF9F259A, "Orchid"),
    PINK("pink", 0xFFF05FA4, 0xFFAD2268, "Pink");

    companion object {
        fun fromId(raw: String?): CustomTagColor =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: VIOLET
    }
}

data class CustomEnvTag(
    val name: String,
    val color: String = "violet",
)

object EnvTags {
    val BUILTINS = listOf("none", "dev", "staging", "prod")
    const val MAX_CUSTOM = 8

    fun normalizeTag(raw: String?): String {
        val clean = (raw ?: "none").trim().replace(Regex("\\s+"), " ").lowercase()
        return clean.ifEmpty { "none" }
    }

    fun normalizeCustomName(raw: String): String =
        raw.trim().replace(Regex("\\s+"), " ").lowercase()

    fun isValidCustomName(raw: String): Boolean {
        val n = normalizeCustomName(raw)
        return n.length in 1..24 && Regex("^[a-z0-9 _-]+$").matches(n) && n !in BUILTINS
    }

    fun isProd(envTag: String?): Boolean = normalizeTag(envTag) == "prod"

    fun displayOrNull(envTag: String?): String? {
        val n = normalizeTag(envTag)
        return if (n == "none") null else n.uppercase()
    }
}

data class RemoteDesktopPrefs(
    val protocol: String = "auto", // auto | rdp | vnc
    val defaultViewer: String = "builtin", // builtin | external
    val audio: Boolean = true,
    val mic: Boolean = false,
    val clipboard: Boolean = true,
    val driveShare: Boolean = false,
    val driveShareUri: String? = null,
    val dynamicResize: Boolean = true,
    val multiMon: Boolean = false,
    val viewOnly: Boolean = false,
    val quality: String = "balanced", // best | balanced | low
    val keepScreenAwake: Boolean = false,
    val orientation: String = "auto", // auto | landscape | portrait
)

data class ConnectionProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val host: String,
    val port: Int = 22,
    val username: String,
    val authMethod: AuthMethod = AuthMethod.PRIVATE_KEY,
    val keyId: String? = null,
    val keyFilePath: String = "",
    // Encrypted via Android Keystore (AES-256-GCM) before persistence
    val encryptedPassword: String = "",
    val encryptedPassphrase: String = "",
    // Legacy plaintext field retained strictly for 1-time migration -> wiped on save
    val passphrase: String? = null,
    val group: String = "",
    val envTag: String = "none",
    val notes: String = "",
    val jumpHostId: String? = null,
    val useSudoForOps: Boolean = false,
    val macAddress: String? = null,
    val keepXrdpRunning: Boolean = false,
    val remoteDesktop: RemoteDesktopPrefs = RemoteDesktopPrefs(),
    val lastConnected: Long = 0L,
    val updatedAt: Long = System.currentTimeMillis(),
    val deleted: Boolean = false,
    val deletedAt: Long = 0L,
    val purged: Boolean = false
) {
    val isProd: Boolean get() = EnvTags.isProd(envTag)
}
