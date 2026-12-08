package com.openvoicechanger.android.cloud

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

@Composable
fun CloudVmScreen() {
    val context = LocalContext.current
    val client = remember { CloudVmClient(context) }
    val scope = rememberCoroutineScope()
    var baseUrl by remember { mutableStateOf(client.savedBaseUrl()) }
    var instanceId by remember { mutableStateOf(client.savedInstanceId()) }
    var apiToken by remember { mutableStateOf("") }
    var sessionId by remember { mutableStateOf("") }
    var verificationUrl by remember { mutableStateOf("") }
    var userCode by remember { mutableStateOf("") }
    var state by remember { mutableStateOf("Not connected") }
    var browserUrl by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("Connect the ShadowOS cloud runtime.") }
    var busy by remember { mutableStateOf(false) }
    var showToken by remember { mutableStateOf(false) }
    var selectedApk by remember { mutableStateOf<Uri?>(null) }

    val apkPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        selectedApk = uri
    }

    fun runTask(task: suspend () -> String) {
        if (busy) return
        scope.launch {
            busy = true
            message = "Working…"
            try {
                message = task()
            } catch (e: Exception) {
                message = e.message ?: "Cloud request failed"
            } finally {
                busy = false
            }
        }
    }

    fun saveSettings() {
        runTask {
            withContext(Dispatchers.IO) { client.configure(baseUrl, apiToken, instanceId) }
            apiToken = ""
            "Cloud API settings saved securely on this device."
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column {
                Text("Cloud Android Runtime", style = MaterialTheme.typography.headlineSmall)
                Text("Emuly • ShadowOS control plane", color = MaterialTheme.colorScheme.primary)
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("SERVER CONNECTION", style = MaterialTheme.typography.titleSmall)
                    OutlinedTextField(baseUrl, { baseUrl = it }, Modifier.fillMaxWidth(),
                        label = { Text("Cloud API URL") }, singleLine = true)
                    OutlinedTextField(instanceId, { instanceId = it }, Modifier.fillMaxWidth(),
                        label = { Text("Emuly phone / instance ID") }, singleLine = true)
                    OutlinedTextField(
                        apiToken, { apiToken = it }, Modifier.fillMaxWidth(),
                        label = { Text("ShadowOS API token") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation()
                    )
                    Button(onClick = ::saveSettings, enabled = !busy && apiToken.isNotBlank(),
                        modifier = Modifier.fillMaxWidth()) { Text("SAVE CONNECTION SECURELY") }
                    Text("Token is encrypted with Android Keystore on this phone.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("EMULY DEVICE AUTHORIZATION", style = MaterialTheme.typography.titleSmall)
                    Text("Start sign-in, approve Emuly in your browser, then check authorization.")
                    OutlinedButton(onClick = {
                        runTask {
                            val result = withContext(Dispatchers.IO) { client.emulyAuthorizationStatus() }
                            if (result.optString("state") == "authorized") {
                                "Emuly authorized • encrypted storage: ${result.optString("token_storage")}."
                            } else if (!result.optBoolean("durable_token_storage_ready", false)) {
                                "Durable database is not connected yet. Finish the Supabase PostgreSQL setup before starting Emuly authorization."
                            } else {
                                "Emuly authorization is required. Tap START EMULY AUTHORIZATION."
                            }
                        }
                    }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("CHECK AUTHORIZATION STATUS") }
                    Button(onClick = {
                        runTask {
                            val result = withContext(Dispatchers.IO) {
                                if (apiToken.isNotBlank()) client.configure(baseUrl, apiToken, instanceId)
                                client.startEmulyAuthorization()
                            }
                            if (result.optString("state") == "authorized") {
                                "Emuly is already authorized."
                            } else {
                                sessionId = result.optString("session_id")
                                verificationUrl = result.optString("verification_url")
                                userCode = result.optString("user_code")
                                if (verificationUrl.isBlank()) throw IOException("Emuly did not return a verification URL")
                                "Authorization request created. Open the Emuly approval page and approve this device."
                            }
                        }
                    }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("START EMULY AUTHORIZATION") }
                    if (verificationUrl.isNotBlank()) {
                        Text("Approval link: $verificationUrl", style = MaterialTheme.typography.bodySmall)
                        if (userCode.isNotBlank()) Text("User code: $userCode", style = MaterialTheme.typography.titleMedium)
                        OutlinedButton(onClick = {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(verificationUrl))) }
                                .onFailure { message = "Could not open approval link" }
                        }, modifier = Modifier.fillMaxWidth()) { Text("OPEN EMULY APPROVAL PAGE") }
                        Button(onClick = {
                            runTask {
                                if (sessionId.isBlank()) throw IOException("Start authorization first")
                                val result = withContext(Dispatchers.IO) { client.pollEmulyAuthorization(sessionId) }
                                when (result.optString("state")) {
                                    "authorized" -> { sessionId = ""; "Emuly authorization successful. Encrypted credential verified in durable PostgreSQL storage." }
                                    else -> "Approval is still pending. Wait for the displayed interval, approve in Emuly, then check again."
                                }
                            }
                        }, enabled = !busy && sessionId.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                            Text("I APPROVED — CHECK AUTHORIZATION")
                        }
                    }
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("VIRTUAL ANDROID", style = MaterialTheme.typography.titleSmall)
                    Text("State: $state", style = MaterialTheme.typography.titleLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            runTask {
                                val s = withContext(Dispatchers.IO) { client.status() }
                                state = s.state
                                browserUrl = s.browserUrl.orEmpty()
                                "Android: ${s.state} • Boot completed: ${s.androidBootCompleted}"
                            }
                        }, enabled = !busy) { Text("REFRESH") }
                        Button(onClick = {
                            runTask {
                                val r = withContext(Dispatchers.IO) { client.start() }
                                "Start requested: ${r.optString("state", "BOOTING")}"
                            }
                        }, enabled = !busy) { Text("START") }
                        OutlinedButton(onClick = {
                            runTask {
                                val r = withContext(Dispatchers.IO) { client.stop() }
                                "Stop requested: ${r.optString("state", "STOPPING")}"
                            }
                        }, enabled = !busy) { Text("STOP") }
                    }
                    if (browserUrl.isNotBlank()) {
                        OutlinedButton(onClick = {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(browserUrl))) }
                                .onFailure { message = "Could not open the Emuly Android display" }
                        }, modifier = Modifier.fillMaxWidth()) { Text("OPEN ANDROID DISPLAY IN BROWSER") }
                    }
                    Button(onClick = { apkPicker.launch(arrayOf("application/vnd.android.package-archive")) },
                        enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("CHOOSE APK") }
                    selectedApk?.let { Text("Selected: ${it.lastPathSegment ?: "APK"}") }
                    Button(onClick = {
                        runTask {
                            val uri = selectedApk ?: throw IOException("Choose an APK first")
                            val file = withContext(Dispatchers.IO) {
                                val target = File(context.cacheDir, "shadowos-upload.apk")
                                context.contentResolver.openInputStream(uri)?.use { input ->
                                    target.outputStream().use { output -> input.copyTo(output) }
                                } ?: throw IOException("Could not read selected APK")
                                target
                            }
                            try {
                                val result = withContext(Dispatchers.IO) { client.installApk(file) }
                                "APK install: ${result.optString("stage", if (result.optBoolean("installed")) "installed" else "requested")}"
                            } finally { file.delete() }
                        }
                    }, enabled = !busy && selectedApk != null, modifier = Modifier.fillMaxWidth()) {
                        Text("INSTALL APK IN CLOUD ANDROID")
                    }
                    Text("Display streaming, vCamera and vMic remain disabled until their guest-side transports are implemented.",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item {
            if (busy) CircularProgressIndicator()
            Text(message, color = MaterialTheme.colorScheme.secondary)
        }
    }
}
