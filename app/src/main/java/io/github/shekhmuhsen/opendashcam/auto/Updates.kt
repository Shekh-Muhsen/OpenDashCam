package io.github.shekhmuhsen.opendashcam.auto

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.ConnectivityManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.IntentCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import io.github.shekhmuhsen.opendashcam.App
import io.github.shekhmuhsen.opendashcam.BuildConfig
import io.github.shekhmuhsen.opendashcam.MainActivity
import io.github.shekhmuhsen.opendashcam.R
import io.github.shekhmuhsen.opendashcam.core.isNewer
import io.github.shekhmuhsen.opendashcam.data.K
import io.github.shekhmuhsen.opendashcam.service.Phase
import io.github.shekhmuhsen.opendashcam.service.TripBus
import io.github.shekhmuhsen.opendashcam.tr
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

class Update(val version: String, val url: String, val bytes: Long, val sha256: String) {
    val megabytes get() = bytes / 1_000_000
}

/**
 * Updates from the project's GitHub releases. The file must match the checksum GitHub lists, and Android itself
 * refuses an update that is not signed with the same key as the installed app.
 */
object Updates {
    private const val TAG = "OpenDashCam"
    private const val NOTE = 8

    /** Test builds have another package name, so releases cannot update them. */
    val supported = !BuildConfig.DEBUG || !BuildConfig.UPDATE_URL.startsWith("https://api.github.com/")

    fun installed(context: Context): String = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

    fun allowed(context: Context) = context.packageManager.canRequestPackageInstalls()

    /** The newest release, or null when the installed version is already up to date. */
    suspend fun find(context: Context): Update? = withContext(Dispatchers.IO) {
        val c = open(BuildConfig.UPDATE_URL)
        try {
            if (c.responseCode == 404) return@withContext null
            if (c.responseCode != 200) throw IOException("Server answered ${c.responseCode}")
            val release = JSONObject(c.inputStream.bufferedReader().readText())
            val version = release.getString("tag_name").removePrefix("v")
            if (!isNewer(version, installed(context))) return@withContext null
            val files = release.getJSONArray("assets")
            val apk = (0 until files.length()).map(files::getJSONObject).firstOrNull { it.getString("name").endsWith(".apk") } ?: return@withContext null
            val sum = apk.optString("digest")
            if (!sum.startsWith("sha256:")) throw IOException("The release has no checksum")
            Log.i(TAG, "Update found $version")
            Update(version, apk.getString("browser_download_url"), apk.getLong("size"), sum.removePrefix("sha256:"))
        } finally { c.disconnect() }
    }

    /** Downloads straight into Android's installer, so no second copy of the APK is stored. */
    suspend fun install(context: Context, update: Update, ready: suspend () -> Unit, progress: (String) -> Unit) = withContext(Dispatchers.IO) {
        val installer = context.packageManager.packageInstaller
        // Parts of downloads that were cut off would only take up space.
        installer.mySessions.forEach { try { installer.abandonSession(it.sessionId) } catch (e: SecurityException) { Log.w(TAG, "Old update session kept", e) } }
        if (update.bytes * 2 > context.filesDir.usableSpace) throw IOException(tr("Not enough storage", "জায়গা যথেষ্ট নেই"))
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(update.bytes)
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        var committed = false
        try {
            installer.openSession(id).use { session ->
                val hash = MessageDigest.getInstance("SHA-256")
                val c = open(update.url)
                try {
                    if (c.responseCode != 200) throw IOException("Server answered ${c.responseCode}")
                    session.openWrite("app.apk", 0, update.bytes).use { out ->
                        c.inputStream.use { input ->
                            val buf = ByteArray(65_536)
                            var got = 0L
                            while (true) {
                                ensureActive()
                                val r = input.read(buf); if (r < 0) break
                                got += r
                                if (got > update.bytes) throw IOException("The download is too large")
                                out.write(buf, 0, r); hash.update(buf, 0, r)
                                progress("${got / 1_000_000} / ${update.megabytes} MB")
                            }
                            if (got != update.bytes) throw IOException("Download was cut off")
                        }
                        session.fsync(out)
                    }
                } finally { c.disconnect() }
                if (hash.digest().joinToString("") { "%02x".format(it) } != update.sha256.lowercase()) throw IOException("The checksum is wrong")
                ready()
                Log.i(TAG, "Update ${update.version} downloaded, installing")
                val answer = CompletableDeferred<String?>()
                waiting = answer
                val result = PendingIntent.getBroadcast(context, NOTE, Intent(context, UpdateResult::class.java),
                    PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                session.commit(result.intentSender)
                committed = true
                // When the update works, Android ends the app here.
                answer.await()?.let { throw IOException(it) }
            }
        } finally { if (!committed) installer.abandonSession(id) }
    }

    @Volatile var waiting: CompletableDeferred<String?>? = null

    private fun open(address: String) = (URL(address).openConnection() as HttpURLConnection).apply {
        connectTimeout = 20_000; readTimeout = 30_000
        setRequestProperty("User-Agent", App.USER_AGENT)
    }

    fun note(context: Context, title: String, text: String, tap: Intent) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("updates", tr("App updates", "অ্যাপের আপডেট"), NotificationManager.IMPORTANCE_DEFAULT))
        nm.notify(NOTE, NotificationCompat.Builder(context, "updates").setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title).setContentText(text).setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(context, NOTE, tap, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build())
    }
}

