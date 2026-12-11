package com.sudhansh6.lumo

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@Serializable
data class AiSettings(
    val providerPreset: String = "OpenAI",
    val baseUrl: String = "https://api.openai.com/v1",
    val apiKey: String = "",
    val model: String = "",
    val transcribeModel: String? = null,
    /** Gemini uses apiKey/model above; OpenAI (Responses API) has its own key and model. */
    val openAiKey: String = "",
    val openAiModel: String = "",
    val geminiThinking: ThinkingLevel = ThinkingLevel.LOW,
    val openAiThinking: ThinkingLevel = ThinkingLevel.LOW,
    val openRouterKey: String = "",
    /** Reasoning is reserved for authoring and an explicit Ask harder retry. */
    val openRouterModel: String = AiRouter.REASONING_MODEL,
    val openRouterThinking: ThinkingLevel = ThinkingLevel.MEDIUM,
    val openRouterAskModel: String = AiRouter.DEFAULT_MODEL,
    val openRouterAskThinking: ThinkingLevel = ThinkingLevel.LOW,
    // Legacy encrypted fields kept readable; background uses the Small model now.
    val openRouterAutomaticModel: String = AiRouter.DEFAULT_MODEL,
    val openRouterAutomaticThinking: ThinkingLevel = ThinkingLevel.LOW,
    val openRouterDecisionsModel: String = "typesafe/jev-1.14",
    /** A validated Gemini bidi model ID, or null to select automatically. */
    val geminiLiveModel: String? = null,
    val embeddingsEnabled: Boolean = true, // on-device only (EmbeddingFacts); unset == on, so older installs turn on too
    val embeddingsOnDevice: Boolean = true,
    // Gmail IMAP (GmailSync.kt). websiteUrl: the pre-Sources single website, moved to a Web source once by WebSources.migrateOnce.
    val gmailEmail: String = "",
    val gmailAppPassword: String = "",
    val websiteUrl: String = "",
    /** Lock surface: show generic calendar titles and places (sensitive ones stay masked). */
    val lockEventTitles: Boolean = false,
    /** Notes: fetch link previews (page <head> only, on-device, no cookies). */
    val linkPreviews: Boolean = true
)

object SettingsStore {
    private const val KEY_ALIAS = "lumo.ai.settings.aesgcm"
    private const val STORE_FILE = "ai_settings.enc"
    private const val LEGACY_FILE = "config.json"
    private const val IV_SIZE = 12
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class LegacyConfig(val baseUrl: String, val apiKey: String, val model: String, val transcribeModel: String? = null)

    // Stored separately so saving a stale provider form cannot turn Cloud AI back on.
    @Synchronized internal fun cloudConsent(context: Context): CloudConsent = runCatching {
        val prefs = context.getSharedPreferences("cloud_consent", Context.MODE_PRIVATE)
        val version = prefs.getInt("version", 0)
        if (version != CloudConsent.VERSION) {
            // Migration writes OFF and empty source grants atomically. Never trust old values.
            prefs.edit().clear().putInt("version", CloudConsent.VERSION).putBoolean("enabled", false).commit()
            CloudConsent()
        } else CloudConsent.restore(version, prefs.getBoolean("enabled", false), prefs.getInt("sources", 0), prefs.getInt("providers", -1))
    }.getOrDefault(CloudConsent())

    @Synchronized internal fun confirmCloudConsent(context: Context, review: CloudHomeReview, providers: Set<AiProviderKind>): Boolean {
        // Explicit per-source, per-provider consent after the local review ran; items are still checked before sending.
        if (review.selected.isEmpty() || providers.isEmpty()) return false
        cloudConsent(context)
        return saveCloudConsent(context, CloudConsent(true, review.selected, providers))
    }

    /** One-tap "Allow OpenAI for Ask": adds [kind] to the providers an enabled consent may send to. Sources unchanged. */
    @Synchronized internal fun allowProvider(context: Context, kind: AiProviderKind): Boolean {
        val consent = cloudConsent(context)
        if (!consent.enabled) return false
        return kind in consent.providers || saveCloudConsent(context, consent.copy(providers = consent.providers + kind))
    }

    @Synchronized internal fun revokeCloudConsent(context: Context): Boolean = saveCloudConsent(context, CloudConsent())

    // Independent of the encrypted key form, source grants and text fallback order. A stale edit cannot select a destination.
    private var activeLiveRoute: java.lang.ref.WeakReference<LiveRoute>? = null
    internal fun liveProvider(context: Context): AiProviderKind? = runCatching {
        LiveProviderPolicy.selected(context.getSharedPreferences("live_voice", Context.MODE_PRIVATE).getString("provider", null))
    }.getOrNull()

