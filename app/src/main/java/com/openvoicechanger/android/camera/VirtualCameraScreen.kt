package com.openvoicechanger.android.camera

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.openvoicechanger.android.cloud.CloudVmClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

private const val XCAM_WORKFLOW =
    "https://github.com/Mr-xVoidExecutor/ShadowOS/actions/workflows/build-vcamera-module.yml"
private const val XCAM_SOURCE = "https://github.com/hazbu/xCam"
private const val AOSP_VCAM =
    "https://android.googlesource.com/platform/frameworks/av/+/main/services/camera/virtualcamera/"

@Composable
fun VirtualCameraScreen() {
    val context = LocalContext.current
    val client = remember { CloudVmClient(context) }
    val scope = rememberCoroutineScope()
    var vmState by remember { mutableStateOf("CHECKING") }
    var cameraCapability by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("Checking cloud guest capabilities…") }
    var busy by remember { mutableStateOf(false) }

    fun open(url: String) {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }

    fun install(uri: Uri) {
        if (busy) return
        scope.launch {
            busy = true
            message = "Copying selected APK and uploading it to the cloud guest…"
            var apk: File? = null
            try {
                val uploadFile = withContext(Dispatchers.IO) {
                    val target = File(context.cacheDir, "shadowos-xcam-module.apk")
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        target.outputStream().use { output -> input.copyTo(output) }
                    } ?: throw IOException("Cannot read the selected APK")
                    if (target.length() < 1024L) throw IOException("Selected APK is empty or invalid")
                    target
                }
                apk = uploadFile
                val result = withContext(Dispatchers.IO) { client.installApk(uploadFile) }
                message = if (result.optBoolean("installed", true)) {
                    "xCam APK installed in the guest. Activation still requires guest root and a compatible Xposed framework."
                } else {
                    "Guest returned: " + result.toString().take(240)
                }
            } catch (error: Exception) {
                message = error.message ?: "APK installation failed"
            } finally {
                apk?.delete()
                busy = false
            }
        }
    }

    val apkPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) install(uri) }

    LaunchedEffect(Unit) {
        try {
            val status = withContext(Dispatchers.IO) { client.status() }
            vmState = status.state.uppercase()
            cameraCapability = status.camera
            message = if (status.camera) {
                "Provider reports camera capability. Install xCam and verify guest-side framework activation."
            } else {
                "Emuly currently reports camera passthrough unavailable. xCam can be installed, but it will not become active without guest root and an Xposed framework."
            }
        } catch (error: Exception) {
            vmState = "UNKNOWN"
            message = error.message ?: "Could not read cloud guest capabilities."
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Virtual Camera", style = MaterialTheme.typography.headlineSmall)
        Text("Camera1 • Camera2 • CameraX target", color = MaterialTheme.colorScheme.primary)

        Card(Modifier.fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("CLOUD GUEST", style = MaterialTheme.typography.labelLarge)
                Text(vmState, style = MaterialTheme.typography.titleLarge)
                Text(
                    if (cameraCapability) "Provider camera capability: available"
                    else "Provider camera capability: unavailable",
                    color = MaterialTheme.colorScheme.secondary
                )
                Text(message, style = MaterialTheme.typography.bodyMedium)
                if (busy) CircularProgressIndicator()
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("xCam GUEST MODULE", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Build the pinned Android 16 module from GitHub Actions, extract app-debug.apk, " +
                        "then install it into the running guest. Installing the APK alone does not activate hooks.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Button(
                    onClick = { open(XCAM_WORKFLOW) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("OPEN xCam BUILD / DOWNLOAD") }
                OutlinedButton(
                    onClick = { apkPicker.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) },
                    enabled = !busy && vmState == "ONLINE",
                    modifier = Modifier.fillMaxWidth()
                ) { Text("INSTALL xCam APK TO CLOUD VM") }
                OutlinedButton(
                    onClick = { open(XCAM_SOURCE) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("UPSTREAM xCam SOURCE") }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("REQUIRED TO ACTIVATE", style = MaterialTheme.typography.titleMedium)
                Text("1. Guest Android must be rooted.")
                Text("2. Install a compatible LSPosed / Vector / LibXposed framework inside the guest.")
                Text("3. Enable xCam in the framework and reboot the guest if requested.")
                Text("4. Select an owned video or image in xCam and test preview, photo capture and recording.")
                Text(
                    "Current Emuly integration does not provide root or Xposed installation controls. " +
                        "If the guest blocks these requirements, system-wide camera injection cannot be enabled here.",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        OutlinedButton(
            onClick = { open(AOSP_VCAM) },
            modifier = Modifier.fillMaxWidth()
        ) { Text("AOSP SYSTEM CAMERA HAL DESIGN") }
    }
}
