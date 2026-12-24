package io.github.shekhmuhsen.opendashcam.auto

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.content.IntentCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import io.github.shekhmuhsen.opendashcam.MainActivity
import io.github.shekhmuhsen.opendashcam.R
import io.github.shekhmuhsen.opendashcam.data.ClipStore
import io.github.shekhmuhsen.opendashcam.data.K
import io.github.shekhmuhsen.opendashcam.data.Settings
import io.github.shekhmuhsen.opendashcam.data.TripDao
import io.github.shekhmuhsen.opendashcam.service.TripBus
import io.github.shekhmuhsen.opendashcam.tr
import io.github.shekhmuhsen.opendashcam.vlog.Exporter
import java.util.concurrent.TimeUnit

@EntryPoint
@InstallIn(SingletonComponent::class)
interface Parts {
    fun settings(): Settings
    fun dao(): TripDao
    fun clips(): ClipStore
    fun exporter(): Exporter
}

fun parts(context: Context): Parts = EntryPointAccessors.fromApplication(context.applicationContext, Parts::class.java)

object StartNotice {
    const val EXTRA_START = "start"

    /** Android does not let an app open the camera from the background, so one tap is needed. */
    fun show(context: Context) {
        if (TripBus.ui.value.active) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("start", tr("Ready to record", "রেকর্ডের জন্য প্রস্তুত"), NotificationManager.IMPORTANCE_HIGH))
        val tap = PendingIntent.getActivity(context, 7, Intent(context, MainActivity::class.java).putExtra(EXTRA_START, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(7, NotificationCompat.Builder(context, "start").setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(tr("Tap to start recording", "রেকর্ড শুরু করতে চাপুন"))
            .setContentText(tr("Your car or charger is connected", "গাড়ি বা চার্জার সংযুক্ত হয়েছে"))
            .setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true).setContentIntent(tap).build())
    }
}

class BluetoothStart : BroadcastReceiver() {
    @SuppressLint("MissingPermission")
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED) return
        val device = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
        val chosen = parts(context).settings()[K.autoStartDevice]
        if (chosen.isNotEmpty() && chosen == device.address) StartNotice.show(context)
    }
}

object Jobs {
    fun schedule(context: Context) {
        val work = WorkManager.getInstance(context)
        if (Updates.supported) work.enqueueUniquePeriodicWork("updates", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<UpdateJob>(1, TimeUnit.DAYS).setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
        val charging = Constraints.Builder().setRequiresCharging(true).build()
        work.enqueueUniquePeriodicWork("charging", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<ChargingJob>(15, TimeUnit.MINUTES).setConstraints(charging).build())
        work.enqueueUniquePeriodicWork("shrink", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<ShrinkJob>(12, TimeUnit.HOURS).setConstraints(charging).build())
    }
}

/** Runs soon after the charger is connected; Android may delay it by some minutes. */
class ChargingJob(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("charging", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        // One reminder for each charging session, not every 15 minutes.
        val fresh = now - prefs.getLong("seen", 0) > 40 * 60_000
        prefs.edit().putLong("seen", now).apply()
        if (fresh && parts(applicationContext).settings()[K.autoStartCharging]) StartNotice.show(applicationContext)
        return Result.success()
    }
}

/** Re-encodes clips older than a week. The original is deleted only after the new file has been checked. */
class ShrinkJob(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val p = parts(applicationContext)
        if (!p.settings()[K.shrinkOld] || TripBus.ui.value.active) return Result.success()
        for (clip in p.dao().toShrink(System.currentTimeMillis() - 7 * 86_400_000L)) {
            if (TripBus.ui.value.active || isStopped) break
            p.exporter().shrink(clip)
        }
        return Result.success()
    }
}
