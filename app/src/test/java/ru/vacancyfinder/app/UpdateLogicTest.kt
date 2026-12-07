package ru.vacancyfinder.app

import org.junit.Assert.*
import org.junit.Test

class UpdateLogicTest {
    @Test fun versionCompare() {
        assertTrue(UpdateLogic.isNewer("v1.2", "1.1"))
        assertTrue(UpdateLogic.isNewer("1.10", "1.9"))
        assertTrue(UpdateLogic.isNewer("v2.0", "1.99.9"))
        assertTrue(UpdateLogic.isNewer("1.2.1", "1.2"))
        assertFalse(UpdateLogic.isNewer("v1.2", "1.2"))
        assertFalse(UpdateLogic.isNewer("1.2.0", "1.2"))
        assertFalse(UpdateLogic.isNewer("1.1", "1.2"))
        assertFalse(UpdateLogic.isNewer("1.3-beta", "1.3"))
        assertTrue(UpdateLogic.isNewer("1.3", "1.3-beta"))
        assertTrue(UpdateLogic.isNewer("V1.4", "1.3"))
    }

    @Test fun pickApkAsset() {
        val a = listOf(ReleaseAsset("notes.txt", "https://x/notes.txt", 1), ReleaseAsset("app-debug.apk", "https://x/d.apk", 2), ReleaseAsset("app-1.2.apk", "https://x/r.apk", 3))
        assertEquals("app-1.2.apk", UpdateLogic.pickApk(a)!!.name)
        assertEquals("app-debug.apk", UpdateLogic.pickApk(a.take(2))!!.name)
        assertNull(UpdateLogic.pickApk(a.take(1)))
        assertNull(UpdateLogic.pickApk(listOf(ReleaseAsset("a.apk", "http://insecure/a.apk", 1))))
        assertNull(UpdateLogic.pickApk(emptyList()))
    }

    @Test fun parseGithubRelease() {
        val json = """{"tag_name":"v1.4","name":"Версия 1.4","html_url":"https://github.com/o/r/releases/tag/v1.4","body":"## Что нового\n- **Обновления** из приложения\n- пустые настройки",
            "assets":[{"name":"app-1.4.apk","size":123,"browser_download_url":"https://github.com/o/r/releases/download/v1.4/app-1.4.apk"}]}"""
        val r = UpdateLogic.parse(json)
        assertEquals("1.4", r.version); assertEquals("Версия 1.4", r.name); assertEquals(123L, r.assets[0].size)
        assertEquals("Что нового\n• Обновления из приложения\n• пустые настройки", UpdateLogic.notesText(r.notes))
        assertEquals("Описание изменений не указано.", UpdateLogic.notesText(""))
        assertTrue(UpdateLogic.notesText("x".repeat(5000)).length <= 3001)
        assertThrows(IllegalArgumentException::class.java) { UpdateLogic.parse("{}") }
    }

    @Test fun checkInterval() {
        val h = 3600_000L
        assertTrue(UpdateLogic.shouldCheck(10 * h, 0))
        assertFalse(UpdateLogic.shouldCheck(10 * h, 9 * h))
        assertTrue(UpdateLogic.shouldCheck(16 * h, 10 * h))
        assertTrue(UpdateLogic.shouldCheck(5 * h, 10 * h)) // часы переведены назад
    }

    @Test fun safeName() {
        assertEquals("app-1.2.apk", UpdateLogic.safeFileName("app-1.2.apk"))
        assertEquals(".._.._x.apk", UpdateLogic.safeFileName("../../x.apk"))
    }
}
