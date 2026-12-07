package ru.vacancyfinder.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class ReleaseAsset(val name: String, val url: String, val size: Long)

data class ReleaseInfo(val tag: String, val name: String, val notes: String, val pageUrl: String, val assets: List<ReleaseAsset>) {
    val version: String get() = UpdateLogic.cleanVersion(tag)
}

/** Чистая логика обновлений (без Android): сравнение версий, выбор APK, разбор ответа GitHub. */
object UpdateLogic {
    const val CHECK_INTERVAL_MS = 6L * 3600 * 1000

    fun cleanVersion(tag: String): String = tag.trim().removePrefix("v").removePrefix("V").trim()

    private fun parts(v: String): List<Int> =
        cleanVersion(v).substringBefore('-').substringBefore('+').split('.')
            .map { p -> p.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }

    /** Сравнение версий вида 1.2, v1.10.3, 1.2-beta (pre-release младше релиза). */
    fun compare(a: String, b: String): Int {
        val x = parts(a); val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        val pa = cleanVersion(a).substringBefore('+').contains('-')
        val pb = cleanVersion(b).substringBefore('+').contains('-')
        return when { pa == pb -> 0; pa -> -1; else -> 1 }
    }

    fun isNewer(remote: String, current: String): Boolean = compare(remote, current) > 0

    /** APK из ассетов релиза; release-сборка предпочтительнее debug. */
    fun pickApk(assets: List<ReleaseAsset>): ReleaseAsset? {
        val apks = assets.filter { it.name.endsWith(".apk", ignoreCase = true) && it.url.startsWith("https://") }
        return apks.firstOrNull { !it.name.contains("debug", ignoreCase = true) } ?: apks.firstOrNull()
    }

    fun parse(json: String): ReleaseInfo {
        val o = JSONObject(json)
        val tag = o.optString("tag_name").ifBlank { throw IllegalArgumentException("в ответе нет tag_name") }
        val arr = o.optJSONArray("assets")
        val assets = (0 until (arr?.length() ?: 0)).mapNotNull { i ->
            val a = arr!!.optJSONObject(i) ?: return@mapNotNull null
            ReleaseAsset(a.optString("name"), a.optString("browser_download_url"), a.optLong("size", -1))
        }
        return ReleaseInfo(tag, o.optString("name").ifBlank { tag }, o.optString("body"), o.optString("html_url"), assets)
    }

    /** Проверять сеть не чаще раза в 6 часов (между проверками используется сохранённый ответ). */
    fun shouldCheck(now: Long, lastCheck: Long): Boolean = lastCheck <= 0 || now < lastCheck || now - lastCheck >= CHECK_INTERVAL_MS

    /** Markdown релиза → простой текст для диалога. */
    fun notesText(md: String, max: Int = 3000): String {
        val t = md.replace("\r", "").lines().joinToString("\n") { l ->
            l.replace(Regex("^#{1,6}\\s*"), "").replace(Regex("^\\s*[-*]\\s+"), "• ").replace("**", "").replace("`", "")
        }.replace(Regex("\n{3,}"), "\n\n").trim()
        return when { t.isEmpty() -> "Описание изменений не указано."; t.length > max -> t.take(max).trimEnd() + "…"; else -> t }
    }

    fun safeFileName(name: String): String = name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "update.apk" }
}

/** Проверка обновлений через GitHub Releases, скачивание APK во внутреннюю папку и запрос установки. */
object Updater {
    const val REPO = "dalem-732/vacancy-finder-android"
    private const val API = "https://api.github.com/repos/$REPO/releases/latest"
    private var checkedThisRun = false

    private fun prefs(c: Context) = c.getSharedPreferences("updates", Context.MODE_PRIVATE)

    fun currentVersion(c: Context): String =
        try { c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: "0" } catch (e: Exception) { "0" }

    /** При запуске: один раз за процесс; сеть — не чаще раза в 6 ч, иначе сохранённый ответ. */
    fun checkOnStart(a: Activity) {
        if (checkedThisRun || Build.FINGERPRINT == "robolectric") return
        checkedThisRun = true
        check(a, manual = false)
    }

    fun check(a: Activity, manual: Boolean) {
        val app = a.applicationContext
        Thread {
            val p = prefs(app)
            val now = System.currentTimeMillis()
            var json = p.getString("release_json", null)
            var error: String? = null
            if (manual || json == null || UpdateLogic.shouldCheck(now, p.getLong("checked_at", 0))) {
                try {
                    json = fetch(API)
                    p.edit().putString("release_json", json).putLong("checked_at", now).apply()
                } catch (e: Exception) {
                    error = e.message ?: e.javaClass.simpleName
                    Logs.ifEnabled(app)?.log("Обновления: проверка не удалась: $error")
                }
            }
            val rel = json?.let { runCatching { UpdateLogic.parse(it) }.getOrNull() }
            val cur = currentVersion(app)
            a.runOnUiThread {
                if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                when {
                    rel != null && UpdateLogic.isNewer(rel.tag, cur) -> showDialog(a, rel)
                    manual && error != null -> toast(a, "Не удалось проверить обновления: $error")
                    manual -> toast(a, "Установлена последняя версия ($cur)")
                }
            }
        }.start()
    }

    private fun fetch(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15000; c.readTimeout = 20000
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty("User-Agent", "$REPO-updater")
            val code = c.responseCode
            if (code == 404) throw IOException("в репозитории нет релизов")
            if (code != 200) throw IOException("GitHub ответил HTTP $code")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }

