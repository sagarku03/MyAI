package com.jarvisai.assistant.data.updater

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.BuildConfig
import com.example.R
import com.jarvisai.assistant.i18n.L
import com.jarvisai.assistant.ui.updater.AppUpdateManager
import java.util.concurrent.TimeUnit

private const val WORK_NAME = "app_update_check"
private const val CHANNEL_ID = "app_updates"
private const val NOTIFICATION_ID = 7301
private const val PREFS = "app_update_prefs"
private const val KEY_LAST_NOTIFIED = "last_notified_tag"
private const val KEY_BETA_ON_AT = "beta_updates_on_at"
private const val KEY_BETA_OFF_NOTICE = "beta_updates_off_notice"
private const val KEY_BETA_UPDATES_OLD = "beta_updates"
private const val KEY_BACKGROUND_ON = "background_check"
private const val KEY_BACKGROUND_EVERY = "background_check_every"
private const val KEY_BACKGROUND_UNIT = "background_check_unit"

/**
 * Tracks opt-in beta channel preference until the next stable release supersedes it.
 */
object BetaUpdates {
    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean =
        BuildConfig.IS_BETA || prefs(context).getInt(KEY_BETA_ON_AT, -1) == BuildConfig.VERSION_CODE

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().apply {
            if (enabled) putInt(KEY_BETA_ON_AT, BuildConfig.VERSION_CODE) else remove(KEY_BETA_ON_AT)
        }.apply()
    }

    fun turnedOffByStable(context: Context): Boolean {
        if (BuildConfig.IS_BETA) return false
        val prefs = prefs(context)
        return prefs.contains(KEY_BETA_ON_AT) && prefs.getInt(KEY_BETA_ON_AT, -1) != BuildConfig.VERSION_CODE
    }

    fun offNoticeDue(context: Context): Boolean {
        val prefs = prefs(context)
        prefs.edit().apply {
            if (prefs.contains(KEY_BETA_UPDATES_OLD)) {
                if (prefs.getBoolean(KEY_BETA_UPDATES_OLD, false) && !prefs.contains(KEY_BETA_ON_AT)) {
                    putInt(KEY_BETA_ON_AT, 0)
                }
                remove(KEY_BETA_UPDATES_OLD)
            }
            if (BuildConfig.IS_BETA) putInt(KEY_BETA_ON_AT, BuildConfig.VERSION_CODE)
        }.apply()
        return turnedOffByStable(context) && prefs.getInt(KEY_BETA_OFF_NOTICE, -1) != BuildConfig.VERSION_CODE
    }

    fun offNoticeShown(context: Context) {
        prefs(context).edit().putInt(KEY_BETA_OFF_NOTICE, BuildConfig.VERSION_CODE).apply()
    }
}

/**
 * Background GitHub release check cadence (Settings → Updates).
 */
object BackgroundUpdateCheck {
    enum class IntervalUnit(private val labelText: () -> String, val hours: Long) {
        HOURS({ L.updater.updateCheckWorker.hours }, 1),
        DAYS({ L.updater.updateCheckWorker.days }, 24),
        WEEKS({ L.updater.updateCheckWorker.weeks }, 168);

        val label: String get() = labelText()
    }

    data class Interval(
        val enabled: Boolean = true,
        val every: Int = 12,
        val unit: IntervalUnit = IntervalUnit.HOURS
    ) {
        val hours: Long get() = every.toLong() * unit.hours
    }

    const val MAX_EVERY = 999

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun get(context: Context): Interval {
        val p = prefs(context)
        val unit = IntervalUnit.entries.firstOrNull { it.name == p.getString(KEY_BACKGROUND_UNIT, null) } ?: IntervalUnit.HOURS
        return Interval(p.getBoolean(KEY_BACKGROUND_ON, true), p.getInt(KEY_BACKGROUND_EVERY, 12).coerceIn(1, MAX_EVERY), unit)
    }

    fun set(context: Context, interval: Interval) {
        prefs(context).edit()
            .putBoolean(KEY_BACKGROUND_ON, interval.enabled)
            .putInt(KEY_BACKGROUND_EVERY, interval.every.coerceIn(1, MAX_EVERY))
            .putString(KEY_BACKGROUND_UNIT, interval.unit.name)
            .apply()
        UpdateCheckWorker.schedule(context)
    }
}

/**
 * Periodic WorkManager task checking GitHub Releases for newer Agentra builds.
 */
class UpdateCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (!BackgroundUpdateCheck.get(applicationContext).enabled) return Result.success()
        val info = runCatching { AppUpdateManager().checkForUpdates().getOrNull() }.getOrNull() ?: return Result.success()
        if (!info.isNewer) return Result.success()

        val prefs = applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_LAST_NOTIFIED, null) == info.newVersion) return Result.success()

        if (showNotification(info.newVersion, info.changelogItems, info.releaseNotes)) {
            prefs.edit().putString(KEY_LAST_NOTIFIED, info.newVersion).apply()
        }
        return Result.success()
    }

    private fun showNotification(version: String, items: List<String>, notes: String): Boolean {
        val context = applicationContext
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "App Updates", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Notifies when a new Agentra version is released"
            }
            context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }

        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pendingIntent = launchIntent?.let {
            PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }

        val summary = items.firstOrNull() ?: notes.lineSequence().firstOrNull()?.take(120) ?: "Tap to update Agentra"
        val bodyText = if (items.isNotEmpty()) items.joinToString("\n") { "• $it" } else notes
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Agentra update available: $version")
            .setContentText(summary)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bodyText))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()

        return try {
            manager.notify(NOTIFICATION_ID, notification)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    companion object {
        fun schedule(context: Context) {
            val wm = runCatching { WorkManager.getInstance(context.applicationContext) }.getOrNull() ?: return
            val interval = BackgroundUpdateCheck.get(context)
            if (!interval.enabled || BuildConfig.DEBUG) {
                runCatching { wm.cancelUniqueWork(WORK_NAME) }
                return
            }
            val req = PeriodicWorkRequestBuilder<UpdateCheckWorker>(interval.hours, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            runCatching {
                wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
            }
        }
    }
}
