package ru.vacancyfinder.app

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.net.URLEncoder
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** Список поддерживаемых сайтов: id, название, пояснение для экрана настроек. */
object SourceCatalog {
    data class Info(val id: String, val title: String, val note: String)

    val ALL = listOf(
        Info("hh", "hh.ru", "Разделы и запросы с синтаксисом hh.ru, пауза из настроек (не меньше 3 с)."),
        Info("habr", "Habr Career", "Публичная выдача career.habr.com: уровни Intern и Junior по ключевым словам."),
        Info("getmatch", "Getmatch", "Открытый JSON getmatch.ru: последние 300 вакансий, отбор на телефоне."),
        Info("geekjob", "GeekJob", "Открытый JSON geekjob.ru по ключевым словам."),
        Info("trudvsem", "Труд всем", "Открытое API портала «Работа России» (opendata.trudvsem.ru)."),
        Info("rabota", "rabota.ru", "Публичная выдача rabota.ru (разметка schema.org). Бывает 403 — тогда источник пропускается."),
        Info("superjob", "SuperJob", "Публичная выдача superjob.ru. Часто просит «Вы не робот?» — тогда источник пропускается без обхода."),
        Info("youngjunior", "Young&Junior", "youngjunior.ru — вакансии для джунов и стажёров: разделы JavaScript, Backend, Fullstack, Python, DevOps, AI и другие по ключевым словам."),
        Info("careerspace", "Careerspace", "Открытый JSON careerspace.app: IT-вакансии и стажировки (последние 100)."),
        Info("remotejob", "remote-job.ru", "Удалённая работа по ключевым словам (без опыта и 1–3 года); дата берётся со страницы вакансии, не больше 20 страниц за поиск."),
        Info("hirehi", "HireHi", "hirehi.ru — Junior и стажировки в разработке и DevOps/администрировании (в т. ч. зарубежные — отбор по региону и удалёнке)."),
        Info("yandex", "Яндекс (карьера)", "Открытый JSON yandex.ru/jobs: вакансии уровней «стажёр» и «junior»."),
        Info("vk", "VK (карьера)", "Открытый JSON team.vk.company: все открытые вакансии VK. Дату сайт не показывает — вакансия считается открытой сейчас."),
        Info("avito", "Авито (карьера)", "Список вакансий career.avito.com. Дату сайт не показывает — вакансия считается открытой сейчас."),
        Info("telegram", "Telegram-каналы", "Публичные каналы через t.me/s/…: вход в Telegram не нужен."),
    )
    /** Источники версий 1.0–1.3: всё, чего нет в этом списке, при обновлении включается автоматически (один раз). */
    val V13 = setOf("hh", "habr", "getmatch", "geekjob", "trudvsem", "rabota", "superjob", "telegram")
    val IDS: Set<String> = ALL.map { it.id }.toSet()
    val DEFAULT_ON: List<String> = ALL.map { it.id }
    val KEYWORD_SOURCES = setOf("habr", "geekjob", "trudvsem", "rabota", "superjob", "remotejob")
    fun title(id: String): String = ALL.firstOrNull { it.id == id }?.title ?: id

    /**
     * Сохранённый список источников + источники, которых не было в известном на момент сохранения списке
     * (known; у настроек до 1.4 его нет — тогда V13). Так новые сайты включаются у тех, кто обновился,
     * но выключенные пользователем позже не включаются снова.
     */
    fun migrate(saved: List<String>, known: Collection<String>?): List<String> {
        val k = known?.toSet() ?: V13
        val added = ALL.map { it.id }.filter { it !in k && it != "telegram" }
        return (saved.filter { it in IDS } + added).distinct()
    }
}

/** Один HTTP-запрос к источнику. extra — служебные пометки (например, страница вакансии). */
data class SourceRequest(val url: String, val label: String, val extra: Map<String, String> = emptyMap())

/** Пропустить только этот запрос (например, Telegram-канал не найден). */
class RequestSkip(message: String) : Exception(message)

