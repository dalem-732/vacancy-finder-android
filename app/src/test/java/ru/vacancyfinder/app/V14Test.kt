package ru.vacancyfinder.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.OffsetDateTime

private fun res14(name: String): String = V14Test::class.java.classLoader!!.getResource(name)!!.readText()

/** 1.4: новые источники (разбор сохранённых ответов), вакансии без даты, миграция списка источников, подборка каналов. */
class V14Test {
    private val now = OffsetDateTime.parse("2026-12-10T12:00:00+03:00")
    private val cfg = sampleConfig()
    private fun req(url: String = "https://example/", extra: Map<String, String> = emptyMap()) = SourceRequest(url, "test", extra)

    @Test fun catalogMatchesSources() {
        assertEquals(SourceCatalog.IDS - "hh", Sources.all().map { it.id }.toSet())
        assertEquals("telegram", SourceCatalog.ALL.last().id)
        listOf("youngjunior", "careerspace", "remotejob", "hirehi", "yandex", "vk", "avito").forEach { assertTrue(it, it in SourceCatalog.IDS) }
        assertTrue(Sources.all().filter { it.undated }.map { it.id }.toSet() == setOf("vk", "avito"))
    }

    @Test fun youngJuniorFlightData() {
        val src = YoungJuniorSource()
        val items = src.parse(res14("youngjunior_python.html"), req(extra = mapOf("cat" to "python")), cfg, now)
        assertEquals(20, items.size)
        assertTrue(items.all { it.source == "youngjunior" && it.url.startsWith("https://youngjunior.ru/python/jobs/") && !it.publishedAt.isNullOrEmpty() })
        val cnc = items.first { it.id == "155112" }
        assertEquals("Программист Junior (системы ЧПУ)", cnc.name)
        assertEquals(cfg.areaId, cnc.areaId) // Санкт-Петербург
        assertTrue(cnc.levelJunior); assertEquals("between1And3", cnc.experienceId)
        assertEquals("100000 - 110000 ₽", cnc.salaryDisplay)
        val intern = items.first { it.id == "159749" }
        assertEquals("noExperience", intern.experienceId)
        val remote = items.first { it.id == "157460" }
        assertTrue(remote.isRemote); assertEquals("Пролеум", remote.employerName)
        assertEquals("Разработка", Classifier.decideByTerms(items.first { it.id == "67150" }.copy(areaId = cfg.areaId), cfg).first)
    }

    @Test fun youngJuniorCategoriesFromKeywords() {
        val src = YoungJuniorSource()
        val base = src.categories(sampleConfig(keywords = listOf("python"), sections = emptyList()))
        assertEquals(YoungJuniorSource.BASE, base)
        val more = src.categories(sampleConfig(keywords = listOf("Java", "C#", "QA", "n8n", "javascript"), sections = emptyList()))
        assertTrue(more.containsAll(listOf("java", "csharp", "qa", "product-engineer")))
        assertFalse("go" in more) // «go» не находится внутри других слов
        assertFalse("java" in src.categories(sampleConfig(keywords = listOf("javascript"), sections = emptyList())))
    }

    @Test(expected = SourceBlocked::class) fun youngJuniorUnknownMarkup() {
        YoungJuniorSource().parse("<html><body>нет данных</body></html>", req(), cfg, now)
    }

    @Test fun careerspaceJson() {
        val src = CareerspaceSource()
        val it = src.parse(res14("careerspace_it.json"), req(), cfg, now)
        val raw = JSONObject(res14("careerspace_it.json")).getJSONArray("jobs")
        assertEquals(raw.length(), it.size)
        assertTrue(it.all { v -> v.url.startsWith("https://careerspace.app/job/") && v.publishedAt != null })
        val first = raw.getJSONObject(0)
        val v = it.first { v -> v.id == first.get("job_id").toString() }
        assertEquals(OffsetDateTime.parse(first.getString("hidden_at")).minusDays(30), SearchEngine.parseDate(v.publishedAt))
        val interns = src.parse(res14("careerspace_intern.json"), req(extra = mapOf("level" to "intern")), cfg, now)
        assertEquals(50, interns.size)
        assertTrue(interns.all { v2 -> v2.experienceId == "noExperience" })
        assertEquals("2026-11-10T08:59:55.280Z", CareerspaceSource.published("2026-12-10T08:59:55.280Z"))
        assertNull(CareerspaceSource.published(""))
    }

