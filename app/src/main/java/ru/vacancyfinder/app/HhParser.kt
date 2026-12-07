package ru.vacancyfinder.app

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.ceil

/** Порт parse_html() и normalize_web() из hh_parser.py. */
object HhParser {
    val MSK: ZoneOffset = ZoneOffset.ofHours(3)

    // --- помощники "питоновской" истинности для org.json ---
    private fun get(o: JSONObject, key: String): Any? =
        if (!o.has(key) || o.isNull(key)) null else o.opt(key)

    private fun truthy(x: Any?): Boolean = when (x) {
        null -> false
        JSONObject.NULL -> false
        is String -> x.isNotEmpty()
        is Boolean -> x
        is Number -> x.toDouble() != 0.0
        is JSONObject -> x.length() > 0
        is JSONArray -> x.length() > 0
        else -> true
    }

    private fun first(o: JSONObject, vararg keys: String): Any? {
        for (k in keys) { val v = get(o, k); if (truthy(v)) return v }
        return null
    }

    private fun str(x: Any?): String = when (x) {
        null -> ""
        is Number -> if (x.toDouble() == Math.floor(x.toDouble())) x.toLong().toString() else x.toString()
        else -> x.toString()
    }

    /** experience(): код и название опыта по строке-коду, объекту или тексту карточки. */
    fun experience(value: Any?): Pair<String?, String> {
        var key: String?
        val text: String
        if (value is JSONObject) {
            key = first(value, "id", "code")?.let { str(it) }
            text = first(value, "name")?.let { str(it) } ?: EXPERIENCE_NAMES[key] ?: ""
        } else {
            key = value?.let { str(it) }
            text = EXPERIENCE_NAMES[key] ?: (if (truthy(value)) str(value) else "")
        }
        if (key !in EXPERIENCE_NAMES) {
            val lower = text.lowercase()
            key = when {
                Regex("без опыта|нет опыта").containsMatchIn(lower) -> "noExperience"
                Regex("1\\D{0,12}3|от 1 года").containsMatchIn(lower) -> "between1And3"
                Regex("3\\D{0,12}6").containsMatchIn(lower) -> "between3And6"
                Regex("более 6").containsMatchIn(lower) -> "moreThan6"
                else -> null
            }
        }
        return key to (text.ifEmpty { EXPERIENCE_NAMES[key] ?: "не указано" })
    }

    private fun isoFromEpoch(n: Double): String {
        val seconds = if (n > 1e11) n / 1000 else n
        val inst = Instant.ofEpochMilli((seconds * 1000).toLong())
        return inst.atOffset(MSK).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
    }

    private fun numberOrNull(x: Any?): Number? = when (x) {
        is Number -> x
        is String -> x.toDoubleOrNull()
        else -> null
    }

    /** normalize_web(): поля HH-Lux → внутренняя модель. */
    fun normalizeWeb(v: JSONObject, scope: Map<String, String>, config: AppConfig): Vacancy {
        // Регион
        val regionRaw = get(v, "area")
        var areaId: String? = null
        var areaName = ""
        if (regionRaw is JSONObject) {
            areaName = get(regionRaw, "name")?.let { str(it) } ?: ""
            areaId = first(regionRaw, "id")?.let { str(it) } ?: first(regionRaw, "@id")?.let { str(it) }
        } else if (truthy(regionRaw)) {
            areaName = str(regionRaw)
        }
        if (areaId == null && config.cityName.isNotBlank() && Classifier.norm(areaName).contains(Classifier.norm(config.cityName))) areaId = config.areaId
        // Работодатель
        val employerRaw = first(v, "employer", "company")
        val employerName = when (employerRaw) {
            is JSONObject -> first(employerRaw, "name", "visibleName")?.let { str(it) }
            null -> null
            else -> str(employerRaw)
        }
        // Зарплата
        val comp = first(v, "salary", "compensation")
        val salary = if (comp is JSONObject) {
            var cur: Any? = first(comp, "currencyCode", "currency") ?: ""
            if (cur is JSONObject) cur = first(cur, "code") ?: get(cur, "name") ?: ""
            Salary(numberOrNull(get(comp, "from")), numberOrNull(get(comp, "to")), str(cur),
                get(comp, "gross") as? Boolean)
        } else null
        // График и формат работы
        val sched = first(v, "schedule", "@workSchedule")
        val scheduleId = when (sched) {
            is JSONObject -> get(sched, "id")?.let { str(it) }
            null -> null
            else -> str(sched)
        }
        val fmtRaw = first(v, "work_format", "workFormats", "workFormat")
        val fmtList = when (fmtRaw) {
            null -> emptyList()
            is JSONArray -> (0 until fmtRaw.length()).map { fmtRaw.opt(it) }
            else -> listOf(fmtRaw)
        }
        val flat = mutableListOf<Any?>()
        for (x in fmtList) {
            val inner = (x as? JSONObject)?.let { get(it, "workFormatsElement") }
            if (inner is JSONArray) for (i in 0 until inner.length()) flat.add(inner.opt(i)) else flat.add(x)
        }
        var formats = flat.mapNotNull { x ->
            if (x is JSONObject) first(x, "id", "code")?.let { str(it) } else x?.let { str(it) }
        }
        // Удалёнка подтверждена серверным фильтром поиска
        if (scope["work_format"] == "REMOTE") formats = listOf("REMOTE")
        // Дата публикации
        var published: Any? = first(v, "published_at", "publicationTime", "publishedAt")
        if (published is JSONObject) published = first(published, "$", "date", "datetime", "value", "timestamp")
        if (published is String && published.isNotEmpty() && published.all { it.isDigit() }) published = published.toDouble()
        val publishedAt: String? = when (published) {
            is Number -> isoFromEpoch(published.toDouble())
            null -> null
            else -> str(published)
        }
        val exp = experience(first(v, "experience", "workExperience"))
        val id = str(first(v, "id", "vacancyId") ?: "")
        return Vacancy(
            id = id, name = first(v, "name", "title")?.let { str(it) } ?: "",
            employerName = employerName, areaId = areaId, areaName = areaName,
            experienceId = exp.first, experienceName = exp.second,
            salary = salary, salaryDisplay = get(v, "salary_display")?.let { str(it) },
            scheduleId = scheduleId, workFormats = formats, publishedAt = publishedAt,
        )
    }

