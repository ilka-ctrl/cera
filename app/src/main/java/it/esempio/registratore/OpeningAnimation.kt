package it.esempio.registratore

import android.app.Activity
import android.os.SystemClock
import android.view.animation.PathInterpolator

/**
 * The opening animation is played by Android itself on its opening screen while the app starts
 * (res/drawable/splash_animato: a drop of wax falls, becomes the seal and gets stamped), so no time
 * is lost waiting. Here it's only kept on screen until it has finished, even if the app is ready
 * earlier, and then it goes away with a short fade (the seal grows a little, like in the preview).
 * Settings › Appearance › Opening animation off: Android shows the seal still (Theme.Registratore.AperturaStatica).
 */
object OpeningAnimation {

    private val accel = PathInterpolator(0.3f, 0f, 0.8f, 0.15f)
    private val std = PathInterpolator(0.2f, 0f, 0f, 1f)

    fun play(a: Activity) {
        try {
            a.splashScreen.setOnExitAnimationListener { splash ->
                try {
                    // How much of the animation is still to play (0 if it's over or there isn't one).
                    val start = splash.iconAnimationStart?.toEpochMilli()
                    val length = splash.iconAnimationDuration?.toMillis() ?: 0L
                    // (Depending on the Android version that moment is on the uptime clock or the wall clock:
                    // the closer one is used.)
                    val now = if (start != null && kotlin.math.abs(SystemClock.uptimeMillis() - start) < 60_000) SystemClock.uptimeMillis()
                    else System.currentTimeMillis()
                    val remaining = if (start == null || !Appearance.openingAnimation(a)) 0L
                    else (start + length + 120 - now).coerceIn(0L, 1_000L)
                    splash.postDelayed({
                        // The seal is drawn on its own layer: it fades by itself (a little before the
                        // background, so the background never disappears under it), growing slightly.
                        splash.iconView?.animate()?.alpha(0f)?.scaleX(1.12f)?.scaleY(1.12f)
                            ?.setDuration(180)?.setInterpolator(accel)?.start()
                        splash.animate().alpha(0f).setStartDelay(80).setDuration(200).setInterpolator(std)
                            .withEndAction { splash.remove() }
                            .start()
                    }, remaining)
                    // Safety net: whatever happens, it's gone within 2 seconds.
                    splash.postDelayed({ if (splash.parent != null) splash.remove() }, 2_000)
                } catch (e: Exception) {
                    DebugLog.reportError("opening", "exit", e)
                    splash.remove()
                }
            }
        } catch (e: Exception) {
            DebugLog.reportError("opening", "splash listener", e)
        }
    }
}
