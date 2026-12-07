package ru.vacancyfinder.app

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.time.OffsetDateTime

private fun res(name: String): String = SourcesTest::class.java.classLoader!!.getResource(name)!!.readText()

class SourcesTest {
    private val now = OffsetDateTime.parse("2026-12-07T15:00:00+03:00")
    private val cfg = sampleConfig()
    private val req = SourceRequest("https://example/", "test")

    @Test fun habrCardsParsed() {
        val items = HabrSource().parse(res("habr_python_junior.html"), req, cfg, now)
        assertEquals(14, items.size) // 12 обычных карточек + 2 продвигаемые (vacancy-card--bp)
        val go = items.first { it.name == "Junior Go Developer" }
        assertEquals("https://career.habr.com/vacancies/1000168365", go.url)
        assertEquals("ITK academy", go.employerName)
        assertTrue(go.isRemote); assertTrue(go.levelJunior)
        assertEquals("between1And3", go.experienceId)
        assertEquals("от 75 000 до 125 000 ₽", go.salaryDisplay)
        val spb = items.first { it.name == "Junior Python тестировщик" }
        assertEquals(cfg.areaId, spb.areaId)
        assertNull(items.first { it.name == "Младший системный аналитик" }.areaId) // Москва, не удалённо
        assertTrue(items.all { it.source == "habr" && !it.publishedAt.isNullOrEmpty() })
    }

    @Test fun habrClassifiedLikeHh() {
        val items = HabrSource().parse(res("habr_python_junior.html"), req, cfg, now)
        val ok = items.associate { it.name to Classifier.decideByTerms(it, cfg).first }
        assertEquals("Разработка", ok["Backend-разработчик (Python/Django)"])   // удалённо, Junior
        assertNull(ok["DevOps Engineer"]) // как в hh: админ-раздел только без опыта или стажировка, а тут Junior (1–3 года)
        assertNull(ok["Младший системный аналитик"])                             // Москва, офис
    }

    @Test fun getmatchJson() {
        val items = GetmatchSource().parse(res("getmatch_offers.json"), req, cfg, now)
        assertEquals(7, items.size)
        assertTrue(items.all { it.url.startsWith("https://getmatch.ru/vacancies/") && it.source == "getmatch" })
        val vk = items.first { it.name.startsWith("Руководитель команды") }
        assertEquals("VK", vk.employerName); assertFalse(vk.isRemote); assertNull(vk.areaId)
    }

    @Test fun geekjobJson() {
        val src = GeekJobSource()
        val items = src.parse(res("geekjob_python.json"), req, cfg, now)
        assertEquals(63, items.size)
        val jr = items.first { it.name.startsWith("Python Junior разработчик") }
        assertEquals("2026-12-07", jr.publishedAt); assertTrue(jr.isRemote)
        assertEquals("noExperience", jr.experienceId) // «Без опыта» в названии
        assertEquals("2025-12-24", src.date(org.json.JSONObject("""{"log":{"modify":"24 декабря"}}"""), now.minusDays(30)))
    }

    @Test fun trudvsemApi() {
        val items = TrudvsemSource().parse(res("trudvsem_spb.json"), req, cfg, now)
        assertEquals(2, items.size)
        val v = items[0]
        assertEquals("Разработчик ПО", v.name); assertEquals(cfg.areaId, v.areaId)
        assertEquals("between1And3", v.experienceId); assertEquals("2026-12-02T09:42:34+0300", v.publishedAt)
        assertTrue(v.url.startsWith("https://trudvsem.ru/vacancy/card/"))
        val urls = TrudvsemSource().requests(cfg, now)
        assertTrue(urls.any { it.url.contains("/region/7800000000000?text=junior&modifiedFrom=2026-12-04T00:00:00Z") })
        assertTrue(urls.none { it.label.contains("вся Россия") })
    }

    @Test fun telegramChannel() {
        val items = TelegramSource().parse(res("telegram_jobforjunior.html"), SourceRequest("https://t.me/s/jobforjunior", "@jobforjunior", mapOf("channel" to "jobforjunior")), cfg, now)
        assertTrue(items.size >= 10)
        assertTrue(items.all { it.url.startsWith("https://t.me/jobforjunior/") && it.name.isNotBlank() && it.publishedAt != null })
    }

