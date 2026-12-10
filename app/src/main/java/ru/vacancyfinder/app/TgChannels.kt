package ru.vacancyfinder.app

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.IOException
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

/**
 * Telegram-канал в настройках: имя без @, включён ли (выключенный не опрашивается, но остаётся в списке)
 * и сведения со страницы t.me/s/канал (название, аватар, дата последнего поста, итог проверки).
 */
data class TgChannel(
    val name: String,
    val enabled: Boolean = true,
    val title: String = "",
    val avatarUrl: String = "",
    val lastPostAt: String = "",
    val check: String = CHECK_NONE,
) {
    companion object {
        const val CHECK_NONE = ""
        const val CHECK_OK = "ok"
        /** Не удалось связаться с t.me (например, без VPN). */
        const val CHECK_UNVERIFIED = "unverified"
        const val CHECK_NOT_FOUND = "not_found"
        /** Канал/группа есть, но без публичного просмотра постов (t.me/s/ недоступен). */
        const val CHECK_NO_PREVIEW = "no_preview"
    }
}

/** Каналы с метаданными в порядке списка; для имён без записи — включённый канал без сведений. */
fun AppConfig.tgChannelList(): List<TgChannel> {
    val meta = tgChannelInfo.associateBy { it.name.lowercase() }
    return tgChannels.distinctBy { it.lowercase() }.map { n -> meta[n.lowercase()]?.copy(name = n) ?: TgChannel(n) }
}

/** Заменить список каналов (имена + метаданные). */
fun AppConfig.withTgChannels(list: List<TgChannel>): AppConfig {
    val clean = list.filter { it.name.isNotBlank() }.distinctBy { it.name.lowercase() }
    return copy(tgChannels = clean.map { it.name }, tgChannelInfo = clean)
}

/** Каналы, которые опрашивает поиск. */
fun AppConfig.enabledTgChannels(): List<String> = tgChannelList().filter { it.enabled }.map { it.name }

object TgChannels {
    const val LIMIT = 40
    const val STALE_DAYS = 60L
    private val RESERVED = setOf("joinchat", "share", "addstickers", "addemoji", "proxy", "socks", "iv", "login", "boost", "contact", "confirmphone")
    private val LINK = Regex("(?:https?://)?(?:www\\.)?(?:t\\.me|telegram\\.me|telegram\\.dog)/(?:s/)?@?([A-Za-z][A-Za-z0-9_]{3,63})(?![A-Za-z0-9_])", RegexOption.IGNORE_CASE)
    private val BARE = Regex("@?([A-Za-z][A-Za-z0-9_]{3,63})")

    /**
     * «@name», «name», «t.me/name», «https://t.me/s/name», «t.me/name/123», а также текст из «Поделиться»
     * со ссылкой t.me → «name». null — имя канала не найдено (например, ссылка-приглашение t.me/+…).
     */
    fun parseName(text: String): String? {
        val t = text.trim()
        if (t.isEmpty()) return null
        BARE.matchEntire(t)?.let { return it.groupValues[1] }
        for (m in LINK.findAll(t)) {
            val n = m.groupValues[1]
            if (n.lowercase() !in RESERVED) return n
        }
        return null
    }

    fun toJson(list: List<TgChannel>): JSONArray = JSONArray().apply {
        list.forEach { c ->
            put(JSONObject().apply {
                put("name", c.name); put("enabled", c.enabled)
                if (c.title.isNotEmpty()) put("title", c.title)
                if (c.avatarUrl.isNotEmpty()) put("avatar", c.avatarUrl)
                if (c.lastPostAt.isNotEmpty()) put("last_post", c.lastPostAt)
                if (c.check.isNotEmpty()) put("check", c.check)
            })
        }
    }

