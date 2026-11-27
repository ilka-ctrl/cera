package it.esempio.registratore

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * Installs the model pack (cera-models-….zip, from the Releases page on GitHub): the APK stays small
 * and the models (Parakeet above all, ~650 MB) are added afterwards. Cera has no internet access:
 * the download is done with the browser, here the zip is only opened and copied into the app's storage.
 *
 * Only the expected files are taken (parakeet/…, the .onnx at the top level, vad/…, licenses/…), with
 * plain names: nothing can end up outside the models folder. The pack is unpacked into a temporary folder
 * and moved into place only at the end, so a broken download leaves the previous models as they were.
 *
 * Create it while the screen is being created (it registers the file picker).
 * @param done called on the main thread after a successful install
 */
class ModelInstaller(private val activity: ComponentActivity, private val done: () -> Unit) {

    private val picker = activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) install(uri)
    }

    /** Opens the file picker (the zip is usually in Downloads). */
    fun pick() {
        try {
            picker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
        } catch (e: Exception) {
            DebugLog.reportError("models", "file picker not available", e)
        }
    }

    /** Opens the download page in the browser (no internet permission needed: the browser does it). */
    fun openDownloadPage() {
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(activity.getString(R.string.url_modelli))))
        } catch (e: Exception) {
            DebugLog.reportError("models", "no browser", e)
        }
    }

    private fun install(uri: Uri) {
        val viewOf = activity.layoutInflater.inflate(R.layout.dialogo_attesa, null)
        val bar = viewOf.findViewById<LinearProgressIndicator>(R.id.barraAttesa)
        bar.isIndeterminate = false
        val wait = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.modelli_installazione)
            .setView(viewOf)
            .setCancelable(false)
            .show()
        val app = activity.applicationContext
        Thread {
            val result = try {
                unpack(app, uri) { p -> activity.runOnUiThread { bar.setProgressCompat(p, true) } }
            } catch (e: Exception) {
                DebugLog.reportError("models", "install failed", e)
                Result.Failed(e.message ?: e.javaClass.simpleName)
            }
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                wait.dismiss()
                val message = when (result) {
                    is Result.Installed -> activity.getString(R.string.modelli_installati, result.names.joinToString(", "))
                    is Result.NoModels -> activity.getString(R.string.modelli_nessuno)
                    is Result.NoSpace -> activity.getString(R.string.modelli_spazio, result.neededMb)
                    is Result.Failed -> activity.getString(R.string.modelli_errore, result.reason)
                }
                MaterialAlertDialogBuilder(activity)
                    .setTitle(if (result is Result.Installed) R.string.modelli_pronti else R.string.modelli_non_installati)
                    .setMessage(message)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                if (result is Result.Installed) done()
            }
        }.start()
    }

    private sealed class Result {
        class Installed(val names: List<String>) : Result()
        object NoModels : Result()
        class NoSpace(val neededMb: Long) : Result()
        class Failed(val reason: String) : Result()
    }

    private fun unpack(ctx: android.content.Context, uri: Uri, progress: (Int) -> Unit): Result {
        val size = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
        } ?: -1L
        // The models compress little: about the same space as the zip, plus a margin.
        val dest = ModelStore.importedDir(ctx)
        val parent = dest.parentFile ?: ctx.filesDir
        if (size > 0 && parent.usableSpace < size + size / 10 + 50L * 1024 * 1024) {
            return Result.NoSpace((size + size / 10) / (1024 * 1024) + 50)
        }
        val temp = File(parent, "modelli.nuovi")
        temp.deleteRecursively()
        temp.mkdirs()
        val written = ArrayList<String>()
        try {
            val input = ctx.contentResolver.openInputStream(uri) ?: throw IOException("unreadable")
            val counting = Counting(input)
            ZipInputStream(counting.buffered()).use { zip ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val relative = allowedPath(entry.name) ?: continue
                    val out = File(temp, relative)
                    out.parentFile?.mkdirs()
                    out.outputStream().use { o ->
                        while (true) {
                            val n = zip.read(buf)
                            if (n < 0) break
                            o.write(buf, 0, n)
                            if (size > 0) progress((counting.count * 100 / size).toInt().coerceIn(0, 99))
                        }
                    }
                    written.add(relative)
                }
            }
            if (written.none { it.endsWith(".onnx") }) return Result.NoModels
            // Into place: each imported file replaces the previous one with the same name.
            for (relative in written) {
                val target = File(dest, relative)
                target.parentFile?.mkdirs()
                target.delete()
                if (!File(temp, relative).renameTo(target)) throw IOException("move failed: $relative")
            }
            progress(100)
        } finally {
            temp.deleteRecursively()
        }
        DebugLog.writeOut("models", "installed ${written.size} files: $written")
        val names = buildList {
            if (Parakeet.available(ctx)) add("Parakeet")
            if (written.any { Denoiser.isDenoiseModel(it) }) add(ctx.getString(R.string.modello_rumore))
            if (written.any { Speakers.isSpeakerModel(it.substringAfterLast('/')) && !it.contains('/') }) add(ctx.getString(R.string.modello_voci))
            if (written.any { SileroVad.isSileroModel(it.substringAfterLast('/')) }) add("Silero")
        }
        return Result.Installed(names.ifEmpty { listOf(written.size.toString()) })
    }

    /**
     * The path inside the models folder, or null if the file isn't one Cera expects.
     * Accepted: "name.onnx" at the top level; "parakeet/…", "vad/…" (.onnx/.txt); "licenses/…" (.txt/.md).
     * A single folder wrapping everything (e.g. "cera-models-v1/…") is skipped.
     */
    private fun allowedPath(name: String): String? {
        var parts = name.replace('\\', '/').split('/').filter { it.isNotEmpty() }
        if (parts.size >= 2 && parts[0].startsWith("cera", ignoreCase = true)) parts = parts.drop(1)
        if (parts.isEmpty() || parts.size > 2) return null
        val safe = Regex("[A-Za-z0-9._-]+")
        if (parts.any { !safe.matches(it) || it == "." || it == ".." }) return null
        val file = parts.last()
        return when {
            parts.size == 1 && file.endsWith(".onnx") -> file
            parts.size == 2 && parts[0] in setOf("parakeet", "vad") && (file.endsWith(".onnx") || file.endsWith(".txt")) -> "${parts[0]}/$file"
            parts.size == 2 && parts[0] == "licenses" && (file.endsWith(".txt") || file.endsWith(".md")) -> "licenses/$file"
            else -> null
        }
    }

    /** Counts the bytes read (for the progress). */
    private class Counting(input: InputStream) : FilterInputStream(input) {
        var count = 0L
        override fun read(): Int = super.read().also { if (it >= 0) count++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count += it }
    }

    /**
     * Fills the guide (guida_modelli layout): steps to install Parakeet, or "installed" if it's there.
     */
    fun bindGuide(guide: View) {
        val installed = Parakeet.available(activity)
        guide.findViewById<View>(R.id.passiGuida).visibility = if (installed) View.GONE else View.VISIBLE
        guide.findViewById<View>(R.id.guidaInstallata).visibility = if (installed) View.VISIBLE else View.GONE
        guide.findViewById<View>(R.id.btnScaricaModelli).setOnClickListener { openDownloadPage() }
        guide.findViewById<View>(R.id.btnImportaModelli).setOnClickListener { pick() }
    }
}
