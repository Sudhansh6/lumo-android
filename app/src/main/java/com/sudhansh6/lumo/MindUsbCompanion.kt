package com.sudhansh6.lumo

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/** USB-only companion pilot. ADB reverse supplies a loopback-only transport; TLS authenticates the host.
 * Only the explicit, synthetic health check is wired. No personal source or phone effect can reach this boundary. */
internal object MindUsbCompanion {
    const val PORT = 8848
    private const val KEY_ALIAS = "lumo-mind-usb-pairing-v1"
    private val hex = Regex("[0-9a-f]{64}")
    private val scope = MindCompanionWire.Scope(1, 1)
    private const val MAX_RESPONSE = 128

    enum class Status {
        UNPAIRED, PAIRED, CHECKED, REPLAY_CHECKED, TEST_EXPIRED, LOCKED, UNAVAILABLE
    }

    private data class Pairing(val pin: String, val token: String)
    private data class Test(val wake: String, val created: Long, val receipt: String?)
    private fun pairFile(context: Context) = AtomicFile(File(context.noBackupFilesDir, "mind-usb-pairing-v1"))
    private fun testFile(context: Context) = AtomicFile(File(context.noBackupFilesDir, "mind-usb-test-v1"))

    private fun key(create: Boolean): SecretKey? {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val old = store.getKey(KEY_ALIAS, null) as? SecretKey
        if (old != null || !create) return old
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
        }.generateKey()
    }

    private fun AtomicFile.store(bytes: ByteArray) {
        val stream = startWrite()
        try { stream.write(bytes); finishWrite(stream) }
        catch (e: Exception) { failWrite(stream); throw e }
    }

    private fun readPair(context: Context): Pairing? = runCatching {
        val file = pairFile(context)
        if (file.baseFile.length() !in 28..200) return null
        val bytes = file.readFully()
        if (bytes.size !in 28..200) return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false) ?: return null, GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        val parts = cipher.doFinal(bytes.copyOfRange(12, bytes.size)).toString(Charsets.US_ASCII).split('|')
        if (parts.size != 2 || parts.any { !hex.matches(it) }) return null
        Pairing(parts[0], parts[1])
    }.getOrNull()

    @Synchronized fun state(context: Context): Status {
        if (context.phoneLocked()) return Status.LOCKED
        return if (readPair(context) == null) Status.UNPAIRED else Status.PAIRED
    }

    @Synchronized fun pair(context: Context, pin: String, token: String): Status {
        if (context.phoneLocked()) return Status.LOCKED
        if (!hex.matches(pin) || !hex.matches(token)) return Status.UNAVAILABLE
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, requireNotNull(key(true)))
            require(cipher.iv.size == 12)
            pairFile(context).store(cipher.iv + cipher.doFinal("$pin|$token".toByteArray(Charsets.US_ASCII)))
            testFile(context).delete()
            Status.PAIRED
        }.getOrDefault(Status.UNAVAILABLE)
    }

    @Synchronized fun disconnect(context: Context): Status {
        if (context.phoneLocked()) return Status.LOCKED
        pairFile(context).delete()
        testFile(context).delete()
        return Status.UNPAIRED
    }

    private fun readTest(context: Context): Test? = runCatching {
        val file = testFile(context)
        if (file.baseFile.length() !in 1..300) return null
        val rows = file.readFully().toString(Charsets.US_ASCII).split('\n')
        if (rows.size != 3) return null
        Test(rows[1], rows[0].toLong(), rows[2].takeUnless(String::isEmpty))
    }.getOrNull()

    private fun saveTest(context: Context, test: Test) =
        testFile(context).store("${test.created}\n${test.wake}\n${test.receipt.orEmpty()}".toByteArray(Charsets.US_ASCII))

    @Synchronized fun check(context: Context, replay: Boolean): Status {
        if (context.phoneLocked()) return Status.LOCKED
        val pair = readPair(context) ?: return Status.UNPAIRED
        val started = System.currentTimeMillis()
        return runCatching {
            val pending = if (replay) readTest(context) ?: return Status.TEST_EXPIRED else {
                val wake = MindCompanionWire.Wake(UUID.randomUUID().toString(), scope, started + 600_000L,
                    MindCompanionWire.Purpose.RECIPE_HEALTH_REVIEW, MindCompanionWire.Kind.NONE, MindCompanionWire.Freshness.UNKNOWN)
                Test(requireNotNull(MindCompanionWire.renderWake(wake)), started, null).also { saveTest(context, it) }
            }
            val wake = MindCompanionWire.wake(pending.wake) ?: return Status.UNAVAILABLE
            if (started < pending.created || started >= wake.expiry) return Status.TEST_EXPIRED
            val frame = request(pair, pending.wake)
            val receipt = MindCompanionWire.receipt(frame) ?: return Status.UNAVAILABLE
            if (context.phoneLocked()) return Status.LOCKED
            if (!MindCompanionWire.matches(receipt, wake, scope, pending.created, System.currentTimeMillis(), false))
                return Status.UNAVAILABLE
            if (pending.receipt != null) {
                // Accept nothing a second time; compare the exact already committed proof.
                if (frame == pending.receipt) Status.REPLAY_CHECKED else Status.UNAVAILABLE
            } else {
                saveTest(context, pending.copy(receipt = frame))
                Status.CHECKED
            }
        }.getOrDefault(Status.UNAVAILABLE)
    }

    private fun request(pair: Pairing, frame: String): String {
        val expected = pair.pin.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val trust = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            override fun checkClientTrusted(chain: Array<X509Certificate>, type: String) {
                throw CertificateException("No client certificate expected")
            }
            override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) {
                val leaf = chain.firstOrNull() ?: throw CertificateException("Missing certificate")
                leaf.checkValidity()
                if (!MessageDigest.isEqual(expected, MessageDigest.getInstance("SHA-256").digest(leaf.encoded)))
                    throw CertificateException("Unexpected companion certificate")
            }
        }
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }
        val connection = URL("https://127.0.0.1:$PORT/v1/wake").openConnection(java.net.Proxy.NO_PROXY) as HttpsURLConnection
        return try {
            connection.sslSocketFactory = tls.socketFactory
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 4_000
            connection.readTimeout = 8_000
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.useCaches = false
            connection.setRequestProperty("Authorization", "Bearer ${pair.token}")
            connection.setRequestProperty("Content-Type", "text/plain")
            val body = frame.toByteArray(Charsets.US_ASCII)
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            require(connection.responseCode == 200)
            connection.inputStream.use { stream ->
                val bytes = ByteArray(MAX_RESPONSE + 1)
                var count = 0
                while (count < bytes.size) {
                    val n = stream.read(bytes, count, bytes.size - count)
                    if (n < 0) break
                    count += n
                }
                require(count in 1..MAX_RESPONSE && (0 until count).all { bytes[it].toInt() in 33..126 })
                String(bytes, 0, count, Charsets.US_ASCII)
            }
        } finally { connection.disconnect() }
    }
}
