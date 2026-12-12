package com.music.bitchord.data.update

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.music.bitchord.MainActivity
import com.music.bitchord.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Downloads the update while the user does something else.
 *
 * A foreground service, not a coroutine in the screen: the transfer has to
 * outlive the update screen, the activity and a trip to another app, and the
 * progress has to be visible in the shade while it does. It stops itself the
 * moment the file is verified or the user stops it, and what it leaves on disk
 * is what makes a later launch able to say "ready to install".
 */
class UpdateDownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    @Volatile
    private var running = true

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                running = false
                job?.cancel()
                UpdateCenter.onStopped()
                postStopped()
                return START_NOT_STICKY
            }

            ACTION_START -> {
                val url = intent.getStringExtra(EXTRA_URL)
                val version = intent.getStringExtra(EXTRA_VERSION)
                if (url.isNullOrBlank() || version.isNullOrBlank()) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (job?.isActive == true) return START_NOT_STICKY
                running = true
                createChannel()
                promote(buildProgress(0L, 0L))
                job = scope.launch { transfer(url, version) }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        job?.cancel()
        super.onDestroy()
    }

    private suspend fun transfer(url: String, version: String) {
        val release = UpdateCenter.current
        if (release == null) {
            UpdateCenter.onFailed("release")
            stopSelf()
            return
        }
        try {
            val file = UpdateDownload.fetch(
                context = this,
                url = url,
                version = version,
                onProgress = { bytes, total ->
                    UpdateCenter.onProgress(bytes, total)
                    if (total > 0) UpdateCenter.rememberTotal(this, total)
                    postForeground(buildProgress(bytes, total))
                },
                shouldContinue = { running },
            )
            UpdateCenter.onVerifying()
            postForeground(buildVerifying())
            when (val check = UpdateVerifier.verify(this, file, release)) {
                is UpdateVerifier.Result.Bad -> {
                    runCatching { file.delete() }
                    UpdateCenter.onFailed(check.reason)
                    postStopped()
                }

                UpdateVerifier.Result.Ok -> {
                    UpdateCenter.onVerified(this, file)
                    postReady()
                }
            }
        } catch (stop: CancellationException) {
            UpdateCenter.onStopped()
            postStopped()
        } catch (error: Exception) {
            UpdateCenter.onFailed("network")
            postStopped()
        } finally {
            job = null
        }
    }

    // ---- Notification -------------------------------------------------------

    private fun promote(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_PROGRESS, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_PROGRESS, notification)
        }
    }

    private fun postForeground(notification: Notification) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        runCatching { manager.notify(NOTIFICATION_PROGRESS, notification) }
    }

    /** Takes the progress bar down; the transfer is over either way. */
    private fun postStopped() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        }
        stopSelf()
    }

    /** The finished file gets a notification that outlives the service. */
    private fun postReady() {
        val manager = getSystemService(NotificationManager::class.java)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        }
        if (manager != null) {
            runCatching { manager.notify(NOTIFICATION_READY, buildReady()) }
        }
        stopSelf()
    }

    private fun buildProgress(bytes: Long, total: Long): Notification {
        val version = UpdateCenter.current?.version.orEmpty()
        val percent = if (total > 0) ((bytes * 100) / total).toInt().coerceIn(0, 100) else 0
        val text = when {
            total <= 0 -> getString(R.string.update_background_note)
            else -> "$percent% · ${megabytes(bytes)} / ${megabytes(total)}"
        }
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, UpdateDownloadService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_logo)
            .setContentTitle(getString(R.string.update_downloading, version))
            .setContentText(text)
            .setProgress(100, percent, total <= 0)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .addAction(0, getString(R.string.update_cancel_download), stop)
            .setContentIntent(openApp())
            .build()
    }

    private fun buildVerifying(): Notification = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_notification_logo)
        .setContentTitle(getString(R.string.update_verifying))
        .setOngoing(true)
        .setSilent(true)
        .setOnlyAlertOnce(true)
        .setProgress(0, 0, true)
        .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        .build()

    private fun buildReady(): Notification {
        val version = UpdateCenter.current?.version.orEmpty()
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_logo)
            .setContentTitle(getString(R.string.update_ready_title))
            .setContentText(getString(R.string.install_now) + " · " + version)
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.update_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.update_channel_description)
                setShowBadge(false)
            },
        )
    }

    private fun megabytes(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 10) "${mb.toInt()} MB" else String.format("%.1f MB", mb)
    }

    companion object {
        private const val CHANNEL_ID = "app_update"
        private const val NOTIFICATION_PROGRESS = 4201
        private const val NOTIFICATION_READY = 4202
        private const val ACTION_START = "com.music.bitchord.update.START"
        private const val ACTION_CANCEL = "com.music.bitchord.update.CANCEL"
        private const val EXTRA_URL = "url"
        private const val EXTRA_VERSION = "version"

        fun start(context: Context, release: UpdateRelease) {
            val intent = Intent(context, UpdateDownloadService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_URL, release.downloadUrl)
                .putExtra(EXTRA_VERSION, release.version)
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun cancel(context: Context) {
            val intent = Intent(context, UpdateDownloadService::class.java).setAction(ACTION_CANCEL)
            runCatching { context.startService(intent) }
        }
    }
}
