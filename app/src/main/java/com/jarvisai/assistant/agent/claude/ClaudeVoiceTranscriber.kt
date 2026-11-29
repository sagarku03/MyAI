package com.jarvisai.assistant.agent.claude

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import com.jarvisai.assistant.data.audio.SpeechTranscriber
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Claude Code dictation: streams 16 kHz mono PCM from the microphone to the bridge (`/api/claude/voice`),
 * which relays it to Claude's speech-to-text endpoint using the active CLI session.
 */
class ClaudeVoiceTranscriber(
    private val client: ClaudeBridgeClient,
    private val language: () -> String
) : SpeechTranscriber {

    private val _latestAmplitude = MutableStateFlow(0.08f)
    override val latestAmplitude: StateFlow<Float> = _latestAmplitude.asStateFlow()

    private var socket: WebSocket? = null
    private var audioRecord: AudioRecord? = null
    private var recordJob: Job? = null
    private val recording = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)

    @Volatile private var pendingText = ""
    @Volatile private var committedText = ""
    @Volatile private var stopping = false
    @Volatile private var closed = CompletableSignal()
    private var callbacks: Callbacks? = null

    private class Callbacks(
        val scope: CoroutineScope,
        val onPartial: (String) -> Unit,
        val onFinal: (String) -> Unit,
        val onError: (String) -> Unit
    )

    @SuppressLint("MissingPermission")
    override fun startTranscriptionSession(
        scope: CoroutineScope,
        cascadeId: String,
        preCursorText: String,
        postCursorText: String,
        onPartialText: (String) -> Unit,
        onFinalText: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        if (recording.get()) cancelTranscriptionSession()
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, CHUNK * 4)
            )
        } catch (e: Exception) {
            onError("Microphone unavailable: ${e.message}")
            return
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            onError("Microphone unavailable")
            return
        }
        audioRecord = record
        pendingText = ""
        committedText = ""
        stopping = false
        closed = CompletableSignal()
        callbacks = Callbacks(scope, onPartialText, onFinalText, onError)
        recording.set(true)
        paused.set(false)

        socket = client.openVoice(language(), object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) = handleFrame(text)

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                closed.complete()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                closed.complete()
                if (!stopping) {
                    val msg = t.message ?: "Claude voice stream disconnected"
                    report { it.onError(msg) }
                    cancelTranscriptionSession()
                }
            }
        })

        recordJob = scope.launch(Dispatchers.IO) {
            try {
                record.startRecording()
                val buf = ByteArray(CHUNK)
                while (isActive && recording.get()) {
                    val read = record.read(buf, 0, buf.size)
                    if (read > 0 && !paused.get()) {
                        _latestAmplitude.value = amplitude(buf, read)
                        socket?.send(buf.toByteString(0, read))
                    } else if (paused.get()) {
                        _latestAmplitude.value = 0.08f
                        delay(40)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Audio capture error: ${e.message}")
            }
        }
    }

    private fun handleFrame(text: String) {
        val obj = runCatching { JSONObject(text) }.getOrNull() ?: return
        when (obj.optString("type")) {
            "TranscriptText", "partial" -> {
                val full = obj.optString("data", obj.optString("text", "")).trim()
                if (full.isNotEmpty()) {
                    val delta = if (committedText.isNotEmpty() && full.startsWith(committedText)) {
                        full.removePrefix(committedText).trimStart()
                    } else {
                        full
                    }
                    pendingText = delta
                    if (delta.isNotBlank()) report { it.onPartial(delta) }
                }
            }
            "TranscriptEndpoint", "final" -> {
                if (stopping) return
                val done = pendingText
                pendingText = ""
                if (done.isNotBlank()) {
                    committedText = obj.optString("data").takeIf { it.isNotBlank() }
                        ?: (committedText + " " + done).trim()
                    report { it.onFinal(done) }
                }
            }
            "TranscriptError", "error" -> {
                val msg = obj.optString("description")
                    .ifBlank { obj.optString("message") }
                    .ifBlank { "Claude voice transcription error" }
                report { it.onError(msg) }
                cancelTranscriptionSession()
            }
        }
    }

    private fun report(block: (Callbacks) -> Unit) {
        val cb = callbacks ?: return
        cb.scope.launch(Dispatchers.Main) { block(cb) }
    }

    override fun stopTranscriptionSession(onDone: ((String) -> Unit)?) {
        val cb = callbacks
        stopping = true
        stopAudio()
        val ws = socket
        if (ws == null) {
            onDone?.invoke(pendingText.also { pendingText = "" })
            return
        }
        ws.send("""{"type":"CloseStream"}""")
        val scope = cb?.scope ?: return
        scope.launch {
            withContext(Dispatchers.IO) { closed.await(3_000) }
            ws.close(1000, null)
            socket = null
            val rest = pendingText
            pendingText = ""
            callbacks = null
            onDone?.invoke(rest)
        }
    }

    override fun cancelTranscriptionSession() {
        stopAudio()
        socket?.cancel()
        socket = null
        pendingText = ""
        callbacks = null
    }

    override fun pauseTranscriptionSession() {
        paused.set(true)
    }

    override fun resumeTranscriptionSession() {
        paused.set(false)
    }

    private fun stopAudio() {
        recording.set(false)
        recordJob?.cancel()
        recordJob = null
        try {
            audioRecord?.stop()
        } catch (_: Exception) {
        }
        audioRecord?.release()
        audioRecord = null
        _latestAmplitude.value = 0.08f
    }

    private fun amplitude(buf: ByteArray, len: Int): Float {
        var sum = 0.0
        val samples = len / 2
        if (samples == 0) return 0.08f
        for (i in 0 until len - 1 step 2) {
            val s = ((buf[i].toInt() and 0xFF) or (buf[i + 1].toInt() shl 8)).toShort().toInt()
            sum += s * s
        }
        return (sqrt(sum / samples).toFloat() / 6500f).coerceIn(0.08f, 1f)
    }

    private class CompletableSignal {
        private val latch = CountDownLatch(1)
        fun complete() = latch.countDown()
        fun await(ms: Long) {
            latch.await(ms, TimeUnit.MILLISECONDS)
        }
    }

    private companion object {
        const val TAG = "ClaudeVoice"
        const val SAMPLE_RATE = 16000
        const val CHUNK = 3200
    }
}