/** Android's answer to an update: done, failed, or "ask the user first". */
class UpdateResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val text = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        Log.i("OpenDashCam", "Update answer $status $text")
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val ask = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java) ?: return
                ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (TripBus.screenVisible.value) context.startActivity(ask)
                else {
                    Updates.note(context, tr("Update ready", "আপডেট প্রস্তুত"), tr("Tap to install it", "ইনস্টল করতে চাপুন"), ask)
                    Updates.waiting?.complete(null)
                }
            }
            PackageInstaller.STATUS_SUCCESS -> Updates.waiting?.complete(null)
            PackageInstaller.STATUS_FAILURE_ABORTED -> Updates.waiting?.complete(tr("Update cancelled", "আপডেট বাতিল"))
            else -> Updates.waiting?.complete(text.ifEmpty { "Error $status" })
        }
    }
}

/** Runs in the new version, just after an update. */
class Updated : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val version = Updates.installed(context)
        Log.i("OpenDashCam", "Updated to $version")
        Updates.note(context, tr("OpenDashCam was updated", "OpenDashCam আপডেট হয়েছে"), tr("Version", "সংস্করণ") + " $version", Intent(context, MainActivity::class.java))
    }
}

/** Once a day: installs a new release on Wi-Fi, or only tells about it when the user still has to allow or pay for it. */
class UpdateJob(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val context = applicationContext
        if (!Updates.supported || !parts(context).settings()[K.autoUpdate]) return Result.success()
        if (TripBus.ui.value.active) return Result.retry()
        val update = try { Updates.find(context) } catch (e: Exception) { Log.w("OpenDashCam", "Update check failed", e); return Result.success() } ?: return Result.success()
        val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
        val metered = context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered
        val told = prefs.getString("told", "") == update.version
        if (Updates.allowed(context) && !metered && !told && runAttemptCount < 3) {
            return try {
                // The update restarts the app, so it waits until nobody is looking and nothing is recorded.
                Updates.install(context, update, { while (TripBus.screenVisible.value || TripBus.ui.value.phase != Phase.IDLE) delay(2_000) }, {})
                prefs.edit().putString("told", update.version).apply()
                Result.success()
            } catch (e: IOException) { Log.w("OpenDashCam", "Update failed", e); Result.retry() }
        }
        if (!told) {
            prefs.edit().putString("told", update.version).apply()
            Updates.note(context, tr("OpenDashCam %s is available", "OpenDashCam %s পাওয়া যাচ্ছে").format(update.version), tr("Tap to update", "আপডেট করতে চাপুন"),
                Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_UPDATE, true))
        }
        return Result.success()
    }
}