    @Test fun remoteJobListAndDetail() {
        val src = RemoteJobSource()
        val list = res14("remotejob_python.html")
        val cards = src.cards(list)
        assertTrue(cards.isNotEmpty())
        assertTrue(cards.all { it.url.startsWith("https://remote-job.ru/vacancy/show/") && it.id.isNotEmpty() && !it.title.contains("удаленная работа") })
        val listReq = req("https://remote-job.ru/search?x", mapOf("exp" to "0"))
        assertTrue(src.parse(list, listReq, cfg, now).isEmpty()) // в выдаче нет дат
        val follow = src.followUps(list, listReq, cfg)
        assertTrue(follow.all { f -> f.extra["kind"] == "detail" && f.extra["exp"] == "0" && titleLooksRelevant(f.extra["title"]!!, cfg) })

        val detailReq = req("https://remote-job.ru/vacancy/show/1551706/senior-python-rpa-developer", mapOf("kind" to "detail", "id" to "1551706", "exp" to "1"))
        val v = src.parse(res14("remotejob_vacancy.html"), detailReq, cfg, now).single()
        assertEquals("Senior Python RPA Developer", v.name)
        assertEquals("Транспортная компания Kit", v.employerName)
        assertEquals("2026-12-08", v.publishedAt)
        assertTrue(v.isRemote); assertEquals("between1And3", v.experienceId)
        assertNull(Classifier.decideByTerms(v, cfg).first) // Senior в названии
        assertTrue(follow.size <= src.maxFollowUps || src.maxFollowUps == 20)
    }

    @Test fun remoteJobDates() {
        assertEquals("2026-12-08", RemoteJobSource.parseRuDate("8 декабря 2026", now))
        assertEquals("2026-05-03", RemoteJobSource.parseRuDate("3 мая 2026", now))
        assertEquals("2026-03-31", RemoteJobSource.parseRuDate("31 марта 2026", now))
        assertEquals("2026-12-10", RemoteJobSource.parseRuDate("Сегодня", now))
        assertEquals("2026-12-09", RemoteJobSource.parseRuDate("вчера", now))
        assertNull(RemoteJobSource.parseRuDate("Сообщить о нарушении", now))
        assertNull(RemoteJobSource.parseRuDate("31 февраля 2026", now))
    }

    @Test fun hireHiSsrJson() {
        val items = HireHiSource().parse(res14("hirehi_junior_devops.html"), req(), cfg, now)
        assertEquals(51, items.size)
        assertTrue(items.all { it.url.startsWith("https://hirehi.ru/") && it.source == "hirehi" })
        val admin = items.first { it.id == "363313" }
        assertEquals("Системный администратор", admin.name)
        assertEquals(cfg.areaId, admin.areaId); assertFalse(admin.isRemote)
        assertEquals("не указана", admin.salaryDisplay) // «зп не указана»
        assertEquals("Санкт-Петербург", admin.areaName)
        assertEquals("https://hirehi.ru/devops/spetsialist-podderzhki-rabochikh-mest-it-servisov-363320", items.first { it.id == "363320" }.url)
        assertEquals("от 60 000 ₽", items.first { it.id == "363175" }.salaryDisplay)
        assertNull(items.first { it.id == "363209" }.areaId) // Ташкент
    }

    @Test fun yandexJson() {
        val src = YandexJobsSource()
        val r = req(extra = mapOf("level" to "intern", "page" to "1"))
        val body = res14("yandex_intern.json")
        val items = src.parse(body, r, cfg, now)
        assertEquals(40, items.size)
        assertTrue(items.all { it.employerName!!.startsWith("Яндекс") && it.url.startsWith("https://yandex.ru/jobs/vacancies/") && it.experienceId == "noExperience" })
        val next = src.followUps(body, r, cfg).single()
        assertTrue(next.url, next.url.startsWith("https://yandex.ru/jobs/api/"))
        assertEquals("2", next.extra["page"]); assertEquals("intern", next.extra["level"])
        assertTrue(src.followUps(body, req(extra = mapOf("level" to "intern", "page" to "3")), cfg).isEmpty())
    }

    @Test fun vkJson() {
        val src = VkJobsSource()
        val body = res14("vk_vacancies.json")
        val items = src.parse(body, req(), cfg, now)
        assertEquals(50, items.size)
        assertTrue(items.all { it.employerName == "VK" && it.publishedAt == null && it.url.startsWith("https://team.vk.company/vacancy/") })
        val next = src.followUps(body, req(), cfg).single()
        assertTrue(next.url, next.url.startsWith("https://team.vk.company/") && next.url.contains("offset=50"))
    }

    @Test fun avitoCareerHtml() {
        val items = AvitoCareerSource().parse(res14("avito_career.html"), req(), cfg, now)
        assertTrue(items.size >= 20)
        assertTrue(items.all { it.employerName == "Авито" && it.url.startsWith("https://career.avito.com/publications/") })
    }

