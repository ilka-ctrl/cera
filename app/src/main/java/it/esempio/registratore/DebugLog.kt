package it.esempio.registratore

import android.content.Context
import android.os.Build
import java.io.File
import java.io.FileWriter
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Debug log, only if enabled in the settings (when off it writes nothing).
 * Contains only technical information: formats, timings, errors. Never the audio or the transcribed text.
 * It stays on the phone (in the app's internal storage) until you share it.
 */
object DebugLog {

    const val KEY_ENABLED = "diario_attivo"
    private const val MAX_BYTE = 2 * 1024 * 1024L   // above 2 MB the old log is set aside

    @Volatile private var running = false
    private var file: File? = null
    private var oldValue: File? = null
    private val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ITALY)

    fun initialize(ctx: Context) {
        file = File(ctx.filesDir, "diagnostica.txt")
        oldValue = File(ctx.filesDir, "diagnostica_precedente.txt")
        running = ctx.getSharedPreferences(RecorderService.PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)
        if (running) headerView(ctx)
    }

    fun running(): Boolean = running

    fun setValue(ctx: Context, yes: Boolean) {
        ctx.getSharedPreferences(RecorderService.PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, yes).apply()
        if (yes && !running) {
            running = true
            headerView(ctx)
        } else if (!yes && running) {
            writeOut("diario", "log disattivato")
            running = false
        }
    }

    /** The file to share (the current log, with the previous one appended if there is one). */
    fun fileToShare(ctx: Context): File? {
        val f = file ?: return null
        val v = oldValue
        if (v == null || !v.exists()) return f.takeIf { it.exists() }
        val together = File(ctx.cacheDir, "diagnostica_completa.txt")
        together.writeText(v.readText() + "\n----- log attuale -----\n" + (if (f.exists()) f.readText() else ""))
        return together
    }

    fun erase() {
        synchronized(this) {
            file?.delete()
            oldValue?.delete()
        }
    }

    fun sizeOf(): Long = (file?.length() ?: 0) + (oldValue?.length() ?: 0)

    fun writeOut(category: String, statusMessage: String) {
        if (!running) return
        val f = file ?: return
        synchronized(this) {
            try {
                if (f.length() > MAX_BYTE) {
                    oldValue?.delete()
                    oldValue?.let { f.renameTo(it) }
                }
                FileWriter(f, true).use {
                    it.write("${timeFormat.format(Date())} [${Thread.currentThread().name}] $category: $statusMessage\n")
                }
            } catch (_: Exception) {
            }
        }
    }

    // ------------------------------------------------------------------
    // The log is always in English, whatever the app language. Messages shown to the user
    // (for example the outcome of a job) are translated back to English with the app's own strings.
    // ------------------------------------------------------------------

    private var reverse: List<Pair<Regex, String>>? = null

    /** The recording type in English (the saved value is Italian: "lezione", "altro", "intervista"). */
    fun typeName(kind: String?): String = when (kind) {
        Library.TYPE_LECTURE -> "lecture"
        Library.TYPE_INTERVIEW -> "interview"
        Library.TYPE_OTHER -> "other"
        else -> kind ?: "-"
    }

    /** [text], a message shown in the app's language, in English (or as it is, if it can't be matched). */
    fun inEnglish(ctx: Context, text: String): String {
        val rules = reverse ?: buildReverse(ctx).also { reverse = it }
        if (rules.isEmpty()) return text
        return text.lines().joinToString("\n") { line ->
            rules.firstNotNullOfOrNull { (regex, english) ->
                regex.matchEntire(line)?.let { m ->
                    var i = 0
                    english.replace(Regex("%(\\d+\\$)?[sd]")) { _ -> m.groupValues.getOrElse(++i) { "" } }
                }
            } ?: line
        }
    }

    /** For every app string with a different English text: a pattern in the current language and its English text. */
    private fun buildReverse(ctx: Context): List<Pair<Regex, String>> = try {
        val config = android.content.res.Configuration(ctx.resources.configuration).apply { setLocale(java.util.Locale.ENGLISH) }
        val english = ctx.createConfigurationContext(config).resources
        val local = ctx.resources
        R.string::class.java.fields.mapNotNull { field ->
            val id = field.getInt(null)
            val here = local.getString(id)
            val en = english.getString(id)
            if (here == en || here.length < 4) return@mapNotNull null
            // "%1$s", "%d"… become groups; the rest must match exactly.
            val pattern = here.split(Regex("%(\\d+\\$)?[sd]")).joinToString("(.*?)") { Regex.escape(it) }
            Regex(pattern) to en.replace("%%", "%")
        }.sortedByDescending { it.first.pattern.length } // the most specific first
    } catch (_: Exception) {
        emptyList()
    }

    fun reportError(category: String, statusMessage: String, t: Throwable) {
        if (!running) return
        val sw = StringWriter()
        t.printStackTrace(PrintWriter(sw))
        writeOut(category, "$statusMessage\n$sw")
    }

    private fun headerView(ctx: Context) {
        val versionValue = try {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
        } catch (_: Exception) {
            "?"
        }
        val models = ModelStore.topLevelModels(ctx)
        writeOut(
            "startup",
            "app $versionValue · Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL} · " +
                "build ${Build.DISPLAY} · Parakeet=${Parakeet.available(ctx)} · Silero=${SileroVad.available(ctx)} · models=$models · " +
                "services=${RecorderService.installedServices(ctx).map { it.flattenToShortString() }} · " +
                "chosen=${RecorderService.chosenService(ctx)?.flattenToShortString()} · language=${java.util.Locale.getDefault().toLanguageTag()}"
        )
    }
}
