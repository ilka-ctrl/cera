package it.esempio.registratore

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Compresses the working audio (16 kHz mono WAV) to Opus: for voice it is the most efficient format,
 * about 10-15 MB per hour instead of 115. If the phone has no Opus encoder, AAC (.m4a) is used.
 * All with Android's encoders, on the phone.
 */
object Compression {

    /** Settings (Settings › Audio quality). */
    const val KEY_QUALITY = "qualita_audio"      // 0 saver, 1 normal, 2 high
    const val KEY_FORMAT = "formato_audio"      // "opus" or "aac"
    const val DEFAULT_QUALITY = 1

    /** Kbps per quality: Opus is much more efficient with voice, AAC needs more to sound the same. */
    private val OPUS_KBPS = intArrayOf(24, 48, 96)
    private val AAC_KBPS = intArrayOf(48, 96, 160)

    class Choice(val mime: String, val extensionOf: String, val bitrate: Int)

    fun opus(quality: Int) = Choice(MediaFormat.MIMETYPE_AUDIO_OPUS, ".opus", OPUS_KBPS[quality.coerceIn(0, 2)] * 1000)
    fun aac(quality: Int) = Choice(MediaFormat.MIMETYPE_AUDIO_AAC, ".m4a", AAC_KBPS[quality.coerceIn(0, 2)] * 1000)

    /** The settings choices: the preferred format first, the other one if the phone can't do the first. */
    fun choices(ctx: android.content.Context): List<Choice> {
        val p = ctx.getSharedPreferences(RecorderService.PREFS, android.content.Context.MODE_PRIVATE)
        val q = p.getInt(KEY_QUALITY, DEFAULT_QUALITY)
        return if (p.getString(KEY_FORMAT, "opus") == "aac") listOf(aac(q), opus(q)) else listOf(opus(q), aac(q))
    }

    /** Roughly how many MB per hour (only to show it in the settings). */
    fun mbPerHour(s: Choice) = s.bitrate / 8 * 3600 / 1_000_000

    /**
     * Compresses a 16-bit mono WAV at its own sample rate (16 or 48 kHz: with 48 kHz the high frequencies
     * of the voice are kept too, which would be lost at 16 kHz).
     * @return the compressed file, or null if cancelled
     * @throws IOException if compression fails (in that case the WAV must not be deleted)
     */
    fun compress(wav: File, base: String, cancelled: () -> Boolean, progressCallback: (Int) -> Unit, choices: List<Choice> = listOf(opus(DEFAULT_QUALITY), aac(DEFAULT_QUALITY))): File? {
        val wavFormat = Wav.readIn(wav) ?: throw IOException("WAV illeggibile")
        if (wavFormat.channelCount != 1 || wavFormat.bit != 16) throw IOException("il WAV non è mono a 16 bit")

        for ((n, choice) in choices.withIndex()) {
            val mime = choice.mime
            val destination = File(base + choice.extensionOf)
            try {
                val outcome = encode(wav, wavFormat, mime, choice.bitrate, destination, cancelled, progressCallback)
                if (outcome == null) {
                    destination.delete()
                    return null
                }
                verify(destination, wavFormat.durationMs)
                DebugLog.writeOut("compression", "$mime: ${wav.length() / 1024} KB → ${destination.length() / 1024} KB")
                return destination
            } catch (e: Exception) {
                destination.delete()
                DebugLog.reportError("compression", "$mime (${choice.bitrate / 1000} kbps, ${wavFormat.hz} Hz) failed", e)
                if (n == choices.size - 1) throw IOException("compressione non riuscita: ${e.message}")
            }
        }
        return null
    }