/** Сайт недоступен целиком (нет соединения / ошибка сертификата): пропускаем источник, не тратя время на остальные запросы. */
class SourceUnreachable(message: String) : Exception(message)

abstract class Source(val id: String) {
    val title: String get() = SourceCatalog.title(id)
    open val delayMs: Long = 1_000
    /** Сколько страниц вакансий (второй шаг) можно открыть за поиск. */
    open val maxFollowUps: Int = 0
    /** Максимум запросов за поиск (медленные API). */
    open val maxRequests: Int = Int.MAX_VALUE
    /** Сайт не показывает дату публикации (страницы вакансий компаний): вакансия считается открытой сейчас. */
    open val undated: Boolean = false
    /** Текст, если до сайта не удалось достучаться (в сводке по источникам). */
    open val unreachableNote: String get() = "$title недоступен (нет соединения) — источник пропущен."

    abstract fun requests(c: AppConfig, now: OffsetDateTime): List<SourceRequest>
    abstract fun parse(body: String, req: SourceRequest, c: AppConfig, now: OffsetDateTime): List<Vacancy>
    open fun followUps(body: String, req: SourceRequest, c: AppConfig): List<SourceRequest> = emptyList()

    /** Ответ сайта: блок/лимит/проверка → SourceBlocked (источник пропускается целиком). */
    open fun check(code: Int, body: String) {
        if (code in setOf(401, 403, 429, 451)) throw SourceBlocked("$title: ответ $code — доступ ограничен или лимит запросов, источник пропущен.")
        if (code == 404) throw RequestSkip("$title: страница не найдена (404)")
        if (code in 300..399) throw SourceBlocked("$title: перенаправление (HTTP $code) — похоже, нужен вход или проверка, источник пропущен.")
        if (code != 200) throw SourceBlocked("$title: HTTP $code — источник пропущен.")
        if (ROBOT.containsMatchIn(body.take(300_000)))
            throw SourceBlocked("$title: проверка «Вы не робот?»/CAPTCHA — источник пропущен без обхода.")
    }

    companion object {
        val ROBOT = Regex("вы точно не робот|подтвердите, что вы не робот|are you sure you.re not a robot|smartcaptcha|captcha-form|ddos-guard|checking your browser", RegexOption.IGNORE_CASE)
        fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
    }
}

/** Общие помощники для разных сайтов. */
object Geo {
    private val SPB = Regex("петербург|(^|\\s)спб(\\s|$)|(^|\\s)spb(\\s|$)|saint petersburg|st petersburg|питер")
    private val REMOTE = Regex("удал[её]н|удаленк|remote|дистанцион|из любой точки|из любого города", RegexOption.IGNORE_CASE)

    fun spbConfig(c: AppConfig) = c.areaId == "2" || Classifier.norm(c.cityName).contains("санкт петербург")

    fun isHome(text: String?, c: AppConfig): Boolean {
        val t = Classifier.norm(text)
        if (t.isEmpty()) return false
        val city = Classifier.norm(c.cityName)
        if (city.isNotEmpty() && t.contains(city)) return true
        return spbConfig(c) && SPB.containsMatchIn(t)
    }

    fun isRemote(text: String?): Boolean = REMOTE.containsMatchIn(text ?: "")
}

internal fun stripTags(html: String?): String =
    Parser.unescapeEntities((html ?: "").replace(Regex("(?i)<br\\s*/?>|</p>|</li>|</div>"), "\n").replace(Regex("<[^>]+>"), " "), false)
        .replace(Regex("[ \\t\\u00A0]+"), " ").replace(Regex("\\n\\s*\\n+"), "\n").trim()

