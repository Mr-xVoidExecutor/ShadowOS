package com.openvoicechanger.android.cloud

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private object CloudTokenVault {
    private const val ALIAS = "shadowos_cloud_api_token_v1"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    fun encrypt(value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)
    }

    fun decrypt(value: String): String {
        val bytes = Base64.decode(value, Base64.NO_WRAP)
        if (bytes.size < 13) throw IOException("Stored cloud token is invalid")
        val iv = bytes.copyOfRange(0, 12)
        val encrypted = bytes.copyOfRange(12, bytes.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        return cipher.doFinal(encrypted).toString(Charsets.UTF_8)
    }
}

data class CloudVmStatus(
    val id: String,
    val state: String,
    val androidBootCompleted: Boolean,
    val displayStream: Boolean,
    val camera: Boolean,
    val microphone: Boolean,
    val browserUrl: String?
)

class CloudVmClient(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("shadowos_cloud", Context.MODE_PRIVATE)

    fun savedBaseUrl(): String = prefs.getString("base_url", "https://shadowos-cloud-backend.onrender.com") ?: ""
    fun savedInstanceId(): String = prefs.getString("instance_id", "phone-calm-fox") ?: ""
    fun isPaired(): Boolean = !prefs.getString("api_token_enc", null).isNullOrBlank()

    fun configure(baseUrl: String, instanceId: String) {
        val normalized = baseUrl.trim().trimEnd('/')
        if (!normalized.startsWith("https://")) throw IOException("Cloud API must use HTTPS")
        if (!instanceId.matches(Regex("[A-Za-z0-9._-]{1,80}"))) throw IOException("Invalid instance ID")
        // Remove any bootstrap/legacy token before pairing; only the enrolled token may remain.
        prefs.edit().remove("api_token_enc")
            .putString("base_url", normalized)
            .putString("instance_id", instanceId.trim())
            .apply()
    }

    private fun baseUrl(): String = savedBaseUrl().trim().trimEnd('/')

    private fun token(): String = prefs.getString("api_token_enc", null)?.let(CloudTokenVault::decrypt)
        ?.takeIf { it.isNotBlank() } ?: throw IOException("Configure the ShadowOS API token first")

    private fun instanceId(): String = savedInstanceId().takeIf {
        it.matches(Regex("[A-Za-z0-9._-]{1,80}"))
    } ?: throw IOException("Configure a valid cloud instance ID")

    private fun call(method: String, path: String, contentType: String? = null,
                     bodyWriter: ((HttpURLConnection) -> Unit)? = null,
                     bearerToken: String? = token()): JSONObject {
        val connection = URL(baseUrl() + path).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 20_000
            connection.readTimeout = 180_000
            if (bearerToken != null) connection.setRequestProperty("Authorization", "Bearer " + bearerToken)
            connection.setRequestProperty("Accept", "application/json")
            if (contentType != null) connection.setRequestProperty("Content-Type", contentType)
            if (bodyWriter != null) {
                connection.doOutput = true
                bodyWriter(connection)
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.use { input ->
                BufferedReader(InputStreamReader(input, Charsets.UTF_8)).use { it.readText() }
            }.orEmpty()
            if (code !in 200..299) {
                val detail = try { JSONObject(response).optString("detail", response) }
                    catch (_: Exception) { response }
                throw IOException("Cloud API HTTP $code: ${detail.take(350)}")
            }
            return if (response.isBlank()) JSONObject() else JSONObject(response)
        } finally {
            connection.disconnect()
        }
    }


    fun pairDevice(bootstrapToken: String): JSONObject {
        if (bootstrapToken.isBlank()) throw IOException("ShadowOS owner token is required for pairing")
        val deviceId = prefs.getString("device_id", null) ?: java.util.UUID.randomUUID().toString()
        prefs.edit().remove("api_token_enc").putString("device_id", deviceId).apply()
        val pairing = call("POST", "/api/v1/devices/pairing-code", bearerToken = bootstrapToken)
        val code = pairing.optString("pairing_code")
        if (code.isBlank()) throw IOException("Backend did not issue a pairing code")
        val payload = JSONObject().put("pairing_code", code)
            .put("device_id", deviceId).put("device_name", android.os.Build.MODEL ?: "Android device")
        val enrolled = call("POST", "/api/v1/devices/enroll", "application/json",
            { connection -> connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) } },
            bearerToken = null)
        val newToken = enrolled.optString("access_token")
        if (enrolled.optString("state") != "enrolled" || newToken.isBlank()) {
            throw IOException("Backend did not complete device enrollment")
        }
        prefs.edit().putString("api_token_enc", CloudTokenVault.encrypt(newToken)).apply()
        return enrolled
    }

    fun emulyAuthorizationStatus(): JSONObject = call("GET", "/api/v1/emuly/auth/status")

    fun startEmulyAuthorization(): JSONObject = call("POST", "/api/v1/emuly/auth/start")

    fun pollEmulyAuthorization(sessionId: String): JSONObject {
        if (!sessionId.matches(Regex("[A-Za-z0-9_-]{10,100}"))) throw IOException("Invalid authorization session")
        return call("POST", "/api/v1/emuly/auth/$sessionId/poll")
    }

    fun status(): CloudVmStatus {
        val id = "cloud-vm"
        val json = call("GET", "/api/v1/vm/status")
        val capabilities = json.optJSONObject("capabilities") ?: JSONObject()
        return CloudVmStatus(
            id = json.optString("id", id),
            state = json.optString("state", "UNKNOWN"),
            androidBootCompleted = json.optBoolean("android_boot_completed", false),
            displayStream = capabilities.optBoolean("display_stream", false),
            camera = capabilities.optBoolean("camera", false),
            microphone = capabilities.optBoolean("microphone", false),
            browserUrl = json.optString("browser_url").takeIf { it.startsWith("https://") }
        )
    }

    fun start(): JSONObject = call("POST", "/api/v1/vm/start")
    fun stop(): JSONObject = call("POST", "/api/v1/vm/stop")

    fun installApk(apkFile: File): JSONObject {
        if (!apkFile.isFile || !apkFile.name.endsWith(".apk", ignoreCase = true)) {
            throw IOException("A valid APK file is required")
        }
        val boundary = "ShadowOS-" + java.util.UUID.randomUUID().toString()
        return call("POST", "/api/v1/instances/" + instanceId() + "/apps",
            "multipart/form-data; boundary=" + boundary, bodyWriter = { connection ->
            connection.setChunkedStreamingMode(1024 * 1024)
            connection.outputStream.use { output ->
                output.write(("--" + boundary + "\r\n").toByteArray(Charsets.UTF_8))
                output.write(("Content-Disposition: form-data; name=\"apk\"; filename=\"" +
                    apkFile.name.replace("\"", "_") + "\"\r\n").toByteArray(Charsets.UTF_8))
                output.write("Content-Type: application/vnd.android.package-archive\r\n\r\n".toByteArray(Charsets.UTF_8))
                apkFile.inputStream().use { it.copyTo(output) }
                output.write(("\r\n--" + boundary + "--\r\n").toByteArray(Charsets.UTF_8))
                output.flush()
            }
        })
    }
}
