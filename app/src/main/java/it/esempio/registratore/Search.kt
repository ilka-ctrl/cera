package it.esempio.registratore

import java.text.Normalizer

/**
 * Search in titles and transcripts, ignoring case and accents
 * ("perche" also finds "Perché"). Pure Kotlin, no Android dependencies.
 */
object Search {

    /** For each character up to U+024F, its lowercase unaccented version. */
    private val table = CharArray(0x250) { c ->
        val base = Normalizer.normalize(c.toChar().toString(), Normalizer.Form.NFD)
        (base.firstOrNull() ?: c.toChar()).lowercaseChar()
    }

    /** Same length as the original text: so the positions match. */
    fun normalizeText(textValue: String): String {
        val out = CharArray(textValue.length)
        for (i in textValue.indices) {
            val c = textValue[i]
            out[i] = if (c.code < table.size) table[c.code] else c.lowercaseChar()
        }
        return String(out)
    }

    /** The searched words (all must appear, in any order). */
    fun words(question: String): List<String> =
        normalizeText(question).split(Regex("\\s+")).filter { it.isNotBlank() }

    fun containsAll_(normalizedText: String, words: List<String>): Boolean =
        words.all { normalizedText.contains(it) }

    /** All the [start, end) positions where the searched words appear. */
    fun positions(normalizedText: String, words: List<String>): List<IntRange> {
        val resultValue = ArrayList<IntRange>()
        for (p in words) {
            var fromPos = normalizedText.indexOf(p)
            while (fromPos >= 0) {
                resultValue.add(fromPos until fromPos + p.length)
                fromPos = normalizedText.indexOf(p, fromPos + p.length)
            }
        }
        return resultValue.sortedBy { it.first }
    }

    /**
     * A snippet of text around the first word found, e.g. "…dei diritti sociali nel…".
     * @return the snippet and the positions, within it, of the words to highlight
     */
    fun extractedFile(textValue: String, words: List<String>, widthPx: Int = 70): Pair<String, List<IntRange>>? {
        val normal = normalizeText(textValue)
        val foundOnes = positions(normal, words)
        val firstRec = foundOnes.firstOrNull() ?: return null
        var fromPos = (firstRec.first - widthPx / 2).coerceAtLeast(0)
        var a = (firstRec.last + 1 + widthPx).coerceAtMost(textValue.length)
        // Don't cut in the middle of a word.
        while (fromPos > 0 && !textValue[fromPos - 1].isWhitespace() && firstRec.first - fromPos < widthPx) fromPos--
        while (a < textValue.length && !textValue[a].isWhitespace() && a - firstRec.last < widthPx * 2) a++
        val prefix = if (fromPos > 0) "…" else ""
        val chunk = prefix + textValue.substring(fromPos, a).trim() + if (a < textValue.length) "…" else ""
        val shift = prefix.length - fromPos + (textValue.substring(fromPos, a).length - textValue.substring(fromPos, a).trimStart().length).let { -it }
        val highlighted = foundOnes
            .filter { it.first >= fromPos && it.last < a }
            .map { (it.first + shift)..(it.last + shift) }
            .filter { it.first >= 0 && it.last < chunk.length }
        return chunk to highlighted
    }
}