/** Сборка Vacancy для сайтов, кроме hh.ru: регион, удалёнка и опыт в общих терминах. */
internal fun buildVacancy(
    c: AppConfig, source: String, id: String, title: String, employer: String?, link: String,
    home: Boolean, remote: Boolean, place: String, experience: String?, experienceName: String?,
    publishedAt: String?, salary: String?, levelJunior: Boolean = false,
): Vacancy {
    val titleExp = if (experience == null) Classifier.experienceFromTitle(title) else null
    val (exp, expName) = when {
        experience != null -> experience to (experienceName ?: EXPERIENCE_NAMES[experience] ?: experience)
        titleExp != null -> titleExp to "${EXPERIENCE_NAMES[titleExp]} (по названию вакансии)"
        c.unknownExperience -> "between1And3" to "опыт не указан (считается 1–3 года)"
        else -> null to "опыт не указан"
    }
    return Vacancy(
        id = id, name = title.trim(), employerName = employer?.trim()?.ifEmpty { null },
        areaId = if (home) c.areaId else null, areaName = place.trim(),
        experienceId = exp, experienceName = expName, salary = null,
        salaryDisplay = salary?.trim()?.ifEmpty { null } ?: "не указана",
        scheduleId = if (remote) "remote" else null, workFormats = if (remote) listOf("REMOTE") else emptyList(),
        publishedAt = publishedAt, source = source, link = link, levelJunior = levelJunior,
    )
}

internal fun years(n: Int): String = when {
    n <= 0 -> "noExperience"; n < 3 -> "between1And3"; n < 6 -> "between3And6"; else -> "moreThan6"
}

internal fun JSONObject.str(key: String): String = if (has(key) && !isNull(key)) opt(key).toString() else ""

internal fun money(from: Any?, to: Any?, cur: String): String {
    fun n(x: Any?): Long? = when (x) { is Number -> x.toLong(); is String -> x.toDoubleOrNull()?.toLong(); else -> null }
    fun f(v: Long) = String.format(java.util.Locale.US, "%,d", v).replace(',', ' ')
    val lo = n(from)?.takeIf { it > 0 }; val hi = n(to)?.takeIf { it > 0 }
    val c = when (cur.uppercase()) { "RUB", "RUR", "" -> "₽"; "USD" -> "$"; "EUR" -> "€"; else -> cur }
    return when {
        lo != null && hi != null -> "${f(lo)}–${f(hi)} $c"
        lo != null -> "от ${f(lo)} $c"
        hi != null -> "до ${f(hi)} $c"
        else -> ""
    }
}

// ---------------------------------------------------------------- Habr Career
class HabrSource : Source("habr") {
    override fun requests(c: AppConfig, now: OffsetDateTime) = c.effectiveKeywords().flatMap { kw ->
        listOf(1 to "Intern", 3 to "Junior").map { (qid, lvl) ->
            SourceRequest("https://career.habr.com/vacancies?q=${enc(kw)}&qid=$qid&type=all&sort=date", "«$kw», $lvl")
        }
    }

    override fun parse(body: String, req: SourceRequest, c: AppConfig, now: OffsetDateTime): List<Vacancy> {
        val doc = Jsoup.parse(body)
        return doc.select("div.vacancy-card").mapNotNull { card ->
            val a = card.selectFirst("a.vacancy-card__title-link") ?: return@mapNotNull null
            val vid = Regex("/vacancies/(\\d+)").find(a.attr("href"))?.groupValues?.get(1) ?: return@mapNotNull null
            val company = card.select(".vacancy-card__company-title, .vacancy-card__company a.link-comp")
                .map { it.text().trim() }.firstOrNull { it.isNotEmpty() }
            val chips = card.select(".vacancy-card__meta .chip-with-icon__text").map { it.text().trim() }
            val grade = chips.firstOrNull { it in GRADES }
            val remote = chips.any { Geo.isRemote(it) }
            val places = chips.filter { it != grade && !Geo.isRemote(it) }
            val (exp, expName) = when (grade) {
                "Intern" -> "noExperience" to "Intern (стажёр)"
                "Junior" -> "between1And3" to "Junior"
                "Middle" -> "between3And6" to "Middle"
                "Senior", "Lead" -> "moreThan6" to grade
                else -> null to null
            }
            buildVacancy(c, id, vid, a.text(), company, "https://career.habr.com/vacancies/$vid",
                home = places.any { Geo.isHome(it, c) }, remote = remote, place = places.joinToString(", "),
                experience = exp, experienceName = expName,
                publishedAt = card.selectFirst("time[datetime]")?.attr("datetime"),
                salary = card.selectFirst(".basic-salary")?.text(), levelJunior = grade == "Junior")
        }
    }

