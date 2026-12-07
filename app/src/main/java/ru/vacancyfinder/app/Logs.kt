package ru.vacancyfinder.app

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import java.io.File
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

/** Android-обвязка для AppLog: общий экземпляр, шапка, отправка через системное меню «Поделиться». */
object Logs {
    @Volatile private var instance: AppLog? = null

    fun get(ctx: Context): AppLog = instance ?: synchronized(this) {
        instance ?: AppLog(File(ctx.applicationContext.filesDir, "logs")).also {
            it.enabled = ctx.applicationContext.getSharedPreferences("vacancy_finder", Context.MODE_PRIVATE).getBoolean("logging", false)
            instance = it
        }
    }

    /** Лог только если режим включён (иначе null — движок ничего не пишет). */
    fun ifEnabled(ctx: Context): AppLog? = get(ctx).takeIf { it.enabled }

    fun appVersion(ctx: Context): String = try {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        @Suppress("DEPRECATION")
        "${pi.versionName} (${if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()})"
    } catch (e: Exception) { "?" }

    fun header(ctx: Context): String {
        val store = Store(ctx)
        return buildString {
            append("=== Поиск вакансий (все сайты) — лог ===\n")
            append("Создан: ").append(OffsetDateTime.now(HhParser.MSK).format(DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss"))).append(" МСК\n")
            append("Приложение: ").append(appVersion(ctx)).append('\n')
            append("Android: ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
            append("Устройство: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n')
            append("Тема: ").append(if (store.darkTheme) "тёмная" else "светлая")
            append(", только новые: ").append(store.onlyNew)
            append(", фон: ").append(if (store.backgroundEnabled) "каждые ${store.backgroundHours} ч" else "выкл.").append('\n')
            append("Просмотрено вакансий: ").append(store.seen().size).append('\n')
            append("Настройки:\n").append(store.config.toJson().toString(2))
        }
    }

    fun shareIntent(ctx: Context): Intent {
        val dir = File(ctx.cacheDir, "shared").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val name = "vacancy-finder-log-" + OffsetDateTime.now(HhParser.MSK).format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm")) + ".txt"
        val f = File(dir, name).apply { writeText(get(ctx).export(header(ctx))) }
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", f)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Лог приложения «Поиск вакансий»")
            clipData = ClipData.newRawUri(name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, "Отправить лог")
    }
}
