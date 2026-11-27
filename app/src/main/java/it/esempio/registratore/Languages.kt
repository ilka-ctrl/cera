package it.esempio.registratore

import android.content.Context

/**
 * The language for Google speech recognition (live transcription and "Transcribe again" with the service).
 * Parakeet instead doesn't take a language: it detects it by itself, chunk by chunk, among 25 European languages.
 */
object Languages {
    const val KEY = "lingua"
    const val DEFAULT_ITEM = "it-IT"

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

    fun choice(ctx: Context): String =
        ctx.getSharedPreferences(RecorderService.PREFS, Context.MODE_PRIVATE).getString(KEY, DEFAULT_ITEM) ?: DEFAULT_ITEM

    fun setValue(ctx: Context, codeValue: String) {
        ctx.getSharedPreferences(RecorderService.PREFS, Context.MODE_PRIVATE).edit().putString(KEY, codeValue).apply()
    }

    fun itemName(codeValue: String): String = MANIFEST_ENTRY.firstOrNull { it.first == codeValue }?.second ?: codeValue
}
