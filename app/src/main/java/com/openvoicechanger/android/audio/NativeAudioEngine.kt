package com.openvoicechanger.android.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Native PCM16 audio I/O engine.
 *
 * This class deliberately knows nothing about the server's WebSocket framing.
 * The caller must forward captured frames using the backend's verified protocol
 * and pass decoded converted PCM frames to playConvertedPcm().
 */
class NativeAudioEngine(
    private val sampleRate: Int = 48_000,
    private val channelCount: Int = 1,
    private val frameDurationMs: Int = 20
) {
    fun interface CaptureListener {
        fun onPcmFrame(pcm16le: ByteArray)
    }

    interface Listener {
        fun onStarted() {}
        fun onStopped() {}
        fun onError(message: String, cause: Throwable? = null) {}
        fun onInputLevel(rms: Float) {}
        fun onOutputUnderrun() {}
    }

    private val running = AtomicBoolean(false)
    private val playbackQueue = ArrayBlockingQueue<ByteArray>(48)
    @Volatile private var recorder: AudioRecord? = null
    @Volatile private var player: AudioTrack? = null
    @Volatile private var aec: AcousticEchoCanceler? = null
    @Volatile private var ns: NoiseSuppressor? = null
    @Volatile private var listener: Listener? = null
    private var captureThread: Thread? = null
    private var playbackThread: Thread? = null

    val bytesPerFrame: Int
        get() = sampleRate * frameDurationMs / 1000 * channelCount * 2

    @Synchronized
    fun start(captureListener: CaptureListener, events: Listener = object : Listener {}) {
        if (!running.compareAndSet(false, true)) return
        listener = events
        try {
            require(sampleRate in 8_000..96_000) { "Unsupported sample rate: $sampleRate" }
            require(channelCount == 1 || channelCount == 2) { "Only mono/stereo PCM is supported" }
            val inputMask = if (channelCount == 1) AudioFormat.CHANNEL_IN_MONO else AudioFormat.CHANNEL_IN_STEREO
            val outputMask = if (channelCount == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
            val minIn = AudioRecord.getMinBufferSize(sampleRate, inputMask, AudioFormat.ENCODING_PCM_16BIT)
            val minOut = AudioTrack.getMinBufferSize(sampleRate, outputMask, AudioFormat.ENCODING_PCM_16BIT)
            check(minIn > 0) { "AudioRecord does not support this audio format ($minIn)" }
            check(minOut > 0) { "AudioTrack does not support this audio format ($minOut)" }

            val frameBytes = bytesPerFrame
            val inBuffer = maxOf(minIn, frameBytes * 4)
            val outBuffer = maxOf(minOut, frameBytes * 8)

            val input = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setChannelMask(inputMask)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setBufferSizeInBytes(inBuffer)
                .build()
            check(input.state == AudioRecord.STATE_INITIALIZED) { "Microphone initialization failed" }

            val output = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setChannelMask(outputMask)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(outBuffer)
                .build()
            check(output.state == AudioTrack.STATE_INITIALIZED) { "Speaker output initialization failed" }

            recorder = input
            player = output
            if (AcousticEchoCanceler.isAvailable()) {
                aec = AcousticEchoCanceler.create(input.audioSessionId)?.apply { enabled = true }
            }
            if (NoiseSuppressor.isAvailable()) {
                ns = NoiseSuppressor.create(input.audioSessionId)?.apply { enabled = true }
            }

            input.startRecording()
            output.play()
            captureThread = thread(name = "OVC-AudioCapture", isDaemon = true) {
                captureLoop(input, captureListener, frameBytes)
            }
            playbackThread = thread(name = "OVC-AudioPlayback", isDaemon = true) {
                playbackLoop(output)
            }
            events.onStarted()
        } catch (t: Throwable) {
            stopInternal()
            events.onError("Could not start native audio engine: ${t.message}", t)
        }
    }

    private fun captureLoop(input: AudioRecord, sink: CaptureListener, frameBytes: Int) {
        val readBuffer = ByteArray(frameBytes)
        try {
            while (running.get()) {
                var offset = 0
                while (offset < frameBytes && running.get()) {
                    val count = input.read(readBuffer, offset, frameBytes - offset, AudioRecord.READ_BLOCKING)
                    if (count < 0) throw IllegalStateException("AudioRecord read failed: $count")
                    offset += count
                }
                if (offset == frameBytes && running.get()) {
                    listener?.onInputLevel(rmsPcm16(readBuffer))
                    sink.onPcmFrame(readBuffer.copyOf())
                }
            }
        } catch (t: Throwable) {
            if (running.get()) listener?.onError("Microphone capture failed: ${t.message}", t)
        }
    }

    /**
     * Enqueues one decoded PCM16 little-endian frame returned by the voice server.
     * Oldest queued audio is dropped if the bounded queue is full to avoid growing latency.
     */
    fun playConvertedPcm(pcm16le: ByteArray) {
        if (!running.get() || pcm16le.isEmpty()) return
        if (!playbackQueue.offer(pcm16le.copyOf())) {
            playbackQueue.poll()
            playbackQueue.offer(pcm16le.copyOf())
            listener?.onOutputUnderrun()
        }
    }

    private fun playbackLoop(output: AudioTrack) {
        try {
            while (running.get() || playbackQueue.isNotEmpty()) {
                val frame = playbackQueue.poll()
                if (frame == null) {
                    try { Thread.sleep(2) } catch (_: InterruptedException) { break }
                    continue
                }
                var offset = 0
                while (offset < frame.size && (running.get() || playbackQueue.isNotEmpty())) {
                    val written = output.write(frame, offset, frame.size - offset, AudioTrack.WRITE_BLOCKING)
                    if (written < 0) throw IllegalStateException("AudioTrack write failed: $written")
                    offset += written
                }
            }
        } catch (t: Throwable) {
            if (running.get()) listener?.onError("Speaker playback failed: ${t.message}", t)
        }
    }

    @Synchronized
    fun stop() {
        if (!running.getAndSet(false)) return
        stopInternal()
        listener?.onStopped()
    }

    private fun stopInternal() {
        running.set(false)
        runCatching { recorder?.stop() }
        runCatching { player?.pause() }
        captureThread?.interrupt()
        playbackThread?.interrupt()
        runCatching { captureThread?.join(500) }
        runCatching { playbackThread?.join(500) }
        runCatching { aec?.release() }
        runCatching { ns?.release() }
        runCatching { recorder?.release() }
        runCatching { player?.flush(); player?.stop(); player?.release() }
        aec = null
        ns = null
        recorder = null
        player = null
        captureThread = null
        playbackThread = null
        playbackQueue.clear()
    }

    private fun rmsPcm16(bytes: ByteArray): Float {
        if (bytes.size < 2) return 0f
        var sum = 0.0
        var count = 0
        var i = 0
        while (i + 1 < bytes.size) {
            val sample = ((bytes[i + 1].toInt() shl 8) or (bytes[i].toInt() and 0xff)).toShort().toInt()
            val normalized = sample / 32768.0
            sum += normalized * normalized
            count++
            i += 2
        }
        return if (count == 0) 0f else kotlin.math.sqrt(sum / count).toFloat()
    }
}
