package it.esempio.registratore

import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.Bundle
import android.os.IBinder
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Common base for screens: binds to the service while the screen is visible and receives
 * updates. When the screen isn't visible it updates nothing (saves power).
 */
abstract class BaseActivity : AppCompatActivity(), RecorderService.StateListener {

    protected var service: RecorderService? = null
        private set
    private var connected = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val s = (binder as RecorderService.Link).service
            service = s
            s.addListener(this@BaseActivity)
            onStateChanged()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null
        }
    }

    /** Which appearance version the screen was created with (see onResume). */
    private var appearanceVersion = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        Appearance.applyOn(this)
        appearanceVersion = Appearance.versionValue(this)
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        Appearance.sysBars(this)
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        // Buttons and tabs "squish" when tapped and bounce back.
        Motion.applyTo(findViewById(android.R.id.content))
    }

    override fun onResume() {
        super.onResume()
        // Colors or pure black changed in Settings while this screen was in the background: recreate it.
        if (appearanceVersion != Appearance.versionValue(this)) recreate()
    }

    /** Notices when a microphone is connected or disconnected. */
    private val microphoneObserver = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedItems: Array<out AudioDeviceInfo>) {
            // A microphone never seen before: ask whether to use it.
            Microphones.newItems(this@BaseActivity).firstOrNull()?.let { Microphones.askForNew(this@BaseActivity, it) }
            onMicrophonesChanged()
        }

        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = onMicrophonesChanged()
    }

    /** Called when the list of connected microphones changes (used by the Settings screen). */
    protected open fun onMicrophonesChanged() {}

    override fun onStart() {
        super.onStart()
        connected = bindService(Intent(this, RecorderService::class.java), connection, BIND_AUTO_CREATE)
        (getSystemService(AUDIO_SERVICE) as AudioManager).registerAudioDeviceCallback(microphoneObserver, Handler(Looper.getMainLooper()))
    }

    override fun onStop() {
        super.onStop()
        (getSystemService(AUDIO_SERVICE) as AudioManager).unregisterAudioDeviceCallback(microphoneObserver)
        service?.removeListener(this)
        service = null
        if (connected) {
            unbindService(connection)
            connected = false
        }
    }

    /** Sends a command to the service (screens are in the foreground, so it's allowed). */
    protected fun command(actionName: String, applySetup: Intent.() -> Unit = {}) {
        startService(Intent(this, RecorderService::class.java).setAction(actionName).apply(applySetup))
    }

    /**
     * Leaves room for the status bar and the navigation bar.
     * @param below false if there is an app navigation bar at the bottom, which takes care of the space itself
     */
    protected fun applyInsets(rootDir: View, below: Boolean = true) {
        ViewCompat.setOnApplyWindowInsetsListener(rootDir) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left, b.top, b.right, if (below) b.bottom else 0)
            insets
        }
    }
}