    fun fromJson(a: JSONArray?): List<TgChannel> {
        if (a == null) return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i)
            if (o != null) {
                val n = AppConfig.normalizeChannel(o.optString("name", ""))
                if (n.isEmpty()) null else TgChannel(n, o.optBoolean("enabled", true), o.optString("title", ""),
                    o.optString("avatar", ""), o.optString("last_post", ""), o.optString("check", ""))
            } else {
                val n = AppConfig.normalizeChannel(a.optString(i, ""))
                if (n.isEmpty()) null else TgChannel(n)
            }
        }.distinctBy { it.name.lowercase() }
    }

    // ------------------------------------------------------------ разбор t.me/s/
    enum class PageStatus { OK, NOT_FOUND, NO_PREVIEW }

    data class PageInfo(val status: PageStatus, val title: String, val avatarUrl: String, val lastPostAt: String)

    /** Сведения о канале со страницы https://t.me/s/канал. */
    fun parsePage(html: String): PageInfo {
        val doc = Jsoup.parse(html)
        val ogTitle = doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim() ?: ""
        val ogImage = doc.selectFirst("meta[property=og:image]")?.attr("content")?.trim() ?: ""
        val posts = doc.select(".tgme_widget_message[data-post]")
        val preview = doc.selectFirst(".tgme_channel_info") != null || posts.isNotEmpty() || doc.selectFirst(".tgme_header_counter") != null
        val contactStub = ogTitle.startsWith("Telegram: Contact", ignoreCase = true) || ogTitle.startsWith("Telegram: Контакт", ignoreCase = true)
        val status = when {
            preview -> PageStatus.OK
            contactStub -> PageStatus.NOT_FOUND
            else -> PageStatus.NO_PREVIEW
        }
        val title = if (status == PageStatus.NOT_FOUND) "" else
            doc.selectFirst(".tgme_channel_info_header_title")?.text()?.trim()?.ifEmpty { null }
                ?: doc.selectFirst(".tgme_page_title")?.text()?.trim()?.ifEmpty { null } ?: ogTitle
        val avatar = if (status == PageStatus.NOT_FOUND) "" else
            doc.selectFirst(".tgme_channel_info_header img")?.attr("src")?.trim()?.ifEmpty { null }
                ?: doc.selectFirst("img.tgme_page_photo_image")?.attr("src")?.trim()?.ifEmpty { null }
                ?: ogImage.takeIf { it.isNotEmpty() && !it.contains("telegram.org/img/") }
                ?: ""
        val last = posts.mapNotNull { p ->
            p.selectFirst(".tgme_widget_message_date time[datetime], time[datetime]")?.attr("datetime")?.takeIf { it.isNotBlank() }
        }.mapNotNull { s -> SearchEngine.parseDate(s)?.let { it to s } }.maxByOrNull { it.first }?.second ?: ""
        return PageInfo(status, title, avatar, last)
    }

    sealed class CheckResult {
        data class Page(val info: PageInfo) : CheckResult()
        data class Network(val error: String) : CheckResult()
    }

    /** Запрос страницы канала (вызывать в фоновом потоке). Сетевые ошибки → Network: канал помечается «не проверен». */
    fun check(name: String, fetcher: Fetcher = HttpUrlFetcher(followRedirects = true, accept = "text/html,*/*;q=0.8")): CheckResult = try {
        val r = fetcher.get("https://t.me/s/$name")
        when {
            r.code == 404 -> CheckResult.Page(PageInfo(PageStatus.NOT_FOUND, "", "", ""))
            r.code != 200 -> CheckResult.Network("HTTP " + r.code)
            else -> CheckResult.Page(parsePage(r.body))
        }
    } catch (e: Exception) {
        CheckResult.Network(e.javaClass.simpleName)
    }

    /** Обновить сведения о канале по итогу проверки. */
    fun applyCheck(c: TgChannel, r: CheckResult): TgChannel = when (r) {
        is CheckResult.Network -> if (c.check == TgChannel.CHECK_OK) c else c.copy(check = TgChannel.CHECK_UNVERIFIED)
        is CheckResult.Page -> when (r.info.status) {
            PageStatus.OK -> c.copy(check = TgChannel.CHECK_OK, title = r.info.title.ifEmpty { c.title },
                avatarUrl = r.info.avatarUrl.ifEmpty { c.avatarUrl }, lastPostAt = r.info.lastPostAt.ifEmpty { c.lastPostAt })
            PageStatus.NOT_FOUND -> c.copy(check = TgChannel.CHECK_NOT_FOUND)
            PageStatus.NO_PREVIEW -> c.copy(check = TgChannel.CHECK_NO_PREVIEW, title = r.info.title.ifEmpty { c.title },
                avatarUrl = r.info.avatarUrl.ifEmpty { c.avatarUrl })
        }
    }

    // ------------------------------------------------------------ подсказки в списке
    fun daysSince(iso: String, now: OffsetDateTime): Long? {
        val d = SearchEngine.parseDate(iso) ?: return null
        return java.time.Duration.between(d, now).toDays()
    }

    fun formatDate(iso: String): String {
        val d = SearchEngine.parseDate(iso) ?: return ""
        return d.withOffsetSameInstant(HhParser.MSK).format(DateTimeFormatter.ofPattern("dd.MM.yyyy"))
    }

    /** Предупреждение о канале, который можно убрать, или null. */
    fun problemHint(c: TgChannel, stat: TgSearchStat?, now: OffsetDateTime): String? {
        if (c.check == TgChannel.CHECK_NOT_FOUND || stat?.status == TgSearchStat.NOT_FOUND)
            return "Канал не найден или закрыт — можно удалить"
        if (c.check == TgChannel.CHECK_NO_PREVIEW) return "Нет публичного просмотра постов — поиск по нему ничего не найдёт"
        val days = daysSince(c.lastPostAt, now)
        if (days != null && days >= STALE_DAYS) return "Нет постов $days дн. — возможно, канал заброшен, можно удалить"
        return null
    }

    // ------------------------------------------------------------ подборка для старта
    data class Starter(val name: String, val title: String, val topic: String)

    /**
     * Публичные русскоязычные каналы с вакансиями для начинающих и по направлениям.
     * Проверены 08.12.2026 (первые 20) и 10.12.2026 (ещё 12) через https://t.me/s/<канал>: у всех есть лента и свежие посты.
     * Подборка выключена по умолчанию — добавляется только кнопкой «Добавить подборку для старта».
     */
    val STARTER = listOf(
        Starter("jobforjunior", "Job for Junior", "джуниоры, без опыта"),
        Starter("young_june", "Young & Junior - вакансии IT", "джуниоры"),
        Starter("young_intern", "Young Стажёр - стажировки ИТ", "стажировки"),
        Starter("juno_jobs", "junojobs → стажировки в IT", "junior и intern, удалёнка"),
        Starter("jobs_juniors_remote", "Авоська — junior IT вакансии/cтажировки", "джуниоры и стажёры, удалёнка"),
        Starter("juniors_intern_developers", "Джуниор — разработчики вакансии", "джуниор-разработчики"),
        Starter("forfrontend", "Job for Frontend (JavaScript + Node.js) Developers", "frontend"),
        Starter("frontend_rabota", "FrontEnd_Jobs", "frontend"),
        Starter("javascript_jobs_feed", "JavaScript Jobs — вакансии и резюме", "frontend, JavaScript"),
        Starter("back_rabota", "BackEnd Работа вакансии", "backend"),
        Starter("runello_rus_backend", "Backend Job Offers", "backend"),
        Starter("backend_frontend_jobs", "Вакансии для разработчиков", "frontend, backend, mobile"),
        Starter("forpython", "Job for Python", "Python"),
        Starter("python_djangojobs", "Python Jobs", "Python"),
        Starter("devops_jobs_feed", "Devops Jobs — вакансии и резюме", "DevOps"),
        Starter("fordevops", "Job for Sysadmin & DevOps", "сисадмины, DevOps, SRE"),
        Starter("devopssjob", "Вакансии по DevOps & SRE", "DevOps, SRE"),
        Starter("sysadmin_jobs", "sysadmin_jobs", "системное администрирование"),
        Starter("sysadmins_jobs", "SysAdmin_jobs", "системное администрирование"),
        Starter("remoteit", "Remote IT (Inflow)", "удалённая работа в IT"),
        // 1.4: ещё 12 каналов (проверены через t.me/s/ 10.12.2026 — живые, с постами-вакансиями).
        Starter("it_interns", "IT - стажировки и обучение", "стажировки"),
        Starter("myitjob", "IT Стажировки", "стажировки, без опыта"),
        Starter("remotejun", "Remote Junior (INFLOW)", "джуниоры, удалёнка"),
        Starter("progjob", "Работа для программистов", "разработка"),
        Starter("jsdevjob", "Javascript jobs", "frontend, JavaScript, React, Vue"),
        Starter("rabotafrontend", "FrontEnd Работа", "frontend"),
        Starter("pythonrabota", "Python работа", "Python"),
        Starter("DevOpsSRE_Jobs", "DevOps/SRE_Jobs", "DevOps, SRE"),
        Starter("getitrussia", "Get IT", "IT-вакансии"),
        Starter("geekjobs", "Job in IT&Digital", "IT и digital"),
        Starter("careerspace", "careerspace", "вакансии и стажировки"),
        Starter("remocate", "Remocate", "удалёнка и релокация"),
    )
}

