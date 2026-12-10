package ru.vacancyfinder.app

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup
import java.time.LocalDate
import java.time.OffsetDateTime

// Источники, добавленные в 1.4: Young&Junior, Careerspace, remote-job.ru, HireHi, Яндекс, VK, Авито (карьера).

private fun experienceByGrade(grade: String?): Pair<String?, String?> = when (grade?.lowercase()) {
    "intern", "internship", "стажёр", "стажер" -> "noExperience" to "Intern (стажёр)"
    "junior" -> "between1And3" to "Junior"
    "middle" -> "between3And6" to "Middle"
    "senior", "lead", "head", "chief" -> "moreThan6" to grade.replaceFirstChar { it.uppercase() }
    else -> null to null
}

private fun jsonOrBlocked(body: String, title: String): JSONObject =
    try { JSONObject(body) } catch (e: Exception) { throw SourceBlocked("$title: ответ не JSON — источник пропущен.") }

private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

// ---------------------------------------------------------------- Young&Junior
/** youngjunior.ru (Next.js): вакансии раздела лежат в данных страницы self.__next_f как JSON-объекты {"active":…}. */
class YoungJuniorSource : Source("youngjunior") {
    override fun requests(c: AppConfig, now: OffsetDateTime) = categories(c).map { cat ->
        SourceRequest("https://youngjunior.ru/$cat/jobs", "раздел $cat", mapOf("cat" to cat))
    }

    /** Базовые разделы под разработку, DevOps и AI + разделы по ключевым словам и запросам. */
    fun categories(c: AppConfig): List<String> {
        val text = Classifier.lower((c.effectiveKeywords() + c.sections.flatMap { it.queries }).joinToString(" "))
        val extra = EXTRA.filter { (re, _) -> re.containsMatchIn(text) }.map { it.second }
        return (BASE + extra).distinct()
    }

    override fun parse(body: String, req: SourceRequest, c: AppConfig, now: OffsetDateTime): List<Vacancy> {
        val cat = req.extra["cat"] ?: "python"
        val flight = flightData(body)
        if (flight.isEmpty()) throw SourceBlocked("$title: незнакомая разметка страницы — источник пропущен.")
        val out = LinkedHashMap<String, Vacancy>()
        var i = flight.indexOf(MARK)
        while (i >= 0) {
            val o = try { JSONTokener(flight.substring(i)).nextValue() as? JSONObject } catch (e: Exception) { null }
            if (o != null && o.has("id") && o.has("title") && o.optBoolean("active", true) && !o.optBoolean("archived", false)) {
                val v = toVacancy(o, cat, c)
                if (v != null) out.putIfAbsent(v.id, v)
            }
            i = flight.indexOf(MARK, i + MARK.length)
        }
        return out.values.toList()
    }

    private fun toVacancy(o: JSONObject, cat: String, c: AppConfig): Vacancy? {
        val vid = o.str("id").ifEmpty { return null }
        val title = o.str("title").ifEmpty { return null }
        val city = o.str("city")
        val remote = o.optBoolean("remote", false) || o.str("work_format") == "remote"
        val grade = if (o.optBoolean("internship", false)) "intern" else o.str("grade")
        val (exp, expName) = experienceByGrade(grade)
        val salary = o.str("salary").replace(Regex("\\bRU[RB]\\b"), "₽")
        val place = listOf(city, o.str("country")).filter { it.isNotEmpty() }.distinct().joinToString(", ")
        return buildVacancy(c, id, vid, title, o.optJSONObject("company")?.str("name"), "https://youngjunior.ru/$cat/jobs/$vid",
            home = Geo.isHome(city, c), remote = remote, place = place,
            experience = exp, experienceName = expName, publishedAt = o.str("date_publication").ifEmpty { null },
            salary = salary, levelJunior = grade == "junior")
    }

