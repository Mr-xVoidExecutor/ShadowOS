package com.openvoicechanger.android

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.DownloadManager
import android.content.Intent
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.os.Environment
import android.view.Gravity
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import android.util.Base64
import android.provider.MediaStore
import java.io.File
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.openvoicechanger.android.audio.NativeRealtimeVoiceClient

class MainActivity : AppCompatActivity() {
    private lateinit var root: FrameLayout
    private lateinit var web: WebView
    private lateinit var progress: ProgressBar
    private lateinit var message: TextView
    private var pendingPermission: PermissionRequest? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var nativeVoiceClient: NativeRealtimeVoiceClient? = null
    private var nativeStatusView: TextView? = null
    private var nativeStartButton: Button? = null
    private var pendingNativeUrl: String? = null
    private val prefs by lazy { getSharedPreferences("ovc_client", MODE_PRIVATE) }

    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val request = pendingPermission
        pendingPermission = null
        if (granted && request != null &&
            request.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)) {
            request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
        } else request?.deny()
    }

    private val askNativeMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val url = pendingNativeUrl
        pendingNativeUrl = null
        if (granted && url != null) startNativeVoice(url) else nativeStatusView?.text = "Microphone permission denied"
    }

    private val pickFile = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val callback = fileCallback
        fileCallback = null
        if (callback != null) {
            val data = result.data
            val uris = if (result.resultCode == Activity.RESULT_OK) {
                when {
                    data?.clipData != null -> Array(data.clipData!!.itemCount) { data.clipData!!.getItemAt(it).uri }
                    data?.data != null -> arrayOf(data.data!!)
                    else -> emptyArray()
                }
            } else emptyArray()
            callback.onReceiveValue(uris)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(9, 9, 15)
        window.navigationBarColor = Color.rgb(9, 9, 15)
        root = FrameLayout(this)
        setContentView(root)
        val saved = prefs.getString(KEY_URL, null)
        if (saved.isNullOrBlank()) showConnect() else openStudio(saved)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun showConnect() {
        root.removeAllViews()
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(28), dp(24), dp(28))
            setBackgroundColor(Color.rgb(9, 9, 15))
        }
        val title = TextView(this).apply {
            text = "OpenVoiceChanger"
            textSize = 28f
            setTextColor(Color.WHITE)
            setTypeface(null, android.graphics.Typeface.BOLD)
        }
        val description = TextView(this).apply {
            text = "Connect to your OpenVoiceChanger server to use the original studio, AI models and real-time voice conversion."
            textSize = 15f
            setTextColor(Color.LTGRAY)
            setPadding(0, dp(12), 0, dp(22))
        }
        val input = EditText(this).apply {
            hint = "https://your-server.example.com"
            setSingleLine(true)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundColor(Color.rgb(31, 31, 43))
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            setText(prefs.getString(KEY_URL, ""))
        }
        val help = TextView(this).apply {
            text = "Enter the URL that serves the original OpenVoiceChanger web studio. HTTPS is required for microphone access on remote servers."
            textSize = 12f
            setTextColor(Color.LTGRAY)
            setPadding(0, dp(12), 0, dp(12))
        }
        val error = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.rgb(255, 130, 130))
        }
        val connect = Button(this).apply {
            text = "CONNECT"
            setOnClickListener {
                val url = normalizeUrl(input.text.toString())
                if (url == null) error.text = "Enter a valid http:// or https:// server URL."
                else {
                    prefs.edit().putString(KEY_URL, url).apply()
                    openStudio(url)
                }
            }
        }
        page.addView(title)
        page.addView(description)
        page.addView(input, LinearLayout.LayoutParams(-1, dp(54)))
        page.addView(help)
        page.addView(error)
        page.addView(connect, LinearLayout.LayoutParams(-1, dp(52)))
        val nativeButton = Button(this).apply {
            text = "NATIVE REAL-TIME VOICE"
            setOnClickListener { openNativeVoice(prefs.getString(KEY_URL, "") ?: "") }
        }
        page.addView(nativeButton, LinearLayout.LayoutParams(-1, dp(52)))
        root.addView(page)
    }

    private fun openNativeVoice(initialUrl: String) {
        root.removeAllViews()
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(28), dp(22), dp(22))
            setBackgroundColor(Color.rgb(9, 9, 15))
        }
        val title = TextView(this).apply {
            text = "Native Real-time Voice"
            textSize = 25f
            setTextColor(Color.WHITE)
            setTypeface(null, android.graphics.Typeface.BOLD)
        }
        val info = TextView(this).apply {
            text = "Android microphone → native WebSocket → OpenVoiceChanger AI server → Android speaker"
            textSize = 14f
            setTextColor(Color.LTGRAY)
            setPadding(0, dp(12), 0, dp(20))
        }
        val url = EditText(this).apply {
            hint = "https://your-server.example.com"
            setSingleLine(true)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setBackgroundColor(Color.rgb(31, 31, 43))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setText(initialUrl)
        }
        nativeStatusView = TextView(this).apply {
            text = "Disconnected"
            textSize = 14f
            setTextColor(Color.rgb(190, 190, 210))
            setPadding(0, dp(20), 0, dp(20))
        }
        nativeStartButton = Button(this).apply {
            text = "START NATIVE AUDIO"
            setOnClickListener {
                val server = normalizeUrl(url.text.toString())
                if (server == null) {
                    nativeStatusView?.text = "Enter a valid server URL"
                } else {
                    prefs.edit().putString(KEY_URL, server).apply()
                    if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        startNativeVoice(server)
                    } else {
                        pendingNativeUrl = server
                        askNativeMic.launch(Manifest.permission.RECORD_AUDIO)
                    }
                }
            }
        }
        val stop = Button(this).apply {
            text = "STOP AUDIO"
            setOnClickListener {
                nativeVoiceClient?.disconnect()
                nativeVoiceClient = null
                nativeStatusView?.text = "Disconnected"
                nativeStartButton?.isEnabled = true
            }
        }
        val webButton = Button(this).apply {
            text = "OPEN ORIGINAL STUDIO"
            setOnClickListener { openStudio(normalizeUrl(url.text.toString()) ?: initialUrl) }
        }
        page.addView(title)
        page.addView(info)
        page.addView(url, LinearLayout.LayoutParams(-1, dp(54)))
        page.addView(nativeStatusView)
        page.addView(nativeStartButton, LinearLayout.LayoutParams(-1, dp(52)))
        page.addView(stop, LinearLayout.LayoutParams(-1, dp(52)))
        page.addView(webButton, LinearLayout.LayoutParams(-1, dp(52)))
        root.addView(page)
    }

    private fun startNativeVoice(server: String) {
        nativeVoiceClient?.disconnect()
        nativeStatusView?.text = "Connecting to native audio WebSocket…"
        nativeStartButton?.isEnabled = false
        nativeVoiceClient = NativeRealtimeVoiceClient(server, listener = object : NativeRealtimeVoiceClient.Listener {
            override fun onState(state: String) {
                runOnUiThread {
                    nativeStatusView?.text = "Native audio: $state"
                    nativeStartButton?.isEnabled = state == "disconnected" || state == "error"
                }
            }
            override fun onError(message: String, cause: Throwable?) {
                runOnUiThread { nativeStatusView?.text = message }
            }
            override fun onServerStatus(status: org.json.JSONObject) {
                runOnUiThread {
                    val model = status.optString("active_model", "No model selected")
                    val mode = status.optString("mode", "unknown")
                    nativeStatusView?.text = "Connected • $mode • $model"
                }
            }
            override fun onLatency(serverMs: Float) {
                runOnUiThread {
                    val previous = nativeStatusView?.text?.toString()?.substringBefore(" • server") ?: "Native audio: connected"
                    nativeStatusView?.text = "$previous • server ${serverMs}ms"
                }
            }
        })
        nativeVoiceClient?.connect()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun openStudio(baseUrl: String) {
        root.removeAllViews()
        web = WebView(this)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
        }
        message = TextView(this).apply {
            text = "Loading OpenVoiceChanger…"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(24, 24, 34))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            visibility = View.GONE
        }

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            userAgentString = "$userAgentString OpenVoiceChangerAndroid/1.0"
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false)
        web.addJavascriptInterface(BlobDownloadBridge(), "OVCAndroid")

        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val target = request.url
                val base = Uri.parse(baseUrl)
                if (target.scheme == base.scheme && target.host == base.host && target.port == base.port) return false
                if (target.scheme == "https" || target.scheme == "http") {
                    startActivity(Intent(Intent.ACTION_VIEW, target))
                }
                return true
            }

            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                progress.visibility = View.VISIBLE
                message.visibility = View.GONE
            }

            override fun onPageFinished(view: WebView, url: String) {
                progress.visibility = View.GONE
                view.evaluateJavascript(DOWNLOAD_BRIDGE_SCRIPT, null)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    message.text = "Cannot load the studio. Check the server URL, network and frontend build. Use SERVER to change the URL."
                    message.visibility = View.VISIBLE
                }
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread {
                    if (!request.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)) {
                        request.deny()
                    } else if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
                    } else {
                        pendingPermission = request
                        askMic.launch(Manifest.permission.RECORD_AUDIO)
                    }
                }
            }

            override fun onShowFileChooser(
                webView: WebView?,
                callback: ValueCallback<Array<Uri>>?,
                params: FileChooserParams?
            ): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/*", "application/octet-stream"))
                }
                pickFile.launch(intent)
                return true
            }
        }

        web.setDownloadListener { url, userAgent, _, mimeType, _ ->
            runCatching {
                val request = DownloadManager.Request(Uri.parse(url))
                    .setMimeType(mimeType)
                    .addRequestHeader("User-Agent", userAgent)
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "OpenVoiceChanger-output.wav")
                (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(request)
                Toast.makeText(this, "Download started", Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(this, "Download failed: ${it.message}", Toast.LENGTH_LONG).show()
            }
        }

        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(6), 0)
            setBackgroundColor(Color.rgb(17, 17, 26))
        }
        val brand = TextView(this).apply {
            text = "OpenVoiceChanger"
            textSize = 14f
            setTextColor(Color.WHITE)
            setTypeface(null, android.graphics.Typeface.BOLD)
        }
        val spacer = View(this)
        val server = Button(this).apply {
            text = "SERVER"
            textSize = 10f
            setOnClickListener { showConnect() }
        }
        val reload = Button(this).apply {
            text = "RELOAD"
            textSize = 10f
            setOnClickListener { web.reload() }
        }
        toolbar.addView(brand)
        toolbar.addView(spacer, LinearLayout.LayoutParams(0, 1, 1f))
        toolbar.addView(server)
        toolbar.addView(reload)
        page.addView(toolbar, LinearLayout.LayoutParams(-1, dp(48)))

        val webFrame = FrameLayout(this)
        webFrame.addView(web, FrameLayout.LayoutParams(-1, -1))
        webFrame.addView(progress, FrameLayout.LayoutParams(-1, dp(3), Gravity.TOP))
        webFrame.addView(message, FrameLayout.LayoutParams(-1, dp(54), Gravity.BOTTOM))
        page.addView(webFrame, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(page)
        web.loadUrl(baseUrl)
    }

    inner class BlobDownloadBridge {
        @JavascriptInterface
        fun saveBlob(fileName: String, mimeType: String, base64Data: String) {
            runCatching {
                val safeName = fileName.substringAfterLast('/').substringAfterLast('\\')
                    .replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "voice-output.wav" }
                val bytes = Base64.decode(base64Data, Base64.DEFAULT)
                if (Build.VERSION.SDK_INT >= 29) {
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                        put(MediaStore.MediaColumns.MIME_TYPE, mimeType.ifBlank { "audio/wav" })
                        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/OpenVoiceChanger")
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                    val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: error("Could not create download file")
                    contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                        ?: error("Could not write download file")
                    values.clear()
                    values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    contentResolver.update(uri, values, null, null)
                } else {
                    val directory = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "OpenVoiceChanger")
                    directory.mkdirs()
                    File(directory, safeName).writeBytes(bytes)
                }
                runOnUiThread { Toast.makeText(this@MainActivity, "Saved to Downloads/OpenVoiceChanger", Toast.LENGTH_LONG).show() }
            }.onFailure {
                runOnUiThread { Toast.makeText(this@MainActivity, "Audio save failed: ${it.message}", Toast.LENGTH_LONG).show() }
            }
        }
    }

    private fun normalizeUrl(raw: String): String? {
        val value = raw.trim().trimEnd('/')
        val uri = runCatching { Uri.parse(value) }.getOrNull() ?: return null
        if ((uri.scheme != "http" && uri.scheme != "https") || uri.host.isNullOrBlank()) return null
        if (uri.userInfo != null || uri.query != null || uri.fragment != null) return null
        return value
    }

    override fun onBackPressed() {
        if (::web.isInitialized && web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        if (::web.isInitialized) {
            web.stopLoading()
            web.destroy()
        }
        super.onDestroy()
    }

    companion object {
        private const val KEY_URL = "backend_url"
        private val DOWNLOAD_BRIDGE_SCRIPT = """
            (function() {
              if (window.__ovcAndroidDownloadBridge) return;
              window.__ovcAndroidDownloadBridge = true;
              document.addEventListener('click', function(event) {
                var anchor = event.target.closest && event.target.closest('a[download]');
                if (!anchor || !anchor.href || !anchor.href.startsWith('blob:')) return;
                event.preventDefault();
                var name = anchor.getAttribute('download') || 'voice-output.wav';
                fetch(anchor.href).then(function(response) { return response.blob(); }).then(function(blob) {
                  var reader = new FileReader();
                  reader.onloadend = function() {
                    var data = String(reader.result).split(',')[1] || '';
                    window.OVCAndroid.saveBlob(name, blob.type || 'audio/wav', data);
                  };
                  reader.readAsDataURL(blob);
                });
              }, true);
            })();
        """.trimIndent()
    }
}
