package ru.vacancyfinder.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** Периодическая фоновая проверка: тот же поиск, уведомление о новых вакансиях. */
class CheckWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        val store = Store(applicationContext)
        val log = Logs.ifEnabled(applicationContext)
        if (!store.backgroundEnabled || !store.config.isConfigured) return Result.success()
        if (!Store.running.compareAndSet(false, true)) { log?.log("Фоновая проверка: пропуск, уже идёт другой поиск"); return Result.success() }
        log?.log("Фоновая проверка: старт (интервал ${store.backgroundHours} ч)")
        try {
            val seen = store.seen()
            val outcome = MultiSearch(store.config, log = log).run(seen, onlyNew = false, cancelled = { isStopped })
            if (isStopped) { log?.log("Фоновая проверка: остановлена системой"); return Result.success() }
            log?.log("Фоновая проверка: найдено ${outcome.items.size}, новых ${outcome.items.count { it.isNew }}" + (outcome.warning?.let { ", предупреждение: $it" } ?: ""))
            // Неудачная фоновая проверка (блок/CAPTCHA) не затирает прошлую подборку.
            if (outcome.items.isEmpty() && outcome.warning != null) return Result.success()
            store.saveResults(outcome)
            store.recordTgSearch(outcome)
            store.addSeen(outcome.items.map { it.id })
            val fresh = outcome.items.filter { it.isNew }
            if (fresh.isNotEmpty()) Notifier.notifyNew(applicationContext, fresh)
        } catch (e: Exception) {
            log?.error("фоновая проверка", e)
        } finally {
            Store.running.set(false)
        }
        return Result.success()
    }
}

object Notifier {
    private const val CHANNEL = "new_vacancies"

    fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Новые вакансии", NotificationManager.IMPORTANCE_DEFAULT))
        }
    }

    fun notifyNew(ctx: Context, fresh: List<FoundVacancy>) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        ensureChannel(ctx)
        val intent = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pi = PendingIntent.getActivity(ctx, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val text = fresh.take(5).joinToString("\n") { "• ${it.title} — ${it.employer}" }
        @Suppress("DEPRECATION")
        val b = if (Build.VERSION.SDK_INT >= 26) android.app.Notification.Builder(ctx, CHANNEL) else android.app.Notification.Builder(ctx)
        val n = b.setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("Новых вакансий: ${fresh.size}")
            .setContentText(fresh.first().title)
            .setStyle(android.app.Notification.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(1, n)
    }
}

object BackgroundScheduler {
    private const val NAME = "vacancy_finder_periodic_check"

    fun apply(ctx: Context) {
        val store = Store(ctx)
        val wm = WorkManager.getInstance(ctx)
        if (!store.backgroundEnabled) { wm.cancelUniqueWork(NAME); return }
        val req = PeriodicWorkRequestBuilder<CheckWorker>(store.backgroundHours.toLong().coerceIn(1, 24), TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInitialDelay(15, TimeUnit.MINUTES)
            .build()
        wm.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
    }
}
