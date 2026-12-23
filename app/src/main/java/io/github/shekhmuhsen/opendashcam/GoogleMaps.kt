package io.github.shekhmuhsen.opendashcam

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.net.toUri

/** Opens the user's own Google Maps app. Nothing is read from it. */
object GoogleMaps {
    private const val PACKAGE = "com.google.android.apps.maps"

    fun version(context: Context): String? = try {
        val info = context.packageManager.getPackageInfo(PACKAGE, 0)
        info.versionName.takeIf { info.applicationInfo?.enabled == true }
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    fun navigate(context: Context, destination: String) {
        val uri = "google.navigation:q=${Uri.encode(destination)}".toUri()
        open(context, Intent(Intent.ACTION_VIEW, uri).setPackage(PACKAGE))
    }

    fun reopen(context: Context) {
        context.packageManager.getLaunchIntentForPackage(PACKAGE)?.let { open(context, it) }
    }

    /** Opens the picture-in-picture switch for Maps, or the app's settings page if the phone has no such page. */
    fun openPipSettings(context: Context) {
        val app = "package:$PACKAGE".toUri()
        if (!open(context, Intent("android.settings.PICTURE_IN_PICTURE_SETTINGS", app))) {
            open(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app))
        }
    }

    private fun open(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        LabState.log("Cannot open ${intent.action}", e)
        false
    } catch (e: SecurityException) {
        LabState.log("Not allowed to open ${intent.action}", e)
        false
    }
}
