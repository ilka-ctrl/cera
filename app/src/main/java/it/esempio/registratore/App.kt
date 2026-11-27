package it.esempio.registratore

import android.app.Application

/** App startup: theme (light/dark) and debug log. Colors are applied to every screen (BaseActivity). */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Appearance.initialize(this)

        // Debug log (only if enabled): also records app crashes.
        DebugLog.initialize(this)
        val defaultValue = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, reportError ->
            DebugLog.reportError("CRASH", "the app closed because of an error", reportError)
            defaultValue?.uncaughtException(thread, reportError)
        }
    }
}
