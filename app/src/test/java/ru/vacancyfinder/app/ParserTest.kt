package ru.vacancyfinder.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ParserTest {
    private fun res(name: String) = javaClass.classLoader!!.getResource(name)!!.readText(Charsets.UTF_8)
    // Эталон parity_expected.json посчитан Python-скриптом с его config.json (без исключения 1С).
    private val cfg = sampleConfig(excludeTitleWords = listOf("c", "c++", "с++", "c/c++", "си"))

    private val sampleHtml = """<html><body><div data-qa="vacancy-serp__vacancy">
<a data-qa="serp-item__title" href="/vacancy/123">Junior Python developer</a>
<a data-qa="vacancy-serp__vacancy-employer">Компания</a>
<span data-qa="vacancy-serp__vacancy-address">Санкт-Петербург</span>
<span data-qa="vacancy-serp__vacancy-work-experience">Опыт 1–3 года</span>
<span data-qa="vacancy-serp__vacancy-compensation">от 90 000 ₽ на руки</span>
<time datetime="2026-11-08T10:00:00+03:00"></time>
</div></body></html>"""

    @Test fun realHhPageFixture() {
        // Сохранённая страница поиска hh.ru (СПб) с HH-Lux-InitialState.
        val r = HhParser.parseHtml(res("hh_search_spb.html"), mapOf("area" to "2"), cfg)
        assertEquals(2, r.items.size)
        assertNull(r.pages)
        val a = r.items[0]
        assertEquals("138472494", a.id)
        assertEquals("Бизнес/Системный аналитик", a.name)
        assertEquals("ДОХОДЪ, Финансовая группа компаний", a.employerName)
        assertEquals("2", a.areaId)
        assertEquals("Санкт-Петербург", a.areaName)
        assertEquals("between1And3", a.experienceId)
        assertEquals("2026-10-14T12:23:48.628+03:00", a.publishedAt)
        assertEquals(listOf("ON_SITE"), a.workFormats)
        assertEquals("fullDay", a.scheduleId)
        assertEquals("не указана", Classifier.salaryText(a.salary))
        assertEquals("https://hh.ru/vacancy/138472494", a.url)
        assertEquals(listOf("REMOTE"), r.items[1].workFormats)
        assertEquals("between3And6", r.items[1].experienceId)
        // Оба — аналитики / 3–6 лет: в подборку не попадают, как и в Python.
        assertTrue(r.items.all { Classifier.classify(it, cfg) == null })
    }

    @Test fun domFallback() {
        val v = HhParser.parseHtml(sampleHtml, emptyMap(), sampleConfig()).items[0]
        assertEquals("123", v.id)
        assertEquals("Компания", v.employerName)
        assertEquals("between1And3", v.experienceId)
        assertTrue(v.salaryDisplay!!.contains("90 000"))
        assertEquals("2", v.areaId)
        assertEquals("Разработка", Classifier.classify(v, cfg))
        assertTrue(v.publishedAt!!.endsWith("+03:00"))
    }

    @Test fun stateEscaped() {
        val state = JSONObject("""{"vacancySearchResult":{"found":1,"vacancies":[{"id":456,"name":"DevOps","company":{"name":"Компания"},
            "area":{"id":1,"name":"Москва"},"experience":"noExperience","publicationTime":"2026-11-08T10:00:00+03:00",
            "compensation":{"from":50000,"currencyCode":"RUR","gross":true}}]}}""")
        val escaped = state.toString().replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")
        val r = HhParser.parseHtml("<template id=\"HH-Lux-InitialState\">$escaped</template>", mapOf("work_format" to "REMOTE"), cfg)
        assertEquals(1, r.pages)
        assertEquals("DevOps, SRE и администрирование", Classifier.classify(r.items[0], cfg))
        assertEquals(50000, r.items[0].salary!!.from!!.toInt())
        assertEquals("от 50 000 RUR до налогов", Classifier.salaryText(r.items[0].salary))
    }

    @Test fun timestampDate() {
        val st = """{"vacancySearchResult":{"vacancies":[{"vacancyId":1,"name":"x","publicationTime":{"@timestamp":1,"${'$'}":"1791969828000"}}]}}"""
        val v = HhParser.parseHtml("<template id=\"HH-Lux-InitialState\">$st</template>", emptyMap(), sampleConfig()).items[0]
        assertTrue(v.publishedAt!!.startsWith("2026-10-14T12:23:48"))
    }

    @Test fun missingDateNotInvented() {
        val v = HhParser.parseHtml(sampleHtml.replace("<time datetime=\"2026-11-08T10:00:00+03:00\"></time>", ""), emptyMap(), sampleConfig()).items[0]
        assertNull(v.publishedAt)
        assertTrue(v.dateFiltered)
    }

    @Test(expected = StopSearch::class) fun captcha() {
        HhParser.parseHtml("<html><form action=\"/captcha\"><input name=\"captcha\"></form></html>")
    }

    @Test(expected = StopSearch::class) fun unknownMarkup() { HhParser.parseHtml("<html><h1>Вход</h1></html>") }

    @Test fun empty() {
        assertTrue(HhParser.parseHtml("<div data-qa=\"vacancy-serp__no-results\"></div>").items.isEmpty())
    }

    /** 840 синтетических вакансий: результат classify/salary должен совпасть с Python-скриптом. */
    @Test fun parityWithPython() {
        val html = res("parity.html")
        val expected = JSONObject(res("parity_expected.json"))
        var checked = 0
        for ((key, scope) in listOf("area" to mapOf("area" to "2"), "remote" to mapOf("work_format" to "REMOTE"))) {
            val exp = expected.getJSONObject(key)
            val items = HhParser.parseHtml(html, scope, cfg).items
            assertEquals(exp.length(), items.size)
            for (v in items) {
                val e = exp.getJSONObject(v.id)
                for (s in cfg.sections) {
                    val want = if (e.isNull(s.name)) null else e.getString(s.name)
                    assertEquals("${v.name} / ${v.employerName} / ${v.experienceId} / ${v.areaId} / ${v.workFormats} [$key, ${s.name}]",
                        want, Classifier.classify(v, cfg, s.name))
                    checked++
                }
                assertEquals(e.getString("_salary"), v.salaryDisplay ?: Classifier.salaryText(v.salary))
                assertEquals(e.getBoolean("_remote"), v.isRemote)
                assertEquals(e.getString("_exp"), v.experienceId)
            }
        }
        assertEquals(840 * 2 * 3, checked)
    }
}