    companion object { val GRADES = setOf("Intern", "Junior", "Middle", "Senior", "Lead") }
}

// ---------------------------------------------------------------- Getmatch
class GetmatchSource : Source("getmatch") {
    override fun requests(c: AppConfig, now: OffsetDateTime) = listOf(0, 100, 200).map { off ->
        SourceRequest("https://getmatch.ru/api/offers?pa=all&limit=100&offset=$off", "последние вакансии ${off + 1}–${off + 100}")
    }

    override fun parse(body: String, req: SourceRequest, c: AppConfig, now: OffsetDateTime): List<Vacancy> {
        val root = try { JSONObject(body) } catch (e: Exception) { throw SourceBlocked("$title: ответ не JSON — источник пропущен.") }
        val arr = root.optJSONArray("offers") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.filter { it.optBoolean("is_active", true) }.map { o ->
            val locs = o.optJSONArray("location_requirements") ?: JSONArray()
            val formats = (0 until locs.length()).mapNotNull { locs.optJSONObject(it) }
            val remote = formats.any { it.optString("format") == "remote" }
            val cities = formats.filter { !it.optBoolean("exclude", false) }.map { it.optString("city", "") }.filter { it.isNotEmpty() && it != "null" }
            val desc = stripTags(o.optString("offer_description", ""))
            val title = o.optString("position")
            val salary = if (o.optBoolean("salary_hidden", false)) "" else
                money(o.opt("salary_display_from"), o.opt("salary_display_to"), o.str("salary_currency"))
            buildVacancy(c, id, o.str("id"), title, o.optJSONObject("company")?.str("name"),
                "https://getmatch.ru" + o.optString("url", "/vacancies/" + o.str("id")),
                home = cities.any { Geo.isHome(it, c) }, remote = remote,
                place = cities.distinct().joinToString(", ") + if (cities.isEmpty() && !remote) "не указан" else "",
                experience = Classifier.experienceFromText("$title\n$desc"), experienceName = null,
                publishedAt = o.str("published_at").ifEmpty { null }, salary = salary)
        }
    }
}

// ---------------------------------------------------------------- GeekJob
class GeekJobSource : Source("geekjob") {
    override fun requests(c: AppConfig, now: OffsetDateTime) = c.effectiveKeywords().map { kw ->
        SourceRequest("https://geekjob.ru/json/find/vacancy?qs=${enc(kw)}&page=1", "«$kw»")
    }

    override fun parse(body: String, req: SourceRequest, c: AppConfig, now: OffsetDateTime): List<Vacancy> {
        val root = try { JSONObject(body) } catch (e: Exception) { throw SourceBlocked("$title: ответ не JSON — источник пропущен.") }
        val arr = root.optJSONArray("data") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map { o ->
            val city = o.str("city")
            val remote = o.optJSONObject("jobFormat")?.optBoolean("remote", false) == true
            val title = o.optString("position")
            buildVacancy(c, id, o.str("id"), title, o.optJSONObject("company")?.str("name"), "https://geekjob.ru/vacancy/${o.str("id")}",
                home = Geo.isHome(city, c), remote = remote, place = city,
                experience = Classifier.experienceFromText(title), experienceName = null,
                publishedAt = date(o, now), salary = o.str("salary"))
        }
    }

    /** sortOrder = ГГГГММДД; иначе «24 ноября» из log.modify (год — ближайший прошедший). */
    fun date(o: JSONObject, now: OffsetDateTime): String? {
        val so = o.str("sortOrder")
        if (Regex("\\d{8}").matches(so)) return try { LocalDate.parse(so, DateTimeFormatter.BASIC_ISO_DATE).toString() } catch (e: Exception) { null }
        val m = Regex("(\\d{1,2})\\s+(\\p{L}+)").find(o.optJSONObject("log")?.str("modify") ?: "") ?: return null
        val month = MONTHS.indexOfFirst { m.groupValues[2].lowercase().startsWith(it) } + 1
        if (month <= 0) return null
        var d = try { LocalDate.of(now.year, month, m.groupValues[1].toInt()) } catch (e: Exception) { return null }
        if (d.isAfter(now.toLocalDate())) d = d.minusYears(1)
        return d.toString()
    }