    private val CAPTCHA_TITLE = Regex("<title[^>]*>[^<]*(captcha|доступ ограничен|проверка браузера)", RegexOption.IGNORE_CASE)
    private val CARD_QA = Regex("^(vacancy-serp__vacancy|vacancy-serp__vacancy_standard|vacancy-serp__vacancy-card)$")
    private val CARD_CLASS = Regex("(^|\\s)(serp-item|vacancy-card)(\\s|--|$)")
    private val REMOTE_TEXT = Regex("можно удаленно|можно удалённо|удаленная работа|удалённая работа", RegexOption.IGNORE_CASE)
    private val NOT_FOUND = Regex("по вашему запросу ничего не найдено|вакансии не найдены", RegexOption.IGNORE_CASE)

    private fun tryJson(s: String): JSONObject? = try { JSONObject(s) } catch (e: Exception) { null }

    /** parse_html(): JSON-state HH-Lux, иначе разбор карточек; CAPTCHA → StopSearch. */
    fun parseHtml(source: String, scope: Map<String, String> = emptyMap(), config: AppConfig = AppConfig()): PageResult {
        val doc = Jsoup.parse(source)
        if (doc.select("form[action*=captcha], input[name=captcha], [data-qa=captcha]").isNotEmpty()
            || CAPTCHA_TITLE.containsMatchIn(source)
            || source.lowercase().contains("smartcaptcha.yandexcloud.net")
        ) throw StopSearch("hh.ru показал CAPTCHA/проверку браузера. Поиск остановлен без обхода.")

        for (tag in doc.select("#HH-Lux-InitialState, #__NEXT_DATA__, script[type=application/json]")) {
            val raw = if (tag.tagName() == "script") tag.data() else tag.wholeText()
            val state = tryJson(raw) ?: tryJson(Parser.unescapeEntities(raw, false)) ?: continue
            val stack = ArrayDeque<JSONObject>().apply { add(state) }
            while (stack.isNotEmpty()) {
                val node = stack.removeLast()
                val result = get(node, "vacancySearchResult")
                if (result is JSONObject && get(result, "vacancies") is JSONArray) {
                    val arr = result.getJSONArray("vacancies")
                    val rows = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
                        .map { normalizeWeb(it, scope, config) }
                    var total: Int? = first(result, "totalPages", "pages")?.let { numberOrNull(it)?.toInt() }
                    val found = get(result, "found")
                    if ((total == null || total == 0) && found is Number) total = ceil(found.toDouble() / 50).toInt()
                    return PageResult(rows, total)
                }
                val keys = node.keys()
                while (keys.hasNext()) { val x = node.opt(keys.next()); if (x is JSONObject) stack.add(x) }
            }
        }

        val rows = mutableListOf<Vacancy>()
        for (title in doc.select("[data-qa=serp-item__title], [data-qa=vacancy-serp__vacancy-title]")) {
            val link = if (title.tagName() == "a") title else title.selectFirst("a[href]") ?: continue
            val m = Regex("/vacancy/(\\d+)").find(link.attr("href")) ?: continue
            val card: Element = title.parents().firstOrNull { CARD_QA.matches(it.attr("data-qa")) }
                ?: title.parents().firstOrNull { CARD_CLASS.containsMatchIn(it.className()) }
                ?: throw StopSearch("Не распознан контейнер вакансии.")
            fun text(sel: String) = card.selectFirst(sel)?.text()?.trim() ?: ""
            val city = text("[data-qa=vacancy-serp__vacancy-address], [data-qa=vacancy-serp__vacancy-address_narrow]")
            val exp = text("[data-qa=vacancy-serp__vacancy-work-experience], [data-qa=vacancy-serp__vacancy-experience]")
            val date = card.selectFirst("time[datetime]")
            val obj = JSONObject().apply {
                put("id", m.groupValues[1]); put("name", title.text().trim())
                put("employer", JSONObject().put("name", text("[data-qa=vacancy-serp__vacancy-employer], [data-qa=vacancy-serp__vacancy-employer-text]")))
                put("area", JSONObject().put("name", city))
                put("experience", exp)
                if (date != null) put("published_at", date.attr("datetime"))
                put("salary_display", text("[data-qa=vacancy-serp__vacancy-compensation], [data-qa=vacancy-serp__vacancy-compensation-text]"))
            }
            var row = normalizeWeb(obj, scope, config)
            if (REMOTE_TEXT.containsMatchIn(card.text())) row = row.copy(workFormats = listOf("REMOTE"))
            rows.add(row)
        }
        if (rows.isNotEmpty()) return PageResult(rows, null)
        if (doc.select("[data-qa=vacancy-serp__no-results], [data-qa=vacancy-serp__vacancies-not-found]").isNotEmpty()
            || NOT_FOUND.containsMatchIn(doc.text())
        ) return PageResult(emptyList(), 0)
        throw StopSearch("Не удалось распознать выдачу hh.ru: изменилась разметка или требуется проверка. Поиск остановлен.")
    }
}
