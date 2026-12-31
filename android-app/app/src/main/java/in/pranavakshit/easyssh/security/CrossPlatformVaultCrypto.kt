package `in`.pranavakshit.easyssh.security

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.util.encoders.Base64
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

data class DerivedMasterKeys(val authKey: ByteArray, val kek: ByteArray)

data class VaultCipherBlob(val nonceB64: String, val ciphertextB64: String)

data class VaultKdfParams(
    val memoryKib: Int = 65_536,
    val iterations: Int = 3,
    val parallelism: Int = 4,
)

data class BackupFileEnvelope(
    val format: String = "easyssh-backup",
    val schemaVersion: Int = 1,
    val kdfParams: VaultKdfParams = VaultKdfParams(),
    val kdfSaltB64: String,
    val wrappedDek: VaultCipherBlob,
    val vault: VaultCipherBlob,
)

data class CloudWrappedMeta(
    val kdfParams: VaultKdfParams,
    val wrappedDek: VaultCipherBlob,
    val aad: String,
)

data class VaultSummary(
    val hash: String,
    val activeHosts: Int,
    val activeKeys: Int,
    val recycleBinCount: Int,
    val savedAtUtc: String?,
    val savedTzOffsetMinutes: Int?,
    val savedTzName: String?,
)

data class ConflictTimestampLines(
    val currentLocal: String,
    val originalSaved: String?,
)

/**
 * Exact Kotlin/BouncyCastle mirror of `easyssh-core::crypto` for cross-platform
 * Windows/Web/Android encrypted vault compatibility.
 */
object CrossPlatformVaultCrypto {
    private val HKDF_INFO_AUTH = "easyssh/v1/auth-key".toByteArray(Charsets.UTF_8)
    private val HKDF_INFO_KEK = "easyssh/v1/kek".toByteArray(Charsets.UTF_8)
    private val rng = SecureRandom()
    private val gson = Gson()

    fun generateSalt(): ByteArray = ByteArray(16).also { rng.nextBytes(it) }
    fun generateDek(): ByteArray = ByteArray(32).also { rng.nextBytes(it) }

    fun deriveMasterKeys(
        email: String,
        password: String,
        salt: ByteArray,
        memoryKib: Int = 65_536,
        iterations: Int = 3,
        parallelism: Int = 4,
    ): DerivedMasterKeys {
        val normEmail = email.trim().lowercase()
        val ikm = "$normEmail:$password".toByteArray(Charsets.UTF_8)
        val root = ByteArray(32)
        try {
            val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withSalt(salt)
                .withMemoryAsKB(memoryKib)
                .withIterations(iterations)
                .withParallelism(parallelism)
                .build()
            val gen = Argon2BytesGenerator()
            gen.init(params)
            gen.generateBytes(ikm, root)

            val authKey = hkdfExpand(root, salt, HKDF_INFO_AUTH, 32)
            val kek = hkdfExpand(root, salt, HKDF_INFO_KEK, 32)
            return DerivedMasterKeys(authKey, kek)
        } finally {
            ikm.fill(0)
            root.fill(0)
        }
    }

    private fun hkdfExpand(ikm: ByteArray, salt: ByteArray, info: ByteArray, outLen: Int): ByteArray {
        val hkdf = HKDFBytesGenerator(SHA256Digest())
        hkdf.init(HKDFParameters(ikm, salt, info))
        val out = ByteArray(outLen)
        hkdf.generateBytes(out, 0, outLen)
        return out
    }

    fun encryptAead(key: ByteArray, plaintext: ByteArray, aad: ByteArray): VaultCipherBlob {
        val nonce = ByteArray(12).also { rng.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad)
        val ct = cipher.doFinal(plaintext)
        return VaultCipherBlob(
            nonceB64 = Base64.toBase64String(nonce),
            ciphertextB64 = Base64.toBase64String(ct),
        )
    }

    fun decryptAead(key: ByteArray, nonceB64: String, ciphertextB64: String, aad: ByteArray): ByteArray {
        val nonce = Base64.decode(nonceB64)
        val ct = Base64.decode(ciphertextB64)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(ct)
    }