    companion object {
        private const val MARK = "{\"active\":"
        val BASE = listOf("javascript", "backend", "fullstack", "python", "devops", "ai-engineer")
        private fun rx(s: String) = Regex(s, RegexOption.IGNORE_CASE)
        val EXTRA = listOf(
            rx("(^|[^a-zа-я])java([^a-zа-я]|$)|kotlin") to "java",
            rx("golang|(^|[^a-zа-я])go([^a-zа-я]|$)") to "go",
            rx("php|laravel|symfony") to "php",
            rx("c#|\\.net|csharp|asp\\.net") to "csharp",
            rx("android|ios|swift|flutter|мобил|mobile") to "mobile",
            rx("(^|[^a-zа-я])qa([^a-zа-я]|$)|тестиров") to "qa",
            rx("аналитик|analyst|аналитика") to "analytics",
            rx("data|данных|machine learning") to "data",
            rx("product engineer|вайб|vibe|no-code|low-code|n8n|prompt|промпт") to "product-engineer",
        )

        /** Склеенные строки self.__next_f.push([1,"…"]) — данные страницы Next.js. */
        fun flightData(html: String): String {
            val sb = StringBuilder()
            for (s in Jsoup.parse(html).select("script")) {
                val d = s.data().trim()
                if (!d.startsWith("self.__next_f.push([1,")) continue
                val lit = d.removePrefix("self.__next_f.push([1,").removeSuffix(")").removeSuffix("]").trim()
                try { (JSONTokener(lit).nextValue() as? String)?.let { sb.append(it) } } catch (_: Exception) { }
            }
            return sb.toString()
        }
    }
}

// ---------------------------------------------------------------- Careerspace
/**
 * Открытый JSON careerspace.app/api/v2/jobs/filters (то же, что загружает сайт): 50 вакансий на ответ.
 * Даты публикации в списке нет, есть hidden_at — вакансия скрывается через 30 дней после публикации.
 */
class CareerspaceSource : Source("careerspace") {
    override fun requests(c: AppConfig, now: OffsetDateTime) = listOf(
        SourceRequest("$BASE&functions=8", "IT и разработка"),
        SourceRequest("$BASE&jobLevel=intern", "стажировки 1–50", mapOf("level" to "intern")),
        SourceRequest("$BASE&jobLevel=intern&skip=50", "стажировки 51–100", mapOf("level" to "intern")),
    )

    override fun parse(body: String, req: SourceRequest, c: AppConfig, now: OffsetDateTime): List<Vacancy> {
        val root = jsonOrBlocked(body, title)
        val jobs = root.optJSONArray("jobs") ?: throw SourceBlocked("$title: в ответе нет списка вакансий — источник пропущен.")
        return jobs.objects().filter { !it.optBoolean("is_archive", false) }.mapNotNull { o ->
            val vid = o.str("job_id").ifEmpty { return@mapNotNull null }
            val name = o.str("job_name").ifEmpty { return@mapNotNull null }
            val fa = o.optJSONArray("job_format")
            val formats = (0 until (fa?.length() ?: 0)).map { fa!!.optString(it) }
            val cities = o.optJSONObject("locations")?.optJSONArray("cities").objects().map { it.str("name") }.filter { it.isNotEmpty() }
            val intern = req.extra["level"] == "intern"
            buildVacancy(c, id, vid, name, o.optJSONObject("company")?.str("company_name"), "https://careerspace.app/job/$vid",
                home = cities.any { Geo.isHome(it, c) }, remote = "remote" in formats,
                place = cities.distinct().joinToString(", "),
                experience = if (intern) "noExperience" else null, experienceName = if (intern) "Стажировка" else null,
                publishedAt = published(o.str("hidden_at")),
                salary = money(o.opt("job_salary_from"), o.opt("job_salary_to"), o.str("job_salary_currency")))
        }
    }

    companion object {
        const val BASE = "https://careerspace.app/api/v2/jobs/filters?currencyCode=RUR"
        const val VISIBLE_DAYS = 30L
        fun published(hiddenAt: String): String? = try {
            OffsetDateTime.parse(hiddenAt).minusDays(VISIBLE_DAYS).toString()
        } catch (e: Exception) { null }
    }
}

// ---------------------------------------------------------------- remote-job.ru
/**
 * Выдача remote-job.ru (только удалёнка) по ключевым словам с фильтром опыта «без опыта» и «1–3 года».
 * В выдаче нет даты — открываем страницы вакансий с подходящим названием (как у SuperJob), не больше 20 за поиск.
 */
class RemoteJobSource : Source("remotejob") {
    override val maxFollowUps = 20
    override val maxRequests = 10

