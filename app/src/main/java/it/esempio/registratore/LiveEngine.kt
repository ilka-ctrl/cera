package it.esempio.registratore

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.Vad
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.log10
import kotlin.math.max

/** Who transcribes while recording: the speech recognition service (Google or others) or Parakeet on the phone. */
interface LiveEngine {
    fun begin()
    /** Feeds 16 kHz, mono, 16-bit audio. From any thread, non-blocking. */
    fun send(block: ByteArray): Boolean
    fun pauseNow()
    fun resume()
    /** No more audio will arrive: finishes the last sentence, then calls [Transcriber.Listener.finished]. */
    fun finishInput()
    /** Stops everything immediately, with no further listener calls. */
    fun tearDown()
}

/**
 * Live transcription with Parakeet, entirely on the phone: the audio is split into sentences at pauses
 * (found by Silero VAD if enabled, otherwise by the volume; at most ~20 s each) and each sentence
 * is transcribed as soon as it ends.
 * So the text arrives sentence by sentence, a few seconds late, not word by word.
 * Calls to the [Transcriber.Listener] arrive on the main thread.
 */
class ParakeetLive(
    private val ctx: Context,
    private val callbacks: Transcriber.Listener,
) : LiveEngine {

    companion object {
        /** Error code (not a SpeechRecognizer error): model missing or not loaded. */
        const val MODEL_ERROR = -100
        private const val HZ = 16_000
        private const val FRAME_SIZE = 480                 // 30 ms
        private const val FRAME_MS = 30
        private const val PAUSE_FRAMES = 20            // 0.6 s of silence closes the sentence
        private const val PREROLL_FRAMES = 7             // ~0.2 s kept before speech starts
        private const val MAX_FRAMES = 667             // ~20 s: beyond that it is cut anyway
        private const val SEARCH_FRAMES = 100           // where to look for the quietest point (last 3 s)
        private const val MIN_SPEECH = 8                  // less than ~0.25 s of speech: discarded
    }

    private val handler = Handler(Looper.getMainLooper())
    private val queue = LinkedBlockingQueue<ByteArray>()
    @Volatile private var running = false
    @Volatile private var endPos = false
    private var thread: Thread? = null

    override fun begin() {
        running = true
        thread = Thread({ loop() }, "parakeet-live").apply {
            isDaemon = true
            start()
        }
    }

    override fun send(block: ByteArray): Boolean {
        if (!running) return false
        queue.offer(block)
        return true
    }

    // No audio arrives while paused: nothing to do (the ongoing sentence closes on resume, if there is a pause).
    override fun pauseNow() {}

    override fun resume() {}

    override fun finishInput() {
        endPos = true
    }

    override fun tearDown() {
        running = false
        thread?.interrupt()
        queue.clear()
    }

    private fun loop() {
        val startPos = System.currentTimeMillis()
        val recognizer: OfflineRecognizer = try {
            Parakeet.createRecognizerFor(ctx, 2)
        } catch (e: Throwable) {
            DebugLog.reportError("live", "Parakeet not loaded", e)
            if (running) handler.post { if (running) callbacks.reportError(MODEL_ERROR) }
            running = false
            return
        }
        DebugLog.writeOut("live", "Parakeet loaded in ${System.currentTimeMillis() - startPos} ms")
        // With Silero (if enabled in the settings) the sentences are found by a voice detector;
        // otherwise by the volume. If Silero doesn't load, the volume is used.
        val vad: Vad? = if (SileroVad.enabled(ctx)) {
            try {
                SileroVad.create(ctx, minSilenceS = 0.5f, maxSpeechS = 20f)
            } catch (e: Throwable) {
                DebugLog.reportError("live", "Silero not loaded: using the volume", e)
                null
            }
        } else null
        DebugLog.writeOut("live", if (vad != null) "sentences found with Silero" else "sentences found with the volume")
        try {
            if (vad != null) processWithSilero(recognizer, vad) else process(recognizer)
        } catch (_: InterruptedException) {
        } catch (e: Throwable) {
            DebugLog.reportError("live", "error", e)
        } finally {
            vad?.release()
            recognizer.release()
        }
        if (running) handler.post {
            if (running) {
                running = false
                callbacks.finished()
            }
        }
    }

    /** Like [process], but the sentences are found by Silero. */
    private fun processWithSilero(recognizer: OfflineRecognizer, vad: Vad) {
        fun drain() {
            while (!vad.empty()) {
                val seg = vad.front()
                vad.pop()
                // Too short (a cough, a click): skipped.
                if (seg.samples.size < HZ / 4) continue
                val textValue = Parakeet.recognize(recognizer, seg.samples)
                val fromPos = seg.start.toLong() * 1000 / HZ
                val a = fromPos + seg.samples.size.toLong() * 1000 / HZ
                if (textValue.isNotEmpty() && running) handler.post { if (running) callbacks.sentence(textValue, fromPos, a) }
            }
        }
        while (running) {
            val block = queue.poll(200, TimeUnit.MILLISECONDS)
            if (block == null) {
                if (endPos && queue.isEmpty()) {
                    // The sentence still open is closed and transcribed.
                    vad.flush()
                    drain()
                    return
                }
                continue
            }
            val samples = FloatArray(block.size / 2) {
                ((block[2 * it].toInt() and 0xff) or (block[2 * it + 1].toInt() shl 8)).toShort() / 32768f
            }
            vad.acceptWaveform(samples)
            drain()
        }
    }

    /** Splits the audio into sentences and transcribes them as it goes. */
    private fun process(recognizer: OfflineRecognizer) {
        // Frames of the ongoing sentence (with their level) and the index of the first one.
        val frames = ArrayList<FloatArray>()
        val levels = ArrayList<Float>()
        var firstFrame = 0L
        var counted = 0L                // total frames received (= time, in 30 ms steps)
        var speaking = false
        var silence = 0
        var speechFrames = 0
        var noise = -60f               // background noise level (adapts)
        val current = FloatArray(FRAME_SIZE)
        var filled = 0

        fun transcribe(howManyItems: Int) {
            if (howManyItems <= 0) return
            if (speechFrames >= MIN_SPEECH) {
                val samplesBuf = FloatArray(howManyItems * FRAME_SIZE)
                for (i in 0 until howManyItems) System.arraycopy(frames[i], 0, samplesBuf, i * FRAME_SIZE, FRAME_SIZE)
                val textValue = Parakeet.recognize(recognizer, samplesBuf)
                val fromPos = firstFrame * FRAME_MS
                val a = (firstFrame + howManyItems) * FRAME_MS
                if (textValue.isNotEmpty() && running) handler.post { if (running) callbacks.sentence(textValue, fromPos, a) }
            }
            // Whatever is left (after a forced cut) becomes the start of the next sentence.
            repeat(howManyItems) {
                frames.removeAt(0)
                levels.removeAt(0)
            }
            firstFrame += howManyItems
            speechFrames = 0
            for (v in levels) if (v > noise + 9f) speechFrames++
        }

        while (running) {
            val block = queue.poll(200, TimeUnit.MILLISECONDS)
            if (block == null) {
                if (endPos && queue.isEmpty()) {
                    if (speaking) transcribe(frames.size)
                    return
                }
                continue
            }
            var i = 0
            while (i + 1 < block.size) {
                current[filled++] = ((block[i].toInt() and 0xff) or (block[i + 1].toInt() shl 8)).toShort() / 32768f
                i += 2
                if (filled < FRAME_SIZE) continue
                filled = 0
                // A complete frame: level and speech/silence.
                var s = 0.0
                for (v in current) s += v * v
                val db = (10 * log10(s / FRAME_SIZE + 1e-10)).toFloat()
                noise = if (db < noise) db else noise + 0.002f * (db - noise)
                val voice = db > max(noise + 9f, -62f)
                frames.add(current.copyOf())
                levels.add(db)
                counted++
                if (!speaking) {
                    // Only the last frames before speech are kept.
                    if (voice) {
                        speaking = true
                        silence = 0
                        speechFrames = 1
                    } else if (frames.size > PREROLL_FRAMES) {
                        frames.removeAt(0)
                        levels.removeAt(0)
                        firstFrame++
                    }
                    continue
                }
                if (voice) {
                    speechFrames++
                    silence = 0
                } else {
                    silence++
                }
                when {
                    // Pause long enough: the sentence is over.
                    silence >= PAUSE_FRAMES -> {
                        transcribe(frames.size - PAUSE_FRAMES / 2)
                        frames.clear()
                        levels.clear()
                        firstFrame = counted
                        speaking = false
                        speechFrames = 0
                    }
                    // Too long: cut at the quietest point of the last 3 s.
                    frames.size >= MAX_FRAMES -> {
                        var point = frames.size - 1
                        for (k in frames.size - SEARCH_FRAMES until frames.size) if (levels[k] < levels[point]) point = k
                        transcribe(point + 1)
                    }
                }
            }
        }
    }
}