    @Synchronized internal fun selectLiveProvider(context: Context, kind: AiProviderKind): Boolean {
        if (liveProvider(context) == kind) return true
        activeLiveRoute = null
        return context.getSharedPreferences("live_voice", Context.MODE_PRIVATE).edit().putString("provider", kind.name).commit()
    }

    @Synchronized internal fun liveMicrophoneAllowed(context: Context, kind: AiProviderKind): Boolean = runCatching {
        LiveProviderPolicy.allowed(kind, liveProvider(context), cloudConsent(context)) { key ->
            context.getSharedPreferences("cloud_consent", Context.MODE_PRIVATE).getBoolean(key, false)
        }
    }.getOrDefault(false)

    @Synchronized internal fun allowLiveMicrophone(context: Context, kind: AiProviderKind): Boolean = runCatching {
        liveProvider(context) == kind && cloudConsent(context).allowsLive(kind) &&
            LiveProviderPolicy.config(kind, read(context)) != null &&
            context.getSharedPreferences("cloud_consent", Context.MODE_PRIVATE).edit()
                .putBoolean(LiveProviderPolicy.microphoneKey(kind), true).commit()
    }.getOrDefault(false)

    @Synchronized internal fun revokeLiveMicrophone(context: Context, kind: AiProviderKind): Boolean {
        if (activeLiveRoute?.get()?.provider == kind) activeLiveRoute = null
        return context.getSharedPreferences("cloud_consent", Context.MODE_PRIVATE).edit()
            .remove(LiveProviderPolicy.microphoneKey(kind)).commit()
    }

    @Synchronized internal fun openLiveRoute(context: Context, kind: AiProviderKind): LiveRoute? {
        if (!liveMicrophoneAllowed(context, kind)) return null
        val config = LiveProviderPolicy.config(kind, read(context)) ?: return null
        return LiveRoute(kind, config).also { activeLiveRoute = java.lang.ref.WeakReference(it) }
    }

    @Synchronized internal fun liveRouteActive(context: Context, route: LiveRoute): Boolean =
        activeLiveRoute?.get() === route && liveMicrophoneAllowed(context, route.provider)

    private fun saveCloudConsent(context: Context, consent: CloudConsent): Boolean {
        val ok = runCatching {
            val edit = context.getSharedPreferences("cloud_consent", Context.MODE_PRIVATE).edit()
                .putInt("version", CloudConsent.VERSION).putBoolean("enabled", consent.enabled)
                .putInt("sources", consent.sources.fold(0) { mask, source -> mask or source.bit })
                .putInt("providers", consent.providers.fold(0) { mask, provider -> mask or provider.bit })
            for (kind in AiProviderKind.entries.filter { it.supportsLive }) if (!consent.allowsLive(kind)) {
                if (activeLiveRoute?.get()?.provider == kind) activeLiveRoute = null
                edit.remove(LiveProviderPolicy.microphoneKey(kind))
            }
            edit.commit()
        }.getOrDefault(false)
        if (!ok) runCatching { context.deleteSharedPreferences("cloud_consent") }
        LumoBus.publish("view.updated", "source" to "cloud_consent")
        return ok
    }

    fun read(context: Context): AiSettings = readOrNull(context) ?: AiSettings()

    /** Like [read], but null when saved settings exist and could not be decrypted (callers that must not overwrite). */
    fun readOrNull(context: Context): AiSettings? {
        val file = File(context.filesDir, STORE_FILE)
        if (!file.isFile) migrateLegacy(context)
        if (!file.isFile) return AiSettings()
        // Each decrypt is a Keystore (keymaster) round trip; ~20 callers read settings, some per item. Reuse the last
        // decrypt until the file changes (this process's writes and other processes' writes both change it).
        val stamp = file.lastModified() to file.length()
        cached?.let { (at, settings) -> if (at == stamp) return settings }
        return decrypt(file)?.also { cached = stamp to it }
    }

    @Volatile private var cached: Pair<Pair<Long, Long>, AiSettings>? = null

