package me.rerere.rikkahub.data.secret

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.utils.JsonInstant
import java.io.File
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val TAG = "SecretVault"
private const val ANDROID_KEYSTORE = "AndroidKeyStore"
private const val KEY_ALIAS = "rikkahub_secret_vault_aes_v1"
private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
private const val GCM_TAG_LENGTH_BITS = 128
private const val MIN_REDACT_LENGTH = 4

private val PLACEHOLDER_REGEX = Regex("""\{\{\s*secret:([A-Za-z0-9_\-]+)\s*\}\}""")

/**
 * Safe metadata about a saved secret. Never holds the raw secret value.
 */
@Serializable
data class SecretMetadata(
    val alias: String,
    val label: String = "",
    val note: String = "",
    val updatedAtMillis: Long = System.currentTimeMillis(),
    val expiresAtMillis: Long? = null,
) {
    val placeholder: String
        get() = formatSecretPlaceholder(alias)

    fun isExpired(nowMillis: Long = System.currentTimeMillis()): Boolean =
        expiresAtMillis != null && nowMillis >= expiresAtMillis
}

@Serializable
private data class EncryptedSecretRecord(
    val metadata: SecretMetadata,
    val ivBase64: String,
    val cipherTextBase64: String,
)

@Serializable
private data class VaultFilePayload(
    val version: Int = 1,
    val records: List<EncryptedSecretRecord> = emptyList(),
)

fun normalizeSecretAlias(raw: String): String {
    val cleaned = raw.trim()
        .uppercase()
        .replace(Regex("""[^A-Z0-9_\-]"""), "_")
        .replace(Regex("""_+"""), "_")
        .trim('_')
        .take(64)
    return cleaned.ifEmpty { "API_KEY" }
}

fun formatSecretPlaceholder(alias: String): String = "{{secret:${normalizeSecretAlias(alias)}}}"

/**
 * On-device encrypted API key vault backed by Android Keystore (AES-256-GCM).
 *
 * Secrets live in a private app directory outside `SettingsStore` and `AppDatabase`,
 * so they are never included in S3/WebDAV backups, QR exports, or chat history.
 * The AI only ever receives metadata and `{{secret:ALIAS}}` placeholders.
 */
