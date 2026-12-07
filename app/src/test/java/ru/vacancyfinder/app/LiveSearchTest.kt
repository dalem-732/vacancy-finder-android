package ru.vacancyfinder.app

import org.junit.Assume
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Живой поиск по настоящим сайтам. Запускается только с LIVE_SEARCH=1 (в обычной сборке пропускается). */
class LiveSearchTest {
    /** Тот же формат, что Store.saveResults (для снимков экрана). */
    private fun resultsJson(o: SearchOutcome) = org.json.JSONObject().apply {
        put("generated_at", o.generatedAt.toString()); put("requests", o.requests)
        o.warning?.let { put("warning", it) }
        put("source_notes", org.json.JSONArray(o.sourceNotes))
        put("vacancies", org.json.JSONArray().apply {
            o.items.forEach { f ->
                put(org.json.JSONObject().put("id", f.id).put("section", f.section).put("title", f.title).put("employer", f.employer)
                    .put("salary", f.salary).put("location", f.location).put("experience", f.experience).put("url", f.url)
                    .put("published_at", f.publishedAt).put("date_note", f.dateNote).put("is_new", f.isNew).put("source", f.source))
            }
        })
    }

    @Test fun liveSearch() {
        Assume.assumeTrue(System.getenv("LIVE_SEARCH") == "1")
        val logDir = Files.createTempDirectory("live").toFile()
        val log = AppLog(logDir).apply { enabled = true }
        val cfg = System.getenv("LIVE_SOURCES")?.let { sampleConfig(sources = it.split(',')) } ?: sampleConfig()
        val out = MultiSearch(cfg, log = log).run(emptySet(), false,
            progress = { d, t, m -> if (d % 10 == 0) println("[$d/$t] $m") })
        val report = buildString {
            appendLine("Найдено: ${out.items.size}, запросов: ${out.requests}, сеть пропущено: ${out.networkSkipped}")
            out.sourceNotes.forEach { appendLine("• $it") }
            appendLine("warning: ${out.warning}")
            out.items.groupBy { it.section }.forEach { (s, l) ->
                appendLine("== $s (${l.size})")
                l.forEach { appendLine("  [${it.source}] ${it.title} — ${it.employer} | ${it.salary} | ${it.location} | ${it.experience} | ${it.publishedAt.take(10)} | ${it.url}") }
            }
        }
        File(System.getenv("LIVE_OUT") ?: "build/live-report.txt").writeText(report)
        System.getenv("LIVE_LOG")?.let { path -> File(path).writeText(logDir.walk().filter { it.isFile }.sortedBy { it.name }.joinToString("") { it.readText() }) }
        System.getenv("LIVE_JSON")?.let { path -> File(path).writeText(resultsJson(out).toString(1)) }
        println(report)
    }
}
