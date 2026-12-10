package com.openvoicechanger.android.cloud

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

@Composable
fun CloudVmScreen() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val client = remember { CloudVmClient(context) }
    val scope = rememberCoroutineScope()

    var state by remember { mutableStateOf(if (client.isPaired()) "CHECKING" else "NOT PAIRED") }
    var message by remember { mutableStateOf(if (client.isPaired()) "Checking the enrolled device connection…" else "Enter the one-time owner token below, then press PAIR DEVICE SECURELY.") }
    var busy by remember { mutableStateOf(false) }
    var baseUrl by remember { mutableStateOf(client.savedBaseUrl()) }
    var instanceId by remember { mutableStateOf(client.savedInstanceId()) }
    var apiToken by remember { mutableStateOf("") }
    var configured by remember { mutableStateOf(false) }

    fun refresh() {
        if (busy) return
        scope.launch {
            busy = true
            try {
                val status = withContext(Dispatchers.IO) { client.status() }
                state = status.state.uppercase()
                message = when (state) {
                    "ONLINE" -> "Virtual Android is running."
                    "BOOTING" -> "Virtual Android is starting."
                    "STOPPED" -> "Virtual Android is stopped. Press ON to start it."
                    "AUTH_REQUIRED" -> "One-time Emuly approval is required. Press ON; approval will open automatically."
                    else -> "Cloud state: $state"
                }
            } catch (e: Exception) {
                state = "ERROR"
                message = e.message ?: "Could not reach ShadowOS backend."
            } finally {
                busy = false
            }
        }
    }

    fun saveConfiguration() {
        scope.launch {
            try {
                withContext(Dispatchers.IO) { client.configure(baseUrl, instanceId); client.pairDevice(apiToken.trim()) }
                apiToken = ""
                configured = true
                message = "This phone is paired. Its device token is encrypted in Android Keystore."
                refresh()
            } catch (e: Exception) {
                state = "ERROR"
                message = e.message ?: "Could not save cloud configuration."
            }
        }
    }

    fun togglePower() {
        if (busy) return
        scope.launch {
            busy = true
            try {
                if (state == "ONLINE" || state == "BOOTING") {
                    withContext(Dispatchers.IO) { client.stop() }
                    state = "STOPPING"
                    message = "OFF command sent. Cloud storage is retained."
                } else {
                    var result = withContext(Dispatchers.IO) { client.start() }
                    if (result.optString("state") == "AUTH_REQUIRED") {
                        val approvalUrl = result.optString("verification_url")
                        val sessionId = result.optString("session_id")
                        if (!approvalUrl.startsWith("https://") || sessionId.isBlank()) {
                            throw IOException("Backend did not return a valid Emuly approval session")
                        }
                        message = "Opening Emuly approval. Approve once; ShadowOS will continue automatically."
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(approvalUrl)))
                        val expiresIn = result.optInt("expires_in", 600).coerceIn(60, 600)
                        val deadline = System.currentTimeMillis() + expiresIn * 1000L
                        var authorized = false
                        while (System.currentTimeMillis() < deadline && !authorized) {
                            val poll = withContext(Dispatchers.IO) {
                                client.pollEmulyAuthorization(sessionId)
                            }
                            when (poll.optString("state")) {
                                "authorized" -> authorized = true
                                "pending" -> {
                                    val waitSeconds = poll.optInt("retry_after", result.optInt("interval", 5))
                                        .coerceIn(5, 30)
                                    message = "Waiting for the one-time Emuly approval…"
                                    delay(waitSeconds * 1000L)
                                }
                                else -> throw IOException("Emuly authorization did not complete")
                            }
                        }
                        if (!authorized) throw IOException("Emuly approval timed out. Press ON to retry.")
                        message = "Emuly approved. Starting your virtual Android…"
                        result = withContext(Dispatchers.IO) { client.start() }
                    }
                    state = result.optString("state", "BOOTING").uppercase()
                    message = if (state == "BOOTING") {
                        "ON command sent. Virtual Android is booting."
                    } else {
                        "Cloud VM state: $state"
                    }
                }
            } catch (e: Exception) {
                message = e.message ?: "VM power command failed."
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(Unit) {
        if (client.isPaired()) {
            refresh()
            while (true) {
                delay(15_000L)
                refresh()
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("ShadowOS Cloud", style = MaterialTheme.typography.headlineSmall)
            Text("Virtual Android power control", color = MaterialTheme.colorScheme.primary)
            Text("One-time owner setup • automatic device enrollment", style = MaterialTheme.typography.bodySmall)
        }
        Card(Modifier.fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("VM STATUS", style = MaterialTheme.typography.labelLarge)
                Text(state, style = MaterialTheme.typography.headlineMedium)
                Text(message, style = MaterialTheme.typography.bodyMedium)
                Button(
                    onClick = ::togglePower,
                    enabled = !busy && state != "CHECKING" && state != "ERROR" && state != "NOT PAIRED",
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (state == "ONLINE" || state == "BOOTING") "OFF" else "ON")
                }
                if (busy) CircularProgressIndicator()
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("PAIR THIS DEVICE", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    value = baseUrl, onValueChange = { baseUrl = it },
                    modifier = Modifier.fillMaxWidth(), label = { Text("Cloud API URL") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = instanceId, onValueChange = { instanceId = it },
                    modifier = Modifier.fillMaxWidth(), label = { Text("Instance ID") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = apiToken, onValueChange = { apiToken = it },
                    modifier = Modifier.fillMaxWidth(), label = { Text("ShadowOS API Token") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation()
                )
                Button(
                    onClick = ::saveConfiguration,
                    enabled = !busy && baseUrl.isNotBlank() && instanceId.isNotBlank() && apiToken.isNotBlank(),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("PAIR DEVICE SECURELY") }
                Text(
                    "Enter the existing owner API token once. ShadowOS creates a 10-minute single-use pairing code, exchanges it for a device-only token, and stores that token encrypted with Android Keystore. The owner token is not kept after successful pairing.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
        }
        Text(
            "Emuly authorization and cloud connection are managed by the backend. " +
                "The VM's persistent storage is retained when it is turned OFF.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.secondary
        )
    }
}