    /** Encodes a 16-bit mono WAV into [destination] (also used for exporting). */
    fun encode(
        wav: File,
        f: Wav.Format,
        mime: String,
        bitrate: Int,
        destination: File,
        cancelled: () -> Boolean,
        progressCallback: (Int) -> Unit,
    ): File? {
        val hz = f.hz
        val fmt = MediaFormat.createAudioFormat(mime, hz, 1).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            if (mime == MediaFormat.MIMETYPE_AUDIO_AAC) {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            }
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 32 * 1024)
        }
        val encoder = MediaCodec.createEncoderByType(mime)
        val muxer = MediaMuxer(
            destination.absolutePath,
            if (mime == MediaFormat.MIMETYPE_AUDIO_OPUS) MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG
            else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
        )
        var muxerTrack = -1
        var muxerStarted = false
        try {
            encoder.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            RandomAccessFile(wav, "r").use { raf ->
                raf.seek(44)
                val total = f.dataBytes
                var readCount = 0L
                var inputEnded = false
                var outputEnded = false
                val info = MediaCodec.BufferInfo()
                var lastItem = -1
                while (!outputEnded) {
                    if (cancelled()) return null
                    if (!inputEnded) {
                        val i = encoder.dequeueInputBuffer(5_000)
                        if (i >= 0) {
                            val b = encoder.getInputBuffer(i)!!
                            b.clear()
                            val howManyItems = minOf(b.capacity().toLong() and 1L.inv(), total - readCount).toInt()
                            val timeUs = (readCount / 2) * 1_000_000 / hz
                            if (howManyItems <= 0) {
                                encoder.queueInputBuffer(i, 0, 0, timeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputEnded = true
                            } else {
                                val payload = ByteArray(howManyItems)
                                raf.readFully(payload)
                                b.put(payload)
                                encoder.queueInputBuffer(i, 0, howManyItems, timeUs, 0)
                                readCount += howManyItems
                                val p = (readCount * 100 / maxOf(1, total)).toInt()
                                if (p != lastItem) {
                                    lastItem = p
                                    progressCallback(p.coerceAtMost(99))
                                }
                            }
                        }
                    }
                    while (true) {
                        val o = encoder.dequeueOutputBuffer(info, if (inputEnded) 5_000 else 0)
                        if (o == MediaCodec.INFO_TRY_AGAIN_LATER) break
                        if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            muxerTrack = muxer.addTrack(encoder.outputFormat)
                            muxer.start()
                            muxerStarted = true
                            continue
                        }
                        if (o < 0) continue
                        val b = encoder.getOutputBuffer(o)!!
                        val setupInfo = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        if (!setupInfo && info.size > 0 && muxerStarted) {
                            b.position(info.offset)
                            b.limit(info.offset + info.size)
                            muxer.writeSampleData(muxerTrack, b, info)
                        }
                        encoder.releaseOutputBuffer(o, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputEnded = true
                            break
                        }
                    }
                }
            }
        } finally {
            try {
                encoder.stop()
            } catch (_: Exception) {
            }
            encoder.release()
            try {
                if (muxerStarted) muxer.stop()
            } catch (_: Exception) {
            }
            muxer.release()
        }
        progressCallback(100)
        return destination
    }

    /** Checks that the compressed file is readable and as long as the original, before deleting the WAV. */
    fun verify(file: File, waitDurationMs: Long) {
        if (!file.exists() || file.length() < 1000) throw IOException("file compresso vuoto")
        val e = MediaExtractor()
        try {
            e.setDataSource(file.absolutePath)
            if (e.trackCount < 1) throw IOException("file compresso senza tracce")
            val f = e.getTrackFormat(0)
            if (f.containsKey(MediaFormat.KEY_DURATION)) {
                val durationMs = f.getLong(MediaFormat.KEY_DURATION) / 1000
                val discarded = Math.abs(durationMs - waitDurationMs)
                if (discarded > maxOf(5_000, waitDurationMs / 50)) {
                    throw IOException("durata sbagliata: $durationMs ms invece di $waitDurationMs ms")
                }
            }
        } finally {
            e.release()
        }
    }
}
