package it.esempio.registratore

import android.content.Context
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig

/**
 * Silero VAD (open source, MIT license, under 1 MB): recognizes when someone is speaking, also with background noise
 * (fans, chatter), much better than looking at the volume alone. Used by Parakeet to decide where a
 * sentence starts and ends, both live and when transcribing a file. It only finds the speech: the text
 * is still written by Parakeet, so the two can be updated independently.
 *
 * The model goes in assets/vad/ (a file name containing "silero", e.g. silero_vad.onnx).
 */
object SileroVad {

    private const val FOLDER = "vad"
    private const val HZ = 16_000
    /** Settings › Models: use Silero to find the sentences (if the model is present). */
    const val KEY = "silero_vad"

    private fun locate(ctx: Context): ModelStore.Source? =
        ModelStore.find(ctx, FOLDER) { isSileroModel(it) } ?: ModelStore.find(ctx, "") { isSileroModel(it) }

    /** Recognized by its name, so it isn't mistaken for the speakers model. */
    fun isSileroModel(fileName: String) = fileName.endsWith(".onnx") && fileName.contains("silero", ignoreCase = true)

    fun available(ctx: Context): Boolean = locate(ctx) != null

    /** On by default when the model is present. */
    fun enabled(ctx: Context): Boolean =
        available(ctx) && ctx.getSharedPreferences(RecorderService.PREFS, Context.MODE_PRIVATE).getBoolean(KEY, true)

    /**
     * @param minSilenceS pause that closes a sentence
     * @param maxSpeechS beyond this a sentence is cut anyway
     */
    fun create(ctx: Context, minSilenceS: Float, maxSpeechS: Float): Vad {
        val model = locate(ctx) ?: throw Speakers.ModelMissing()
        return Vad(
            assetManager = model.assets,
            config = VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(
                    model = model.path,
                    threshold = 0.5f,
                    minSilenceDuration = minSilenceS,
                    minSpeechDuration = 0.25f,
                    windowSize = 512,
                    maxSpeechDuration = maxSpeechS,
                ),
                sampleRate = HZ,
                numThreads = 1,
                provider = "cpu",
            ),
        )
    }
}