    override fun requests(c: AppConfig, now: OffsetDateTime) = c.effectiveKeywords().take(5).flatMap { kw ->
        listOf("0" to "без опыта", "1" to "1–3 года").map { (e, name) ->
            SourceRequest("https://remote-job.ru/search?search%5Bquery%5D=${enc(kw)}&experience=$e&page=1", "«$kw», $name", mapOf("exp" to e))
        }
    }

    data class Card(val id: String, val url: String, val title: String, val company: String, val salary: String)

    fun cards(body: String): List<Card> = Jsoup.parse(body, "https://remote-job.ru/").select("div.vacancy_item").mapNotNull { item ->
        val a = item.selectFirst("h2 a[href*=/vacancy/show/]") ?: return@mapNotNull null
        val url = a.absUrl("href").ifEmpty { return@mapNotNull null }
        val vid = Regex("/vacancy/show/(\\d+)").find(url)?.groupValues?.get(1) ?: return@mapNotNull null
        val company = item.select("h2 small a").map { it.text().trim() }.firstOrNull { it.isNotEmpty() } ?: ""
        Card(vid, url, cleanTitle(a.text()), company, item.selectFirst("h3")?.text()?.trim() ?: "")
    }

    override fun parse(body: String, req: SourceRequest, c: AppConfig, now: OffsetDateTime): List<Vacancy> {
        if (req.extra["kind"] != "detail") {
            if (!body.contains("vacancy_item") && !body.contains("Найдено"))
                throw SourceBlocked("$title: незнакомая разметка выдачи — источник пропущен.")
            return emptyList() // дата есть только на странице вакансии
        }
        val doc = Jsoup.parse(body)
        val name = req.extra["title"]?.ifEmpty { null } ?: cleanTitle(doc.selectFirst("h1")?.text() ?: return emptyList())
        val company = req.extra["company"]?.ifEmpty { null } ?: doc.selectFirst("h2.h4 a")?.text()?.trim()
        val date = doc.select("small").asSequence().mapNotNull { parseRuDate(it.text(), now) }.firstOrNull()
        val (exp, expName) = when (req.extra["exp"]) {
            "0" -> "noExperience" to "Без опыта"
            "1" -> "between1And3" to "От 1 года до 3 лет"
            else -> null to null
        }
        return listOf(buildVacancy(c, id, req.extra["id"] ?: req.url, name, company, req.url, home = false, remote = true,
            place = "", experience = exp, experienceName = expName, publishedAt = date, salary = req.extra["salary"]))
    }

    override fun followUps(body: String, req: SourceRequest, c: AppConfig): List<SourceRequest> {
        if (req.extra["kind"] == "detail") return emptyList()
        return cards(body).filter { titleLooksRelevant(it.title, c) }.map { k ->
            SourceRequest(k.url, "вакансия ${k.title.take(40)}", mapOf("kind" to "detail", "id" to k.id, "title" to k.title,
                "company" to k.company, "salary" to k.salary, "exp" to (req.extra["exp"] ?: "")))
        }
    }

    companion object {
        fun cleanTitle(s: String) = s.replace(Regex("\\s*\\(удал[её]нная работа\\)\\s*$", RegexOption.IGNORE_CASE), "").replace(Regex("\\s+"), " ").trim()
        private val MONTHS = listOf("январ", "феврал", "март", "апрел", "ма", "июн", "июл", "август", "сентябр", "октябр", "ноябр", "декабр")

        /** «8 декабря 2026», «сегодня», «вчера» → ГГГГ-ММ-ДД. */
        fun parseRuDate(text: String, now: OffsetDateTime): String? {
            val t = text.trim().lowercase()
            if (t == "сегодня") return now.toLocalDate().toString()
            if (t == "вчера") return now.toLocalDate().minusDays(1).toString()
            val m = Regex("^(\\d{1,2})\\s+(\\p{L}+)\\s+(\\d{4})$").find(t) ?: return null
            val word = m.groupValues[2]
            val month = MONTHS.indexOfFirst { p -> if (p == "ма") word == "мая" || word == "май" else word.startsWith(p) } + 1
            if (month <= 0) return null
            return try { LocalDate.of(m.groupValues[3].toInt(), month, m.groupValues[1].toInt()).toString() } catch (e: Exception) { null }
        }
    }
}

