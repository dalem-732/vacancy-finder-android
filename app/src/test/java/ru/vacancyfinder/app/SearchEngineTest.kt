package ru.vacancyfinder.app

import org.junit.Assert.*
import org.junit.Test
import java.net.URLDecoder
import java.time.OffsetDateTime

class SearchEngineTest {
    private val now = OffsetDateTime.parse("2026-11-09T12:00:00+03:00")

    private fun page(vararg v: String, pages: Int? = null) =
        "<template id=\"HH-Lux-InitialState\">{\"vacancySearchResult\":{${pages?.let { "\"totalPages\":$it," } ?: ""}\"vacancies\":[${v.joinToString(",")}]}}</template>"

    private fun vac(id: Int, name: String, date: String = "2026-11-08T10:00:00+03:00", exp: String = "noExperience") =
        """{"vacancyId":$id,"name":"$name","company":{"name":"ООО Ромашка"},"area":{"@id":2,"name":"Санкт-Петербург"},
           "workExperience":"$exp","publicationTime":{"${'$'}":"$date"},"workFormats":[{"workFormatsElement":["ON_SITE"]}],"@workSchedule":"fullDay"}"""

    private class Fake(val handler: (Map<String, String>) -> HttpResponse) : Fetcher {
        val urls = mutableListOf<String>()
        override fun get(url: String): HttpResponse {
            urls += url
            val q = url.substringAfter('?').split('&').associate {
                URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
            }
            return handler(q)
        }
    }

    private val oneSection = sampleConfig(sections = listOf(SAMPLE_SECTIONS[0].copy(queries = listOf("программист"))))

    @Test fun requestsParamsPacingAndFilters() {
        var clock = 0L
        val sleeps = mutableListOf<Long>()
        val fake = Fake { q ->
            if (q["page"] == "0" && q["area"] == "2") HttpResponse(200, page(
                vac(1, "Junior Python developer"),
                vac(2, "Программист C++"),                       // исключено словом
                vac(3, "Программист", date = "2026-11-01T10:00:00+03:00"), // старше 3 дней
                vac(4, "Программист"), pages = 1))
            else HttpResponse(200, page())
        }
        val e = SearchEngine(oneSection, fake, sleeper = { sleeps += it; clock += it }, monotonicMs = { clock }, now = { now })
        val out = e.run(seen = setOf("4"), onlyNew = false)
        assertNull(out.warning)
        assertEquals(listOf("1", "4"), out.items.map { it.id }.sorted())
        assertTrue(out.items.first { it.id == "1" }.isNew)
        assertFalse(out.items.first { it.id == "4" }.isNew)
        // Удалёнка: 1 пустая страница; СПб: totalPages=1 → 1 запрос
        assertEquals(2, fake.urls.size)
        val first = fake.urls[0]
        assertTrue(first.startsWith("https://hh.ru/search/vacancy?text="))
        listOf("search_field=name", "page=0", "order_by=publication_time", "work_format=REMOTE", "items_on_page=50", "search_period=3")
            .forEach { assertTrue(it, first.contains(it)) }
        assertTrue(fake.urls[1].contains("area=2"))
        assertEquals(listOf(3000L), sleeps) // пауза 3 с между запросами

        val onlyNew = SearchEngine(oneSection, fake, sleeper = {}, now = { now }).run(seen = setOf("4"), onlyNew = true)
        assertEquals(listOf("1"), onlyNew.items.map { it.id })
    }

    @Test fun paginationStopsAtMaxPages() {
        val fake = Fake { q -> HttpResponse(200, page(vac(100 + q["page"]!!.toInt(), "Программист"))) }
        val out = SearchEngine(oneSection.copy(includeRemote = false), fake, sleeper = {}, now = { now }).run(emptySet(), false)
        assertEquals(3, fake.urls.size) // max_pages = 3
        assertEquals(3, out.items.size)
    }

    @Test fun blockedStopsPolitely() {
        val fake = Fake { HttpResponse(451, "") }
        val out = SearchEngine(oneSection, fake, sleeper = {}, now = { now }).run(emptySet(), false)
        assertEquals(1, fake.urls.size)
        assertTrue(out.warning!!.contains("451"))
        val redirect = SearchEngine(oneSection, Fake { HttpResponse(302, "") }, sleeper = {}, now = { now }).run(emptySet(), false)
        assertTrue(redirect.warning!!.contains("302"))
    }

    @Test fun cancel() {
        val out = SearchEngine(oneSection, Fake { HttpResponse(200, page()) }, sleeper = {}, now = { now })
            .run(emptySet(), false, cancelled = { true })
        assertEquals("Поиск прерван пользователем.", out.warning)
    }

    @Test fun parseDates() {
        assertNotNull(SearchEngine.parseDate("2026-10-14T12:23:48.628+03:00"))
        assertNotNull(SearchEngine.parseDate("2026-10-14T12:23:48Z"))
        assertNotNull(SearchEngine.parseDate("2026-10-14T12:23:48+0300"))
        assertEquals(3 * 3600, SearchEngine.parseDate("2026-10-14T12:23:48")!!.offset.totalSeconds)
        assertNull(SearchEngine.parseDate("вчера"))
    }
}
