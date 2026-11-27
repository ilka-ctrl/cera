package it.esempio.registratore

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Reads the header of the app's WAV files (PCM, 44 bytes). Pure Kotlin. */
object Wav {

    class Format(val hz: Int, val channelCount: Int, val bit: Int, val dataBytes: Long) {
        val durationMs: Long
            get() = if (hz <= 0 || channelCount <= 0 || bit <= 0) 0 else dataBytes * 1000 / (hz.toLong() * channelCount * (bit / 8))

        /** Is it already in the format that transcription, speakers and noise reduction work on? */
        val isWorking: Boolean get() = hz == 16_000 && channelCount == 1 && bit == 16
    }

    fun readIn(file: File): Format? {
        if (!file.exists() || file.length() < 44) return null
        return try {
            val h = ByteArray(44)
            file.inputStream().use { if (it.read(h) < 44) return null }
            val bb = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
            if (String(h, 0, 4, Charsets.US_ASCII) != "RIFF" || String(h, 8, 4, Charsets.US_ASCII) != "WAVE") return null
            // The declared size may be wrong if the app closed halfway: use the file's real one.
            Format(bb.getInt(24), bb.getShort(22).toInt(), bb.getShort(34).toInt(), file.length() - 44)
        } catch (_: Exception) {
            null
        }
    }
}