    fun exportEncryptedBackupJson(plaintextJson: String, password: String): String {
        val params = VaultKdfParams()
        val salt = generateSalt()
        val keys = deriveMasterKeys("offline-backup", password, salt, params.memoryKib, params.iterations, params.parallelism)
        val dek = generateDek()
        try {
            val wrapped = encryptAead(keys.kek, dek, "easyssh-backup-dek-v1".toByteArray(Charsets.UTF_8))
            val vault = encryptAead(dek, plaintextJson.toByteArray(Charsets.UTF_8), "easyssh-backup-vault-v1".toByteArray(Charsets.UTF_8))
            val env = BackupFileEnvelope(
                kdfParams = params,
                kdfSaltB64 = Base64.toBase64String(salt),
                wrappedDek = wrapped,
                vault = vault,
            )
            return gson.toJson(env)
        } finally {
            keys.kek.fill(0)
            keys.authKey.fill(0)
            dek.fill(0)
        }
    }

    fun importEncryptedBackupJson(envelopeJson: String, password: String): String {
        val env = gson.fromJson(envelopeJson, BackupFileEnvelope::class.java)
            ?: throw IllegalArgumentException("Invalid .easyssh backup file")
        require(env.format == "easyssh-backup") { "Not a valid EasySSH (.easyssh) backup file" }
        val salt = Base64.decode(env.kdfSaltB64)
        val keys = deriveMasterKeys("offline-backup", password, salt, env.kdfParams.memoryKib, env.kdfParams.iterations, env.kdfParams.parallelism)
        try {
            val dek = decryptAead(keys.kek, env.wrappedDek.nonceB64, env.wrappedDek.ciphertextB64, "easyssh-backup-dek-v1".toByteArray(Charsets.UTF_8))
            try {
                val pt = decryptAead(dek, env.vault.nonceB64, env.vault.ciphertextB64, "easyssh-backup-vault-v1".toByteArray(Charsets.UTF_8))
                return String(pt, Charsets.UTF_8)
            } finally {
                dek.fill(0)
            }
        } finally {
            keys.kek.fill(0)
            keys.authKey.fill(0)
        }
    }

    fun buildCloudPushBodyJson(
        plaintextJson: String,
        email: String,
        password: String,
        expectedVersion: Long,
        recoveryMode: String,
    ): String {
        val params = VaultKdfParams()
        val salt = generateSalt()
        val keys = deriveMasterKeys(email, password, salt, params.memoryKib, params.iterations, params.parallelism)
        val dek = generateDek()
        val aadStr = "${email.trim().lowercase()}:v${expectedVersion + 1}:s1"
        val aad = aadStr.toByteArray(Charsets.UTF_8)
        try {
            val wrapped = encryptAead(keys.kek, dek, aad)
            val encVault = encryptAead(dek, plaintextJson.toByteArray(Charsets.UTF_8), aad)
            val metaJson = gson.toJson(CloudWrappedMeta(params, wrapped, aadStr))
            val body = mapOf(
                "expectedVersion" to expectedVersion,
                "ciphertextB64" to encVault.ciphertextB64,
                "nonceB64" to encVault.nonceB64,
                "kdfSaltB64" to Base64.toBase64String(salt),
                "clientWrappedDekB64" to Base64.toBase64String(metaJson.toByteArray(Charsets.UTF_8)),
                "dekForEasyRecoveryB64" to if (recoveryMode == "easy_recovery") Base64.toBase64String(dek) else null,
            )
            return gson.toJson(body)
        } finally {
            keys.kek.fill(0)
            keys.authKey.fill(0)
            dek.fill(0)
        }
    }

    fun decryptCloudPullJson(
        ciphertextB64: String,
        nonceB64: String,
        kdfSaltB64: String,
        clientWrappedDekB64: String,
        email: String,
        password: String,
    ): String {
        val salt = Base64.decode(kdfSaltB64)
        val metaJson = String(Base64.decode(clientWrappedDekB64), Charsets.UTF_8)
        val meta = gson.fromJson(metaJson, CloudWrappedMeta::class.java)
            ?: throw IllegalArgumentException("Corrupt cloud vault metadata")
        val keys = deriveMasterKeys(email, password, salt, meta.kdfParams.memoryKib, meta.kdfParams.iterations, meta.kdfParams.parallelism)
        val aad = meta.aad.toByteArray(Charsets.UTF_8)
        try {
            val dek = decryptAead(keys.kek, meta.wrappedDek.nonceB64, meta.wrappedDek.ciphertextB64, aad)
            try {
                val pt = decryptAead(dek, nonceB64, ciphertextB64, aad)
                return String(pt, Charsets.UTF_8)
            } finally {
                dek.fill(0)
            }
        } finally {
            keys.kek.fill(0)
            keys.authKey.fill(0)
        }
    }

