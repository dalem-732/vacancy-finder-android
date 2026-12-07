package ru.vacancyfinder.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.OffsetDateTime

class AreaSearchTest {
    private val index by lazy { AreaIndex.parse(File("src/main/assets/hh_areas.tsv").readLines().asSequence()) }

    @Test fun bundledListIsComplete() {
        assertTrue(index.areas.size > 15000)
        assertEquals("Санкт-Петербург", index.byId("2")!!.name)
        assertEquals("Москва", index.byId("1")!!.name)
        assertEquals("Колпино (Ленинградская область)", index.byId("2554")!!.display)
    }

    @Test fun prefixFirstCaseAndYoInsensitive() {
        assertEquals("2", index.search("санкт")[0].id)
        assertEquals("2", index.search("САНКТ-ПЕТЕРБУРГ")[0].id)
        assertEquals("2554", index.search("колпино")[0].id)
        assertEquals("1", index.search("москва")[0].id)
        // ё/е: «Королёв» находится и по «королев»
        val k = index.search("королев")
        assertTrue(k.any { it.name.startsWith("Королёв") })
        assertTrue(index.search("Королёв").map { it.id }.containsAll(k.filter { it.name.startsWith("Королёв") }.map { it.id }))
        // совпадения с начала названия — раньше совпадений в середине
        val r = index.search("петербург")
        assertTrue(r.isNotEmpty()); assertTrue(r.first().name.contains("Петербург"))
        assertTrue(index.search("").isEmpty())
        assertTrue(index.search("ленинградская").first().name == "Ленинградская область")
    }

    @Test fun liveSuggestParseAndMerge() {
        val json = """{"items":[{"id":"2554","text":"Колпино","parent":{"id":"145","text":"Ленинградская область","parent":{"id":"113","text":"Россия"}}},
            {"id":"2","text":"Санкт-Петербург","parent":{"id":"113","text":"Россия"}}]}"""
        val live = AreaSuggest.parse(json)
        assertEquals(listOf("2554", "2"), live.map { it.id })
        assertEquals("Ленинградская область", live[0].parent)
        assertEquals("Россия", live[0].country)
        assertEquals("Колпино (Ленинградская область)", live[0].display)
        val merged = AreaSuggest.merge(live, index.search("колп"))
        assertEquals("2554", merged[0].id)
        assertEquals(merged.size, merged.map { it.id }.toSet().size)
    }
}

class PresetsAndMigrationTest {
    @Test fun presetsAreValidSections() {
        val ids = Presets.ALL.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        listOf("dev", "frontend", "backend", "fullstack", "mobile", "ai", "devops", "qa", "data", "analyst", "design",
            "support", "1c", "infosec", "gamedev", "pm", "marketing", "sales", "workers", "custom").forEach { assertTrue(it, it in ids) }
        Presets.ALL.filter { it.id != "custom" }.forEach { p ->
            sampleConfig(sections = listOf(p.toSection())).validate()
            assertTrue(p.kind in AppConfig.KINDS)
        }
    }

    @Test fun defaultsStayTheSame() {
        val d = sampleConfig()
        assertEquals(listOf("Разработка", "Вайбкодинг и AI", "DevOps, SRE и администрирование"), d.sections.map { it.name })
        assertEquals(listOf("dev", "ai", "devops"), d.sections.map { it.presetId })
        assertEquals(listOf("noExperience"), d.sections[2].allowedExperience)
    }

    @Test fun oldSettingsWithoutPresetMigrate() {
        // Сохранённые настройки v1.0/1.1 — без поля preset.
        val old = sampleConfig().toJson()
        val arr = old.getJSONArray("sections")
        for (i in 0 until arr.length()) arr.getJSONObject(i).remove("preset")
        arr.getJSONObject(0).put("queries", org.json.JSONArray(listOf("моя правка")))
        val m = AppConfig.fromJson(old).validate()
        assertEquals(listOf("dev", "ai", "devops"), m.sections.map { it.preset })
        assertEquals(listOf("моя правка"), m.sections[0].queries)
        assertEquals(sampleConfig().sections[1], m.sections[1])
        assertEquals("custom", Presets.infer("custom", "что-то своё"))
        assertEquals("qa", Presets.infer("custom", "Тестирование / QA"))
    }

