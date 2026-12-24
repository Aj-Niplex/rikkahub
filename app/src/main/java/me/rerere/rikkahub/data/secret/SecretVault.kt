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
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.utils.JsonInstant
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.security.KeyStore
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
private val ENV_VAR_REGEX = Regex("""^[A-Z_][A-Z0-9_]*$""")
private val SECRET_SET_LINE_REGEX = Regex("""^RIKKAHUB_SECRET_SET:([A-Za-z0-9_\-]+)=(.+)$""")

/**
 * Safe metadata about a saved API key. Never holds the raw secret value.
 */
@Serializable
data class SecretMetadata(
    val alias: String,
    val label: String = "",
    val note: String = "",
    val updatedAtMillis: Long = System.currentTimeMillis(),
) {
    val placeholder: String
        get() = formatSecretPlaceholder(alias)

    val envVarName: String
        get() = normalizeEnvVarName(alias)
}

data class SecretCaptureResult(
    val sanitizedStdout: String,
    val savedAliases: List<String>,
)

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
        .replace(Regex("""[^A-Z0-9_]"""), "_")
        .replace(Regex("""_+"""), "_")
        .trim('_')
        .take(64)
    return cleaned.ifEmpty { "API_KEY" }
}

fun normalizeEnvVarName(alias: String): String {
    val normalized = normalizeSecretAlias(alias)
    return if (normalized.firstOrNull()?.isDigit() == true) "KEY_$normalized" else normalized
}

fun formatSecretPlaceholder(alias: String): String = "{{secret:${normalizeSecretAlias(alias)}}}"

private fun shellSingleQuote(value: String): String =
    "'" + value.replace("'", "'\"'\"'") + "'"