    companion object { val MONTHS = listOf("янв", "фев", "мар", "апр", "мая", "июн", "июл", "авг", "сен", "окт", "ноя", "дек") }
}

// ---------------------------------------------------------------- Труд всем
class TrudvsemSource : Source("trudvsem") {
    /** Сервер отвечает ~10 с на запрос: берём первые 8 ключевых слов, остальные пропускаем. */
    override val maxRequests = 8
    override fun requests(c: AppConfig, now: OffsetDateTime): List<SourceRequest> {
        val from = now.minusDays(c.days.toLong()).withOffsetSameInstant(ZoneOffset.UTC).toLocalDate()
        val base = "https://opendata.trudvsem.ru/api/v1/vacancies"
        return c.effectiveKeywords().flatMap { kw ->
            val q = "?text=${enc(kw)}&modifiedFrom=${from}T00:00:00Z&limit=100&offset=0"
            buildList {
                if (Geo.spbConfig(c)) add(SourceRequest("$base/region/7800000000000$q", "«$kw», Санкт-Петербург"))
                // Удалёнку «Труд всем» почти не помечает, поэтому вся Россия — только если регион не СПб.
                if (!Geo.spbConfig(c)) add(SourceRequest("$base$q", "«$kw», вся Россия"))
            }
        }
    }

    override fun parse(body: String, req: SourceRequest, c: AppConfig, now: OffsetDateTime): List<Vacancy> {
        val root = try { JSONObject(body) } catch (e: Exception) { throw SourceBlocked("$title: ответ не JSON — источник пропущен.") }
        val arr = root.optJSONObject("results")?.optJSONArray("vacancies") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optJSONObject("vacancy") }.map { v ->
            val region = v.optJSONObject("region")
            val addr = v.optJSONObject("addresses")?.optJSONArray("address")?.optJSONObject(0)?.str("location") ?: ""
            val title = v.str("job-name")
            val home = if (Geo.spbConfig(c)) region?.str("region_code")?.startsWith("78") == true
                else Geo.isHome("${region?.str("name")} $addr", c)
            val req2 = v.optJSONObject("requirement")
            val years = if (req2 != null && req2.has("experience") && !req2.isNull("experience")) req2.optInt("experience", -1) else -1
            val exp = if (years >= 0) years(years) else Classifier.experienceFromText(v.str("requirements"))
            val expName = when { years == 0 -> "Без опыта"; years > 0 -> "Опыт от $years ${if (years in 2..4) "лет" else if (years == 1) "года" else "лет"}"; else -> null }
            buildVacancy(c, id, v.str("id"), title, v.optJSONObject("company")?.str("name"), v.str("vac_url"),
                home = home, remote = Geo.isRemote("${v.str("schedule")} $title"),
                place = region?.str("name") ?: "", experience = exp, experienceName = expName,
                publishedAt = v.str("date_modify").ifEmpty { v.str("creation-date") }.ifEmpty { null },
                salary = v.str("salary").let { if (it.isNotEmpty() && !it.contains("₽") && !it.contains("руб")) "$it ₽" else it })
        }
    }
}

// ---------------------------------------------------------------- schema.org JobPosting (rabota.ru, SuperJob)
object JobPostingParser {
    private const val MARK = "\"@type\":\"JobPosting\""

