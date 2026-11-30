package it.esempio.registratore

import android.content.Context
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Protection against crashes. While recording, the audio is written to the WAV as it arrives and
 * its header (which holds the length) is updated every few seconds; if the app closes all of a
 * sudden (crash, phone switched off, Android killing it), at the next start the header of the
 * interrupted recordings is rewritten with the real length, so they play and can be edited normally.
 *
 * Also fixes the recordings interrupted with older versions, whose header was still empty
 * (they were recorded at 48 kHz).
 */
object Recovery {

    /** Files changed less than this long ago are left alone (they might still be being written). */
    private const val QUIET_MS = 15_000L
    private const val OLD_DEFAULT_HZ = 48_000

    /** @return how many recordings were fixed. Call off the main thread, before recording. */
    fun repairAll(ctx: Context): Int {
        val root = Library.rootDir(ctx)
        var fixed = 0
        val now = System.currentTimeMillis()
        root.walkTopDown()
            .onEnter { it == root || !it.name.startsWith(".") }
            .filter { it.isFile && isRecording(it.name) && now - it.lastModified() > QUIET_MS }
            .forEach { f ->
                try {
                    if (repair(f)) {
                        fixed++
                        DebugLog.writeOut("recovery", "header fixed: ${f.name} (${f.length()} bytes)")
                    }
                } catch (e: Exception) {
                    DebugLog.reportError("recovery", "not fixed: ${f.name}", e)
                }
            }
        return fixed
    }

    /**
     * Only the recordings themselves: a half-made copy (noise-free, edited, previous step) interrupted by a crash
     * must not become a valid version; those are made again.
     */
    private fun isRecording(name: String): Boolean =
        name.endsWith(".wav") && !name.endsWith("_pulito.wav") && !name.endsWith(".mod.wav") && !name.contains(".prec")

    /** Rewrites the header if the length it declares isn't the real one. @return true if it fixed it */
    fun repair(f: File): Boolean {
        if (f.length() <= 44) return false
        RandomAccessFile(f, "rw").use { raf ->
            val h = ByteArray(44)
            raf.readFully(h)
            val bb = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
            val hz: Int
            if (h.all { it == 0.toByte() }) {
                // Interrupted with an older version: the header was never written.
                hz = OLD_DEFAULT_HZ
            } else {
                val riff = String(h, 0, 4, Charsets.US_ASCII) == "RIFF" && String(h, 8, 4, Charsets.US_ASCII) == "WAVE"
                // Only Cera's own layout (PCM, mono, 16 bit, "data" right after "fmt "): anything else is left as it is.
                val simple = String(h, 12, 4, Charsets.US_ASCII) == "fmt " && bb.getInt(16) == 16 &&
                    bb.getShort(20).toInt() == 1 && bb.getShort(22).toInt() == 1 && bb.getShort(34).toInt() == 16 &&
                    String(h, 36, 4, Charsets.US_ASCII) == "data"
                if (!riff || !simple) return false
                hz = bb.getInt(24)
                if (hz !in 8_000..96_000) return false
            }
            // A half sample at the end (the app closed in the middle of a write): dropped.
            var data = f.length() - 44
            if (data % 2 != 0L) {
                data--
                raf.setLength(44 + data)
            }
            if (data > 0xFFFF_FFFFL - 36) return false
            val declared = bb.getInt(40).toLong() and 0xFFFF_FFFFL
            if (declared == data && h[0] != 0.toByte()) return false
            raf.seek(0)
            raf.write(Denoiser.wavHeader(data, hz))
        }
        return true
    }
}
