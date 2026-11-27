package it.esempio.registratore

import android.content.Context
import java.io.File

/** Folder emoji and renaming. */
object Folders {

    private const val EMOJI_PREFIX = "emoji_cartella:"

    /** The suggested emoji (any emoji can be typed anyway). */
    val SUGGESTED_EMOJI = listOf(
        "📚", "📝", "🎓", "🏛️", "🎨", "🧪", "🧮", "📊", "💼", "⚖️",
        "🌍", "🧠", "💡", "🎵", "🗣️", "🤝", "❤️", "🩺", "💻", "⭐",
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(RecorderService.PREFS, Context.MODE_PRIVATE)

    fun emoji(ctx: Context, folder: String): String? =
        prefs(ctx).getString(EMOJI_PREFIX + folder, null)?.takeIf { it.isNotBlank() }

    fun setEmoji(ctx: Context, folder: String, emoji: String?) {
        val e = emoji?.let { firstSymbol(it) }
        val editOp = prefs(ctx).edit()
        if (e.isNullOrBlank()) editOp.remove(EMOJI_PREFIX + folder) else editOp.putString(EMOJI_PREFIX + folder, e)
        editOp.apply()
    }

    /** The first visible "character", even if it's a composite emoji (flags, people, etc.). */
    fun firstSymbol(textValue: String): String {
        val t = textValue.trim()
        if (t.isEmpty()) return ""
        val it = java.text.BreakIterator.getCharacterInstance()
        it.setText(t)
        val endPos = it.next()
        return if (endPos == java.text.BreakIterator.DONE) t else t.substring(0, endPos)
    }

    /** "📚 history", or "history" if it has no emoji. */
    fun tagLabel(ctx: Context, folder: String): String =
        emoji(ctx, folder)?.let { "$it $folder" } ?: folder

    /** The automatic title of recordings: "17-11-2026 09.30 - history", possibly with " (2)". */
    private fun autoTitle(folder: String) =
        Regex("^(\\d{2}-\\d{2}-\\d{4} \\d{2}\\.\\d{2}) - " + Regex.escape(folder) + "( \\(\\d+\\))?$")

    /**
     * Changes a folder's name. Recordings with the automatic title
     * ("date time - old name") take the new name; those renamed by hand stay as they are.
     * @param movedFlag called for every changed path (first the folder, then the renamed recordings):
     *   the service needs it to follow the ongoing recording and the queued jobs
     * @return the new name, or null if it isn't valid or already exists
     */
    fun rename(ctx: Context, oldValue: String, newName: String, movedFlag: (String, String) -> Unit = { _, _ -> }): String? {
        val newValue = Library.cleanName(newName)
        if (newValue.isEmpty() || newValue.startsWith(".")) return null
        if (newValue == oldValue) return newValue
        val rootDir = Library.rootDir(ctx)
        val oldDir = File(rootDir, oldValue)
        val newDir = File(rootDir, newValue)
        // Same name with different capitalization: fine; name of another folder: no.
        if (newDir.exists() && !newValue.equals(oldValue, ignoreCase = true)) return null
        if (!oldDir.renameTo(newDir)) return null
        movedFlag(oldDir.absolutePath, newDir.absolutePath)

        // Automatic titles
        val rule = autoTitle(oldValue)
        var renamed = 0
        for (recording in Library.listAll(ctx, newValue)) {
            val m = rule.matchEntire(recording.itemName) ?: continue
            val titleText = Library.freeName(newDir, "${m.groupValues[1]} - $newValue")
            val newOne = recording.rename(titleText) ?: continue
            movedFlag(recording.base, newOne.base)
            renamed++
        }

        // Emoji and selected folder follow the new name.
        val p = prefs(ctx)
        val e = p.getString(EMOJI_PREFIX + oldValue, null)
        val editOp = p.edit()
        editOp.remove(EMOJI_PREFIX + oldValue)
        if (e != null) editOp.putString(EMOJI_PREFIX + newValue, e)
        if (p.getString(RecorderService.KEY_FOLDER, null) == oldValue) editOp.putString(RecorderService.KEY_FOLDER, newValue)
        editOp.apply()
        DebugLog.writeOut("folders", "«$oldValue» → «$newValue» · automatic titles updated: $renamed")
        return newValue
    }
}
