package ru.vacancyfinder.app

import java.io.IOException
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

/**
 * Поиск по всем включённым источникам: сначала hh.ru (прежний SearchEngine), затем остальные сайты.
 * Сетевые ошибки — до 3 попыток (паузы 3 и 8 с), потом пропускается только запрос.
 * Блок/лимит/CAPTCHA/незнакомая разметка — пропускается только этот источник, поиск продолжается.
 */
class MultiSearch(
    private val config: AppConfig,
    private val fetcher: Fetcher = HttpUrlFetcher(followRedirects = true, accept = "text/html,application/json;q=0.9,*/*;q=0.8"),
    private val hhFetcher: Fetcher = HttpUrlFetcher(),
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
    private val monotonicMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val now: () -> OffsetDateTime = { OffsetDateTime.now(HhParser.MSK) },
    private val log: AppLog? = null,
    private val sources: List<Source> = Sources.all(),
) {
    var requests = 0; private set
    private val lastBySource = HashMap<String, Long>()
    private val answered = HashSet<String>()

    private fun dupKey(title: String, employer: String) = Classifier.norm(title) + "|" + Classifier.norm(employer)

    /** GET с повторами при сетевых ошибках; ответ проверяет сам источник. */
    fun fetch(src: Source, req: SourceRequest): String {
        var attempt = 1
        while (true) {
            lastBySource[src.id]?.let { val wait = src.delayMs - (monotonicMs() - it); if (wait > 0) sleeper(wait) }
            val t0 = monotonicMs()
            val resp = try {
                fetcher.get(req.url)
            } catch (e: IOException) {
                val kind = e.javaClass.simpleName
                log?.log("${src.title}: ${req.url} → сетевая ошибка $kind: ${e.message ?: ""} (попытка $attempt из ${SearchEngine.MAX_ATTEMPTS})")
                if (e.isCertProblem())
                    throw SourceUnreachable("${src.title}: не удалось проверить сертификат сайта на этом телефоне — источник пропущен.")
                if (e.isUnreachable() && src.id !in answered && attempt >= 2) throw SourceUnreachable(src.unreachableNote)
                if (attempt >= SearchEngine.MAX_ATTEMPTS) throw NetworkSkip("Ошибка соединения с ${src.title}: $kind", e)
                sleeper(SearchEngine.RETRY_BACKOFF_MS[attempt - 1]); attempt++
                null
            } finally { lastBySource[src.id] = monotonicMs(); requests++ }
            if (resp == null) continue
            answered += src.id
            log?.log("${src.title}: ${req.url} → HTTP ${resp.code}, ${resp.body.length} симв., ${monotonicMs() - t0} мс")
            src.check(resp.code, resp.body)
            return resp.body
        }
    }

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
        val dups = HashMap<String, String>()
        val notes = mutableListOf<String>()
        val tgStats = LinkedHashMap<String, TgSearchStat>()
        fun tgStat(req: SourceRequest, src: Source, status: String, found: Int = 0, lastPost: String = "") {
            val ch = req.extra["channel"] ?: return
            if (src.id != "telegram") return
            tgStats[ch.lowercase()] = TgSearchStat(found, status, start.toString(), lastPost)
        }
        val problems = mutableListOf<String>()
        var netSkipped = 0
        var stopped = false
        val others = sources.filter { it.id in config.sources }
        val plans = others.associateWith { it.requests(config, start).take(it.maxRequests) }
        var otherLeft = plans.values.sumOf { it.size }
        var done = 0
        log?.log("Поиск: источники ${config.sources.joinToString()}, свежесть ${config.days} дн., только новые: $onlyNew")

        if ("hh" in config.sources) {
            val eng = SearchEngine(config, hhFetcher, sleeper, monotonicMs, now, log)
            val o = eng.run(seen, onlyNew, progress = { d, t, m ->
                if (m != "Готово") { done = d; progress(d, t + otherLeft, "hh.ru · $m") } else done = d
            }, cancelled = cancelled)
            requests += o.requests
            netSkipped += o.networkSkipped
            for (f in o.items) {
                val k = dupKey(f.title, f.employer)
                if (k in dups) continue
                dups[k] = "hh.ru"; found[f.id] = f.copy(source = "hh")
            }
            val warn = o.warning?.replace(Regex("\\s*Из-за сетевых ошибок.*$"), "")?.trim()?.ifEmpty { null }
            if (warn != null && warn.contains("прерван")) stopped = true
            else if (warn != null) problems += if (warn.startsWith("hh.ru")) warn else "hh.ru: $warn"
            notes += "hh.ru: найдено ${o.items.size} (запросов ${o.requests})" + (warn?.let { " — $it" } ?: "")
        }

        for (src in others) {
            if (stopped) break
            val queue = plans.getValue(src).toMutableList()
            val followSeen = HashSet<String>()
            var followed = 0
            var srcFound = 0
            var srcReq = 0
            var blocked: String? = null
            var reqSkipped = 0
            var i = 0
            while (i < queue.size) {
                val req = queue[i]; i++
                if (cancelled()) { stopped = true; break }
                progress(done, done + otherLeft, "${src.title} · ${req.label}")
                otherLeft--
                val body = try {
                    fetch(src, req)
                } catch (e: NetworkSkip) {
                    done++; netSkipped++; tgStat(req, src, TgSearchStat.ERROR); log?.log("Пропущен запрос ${src.title} ${req.label}: ${e.message}"); continue
                } catch (e: RequestSkip) {
                    done++; reqSkipped++; tgStat(req, src, TgSearchStat.NOT_FOUND); log?.log("${src.title} ${req.label}: ${e.message}"); continue
                } catch (e: SourceBlocked) {
                    done++; blocked = e.message; tgStat(req, src, TgSearchStat.ERROR); break
                } catch (e: SourceUnreachable) {
                    done++; blocked = e.message; tgStat(req, src, TgSearchStat.UNREACHABLE); break
                } finally { srcReq++ }
                val foundBefore = srcFound
                done++
                try {
                    for (v in src.parse(body, req, config, start)) consider(v, src, seen, onlyNew, start, cutoff, found, dups)?.let { srcFound++ }
                    if (src.id == "telegram") tgStat(req, src, TgSearchStat.OK, srcFound - foundBefore, TgChannels.parsePage(body).lastPostAt)
                    if (followed < src.maxFollowUps) {
                        val more = src.followUps(body, req, config).filter { followSeen.add(it.url) }.take(src.maxFollowUps - followed)
                        followed += more.size; otherLeft += more.size; queue.addAll(more)
                    }
                } catch (e: RequestSkip) {
                    reqSkipped++; tgStat(req, src, TgSearchStat.NOT_FOUND); log?.log("${src.title} ${req.label}: ${e.message}")
                } catch (e: SourceBlocked) {
                    blocked = e.message; tgStat(req, src, TgSearchStat.ERROR); break
                } catch (e: Exception) {
                    log?.error("${src.title}: разбор ответа", e)
                    blocked = "${src.title}: не удалось разобрать ответ (${e.javaClass.simpleName}) — источник пропущен."; break
                }
            }
            otherLeft -= (queue.size - i).coerceAtLeast(0)
            if (otherLeft < 0) otherLeft = 0
            if (blocked != null) { problems += blocked; log?.log(blocked) }
            notes += "${src.title}: найдено $srcFound (запросов $srcReq)" +
                (if (reqSkipped > 0) ", пропущено запросов: $reqSkipped" else "") +
                (blocked?.let { " — ${it.removePrefix(src.title + ": ")}" } ?: "")
        }

        if (stopped) problems.add(0, "Поиск прерван пользователем.")
        if (netSkipped > 0) problems += "Из-за сетевых ошибок пропущено запросов: $netSkipped — подборка неполная."
        val warning = problems.joinToString(" ").ifEmpty { null }
        progress(done, done, "Готово")
        val items = found.values.sortedByDescending { it.publishedAt }
        log?.log("Итог: найдено ${items.size}, новых ${items.count { it.isNew }}, запросов $requests. " + notes.joinToString("; "))
        return SearchOutcome(items, warning, start, requests, netSkipped, notes, tgStats)
    }

    companion object {
        const val UNDATED_NOTE = "дата не указана на сайте компании — вакансия сейчас открыта"
    }

    private fun consider(
        v: Vacancy, src: Source, seen: Set<String>, onlyNew: Boolean, start: OffsetDateTime, cutoff: OffsetDateTime,
        found: MutableMap<String, FoundVacancy>, dups: MutableMap<String, String>,
    ): FoundVacancy? {
        val key = "${src.id}:${v.id}"
        val (sec, reason) = Classifier.decideByTerms(v, config)
        val published = SearchEngine.parseDate(v.publishedAt)
        // Страницы вакансий компаний (VK, Авито) не показывают дату: вакансия открыта сейчас, повторы убирает «только новые».
        val undated = published == null && src.undated
        val dk = dupKey(v.name, v.employerName ?: "")
        val skip = when {
            key in found -> "уже найдена"
            sec == null -> reason
            v.employerName.isNullOrEmpty() -> "не указан работодатель"
            published == null && !undated -> "нет даты публикации"
            published != null && (published.isBefore(cutoff) || published.isAfter(start.plusHours(12))) -> "дата ${v.publishedAt} вне окна ${config.days} дн."
            onlyNew && key in seen -> "уже показана раньше"
            dk in dups -> "дубль: уже есть с сайта ${dups[dk]}"
            else -> null
        }
        log?.log("  ${src.title} ${v.id} «${v.name}» — ${v.employerName ?: "?"}: " + (skip?.let { "пропуск: $it" } ?: "→ $sec"))
        if (skip != null) return null
        dups[dk] = src.title
        val loc = listOfNotNull(v.areaName.ifBlank { null }, if (v.isRemote) "удаленно" else null).joinToString(" / ").ifEmpty { "не указано" }
        val f = FoundVacancy(
            id = key, section = sec!!, title = v.name, employer = v.employerName!!,
            salary = v.salaryDisplay ?: Classifier.salaryText(v.salary), location = loc, experience = v.experienceName,
            url = v.url, publishedAt = published?.withOffsetSameInstant(HhParser.MSK)?.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME) ?: "",
            dateNote = if (published == null) UNDATED_NOTE else "", isNew = key !in seen, source = src.id,
        )
        found[key] = f
        return f
    }
}