    /** Все объекты JobPosting со страницы: из script ld+json и из встроенного JSON. */
    fun extract(html: String): List<JSONObject> {
        val out = mutableListOf<JSONObject>()
        val seen = HashSet<String>()
        fun walk(x: Any?) {
            when (x) {
                is JSONArray -> for (i in 0 until x.length()) walk(x.opt(i))
                is JSONObject -> {
                    if (x.optString("@type") == "JobPosting") { if (seen.add(x.optString("url", x.toString().take(200)))) out.add(x) }
                    else x.keys().forEach { walk(x.opt(it)) }
                }
            }
        }
        for (s in Jsoup.parse(html).select("script[type=application/ld+json]")) {
            try { walk(JSONTokener(s.data().trim()).nextValue()) } catch (_: Exception) { }
        }
        var i = html.indexOf(MARK)
        while (i >= 0) {
            val start = html.lastIndexOf('{', i)
            if (start >= 0) try { walk(JSONTokener(html.substring(start)).nextValue()) } catch (_: Exception) { }
            i = html.indexOf(MARK, i + MARK.length)
        }
        return out
    }

    fun toVacancy(jp: JSONObject, c: AppConfig, source: String, idRegex: Regex, defaultHome: Boolean): Vacancy? {
        val url = jp.str("url").ifEmpty { return null }
        val id = idRegex.find(url)?.groupValues?.get(1) ?: url
        val title = jp.str("title").ifEmpty { return null }
        val desc = stripTags(jp.str("description"))
        val org = jp.optJSONObject("hiringOrganization")?.str("name") ?: jp.str("hiringOrganization")
        val loc = jp.opt("jobLocation").let { if (it is JSONArray) it.optJSONObject(0) else it as? JSONObject }
        val address = loc?.optJSONObject("address")
        val locality = listOfNotNull(address?.str("addressLocality"), address?.str("addressRegion")).filter { it.isNotEmpty() }.joinToString(", ")
        val remote = jp.str("jobLocationType").contains("TELECOMMUTE", true) || Geo.isRemote(title) || Geo.isRemote(desc.take(400))
        val home = if (locality.isNotEmpty()) Geo.isHome(locality, c) else defaultHome
        val sal = (jp.optJSONObject("baseSalary") ?: jp.optJSONObject("estimatedSalary"))?.let { s ->
            val v = s.optJSONObject("value")
            val lo = s.opt("minValue") ?: v?.opt("minValue") ?: v?.opt("value")
            val hi = s.opt("maxValue") ?: v?.opt("maxValue")
            money(lo, hi, s.str("currency"))
        } ?: ""
        val expReq = jp.opt("experienceRequirements")
        val months = (expReq as? JSONObject)?.optInt("monthsOfExperience", -1) ?: -1
        val exp = when {
            months >= 0 -> years(months / 12)
            expReq is String -> Classifier.experienceFromText(expReq) ?: Classifier.experienceFromText(desc)
            else -> Classifier.experienceFromText(desc)
        }
        return buildVacancy(c, source, id, title, org, url, home = home, remote = remote,
            place = locality.ifEmpty { if (defaultHome) c.cityName else "" }, experience = exp, experienceName = null,
            publishedAt = jp.str("datePosted").ifEmpty { null }, salary = sal)
    }
}

class RabotaSource : Source("rabota") {
    override fun requests(c: AppConfig, now: OffsetDateTime): List<SourceRequest> {
        val host = if (Geo.spbConfig(c)) "spb.rabota.ru" else "www.rabota.ru"
        return c.effectiveKeywords().map { kw -> SourceRequest("https://$host/vacancy/?query=${enc(kw)}&sort=date", "«$kw»", mapOf("host" to host)) }
    }

    override fun parse(body: String, req: SourceRequest, c: AppConfig, now: OffsetDateTime): List<Vacancy> =
        JobPostingParser.extract(body).mapNotNull {
            JobPostingParser.toVacancy(it, c, id, Regex("/vacancy/(\\d+)"), defaultHome = req.extra["host"] == "spb.rabota.ru")
        }
}

class SuperJobSource : Source("superjob") {
    override val maxFollowUps = 25

    override fun requests(c: AppConfig, now: OffsetDateTime): List<SourceRequest> {
        val host = if (Geo.spbConfig(c)) "spb" else "russia"
        return c.effectiveKeywords().map { kw -> SourceRequest("https://$host.superjob.ru/vacancy/search/?keywords=${enc(kw)}", "«$kw»", mapOf("host" to host)) }
    }

