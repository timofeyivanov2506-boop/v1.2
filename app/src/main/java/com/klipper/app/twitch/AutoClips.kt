package com.klipper.app.twitch

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.work.*
import com.klipper.app.MainActivity
import com.klipper.app.MainViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

internal object AutoClips {
    const val POLL = "klipper-channel-poll"
    const val QUEUE = "klipper-channel-queue"
    const val CHANNEL = "klipper-auto"
    val valid = Regex("[a-zA-Z0-9_]{1,25}")
    val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
    fun prefs(ctx: Context) = ctx.getSharedPreferences("klipper_auto", Context.MODE_PRIVATE)
    fun configure(ctx: Context, channel: String) {
        val p = prefs(ctx)
        val old = p.getString("channel", "")
        if (old == channel) return
        p.edit().remove("known_${p.getString("generation", "")}").putString("channel", channel)
            .putLong("since", System.currentTimeMillis()).putString("generation", java.util.UUID.randomUUID().toString()).apply()
        val wm = WorkManager.getInstance(ctx)
        wm.cancelUniqueWork(POLL)
        wm.cancelUniqueWork(QUEUE)
        if (channel.isNotEmpty()) {
            val request = PeriodicWorkRequestBuilder<ChannelPollWorker>(15, TimeUnit.MINUTES)
                .setConstraints(network).build()
            wm.enqueueUniquePeriodicWork(POLL, ExistingPeriodicWorkPolicy.REPLACE, request)
        }
    }
    fun notification(ctx: Context, text: String, active: Boolean = false): android.app.Notification {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Автонарезка Клиппера", NotificationManager.IMPORTANCE_DEFAULT))
        val intent = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(ctx, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Клиппер").setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(intent).setOngoing(active).setAutoCancel(!active).build()
    }
}

class ChannelPollWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val prefs = AutoClips.prefs(applicationContext)
        val channel = prefs.getString("channel", "").orEmpty()
        val generation = prefs.getString("generation", "").orEmpty()
        if (!AutoClips.valid.matches(channel) || generation.isEmpty()) return@withContext Result.success()
        val archives = TwitchSignals.completedArchives(channel, prefs.getLong("since", System.currentTimeMillis())) ?: return@withContext Result.retry()
        if (archives.isEmpty()) return@withContext Result.success()
        if (prefs.getString("generation", "") != generation) return@withContext Result.success()
        val knownKey = "known_$generation"
        val known = prefs.getStringSet(knownKey, emptySet()).orEmpty().toMutableSet()
        val wm = WorkManager.getInstance(applicationContext)
        for (id in archives.asReversed().filterNot(known::contains)) {
            if (prefs.getString("generation", "") != generation) break
            val work = OneTimeWorkRequestBuilder<ArchiveWorker>().setConstraints(AutoClips.network)
                .setInputData(workDataOf("vod" to id, "generation" to generation, "channel" to channel)).build()
            wm.enqueueUniqueWork(AutoClips.QUEUE, ExistingWorkPolicy.APPEND_OR_REPLACE, work).result.get()
            known += id
            prefs.edit().putStringSet(knownKey, known.toSet()).apply()
        }
        Result.success()
    }
}

class ArchiveWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getString("vod")?.takeIf { it.matches(Regex("[0-9]{1,20}")) } ?: return Result.success()
        val generation = inputData.getString("generation") ?: return Result.success()
        val p = AutoClips.prefs(applicationContext)
        if (p.getString("generation", "") != generation || p.getBoolean("done_$id", false)) return Result.success()
        val channel = inputData.getString("channel").orEmpty()
        val manual = applicationContext.getSharedPreferences("klipper", Context.MODE_PRIVATE)
        if (!VodInFlight.acquire(id)) return Result.retry()
        try {
            if (manual.getBoolean("processed_vod_$id", false)) return Result.success()
            setForeground(ForegroundInfo(3001, AutoClips.notification(applicationContext, "Обрабатываю запись $channel…", true),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC))
            val vm = MainViewModel(applicationContext as Application)
            val count = vm.processArchive(id)
            p.edit().putBoolean("done_$id", true).apply()
            notify(id, "Запись $channel обработана: $count. Архив находится в Загрузки/Клиппер.")
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (e is java.io.IOException && runAttemptCount < 2) return Result.retry()
            notify(id, "Не удалось обработать запись $channel: ${e.message ?: e.javaClass.simpleName}")
        }
        finally { VodInFlight.release(id) }
        // Ошибка записи не блокирует остальные элементы очереди.
        return Result.success()
    }
    private fun notify(id: String, text: String) {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        runCatching { nm.notify(id.hashCode(), AutoClips.notification(applicationContext, text)) }
    }
}
