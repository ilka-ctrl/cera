package it.esempio.registratore

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Writes title, subject, date and transcript inside the exported files, so they show up in other apps too
 * (music players, file managers). WAV: LIST/INFO chunk. Ogg Opus: "Vorbis" comments (OpusTags).
 * M4A: iTunes atoms (ilst). Pure Kotlin.
 */
object Metadata {

    class Tag(
        val titleText: String,
        val artist: String,
        val album: String,
        val data: String,      // yyyy-mm-dd
        val genre: String,
        val comment: String,
    )

    /** @return true if the data was written (if the file has an unexpected layout it stays as it is) */
    fun writeOut(f: File, t: Tag): Boolean = try {
        when (f.extension.lowercase()) {
            "wav" -> wav(f, t)
            "ogg", "opus" -> ogg(f, t)
            "m4a", "mp4" -> m4a(f, t)
            else -> false
        }
    } catch (e: Exception) {
        DebugLog.reportError("metadata", "not written to ${f.name}", e)
        false
    }

    // ------------------------------------------------------------------ WAV

    private fun wav(f: File, t: Tag): Boolean {
        val info = ByteArrayOutputStream()
        fun voice(id: String, textValue: String) {
            if (textValue.isBlank()) return
            val b = (textValue + "\u0000").toByteArray(Charsets.UTF_8)
            info.write(id.toByteArray(Charsets.US_ASCII))
            info.write(le32(b.size))
            info.write(b)
            if (b.size % 2 == 1) info.write(0)
        }
        voice("INAM", t.titleText)
        voice("IART", t.artist)
        voice("IPRD", t.album)
        voice("ICRD", t.data)
        voice("IGNR", t.genre)
        voice("ICMT", t.comment)
        val body = info.toByteArray()
        RandomAccessFile(f, "rw").use { r ->
            if (r.length() % 2 == 1L) {
                r.seek(r.length())
                r.write(0)
            }
            r.seek(r.length())
            r.write("LIST".toByteArray(Charsets.US_ASCII))
            r.write(le32(body.size + 4))
            r.write("INFO".toByteArray(Charsets.US_ASCII))
            r.write(body)
            r.seek(4)
            r.write(le32((r.length() - 8).toInt()))
        }
        return true
    }

