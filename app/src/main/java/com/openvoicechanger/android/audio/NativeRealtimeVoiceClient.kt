package com.openvoicechanger.android.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.min

/**
 * Native Android real-time client for OpenVoiceChanger's existing /ws/audio protocol.
 *
 * Wire protocol (from backend/services/audio_processor.py):
 *  - initial JSON: {sample_rate, chunk_size, ...settings}
 *  - binary: uint32 sequence LE + uint32 reserved LE + float32 PCM LE
 *  - response uses the same header and float32 PCM payload.
 *
 * The server performs AI inference. This class owns native mic capture, WebSocket
 * transport, conversion between Android PCM16 and the server's float32 PCM, and
 * native speaker playback. It does not run RVC models on the phone.
 */
class NativeRealtimeVoiceClient(
    private val serverBaseUrl: String,
    private val sampleRate: Int = 48_000,
    private val chunkSize: Int = 4096,
    private val listener: Listener
) {
    interface Listener {
        fun onState(state: String) {}
        fun onError(message: String, cause: Throwable? = null) {}
        fun onServerStatus(status: JSONObject) {}
        fun onInputLevel(rms: Float) {}
        fun onLatency(serverMs: Float) {}
    }

    private val running = AtomicBoolean(false)
    private val http = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    @Volatile private var socket: WebSocket? = null
    @Volatile private var recorder: AudioRecord? = null
    @Volatile private var track: AudioTrack? = null
    @Volatile private var aec: AcousticEchoCanceler? = null
    @Volatile private var ns: NoiseSuppressor? = null
    private var captureThread: Thread? = null
    private var playbackThread: Thread? = null
    private val playbackQueue = java.util.concurrent.ArrayBlockingQueue<ShortArray>(12)
    private val playbackLock = Any()
    private val playbackBytes = ByteArrayOutputStream()
    @Volatile private var socketReady = false
    @Volatile private var nextSequence = 0L

    fun connect() {
        if (!running.compareAndSet(false, true)) return
        val wsUrl = toWebSocketUrl(serverBaseUrl)
        listener.onState("connecting")
        val request = Request.Builder()
            .url(wsUrl)
            .header("Origin", serverBaseUrl.trimEnd('/'))
            .build()
        socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                socketReady = true
                val config = JSONObject()
                    .put("sample_rate", sampleRate)
                    .put("chunk_size", chunkSize)
                    .put("pitch_shift", 0.0)
                    .put("formant_shift", 0.0)
                    .put("f0_method", "pm")
                webSocket.send(config.toString())
                try {
                    startAudio()
                    listener.onState("connected")
                } catch (t: Throwable) {
                    listener.onError("Native audio could not start: ${t.message}", t)
                    disconnect()
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                handleBinaryResponse(bytes.toByteArray())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching {
                    val json = JSONObject(text)
                    if (json.optString("type") == "status") listener.onServerStatus(json)
                }.onFailure { Log.w(TAG, "Invalid server status JSON", it) }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                listener.onState("closing")
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                socketReady = false
                listener.onState("disconnected")
                stopAudio()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                socketReady = false
                listener.onError("WebSocket connection failed: ${t.message}", t)
                listener.onState("error")
                stopAudio()
            }
        })
    }

    private fun startAudio() {
        val minIn = AudioRecord.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val minOut = AudioTrack.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        check(minIn > 0) { "Microphone does not support ${sampleRate}Hz PCM16 (code $minIn)" }
        check(minOut > 0) { "Speaker does not support ${sampleRate}Hz PCM16 (code $minOut)" }

        val input = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
            )
            .setBufferSizeInBytes(max(minIn, chunkSize * 2 * 4))
            .build()
        check(input.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord initialization failed" }

        val output = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            )
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(max(minOut, chunkSize * 2 * 6))
            .build()
        check(output.state == AudioTrack.STATE_INITIALIZED) { "AudioTrack initialization failed" }

        recorder = input
        track = output
        if (AcousticEchoCanceler.isAvailable()) aec = AcousticEchoCanceler.create(input.audioSessionId)?.apply { enabled = true }
        if (NoiseSuppressor.isAvailable()) ns = NoiseSuppressor.create(input.audioSessionId)?.apply { enabled = true }
        input.startRecording()
        output.play()

        captureThread = thread(name = "OVC-NativeCapture", isDaemon = true) { captureLoop(input) }
        playbackThread = thread(name = "OVC-NativePlayback", isDaemon = true) { playbackLoop(output) }
    }

    private fun captureLoop(input: AudioRecord) {
        val shorts = ShortArray(chunkSize)
        try {
            while (running.get() && socketReady) {
                var offset = 0
                while (offset < shorts.size && running.get() && socketReady) {
                    val n = input.read(shorts, offset, shorts.size - offset, AudioRecord.READ_BLOCKING)
                    if (n < 0) throw IllegalStateException("AudioRecord.read failed: $n")
                    offset += n
                }
                if (offset != chunkSize || !running.get() || !socketReady) continue
                var sum = 0.0
                val payload = ByteBuffer.allocate(8 + chunkSize * 4).order(ByteOrder.LITTLE_ENDIAN)
                payload.putInt((nextSequence and 0xffffffffL).toInt())
                payload.putInt(0)
                for (sample in shorts) {
                    val value = sample / 32768.0f
                    payload.putFloat(value)
                    sum += value * value
                }
                listener.onInputLevel(kotlin.math.sqrt(sum / chunkSize).toFloat())
                val sent = socket?.send(ByteString.of(*payload.array()))
                if (sent != true) Log.w(TAG, "WebSocket send queue rejected audio frame")
                nextSequence++
            }
        } catch (t: Throwable) {
            if (running.get()) listener.onError("Microphone capture failed: ${t.message}", t)
        }
    }

    private fun handleBinaryResponse(frame: ByteArray) {
        if (frame.size < 8 || (frame.size - 8) % 4 != 0) return
        val buffer = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN)
        val seq = buffer.int
        val serverHundredths = buffer.int
        listener.onLatency(serverHundredths / 100f)
        val count = (frame.size - 8) / 4
        val pcm = ShortArray(count)
        for (i in 0 until count) {
            val value = buffer.float.coerceIn(-1f, 1f)
            pcm[i] = (value * if (value < 0f) 32768f else 32767f).toInt().toShort()
        }
        if (!playbackQueue.offer(pcm)) {
            playbackQueue.poll()
            playbackQueue.offer(pcm)
        }
    }

    private fun playbackLoop(output: AudioTrack) {
        try {
            while (running.get() || playbackQueue.isNotEmpty()) {
                val samples = playbackQueue.poll()
                if (samples == null) {
                    Thread.sleep(2)
                    continue
                }
                var offset = 0
                while (offset < samples.size && (running.get() || playbackQueue.isNotEmpty())) {
                    val written = output.write(samples, offset, samples.size - offset, AudioTrack.WRITE_BLOCKING)
                    if (written < 0) throw IllegalStateException("AudioTrack.write failed: $written")
                    offset += written
                }
            }
        } catch (t: Throwable) {
            if (running.get()) listener.onError("Speaker playback failed: ${t.message}", t)
        }
    }

    fun sendSettings(settings: JSONObject) {
        if (socketReady) socket?.send(settings.toString())
    }

    fun disconnect() {
        if (!running.getAndSet(false)) return
        socketReady = false
        socket?.close(1000, "User stopped")
        socket = null
        stopAudio()
        listener.onState("disconnected")
    }

    private fun stopAudio() {
        runCatching { recorder?.stop() }
        runCatching { track?.pause() }
        captureThread?.interrupt()
        playbackThread?.interrupt()
        runCatching { captureThread?.join(500) }
        runCatching { playbackThread?.join(500) }
        runCatching { aec?.release() }
        runCatching { ns?.release() }
        runCatching { recorder?.release() }
        runCatching { track?.flush(); track?.stop(); track?.release() }
        recorder = null
        track = null
        aec = null
        ns = null
        captureThread = null
        playbackThread = null
        playbackQueue.clear()
    }

    private fun toWebSocketUrl(raw: String): String {
        val base = raw.trim().trimEnd('/')
        require(base.startsWith("https://") || base.startsWith("http://")) { "Server URL must start with http:// or https://" }
        val wsBase = when {
            base.startsWith("https://") -> "wss://" + base.removePrefix("https://")
            else -> "ws://" + base.removePrefix("http://")
        }
        return "$wsBase/ws/audio"
    }

    companion object { private const val TAG = "NativeOVC" }
}