/**
 * On-device encrypted API key vault backed by Android Keystore (AES-256-GCM).
 *
 * Secrets live in a private app directory outside `SettingsStore` and `AppDatabase`,
 * so they are never included in cloud backups, QR exports, or chat history.
 *
 * - The AI only ever sees key nicknames/availability—never raw values.
 * - Saved keys are automatically injected as environment variables (`$ALIAS`) and
 *   `{{secret:ALIAS}}` placeholders into workspace terminal commands.
 * - Newly generated keys from terminal commands can be captured and saved straight into
 *   the Vault in memory while being scrubbed from all output returned to the AI.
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
    ): SecretMetadata {
        val normalized = normalizeSecretAlias(alias)
        val trimmedValue = secretValue.trim()
        require(trimmedValue.isNotEmpty()) { "Secret value must not be empty" }

        val now = System.currentTimeMillis()
        synchronized(lock) {
            val existing = records[normalized]?.metadata
            val metadata = SecretMetadata(
                alias = normalized,
                label = label.trim().ifEmpty { existing?.label ?: normalized },
                note = note.trim().ifEmpty { existing?.note.orEmpty() },
                updatedAtMillis = now,
            )
            val previous = records[normalized]
            val (ivBase64, cipherBase64) = encrypt(trimmedValue)
            records[normalized] = EncryptedSecretRecord(
                metadata = metadata,
                ivBase64 = ivBase64,
                cipherTextBase64 = cipherBase64,
            )
            try {
                persistToDiskLocked()
            } catch (t: Throwable) {
                if (previous != null) {
                    records[normalized] = previous
                } else {
                    records.remove(normalized)
                }
                throw t
            }
            publishEntriesLocked()
            return metadata
        }
    }

    fun deleteSecret(alias: String): Boolean {
        val normalized = normalizeSecretAlias(alias)
        synchronized(lock) {
            val previous = records.remove(normalized) ?: return false
            try {
                persistToDiskLocked()
            } catch (t: Throwable) {
                records[normalized] = previous
                throw t
            }
            publishEntriesLocked()
            return true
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

    /**
     * Replaces every `{{secret:ALIAS}}` placeholder with its decrypted value.
     */
    fun resolvePlaceholders(text: String): String {
        if (!text.contains("{{")) return text
        return PLACEHOLDER_REGEX.replace(text) { match ->
            val alias = normalizeSecretAlias(match.groupValues[1])
            getDecryptedValue(alias) ?: match.value
        }
    }

    /**
     * Prepares a shell command by:
     * 1. Resolving any explicit `{{secret:ALIAS}}` placeholders.
     * 2. Exporting all saved Vault keys as in-memory environment variables (`$ALIAS`)
     *    for the duration of this command only (nothing is written to disk).
     */
    fun prepareShellCommand(rawCommand: String): String {
        val snapshot = synchronized(lock) { records.values.toList() }
        if (snapshot.isEmpty()) return rawCommand

        val referencedAliases = LinkedHashSet<String>()
        // Replace {{secret:ALIAS}} placeholders with safe shell ${ENV_VAR} references
        // instead of interpolating raw unescaped secret values into the command string.
        val rewritten = PLACEHOLDER_REGEX.replace(rawCommand) { match ->
            val alias = normalizeSecretAlias(match.groupValues[1])
            val rec = snapshot.firstOrNull { it.metadata.alias == alias }
            if (rec != null && ENV_VAR_REGEX.matches(rec.metadata.envVarName)) {
                referencedAliases.add(alias)
                "\${${rec.metadata.envVarName}}"
            } else {
                match.value
            }
        }

        val exports = buildString {
            snapshot.forEach { record ->
                val envName = record.metadata.envVarName
                if (!ENV_VAR_REGEX.matches(envName)) return@forEach
                val isReferenced = record.metadata.alias in referencedAliases ||
                    rewritten.contains(envName)
                if (!isReferenced) return@forEach
                val value = runCatching {
                    decrypt(record.ivBase64, record.cipherTextBase64)
                }.getOrNull() ?: return@forEach
                append("export ")
                append(envName)
                append('=')
                append(shellSingleQuote(value))
                append("; ")
            }
        }
        return if (exports.isEmpty()) rewritten else "$exports$rewritten"
    }

    /**
     * Read-only scrubbing for log tails, stderr, and background output:
     * strips any `RIKKAHUB_SECRET_SET:ALIAS=...` lines without mutating the Vault,
     * then scrubs all saved secrets.
     */
    fun scrubSecretSetLinesAndRedact(text: String): String {
        if (text.isEmpty()) return text
        val scrubbedLines = if (text.contains("RIKKAHUB_SECRET_SET:")) {
            text.lines().joinToString("\n") { line ->
                val match = SECRET_SET_LINE_REGEX.matchEntire(line.trim())
                if (match != null) {
                    val alias = normalizeSecretAlias(match.groupValues[1])
                    "[REDACTED_SECRET_SET:$alias]"
                } else {
                    line
                }
            }
        } else {
            text
        }
        return redactSecrets(scrubbedLines)
    }

    /**
     * Intercepts newly generated keys from command stdout and saves them straight into
     * the encrypted Vault without ever returning the raw key to the AI.
     *
     * Supports two blind-capture paths:
     * 1. Marker lines: `RIKKAHUB_SECRET_SET:ALIAS=VALUE`
     * 2. Explicit `saveAlias` (with optional dot-separated `saveJsonKey`, e.g. `access_token` or `data.api_key`).
     */
    fun captureSecretsFromOutput(
        stdout: String,
        saveAlias: String? = null,
        saveJsonKey: String? = null,
        allowExplicitSave: Boolean = true,
    ): SecretCaptureResult {
        val savedAliases = LinkedHashSet<String>()

        // 1. Intercept RIKKAHUB_SECRET_SET:ALIAS=VALUE lines
        val cleanedLines = stdout.lines().map { line ->
            val match = SECRET_SET_LINE_REGEX.matchEntire(line.trim())
            if (match != null) {
                val alias = normalizeSecretAlias(match.groupValues[1])
                val value = match.groupValues[2].trim()
                if (value.isNotEmpty()) {
                    val savedOk = runCatching {
                        saveSecret(alias = alias, secretValue = value)
                    }.onFailure {
                        Log.e(TAG, "Failed to save captured secret for $alias", it)
                    }.isSuccess
                    if (savedOk) {
                        savedAliases.add(alias)
                        "[SAVED_TO_VAULT:$alias]"
                    } else {
                        "[SAVE_FAILED_REDACTED:$alias]"
                    }
                } else {
                    line
                }
            } else {
                line
            }
        }
        var workingStdout = cleanedLines.joinToString("\n")

        // 2. Capture from explicit saveAlias parameter (only when command succeeded and no marker already saved)
        if (allowExplicitSave && savedAliases.isEmpty() && !saveAlias.isNullOrBlank()) {
            val normalizedAlias = normalizeSecretAlias(saveAlias)
            val extracted = extractSecretValue(workingStdout, saveJsonKey)
            if (!extracted.isNullOrBlank()) {
                val savedOk = runCatching {
                    saveSecret(alias = normalizedAlias, secretValue = extracted)
                }.onFailure {
                    Log.e(TAG, "Failed to save captured secret for $normalizedAlias", it)
                }.isSuccess
                val replacement = if (savedOk) {
                    savedAliases.add(normalizedAlias)
                    "[SAVED_TO_VAULT:$normalizedAlias]"
                } else {
                    "[SAVE_FAILED_REDACTED:$normalizedAlias]"
                }
                workingStdout = when {
                    workingStdout.trim() == extracted -> replacement
                    extracted.length >= MIN_REDACT_LENGTH -> workingStdout.replace(extracted, replacement)
                    else -> workingStdout
                }
            }
        }

        // 3. Final redaction pass so no saved secret (old or newly captured) can leak
        val sanitized = redactSecrets(workingStdout)
        return SecretCaptureResult(
            sanitizedStdout = sanitized,
            savedAliases = savedAliases.toList(),
        )
    }

    private fun extractSecretValue(stdout: String, jsonKeyPath: String?): String? {
        val trimmed = stdout.trim()
        if (trimmed.isEmpty()) return null

        if (!jsonKeyPath.isNullOrBlank()) {
            val parsed = runCatching { JsonInstant.parseToJsonElement(trimmed) }.getOrNull()
                ?: extractLastJsonObject(trimmed)
                ?: trimmed.lines().asReversed().firstNotNullOfOrNull { line ->
                    runCatching { JsonInstant.parseToJsonElement(line.trim()) }.getOrNull()
                }
            if (parsed != null) {
                var current: JsonElement = parsed
                for (segment in jsonKeyPath.split('.').filter { it.isNotBlank() }) {
                    val obj = runCatching { current.jsonObject }.getOrNull() ?: return null
                    current = obj[segment] ?: return null
                }
                val value = runCatching { current.jsonPrimitive.contentOrNull }.getOrNull()?.trim()
                if (!value.isNullOrEmpty()) return value
            }
            return null
        }

        return trimmed.lines()
            .map { it.trim() }
            .lastOrNull { it.isNotEmpty() && !it.startsWith("[SAVED_TO_VAULT:") }
    }

    private fun extractLastJsonObject(text: String): JsonElement? {
        val end = text.lastIndexOf('}')
        if (end < 0) return null
        var depth = 0
        var inString = false
        for (i in end downTo 0) {
            val ch = text[i]
            if (ch == '"') {
                var backslashes = 0
                var j = i - 1
                while (j >= 0 && text[j] == '\\') {
                    backslashes++
                    j--
                }
                if (backslashes % 2 == 0) {
                    inString = !inString
                }
                continue
            }
            if (inString) continue
            when (ch) {
                '}' -> depth++
                '{' -> {
                    depth--
                    if (depth == 0) {
                        return runCatching {
                            JsonInstant.parseToJsonElement(text.substring(i, end + 1))
                        }.getOrNull()
                    }
                }
            }
        }
        return null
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
            val marker = "[REDACTED:$alias]"
            if (scrubbed.contains(secret)) {
                scrubbed = scrubbed.replace(secret, marker)
            }
            if (secret.length >= 6) {
                val bytes = secret.toByteArray(Charsets.UTF_8)
                val b64Std = Base64.encodeToString(bytes, Base64.NO_WRAP).trimEnd('=')
                if (b64Std.length >= 8 && scrubbed.contains(b64Std)) {
                    scrubbed = scrubbed.replace("$b64Std==", marker)
                        .replace("$b64Std=", marker)
                        .replace(b64Std, marker)
                }
                val b64Url = Base64.encodeToString(bytes, Base64.NO_WRAP or Base64.URL_SAFE).trimEnd('=')
                if (b64Url != b64Std && b64Url.length >= 8 && scrubbed.contains(b64Url)) {
                    scrubbed = scrubbed.replace("$b64Url==", marker)
                        .replace("$b64Url=", marker)
                        .replace(b64Url, marker)
                }
                val urlEncoded = runCatching { URLEncoder.encode(secret, "UTF-8") }.getOrNull()
                if (!urlEncoded.isNullOrEmpty() && urlEncoded != secret) {
                    if (scrubbed.contains(urlEncoded)) {
                        scrubbed = scrubbed.replace(urlEncoded, marker)
                    }
                    val urlEncodedPct20 = urlEncoded.replace("+", "%20")
                    if (urlEncodedPct20 != urlEncoded && scrubbed.contains(urlEncodedPct20)) {
                        scrubbed = scrubbed.replace(urlEncodedPct20, marker)
                    }
                }
                val jsonEscaped = secret
                    .replace("\\", "\\\\")
                    .replace("\"", "\\\"")
                    .replace("\n", "\\n")
                    .replace("\r", "\\r")
                    .replace("\t", "\\t")
                if (jsonEscaped != secret && scrubbed.contains(jsonEscaped)) {
                    scrubbed = scrubbed.replace(jsonEscaped, marker)
                }
                if (secret.length >= 8) {
                    val hexLower = bytes.joinToString("") { "%02x".format(it) }
                    if (scrubbed.contains(hexLower, ignoreCase = true)) {
                        scrubbed = scrubbed.replace(hexLower, marker, ignoreCase = true)
                    }
                }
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
                Log.e(TAG, "Failed to load secret vault from disk; backing up corrupt file", it)
                runCatching {
                    val corruptBackup = File(vaultFile.parentFile, "${vaultFile.name}.corrupt")
                    vaultFile.renameTo(corruptBackup)
                }.getOrNull()
            }
            publishEntriesLocked()
        }
    }

    private fun persistToDiskLocked() {
        try {
            val payload = VaultFilePayload(
                version = 1,
                records = records.values.toList(),
            )
            val json = JsonInstant.encodeToString(payload)
            val tmpFile = File(vaultFile.parentFile, "${vaultFile.name}.tmp")
            try {
                tmpFile.writeText(json)
                if (!tmpFile.renameTo(vaultFile)) {
                    throw IOException("Failed to atomically replace secret vault file")
                }
            } catch (t: Throwable) {
                tmpFile.delete()
                throw t
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to persist secret vault", t)
            throw t
        }
    }

    private fun publishEntriesLocked() {
        _entries.value = records.values.map { it.metadata }.sortedBy { it.alias }
    }

    private fun getOrCreateKey(): SecretKey = synchronized(lock) {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return@synchronized existing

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
        keyGenerator.generateKey()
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
