package ru.vacancyfinder.app

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

data class HttpResponse(val code: Int, val body: String)

fun interface Fetcher { fun get(url: String): HttpResponse }

const val WEBSITE = "https://hh.ru/search/vacancy"
const val BROWSER_UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"

/** Обычный HTTPS-запрос с теми же заголовками, что и Client в hh_parser.py (без редиректов). */
class HttpUrlFetcher(
    private val followRedirects: Boolean = false,
    /** Для hh.ru — ровно "text/html", как в приложении «Вакансии hh.ru» 1.3 (другой Accept давал HTTP 406). */
    private val accept: String = "text/html",
) : Fetcher {
    override fun get(url: String): HttpResponse {
        // Сетевые ошибки (IOException) пробрасываются как есть — SearchEngine повторит запрос.
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = followRedirects
            conn.connectTimeout = 10_000
            conn.readTimeout = 40_000
            conn.setRequestProperty("User-Agent", BROWSER_UA)
            conn.setRequestProperty("Accept-Language", "ru-RU,ru;q=0.9")
            conn.setRequestProperty("Accept", accept)
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            var body = stream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            // Для диагностики в логе: куда сайт перенаправил (обычно на страницу блокировки).
            if (code in 300..399 && body.isEmpty()) body = "Location: " + (conn.getHeaderField("Location") ?: "?")
            return HttpResponse(code, body)
        } finally {
            conn.disconnect()
        }
    }
}

data class SearchOutcome(
    val items: List<FoundVacancy>,
    val warning: String?,
    val generatedAt: OffsetDateTime,
    val requests: Int,
    val networkSkipped: Int = 0,
    /** Сводка по источникам: «Habr Career: найдено 4 (запросов 30)» или причина пропуска. */
    val sourceNotes: List<String> = emptyList(),
    /** 1.3: итог поиска по каждому Telegram-каналу (ключ — имя канала в нижнем регистре). */
    val tgChannelStats: Map<String, TgSearchStat> = emptyMap(),
)

/** Ошибки «до сайта не достучаться» (а не разовый сбой): нет маршрута, DNS, отказ в соединении (в т.ч. блокировка). */
fun IOException.isUnreachable(): Boolean =
    this is java.net.ConnectException || this is java.net.UnknownHostException || this is java.net.NoRouteToHostException

/** Сертификат сайта не проверяется (например, нет нового корневого сертификата) — повторы бесполезны. */
fun IOException.isCertProblem(): Boolean =
    this is javax.net.ssl.SSLHandshakeException &&
        (generateSequence<Throwable>(this) { it.cause }.any { it is java.security.cert.CertPathValidatorException || it is java.security.cert.CertificateException } ||
            (message ?: "").contains("Trust anchor", ignoreCase = true))

/** Запрос не удался по сетевой причине после всех повторов: пропускаем только его. */
class NetworkSkip(message: String, cause: Throwable) : Exception(message, cause)