    private val avitoIntern = """<div class="vacancies-section__items">
        <div class="vacancies-section__item" data-vacancy-id="1" data-vacancy-section="Разработка" data-vacancy-geo="Москва" data-vacancy-remote="Да" data-vacancy-intern="Да">
          <a href="/publications/razrabotka/abc/" class="vacancies-section__item-name">Стажёр-разработчик Python</a>
          <span class="vacancies-section__item-format">Удалённо</span></div>
        <div class="vacancies-section__item" data-vacancy-id="2" data-vacancy-section="Разработка" data-vacancy-geo="Москва" data-vacancy-remote="Нет" data-vacancy-intern="Нет">
          <a href="/publications/razrabotka/def/" class="vacancies-section__item-name">Python-разработчик</a>
          <span class="vacancies-section__item-format">Офис</span></div></div>"""

    @Test fun undatedVacancyShownWithNote() {
        val c = sampleConfig(sources = listOf("avito"))
        val f = Fetcher { HttpResponse(200, avitoIntern) }
        val out = MultiSearch(c, f, f, sleeper = {}, now = { now }, sources = listOf(AvitoCareerSource())).run(emptySet(), false)
        val v = out.items.single() // офис в Москве не подходит под Санкт-Петербург
        assertEquals("avito:1", v.id); assertEquals("", v.publishedAt)
        assertEquals(MultiSearch.UNDATED_NOTE, v.dateNote)
        assertEquals("Разработка", v.section)
    }

    @Test fun datedSourceStillNeedsDate() {
        // Для обычных сайтов вакансия без даты по-прежнему пропускается.
        val c = sampleConfig(sources = listOf("hirehi"))
        val html = res14("hirehi_junior_devops.html").replace(Regex("\"created_at\": \"[^\"]*\""), "\"created_at\": null")
        val f = Fetcher { HttpResponse(200, html) }
        val out = MultiSearch(c, f, f, sleeper = {}, now = { now }, sources = listOf(HireHiSource())).run(emptySet(), false)
        assertTrue(out.items.isEmpty())
    }

    @Test fun unreachableNewSourceIsSkipped() {
        val c = sampleConfig(sources = listOf("careerspace", "yandex"))
        val f = Fetcher { url -> if (url.contains("careerspace")) HttpResponse(403, "Forbidden") else HttpResponse(200, res14("yandex_intern.json")) }
        val out = MultiSearch(c, f, f, sleeper = {}, now = { now }, sources = listOf(CareerspaceSource(), YandexJobsSource())).run(emptySet(), false)
        assertTrue(out.warning!!.contains("Careerspace"))
        assertTrue(out.sourceNotes.any { it.startsWith("Яндекс (карьера): найдено") })
    }

    @Test fun newSourcesEnabledOnceAfterUpdate() {
        val old = listOf("hh", "habr", "telegram")
        val migrated = SourceCatalog.migrate(old, null)
        assertTrue(migrated.containsAll(old + listOf("youngjunior", "careerspace", "remotejob", "hirehi", "yandex", "vk", "avito")))
        assertEquals(old, SourceCatalog.migrate(old, SourceCatalog.ALL.map { it.id })) // уже видел — выключенные не включаются
        assertFalse("telegram" in SourceCatalog.migrate(listOf("hh"), null))

        // Настройки 1.3 (без known_sources) → новые сайты включены; после сохранения выключенный остаётся выключенным.
        val v13 = sampleConfig(sources = listOf("hh", "habr")).toJson().apply { remove("known_sources") }
        val loaded = AppConfig.fromJson(v13)
        assertTrue("vk" in loaded.sources && "remotejob" in loaded.sources)
        val withoutVk = loaded.copy(sources = loaded.sources - "vk")
        assertFalse("vk" in AppConfig.fromJson(withoutVk.toJson()).sources)
        // Файл config.json Python-скрипта без поля sources — источники по умолчанию.
        assertEquals(AppConfig().sources, AppConfig.fromJson(sampleConfig().toJson(withApp = false)).sources)
    }

    @Test fun backupFrom13GetsNewSources() {
        val state = BackupState(config = sampleConfig(sources = listOf("hh", "getmatch"), tgChannels = emptyList()), darkTheme = false, onlyNew = true,
            backgroundEnabled = false, backgroundHours = 4, logging = false, seenIds = null)
        val text = Backup.export(state, "1.3", "2026-12-08T10:00:00+03:00")
        val old = JSONObject(text).apply { getJSONObject("app").remove("known_sources") }.toString()
        val restored = Backup.parse(old).config
        assertTrue(restored.sources.containsAll(listOf("hh", "getmatch", "youngjunior", "avito")))
        val again = Backup.parse(Backup.export(state.copy(config = restored.copy(sources = listOf("hh"))), "1.4", "x")).config
        assertEquals(listOf("hh"), again.sources)
    }

    @Test fun starterExtended() {
        assertEquals(32, TgChannels.STARTER.size)
        val names = TgChannels.STARTER.map { it.name.lowercase() }
        assertTrue(names.containsAll(listOf("it_interns", "myitjob", "remotejun", "devopssre_jobs", "jsdevjob", "pythonrabota")))
    }
}