    @Test fun telegramPostFields() {
        val v = TelegramSource().parsePost("#вакансия #junior #удаленка\n🔥 Junior Python-разработчик\nКомпания: ООО Ромашка\nЗарплата: от 80 000 ₽\nФормат: удалённо, опыт не требуется",
            "ch/5", "2026-12-06T10:00:00+00:00", "ch", cfg)!!
        assertEquals("Junior Python-разработчик", v.name); assertEquals("ООО Ромашка", v.employerName)
        assertEquals("от 80 000 ₽", v.salaryDisplay); assertTrue(v.isRemote); assertTrue(v.levelJunior)
        assertEquals("noExperience", v.experienceId)
        assertEquals("Разработка", Classifier.decideByTerms(v, cfg).first)
        assertThrows(RequestSkip::class.java) {
            TelegramSource().parse("<html><body>nothing</body></html>", SourceRequest("u", "@x", mapOf("channel" to "x")), cfg, now)
        }
    }

    @Test fun experienceFromText() {
        assertEquals("between3And6", Classifier.experienceFromText("Требования: опыт работы от 3 лет с Python"))
        assertEquals("between3And6", Classifier.experienceFromText("Experience: 3+ years"))
        assertEquals("between1And3", Classifier.experienceFromText("Опыт от 1 года"))
        assertEquals("between3And6", Classifier.experienceFromText("опыт коммерческой разработки от трёх лет"))
        assertEquals("noExperience", Classifier.experienceFromText("Рассмотрим кандидатов без опыта"))
        assertEquals("moreThan6", Classifier.experienceFromText("опыт 6+ лет"))
        assertNull(Classifier.experienceFromText("Зарплата от 100 000 рублей"))
    }

    @Test fun jobPostingAndSuperjob() {
        val html = """<html><script type="application/ld+json">{"@context":"https://schema.org","@type":"JobPosting","title":"Junior frontend-разработчик",
            "url":"https://www.rabota.ru/vacancy/54477326/","datePosted":"2026-12-06T09:34:45.000Z","hiringOrganization":{"@type":"Organization","name":"ООО Тест"},
            "baseSalary":{"@type":"MonetaryAmount","currency":"RUB","minValue":60000,"maxValue":90000},"description":"<p>Опыт от 1 года</p>"}</script></html>"""
        val items = RabotaSource().parse(html, SourceRequest("u", "l", mapOf("host" to "spb.rabota.ru")), cfg, now)
        assertEquals(1, items.size)
        val v = items[0]
        assertEquals("54477326", v.id); assertEquals(cfg.areaId, v.areaId); assertEquals("60 000–90 000 ₽", v.salaryDisplay)
        assertEquals("between1And3", v.experienceId)
        assertEquals("Разработка", Classifier.decideByTerms(v, cfg).first)

        val list = """<script type="application/ld+json">{"@context":"http://schema.org","@type":"ItemList","itemListElement":[
            {"@type":"ListItem","position":1,"url":"https://spb.superjob.ru/vakansii/python-razrabotchik-1.html","name":"Junior Python-разработчик"},
            {"@type":"ListItem","position":2,"url":"https://spb.superjob.ru/vakansii/povar-2.html","name":"Повар"},
            {"@type":"ListItem","position":3,"url":"https://spb.superjob.ru/vakansii/x-3.html"}]}</script>"""
        val fu = SuperJobSource().followUps(list, SourceRequest("u", "l", mapOf("host" to "spb")), cfg)
        assertEquals(listOf("https://www.superjob.ru/vakansii/python-razrabotchik-1.html", "https://www.superjob.ru/vakansii/x-3.html"), fu.map { it.url })
        assertThrows(SourceBlocked::class.java) { SuperJobSource().check(200, "<script>let langHeader={'ru':'Вы точно не робот?'}</script>") }
        assertThrows(SourceBlocked::class.java) { RabotaSource().check(403, "") }
    }