    override fun parse(body: String, req: SourceRequest, c: AppConfig, now: OffsetDateTime): List<Vacancy> =
        JobPostingParser.extract(body).mapNotNull {
            JobPostingParser.toVacancy(it, c, id, Regex("-(\\d+)\\.html"), defaultHome = req.extra["host"] == "spb")
        }

    /**
     * В выдаче есть карточки с названиями (f-test-vacancy-item-ID) и ItemList только со ссылками.
     * Открываем страницы вакансий лишь для карточек с подходящим названием — иначе лимит уйдёт на «младшего бухгалтера».
     */
    override fun followUps(body: String, req: SourceRequest, c: AppConfig): List<SourceRequest> {
        if (req.extra["kind"] == "detail") return emptyList()
        val out = mutableListOf<SourceRequest>()
        val cardLink = Regex("/vakansii/[a-z0-9-]+-\\d+\\.html")
        val cards = Jsoup.parse(body).select("a[href]").toList().filter { cardLink.containsMatchIn(it.attr("href")) }
        val named = cards.filter { a -> a.parents().any { p -> p.classNames().any { it.startsWith("f-test-vacancy-item-") } } }
        if (named.isNotEmpty()) {
            for (a in named) {
                val name = a.text().trim()
                if (name.isEmpty() || !titleLooksRelevant(name, c)) continue
                val url = a.absUrl("href").ifEmpty { a.attr("href") }.replace(Regex("https://\\w+\\.superjob"), "https://www.superjob")
                    .let { if (it.startsWith("/")) "https://www.superjob.ru$it" else it }
                out.add(SourceRequest(url, "вакансия ${name.take(40)}", mapOf("kind" to "detail", "host" to (req.extra["host"] ?: ""))))
            }
            return out
        }
        fun walk(x: Any?) {
            when (x) {
                is JSONArray -> for (i in 0 until x.length()) walk(x.opt(i))
                is JSONObject -> {
                    if (x.optString("@type") == "ItemList") {
                        val items = x.optJSONArray("itemListElement") ?: JSONArray()
                        for (i in 0 until items.length()) {
                            val it = items.optJSONObject(i) ?: continue
                            val url = it.str("url").ifEmpty { it.optJSONObject("item")?.str("url") ?: "" }
                            if (url.isEmpty()) continue
                            val name = it.str("name").ifEmpty { it.optJSONObject("item")?.str("title") ?: "" }
                            if (name.isNotEmpty() && !titleLooksRelevant(name, c)) continue
                            out.add(SourceRequest(url.replace(Regex("https://\\w+\\.superjob"), "https://www.superjob"),
                                "вакансия ${name.ifEmpty { url.substringAfterLast('/') }.take(40)}", mapOf("kind" to "detail", "host" to (req.extra["host"] ?: ""))))
                        }
                    } else x.keys().forEach { walk(x.opt(it)) }
                }
            }
        }
        for (s in Jsoup.parse(body).select("script[type=application/ld+json]")) {
            try { walk(JSONTokener(s.data().trim()).nextValue()) } catch (_: Exception) { }
        }
        return out
    }

}

/** Название подходит под какой-нибудь раздел (без учёта опыта, региона и работодателя) — стоит открыть страницу вакансии. */
internal fun titleLooksRelevant(name: String, c: AppConfig): Boolean {
    val probe = Vacancy(id = "", name = name, employerName = "x", areaId = c.areaId, areaName = "", experienceId = "noExperience",
        experienceName = "", salary = null, salaryDisplay = null, scheduleId = "remote", workFormats = listOf("REMOTE"), publishedAt = null)
    return Classifier.decideByTerms(probe, c.copy(excludedEmployers = emptyList(), includeRemote = true)).first != null
}

// ---------------------------------------------------------------- Telegram
class TelegramSource : Source("telegram") {
    override val unreachableNote get() = "Telegram недоступен без VPN — включите VPN и повторите (остальные каналы не опрашивались)."
    /** Только включённые каналы (выключенные остаются в списке, но не опрашиваются). */
    override fun requests(c: AppConfig, now: OffsetDateTime) = c.enabledTgChannels().map { ch ->
        SourceRequest("https://t.me/s/$ch", "@$ch", mapOf("channel" to ch))
    }

