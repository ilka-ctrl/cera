package it.esempio.registratore

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import android.widget.Toast
import java.io.File
import java.io.FileNotFoundException

/**
 * Shows the app folder in Android's Files app ("Cera" appears in the side bar).
 * Without this it can't be reached: the app's data folder (Android/data/…) is not visible
 * to other apps. It is read-only: files can be opened, copied and shared, but not
 * changed from outside (recording, transcript and notes must stay together).
 */
class FolderDocumentsProvider : DocumentsProvider() {

    companion object {
        private const val ROOT_ID = "cera"
        /** The root folder id. It can't be empty: an empty id makes the URI invalid. */
        private const val ROOT_DOC_ID = "cera:"

        private val ROOT_COLUMNS = arrayOf(
            Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_SUMMARY,
            Root.COLUMN_FLAGS, Root.COLUMN_ICON, Root.COLUMN_MIME_TYPES, Root.COLUMN_AVAILABLE_BYTES,
        )
        private val DOCUMENT_COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS, Document.COLUMN_SIZE,
        )

        fun authorityOf(packet: String) = "$packet.documenti"

        /** Opens the app folder in the Files app. */
        fun openScreen(a: Activity) {
            val auth = authorityOf(a.packageName)
            val attempts = listOf(
                Intent(Intent.ACTION_VIEW).setDataAndType(DocumentsContract.buildRootUri(auth, ROOT_ID), Root.MIME_TYPE_ITEM),
                Intent(Intent.ACTION_VIEW).setDataAndType(DocumentsContract.buildDocumentUri(auth, ROOT_DOC_ID), Document.MIME_TYPE_DIR),
            )
            for (i in attempts) {
                try {
                    a.startActivity(i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION))
                    return
                } catch (_: ActivityNotFoundException) {
                } catch (_: SecurityException) {
                }
            }
            Toast.makeText(a, R.string.cartella_non_apribile, Toast.LENGTH_LONG).show()
        }
    }

    private val rootDir: File get() = Library.rootDir(context!!).canonicalFile

    override fun onCreate(): Boolean = true

    /** A file's id is "cera:" + its path relative to the app folder ("cera:" = the folder itself). */
    private fun file(id: String): File {
        if (!id.startsWith(ROOT_DOC_ID)) throw FileNotFoundException(id)
        val relative = id.removePrefix(ROOT_DOC_ID)
        val f = if (relative.isEmpty()) rootDir else File(rootDir, relative).canonicalFile
        // No "../": stay inside the app folder.
        if (f != rootDir && !f.path.startsWith(rootDir.path + File.separator)) throw FileNotFoundException(id)
        return f
    }

    private fun id(f: File): String =
        ROOT_DOC_ID + if (f.canonicalFile == rootDir) "" else f.canonicalFile.path.removePrefix(rootDir.path + File.separator)

    private fun mime(f: File): String =
        if (f.isDirectory) Document.MIME_TYPE_DIR
        else MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: when (f.extension.lowercase()) {
            "opus" -> "audio/ogg"
            "tsv" -> "text/tab-separated-values"
            else -> "application/octet-stream"
        }

    private fun addItem(c: MatrixCursor, f: File) {
        c.newRow().apply {
            add(Document.COLUMN_DOCUMENT_ID, id(f))
            add(Document.COLUMN_DISPLAY_NAME, if (f == rootDir) context!!.getString(R.string.app_name) else f.name)
            add(Document.COLUMN_MIME_TYPE, mime(f))
            add(Document.COLUMN_LAST_MODIFIED, f.lastModified())
            add(Document.COLUMN_FLAGS, 0)   // read-only
            add(Document.COLUMN_SIZE, if (f.isFile) f.length() else null)
        }
    }

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val c = MatrixCursor(projection ?: ROOT_COLUMNS)
        c.newRow().apply {
            add(Root.COLUMN_ROOT_ID, ROOT_ID)
            add(Root.COLUMN_DOCUMENT_ID, ROOT_DOC_ID)
            add(Root.COLUMN_TITLE, context!!.getString(R.string.app_name))
            add(Root.COLUMN_SUMMARY, context!!.getString(R.string.cartella_sommario))
            add(Root.COLUMN_FLAGS, Root.FLAG_LOCAL_ONLY or Root.FLAG_SUPPORTS_IS_CHILD)
            add(Root.COLUMN_ICON, R.mipmap.ic_launcher)
            add(Root.COLUMN_MIME_TYPES, "*/*")
            add(Root.COLUMN_AVAILABLE_BYTES, rootDir.freeSpace)
        }
        return c
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val c = MatrixCursor(projection ?: DOCUMENT_COLUMNS)
        addItem(c, file(documentId))
        return c
    }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor {
        val c = MatrixCursor(projection ?: DOCUMENT_COLUMNS)
        // Working files and the trash are hidden (they start with a dot).
        file(parentDocumentId).listFiles()?.filter { !it.name.startsWith(".") }?.forEach { addItem(c, it) }
        return c
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("sola lettura")
        return ParcelFileDescriptor.open(file(documentId), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean = try {
        val p = file(parentDocumentId)
        val f = file(documentId)
        f.path.startsWith(p.path + File.separator)
    } catch (_: FileNotFoundException) {
        false
    }
}