// ---------------------------------------------------------------- HireHi
/** hirehi.ru: на странице подборки JSON в script#__SSR_JOBS__, ссылки — в карточках a.job-card[data-id]. */
class HireHiSource : Source("hirehi") {
    override fun requests(c: AppConfig, now: OffsetDateTime) = PAGES.map { (path, label) ->
        SourceRequest("https://hirehi.ru/$path", label)
    }

    override fun parse(body: String, req: SourceRequest, c: AppConfig, now: OffsetDateTime): List<Vacancy> {
        val doc = Jsoup.parse(body, "https://hirehi.ru/")
        val data = doc.selectFirst("script#__SSR_JOBS__")?.data()?.trim()
            ?: throw SourceBlocked("$title: незнакомая разметка страницы — источник пропущен.")
        val root = jsonOrBlocked(data, title)
        val links = doc.select("a.job-card[data-id]").associate { it.attr("data-id") to it.absUrl("href") }
        return root.optJSONArray("jobs").objects().mapNotNull { o ->
            val vid = o.str("id").ifEmpty { return@mapNotNull null }
            val link = links[vid]?.ifEmpty { null } ?: return@mapNotNull null
            val format = o.str("format")
            val place = format.replace(Regex("^(удал[её]нно|офис|гибрид)\\s*", RegexOption.IGNORE_CASE), "").trim()
            val level = o.str("level")
            val (exp, expName) = experienceByGrade(level)
            val salary = o.str("salary_display").let { if (it.contains("не указан")) "" else it }
            buildVacancy(c, id, vid, o.str("title"), o.str("company"), link,
                home = Geo.isHome(format, c), remote = Geo.isRemote(format), place = place.ifEmpty { format },
                experience = exp, experienceName = expName, publishedAt = o.str("created_at").ifEmpty { null },
                salary = salary, levelJunior = level == "junior")
        }
    }

    companion object {
        val PAGES = listOf(
            "junior-development-jobs" to "Junior, разработка",
            "intern-development-jobs" to "стажировки, разработка",
            "remote-junior-development-jobs" to "Junior, разработка, удалённо",
            "junior-devops-jobs" to "Junior, DevOps и администрирование",
        )
    }
}

// ---------------------------------------------------------------- Яндекс
/** Открытый JSON yandex.ru/jobs/api/publications (его же загружает сайт): уровни intern и junior, по 40 на страницу. */
class YandexJobsSource : Source("yandex") {
    override val maxFollowUps = 4

    override fun requests(c: AppConfig, now: OffsetDateTime) = listOf("intern" to "стажёры", "junior" to "junior").map { (lvl, name) ->
        SourceRequest("https://yandex.ru/jobs/api/publications?pro_levels=$lvl&page_size=40", name, mapOf("level" to lvl, "page" to "1"))
    }

    override fun parse(body: String, req: SourceRequest, c: AppConfig, now: OffsetDateTime): List<Vacancy> {
        val root = jsonOrBlocked(body, title)
        val (exp, expName) = experienceByGrade(req.extra["level"])
        return root.optJSONArray("results").objects().mapNotNull { o ->
            val slug = o.str("publication_slug_url").ifEmpty { return@mapNotNull null }
            val vac = o.optJSONObject("vacancy") ?: JSONObject()
            val cities = vac.optJSONArray("cities").objects().map { it.str("name") }.filter { it.isNotEmpty() }
            val modes = vac.optJSONArray("work_modes").objects().map { it.str("slug") }
            val service = o.optJSONObject("public_service")?.str("name") ?: ""
            val employer = if (service.isEmpty() || service == "Общие сервисы Яндекса") "Яндекс" else "Яндекс ($service)"
            buildVacancy(c, id, o.str("id"), o.str("title"), employer, "https://yandex.ru/jobs/vacancies/$slug",
                home = cities.any { Geo.isHome(it, c) }, remote = "remote" in modes, place = cities.joinToString(", "),
                experience = exp, experienceName = expName, publishedAt = o.str("modified").ifEmpty { null },
                salary = null, levelJunior = req.extra["level"] == "junior")
        }
    }

