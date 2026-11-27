package it.esempio.registratore

import android.content.Context
import java.util.Locale

/**
 * The language for Google speech recognition (live transcription and "Transcribe again" with the service).
 * Parakeet instead doesn't take a language: it detects it by itself, chunk by chunk, among 25 European languages.
 */
object Languages {
    const val KEY = "lingua"

    /** Code and name, in display order. */
    val MANIFEST_ENTRY = listOf(
        "it-IT" to "Italiano",
        "en-US" to "English (US)",
        "en-GB" to "English (UK)",
        "es-ES" to "Español",
        "fr-FR" to "Français",
        "de-DE" to "Deutsch",
        "pt-PT" to "Português",
        "nl-NL" to "Nederlands",
        "pl-PL" to "Polski",
        "ro-RO" to "Română",
        "ru-RU" to "Русский",
        "uk-UA" to "Українська",
    )

    /**
     * Until the user picks one, the phone's language: the same language and country if it's in the list,
     * otherwise the same language (e.g. en-AU -> English (US)), otherwise the system tag as it is.
     */
    fun systemDefault(): String {
        val l = Locale.getDefault()
        val tag = "${l.language}-${l.country}"
        MANIFEST_ENTRY.firstOrNull { it.first.equals(tag, ignoreCase = true) }?.let { return it.first }
        MANIFEST_ENTRY.firstOrNull { it.first.substringBefore('-') == l.language }?.let { return it.first }
        return l.toLanguageTag()
    }

    fun choice(ctx: Context): String =
        ctx.getSharedPreferences(RecorderService.PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: systemDefault()

    /** The list to choose from: the known languages, plus the current one if it isn't among them. */
    fun entries(ctx: Context): List<Pair<String, String>> {
        val current = choice(ctx)
        return if (MANIFEST_ENTRY.any { it.first == current }) MANIFEST_ENTRY else MANIFEST_ENTRY + (current to itemName(current))
    }

    fun setValue(ctx: Context, codeValue: String) {
        ctx.getSharedPreferences(RecorderService.PREFS, Context.MODE_PRIVATE).edit().putString(KEY, codeValue).apply()
    }

    fun itemName(codeValue: String): String = MANIFEST_ENTRY.firstOrNull { it.first == codeValue }?.second
        ?: Locale.forLanguageTag(codeValue).let { l -> l.getDisplayName(l).replaceFirstChar { it.titlecase(l) } }.ifBlank { codeValue }
}