/** Итог последнего поиска по одному каналу. */
data class TgSearchStat(
    /** Вакансий из канала попало в подборку. */
    val found: Int,
    /** ok | not_found | error | unreachable */
    val status: String,
    /** Когда был поиск (ISO). */
    val at: String,
    /** Дата последнего поста на странице канала, если удалось прочитать. */
    val lastPostAt: String = "",
) {
    companion object {
        const val OK = "ok"
        const val NOT_FOUND = "not_found"
        const val ERROR = "error"
        const val UNREACHABLE = "unreachable"
    }
}

fun tgStatsToJson(stats: Map<String, TgSearchStat>): String = JSONObject().apply {
    stats.forEach { (k, s) ->
        put(k, JSONObject().put("found", s.found).put("status", s.status).put("at", s.at).put("last_post", s.lastPostAt))
    }
}.toString()

fun tgStatsFromJson(text: String?): Map<String, TgSearchStat> {
    if (text.isNullOrBlank()) return emptyMap()
    return try {
        val o = JSONObject(text)
        o.keys().asSequence().associateWith { k ->
            val s = o.getJSONObject(k)
            TgSearchStat(s.optInt("found", 0), s.optString("status", TgSearchStat.OK), s.optString("at", ""), s.optString("last_post", ""))
        }
    } catch (e: Exception) { emptyMap() }
}
