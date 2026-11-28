package it.esempio.registratore

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Merges two recordings into one (for example a lecture interrupted by mistake and then resumed).
 * The second one's audio is placed after the first's; transcripts, sentences, speakers and notes
 * are merged by shifting the second one's timings. The result takes the first one's name;
 * the second goes to the trash.
 */
object Merge {

    /** Bytes per millisecond of the working WAV (16 kHz, mono, 16 bit). */

    /**
     * Call off the main thread.
     * @param firstRec the one that comes first (its audio is at the start)
     * @return the merged recording, or null if cancelled
     * @throws IOException if something fails (in that case both recordings stay as they were)
     */
    fun merge(
        ctx: Context,
        firstRec: Library.Recording,
        secondRec: Library.Recording,
        cancelled: () -> Boolean,
        progressCallback: (Int) -> Unit,
    ): Library.Recording? {
        val dir = File(firstRec.base).parentFile ?: throw IOException("cartella mancante")
        val tmp = File(dir, ".unione-" + System.currentTimeMillis()).absolutePath
        val toDelete = ArrayList<File>()
        try {
            // Fast: if they are compressed the same way, the already-compressed chunks are joined
            // without decoding and re-compressing anything (a few seconds even for hours of audio).
            val fast = try {
                remux(firstRec, secondRec, tmp, cancelled, progressCallback)
            } catch (e: Exception) {
                DebugLog.reportError("merge", "fast merge failed, using the full one", e)
                null
            }
            if (fast != null) toDelete.add(fast.file)
            if (cancelled()) return null
            val (newAudio, durationA, totalDuration) = if (fast != null) {
                Triple(fast.file, fast.durationAms, fast.totalDurationMs)
            } else {
                slow(ctx, firstRec, secondRec, tmp, toDelete, cancelled, progressCallback) ?: return null
            }
            if (cancelled()) return null
            return replaceWith(ctx, firstRec, secondRec, newAudio, durationA, totalDuration, progressCallback)
        } finally {
            toDelete.forEach { it.delete() }
        }
    }

    private class Remuxed(val file: File, val durationAms: Long, val totalDurationMs: Long)

    /**
     * Appends the second one's compressed packets after the first's (same format: Opus or AAC).
     * @return null if the two files aren't compatible or if cancelled
     */
    private fun remux(
        a: Library.Recording,
        b: Library.Recording,
        tmp: String,
        cancelled: () -> Boolean,
        progressCallback: (Int) -> Unit,
    ): Remuxed? {
        // The current versions are merged (the edited ones, if any: the texts follow their timings).
        val fa = a.current
        val fb = b.current
        if (fa.extension == "wav" || fb.extension == "wav") return null
        val extensionOf = fa.name.substringAfterLast('.')
        if (extensionOf != fb.name.substringAfterLast('.')) return null
        val outFormat = when (extensionOf) {
            "opus" -> android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG
            "m4a" -> android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            else -> return null
        }
        val ea = android.media.MediaExtractor()
        val eb = android.media.MediaExtractor()
        var muxer: android.media.MediaMuxer? = null
        val dest = File("$tmp.$extensionOf")
        try {
            ea.setDataSource(fa.absolutePath)
            eb.setDataSource(fb.absolutePath)
            val ta = audioTrack(ea) ?: return null
            val tb = audioTrack(eb) ?: return null
            val formatA = ea.getTrackFormat(ta)
            val formatB = eb.getTrackFormat(tb)
            fun whole(f: android.media.MediaFormat, k: String) = if (f.containsKey(k)) f.getInteger(k) else -1
            if (formatA.getString(android.media.MediaFormat.KEY_MIME) != formatB.getString(android.media.MediaFormat.KEY_MIME) ||
                whole(formatA, android.media.MediaFormat.KEY_SAMPLE_RATE) != whole(formatB, android.media.MediaFormat.KEY_SAMPLE_RATE) ||
                whole(formatA, android.media.MediaFormat.KEY_CHANNEL_COUNT) != whole(formatB, android.media.MediaFormat.KEY_CHANNEL_COUNT)
            ) return null
            ea.selectTrack(ta)
            eb.selectTrack(tb)
            val m = android.media.MediaMuxer(dest.absolutePath, outFormat)
            muxer = m
            val track = m.addTrack(formatA)
            m.start()
            val sizeOf = maxOf(whole(formatA, android.media.MediaFormat.KEY_MAX_INPUT_SIZE), whole(formatB, android.media.MediaFormat.KEY_MAX_INPUT_SIZE), 64 * 1024)
            val buf = java.nio.ByteBuffer.allocateDirect(sizeOf)
            val info = android.media.MediaCodec.BufferInfo()
            val total = (fa.length() + fb.length()).coerceAtLeast(1)
            var readCount = 0L

            /** Copies all packets shifting them by [offsetUs]; returns the end (in µs) of the last one. */
            fun copyFile(e: android.media.MediaExtractor, offsetUs: Long): Long? {
                var lastOne = -1L
                var step = 20_000L
                while (true) {
                    if (cancelled()) return null
                    val n = e.readSampleData(buf, 0)
                    if (n < 0) break
                    val t = e.sampleTime
                    if (lastOne >= 0 && t > lastOne) step = t - lastOne
                    lastOne = t
                    info.set(0, n, t + offsetUs, e.sampleFlags and android.media.MediaCodec.BUFFER_FLAG_KEY_FRAME)
                    m.writeSampleData(track, buf, info)
                    readCount += n
                    progressCallback((readCount * 90 / total).toInt())
                    e.advance()
                }
                return if (lastOne < 0) 0 else lastOne + step
            }

            val endA = copyFile(ea, 0) ?: return null
            val endB = copyFile(eb, endA) ?: return null
            m.stop()
            m.release()
            muxer = null
            // Check: the duration the player will see must be right, otherwise the full method is used.
            val waitDialog = endB / 1000
            val readOne = android.media.MediaMetadataRetriever().run {
                try {
                    setDataSource(dest.absolutePath)
                    extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: -1
                } finally {
                    release()
                }
            }
            if (readOne < 0 || kotlin.math.abs(readOne - waitDialog) > maxOf(3_000, waitDialog / 50)) {
                throw IOException("durata del file unito: $readOne ms invece di $waitDialog ms")
            }
            DebugLog.writeOut("merge", "fast merge ($extensionOf): ${endA / 1000} ms + ${(endB - endA) / 1000} ms")
            return Remuxed(dest, endA / 1000, endB / 1000)
        } catch (e: Exception) {
            dest.delete()
            throw e
        } finally {
            try {
                muxer?.release()
            } catch (_: Exception) {
            }
            ea.release()
            eb.release()
        }
    }

