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
}
