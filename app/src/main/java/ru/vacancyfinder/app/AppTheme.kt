package ru.vacancyfinder.app

import android.app.Activity
import android.graphics.Color
import android.view.Menu
import android.view.MenuItem

/** Цвета элементов, которые рисуются из кода (карточки, подписи). */
data class Palette(
    val text: Int, val secondary: Int, val muted: Int, val header: Int, val link: Int,
    val cardNew: Int, val cardOld: Int, val error: Int,
)

/** Светлая/тёмная тема. Системная тема игнорируется: по умолчанию светлая. */
object AppTheme {
    const val MENU_ID = 0x7e01

    val LIGHT = Palette(
        text = Color.BLACK, secondary = Color.DKGRAY, muted = Color.GRAY, header = Color.rgb(20, 20, 20),
        link = Color.rgb(13, 71, 161), cardNew = Color.rgb(232, 245, 233), cardOld = Color.rgb(240, 240, 240),
        error = Color.rgb(176, 0, 32),
    )
    val DARK = Palette(
        text = Color.rgb(230, 230, 230), secondary = Color.rgb(184, 184, 184), muted = Color.rgb(140, 140, 140),
        header = Color.rgb(240, 240, 240), link = Color.rgb(138, 180, 248), cardNew = Color.rgb(27, 58, 36),
        cardOld = Color.rgb(38, 38, 38), error = Color.rgb(255, 138, 128),
    )

    fun isDark(a: Activity) = Store(a).darkTheme
    fun palette(a: Activity) = if (isDark(a)) DARK else LIGHT

    /** Вызывать до super.onCreate(). */
    fun apply(a: Activity) = a.setTheme(if (isDark(a)) R.style.AppTheme_Dark else R.style.AppTheme_Light)

    /** Кнопка справа в шапке: луна в светлой теме, солнце в тёмной. */
    fun addToggle(a: Activity, menu: Menu) {
        val dark = isDark(a)
        val label = if (dark) "Светлая тема" else "Тёмная тема"
        val item = menu.add(Menu.NONE, MENU_ID, Menu.NONE, label)
            .setIcon(if (dark) R.drawable.ic_sun else R.drawable.ic_moon)
        item.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        if (android.os.Build.VERSION.SDK_INT >= 26) item.contentDescription = label
    }

    /** true, если нажата кнопка темы (тема переключена, Activity пересоздаётся). */
    fun handle(a: Activity, item: MenuItem): Boolean {
        if (item.itemId != MENU_ID) return false
        val store = Store(a)
        store.darkTheme = !store.darkTheme
        a.recreate()
        return true
    }
}