    @Test fun genericSectionsClassifyByQueryOrigin() {
        val cfg = sampleConfig(sections = listOf(Presets.byId("qa")!!.toSection(), Presets.byId("design")!!.toSection(),
            Presets.byId("devops")!!.toSection()))
        fun v(t: String, exp: String = "noExperience") = Vacancy("1", t, "ООО Ромашка", "2", "СПб", exp, "", null, null, "fullDay", listOf("ON_SITE"), null)
        assertEquals("Тестирование / QA", Classifier.classify(v("Junior QA engineer"), cfg, "Тестирование / QA"))
        assertEquals("Дизайн, UX/UI", Classifier.classify(v("UX/UI дизайнер"), cfg, "Дизайн, UX/UI"))
        assertNull(Classifier.classify(v("UX/UI дизайнер", "between3And6"), cfg, "Дизайн, UX/UI"))
        assertEquals("DevOps, SRE и администрирование", Classifier.classify(v("Junior DevOps"), cfg, "DevOps, SRE и администрирование"))
        // свой/универсальный раздел забирает вакансию, пришедшую по его запросу (как kind=custom в Python)
        assertEquals("Тестирование / QA", Classifier.classify(v("Junior DevOps"), cfg, "Тестирование / QA"))
        assertNull(Classifier.classify(v("Тестировщик C++"), cfg, "Тестирование / QA")) // глобальное исключение слов
        val (sec, why) = Classifier.decide(v("UX/UI дизайнер", "moreThan6"), cfg, "Дизайн, UX/UI")
        assertNull(sec); assertTrue(why, why.contains("moreThan6"))
        assertTrue(Classifier.decide(v("Junior QA", "noExperience").copy(employerName = "Т-Банк"), cfg, "Тестирование / QA").second.contains("исключениях"))
    }

    @Test fun progressTotalFollowsSectionCount() {
        val cfg = sampleConfig(sections = (1..5).map { Presets.byId("qa")!!.toSection("QA $it") })
        val e = SearchEngine(cfg, { HttpResponse(200, "<div data-qa=\"vacancy-serp__no-results\"></div>") }, sleeper = {},
            now = { OffsetDateTime.parse("2026-11-09T12:00:00+03:00") })
        assertEquals(5 * 2 * 2 * 3, e.totalSteps())
        val totals = mutableListOf<Int>()
        val out = e.run(emptySet(), false, progress = { _, t, _ -> totals += t })
        assertEquals(20, out.requests) // пустая выдача → по 1 странице на запрос и скоуп
        assertEquals(60, totals.first()); assertEquals(20, totals.last()) // оценка уточняется по ходу
        assertTrue(totals.zipWithNext().all { (a, b) -> b <= a })
    }
}

class BackupTest {
    private val state = BackupState(
        config = sampleConfig(days = 7, areaId = "2554", cityName = "Колпино",
            sections = sampleConfig().sections + Presets.byId("qa")!!.toSection()),
        darkTheme = true, onlyNew = true, backgroundEnabled = true, backgroundHours = 6, logging = true,
        seenIds = listOf("3", "1", "2"),
    )

    @Test fun roundTrip() {
        val text = Backup.export(state, "1.2 (3)", "2026-11-10T17:00:00+03:00")
        val o = JSONObject(text)
        assertEquals(Backup.FORMAT, o.getString("format")); assertEquals(1, o.getInt("schema_version"))
        val back = Backup.parse(text)
        assertEquals(state.copy(seenIds = listOf("1", "2", "3")), back)
        val noSeen = Backup.parse(Backup.export(state.copy(seenIds = null), "1.2", "x"))
        assertNull(noSeen.seenIds)
    }

    @Test fun configBlockIsPythonCompatible() {
        val cfg = JSONObject(Backup.export(state, "1.2", "x")).getJSONObject("config")
        // ровно ключи config.json Python-скрипта
        assertEquals(setOf("days", "max_pages", "delay_seconds", "area_id", "city_name", "include_remote", "excluded_employers",
            "include_title_words", "exclude_title_words", "output_files", "sections"), cfg.keySet())
        assertEquals(setOf("name", "kind", "queries", "allowed_experience", "include_title_words", "exclude_title_words"),
            cfg.getJSONArray("sections").getJSONObject(0).keySet())
    }

    @Test fun importsPythonConfigJson() {
        val py = File("../../../config.json").takeIf { it.exists() }?.readText()
            ?: sampleConfig().toJson(withApp = false).toString()
        val s = Backup.parse(py)
        assertTrue(s.fromPythonConfig)
        assertEquals(3, s.config.sections.size)
        assertEquals(listOf("dev", "ai", "devops"), s.config.sections.map { it.presetId })
        assertEquals("2", s.config.areaId)
    }