    override fun followUps(body: String, req: SourceRequest, c: AppConfig): List<SourceRequest> {
        val next = try { JSONObject(body).str("next") } catch (e: Exception) { "" }
        val page = (req.extra["page"] ?: "1").toIntOrNull() ?: 1
        if (next.isEmpty() || page >= 3) return emptyList()
        val url = if (next.startsWith("http")) next.replace("http://", "https://") else "https://yandex.ru$next"
        return listOf(SourceRequest(url, "${req.label}, стр. ${page + 1}", req.extra + ("page" to "${page + 1}")))
    }
}

// ---------------------------------------------------------------- VK
/** Открытый JSON team.vk.company/career/api/v2/vacancies: все открытые вакансии VK, по 50 на страницу, без дат. */
class VkJobsSource : Source("vk") {
    override val undated = true
    override val maxFollowUps = 6

    override fun requests(c: AppConfig, now: OffsetDateTime) =
        listOf(SourceRequest("https://team.vk.company/career/api/v2/vacancies/?limit=50", "вакансии 1–50"))

    override fun parse(body: String, req: SourceRequest, c: AppConfig, now: OffsetDateTime): List<Vacancy> {
        val root = jsonOrBlocked(body, title)
        return root.optJSONArray("results").objects().mapNotNull { o ->
            val vid = o.str("id").ifEmpty { return@mapNotNull null }
            val town = o.optJSONObject("town")?.str("name") ?: ""
            val fmt = o.str("work_format")
            val remote = o.optBoolean("remote", false) || fmt.contains("дистанц", true) || fmt.contains("удал", true)
            val name = o.str("title")
            buildVacancy(c, id, vid, name, "VK", "https://team.vk.company/vacancy/$vid/",
                home = Geo.isHome(town, c), remote = remote, place = town,
                experience = Classifier.experienceFromText(name), experienceName = null, publishedAt = null, salary = null)
        }
    }

    override fun followUps(body: String, req: SourceRequest, c: AppConfig): List<SourceRequest> {
        val root = try { JSONObject(body) } catch (e: Exception) { return emptyList() }
        val next = root.str("next").ifEmpty { return emptyList() }.replace("http://", "https://")
        val off = Regex("offset=(\\d+)").find(next)?.groupValues?.get(1)?.toIntOrNull() ?: return emptyList()
        return listOf(SourceRequest(next, "вакансии ${off + 1}–${off + 50}"))
    }
}

// ---------------------------------------------------------------- Авито (карьера)
/** career.avito.com/vacancies/: все вакансии одной страницей (атрибуты data-vacancy-*), без дат. */
class AvitoCareerSource : Source("avito") {
    override val undated = true

    override fun requests(c: AppConfig, now: OffsetDateTime) = listOf(SourceRequest("https://career.avito.com/vacancies/", "все вакансии"))

    override fun parse(body: String, req: SourceRequest, c: AppConfig, now: OffsetDateTime): List<Vacancy> {
        val doc = Jsoup.parse(body, "https://career.avito.com/")
        val items = doc.select("div.vacancies-section__item[data-vacancy-id]")
        if (items.isEmpty()) throw SourceBlocked("$title: незнакомая разметка страницы — источник пропущен.")
        return items.mapNotNull { el ->
            val a = el.selectFirst("a.vacancies-section__item-name") ?: return@mapNotNull null
            val geo = el.attr("data-vacancy-geo").ifEmpty { el.selectFirst(".vacancies-section__item-cities")?.text() ?: "" }
            val format = el.selectFirst(".vacancies-section__item-format")?.text() ?: ""
            val remote = (el.attr("data-vacancy-remote") == "Да" && !format.contains("офис", true)) || format.contains("удал", true)
            val intern = el.attr("data-vacancy-intern") == "Да"
            val name = a.text().trim()
            buildVacancy(c, id, el.attr("data-vacancy-id"), name, "Авито", a.absUrl("href"),
                home = Geo.isHome(geo, c), remote = remote, place = geo,
                experience = if (intern) "noExperience" else Classifier.experienceFromText(name),
                experienceName = if (intern) "Стажировка" else null, publishedAt = null, salary = null)
        }
    }
}
