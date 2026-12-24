package `in`.pranavakshit.easyssh.data

import java.util.UUID

enum class AuthMethod {
    PASSWORD,
    PRIVATE_KEY
}

enum class EnvTag {
    PROD,
    STAGING,
    DEV
}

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
    val envTag: EnvTag = EnvTag.DEV,
    val notes: String = "",
    val jumpHostId: String? = null,
    val useSudoForOps: Boolean = false,
    val macAddress: String? = null,
    val keepXrdpRunning: Boolean = false,
    val lastConnected: Long = 0L,
    val updatedAt: Long = System.currentTimeMillis(),
    val deleted: Boolean = false,
    val deletedAt: Long = 0L,
    val purged: Boolean = false
)
