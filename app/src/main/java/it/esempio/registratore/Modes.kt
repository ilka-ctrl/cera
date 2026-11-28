package it.esempio.registratore

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Recording modes created by the user, besides Lecture, Other and Interview.
 *
 * A mode is a name, an icon (the same icons as Android's Modes) and what to do with the recording:
 * transcription, speakers, compressed or raw audio, copy without background noise.
 * A recording made with a mode is saved with the closest built-in type ("tipo") for everything that
 * already depends on it, plus the mode id ("modalita") for its name and icon.
 */
object Modes {

    private const val KEY_MODES = "modalita_personalizzate"
    private const val ID_PREFIX = "m_"

    /** Transcription of a mode. */
    const val TRANSCRIBE_DEFAULT = 0   // as in Settings › Transcription
    const val TRANSCRIBE_LIVE = 1      // while recording
    const val TRANSCRIBE_AFTER = 2     // at the end
    const val TRANSCRIBE_NONE = 3      // never (it can still be done later from the recording)

    /** Speakers of a mode. */
    const val SPEAKERS_NONE = 0
    const val SPEAKERS_LECTURE = 1     // lecturer and questions
    const val SPEAKERS_INTERVIEW = 2   // asks how many people, before recording

    data class Mode(
        val id: String,
        val name: String,
        val icon: String,
        val transcription: Int = TRANSCRIBE_DEFAULT,
        val speakers: Int = SPEAKERS_NONE,
        /** True: the audio stays an uncompressed WAV, at the highest quality. */
        val raw: Boolean = false,
        /** True: also a copy without background noise. */
        val denoise: Boolean = false,
    ) {
        /** The built-in type that behaves the same for the rest of the app. */
        val baseKind: String get() = when (speakers) {
            SPEAKERS_LECTURE -> Library.TYPE_LECTURE
            SPEAKERS_INTERVIEW -> Library.TYPE_INTERVIEW
            else -> Library.TYPE_OTHER
        }
    }

    /**
     * The icons to choose from: the same as Android's Modes (Settings › Modes), from AOSP (Apache 2.0).
     * Key (saved in the mode) to drawable.
     */
    val ICONS: List<Pair<String, Int>> = listOf(
        "work" to R.drawable.ic_modo_work,
        "book" to R.drawable.ic_modo_book,
        "classical_building" to R.drawable.ic_modo_classical_building,
        "speech_bubble" to R.drawable.ic_modo_speech_bubble,
        "group_of_people" to R.drawable.ic_modo_group_of_people,
        "headphones" to R.drawable.ic_modo_headphones,
        "lightbulb" to R.drawable.ic_modo_lightbulb,
        "piano" to R.drawable.ic_modo_piano,
        "palette" to R.drawable.ic_modo_palette,
        "theater" to R.drawable.ic_modo_theater,
        "tv" to R.drawable.ic_modo_tv,
        "gaming" to R.drawable.ic_modo_gaming,
        "house" to R.drawable.ic_modo_house,
        "apartment_building" to R.drawable.ic_modo_apartment_building,
        "workshop" to R.drawable.ic_modo_workshop,
        "schedule_calendar" to R.drawable.ic_modo_schedule_calendar,
        "schedule_time" to R.drawable.ic_modo_schedule_time,
        "driving" to R.drawable.ic_modo_driving,
        "train" to R.drawable.ic_modo_train,
        "child" to R.drawable.ic_modo_child,
        "heart" to R.drawable.ic_modo_heart,
        "lotus_flower" to R.drawable.ic_modo_lotus_flower,
        "bedtime" to R.drawable.ic_modo_bedtime,
        "immersive" to R.drawable.ic_modo_immersive,
        "star_badge" to R.drawable.ic_modo_star_badge,
        "fork_and_knife" to R.drawable.ic_modo_fork_and_knife,
        "croissant" to R.drawable.ic_modo_croissant,
        "shopping_cart" to R.drawable.ic_modo_shopping_cart,
        "gym" to R.drawable.ic_modo_gym,
        "running" to R.drawable.ic_modo_running,
        "hiking" to R.drawable.ic_modo_hiking,
        "swimming" to R.drawable.ic_modo_swimming,
        "ball_sports" to R.drawable.ic_modo_ball_sports,
        "golf" to R.drawable.ic_modo_golf,
        "martial_arts" to R.drawable.ic_modo_martial_arts,
        "beach" to R.drawable.ic_modo_beach,
        "camping" to R.drawable.ic_modo_camping,
        "snowflake" to R.drawable.ic_modo_snowflake,
        "animal_paw" to R.drawable.ic_modo_animal_paw,
        "other" to R.drawable.ic_modo_other,
    )

    fun iconRes(key: String?): Int = ICONS.firstOrNull { it.first == key }?.second ?: R.drawable.ic_modo_other

    fun isCustom(kind: String?) = kind != null && kind.startsWith(ID_PREFIX)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(RecorderService.PREFS, Context.MODE_PRIVATE)

    fun all(ctx: Context): List<Mode> = try {
        val a = JSONArray(prefs(ctx).getString(KEY_MODES, "[]"))
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Mode(
                id = o.getString("id"),
                name = o.optString("name"),
                icon = o.optString("icon", "other"),
                transcription = o.optInt("transcription", TRANSCRIBE_DEFAULT),
                speakers = o.optInt("speakers", SPEAKERS_NONE),
                raw = o.optBoolean("raw", false),
                denoise = o.optBoolean("denoise", false),
            )
        }
    } catch (e: Exception) {
        DebugLog.reportError("modes", "unreadable", e)
        emptyList()
    }

    fun find(ctx: Context, id: String?): Mode? = if (!isCustom(id)) null else all(ctx).firstOrNull { it.id == id }

    private fun saveAll(ctx: Context, modes: List<Mode>) {
        val a = JSONArray()
        for (m in modes) a.put(
            JSONObject()
                .put("id", m.id).put("name", m.name).put("icon", m.icon)
                .put("transcription", m.transcription).put("speakers", m.speakers)
                .put("raw", m.raw).put("denoise", m.denoise)
        )
        prefs(ctx).edit().putString(KEY_MODES, a.toString()).apply()
    }

    fun newId() = ID_PREFIX + System.currentTimeMillis().toString(36)

    /** Adds or replaces (same id) a mode; a new one is also enabled in the Record menu. */
    fun save(ctx: Context, mode: Mode) {
        val list = all(ctx).toMutableList()
        val i = list.indexOfFirst { it.id == mode.id }
        if (i >= 0) list[i] = mode else list.add(mode)
        saveAll(ctx, list)
        if (i < 0) Setup.setCategory(ctx, mode.id, true)
    }

    /** Deletes a mode (its recordings keep their type and fall back to its icon). */
    fun delete(ctx: Context, id: String) {
        Setup.setCategory(ctx, id, false)
        saveAll(ctx, all(ctx).filter { it.id != id })
        // If no category is left enabled, Setup.categories() falls back to "Other".
    }

    /** One line that sums up a user mode: "Transcribed at the end · Speakers · Raw audio". */
    fun describe(ctx: Context, m: Modes.Mode): String = listOfNotNull(
        ctx.getString(
            when (m.transcription) {
                Modes.TRANSCRIBE_LIVE -> R.string.modo_trascrivi_vivo
                Modes.TRANSCRIBE_AFTER -> R.string.modo_trascrivi_dopo
                Modes.TRANSCRIBE_NONE -> R.string.modo_trascrivi_mai
                else -> R.string.modo_trascrivi_predefinito
            }
        ),
        when (m.speakers) {
            Modes.SPEAKERS_LECTURE -> ctx.getString(R.string.modo_interlocutori_lezione)
            Modes.SPEAKERS_INTERVIEW -> ctx.getString(R.string.modo_interlocutori_intervista)
            else -> null
        },
        ctx.getString(if (m.raw) R.string.modo_audio_grezzo else R.string.modo_audio_compresso),
        if (m.denoise) ctx.getString(R.string.modo_copia_pulita) else null,
    ).joinToString(" · ")
}
