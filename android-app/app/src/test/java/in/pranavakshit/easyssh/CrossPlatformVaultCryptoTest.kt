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
}
