package ru.vacancyfinder.app

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.nio.file.Files
import java.time.OffsetDateTime
import javax.net.ssl.SSLException

class NetworkRetryTest {
    private val now = OffsetDateTime.parse("2026-11-09T12:00:00+03:00")
    private fun page(vararg v: String) =
        "<template id=\"HH-Lux-InitialState\">{\"vacancySearchResult\":{\"totalPages\":1,\"vacancies\":[${v.joinToString(",")}]}}</template>"
    private fun vac(id: Int, name: String) =
        """{"vacancyId":$id,"name":"$name","company":{"name":"ООО Ромашка"},"area":{"@id":2,"name":"Санкт-Петербург"},
           "workExperience":"noExperience","publicationTime":{"${'$'}":"2026-11-08T10:00:00+03:00"},"workFormats":[{"workFormatsElement":["ON_SITE"]}],"@workSchedule":"fullDay"}"""

    private class Fake(val handler: (Map<String, String>, Int) -> HttpResponse) : Fetcher {
        val urls = mutableListOf<String>()
        override fun get(url: String): HttpResponse {
            urls += url
            val q = url.substringAfter('?').split('&').associate {
                URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
            }
            return handler(q, urls.count { it == url })
        }
    }

    private fun cfg(vararg queries: String) = sampleConfig(includeRemote = false,
        sections = listOf(SAMPLE_SECTIONS[0].copy(queries = queries.toList())))

    @Test fun retriesThenSucceeds() {
        val sleeps = mutableListOf<Long>()
        val dir = Files.createTempDirectory("log").toFile()
        val log = AppLog(dir).apply { enabled = true }
        val fake = Fake { _, n -> if (n <= 2) throw SSLException("Read error") else HttpResponse(200, page(vac(1, "Программист"))) }
        val out = SearchEngine(cfg("программист"), fake, sleeper = { sleeps += it }, now = { now }, log = log).run(emptySet(), false)
        assertEquals(3, fake.urls.size)
        assertNull(out.warning)
        assertEquals(0, out.networkSkipped)
        assertEquals(1, out.items.size)
        assertTrue(sleeps.containsAll(listOf(3_000L, 8_000L)))
        val text = java.io.File(dir, "app.log").readText()
        assertTrue(text.contains("Повтор #1 после SSLException"))
        assertTrue(text.contains("Повтор #2 после SSLException"))
    }

    @Test fun skipsFailedQueryAndContinues() {
        val fake = Fake { q, _ ->
            if (q["text"] == "плохой") throw SocketTimeoutException("timeout")
            HttpResponse(200, page(vac(2, "Программист Python")))
        }
        val out = SearchEngine(cfg("плохой", "программист"), fake, sleeper = {}, now = { now }).run(emptySet(), false)
        assertEquals(3, fake.urls.count { it.contains("text=%D0%BF%D0%BB%D0%BE%D1%85%D0%BE%D0%B9") }) // 3 попытки, без следующих страниц
        assertEquals(1, out.networkSkipped)
        assertEquals(1, out.items.size)
        assertTrue(out.warning!!.contains("пропущено запросов: 1"))
    }

    @Test fun anyIOExceptionIsRetried() {
        val fake = Fake { _, n -> if (n == 1) throw IOException("Connection reset") else HttpResponse(200, page()) }
        val out = SearchEngine(cfg("программист"), fake, sleeper = {}, now = { now }).run(emptySet(), false)
        assertEquals(2, fake.urls.size)
        assertNull(out.warning)
    }

    @Test fun blocksAreNotRetried() {
        for (code in listOf(403, 429, 451)) {
            val fake = Fake { _, _ -> HttpResponse(code, "") }
            val out = SearchEngine(cfg("программист", "второй"), fake, sleeper = {}, now = { now }).run(emptySet(), false)
            assertEquals("code $code", 1, fake.urls.size)
            assertTrue(out.warning!!.contains("$code"))
        }
        val stop = Fake { _, _ -> throw StopSearch("CAPTCHA") }
        val out = SearchEngine(cfg("программист", "второй"), stop, sleeper = {}, now = { now }).run(emptySet(), false)
        assertEquals(1, stop.urls.size)
        assertEquals("CAPTCHA", out.warning)
    }
}

class ExcludeWordsTest {
    @Test fun defaultsKeepOneC() {
        val d = sampleConfig().excludeTitleWords
        assertTrue(d.containsAll(listOf("c", "c++", "с++", "c/c++", "си", "1С", "1C")))
    }

    @Test fun shortTokensAreWholeWords() {
        val hit = { w: String, t: String -> Classifier.hasWord(w, t) }
        // «c» (латиница)
        assertTrue(hit("c", "Программист C"))
        assertTrue(hit("c", "Разработчик C / Python"))
        assertTrue(hit("c", "Objective-C developer"))
        assertFalse(hit("c", "C# разработчик"))
        assertFalse(hit("c", "C++ developer"))
        assertFalse(hit("c", "React developer"))
        assertFalse(hit("c", "Cloud engineer"))
        // «си»
        assertTrue(hit("си", "Программист Си"))
        assertTrue(hit("си", "Си-разработчик"))
        assertFalse(hit("си", "Системный администратор"))
        assertFalse(hit("си", "Аналитик информационной безопасности"))
        assertFalse(hit("си", "Специалист поддержки"))
        // «1С»
        assertTrue(hit("1С", "Программист 1С"))
        assertTrue(hit("1С", "1С-разработчик"))
        assertTrue(hit("1С", "Разработчик 1С:Предприятие"))
        assertTrue(hit("1C", "1C developer"))
        assertFalse(hit("1С", "Программист Python"))
        assertFalse(hit("1С", "11С инженер"))
    }

    @Test fun defaultConfigExcludesOneCTitles() {
        val c = sampleConfig()
        val v = { t: String -> Vacancy(id = "1", name = t, employerName = "ООО Ромашка", areaId = "2", areaName = "Санкт-Петербург",
            experienceId = "noExperience", experienceName = "Нет опыта", salary = null, salaryDisplay = null,
            scheduleId = "fullDay", workFormats = listOf("ON_SITE"), publishedAt = "2026-11-08T10:00:00+03:00") }
        assertNull(Classifier.classify(v("Программист 1С"), c))
        assertNull(Classifier.classify(v("Junior 1C-разработчик"), c))
        assertNotNull(Classifier.classify(v("Junior Python-разработчик"), c))
    }

    @Test fun migrationAddsOneCOnce() {
        val old = sampleConfig(excludeTitleWords = listOf("c", "си"))
        val m = old.withOneCExcluded()
        assertEquals(listOf("c", "си", "1С", "1C"), m.excludeTitleWords)
        assertEquals(m, m.withOneCExcluded())
        val lowerOnly = sampleConfig(excludeTitleWords = listOf("1с"))
        assertEquals(listOf("1с", "1C"), lowerOnly.withOneCExcluded().excludeTitleWords)
    }
}