    override fun check(code: Int, body: String) {
        if (code in 300..399 || code == 404) throw RequestSkip("канал не найден или закрыт (HTTP $code)")
        super.check(code, body)
    }

    override fun parse(body: String, req: SourceRequest, c: AppConfig, now: OffsetDateTime): List<Vacancy> {
        val ch = req.extra["channel"] ?: ""
        val doc = Jsoup.parse(body)
        val posts = doc.select(".tgme_widget_message[data-post]")
        if (posts.isEmpty() && doc.selectFirst(".tgme_channel_info") == null)
            throw RequestSkip("канал @$ch не найден, закрыт или без публичного просмотра")
        return posts.mapNotNull { p ->
            val textEl = p.selectFirst(".tgme_widget_message_text") ?: return@mapNotNull null
            val text = stripTags(textEl.html())
            parsePost(text, p.attr("data-post"), p.selectFirst(".tgme_widget_message_date time[datetime], time[datetime]")?.attr("datetime"), ch, c)
        }
    }

    fun parsePost(text: String, post: String, date: String?, ch: String, c: AppConfig): Vacancy? {
        if (text.length < 30) return null
        val lines = text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        fun field(vararg keys: String): String? {
            val re = Regex("^(?:[^\\p{L}]*)(?:${keys.joinToString("|")})\\s*[:：—–-]\\s*(.+)$", RegexOption.IGNORE_CASE)
            return lines.firstNotNullOfOrNull { re.find(it)?.groupValues?.get(1)?.trim() }?.take(140)
        }
        val title = field("должность", "вакансия", "позиция", "position", "vacancy", "role")
            ?: lines.map { cleanLine(it) }.firstOrNull { l -> l.count { it.isLetter() } >= 4 && !l.startsWith("http") }
            ?: return null
        val employer = field("компания", "company", "работодатель", "employer") ?: "Telegram @$ch"
        val salary = field("зарплата", "зп", "з/п", "оклад", "доход", "вилка", "salary")
            ?: lines.firstOrNull { Regex("₽|руб|\\$\\s?\\d|\\d\\s?\\$|€|usd", RegexOption.IGNORE_CASE).containsMatchIn(it) }?.take(80)
        val lower = Classifier.lower(text)
        val hashtags = Regex("#([\\p{L}\\p{N}_]+)").findAll(lower).map { it.groupValues[1] }.toSet()
        val junior = hashtags.any { it in setOf("junior", "джун", "джуниор", "jun") }
        val intern = hashtags.any { it.startsWith("стаж") || it.startsWith("intern") }
        val exp = Classifier.experienceFromText(text) ?: if (intern) "noExperience" else null
        val place = field("город", "локация", "location", "место работы", "офис") ?: ""
        return buildVacancy(c, id, post.replace('/', '_'), cleanLine(title).take(140), employer, "https://t.me/$post",
            home = Geo.isHome(place.ifEmpty { text.take(1500) }, c), remote = Geo.isRemote(text.take(2000)),
            place = place, experience = exp, experienceName = null, publishedAt = date, salary = salary, levelJunior = junior)
    }

    /** Убрать хэштеги, эмодзи и маркеры в начале строки. */
    private fun cleanLine(s: String): String = s.replace(Regex("#[\\p{L}\\p{N}_]+"), " ")
        .replace(Regex("^[^\\p{L}\\p{N}]+"), "").replace(Regex("\\s+"), " ").trim()
}

object Sources {
    fun all(): List<Source> = listOf(
        HabrSource(), GetmatchSource(), GeekJobSource(), TrudvsemSource(), RabotaSource(), SuperJobSource(),
        YoungJuniorSource(), CareerspaceSource(), RemoteJobSource(), HireHiSource(), YandexJobsSource(), VkJobsSource(), AvitoCareerSource(),
        TelegramSource(),
    )
}
