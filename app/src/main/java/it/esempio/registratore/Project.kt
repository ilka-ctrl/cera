package it.esempio.registratore

import android.app.Activity
import android.content.Intent
import android.net.Uri

/** The project's GitHub page: the row at the bottom of Settings and the last setup step. */
object Project {

    /** Opens the repository in the browser (Cera itself has no internet permission: the browser does it). */
    fun openRepo(activity: Activity) {
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(activity.getString(R.string.url_repo))))
        } catch (e: Exception) {
            DebugLog.reportError("project", "no browser", e)
        }
    }
}
