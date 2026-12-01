package it.esempio.registratore

import android.app.Application

/** App startup: theme (light/dark) and debug log. Colors are applied to every screen (BaseActivity). */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Appearance.initialize(this)

        // Tablets: list and recording side by side. If the system doesn't support it, nothing changes.
        try {
            androidx.window.embedding.RuleController.getInstance(this)
                .setRules(androidx.window.embedding.RuleController.parseRules(this, R.xml.divisione_schermo))
        } catch (e: Throwable) {
            DebugLog.reportError("schermo", "split rules not applied", e)
        }

        // Debug log (only if enabled): also records app crashes.
        DebugLog.initialize(this)
        val defaultValue = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, reportError ->
            DebugLog.reportError("CRASH", "the app closed because of an error", reportError)
            defaultValue?.uncaughtException(thread, reportError)
        }

        // Recordings interrupted by a crash (or by the phone switching off): their WAV gets the right length.
        Thread {
            val fixed = try {
                Recovery.repairAll(this)
            } catch (e: Exception) {
                DebugLog.reportError("recovery", "check failed", e)
                0
            }
            if (fixed > 0) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    android.widget.Toast.makeText(
                        this, resources.getQuantityString(R.plurals.registrazioni_recuperate, fixed, fixed), android.widget.Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }.start()
    }
}