class SecretVault(
    private val context: Context,
) {
    private val lock = Any()
    private val vaultFile: File by lazy {
        File(File(context.filesDir, "secret_vault").apply { mkdirs() }, "vault.json")
    }

    private val records = LinkedHashMap<String, EncryptedSecretRecord>()
    private val _entries = MutableStateFlow<List<SecretMetadata>>(emptyList())
    val entries: StateFlow<List<SecretMetadata>> = _entries.asStateFlow()

    init {
        loadFromDisk()
    }

    fun listMetadata(): List<SecretMetadata> = synchronized(lock) {
        records.values.map { it.metadata }.sortedBy { it.alias }
    }

    fun getMetadata(alias: String): SecretMetadata? = synchronized(lock) {
        records[normalizeSecretAlias(alias)]?.metadata
    }

    fun hasSecret(alias: String): Boolean = synchronized(lock) {
        records.containsKey(normalizeSecretAlias(alias))
    }

    fun saveSecret(
        alias: String,
        secretValue: String,
        label: String = "",
        note: String = "",
        expiresInDays: Int? = null,
    ): SecretMetadata {
        val normalized = normalizeSecretAlias(alias)
        val trimmedValue = secretValue.trim()
        require(trimmedValue.isNotEmpty()) { "Secret value must not be empty" }

        val now = System.currentTimeMillis()
        val expiresAt = expiresInDays
            ?.takeIf { it > 0 }
            ?.let { now + TimeUnit.DAYS.toMillis(it.toLong()) }

        synchronized(lock) {
            val existing = records[normalized]?.metadata
            val metadata = SecretMetadata(
                alias = normalized,
                label = label.trim().ifEmpty { existing?.label ?: normalized },
                note = note.trim().ifEmpty { existing?.note.orEmpty() },
                updatedAtMillis = now,
                expiresAtMillis = expiresAt,
            )
            val (ivBase64, cipherBase64) = encrypt(trimmedValue)
            records[normalized] = EncryptedSecretRecord(
                metadata = metadata,
                ivBase64 = ivBase64,
                cipherTextBase64 = cipherBase64,
            )
            persistToDiskLocked()
            publishEntriesLocked()
            return metadata
        }
    }

    fun deleteSecret(alias: String): Boolean {
        val normalized = normalizeSecretAlias(alias)
        synchronized(lock) {
            val removed = records.remove(normalized) != null
            if (removed) {
                persistToDiskLocked()
                publishEntriesLocked()
            }
            return removed
        }
    }

    fun getDecryptedValue(alias: String): String? {
        val normalized = normalizeSecretAlias(alias)
        val record = synchronized(lock) { records[normalized] } ?: return null
        return runCatching {
            decrypt(record.ivBase64, record.cipherTextBase64)
        }.onFailure {
            Log.e(TAG, "Failed to decrypt secret $normalized", it)
        }.getOrNull()
    }

    fun containsPlaceholders(text: String): Boolean = PLACEHOLDER_REGEX.containsMatchIn(text)

    /**
     * Replaces every `{{secret:ALIAS}}` placeholder with its decrypted value.
     * Unknown aliases are left untouched so callers can notice missing keys.
     */
    fun resolvePlaceholders(text: String): String {
        if (!text.contains("{{")) return text
        return PLACEHOLDER_REGEX.replace(text) { match ->
            val alias = normalizeSecretAlias(match.groupValues[1])
            getDecryptedValue(alias) ?: match.value
        }
    }

    /**
     * Recursively resolves `{{secret:ALIAS}}` inside JSON string values (e.g. MCP tool args).
     */
    fun resolveJsonElement(element: JsonElement): JsonElement = when (element) {
        is JsonPrimitive -> if (element.isString && element.content.contains("{{")) {
            JsonPrimitive(resolvePlaceholders(element.content))
        } else {
            element
        }

        is JsonArray -> JsonArray(element.map(::resolveJsonElement))

        is JsonObject -> JsonObject(element.mapValues { (_, value) -> resolveJsonElement(value) })
    }

    /**
     * Scrubs any stored secret value from text before it can reach the AI or logs.
     */
    fun redactSecrets(text: String): String {
        if (text.isEmpty()) return text
        val snapshot = synchronized(lock) { records.values.toList() }
        if (snapshot.isEmpty()) return text

        val decryptedPairs = snapshot.mapNotNull { record ->
            val raw = runCatching { decrypt(record.ivBase64, record.cipherTextBase64) }.getOrNull()
            if (raw != null && raw.length >= MIN_REDACT_LENGTH) {
                record.metadata.alias to raw
            } else {
                null
            }
        }.sortedByDescending { it.second.length }

        var scrubbed = text
        for ((alias, secret) in decryptedPairs) {
            if (scrubbed.contains(secret)) {
                scrubbed = scrubbed.replace(secret, "[REDACTED:$alias]")
            }
        }
        return scrubbed
    }

    fun redactParts(parts: List<UIMessagePart>): List<UIMessagePart> {
        if (parts.isEmpty()) return parts
        val hasAny = synchronized(lock) { records.isNotEmpty() }
        if (!hasAny) return parts
        return parts.map { part ->
            when (part) {
                is UIMessagePart.Text -> {
                    val scrubbed = redactSecrets(part.text)
                    if (scrubbed == part.text) part else part.copy(text = scrubbed)
                }

                else -> part
            }
        }
    }

    private fun loadFromDisk() {
        synchronized(lock) {
            if (!vaultFile.exists()) {
                publishEntriesLocked()
                return
            }
            runCatching {
                val payload = JsonInstant.decodeFromString<VaultFilePayload>(vaultFile.readText())
                records.clear()
                payload.records.forEach { rec ->
                    records[normalizeSecretAlias(rec.metadata.alias)] = rec
                }
            }.onFailure {
                Log.e(TAG, "Failed to load secret vault from disk", it)
            }
            publishEntriesLocked()
        }
    }

    private fun persistToDiskLocked() {
        runCatching {
            val payload = VaultFilePayload(
                version = 1,
                records = records.values.toList(),
            )
            val json = JsonInstant.encodeToString(payload)
            val tmpFile = File(vaultFile.parentFile, "${vaultFile.name}.tmp")
            tmpFile.writeText(json)
            if (!tmpFile.renameTo(vaultFile)) {
                vaultFile.writeText(json)
                tmpFile.delete()
            }
        }.onFailure {
            Log.e(TAG, "Failed to persist secret vault", it)
        }
    }

    private fun publishEntriesLocked() {
        _entries.value = records.values.map { it.metadata }.sortedBy { it.alias }
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun encrypt(plainText: String): Pair<String, String> {
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val cipherBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val ivBase64 = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val cipherBase64 = Base64.encodeToString(cipherBytes, Base64.NO_WRAP)
        return ivBase64 to cipherBase64
    }

    private fun decrypt(ivBase64: String, cipherTextBase64: String): String {
        val iv = Base64.decode(ivBase64, Base64.NO_WRAP)
        val cipherBytes = Base64.decode(cipherTextBase64, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        val plainBytes = cipher.doFinal(cipherBytes)
        return String(plainBytes, Charsets.UTF_8)
    }
}