    @Test fun configRoundTripAndValidation() {
        val c = sampleConfig(sources = listOf("habr", "telegram"), keywords = listOf("python"), tgChannels = listOf("jobforjunior"), unknownExperience = false)
        val back = AppConfig.fromJson(c.toJson())
        assertEquals(c, back.copy(sections = c.sections))
        assertEquals("jobforjunior", AppConfig.normalizeChannel("https://t.me/s/jobforjunior"))
        assertEquals("jobforjunior", AppConfig.normalizeChannel("@jobforjunior"))
        assertThrows(IllegalArgumentException::class.java) { c.copy(tgChannels = listOf("плохое имя")).validate() }
        assertThrows(IllegalArgumentException::class.java) { c.copy(sources = emptyList()).validate() }
        // config.json Python-скрипта без новых полей → значения по умолчанию
        val py = AppConfig.fromJson(sampleConfig().toJson(withApp = false))
        assertEquals(AppConfig().sources, py.sources); assertTrue(py.unknownExperience)
    }
}

class MultiSearchTest {
    private val now = OffsetDateTime.parse("2026-12-07T15:00:00+03:00")

    private class Fake(val routes: (String) -> HttpResponse) : Fetcher {
        val urls = mutableListOf<String>()
        override fun get(url: String): HttpResponse { urls += url; return routes(url) }
    }

    private fun habrCard(id: Int, title: String, company: String, chips: List<String>) = """<div class="vacancy-card"><div class="vacancy-card__date">
        <time class="basic-date" datetime="2026-12-06T14:27:19+03:00">6 декабря</time></div><div class="vacancy-card__company"><a class="link-comp" href="/companies/x">$company</a></div>
        <div class="vacancy-card__title"><a class="vacancy-card__title-link" href="/vacancies/$id">$title</a></div>
        <div class="vacancy-card__meta">${chips.joinToString("") { "<div class=\"chip-with-icon__text\">$it</div>" }}</div></div>"""

    @Test fun sourcesSkippedIndependentlyAndRulesApplied() {
        val habr = "<html>" + listOf(
            habrCard(1, "Junior Python-разработчик", "ООО Альфа-Код", listOf("Junior", "Можно удалённо")), // «альфа банк» не совпадает
            habrCard(2, "Junior C++ developer", "ООО Код", listOf("Junior", "Можно удалённо")),          // C++ — исключение
            habrCard(3, "Junior frontend-разработчик", "Сбер", listOf("Junior", "Можно удалённо")),       // банк
            habrCard(4, "Junior React-разработчик", "ООО Москва-Софт", listOf("Junior", "Москва")),       // офис не в СПб
            habrCard(5, "Junior React-разработчик", "ООО Питер", listOf("Junior", "Санкт-Петербург")),    // офис в СПб
            habrCard(6, "Python-разработчик", "ООО Мидл", listOf("Middle", "Можно удалённо")),            // Middle = 3+ лет
            habrCard(7, "Программист 1С", "ООО Учёт", listOf("Junior", "Можно удалённо")),                // 1С
        ).joinToString("") + "</html>"
        val gj = """{"data":[{"id":"g1","position":"Junior Python-разработчик","company":{"name":"ООО Альфа-Код"},"jobFormat":{"remote":true},"sortOrder":"20261206","salary":""},
            {"id":"g2","position":"Junior Python-разработчик (опыт от 3 лет)","company":{"name":"ООО Б"},"jobFormat":{"remote":true},"sortOrder":"20261206"}]}"""
        var tvCalls = 0
        val fake = Fake { u ->
            when {
                u.startsWith("https://career.habr.com/") -> HttpResponse(200, if (u.contains("qid=3")) habr else "<html></html>")
                u.startsWith("https://geekjob.ru/") -> HttpResponse(200, gj)
                u.startsWith("https://opendata.trudvsem.ru/") -> { tvCalls++; throw IOException("timeout") }
                u.contains("superjob") -> HttpResponse(200, "Вы точно не робот?")
                else -> HttpResponse(404, "")
            }
        }
        val hh = Fake { HttpResponse(451, "") }
        val cfg = sampleConfig(sources = listOf("hh", "habr", "geekjob", "trudvsem", "superjob"), keywords = listOf("python"),
            sections = SAMPLE_SECTIONS.map { it.copy(queries = it.queries.take(1)) }, maxPages = 1)
        val out = MultiSearch(cfg, fake, hh, sleeper = {}, now = { now }).run(emptySet(), false)
        val titles = out.items.map { it.title + "|" + it.employer }.sorted()
        assertEquals(listOf("Junior Python-разработчик|ООО Альфа-Код", "Junior React-разработчик|ООО Питер"), titles)
        assertEquals("habr", out.items.first { it.employer == "ООО Альфа-Код" }.source) // дубль с GeekJob отброшен
        assertTrue(out.items.all { it.id.startsWith("habr:") })
        assertEquals(1, hh.urls.size)                    // hh.ru: 451 → только hh пропущен
        assertEquals(3, tvCalls)                          // 1 запрос (только СПб) × 3 попытки
        assertEquals(1, out.networkSkipped)
        assertEquals(1, fake.urls.count { it.contains("superjob") }) // после проверки «робот» источник пропущен
        assertNotNull(out.warning)
        assertTrue(out.warning!!.contains("hh.ru")); assertTrue(out.warning!!.contains("SuperJob"))
        assertTrue(out.sourceNotes.any { it.startsWith("Habr Career: найдено 2") })
    }