    fun formatUtcIso(epochMs: Long): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(Date(epochMs))
    }

    fun parseUtcIsoMillis(iso: String?): Long? {
        if (iso.isNullOrBlank()) return null
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
        )
        val clean = iso.trim().replace(Regex("(\\.\\d{3})\\d+"), "$1")
        for (pat in patterns) {
            val sdf = SimpleDateFormat(pat, Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val parsed = runCatching { sdf.parse(clean)?.time }.getOrNull()
            if (parsed != null) return parsed
        }
        return null
    }

    fun currentTzOffsetMinutes(): Int = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000
    fun currentTzName(): String = TimeZone.getDefault().id

    private fun formatOffsetTag(offsetMins: Int): String {
        val sign = if (offsetMins >= 0) "+" else "-"
        val abs = kotlin.math.abs(offsetMins)
        val hh = (abs / 60).toString().padStart(2, '0')
        val mm = (abs % 60).toString().padStart(2, '0')
        return "UTC$sign$hh:$mm"
    }

    fun formatAtOffset(utcIso: String?, offsetMins: Int, label: String?): String {
        val ms = parseUtcIsoMillis(utcIso) ?: return utcIso ?: "Unknown time"
        val shifted = Date(ms + offsetMins * 60_000L)
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val tag = if (!label.isNullOrBlank()) "${formatOffsetTag(offsetMins)} · $label" else formatOffsetTag(offsetMins)
        return "${sdf.format(shifted)} ($tag)"
    }

    fun formatConflictTimestampLines(summary: VaultSummary): ConflictTimestampLines {
        val curOff = currentTzOffsetMinutes()
        val curTz = currentTzName()
        val currentLocal = formatAtOffset(summary.savedAtUtc, curOff, curTz)
        val origOff = summary.savedTzOffsetMinutes
        val origTz = summary.savedTzName
        val differs = (origOff != null && origOff != curOff) || (!origTz.isNullOrBlank() && origTz != curTz)
        val origLine = when {
            differs && origOff != null -> formatAtOffset(summary.savedAtUtc, origOff, origTz)
            differs && !origTz.isNullOrBlank() -> formatAtOffset(summary.savedAtUtc, curOff, origTz)
            else -> null
        }
        return ConflictTimestampLines(currentLocal, origLine)
    }

    private fun optNonEmpty(el: JsonElement?): String? =
        if (el == null || el.isJsonNull || !el.isJsonPrimitive) null
        else el.asString.takeIf { it.isNotEmpty() }

    private fun strOrDefault(obj: JsonObject, key: String, def: String = ""): String {
        val e = obj.get(key)
        return if (e == null || e.isJsonNull || !e.isJsonPrimitive) def else e.asString
    }

    private fun boolOrFalse(obj: JsonObject, key: String): Boolean {
        val e = obj.get(key)
        return e != null && !e.isJsonNull && e.isJsonPrimitive && runCatching { e.asBoolean }.getOrDefault(false)
    }

    private fun intOrDefault(obj: JsonObject, key: String, def: Int): Int {
        val e = obj.get(key)
        return if (e != null && !e.isJsonNull && e.isJsonPrimitive) runCatching { e.asInt }.getOrDefault(def) else def
    }

    private fun writeU32Be(out: ByteArrayOutputStream, v: Int) {
        out.write((v ushr 24) and 0xFF)
        out.write((v ushr 16) and 0xFF)
        out.write((v ushr 8) and 0xFF)
        out.write(v and 0xFF)
    }

    private fun writeOptStr(out: ByteArrayOutputStream, s: String?) {
        if (s == null) {
            out.write(0xFF)
            out.write(0xFF)
            out.write(0xFF)
            out.write(0xFF)
        } else {
            val bytes = s.toByteArray(Charsets.UTF_8)
            writeU32Be(out, bytes.size)
            out.write(bytes)
        }
    }

    fun computeCanonicalVaultHash(vaultJson: String): String {
        val root = JsonParser.parseString(vaultJson).asJsonObject
        val out = ByteArrayOutputStream()
        out.write("EASYSSH-VAULT-CANON-V1\u0000".toByteArray(Charsets.UTF_8))

        data class CP(
            val id: String,
            val deleted: Boolean,
            val purged: Boolean,
            val name: String,
            val host: String,
            val port: Int,
            val username: String,
            val authMethod: String,
            val group: String,
            val envTag: String,
            val notes: String,
            val jumpHostId: String?,
            val useSudoForOps: Boolean,
            val keyId: String?,
            val privateKeyPath: String,
            val macAddress: String?,
            val keepXrdpRunning: Boolean,
        )

        val purgedIds = HashSet<String>()
        val profiles = ArrayList<CP>()
        root.getAsJsonArray("profiles")?.forEach { el ->
            if (!el.isJsonObject) return@forEach
            val p = el.asJsonObject
            val id = optNonEmpty(p.get("id")) ?: return@forEach
            val purged = boolOrFalse(p, "purged")
            val deleted = boolOrFalse(p, "deleted") || purged
            if (purged) {
                purgedIds.add(id)
                profiles.add(CP(id, true, true, "", "", 22, "", "private_key", "", "dev", "", null, false, null, "", null, false))
            } else {
                profiles.add(
                    CP(
                        id = id,
                        deleted = deleted,
                        purged = false,
                        name = strOrDefault(p, "name"),
                        host = strOrDefault(p, "host"),
                        port = intOrDefault(p, "port", 22),
                        username = strOrDefault(p, "username"),
                        authMethod = strOrDefault(p, "authMethod", "private_key"),
                        group = strOrDefault(p, "group"),
                        envTag = strOrDefault(p, "envTag", "dev").lowercase(),
                        notes = strOrDefault(p, "notes"),
                        jumpHostId = optNonEmpty(p.get("jumpHostId")),
                        useSudoForOps = boolOrFalse(p, "useSudoForOps"),
                        keyId = optNonEmpty(p.get("keyId")),
                        privateKeyPath = strOrDefault(p, "privateKeyPath"),
                        macAddress = optNonEmpty(p.get("macAddress")),
                        keepXrdpRunning = boolOrFalse(p, "keepXrdpRunning"),
                    )
                )
            }
        }
        profiles.sortBy { it.id }
        writeU32Be(out, profiles.size)
        for (p in profiles) {
            writeOptStr(out, p.id)
            out.write(if (p.deleted) 1 else 0)
            out.write(if (p.purged) 1 else 0)
            writeOptStr(out, p.name)
            writeOptStr(out, p.host)
            writeU32Be(out, p.port)
            writeOptStr(out, p.username)
            writeOptStr(out, p.authMethod)
            writeOptStr(out, p.group)
            writeOptStr(out, p.envTag)
            writeOptStr(out, p.notes)
            writeOptStr(out, p.jumpHostId)
            out.write(if (p.useSudoForOps) 1 else 0)
            writeOptStr(out, p.keyId)
            writeOptStr(out, p.privateKeyPath)
            writeOptStr(out, p.macAddress)
            out.write(if (p.keepXrdpRunning) 1 else 0)
        }

        val secrets = ArrayList<Triple<String, String?, String?>>()
        val secEl = root.get("secrets")
        if (secEl != null && secEl.isJsonObject) {
            for ((pid, valEl) in secEl.asJsonObject.entrySet()) {
                if (pid in purgedIds || !valEl.isJsonObject) continue
                val obj = valEl.asJsonObject
                val pw = optNonEmpty(obj.get("password"))
                val pp = optNonEmpty(obj.get("passphrase"))
                if (pw != null || pp != null) secrets.add(Triple(pid, pw, pp))
            }
        } else if (secEl != null && secEl.isJsonArray) {
            for (valEl in secEl.asJsonArray) {
                if (!valEl.isJsonObject) continue
                val obj = valEl.asJsonObject
                val pid = optNonEmpty(obj.get("profileId")) ?: continue
                if (pid in purgedIds) continue
                val pw = optNonEmpty(obj.get("password"))
                val pp = optNonEmpty(obj.get("passphrase"))
                if (pw != null || pp != null) secrets.add(Triple(pid, pw, pp))
            }
        }
        secrets.sortBy { it.first }
        writeU32Be(out, secrets.size)
        for ((pid, pw, pp) in secrets) {
            writeOptStr(out, pid)
            writeOptStr(out, pw)
            writeOptStr(out, pp)
        }

        data class CK(
            val id: String,
            val deleted: Boolean,
            val purged: Boolean,
            val name: String,
            val keyType: String,
            val privatePem: String,
            val publicKey: String,
            val passphrase: String?,
        )
        val keys = ArrayList<CK>()
        root.getAsJsonArray("keys")?.forEach { el ->
            if (!el.isJsonObject) return@forEach
            val k = el.asJsonObject
            val id = optNonEmpty(k.get("id")) ?: return@forEach
            val purged = boolOrFalse(k, "purged")
            val deleted = boolOrFalse(k, "deleted") || purged
            if (purged) {
                keys.add(CK(id, true, true, "", "", "", "", null))
            } else {
                keys.add(
                    CK(
                        id = id,
                        deleted = deleted,
                        purged = false,
                        name = strOrDefault(k, "name"),
                        keyType = strOrDefault(k, "keyType"),
                        privatePem = strOrDefault(k, "privatePem"),
                        publicKey = strOrDefault(k, "publicKey"),
                        passphrase = optNonEmpty(k.get("passphrase")),
                    )
                )
            }
        }
        keys.sortBy { it.id }
        writeU32Be(out, keys.size)
        for (k in keys) {
            writeOptStr(out, k.id)
            out.write(if (k.deleted) 1 else 0)
            out.write(if (k.purged) 1 else 0)
            writeOptStr(out, k.name)
            writeOptStr(out, k.keyType)
            writeOptStr(out, k.privatePem)
            writeOptStr(out, k.publicKey)
            writeOptStr(out, k.passphrase)
        }

        // Append customEnvTags only when non-empty so v1.1.x vaults preserve identical hashes.
        val prefsObj = root.get("preferences")?.takeIf { it.isJsonObject }?.asJsonObject
        val tagMap = LinkedHashMap<String, String>()
        prefsObj?.getAsJsonArray("customEnvTags")?.forEach { el ->
            if (!el.isJsonObject) return@forEach
            val obj = el.asJsonObject
            val rawName = optNonEmpty(obj.get("name")) ?: return@forEach
            val normName = rawName.trim().replace(Regex("\\s+"), " ").lowercase()
            if (normName.isEmpty() || tagMap.containsKey(normName)) return@forEach
            val color = optNonEmpty(obj.get("color"))?.trim()?.lowercase() ?: "violet"
            tagMap[normName] = color
        }
        val sortedTags = tagMap.entries.sortedBy { it.key }
        if (sortedTags.isNotEmpty()) {
            out.write("EASYSSH-CUSTOM-TAGS-V1\u0000".toByteArray(Charsets.UTF_8))
            writeU32Be(out, sortedTags.size)
            for ((name, color) in sortedTags) {
                writeOptStr(out, name)
                writeOptStr(out, color)
            }
        }

        val digest = MessageDigest.getInstance("SHA-256").digest(out.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun summarizeVaultJson(vaultJson: String, fallbackUtc: String? = null): VaultSummary {
        val root = JsonParser.parseString(vaultJson).asJsonObject
        val hash = computeCanonicalVaultHash(vaultJson)
        var hosts = 0
        var recycle = 0
        root.getAsJsonArray("profiles")?.forEach { el ->
            val p = el.asJsonObject
            val purged = boolOrFalse(p, "purged")
            val deleted = boolOrFalse(p, "deleted")
            if (!purged && !deleted) hosts++ else if (deleted && !purged) recycle++
        }
        var keys = 0
        root.getAsJsonArray("keys")?.forEach { el ->
            val k = el.asJsonObject
            val purged = boolOrFalse(k, "purged")
            val deleted = boolOrFalse(k, "deleted")
            if (!purged && !deleted) keys++ else if (deleted && !purged) recycle++
        }
        val savedAtUtc = optNonEmpty(root.get("savedAtUtc"))
            ?: optNonEmpty(root.get("exportedAt"))
            ?: fallbackUtc
        val offsetEl = root.get("savedTzOffsetMinutes")
        val savedOffset = if (offsetEl != null && !offsetEl.isJsonNull && offsetEl.isJsonPrimitive) {
            runCatching { offsetEl.asInt }.getOrNull()
        } else null
        val savedTzName = optNonEmpty(root.get("savedTzName"))
        return VaultSummary(hash, hosts, keys, recycle, savedAtUtc, savedOffset, savedTzName)
    }
}
