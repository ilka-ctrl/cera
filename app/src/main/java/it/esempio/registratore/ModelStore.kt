package it.esempio.registratore

import android.content.Context
import android.content.res.AssetManager
import java.io.File

/**
 * Where the models are. They can be:
 *  - inside the APK (assets), as in the personal version;
 *  - imported from the model pack (Settings › Models › Import), in the app's private storage,
 *    with the same layout: parakeet/…, gtcrn_simple.onnx, the speakers model, vad/….
 * The APK's ones come first. sherpa-onnx reads the first kind through the AssetManager
 * and the second from a normal path (assetManager = null).
 */
object ModelStore {

    /** A model file: [assets] set = path inside the APK; null = absolute path of an imported file. */
    class Source(val assets: AssetManager?, val path: String) {
        val fileName: String get() = path.substringAfterLast('/')
    }

    fun importedDir(ctx: Context) = File(ctx.filesDir, "modelli")

    private fun apkList(ctx: Context, folder: String): List<String> = try {
        ctx.assets.list(folder)?.toList().orEmpty()
    } catch (_: Exception) {
        emptyList()
    }

    private fun importedList(ctx: Context, folder: String): List<String> {
        val dir = if (folder.isEmpty()) importedDir(ctx) else File(importedDir(ctx), folder)
        return dir.listFiles()?.filter { it.isFile }?.map { it.name }?.sorted().orEmpty()
    }

    /** The first file in [folder] ("" = top level) that matches: first in the APK, then among the imported ones. */
    fun find(ctx: Context, folder: String, matches: (String) -> Boolean): Source? {
        apkList(ctx, folder).firstOrNull(matches)?.let { return Source(ctx.assets, if (folder.isEmpty()) it else "$folder/$it") }
        importedList(ctx, folder).firstOrNull(matches)?.let {
            val dir = if (folder.isEmpty()) importedDir(ctx) else File(importedDir(ctx), folder)
            return Source(null, File(dir, it).absolutePath)
        }
        return null
    }

    /**
     * All the files of a model made of several files (Parakeet), from the same place:
     * the APK if it has a complete set, otherwise the imported ones.
     * @return the source of each wanted file, in the same order, or null if one is missing
     */
    fun findSet(ctx: Context, folder: String, wanted: List<(String) -> Boolean>): List<Source>? {
        fun from(names: List<String>, make: (String) -> Source): List<Source>? =
            wanted.map { w -> names.firstOrNull(w)?.let(make) ?: return null }
        from(apkList(ctx, folder)) { Source(ctx.assets, "$folder/$it") }?.let { return it }
        val dir = File(importedDir(ctx), folder)
        return from(importedList(ctx, folder)) { Source(null, File(dir, it).absolutePath) }
    }

    /** The .onnx files at the top level (APK and imported), for the settings and the log. */
    fun topLevelModels(ctx: Context): List<String> =
        (apkList(ctx, "") + importedList(ctx, "")).filter { it.endsWith(".onnx") }.distinct()

    /** How much space the imported models take (0 = none). */
    fun importedBytes(ctx: Context): Long = importedDir(ctx).walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /** Deletes the imported models (the APK's ones stay). */
    fun deleteImported(ctx: Context) {
        importedDir(ctx).deleteRecursively()
    }
}