    private fun decrypt(file: File): AiSettings? {
        return runCatching {
            val packed = file.readBytes()
            require(packed.size > IV_SIZE)
            val iv = packed.copyOfRange(0, IV_SIZE)
            val ciphertext = packed.copyOfRange(IV_SIZE, packed.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            json.decodeFromString<AiSettings>(cipher.doFinal(ciphertext).toString(Charsets.UTF_8))
        }.getOrNull()
    }

    @Synchronized fun write(context: Context, settings: AiSettings) {
        // An in-flight session must not keep using a removed or replaced credential.
        activeLiveRoute?.get()?.let { route ->
            val sameKey = when (route.provider) {
                AiProviderKind.GEMINI -> settings.apiKey.trim() == route.config.apiKey && settings.baseUrl == route.config.baseUrl && settings.geminiLiveModel == route.config.settings.geminiLiveModel
                AiProviderKind.OPENAI -> settings.openAiKey.trim() == route.config.settings.openAiKey
                AiProviderKind.OPENROUTER -> false
            }
            if (!sameKey) activeLiveRoute = null
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.iv + cipher.doFinal(json.encodeToString(settings).toByteArray(Charsets.UTF_8))
        val destination = File(context.filesDir, STORE_FILE)
        val temp = File(context.filesDir, "$STORE_FILE.tmp")
        temp.writeBytes(encrypted)
        try {
            Files.move(temp.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: Exception) {
            Files.move(temp.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        deleteLegacy(context)
        cached = null
    }

    /** Encrypts one local context record with the same Keystore key as settings. */
    fun encryptContextRecord(plainText: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val packed = cipher.iv + cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        return "v1:" + android.util.Base64.encodeToString(packed, android.util.Base64.NO_WRAP)
    }

    /** Decrypts a context line; malformed/old plaintext lines are ignored, never logged. */
    fun decryptContextRecord(record: String): String? {
        synchronized(records) { records[record]?.let { return it } }
        return decryptRecord(record)?.also { plain -> if (record.length <= 16_384) synchronized(records) { records[record] = plain } }
    }

    /** Decrypted records by ciphertext, so re-reading the context file does not cost one Keystore call per line. */
    private val records = object : LinkedHashMap<String, String>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 2_000
    }

    private fun decryptRecord(record: String): String? = runCatching {
        require(record.startsWith("v1:"))
        val packed = android.util.Base64.decode(record.substring(3), android.util.Base64.NO_WRAP)
        require(packed.size > IV_SIZE)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, packed.copyOfRange(0, IV_SIZE)))
        cipher.doFinal(packed.copyOfRange(IV_SIZE, packed.size)).toString(Charsets.UTF_8)
    }.getOrNull()

    fun clear(context: Context) {
        cached = null
        synchronized(records) { records.clear() }
        revokeCloudConsent(context)
        File(context.filesDir, STORE_FILE).delete()
        File(context.filesDir, "$STORE_FILE.tmp").delete()
        deleteLegacy(context)
    }

    private fun migrateLegacy(context: Context) {
        val internal = File(context.filesDir, LEGACY_FILE)
        val external = context.getExternalFilesDir(null)?.let { File(it, LEGACY_FILE) }
        val source = listOfNotNull(internal, external).firstOrNull { it.isFile } ?: return
        val old = runCatching { json.decodeFromString<LegacyConfig>(source.readText()) }
            .getOrNull()?.takeIf { it.baseUrl.isNotBlank() && it.model.isNotBlank() } ?: return
        val preset = ProviderPresets.match(old.baseUrl)
        runCatching {
            write(context, AiSettings(
                providerPreset = preset,
                baseUrl = old.baseUrl,
                apiKey = old.apiKey,
                model = old.model,
                transcribeModel = old.transcribeModel
            ))
        }
    }

    private fun deleteLegacy(context: Context) {
        File(context.filesDir, LEGACY_FILE).delete()
        context.getExternalFilesDir(null)?.let { File(it, LEGACY_FILE).delete() }
    }

    @Volatile private var key: SecretKey? = null

    private fun getOrCreateKey(): SecretKey = key ?: synchronized(this) { key ?: loadOrCreateKey().also { key = it } }

    private fun loadOrCreateKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build())
        return generator.generateKey()
    }
}

object ProviderPresets {
    val names = listOf("OpenAI", "OpenRouter", "Gemini", "Groq", "Ollama on LAN", "Custom")

    fun baseUrl(preset: String, ollamaHost: String = ""): String = when (preset) {
        "OpenAI" -> "https://api.openai.com/v1"
        "OpenRouter" -> "https://openrouter.ai/api/v1"
        "Gemini" -> "https://generativelanguage.googleapis.com/v1beta/openai"
        "Groq" -> "https://api.groq.com/openai/v1"
        "Ollama on LAN" -> ollamaHost.trim().trimEnd('/').let { host ->
            when {
                host.isBlank() -> "http://<host>:11434/v1"
                host.startsWith("http://") || host.startsWith("https://") -> "${host.trimEnd('/')}:11434/v1"
                else -> "http://$host:11434/v1"
            }
        }
        else -> ""
    }

    fun match(baseUrl: String): String = names.firstOrNull { it != "Custom" && baseUrl == baseUrl(it) }
        ?: if (baseUrl.startsWith("http://") && baseUrl.endsWith(":11434/v1")) "Ollama on LAN" else "Custom"
}
