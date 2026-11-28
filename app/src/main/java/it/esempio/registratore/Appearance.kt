package it.esempio.registratore

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.WindowCompat
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions

/**
 * App appearance (Settings › Appearance):
 * - theme: automatic (follows the phone), light or dark;
 * - pure black in the dark theme (uses less power on OLED screens);
 * - colors: from the phone wallpaper (Material You) or from a palette, generated with the
 *   same Material 3 system starting from one color.
 */
object Appearance {

    const val THEME_AUTO = "automatico"
    const val THEME_LIGHT = "chiaro"
    const val THEME_DARK = "scuro"

    private const val KEY_THEME = "aspetto_tema"
    private const val KEY_BLACK = "aspetto_nero"
    private const val KEY_OPENING = "animazione_apertura"
    private const val KEY_COLOR = "aspetto_colore"
    /** The last color picked (kept even when Material You is turned back on). */
    private const val KEY_SEED = "aspetto_seme"
    const val DEFAULT_SEED = 0xFF6750A4.toInt()
    /** Incremented on every change: screens already open are recreated with the new appearance. */
    private const val KEY_VERSION = "aspetto_versione"

    /** 0 = colors from the phone wallpaper. */
    const val WALLPAPER_COLOR = 0

    class Palette(val itemName: Int, val colorValue: Int)

    /** The suggested seed colors (like Android's palettes). */
    val PALETTES = listOf(
        Palette(R.string.colore_viola, 0xFF6750A4.toInt()),
        Palette(R.string.colore_azzurro, 0xFF006A6A.toInt()),
        Palette(R.string.colore_verde, 0xFF4C662B.toInt()),
        Palette(R.string.colore_rosa, 0xFF8E4957.toInt()),
        Palette(R.string.colore_rosso, 0xFF8F4C38.toInt()),
        Palette(R.string.colore_giallo, 0xFF6D5E0F.toInt()),
        Palette(R.string.colore_blu, 0xFF415F91.toInt()),
        Palette(R.string.colore_arancione, 0xFF8B5000.toInt()),
        Palette(R.string.colore_grigio, 0xFF5D5F5F.toInt()),
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(RecorderService.PREFS, Context.MODE_PRIVATE)

    fun themeValue(ctx: Context): String = prefs(ctx).getString(KEY_THEME, THEME_AUTO) ?: THEME_AUTO
    fun black(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_BLACK, true)
    fun colorValue(ctx: Context): Int = prefs(ctx).getInt(KEY_COLOR, WALLPAPER_COLOR)
    fun versionValue(ctx: Context): Int = prefs(ctx).getInt(KEY_VERSION, 0)

    private fun nightMode(themeValue: String) = when (themeValue) {
        THEME_LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
        THEME_DARK -> AppCompatDelegate.MODE_NIGHT_YES
        else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
    }

    /** At app startup. */
    fun initialize(ctx: Context) {
        AppCompatDelegate.setDefaultNightMode(nightMode(themeValue(ctx)))
    }

    fun setThemeMode(ctx: Context, themeValue: String) {
        prefs(ctx).edit().putString(KEY_THEME, themeValue).putInt(KEY_VERSION, versionValue(ctx) + 1).apply()
        AppCompatDelegate.setDefaultNightMode(nightMode(themeValue))   // recreates the open screens by itself
    }

    /** The opening animation (wax drop that becomes the seal); off = the seal is shown still. */
    fun openingAnimation(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_OPENING, true)

    /**
     * Android remembers the opening-screen theme for the next launches (setSplashScreenTheme):
     * the default one is animated, Theme.Registratore.AperturaStatica is not.
     */
    fun setOpeningAnimation(a: Activity, yes: Boolean) {
        prefs(a).edit().putBoolean(KEY_OPENING, yes).apply()
        try {
            a.splashScreen.setSplashScreenTheme(if (yes) android.content.res.Resources.ID_NULL else R.style.Theme_Registratore_AperturaStatica)
        } catch (e: Exception) {
            DebugLog.reportError("appearance", "splash theme", e)
        }
    }

    fun setBlack(ctx: Context, black: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_BLACK, black).putInt(KEY_VERSION, versionValue(ctx) + 1).apply()
    }

    fun setColor(ctx: Context, colorValue: Int) {
        val e = prefs(ctx).edit().putInt(KEY_COLOR, colorValue).putInt(KEY_VERSION, versionValue(ctx) + 1)
        if (colorValue != WALLPAPER_COLOR) e.putInt(KEY_SEED, colorValue)
        e.apply()
    }

    /** Material You = the system colors (from the phone wallpaper). */
    fun materialYou(ctx: Context) = colorValue(ctx) == WALLPAPER_COLOR

    /** The seed color picked by hand (even if Material You is currently on). */
    fun seed(ctx: Context): Int = prefs(ctx).getInt(KEY_SEED, colorValue(ctx).takeIf { it != WALLPAPER_COLOR } ?: DEFAULT_SEED)

    fun setMaterialYou(ctx: Context, yes: Boolean) = setColor(ctx, if (yes) WALLPAPER_COLOR else seed(ctx))

    fun dark(ctx: Context): Boolean =
        (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    /** Call in every screen's onCreate, before showing its content. */
    fun applyOn(a: Activity) {
        val black = black(a) && dark(a)
        val colorValue = colorValue(a)
        var applied = false
        val options = DynamicColorsOptions.Builder()
        if (colorValue != WALLPAPER_COLOR) options.setContentBasedSource(colorValue)
        options.setOnAppliedCallback {
            applied = true
            if (black) it.theme.applyStyle(R.style.SfondoNero, true)
        }
        try {
            DynamicColors.applyToActivityIfAvailable(a, options.build())
        } catch (e: Exception) {
            DebugLog.reportError("appearance", "colors not applied", e)
        }
        // Without dynamic colors (shouldn't happen from Android 12 on) the base ones stay.
        if (!applied && black) a.theme.applyStyle(R.style.SfondoNero, true)
    }

    /** Dark status and navigation bar icons on the light theme, light ones on the dark theme. */
    fun sysBars(a: Activity) {
        val light = !dark(a)
        WindowCompat.getInsetsController(a.window, a.window.decorView).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
    }
}
