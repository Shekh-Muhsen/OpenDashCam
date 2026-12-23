package io.github.shekhmuhsen.opendashcam.floating

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.Settings
import android.util.Log
import androidx.core.net.toUri

/** Opens the user's own Google Maps app. Nothing is read from it. */
object GoogleMaps {
    const val PACKAGE = "com.google.android.apps.maps"

    fun installed(context: Context) = try {
        context.packageManager.getApplicationInfo(PACKAGE, 0).enabled
    } catch (_: PackageManager.NameNotFoundException) { false }

    fun open(context: Context, destination: String) {
        val intent = if (destination.isBlank()) context.packageManager.getLaunchIntentForPackage(PACKAGE)
        else Intent(Intent.ACTION_VIEW, "google.navigation:q=${Uri.encode(destination)}".toUri()).setPackage(PACKAGE)
        intent?.let { start(context, it) }
    }

    /** Opens the picture-in-picture switch for Maps, or its settings page if the phone has no such switch. */
    fun pipSettings(context: Context) {
        val app = "package:$PACKAGE".toUri()
        if (!start(context, Intent("android.settings.PICTURE_IN_PICTURE_SETTINGS", app))) start(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app))
    }

    private fun start(context: Context, intent: Intent) = try { context.startActivity(intent); true } catch (e: ActivityNotFoundException) {
        Log.w("OpenDashCam", "Cannot open ${intent.action}", e); false
    } catch (e: SecurityException) { Log.w("OpenDashCam", "Not allowed: ${intent.action}", e); false }
}

/** Knows only the package name of the app in front, for privacy mode. */
class FrontApp(private val context: Context) {
    private val stats = context.getSystemService(UsageStatsManager::class.java)
    private var last: String? = null
    private var since = System.currentTimeMillis() - 10_000
    private val home = context.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)?.activityInfo?.packageName

    /** True when an app other than ours, Maps or the home screen is open. */
    fun isPrivate(): Boolean {
        if (!allowed(context)) return false
        val now = System.currentTimeMillis()
        val events = stats.queryEvents(since, now) ?: return false
        since = now - 1_500
        val e = UsageEvents.Event()
        while (events.getNextEvent(e)) if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED) last = e.packageName
        val p = last ?: return false
        return p != context.packageName && p != GoogleMaps.PACKAGE && p != home && p != "com.android.systemui"
    }

    companion object {
        fun allowed(context: Context) = context.getSystemService(AppOpsManager::class.java)
            .unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED
    }
}
