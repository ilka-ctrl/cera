package it.esempio.registratore

import android.app.Activity
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecord
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.Spinner
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * The microphones connected to the phone and the one chosen for recording.
 * By default the phone's own is used; the choice is made in the settings, or from the dialog
 * that appears when a new microphone is connected.
 */
object Microphones {

    private const val KEY_CHOSEN = "microfono"              // "" = the phone's microphone
    private const val KEY_KNOWN = "microfoni_conosciuti"

    /** The input types that make sense for recording (no "phone call", "FM", etc.). */
    private val USEFUL_TYPES = setOf(
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_ACCESSORY,
        AudioDeviceInfo.TYPE_LINE_ANALOG,
        AudioDeviceInfo.TYPE_LINE_DIGITAL,
    )

    private fun am(ctx: Context) = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private fun prefs(ctx: Context) = ctx.getSharedPreferences(RecorderService.PREFS, Context.MODE_PRIVATE)

    /** Identifies a microphone even after it has been disconnected and reconnected. */
    fun keyOf(d: AudioDeviceInfo): String = "${d.type}|${d.productName}"

    fun isBluetooth(d: AudioDeviceInfo): Boolean =
        d.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || d.type == AudioDeviceInfo.TYPE_BLE_HEADSET

    /** The external microphones connected right now (the phone's own is always available and isn't listed). */
    fun externals(ctx: Context): List<AudioDeviceInfo> =
        am(ctx).getDevices(AudioManager.GET_DEVICES_INPUTS)
            .filter { it.type in USEFUL_TYPES }
            .distinctBy { keyOf(it) }

    fun itemName(ctx: Context, d: AudioDeviceInfo): String {
        val kind = ctx.getString(
            when (d.type) {
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET -> R.string.mic_bluetooth
                AudioDeviceInfo.TYPE_WIRED_HEADSET -> R.string.mic_cuffie_filo
                AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY -> R.string.mic_usb
                else -> R.string.mic_esterno
            }
        )
        val product = d.productName?.toString()?.trim().orEmpty()
        return if (product.isEmpty() || product == android.os.Build.MODEL) kind else "$kind · $product"
    }

    fun chosenKey(ctx: Context): String = prefs(ctx).getString(KEY_CHOSEN, "").orEmpty()

    fun setValue(ctx: Context, keyOf: String) {
        prefs(ctx).edit().putString(KEY_CHOSEN, keyOf).apply()
        DebugLog.writeOut("microphone", "chosen: ${keyOf.ifEmpty { "phone" }}")
    }

    /** The chosen microphone, if connected; null = the phone's own. */
    fun chosen(ctx: Context): AudioDeviceInfo? {
        val c = chosenKey(ctx)
        if (c.isEmpty()) return null
        return externals(ctx).firstOrNull { keyOf(it) == c }
    }

    /**
     * Applies the chosen microphone to a recording. If it isn't connected, the phone's own is used.
     * @return the external microphone used (to be passed to [releaseIt] afterwards), or null
     */
    fun applyOn(ctx: Context, rec: AudioRecord): AudioDeviceInfo? {
        val d = chosen(ctx)
        if (d == null) {
            if (chosenKey(ctx).isNotEmpty()) DebugLog.writeOut("microphone", "the chosen microphone isn't connected: using the phone's")
            return null
        }
        rec.preferredDevice = d
        // Bluetooth microphones only work with the "phone call" link active.
        if (isBluetooth(d)) {
            val ok = try {
                am(ctx).setCommunicationDevice(d)
            } catch (e: Exception) {
                DebugLog.reportError("microphone", "setCommunicationDevice failed", e)
                false
            }
            DebugLog.writeOut("microphone", "Bluetooth enabled: $ok")
        }
        return d
    }

    fun releaseIt(ctx: Context, d: AudioDeviceInfo?) {
        if (d != null && isBluetooth(d)) {
            try {
                am(ctx).clearCommunicationDevice()
            } catch (_: Exception) {
            }
        }
    }

    // ------------------------------------------------------------------
    // New microphones
    // ------------------------------------------------------------------

    /**
     * Returns the external microphones never seen before, and marks them as seen.
     * The very first time it marks all connected ones without reporting them.
     */
    fun newItems(ctx: Context): List<AudioDeviceInfo> {
        val p = prefs(ctx)
        val currentOnes = externals(ctx)
        if (!p.contains(KEY_KNOWN)) {
            p.edit().putStringSet(KEY_KNOWN, currentOnes.map { keyOf(it) }.toSet()).apply()
            return emptyList()
        }
        val knownDevices = p.getStringSet(KEY_KNOWN, emptySet()).orEmpty()
        val newItems = currentOnes.filter { keyOf(it) !in knownDevices }
        if (newItems.isNotEmpty()) {
            p.edit().putStringSet(KEY_KNOWN, knownDevices + newItems.map { keyOf(it) }).apply()
        }
        return newItems
    }

    /** "New microphone connected" dialog with the drop-down menu to choose which one to use. */
    fun askForNew(a: Activity, newValue: AudioDeviceInfo) {
        val externals = externals(a)
        val keyList = listOf("") + externals.map { keyOf(it) }
        val names = listOf(a.getString(R.string.mic_telefono)) + externals.map { itemName(a, it) }
        val dropdown = Spinner(a).apply {
            adapter = ArrayAdapter(a, android.R.layout.simple_spinner_dropdown_item, names)
            setSelection(keyList.indexOf(keyOf(newValue)).coerceAtLeast(0))
        }
        val container = FrameLayout(a).apply {
            val m = (20 * a.resources.displayMetrics.density).toInt()
            setPadding(m, m / 2, m, 0)
            addView(dropdown)
        }
        MaterialAlertDialogBuilder(a)
            .setTitle(R.string.mic_nuovo_titolo)
            .setMessage(a.getString(R.string.mic_nuovo_testo, itemName(a, newValue)))
            .setView(container)
            .setPositiveButton(R.string.usa) { _, _ ->
                val i = dropdown.selectedItemPosition
                val chosen = externals.getOrNull(i - 1)
                if (chosen != null && isBluetooth(chosen)) {
                    headsetWarning(a, onConfirm = { setValue(a, keyList[i]) })
                } else {
                    setValue(a, keyList.getOrElse(i) { "" })
                }
            }
            .setNegativeButton(R.string.lascia_com_e, null)
            .show()
    }

    /** Warning about Bluetooth headset microphones, before choosing one. */
    fun headsetWarning(a: Activity, onConfirm: () -> Unit, cancelJob: () -> Unit = {}) {
        MaterialAlertDialogBuilder(a)
            .setTitle(R.string.mic_avviso_titolo)
            .setMessage(R.string.mic_avviso_testo)
            .setPositiveButton(R.string.usa_comunque) { _, _ -> onConfirm() }
            .setNegativeButton(R.string.annulla) { _, _ -> cancelJob() }
            .setOnCancelListener { cancelJob() }
            .show()
    }
}