    @Test fun onlyNewAndCancel() {
        val gj = """{"data":[{"id":"g1","position":"Junior Python-разработчик","company":{"name":"ООО А"},"jobFormat":{"remote":true},"sortOrder":"20261206"}]}"""
        val fake = Fake { HttpResponse(200, gj) }
        val cfg = sampleConfig(sources = listOf("geekjob"), keywords = listOf("python", "react"))
        val first = MultiSearch(cfg, fake, fake, sleeper = {}, now = { now }).run(emptySet(), true)
        assertEquals(listOf("geekjob:g1"), first.items.map { it.id })
        val second = MultiSearch(cfg, fake, fake, sleeper = {}, now = { now }).run(setOf("geekjob:g1"), true)
        assertTrue(second.items.isEmpty()); assertNull(second.warning)
        val stopped = MultiSearch(cfg, fake, fake, sleeper = {}, now = { now }).run(emptySet(), false, cancelled = { true })
        assertTrue(stopped.warning!!.contains("прерван"))
    }
}

class V11FixesTest {
    private val now = OffsetDateTime.parse("2026-12-07T15:00:00+03:00")
    private val cfg = sampleConfig()

    private class Fake(val routes: (String) -> HttpResponse) : Fetcher {
        val urls = mutableListOf<String>()
        override fun get(url: String): HttpResponse { urls += url; return routes(url) }
    }

    @Test fun hhHeadersIdenticalToV13() {
        // hh.ru: Accept = "text/html" (как в 1.3); у остальных сайтов шире. Проверяем через заглушку HttpURLConnection нельзя,
        // поэтому проверяем значения по умолчанию конструктора.
        val f = HttpUrlFetcher::class.java.getDeclaredField("accept").apply { isAccessible = true }
        assertEquals("text/html", f.get(HttpUrlFetcher()))
        assertEquals("x", f.get(HttpUrlFetcher(accept = "x")))
    }

    @Test fun hhRefusalMessageMentionsVpn() {
        for (code in listOf(302, 406, 403, 451)) {
            val hh = Fake { HttpResponse(code, "") }
            val cfg = sampleConfig(sources = listOf("hh"), includeRemote = false)
            val out = MultiSearch(cfg, hh, hh, sleeper = {}, now = { now }).run(emptySet(), false)
            assertTrue(out.warning!!.contains("попробуйте с VPN")); assertTrue(out.warning!!.contains("HTTP $code"))
            assertEquals(1, hh.urls.size)
            assertEquals(1, out.sourceNotes.size)
        }
    }

