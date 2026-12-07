package ru.vacancyfinder.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.OffsetDateTime
import java.util.concurrent.atomic.AtomicBoolean

/** Локальное хранение: настройки, просмотренные ID, последняя подборка, фоновые настройки. */
class Store(context: Context) {
    private val ctx = context.applicationContext
    private val prefs = ctx.getSharedPreferences("vacancy_finder", Context.MODE_PRIVATE)
    private val seenFile = File(ctx.filesDir, "seen_ids.txt")
    private val resultsFile = File(ctx.filesDir, "last_results.json")

    init { migrate() }

    /** Одноразовые миграции сохранённых настроек. */
    private fun migrate() {
        if (prefs.getBoolean("mig_v13_exclude_1c", false)) return
        prefs.getString("config", null)?.let {
            try {
                val c = AppConfig.fromJson(JSONObject(it))
                val m = c.withOneCExcluded()
                if (m != c) prefs.edit().putString("config", m.validate().toJson().toString()).apply()
            } catch (_: Exception) { }
        }
        prefs.edit().putBoolean("mig_v13_exclude_1c", true).apply()
    }

    var config: AppConfig
        get() = prefs.getString("config", null)?.let {
            try { AppConfig.fromJson(JSONObject(it)).validate() } catch (e: Exception) { null }
        } ?: AppConfig()
        set(value) { prefs.edit().putString("config", value.validate().toJson().toString()).apply() }

    fun resetConfig() { prefs.edit().remove("config").apply() }

    /** Итоги последнего поиска по Telegram-каналам (имя в нижнем регистре → статистика). */
    var tgSearchStats: Map<String, TgSearchStat>
        get() = tgStatsFromJson(prefs.getString("tg_search_stats", null))
        set(v) { prefs.edit().putString("tg_search_stats", tgStatsToJson(v)).apply() }

    /** После поиска: сохранить статистику по каналам и обновить дату последнего поста в сведениях о каналах. */
    fun recordTgSearch(o: SearchOutcome) {
        val stats = o.tgChannelStats
        if (stats.isEmpty()) return
        tgSearchStats = stats
        val cfg = config
        val list = cfg.tgChannelList()
        val updated = list.map { c ->
            val st = stats[c.name.lowercase()] ?: return@map c
            var n = c
            if (st.lastPostAt.isNotEmpty()) n = n.copy(lastPostAt = st.lastPostAt)
            n = when (st.status) {
                TgSearchStat.NOT_FOUND -> n.copy(check = TgChannel.CHECK_NOT_FOUND)
                TgSearchStat.OK -> n.copy(check = TgChannel.CHECK_OK)
                else -> n
            }
            n
        }
        if (updated != list) try { config = cfg.withTgChannels(updated) } catch (_: Exception) { }
    }

    var onlyNew: Boolean
        get() = prefs.getBoolean("only_new", false)
        set(v) { prefs.edit().putBoolean("only_new", v).apply() }

    var darkTheme: Boolean
        get() = prefs.getBoolean("dark_theme", false)
        set(v) { prefs.edit().putBoolean("dark_theme", v).commit() }

    var logging: Boolean
        get() = prefs.getBoolean("logging", false)
        set(v) { prefs.edit().putBoolean("logging", v).commit(); Logs.get(ctx).enabled = v }

    var backgroundEnabled: Boolean
        get() = prefs.getBoolean("bg_enabled", false)
        set(v) { prefs.edit().putBoolean("bg_enabled", v).apply() }

    var backgroundHours: Int
        get() = prefs.getInt("bg_hours", 4)
        set(v) { prefs.edit().putInt("bg_hours", v).apply() }

    fun seen(): Set<String> = synchronized(LOCK) {
        if (seenFile.exists()) seenFile.readLines().map { it.trim() }.filter { it.isNotEmpty() }.toSet() else emptySet()
    }

    fun addSeen(ids: Collection<String>) = synchronized(LOCK) {
        val all = (seen() + ids).sorted()
        seenFile.writeText(all.joinToString("\n") + if (all.isNotEmpty()) "\n" else "")
    }

    fun replaceSeen(ids: Collection<String>) = synchronized(LOCK) {
        val all = ids.map { it.trim() }.filter { it.isNotEmpty() }.toSortedSet()
        seenFile.writeText(all.joinToString("\n") + if (all.isNotEmpty()) "\n" else "")
    }

    fun clearSeen() = synchronized(LOCK) { seenFile.delete() }

    fun saveResults(o: SearchOutcome) = synchronized(LOCK) {
        val arr = JSONArray()
        o.items.forEach { f ->
            arr.put(JSONObject().apply {
                put("id", f.id); put("section", f.section); put("title", f.title); put("employer", f.employer)
                put("salary", f.salary); put("location", f.location); put("experience", f.experience)
                put("url", f.url); put("published_at", f.publishedAt); put("date_note", f.dateNote); put("is_new", f.isNew); put("source", f.source)
            })
        }
        val obj = JSONObject().put("generated_at", o.generatedAt.toString()).put("requests", o.requests).put("vacancies", arr)
        if (o.warning != null) obj.put("warning", o.warning)
        obj.put("source_notes", JSONArray(o.sourceNotes))
        resultsFile.writeText(obj.toString())
    }

    fun loadResults(): SearchOutcome? = synchronized(LOCK) {
        if (!resultsFile.exists()) return null
        return try {
            val o = JSONObject(resultsFile.readText())
            val arr = o.getJSONArray("vacancies")
            val items = (0 until arr.length()).map { arr.getJSONObject(it) }.map { j ->
                FoundVacancy(j.getString("id"), j.getString("section"), j.getString("title"), j.getString("employer"),
                    j.getString("salary"), j.getString("location"), j.getString("experience"), j.getString("url"),
                    j.optString("published_at", ""), j.optString("date_note", ""), j.optBoolean("is_new", false), j.optString("source", "hh"))
            }
            SearchOutcome(items, if (o.has("warning")) o.getString("warning") else null,
                OffsetDateTime.parse(o.getString("generated_at")), o.optInt("requests", 0),
                sourceNotes = o.optJSONArray("source_notes")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList())
        } catch (e: Exception) { null }
    }

    companion object {
        val LOCK = Any()
        /** Не запускаем два поиска одновременно (экран + фон). */
        val running = AtomicBoolean(false)
    }
}