    private fun le32(v: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()

    // ------------------------------------------------------------------ Ogg Opus

    private val crcTable = IntArray(256).also { t ->
        for (i in 0 until 256) {
            var r = i shl 24
            repeat(8) { r = if (r and 0x80000000.toInt() != 0) (r shl 1) xor 0x04C11DB7 else r shl 1 }
            t[i] = r
        }
    }

    private fun crcOgg(b: ByteArray): Int {
        var c = 0
        for (x in b) c = (c shl 8) xor crcTable[((c ushr 24) xor (x.toInt() and 0xff)) and 0xff]
        return c
    }

    /** Replaces the page with OpusTags (the second one) with a new one containing the comments. */
    private fun ogg(f: File, t: Tag): Boolean {
        val payload = f.readBytes()
        fun page(fromPos: Int): Pair<Int, Int>? {   // page start and length
            if (fromPos + 27 > payload.size || String(payload, fromPos, 4, Charsets.US_ASCII) != "OggS") return null
            val segments = payload[fromPos + 26].toInt() and 0xff
            var body = 0
            for (i in 0 until segments) body += payload[fromPos + 27 + i].toInt() and 0xff
            return fromPos to (27 + segments + body)
        }
        val p0 = page(0) ?: return false
        val p1 = page(p0.second) ?: return false
        val start1 = p1.first
        val segments1 = payload[start1 + 26].toInt() and 0xff
        val lastOne = payload[start1 + 27 + segments1 - 1].toInt() and 0xff
        // Only if OpusTags fits entirely in this page (the normal case for the app's files).
        if (lastOne == 255 || String(payload, start1 + 27 + segments1, 8, Charsets.US_ASCII) != "OpusTags") return false

        val packet = ByteArrayOutputStream()
        packet.write("OpusTags".toByteArray(Charsets.US_ASCII))
        val vendor = "Cera".toByteArray(Charsets.UTF_8)
        packet.write(le32(vendor.size))
        packet.write(vendor)
        val comments = listOf(
            "TITLE" to t.titleText, "ARTIST" to t.artist, "ALBUM" to t.album, "DATE" to t.data,
            "GENRE" to t.genre, "COMMENT" to t.comment,
        ).filter { it.second.isNotBlank() }
        packet.write(le32(comments.size))
        for ((k, v) in comments) {
            val b = "$k=$v".toByteArray(Charsets.UTF_8)
            packet.write(le32(b.size))
            packet.write(b)
        }
        var body = packet.toByteArray()
        if (body.size > 255 * 254) body = body.copyOf(255 * 254)   // a single page
        val lacing = ByteArrayOutputStream()
        var rest = body.size
        while (rest >= 255) {
            lacing.write(255)
            rest -= 255
        }
        lacing.write(rest)
        val table = lacing.toByteArray()
        val pageNumber = ByteArray(27 + table.size + body.size)
        System.arraycopy(payload, start1, pageNumber, 0, 26)            // same stream, page number, granule
        pageNumber[26] = table.size.toByte()
        for (i in 22 until 26) pageNumber[i] = 0                      // CRC zeroed for the calculation
        System.arraycopy(table, 0, pageNumber, 27, table.size)
        System.arraycopy(body, 0, pageNumber, 27 + table.size, body.size)
        val crc = crcOgg(pageNumber)
        pageNumber[22] = crc.toByte()
        pageNumber[23] = (crc ushr 8).toByte()
        pageNumber[24] = (crc ushr 16).toByte()
        pageNumber[25] = (crc ushr 24).toByte()

        f.outputStream().buffered().use { o ->
            o.write(payload, 0, start1)
            o.write(pageNumber)
            o.write(payload, start1 + p1.second, payload.size - start1 - p1.second)
        }
        return true
    }

    // ------------------------------------------------------------------ M4A

    private fun be32(v: Int) = ByteBuffer.allocate(4).putInt(v).array()

    private fun atom(kind: ByteArray, contentBox: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(be32(8 + contentBox.size))
        o.write(kind)
        o.write(contentBox)
        return o.toByteArray()
    }

    private fun atom(kind: String, contentBox: ByteArray) = atom(kind.toByteArray(Charsets.ISO_8859_1), contentBox)

    private fun ilstEntry(itemName: String, textValue: String): ByteArray {
        val datum = ByteArrayOutputStream()
        datum.write(be32(1))     // type: UTF-8 text
        datum.write(be32(0))     // language
        datum.write(textValue.toByteArray(Charsets.UTF_8))
        return atom(itemName, atom("data", datum.toByteArray()))
    }

    private fun udta(t: Tag): ByteArray {
        val ilst = ByteArrayOutputStream()
        val c = "©"
        for ((k, v) in listOf("${c}nam" to t.titleText, "${c}ART" to t.artist, "${c}alb" to t.album, "${c}day" to t.data, "${c}gen" to t.genre, "${c}cmt" to t.comment)) {
            if (v.isNotBlank()) ilst.write(ilstEntry(k, v))
        }
        val hdlr = ByteArrayOutputStream().apply {
            write(be32(0)); write(be32(0))
            write("mdir".toByteArray(Charsets.US_ASCII)); write("appl".toByteArray(Charsets.US_ASCII))
            write(be32(0)); write(be32(0)); write(0)
        }.toByteArray()
        val half = ByteArrayOutputStream().apply {
            write(be32(0))  // version and flags
            write(atom("hdlr", hdlr))
            write(atom("ilst", ilst.toByteArray()))
        }.toByteArray()
        return atom("udta", atom("meta", half))
    }

    /** Adds the metadata inside "moov"; if "moov" comes before the audio, shifts the chunk offsets accordingly. */
    private fun m4a(f: File, t: Tag): Boolean {
        val payload = f.readBytes()
        val bb = ByteBuffer.wrap(payload)
        // Top-level atoms.
        data class Mp4Atom(val startPos: Int, val dim: Int, val kind: String)
        val mainOnes = ArrayList<Mp4Atom>()
        var p = 0
        while (p + 8 <= payload.size) {
            var dim = bb.getInt(p).toLong()
            if (dim == 1L) dim = bb.getLong(p + 8)
            if (dim == 0L) dim = (payload.size - p).toLong()
            if (dim < 8 || p + dim > payload.size) return false
            mainOnes.add(Mp4Atom(p, dim.toInt(), String(payload, p + 4, 4, Charsets.ISO_8859_1)))
            p += dim.toInt()
        }
        val moov = mainOnes.firstOrNull { it.kind == "moov" } ?: return false
        val mdat = mainOnes.firstOrNull { it.kind == "mdat" } ?: return false
        val added = udta(t)
        val newMoov = ByteArray(moov.dim + added.size)
        System.arraycopy(payload, moov.startPos, newMoov, 0, moov.dim)
        System.arraycopy(added, 0, newMoov, moov.dim, added.size)
        ByteBuffer.wrap(newMoov).putInt(0, newMoov.size)

        val firstRec = moov.startPos < mdat.startPos
        var shift = 0
        var takeFromFree: Mp4Atom? = null
        if (firstRec) {
            // If right after it there is a large enough free space ("free"), use it: nothing to shift.
            val later = mainOnes.getOrNull(mainOnes.indexOf(moov) + 1)
            if (later != null && later.kind == "free" && later.dim >= added.size + 8) {
                takeFromFree = later
            } else {
                shift = added.size
                fixOffsets(newMoov, 8, newMoov.size - added.size, shift)
            }
        }
        f.outputStream().buffered().use { o ->
            for (a in mainOnes) {
                when {
                    a === moov -> o.write(newMoov)
                    a === takeFromFree -> {
                        val rest = a.dim - added.size
                        o.write(be32(rest))
                        o.write("free".toByteArray(Charsets.US_ASCII))
                        o.write(ByteArray(rest - 8))
                    }
                    else -> o.write(payload, a.startPos, a.dim)
                }
            }
        }
        return true
    }

    /** Adds [delta] to all audio chunk offsets (stco/co64) inside the atom from [fromPos] to [a]. */
    private fun fixOffsets(b: ByteArray, fromPos: Int, a: Int, delta: Int) {
        val bb = ByteBuffer.wrap(b)
        var p = fromPos
        while (p + 8 <= a) {
            val dim = bb.getInt(p)
            if (dim < 8 || p + dim > a) return
            val kind = String(b, p + 4, 4, Charsets.ISO_8859_1)
            when (kind) {
                "trak", "mdia", "minf", "stbl", "edts" -> fixOffsets(b, p + 8, p + dim, delta)
                "stco" -> {
                    val n = bb.getInt(p + 12)
                    for (i in 0 until n) {
                        val q = p + 16 + i * 4
                        bb.putInt(q, bb.getInt(q) + delta)
                    }
                }
                "co64" -> {
                    val n = bb.getInt(p + 12)
                    for (i in 0 until n) {
                        val q = p + 16 + i * 8
                        bb.putLong(q, bb.getLong(q) + delta)
                    }
                }
            }
            p += dim
        }
    }
}
