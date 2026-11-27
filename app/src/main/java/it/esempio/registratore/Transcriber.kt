package it.esempio.registratore

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Transcribes an audio stream (16 kHz, mono, 16 bit) with the chosen speech recognition service.
 * The app passes the audio to it through a "pipe": the service doesn't use the microphone itself.
 *
 * Used both live (while recording) and to transcribe an already recorded or imported file.
 * All methods must be called on the main thread, except [send].
 */
class Transcriber(
    private val ctx: Context,
    private val service: ComponentName,
    /** true: the audio comes from a file and the service can be waited for; false: live, dropped if needed. */
    private val fromFileSource: Boolean,
    /** Where we are in the audio, in milliseconds (needed to know where each sentence is). */
    private val clockMs: () -> Long,
    private val callbacks: Listener,
) : LiveEngine {
    interface Listener {
        fun partial(textValue: String)
        fun sentence(textValue: String, startMs: Long, endMs: Long)
        /** Error that prevents the transcription from continuing. */
        fun reportError(codeValue: Int)
        /** The transcription is finished (after [finishInput]). */
        fun finished()
    }

    private companion object {
        const val LEAD_MS = 800L          // the first text arrives a bit after the start of the sentence
        const val FINAL_WAIT_MS = 4000L
        const val MAX_ERRORS = 8
    }

    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private val queue = LinkedBlockingQueue<ByteArray>(if (fromFileSource) 8 else 32)
    @Volatile private var pipeOut: OutputStream? = null
    private var pipeIn: ParcelFileDescriptor? = null
    @Volatile private var running = false
    @Volatile private var audioEnded = false
    @Volatile var bytesSent = 0L
        private set

    private var closingDown = false
    private var paused = false
    private var resultsReceived = false
    private var errorCount = 0
    private var sentenceStart = -1L
    private var lastSentenceEnd = 0L
    private var lastPartial = ""

    private val finishRunnable = Runnable { wrapUp() }

    override fun begin() {
        DebugLog.writeOut("recognition", "start · service=${service.flattenToShortString()} · fromFile=$fromFileSource")
        running = true
        recognizer = createRecognizer()
        Thread { writeLoop() }.apply { isDaemon = true; start() }
        startSession()
    }

    /**
     * Passes a piece of audio to the service. Can be called from any thread.
     * Live it never blocks; from a file it waits until the service is ready to receive it.
     * @return false if the transcriber has been stopped
     */
    override fun send(block: ByteArray): Boolean {
        if (!fromFileSource) return queue.offer(block) || running
        while (running) {
            if (queue.offer(block, 200, TimeUnit.MILLISECONDS)) return true
        }
        return false
    }

    /** Pause: closes the current session (the last sentence arrives anyway) and doesn't open new ones. */
    override fun pauseNow() {
        if (!running || paused || closingDown) return
        paused = true
        DebugLog.writeOut("recognition", "pause")
        closePipe()
        recognizer?.stopListening()
    }

    override fun resume() {
        if (!running || !paused) return
        paused = false
        DebugLog.writeOut("recognition", "resume")
        startSession()
    }

    /** No more audio will arrive: the service finishes the last sentence, then [Listener.finished] arrives. */
    override fun finishInput() {
        if (!running) return
        if (paused) {
            wrapUp()
            return
        }
        audioEnded = true
        // Live we don't wait too long: if the pipe is blocked we close anyway.
        if (!fromFileSource) handler.postDelayed({ closeStream() }, 1500)
    }

    /** Stops everything immediately, with no further calls to the [Listener]. */
    override fun tearDown() {
        running = false
        handler.removeCallbacksAndMessages(null)
        closePipe()
        recognizer?.destroy()
        recognizer = null
        queue.clear()
    }

    // ------------------------------------------------------------------

    private fun writeLoop() {
        var pendingBlock: ByteArray? = null
        while (running) {
            if (pendingBlock == null) {
                pendingBlock = queue.poll(200, TimeUnit.MILLISECONDS)
                if (pendingBlock == null) {
                    if (audioEnded) {
                        handler.post { closeStream() }
                        return
                    }
                    continue
                }
            }
            val out = pipeOut
            if (out == null) {
                Thread.sleep(50)
                continue
            }
            try {
                out.write(pendingBlock)
                bytesSent += pendingBlock.size
                pendingBlock = null
            } catch (e: IOException) {
                // The session is over: from a file retry with the next one, live let it go.
                DebugLog.writeOut("recognition", "writing to the pipe failed: ${e.message}")
                if (pipeOut === out) pipeOut = null
                if (!fromFileSource) pendingBlock = null
            }
        }
    }

    private fun closeStream() {
        if (!running || closingDown) return
        closingDown = true
        closePipe()
        recognizer?.stopListening()
        handler.postDelayed(finishRunnable, FINAL_WAIT_MS)
    }

    private fun wrapUp() {
        if (!running) return
        DebugLog.writeOut("recognition", "finished · audio sent ${bytesSent / 32000} s")
        sentence(lastPartial)   // a last sentence never confirmed is kept anyway
        tearDown()
        callbacks.finished()
    }

    private fun fail(codeValue: Int) {
        if (!running) return
        DebugLog.writeOut("recognition", "FAILED with error $codeValue · results received=$resultsReceived · errors=$errorCount")
        sentence(lastPartial)
        tearDown()
        callbacks.reportError(codeValue)
    }

    private fun createRecognizer(): SpeechRecognizer =
        SpeechRecognizer.createSpeechRecognizer(ctx, service).apply { setRecognitionListener(listener) }

    private fun startSession() {
        val r = recognizer ?: return
        DebugLog.writeOut("recognition", "new session · audio sent so far ${bytesSent / 32000} s")
        closePipe()
        val (readSide, writeSide) = ParcelFileDescriptor.createPipe()
        pipeIn = readSide
        pipeOut = ParcelFileDescriptor.AutoCloseOutputStream(writeSide)

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Languages.choice(ctx))
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readSide)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16_000)
            // Long session: results arrive in pieces without stopping at pauses.
            putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
        }
        r.startListening(intent)
    }

    /** Closes our copy of the "read" end: so if the service stops reading, writing doesn't stay blocked. */
    private fun closeReadSide() {
        try {
            pipeIn?.close()
        } catch (_: IOException) {
        }
        pipeIn = null
    }

    private fun closePipe() {
        val out = pipeOut
        pipeOut = null
        try {
            out?.close()
        } catch (_: IOException) {
        }
        closeReadSide()
    }

    private fun sentence(textValue: String?) {
        val cleaned = textValue?.trim().orEmpty()
        lastPartial = ""
        if (cleaned.isNotEmpty()) {
            val endPos = clockMs().coerceAtLeast(lastSentenceEnd)
            val startPos = if (sentenceStart >= 0) sentenceStart else maxOf(lastSentenceEnd, endPos - 15_000)
            callbacks.sentence(cleaned, startPos, endPos)
            lastSentenceEnd = endPos
        }
        sentenceStart = -1
        callbacks.partial("")
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            DebugLog.writeOut("recognition", "ready")
            closeReadSide()
        }

        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(results: Bundle) {
            errorCount = 0
            val p = firstOne(results)
            if (p.isNullOrBlank()) return
            if (sentenceStart < 0) sentenceStart = maxOf(lastSentenceEnd, clockMs() - LEAD_MS)
            lastPartial = p
            callbacks.partial(p)
        }

        override fun onSegmentResults(results: Bundle) {
            resultsReceived = true
            errorCount = 0
            sentence(firstOne(results))
        }

        override fun onEndOfSegmentedSession() {
            DebugLog.writeOut("recognition", "end of segmented session")
            sessionEnded()
        }

        override fun onResults(results: Bundle) {
            resultsReceived = true
            errorCount = 0
            sentence(firstOne(results))
            sessionEnded()
        }

        override fun onError(reportError: Int) = handleError(reportError)
    }

    private fun sessionEnded() {
        if (!running) return
        when {
            closingDown -> wrapUp()
            !paused -> startSession()
        }
    }

    private fun handleError(codeValue: Int) {
        if (!running) return
        DebugLog.writeOut("recognition", "error $codeValue · closing=$closingDown · results=$resultsReceived · errors=$errorCount")
        if (closingDown) {
            wrapUp()
            return
        }
        if (paused) return   // while paused, errors (silence, session closed) don't count
        when (codeValue) {
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS,
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> {
                fail(codeValue)
                return
            }
        }
        val silence = codeValue == SpeechRecognizer.ERROR_NO_MATCH || codeValue == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
        if (!silence) errorCount++
        if (errorCount > MAX_ERRORS || (!resultsReceived && errorCount >= 3)) {
            fail(codeValue)
            return
        }
        if (codeValue == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || codeValue == SpeechRecognizer.ERROR_SERVER_DISCONNECTED) {
            recognizer?.destroy()
            recognizer = createRecognizer()
        }
        handler.postDelayed({ if (running && !closingDown && !paused) startSession() }, 300)
    }

    private fun firstOne(b: Bundle): String? =
        b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
}

/** Understandable message for a speech recognition error code. */
fun recognitionErrorMessage(ctx: Context, codeValue: Int): String = ctx.getString(
    when (codeValue) {
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
        SpeechRecognizer.ERROR_NETWORK -> R.string.err_rete
        SpeechRecognizer.ERROR_AUDIO -> R.string.err_audio
        SpeechRecognizer.ERROR_SERVER -> R.string.err_server
        SpeechRecognizer.ERROR_CLIENT -> R.string.err_client
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
        SpeechRecognizer.ERROR_NO_MATCH -> R.string.err_nessun_parlato
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> R.string.err_occupato
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> R.string.err_permessi
        SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> R.string.err_troppe_richieste
        SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> R.string.err_disconnesso
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> R.string.err_lingua_non_supportata
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> R.string.err_lingua_non_disponibile
        ParakeetLive.MODEL_ERROR -> R.string.err_parakeet_dal_vivo
        else -> R.string.err_generico
    }
) + " ($codeValue)"
