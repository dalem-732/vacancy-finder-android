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
}
