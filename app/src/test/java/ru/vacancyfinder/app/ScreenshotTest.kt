package ru.vacancyfinder.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Снимки экранов без эмулятора (Robolectric, нативная графика). Запуск: SHOTS_DIR=/путь ./gradlew testDebugUnitTest --tests '*ScreenshotTest*'.
 * Результаты поиска берутся из SHOTS_RESULTS (файл last_results.json живого поиска).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ScreenshotTest {
    private val dir get() = System.getenv("SHOTS_DIR")

    private fun prepare(dark: Boolean) {
        val ctx = org.robolectric.RuntimeEnvironment.getApplication()
        Store(ctx).darkTheme = dark
        System.getenv("SHOTS_RESULTS")?.let { File(it).copyTo(File(ctx.filesDir, "last_results.json"), overwrite = true) }
    }

    private fun snap(root: View, name: String, scrollTo: Int = 0) {
        val w = 1080; val h = 2340
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, w, h)
        if (scrollTo > 0) findScroll(root)?.let { it.scrollTo(0, scrollTo); root.layout(0, 0, w, h) }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        File(dir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun findScroll(v: View): ScrollView? = when (v) {
        is ScrollView -> v
        is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { findScroll(v.getChildAt(it)) }
        else -> null
    }

    @Test fun mainLight() {
        Assume.assumeTrue(dir != null); prepare(false)
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        snap(a.window.decorView, "01-results-light.png")
    }

    @Test fun mainDark() {
        Assume.assumeTrue(dir != null); prepare(true)
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        snap(a.window.decorView, "02-results-dark.png", scrollTo = 1400)
    }

    @Test fun settingsSources() {
        Assume.assumeTrue(dir != null); prepare(false)
        val a = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        snap(a.window.decorView, "03-settings-sources.png", scrollTo = 700)
        snap(a.window.decorView, "08-settings-tg-button.png", scrollTo = 2400)
    }

    @Test fun updateDialog() {
        Assume.assumeTrue(dir != null); prepare(false)
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val rel = ReleaseInfo("v1.3", "Версия 1.3", "## Что нового\n- Проверка обновлений из приложения\n- Пустые настройки при первой установке\n- Исправления поиска",
            "https://github.com/${Updater.REPO}/releases/tag/v1.3", listOf(ReleaseAsset("vacancy-finder-1.3.apk", "https://example.invalid/a.apk", 1)))
        val dlg = Updater.showDialog(a, rel)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        val w = 1080; val h = 2340
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val root = a.window.decorView
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, w, h); root.draw(canvas)
        canvas.drawColor(0x99000000.toInt())
        val dv = dlg.window!!.decorView
        val dw = w - 120
        dv.measure(View.MeasureSpec.makeMeasureSpec(dw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.AT_MOST))
        dv.layout(0, 0, dw, dv.measuredHeight)
        canvas.save(); canvas.translate(60f, ((h - dv.measuredHeight) / 2).toFloat()); dv.draw(canvas); canvas.restore()
        File(dir, "04-update-dialog.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    // ------------------------------------------------------------ 1.3: Telegram-каналы
    private fun seedChannels() {
        val ctx = org.robolectric.RuntimeEnvironment.getApplication()
        val store = Store(ctx)
        store.darkTheme = false
        val list = listOf(
            TgChannel("jobforjunior", title = "Job for Junior", lastPostAt = "2026-12-07T18:54:58+00:00", check = TgChannel.CHECK_OK),
            TgChannel("young_june", title = "Young & Junior - вакансии IT", lastPostAt = "2026-12-07T11:01:44+00:00", check = TgChannel.CHECK_OK),
            TgChannel("forpython", title = "Job for Python", enabled = false, lastPostAt = "2026-12-07T19:04:58+00:00", check = TgChannel.CHECK_OK),
            TgChannel("fordevops", title = "Job for Sysadmin & DevOps", lastPostAt = "2026-11-10T09:31:57+00:00", check = TgChannel.CHECK_UNVERIFIED),
            TgChannel("remoteit", title = "Remote IT (Inflow)", lastPostAt = "2026-08-20T14:15:37+00:00", check = TgChannel.CHECK_OK),
            TgChannel("young_intern", title = "Young Стажёр - стажировки ИТ", check = TgChannel.CHECK_NOT_FOUND),
        )
        store.config = AppConfig(sections = listOf(Section("Разработка", "development", listOf("junior"), listOf("noExperience"))),
            sources = listOf("hh", "telegram")).withTgChannels(list)
        store.tgSearchStats = mapOf(
            "jobforjunior" to TgSearchStat(5, TgSearchStat.OK, "2026-12-08T10:00:00+03:00"),
            "young_june" to TgSearchStat(3, TgSearchStat.OK, "2026-12-08T10:00:00+03:00"),
            "remoteit" to TgSearchStat(0, TgSearchStat.OK, "2026-12-08T10:00:00+03:00"),
            "young_intern" to TgSearchStat(0, TgSearchStat.NOT_FOUND, "2026-12-08T10:00:00+03:00"),
        )
        val avatars = File(ctx.filesDir, "tg_avatars").apply { mkdirs() }
        System.getenv("SHOTS_AVATARS")?.let { src ->
            File(src).listFiles()?.forEach { it.copyTo(File(avatars, it.name), overwrite = true) }
        }
    }

    private fun snapDialog(a: android.app.Activity, dlg: android.app.AlertDialog, name: String) {
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        val w = 1080; val h = 2340
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val root = a.window.decorView
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, w, h); root.draw(canvas)
        canvas.drawColor(0x99000000.toInt())
        val dv = dlg.window!!.decorView
        val dw = w - 80
        dv.measure(View.MeasureSpec.makeMeasureSpec(dw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.AT_MOST))
        dv.layout(0, 0, dw, dv.measuredHeight)
        canvas.save(); canvas.translate(40f, ((h - dv.measuredHeight) / 2).toFloat()); dv.draw(canvas); canvas.restore()
        File(dir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun tgChannelList() {
        Assume.assumeTrue(dir != null); seedChannels()
        val a = Robolectric.buildActivity(TgChannelsActivity::class.java).setup().get()
        snap(a.window.decorView, "05-tg-channels.png")
    }

    @Test fun tgAddDialogVerified() {
        Assume.assumeTrue(dir != null); seedChannels()
        val a = Robolectric.buildActivity(TgChannelsActivity::class.java).setup().get()
        val dlg = a.showAddDialogForTest("back_rabota",
            "✓ Добавлен: «BackEnd Работа вакансии» (@back_rabota), последний пост 07.12.2026.")
        snapDialog(a, dlg, "06-tg-add-verified.png")
    }

    @Test fun tgStarterPreview() {
        Assume.assumeTrue(dir != null); seedChannels()
        val a = Robolectric.buildActivity(TgChannelsActivity::class.java).setup().get()
        val dlg = a.showStarterDialogForTest()
        snapDialog(a, dlg, "07-tg-starter.png")
    }
}
