package com.vmers.app.core

import android.content.Context
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

data class CloudVmStatus(
    val id: String,
    val state: String,
    val androidBootCompleted: Boolean,
    val displayStream: Boolean,
    val camera: Boolean,
    val microphone: Boolean,
    val browserUrl: String?
)

/**
 * Authenticated client for the ShadowOS KVM control plane.
 * Configure SharedPreferences: shadowos_cloud_base_url, shadowos_cloud_token,
 * and shadowos_cloud_instance_id. Call from Dispatchers.IO.
 */
class CloudVmClient(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(
        "shadowos_cloud", Context.MODE_PRIVATE
    )

    private fun configuredBaseUrl(): String {
        val value = prefs.getString("shadowos_cloud_base_url", null)?.trim()?.trimEnd('/')
            ?: throw IOException("Cloud API URL is not configured")
        val localDevelopment = value.startsWith("http://10.0.2.2") ||
            value.startsWith("http://127.0.0.1") ||
            value.startsWith("http://localhost")
        if (!value.startsWith("https://") && !localDevelopment) {
            throw IOException("Cloud API must use HTTPS")
        }
        return value
    }

    private fun token(): String =
        prefs.getString("shadowos_cloud_token", null)?.takeIf { it.isNotBlank() }
            ?: throw IOException("Cloud API token is not configured")

    private fun instanceId(): String {
        val id = prefs.getString("shadowos_cloud_instance_id", null)?.takeIf { it.isNotBlank() }
            ?: throw IOException("Cloud instance ID is not configured")
        if (!id.matches(Regex("[A-Za-z0-9._-]{1,80}"))) {
            throw IOException("Cloud instance ID contains invalid characters")
        }
        return id
    }

    private fun call(
        method: String,
        path: String,
        contentType: String? = null,
        bodyWriter: ((HttpURLConnection) -> Unit)? = null
    ): JSONObject {
        val connection = URL(configuredBaseUrl() + path).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 15_000
            connection.readTimeout = 180_000
            connection.setRequestProperty("Authorization", "Bearer " + token())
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
                val detail = try {
                    JSONObject(response).optString("detail", response)
                } catch (_: Exception) {
                    response
                }
                throw IOException("Cloud API HTTP " + code + ": " + detail.take(400))
            }
            return if (response.isBlank()) JSONObject() else JSONObject(response)
        } finally {
            connection.disconnect()
        }
    }

    fun status(): CloudVmStatus {
        val id = instanceId()
        val json = call("GET", "/api/v1/instances/" + id)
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

    fun start(): JSONObject =
        call("POST", "/api/v1/instances/" + instanceId() + "/start")

    fun stop(): JSONObject =
        call("POST", "/api/v1/instances/" + instanceId() + "/stop")

    fun installApk(apkFile: File): JSONObject {
        if (!apkFile.isFile || !apkFile.name.endsWith(".apk", ignoreCase = true)) {
            throw IOException("A valid APK file is required")
        }
        val boundary = "ShadowOS-" + UUID.randomUUID().toString()
        return call(
            "POST",
            "/api/v1/instances/" + instanceId() + "/apps",
            "multipart/form-data; boundary=" + boundary
        ) { connection ->
            connection.setChunkedStreamingMode(1024 * 1024)
            connection.outputStream.use { output ->
                output.write(("--" + boundary + "\r\n").toByteArray(Charsets.UTF_8))
                output.write(
                    ("Content-Disposition: form-data; name=\"apk\"; filename=\"" +
                        apkFile.name + "\"\r\n").toByteArray(Charsets.UTF_8)
                )
                output.write("Content-Type: application/vnd.android.package-archive\r\n\r\n".toByteArray(Charsets.UTF_8))
                apkFile.inputStream().use { input -> input.copyTo(output) }
                output.write(("\r\n--" + boundary + "--\r\n").toByteArray(Charsets.UTF_8))
                output.flush()
            }
        }
    }
}