/** Порт main()/Client.get(): те же запросы, скоупы, пагинация, пауза и фильтры. */
class SearchEngine(
    private val config: AppConfig,
    private val fetcher: Fetcher = HttpUrlFetcher(),
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
    private val monotonicMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val now: () -> OffsetDateTime = { OffsetDateTime.now(HhParser.MSK) },
    private val log: AppLog? = null,
) {
    private var last: Long? = null
    private var gotResponse = false
    var requests = 0; private set

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    fun buildUrl(params: List<Pair<String, String>>): String =
        WEBSITE + "?" + params.joinToString("&") { enc(it.first) + "=" + enc(it.second) }

    /** Client.get(): вежливая пауза delay_seconds между запросами, остановка на 401/403/429/451. */
    fun fetchPage(params: List<Pair<String, String>>): PageResult {
        val delayMs = (config.delaySeconds * 1000).toLong()
        val url = buildUrl(params)
        var resp: HttpResponse? = null
        var attempt = 1
        var t0 = 0L
        while (resp == null) {
            last?.let { val wait = delayMs - (monotonicMs() - it); if (wait > 0) sleeper(wait) }
            t0 = monotonicMs()
            try {
                resp = fetcher.get(url)
            } catch (e: StopSearch) {
                log?.log("Запрос #${requests + 1}: $url → ${e.message}"); throw e
            } catch (e: IOException) {
                val kind = e.javaClass.simpleName
                log?.log("Запрос #${requests + 1}: $url → сетевая ошибка $kind: ${e.message ?: ""} (попытка $attempt из $MAX_ATTEMPTS, ${monotonicMs() - t0} мс)")
                if (e.isUnreachable() && !gotResponse && attempt >= 2)
                    throw StopSearch("hh.ru недоступен (нет соединения: $kind). Остальные сайты продолжают работать.")
                if (attempt >= MAX_ATTEMPTS) {
                    log?.error("Запрос пропущен после $MAX_ATTEMPTS попыток", e)
                    throw NetworkSkip("Ошибка соединения с hh.ru: $kind", e)
                }
                val backoff = RETRY_BACKOFF_MS[attempt - 1]
                log?.log("Повтор #$attempt после $kind через ${backoff / 1000} с")
                sleeper(backoff)
                attempt++
            } finally { last = monotonicMs(); requests++ }
        }
        resp!!
        gotResponse = true
        log?.log("Запрос #$requests: $url → HTTP ${resp.code}, ${resp.body.length} симв., ${monotonicMs() - t0} мс")
        if (resp.code in setOf(401, 403, 429, 451))
            throw StopSearch(refusal(resp.code))
        if (resp.code != 200)
            throw StopSearch(refusal(resp.code))
        val page = try { HhParser.parseHtml(resp.body, params.toMap(), config) } catch (e: StopSearch) {
            log?.log("Разбор страницы: ${e.message}"); throw e
        }
        log?.log("  разобрано вакансий: ${page.items.size}, страниц всего: ${page.pages ?: "неизвестно"}")
        return page
    }

    /** Скоупы как в main(): любая удалёнка + все форматы в регионе. */
    fun scopes(): List<Pair<String, String>> =
        (if (config.includeRemote) listOf("work_format" to "REMOTE") else emptyList()) + (if (config.areaId.isNotEmpty()) listOf("area" to config.areaId) else emptyList())

    fun totalSteps(): Int = config.sections.sumOf { it.queries.size } * scopes().size * config.maxPages

    fun run(
        seen: Set<String>,
        onlyNew: Boolean,
        progress: (done: Int, total: Int, message: String) -> Unit = { _, _, _ -> },
        cancelled: () -> Boolean = { false },
    ): SearchOutcome {
        if (!config.isConfigured) return SearchOutcome(emptyList(), NOT_CONFIGURED, now(), 0)
        val start = now()
        val cutoff = start.minusDays(config.days.toLong())
        val found = LinkedHashMap<String, FoundVacancy>()
        var warning: String? = null
        val planned = totalSteps()
        var skipped = 0
        var netSkipped = 0
        var done = 0
        log?.log("Поиск: разделов ${config.sections.size}, запросов ${config.sections.sumOf { it.queries.size }}, " +
            "до $planned страниц, свежесть ${config.days} дн., только новые: $onlyNew, просмотрено ранее: ${seen.size}")
        try {
            for (section in config.sections) for (query in section.queries) for (scope in scopes()) {
                for (page in 0 until config.maxPages) {
                    if (cancelled()) throw StopSearch("Поиск прерван пользователем.")
                    progress(done, planned - skipped, "${section.name}: «$query» (${if (scope.first == "area") config.cityName else "удалённо"}, стр. ${page + 1})")
                    val params = listOf(
                        "text" to query, "search_field" to "name", "page" to page.toString(),
                        "order_by" to "publication_time", scope,
                        "items_on_page" to "50", "search_period" to config.days.toString(),
                    )
                    val data = try { fetchPage(params) } catch (e: NetworkSkip) {
                        done++
                        netSkipped++
                        log?.log("Пропущен запрос: ${section.name}: «$query», стр. ${page + 1} — ${e.message}; продолжаем")
                        // Следующие страницы этого запроса без текущей не имеют смысла — переходим дальше.
                        skipped += config.maxPages - page - 1
                        break
                    }
                    done++
                    for (v in data.items) {
                        val (sec, reason) = Classifier.decide(v, config, section.name)
                        val published = parseDate(v.publishedAt)
                        val skip = when {
                            published == null && !v.dateFiltered -> "нет даты"
                            sec == null -> reason
                            v.employerName.isNullOrEmpty() -> "не указан работодатель"
                            published != null && (published.isBefore(cutoff) || published.isAfter(start)) -> "дата ${v.publishedAt} вне окна ${config.days} дн."
                            onlyNew && v.id in seen -> "уже показана раньше"
                            else -> null
                        }
                        log?.log("  ${v.id} «${v.name}» — ${v.employerName ?: "?"}: " + (skip?.let { "пропуск: $it" } ?: "→ $sec"))
                        if (skip != null) continue
                        found[v.id] = FoundVacancy(
                            id = v.id, section = sec!!, title = v.name, employer = v.employerName!!,
                            salary = v.salaryDisplay?.ifEmpty { null } ?: Classifier.salaryText(v.salary),
                            location = v.areaName + (if (v.isRemote) " / удаленно" else ""),
                            experience = v.experienceName, url = v.url,
                            publishedAt = published?.withOffsetSameInstant(HhParser.MSK)?.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME) ?: "",
                            dateNote = if (published != null) "" else "не указана; фильтр сайта за ${config.days} дн.",
                            isNew = v.id !in seen,
                        )
                    }
                    if (data.items.isEmpty() || (data.pages != null && page + 1 >= data.pages)) {
                        skipped += config.maxPages - page - 1
                        break
                    }
                }
            }
        } catch (e: StopSearch) {
            warning = e.message
            log?.log("Поиск остановлен: ${e.message}")
        }
        if (netSkipped > 0) {
            val note = "Из-за сетевых ошибок пропущено запросов: $netSkipped — подборка неполная."
            warning = if (warning == null) note else "$warning $note"
        }
        progress(done, done, "Готово")
        val items = found.values.sortedByDescending { it.publishedAt }
        log?.log("Итог: найдено ${items.size}, новых ${items.count { it.isNew }}, запросов $requests" +
            (if (netSkipped > 0) ", пропущено из-за сети: $netSkipped" else "") + (warning?.let { ", неполная подборка" } ?: ""))
        return SearchOutcome(items, warning, start, requests, netSkipped)
    }

    companion object {
        /** Понятное сообщение об отказе hh.ru: без VPN сайт часто отвечает 302/403/406/451. */
        fun refusal(code: Int) = "hh.ru отказал (HTTP $code) — без VPN так бывает, попробуйте с VPN. Остальные сайты продолжают работать."
        const val MAX_ATTEMPTS = 3
        val RETRY_BACKOFF_MS = longArrayOf(3_000, 8_000)

        /** datetime.fromisoformat(pv.replace('Z', '+00:00')); без зоны → МСК. */
        fun parseDate(s: String?): OffsetDateTime? {
            if (s.isNullOrBlank()) return null
            val t = s.trim().replace("Z", "+00:00").replace(Regex("([+-]\\d{2})(\\d{2})$"), "$1:$2")
            return try { OffsetDateTime.parse(t) } catch (e: Exception) {
                try { LocalDateTime.parse(t).atOffset(HhParser.MSK) } catch (e2: Exception) {
                    try { java.time.LocalDate.parse(t).atStartOfDay().atOffset(HhParser.MSK) } catch (e3: Exception) { null }
                }
            }
        }
    }
}
