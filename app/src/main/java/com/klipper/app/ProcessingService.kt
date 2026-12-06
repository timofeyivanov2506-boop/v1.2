package com.klipper.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/** Owns the manual processing coroutine independently of the activity. */
class ProcessingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var manager: NotificationManager
    private var worker: Job? = null
    private var observer: Job? = null
    private var lock: PowerManager.WakeLock? = null
    private var destroying = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("klipper", "Нарезка клипов", NotificationManager.IMPORTANCE_LOW))
        manager.createNotificationChannel(NotificationChannel("klipper_result", "Результаты нарезки", NotificationManager.IMPORTANCE_DEFAULT))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (worker?.isActive == true) return START_NOT_STICKY
        startForeground(ACTIVE_ID, notification("Готовлю обработку…", true), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (intent?.action == ACTION_PROCESS) {
            val vm = MainViewModel.shared(application)
            lock = runCatching {
                getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "klipper:processing")
                    .apply { setReferenceCounted(false); acquire(MAX_MILLIS) }
            }.getOrNull()
            worker = vm.runFromService(scope) { text ->
                observer?.cancel()
                if (!destroying) stopForeground(STOP_FOREGROUND_REMOVE)
                runCatching { manager.notify(RESULT_ID, notification(text, false)) }
                if (!destroying) stopSelf()
            }
            if (worker == null) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            } else if (worker?.isActive == true) {
                observer = scope.launch {
                    var last = ""
                    vm.state.collect { state ->
                        if (state.phase == Phase.RUNNING) {
                            val label = state.status.replace(Regex("\\s+\\d+%"), "")
                            val text = "$label · этапов: ${state.completedStages}/${MainViewModel.TOTAL_STAGES}"
                            if (text != last) {
                                last = text
                                runCatching { manager.notify(ACTIVE_ID, notification(text, true)) }
                            }
                        }
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(text: String, active: Boolean): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, if (active) "klipper" else "klipper_result")
            .setContentTitle("Клиппер").setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSmallIcon(android.R.drawable.stat_sys_download).setContentIntent(open)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(active).setOngoing(active).setAutoCancel(!active).build()
    }

    override fun onDestroy() {
        destroying = true
        scope.cancel()
        lock?.let { if (it.isHeld) runCatching { it.release() } }
        super.onDestroy()
    }

    companion object {
        internal const val MAX_MILLIS = 2 * 60 * 60 * 1000L
        private const val ACTION_PROCESS = "com.klipper.app.PROCESS_VIDEO"
        private const val ACTIVE_ID = 1
        private const val RESULT_ID = 2
        fun start(ctx: Context, process: Boolean = false) {
            val intent = Intent(ctx, ProcessingService::class.java)
            if (process) intent.action = ACTION_PROCESS
            ContextCompat.startForegroundService(ctx, intent)
        }
        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, ProcessingService::class.java)) }
    }
}