    fun showDialog(a: Activity, rel: ReleaseInfo): AlertDialog =
        AlertDialog.Builder(a)
            .setTitle("Доступна версия ${rel.version}")
            .setMessage(UpdateLogic.notesText(rel.notes).let { n ->
                "Установлена версия ${currentVersion(a)}.\n\n" + (if (n.startsWith("Что нового", ignoreCase = true)) "" else "Что нового:\n") + n
            })
            .setPositiveButton("Обновить") { _, _ -> start(a, rel) }
            .setNegativeButton("Позже", null)
            .show()

    private fun openPage(a: Activity, rel: ReleaseInfo) {
        val url = rel.pageUrl.ifBlank { "https://github.com/$REPO/releases/latest" }
        try { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (e: Exception) { toast(a, "Нет браузера: $url") }
    }

    private fun start(a: Activity, rel: ReleaseInfo) {
        val asset = UpdateLogic.pickApk(rel.assets)
        if (asset == null) { toast(a, "В релизе нет APK — открываю страницу релиза"); openPage(a, rel); return }
        val dir = File(a.filesDir, "updates").apply { mkdirs() }
        val file = File(dir, UpdateLogic.safeFileName(asset.name))
        if (file.exists() && asset.size > 0 && file.length() == asset.size) { install(a, file); return }
        dir.listFiles()?.forEach { it.delete() }
        download(a, rel, asset, file)
    }

    private fun download(a: Activity, rel: ReleaseInfo, asset: ReleaseAsset, file: File) {
        val bar = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; isIndeterminate = asset.size <= 0 }
        val label = TextView(a).apply { text = "Скачиваю ${asset.name}…" }
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad / 2); addView(label); addView(bar)
        }
        val cancelFlag = java.util.concurrent.atomic.AtomicBoolean(false)
        val dlg = AlertDialog.Builder(a).setTitle("Обновление до ${rel.version}").setView(box).setCancelable(false)
            .setNegativeButton("Отмена") { _, _ -> cancelFlag.set(true) }.show()
        val log = Logs.ifEnabled(a)
        Thread {
            val part = File(file.parentFile, file.name + ".part")
            try {
                val c = URL(asset.url).openConnection() as HttpURLConnection
                c.connectTimeout = 15000; c.readTimeout = 30000; c.instanceFollowRedirects = true
                c.setRequestProperty("User-Agent", "$REPO-updater")
                if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
                val total = if (asset.size > 0) asset.size else c.contentLengthLong
                var done = 0L; var lastPct = -1
                c.inputStream.use { inp ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (cancelFlag.get()) throw IOException("отменено")
                            val n = inp.read(buf); if (n < 0) break
                            out.write(buf, 0, n); done += n
                            val pct = if (total > 0) (done * 100 / total).toInt() else -1
                            if (pct != lastPct) {
                                lastPct = pct
                                a.runOnUiThread {
                                    if (pct >= 0) { bar.isIndeterminate = false; bar.progress = pct }
                                    label.text = "Скачано ${done / 1024} КБ" + (if (total > 0) " из ${total / 1024} КБ ($pct%)" else "")
                                }
                            }
                        }
                    }
                }
                c.disconnect()
                if (asset.size > 0 && part.length() != asset.size) throw IOException("файл скачан не полностью (${part.length()} из ${asset.size} байт)")
                if (!part.renameTo(file)) throw IOException("не удалось сохранить файл")
                log?.log("Обновления: скачан ${file.name}, ${file.length()} байт")
                a.runOnUiThread { dlg.dismiss(); if (!a.isFinishing) install(a, file) }
            } catch (e: Exception) {
                part.delete()
                log?.log("Обновления: скачивание не удалось: ${e.message}")
                a.runOnUiThread {
                    dlg.dismiss()
                    if (!cancelFlag.get() && !a.isFinishing) AlertDialog.Builder(a).setTitle("Не удалось скачать обновление")
                        .setMessage(e.message ?: e.javaClass.simpleName)
                        .setPositiveButton("Открыть страницу релиза") { _, _ -> openPage(a, rel) }
                        .setNegativeButton("Закрыть", null).show()
                }
            }
        }.start()
    }

    /** Если ждали разрешения «Установка неизвестных приложений» — продолжить после возврата из настроек. */
    fun resumePendingInstall(a: Activity) {
        val path = prefs(a).getString("pending_install", null) ?: return
        val f = File(path)
        if (!f.exists()) { prefs(a).edit().remove("pending_install").apply(); return }
        if (Build.VERSION.SDK_INT < 26 || a.packageManager.canRequestPackageInstalls()) {
            prefs(a).edit().remove("pending_install").apply()
            install(a, f)
        }
    }

    private fun install(a: Activity, file: File) {
        if (Build.VERSION.SDK_INT >= 26 && !a.packageManager.canRequestPackageInstalls()) {
            prefs(a).edit().putString("pending_install", file.absolutePath).apply()
            AlertDialog.Builder(a).setTitle("Нужно разрешение")
                .setMessage("Чтобы установить обновление, разрешите этому приложению устанавливать приложения (Настройки → «Установка неизвестных приложений»). После возврата установка продолжится.")
                .setPositiveButton("Открыть настройки") { _, _ ->
                    try { a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}"))) }
                    catch (e: Exception) { toast(a, "Откройте настройки безопасности вручную") }
                }
                .setNegativeButton("Позже", null).show()
            return
        }
        val uri = FileProvider.getUriForFile(a, "${a.packageName}.fileprovider", file)
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try { a.startActivity(i) } catch (e: Exception) { toast(a, "Не удалось открыть установщик: ${e.message}") }
    }

    private fun toast(a: Activity, s: String) = Toast.makeText(a, s, Toast.LENGTH_LONG).show()
}