    @Test fun badFilesGiveClearErrors() {
        fun err(t: String) = try { Backup.parse(t); fail("ожидалась ошибка"); "" } catch (e: IllegalArgumentException) { e.message!! }
        assertTrue(err("не json").contains("не JSON"))
        assertTrue(err("{\"a\":1}").contains("sections"))
        assertTrue(err("{\"format\":\"other\",\"schema_version\":1,\"config\":{}}").contains("формат"))
        assertTrue(err("{\"format\":\"hh-vacancies-settings\",\"schema_version\":99,\"config\":{}}").contains("новой версией"))
        val broken = JSONObject(Backup.export(state, "1.2", "x"))
        broken.getJSONObject("config").put("days", 0)
        assertTrue(err(broken.toString()).contains("дней"))
        val noQueries = JSONObject(Backup.export(state, "1.2", "x"))
        noQueries.getJSONObject("config").getJSONArray("sections").getJSONObject(0).put("queries", org.json.JSONArray())
        assertTrue(err(noQueries.toString()).contains("нет запросов"))
    }
}

class LogTest {
    @Test fun redaction() {
        val r = AppLog.redact("Cookie: hhtoken=abc; _xsrf=123\nSet-Cookie: x=y\nhttps://hh.ru/a?text=python&token=SECRET&page=0 Authorization: Bearer XYZ.123")
        assertFalse(r, r.contains("abc")); assertFalse(r.contains("SECRET")); assertFalse(r.contains("XYZ")); assertFalse(r.contains("x=y"))
        assertTrue(r.contains("text=python")); assertTrue(r.contains("page=0"))
        assertTrue(AppLog.redact("{\"token\":\"t1\",\"name\":\"a\"}").contains("\"name\":\"a\""))
        assertFalse(AppLog.redact("{\"token\":\"t1\"}").contains("t1"))
    }

    @Test fun rotationCapsSizeAndHeader() {
        val dir = Files.createTempDirectory("log").toFile()
        val log = AppLog(dir, maxBytes = 10_000)
        log.log("off"); assertEquals(0, log.sizeBytes())
        log.enabled = true
        repeat(2000) { log.log("строка $it " + "x".repeat(40)) }
        assertTrue(log.sizeBytes() < 2 * 10_000 + 500)
        assertTrue(File(dir, "app.log.1").exists())
        log.error("тест", IllegalStateException("бум"))
        val text = log.export("Шапка Cookie: a=b")
        assertTrue(text.startsWith("Шапка")); assertFalse(text.contains("a=b"))
        assertTrue(text.contains("IllegalStateException: бум")); assertTrue(text.contains("строка 1999"))
        log.clear(); assertEquals(0, log.sizeBytes())
    }

    @Test fun engineLogsRequestsAndDecisions() {
        val dir = Files.createTempDirectory("log2").toFile()
        val log = AppLog(dir).apply { enabled = true }
        val page = "<template id=\"HH-Lux-InitialState\">{\"vacancySearchResult\":{\"totalPages\":1,\"vacancies\":[" +
            "{\"vacancyId\":1,\"name\":\"Программист C++\",\"company\":{\"name\":\"Ромашка\"},\"area\":{\"@id\":2},\"workExperience\":\"noExperience\"}," +
            "{\"vacancyId\":2,\"name\":\"Программист\",\"company\":{\"name\":\"Ромашка\"},\"area\":{\"@id\":2},\"workExperience\":\"noExperience\"}]}}</template>"
        val cfg = sampleConfig(includeRemote = false, sections = listOf(SAMPLE_SECTIONS[0].copy(queries = listOf("программист"))))
        SearchEngine(cfg, { HttpResponse(200, page) }, sleeper = {}, log = log).run(emptySet(), false)
        val t = log.export("")
        assertTrue(t.contains("https://hh.ru/search/vacancy?text=")); assertTrue(t.contains("HTTP 200"))
        assertTrue(t.contains("разобрано вакансий: 2"))
        assertTrue(t, t.contains("исключено словом «c++»") || t.contains("исключено словом «c»"))
        assertTrue(t.contains("→ Разработка")); assertTrue(t.contains("Итог: найдено 1"))
    }
}