    @Test fun otherSourcesContinueWhenHhRefuses() {
        val gj = """{"data":[{"id":"g1","position":"Junior Python-разработчик","company":{"name":"ООО А"},"jobFormat":{"remote":true},"sortOrder":"20261206"}]}"""
        val hh = Fake { HttpResponse(302, "") }
        val other = Fake { HttpResponse(200, gj) }
        val out = MultiSearch(sampleConfig(sources = listOf("hh", "geekjob"), keywords = listOf("python")), other, hh, sleeper = {}, now = { now }).run(emptySet(), false)
        assertEquals(listOf("geekjob:g1"), out.items.map { it.id })
        assertTrue(out.warning!!.contains("VPN"))
    }

    @Test fun telegramUnreachableSkipsRemainingChannels() {
        val tg = Fake { throw java.net.ConnectException("Failed to connect to t.me/2001:67c:4e8:f004::9:443") }
        val sleeps = mutableListOf<Long>()
        val cfg = sampleConfig(sources = listOf("telegram"), tgChannels = (1..13).map { "channel_$it" })
        val out = MultiSearch(cfg, tg, tg, sleeper = { sleeps += it }, now = { now }).run(emptySet(), false)
        assertEquals(2, tg.urls.size)                    // 2 попытки первого канала, остальные 12 не опрашивались
        assertEquals(listOf(3000L), sleeps.filter { it >= 3000 })
        assertTrue(out.warning!!.contains("Telegram недоступен без VPN"))
        assertEquals(0, out.networkSkipped)
    }

    @Test fun unreachableAfterSuccessIsOnlyRequestSkip() {
        var n = 0
        val f = Fake { if (n++ == 0) HttpResponse(200, """{"data":[]}""") else throw java.net.ConnectException("x") }
        val out = MultiSearch(sampleConfig(sources = listOf("geekjob"), keywords = listOf("a", "b", "c")), f, f, sleeper = {}, now = { now }).run(emptySet(), false)
        assertEquals(1 + 3 + 3, f.urls.size)             // «b» и «c» — по 3 попытки (источник уже отвечал)
        assertEquals(2, out.networkSkipped)
    }

    @Test fun certProblemFailsFastWithoutRetries() {
        val f = Fake { throw javax.net.ssl.SSLHandshakeException("java.security.cert.CertPathValidatorException: Trust anchor for certification path not found.") }
        val out = MultiSearch(sampleConfig(sources = listOf("geekjob"), keywords = listOf("a", "b", "c")), f, f, sleeper = {}, now = { now }).run(emptySet(), false)
        assertEquals(1, f.urls.size)
        assertTrue(out.warning!!.contains("сертификат")); assertEquals(0, out.networkSkipped)
    }

    @Test fun hhUnreachableStopsHhOnly() {
        val hh = Fake { throw java.net.ConnectException("no route") }
        val out = MultiSearch(sampleConfig(sources = listOf("hh")), hh, hh, sleeper = {}, now = { now }).run(emptySet(), false)
        assertEquals(2, hh.urls.size)
        assertTrue(out.warning!!.contains("hh.ru недоступен"))
    }

    @Test fun trudvsemRequestCap() {
        val reqs = TrudvsemSource().requests(cfg, now)
        assertTrue(reqs.size > 8)
        val f = Fake { HttpResponse(200, """{"results":{"vacancies":[]}}""") }
        MultiSearch(sampleConfig(sources = listOf("trudvsem")), f, f, sleeper = {}, now = { now }).run(emptySet(), false)
        assertEquals(8, f.urls.size)
    }

