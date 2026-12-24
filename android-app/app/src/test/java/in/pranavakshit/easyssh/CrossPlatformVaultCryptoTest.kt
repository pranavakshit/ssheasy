package `in`.pranavakshit.easyssh

import com.google.gson.JsonParser
import `in`.pranavakshit.easyssh.security.CrossPlatformVaultCrypto
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.util.Base64

class CrossPlatformVaultCryptoTest {
    @Test
    fun decryptsRustVaultVectorsByteForByte() {
        val candidates = listOf(
            File("../tests/vault_vectors.json"),
            File("../../tests/vault_vectors.json"),
            File("d:/Repositories/ssheasy/tests/vault_vectors.json"),
        )
        val vecFile = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate tests/vault_vectors.json")
        val json = JsonParser.parseString(vecFile.readText(Charsets.UTF_8)).asJsonObject

        val email = json.get("email").asString
        val password = json.get("password").asString
        val salt = Base64.getDecoder().decode(json.get("saltB64").asString)
        val aad = json.get("aadUtf8").asString.toByteArray(Charsets.UTF_8)
        val kdf = json.getAsJsonObject("kdfParams")

        val derived = CrossPlatformVaultCrypto.deriveMasterKeys(
            email = email,
            password = password,
            salt = salt,
            memoryKib = kdf.get("memoryKib").asInt,
            iterations = kdf.get("iterations").asInt,
            parallelism = kdf.get("parallelism").asInt,
        )

        val enc = Base64.getEncoder()
        assertEquals(json.get("expectedAuthKeyB64").asString, enc.encodeToString(derived.authKey))
        assertEquals(json.get("expectedKekB64").asString, enc.encodeToString(derived.kek))

        val wrappedDek = json.getAsJsonObject("wrappedDek")
        val dek = CrossPlatformVaultCrypto.decryptAead(
            key = derived.kek,
            nonceB64 = wrappedDek.get("nonceB64").asString,
            ciphertextB64 = wrappedDek.get("ciphertextB64").asString,
            aad = aad,
        )
        val vault = json.getAsJsonObject("vault")
        val plaintext = CrossPlatformVaultCrypto.decryptAead(
            key = dek,
            nonceB64 = vault.get("nonceB64").asString,
            ciphertextB64 = vault.get("ciphertextB64").asString,
            aad = aad,
        )
        assertEquals(json.get("expectedPlaintextUtf8").asString, String(plaintext, Charsets.UTF_8))
    }

    @Test
    fun canonicalVaultHashIgnoresTimestampsAndTracksContent() {
        val a = """
            {
              "schemaVersion": 1,
              "exportedAt": "2026-01-01T00:00:00Z",
              "savedAtUtc": "2026-01-01T00:00:00Z",
              "savedTzOffsetMinutes": 330,
              "profiles": [
                {"id": "p2", "name": "B", "host": "2.2.2.2", "port": 22, "username": "root", "authMethod": "password", "updatedAt": "2026-01-01T00:00:00Z", "lastConnected": "2026-01-02T00:00:00Z"},
                {"id": "p1", "name": "A", "host": "1.1.1.1", "port": 22, "username": "ubuntu", "authMethod": "private_key", "updatedAt": "2026-01-01T00:00:00Z", "deleted": false}
              ],
              "secrets": {"p2": {"password": "pw", "passphrase": ""}},
              "keys": [{"id": "k1", "name": "Main", "keyType": "ssh-ed25519", "privatePem": "PEM", "publicKey": "PUB", "updatedAt": "2026-01-01T00:00:00Z"}]
            }
        """.trimIndent()
        val b = """
            {
              "schemaVersion": 1,
              "exportedAt": "2026-12-25T10:15:30Z",
              "savedAtUtc": "2026-12-25T10:15:30Z",
              "savedTzOffsetMinutes": -300,
              "profiles": [
                {"id": "p1", "name": "A", "host": "1.1.1.1", "port": 22, "username": "ubuntu", "authMethod": "private_key", "updatedAt": "2026-12-25T10:15:30Z", "deleted": false},
                {"id": "p2", "name": "B", "host": "2.2.2.2", "port": 22, "username": "root", "authMethod": "password", "updatedAt": "2026-12-25T10:15:30Z", "lastConnected": null}
              ],
              "secrets": {"p2": {"password": "pw"}},
              "keys": [{"id": "k1", "name": "Main", "keyType": "ssh-ed25519", "privatePem": "PEM", "publicKey": "PUB", "updatedAt": "2026-12-25T10:15:30Z"}]
            }
        """.trimIndent()
        val ha = CrossPlatformVaultCrypto.computeCanonicalVaultHash(a)
        val hb = CrossPlatformVaultCrypto.computeCanonicalVaultHash(b)
        assertEquals(ha, hb)
        assertEquals("f5ded4539592b505d0188f8f5dd55415cdf01564fb305231e6d317a75ed53b32", ha)

        val c = b.replace("\"host\": \"2.2.2.2\"", "\"host\": \"3.3.3.3\"")
        val hc = CrossPlatformVaultCrypto.computeCanonicalVaultHash(c)
        org.junit.Assert.assertNotEquals(ha, hc)
    }
}
