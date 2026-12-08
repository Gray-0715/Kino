package com.vela.player.data.torrent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.vela.player.MainActivity
import com.vela.player.R
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Android 14/15 compliant `dataSync` foreground service keeping active torrent downloads alive
 * with a live progress notification and Pause/Resume quick actions.
 */
@AndroidEntryPoint
class TorrentForegroundService : Service() {

    @Inject
    lateinit var engine: AndroidTorrentEngine

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var monitorJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private fun acquireLocks() {
        runCatching {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Kino:TorrentDownload")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire(4L * 60L * 60L * 1000L) // 4h safety cap
            }
        }
        runCatching {
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm?.createWifiLock(mode, "Kino:TorrentWifi")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wifiLock?.isHeld == false) {
                wifiLock?.acquire()
            }
        }
    }

    private fun releaseLocks() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE_ALL -> engine.pauseAll()
            ACTION_RESUME_ALL -> engine.resumeAll()
        }

        engine.ensureStartedAsync()
        val initial = buildNotification(engine.torrents.value, engine.stats.value)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, initial, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, initial)
        }

        startMonitorLoop()
        return START_STICKY
    }

    private fun startMonitorLoop() {
        if (monitorJob?.isActive == true) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        monitorJob = scope.launch {
            var idleTicks = 0
            while (isActive) {
                val list = engine.torrents.value
                val st = engine.stats.value
                val hasWorking = list.any {
                    it.state == TorrentState.DOWNLOADING ||
                        it.state == TorrentState.FETCHING_METADATA ||
                        it.state == TorrentState.CHECKING ||
                        it.state == TorrentState.QUEUED ||
                        it.state == TorrentState.SEEDING
                } || (st.waitingForWifi && list.any {
                    it.state != TorrentState.PAUSED &&
                        it.state != TorrentState.COMPLETED &&
                        it.state != TorrentState.ERROR
                })
                if (hasWorking && !st.waitingForWifi) {
                    acquireLocks()
                } else {
                    releaseLocks()
                }
                nm.notify(NOTIFICATION_ID, buildNotification(list, st))
                if (!hasWorking) {
                    idleTicks++
                    if (idleTicks >= 10) {
                        releaseLocks()
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                        break
                    }
                } else {
                    idleTicks = 0
                }
                delay(1500L)
            }
        }
    }

    private fun buildNotification(items: List<TorrentItemUi>, stats: TorrentSessionStats): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            action = ACTION_OPEN_DOWNLOADS
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPi = PendingIntent.getActivity(
            this,
            100,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pausePi = PendingIntent.getService(
            this,
            101,
            Intent(this, TorrentForegroundService::class.java).apply { action = ACTION_PAUSE_ALL },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val resumePi = PendingIntent.getService(
            this,
            102,
            Intent(this, TorrentForegroundService::class.java).apply { action = ACTION_RESUME_ALL },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val active = items.filter { it.state == TorrentState.DOWNLOADING || it.state == TorrentState.FETCHING_METADATA || it.state == TorrentState.CHECKING }
        val title = when {
            stats.waitingForWifi -> "Kino Downloads · Waiting for Wi-Fi"
            active.size == 1 -> active.first().name
            active.isNotEmpty() -> "Downloading ${active.size} torrents"
            items.any { it.state == TorrentState.SEEDING } -> "Kino · Seeding"
            else -> "Kino Downloads"
        }
        val text = "↓ ${TorrentFormatters.formatSpeed(stats.totalDownloadRateBps)} · ↑ ${TorrentFormatters.formatSpeed(stats.totalUploadRateBps)}"
        val avgProgress = if (active.isNotEmpty()) (active.map { it.progress }.average() * 100.0).toInt().coerceIn(0, 100) else 0

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_kino)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, avgProgress, active.isEmpty())
            .addAction(0, "Pause all", pausePi)
            .addAction(0, "Resume all", resumePi)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Kino Torrent Downloads",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Active BitTorrent download progress and controls"
            }
            nm.createNotificationChannel(ch)
        }
    }

    override fun onDestroy() {
        monitorJob?.cancel()
        releaseLocks()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "kino_torrent_downloads"
        const val NOTIFICATION_ID = 4207
        const val ACTION_PAUSE_ALL = "com.vela.player.action.TORRENT_PAUSE_ALL"
        const val ACTION_RESUME_ALL = "com.vela.player.action.TORRENT_RESUME_ALL"
        const val ACTION_OPEN_DOWNLOADS = "com.vela.player.action.OPEN_DOWNLOADS"

        fun startOrUpdate(context: Context) {
            runCatching {
                val intent = Intent(context, TorrentForegroundService::class.java)
                ContextCompat.startForegroundService(context, intent)
            }
        }
    }
}