    @Test fun globalSignRootR46ChainsToIntermediate() {
        fun cert(res: String) = java.security.cert.CertificateFactory.getInstance("X.509")
            .generateCertificate(javaClass.classLoader!!.getResourceAsStream(res)!!) as java.security.cert.X509Certificate
        val root = java.io.File("src/main/res/raw/globalsign_root_r46.pem").inputStream().use {
            java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(it) as java.security.cert.X509Certificate }
        val inter = cert("globalsign_gcc_r46_alphassl_ca_2025.pem")
        assertEquals(root.subjectX500Principal, root.issuerX500Principal)           // самоподписанный корень
        assertTrue(root.subjectX500Principal.name.contains("GlobalSign Root R46"))
        root.verify(root.publicKey)
        inter.verify(root.publicKey)                                                  // промежуточный подписан этим корнем
        assertEquals(root.subjectX500Principal, inter.issuerX500Principal)
        root.checkValidity(java.util.Date.from(java.time.Instant.parse("2026-12-07T12:00:00Z")))
        // Проверка пути как в Android: якорь — только наш корень
        val anchors = setOf(java.security.cert.TrustAnchor(root, null))
        val path = java.security.cert.CertificateFactory.getInstance("X.509").generateCertPath(listOf(inter))
        val params = java.security.cert.PKIXParameters(anchors).apply { isRevocationEnabled = false; date = java.util.Date.from(java.time.Instant.parse("2026-12-07T12:00:00Z")) }
        java.security.cert.CertPathValidator.getInstance("PKIX").validate(path, params)
        val cfgXml = java.io.File("src/main/res/xml/network_security_config.xml").readText()
        assertTrue(cfgXml.contains("@raw/globalsign_root_r46") && cfgXml.contains("src=\"system\""))
        assertTrue(java.io.File("src/main/AndroidManifest.xml").readText().contains("@xml/network_security_config"))
    }

    @Test fun experienceFromTitleWhenSiteSilent() {
        assertEquals("noExperience", Classifier.experienceFromTitle("Сборщик заказов (стажер)"))
        assertEquals("noExperience", Classifier.experienceFromTitle("Ученик водителя трамвая"))
        assertEquals("noExperience", Classifier.experienceFromTitle("Intern frontend"))
        assertNull(Classifier.experienceFromTitle("Сборщик заказов"))
        assertNull(Classifier.experienceFromTitle("Старший менеджер"))
        val json = """<script type="application/ld+json">{"@context":"https://schema.org","@type":"JobPosting","title":"Сборщик заказов (стажер)","url":"https://www.rabota.ru/vacancy/54482505/",
            "datePosted":"2026-12-06T09:34:45.000Z","hiringOrganization":{"name":"Премьер"},"description":"Работа на складе"}</script>"""
        val v = RabotaSource().parse(json, SourceRequest("u", "l", mapOf("host" to "spb.rabota.ru")), cfg, now).single()
        assertEquals("noExperience", v.experienceId)
        // без подсказок остаётся осознанное допущение «1–3 года», с понятной подписью
        val v2 = RabotaSource().parse(json.replace(" (стажер)", ""), SourceRequest("u", "l", mapOf("host" to "spb.rabota.ru")), cfg, now).single()
        assertEquals("between1And3", v2.experienceId); assertTrue(v2.experienceName.contains("не указан"))
        // описание с «опыт от 3 лет» перебивает допущение
        val v3 = RabotaSource().parse(json.replace("Работа на складе", "Опыт работы от 3 лет"), SourceRequest("u", "l", mapOf("host" to "spb.rabota.ru")), cfg, now).single()
        assertEquals("between3And6", v3.experienceId)
    }

    @Test fun superjobFollowsOnlyRelevantNamedCards() {
        val html = """<script type="application/ld+json">{"@type":"ItemList","itemListElement":[{"@type":"ListItem","position":1,"url":"https://spb.superjob.ru/vakansii/mod-developer-52187149.html"}]}</script>
            <div class="f-test-vacancy-item-52187149"><a href="https://spb.superjob.ru/vakansii/mod-developer-52187149.html">Mod Developer (Python &amp; React)</a></div>
            <div class="f-test-vacancy-item-52276453"><a href="https://spb.superjob.ru/vakansii/mladshij-buhgalter-52276453.html">Младший бухгалтер</a></div>
            <div class="f-test-vacancy-item-52201984"><a href="/vakansii/junior-python-52201984.html">Junior Python-разработчик</a></div>
            <a href="/vakansii/junior-python-developer.html">Junior Python developer</a>"""
        val fu = SuperJobSource().followUps(html, SourceRequest("u", "l", mapOf("host" to "spb")), cfg)
        assertEquals(listOf("https://www.superjob.ru/vakansii/mod-developer-52187149.html", "https://www.superjob.ru/vakansii/junior-python-52201984.html"), fu.map { it.url })
    }
}