    private fun audioTrack(e: android.media.MediaExtractor): Int? = (0 until e.trackCount).firstOrNull {
        e.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME)?.startsWith("audio/") == true
    }

    /** The full method: decodes both to WAV, joins them and, if needed, re-compresses. */
    private fun slow(
        ctx: Context,
        firstRec: Library.Recording,
        secondRec: Library.Recording,
        tmp: String,
        toDelete: MutableList<File>,
        cancelled: () -> Boolean,
        progressCallback: (Int) -> Unit,
    ): Triple<File, Long, Long>? {
        run {
            // 1) Both parts as working WAV.
            // At the higher sample rate of the two (usually 48 kHz): merging loses no quality.
            val hz = maxOf(audioSampleRate(firstRec.current), audioSampleRate(secondRec.current)).takeIf { it in 8_000..48_000 } ?: 48_000
            val bytesPerMs = hz * 2 / 1000.0
            val wavA = workingWav(ctx, firstRec, File("$tmp.a.wav"), hz, toDelete, cancelled) { progressCallback(it * 30 / 100) } ?: return null
            val wavB = workingWav(ctx, secondRec, File("$tmp.b.wav"), hz, toDelete, cancelled) { progressCallback(30 + it * 30 / 100) } ?: return null
            val bytesA = wavA.length() - 44
            val bytesB = wavB.length() - 44
            val durationA = (bytesA / bytesPerMs).toLong()

            // 2) One after the other.
            val mergedFile = File("$tmp.wav")
            toDelete.add(mergedFile)
            mergedFile.outputStream().buffered(256 * 1024).use { out ->
                out.write(Denoiser.wavHeader(bytesA + bytesB, hz))
                for (w in listOf(wavA, wavB)) {
                    w.inputStream().buffered(256 * 1024).use { input ->
                        input.skip(44)
                        val b = ByteArray(64 * 1024)
                        while (true) {
                            if (cancelled()) return null
                            val n = input.read(b)
                            if (n <= 0) break
                            out.write(b, 0, n)
                        }
                    }
                }
            }
            // 2b) At the joint: the first part fades out and the second fades in (30 ms each),
            // so there is no "click" where the two meet. The length doesn't change (texts stay in place).
            smoothJoint(mergedFile, bytesA, bytesB, hz)
            progressCallback(65)

            // 3) If both were already compressed, the merged one is compressed too.
            val compressedOut = !(firstRec.current.extension == "wav" && secondRec.current.extension == "wav")
            val newAudio: File = if (compressedOut) {
                val c = Compression.compress(mergedFile, tmp, cancelled, { progressCallback(65 + it * 30 / 100) }, Compression.choices(ctx)) ?: return null
                toDelete.add(c)
                c
            } else {
                mergedFile
            }
            return Triple(newAudio, durationA, durationA + (bytesB / bytesPerMs).toLong())
        }
    }

    /** Fade out / fade in around the joint of a merged 16-bit mono WAV (in place). */
    private fun smoothJoint(wav: File, bytesA: Long, bytesB: Long, hz: Int) {
        val n = (hz * 0.030).toInt()
        val before = minOf(n.toLong(), bytesA / 2).toInt()
        val after = minOf(n.toLong(), bytesB / 2).toInt()
        if (before <= 0 || after <= 0) return
        java.io.RandomAccessFile(wav, "rw").use { f ->
            val start = 44 + bytesA - before * 2L
            val buf = ByteArray((before + after) * 2)
            f.seek(start)
            f.readFully(buf)
            for (i in 0 until before + after) {
                val g = if (i < before) 0.5 + 0.5 * kotlin.math.cos(Math.PI * (i + 1) / before)
                else 0.5 - 0.5 * kotlin.math.cos(Math.PI * (i - before) / after)
                val v = ((buf[2 * i + 1].toInt() shl 8) or (buf[2 * i].toInt() and 0xff)).toShort()
                val w = (v * g).toInt().coerceIn(-32768, 32767)
                buf[2 * i] = w.toByte()
                buf[2 * i + 1] = (w shr 8).toByte()
            }
            f.seek(start)
            f.write(buf)
        }
    }

    /** Puts the merged audio in place of the first one's, merges the texts and sends the second to the trash. */
    private fun replaceWith(
        ctx: Context,
        firstRec: Library.Recording,
        secondRec: Library.Recording,
        newAudio: File,
        durationA: Long,
        totalDuration: Long,
        progressCallback: (Int) -> Unit,
    ): Library.Recording {
        run {
            // 4) The texts (before touching the audio: if something goes wrong, nothing has changed).
            val texts = mergeTexts(firstRec, secondRec, durationA)
            val notes = Notes.readIn(firstRec.base) + Notes.readIn(secondRec.base).map { Notes.Note(it.ms + durationA, it.textValue) }
            val infoB = secondRec.info()

            // 5) In place of the first one's audio. The old audio stays aside until the new one is in place.
            // The merged waveform: those of the two parts one after the other (if already ready), without recomputing.
            val mergedWaveform = run {
                val a = Waveform.cached(ctx, firstRec.current)
                val b = Waveform.cached(ctx, secondRec.current)
                if (a != null && b != null && a.isNotEmpty() && b.isNotEmpty()) {
                    // The first part brought to its exact duration, so the second starts at the right point.
                    val n = (durationA / Waveform.MS_PER_VALUE).toInt()
                    a.copyOf(n) + b
                } else null
            }
            val oldOnes = listOf(firstRec.wav, firstRec.opus, firstRec.m4a).filter { it.exists() }
            val setAside = oldOnes.map { it to File(it.path + ".vecchio") }
            for ((f, v) in setAside) if (!f.renameTo(v)) throw IOException("non riesco a spostare ${f.name}")
            val extensionOf = newAudio.name.substringAfterLast('.')
            val destination = File("${firstRec.base}.$extensionOf")
            if (!newAudio.renameTo(destination)) {
                for ((f, v) in setAside) v.renameTo(f)
                throw IOException("non riesco a salvare l'audio unito")
            }
            for ((_, v) in setAside) v.delete()
            mergedWaveform?.let { Waveform.persist(ctx, destination, it) }
            // The merged audio is the new original: the other versions (edited, noise-free) belonged only to the first part.
            Versions.forgetOthers(firstRec)

            // Voiceprints and manual speaker corrections: one part after the other.
            val embeddingsFile = File(firstRec.base + Speakers.EMBEDDINGS_SUFFIX)
            val ia = Speakers.readEmbeddings(embeddingsFile)
            val ib = Speakers.readEmbeddings(File(secondRec.base + Speakers.EMBEDDINGS_SUFFIX))
            val corrections = Speakers.readCorrections(File(firstRec.base + Speakers.CORRECTIONS_SUFFIX)) +
                Speakers.readCorrections(File(secondRec.base + Speakers.CORRECTIONS_SUFFIX)).mapKeys { it.key + durationA }
            texts.writeOut(firstRec)
            if (ia != null && ib != null && ia.size + ib.size == texts.segments.size) {
                Speakers.writeEmbeddings(embeddingsFile, arrayOf(*ia, *ib))
            } else {
                embeddingsFile.delete()
            }
            Speakers.writeCorrections(File(firstRec.base + Speakers.CORRECTIONS_SUFFIX), corrections)
            Notes.writeOut(firstRec.base, notes)
            firstRec.setInfo("durataMs", totalDuration.toString())
            if (firstRec.info().getProperty("evento_agenda") == null) {
                infoB.getProperty("evento_agenda")?.let { firstRec.setInfo("evento_agenda", it) }
            }
            if (secondRec.favorite) firstRec.setFavorite(true)
            progressCallback(98)

            // 6) The second to the trash (with its texts, to be safe).
            Library.moveToTrash(ctx, secondRec)
            DebugLog.writeOut("merge", "${secondRec.itemName} merged into ${firstRec.itemName}: ${totalDuration / 1000} s")
            progressCallback(100)
            return Library.fromBase(ctx, firstRec.base)
        }
    }

    /** The recording's WAV, mono at [hz]: the one already there, or decoded from the compressed audio. */
    private fun workingWav(
        ctx: Context,
        recording: Library.Recording,
        dest: File,
        hz: Int,
        toDelete: MutableList<File>,
        cancelled: () -> Boolean,
        progressCallback: (Int) -> Unit,
    ): File? {
        val sourceFile = recording.current
        val f = Wav.readIn(sourceFile)
        if (f != null && f.hz == hz && f.channelCount == 1 && f.bit == 16) {
            // If the app had closed halfway, the last sample might be incomplete: ignore it.
            if ((sourceFile.length() - 44) % 2 == 0L) return sourceFile
        }
        toDelete.add(dest)
        Importer.convert(ctx, Uri.fromFile(sourceFile), dest, cancelled, progressCallback, hz) ?: return null
        if ((dest.length() - 44) % 2 != 0L) RandomAccessFile(dest, "rw").use { it.setLength(dest.length() - 1) }
        return dest
    }

    private class Texts(
        val textValue: String,
        val segments: List<Speakers.Segment>,
        val labels: List<String>,
    ) {
        fun writeOut(r: Library.Recording) {
            if (textValue.isNotBlank()) r.textValue.writeText(textValue) else r.textValue.delete()
            if (segments.isNotEmpty()) Speakers.writeSegments(r.segments, segments) else r.segments.delete()
            if (labels.isNotEmpty() && labels.size == segments.size) {
                Speakers.writeLabels(r.roles, labels)
                r.speakers.writeText(Speakers.labeledText(segments, labels))
            } else {
                r.roles.delete()
                r.speakers.delete()
            }
        }
    }

    private fun readIn(f: File) = try {
        if (f.exists()) f.readText().trim() else ""
    } catch (_: IOException) {
        ""
    }

    private fun mergeTexts(a: Library.Recording, b: Library.Recording, durationA: Long): Texts {
        val textA = readIn(a.textValue)
        val textB = readIn(b.textValue)
        val textValue = listOf(textA, textB).filter { it.isNotEmpty() }.joinToString("\n\n")

        val segmentA = if (a.segments.exists()) Speakers.readSegments(a.segments) else emptyList()
        val segmentB = if (b.segments.exists()) Speakers.readSegments(b.segments) else emptyList()
        // Timed sentences are only useful if they exist for both parts that have a text:
        // otherwise the detail screen would show only one part.
        val completeSentences = (textA.isEmpty() || segmentA.isNotEmpty()) && (textB.isEmpty() || segmentB.isNotEmpty())
        if (!completeSentences) return Texts(textValue, emptyList(), emptyList())
        val segments = segmentA + segmentB.map { Speakers.Segment(it.startMs + durationA, it.endMs + durationA, it.textValue) }

        // Speakers are kept only if both parts have them (and with the same mode).
        val labelA = Speakers.readLabels(a.roles).takeIf { it.size == segmentA.size }
        val labelB = Speakers.readLabels(b.roles).takeIf { it.size == segmentB.size }
        val labels = when {
            segmentA.isEmpty() && labelB != null -> labelB
            segmentB.isEmpty() && labelA != null -> labelA
            labelA != null && labelB != null && lecture(labelA) == lecture(labelB) -> labelA + labelB
            else -> emptyList()
        }
        return Texts(textValue, segments, labels)
    }

    private fun lecture(e: List<String>) = e.all { it == Speakers.TEACHER || it == Speakers.QUESTION }
}
