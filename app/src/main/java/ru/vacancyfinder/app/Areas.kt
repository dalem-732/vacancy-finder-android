package ru.vacancyfinder.app

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Регион hh.ru из справочника https://api.hh.ru/areas. */
data class Area(val id: String, val name: String, val parent: String, val country: String, val depth: Int) {
    /** «Колпино (Ленинградская область)»; у мелких мест hh уже пишет родителя в скобках. */
    val display: String get() = if (name.contains('(') || parent.isEmpty()) name else "$name ($parent)"
    /** Название без пояснения в скобках — его подставляем в city_name. */
    val baseName: String get() = name.substringBefore(" (").trim()
}

/** Офлайн-поиск по встроенному справочнику: регистр и ё/е не важны, сначала совпадения с начала. */
class AreaIndex(val areas: List<Area>) {
    private val keys = areas.map { norm(it.baseName) }
    private val byId = areas.associateBy { it.id }

    fun byId(id: String): Area? = byId[id.trim()]

    fun search(query: String, limit: Int = 20): List<Area> {
        val q = norm(query)
        if (q.isEmpty()) return emptyList()
        val scored = ArrayList<Pair<Int, Int>>() // rank, index
        for (i in areas.indices) {
            val k = keys[i]
            val rank = when {
                k == q -> 0
                k.startsWith(q) -> 1
                k.split(' ', '-').any { it.startsWith(q) } -> 2
                k.contains(q) -> 3
                else -> continue
            }
            scored.add(rank to i)
        }
        return scored.sortedWith(compareBy<Pair<Int, Int>>({ it.first },
            { if (areas[it.second].country == "Россия") 0 else 1 },
            { areas[it.second].depth },
            { keys[it.second].length },
            { keys[it.second] }))
            .take(limit).map { areas[it.second] }
    }

    companion object {
        fun norm(s: String): String = s.lowercase().replace('ё', 'е').replace(Regex("\\s+"), " ").trim()

        fun parse(lines: Sequence<String>): AreaIndex = AreaIndex(lines
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .mapNotNull { line ->
                val p = line.split('\t')
                if (p.size < 5) null else Area(p[0], p[1], p[2], p[3], p[4].toIntOrNull() ?: 9)
            }.toList())

        @Volatile private var cached: AreaIndex? = null

        fun get(ctx: android.content.Context): AreaIndex = cached ?: synchronized(this) {
            cached ?: ctx.assets.open("hh_areas.tsv").bufferedReader(Charsets.UTF_8)
                .useLines { parse(it) }.also { cached = it }
        }
    }
}

/** Живые подсказки официального API hh.ru (/suggests/areas), если телефон онлайн. */
object AreaSuggest {
    const val UA = "HhVacanciesAndroid/1.3 (personal job search app)"

    fun parse(json: String): List<Area> {
        val items = JSONObject(json).optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).mapNotNull { items.optJSONObject(it) }.map { o ->
            val parent = o.optJSONObject("parent")
            var country = parent; var depth = 0
            while (country?.optJSONObject("parent") != null) { country = country.optJSONObject("parent"); depth++ }
            Area(o.optString("id"), o.optString("text"), parent?.optString("text") ?: "",
                country?.optString("text") ?: o.optString("text"), if (parent == null) 0 else depth + 1)
        }.filter { it.id.isNotEmpty() && it.name.isNotEmpty() }
    }

    /** Короткий таймаут; при любой ошибке — пустой список (используется офлайн-справочник). */
    fun fetch(query: String, log: AppLog? = null): List<Area> {
        if (AreaIndex.norm(query).length < 2) return emptyList()
        val url = "https://api.hh.ru/suggests/areas?text=" + URLEncoder.encode(query, "UTF-8")
        val start = System.nanoTime()
        return try {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 2500; c.readTimeout = 2500
            c.setRequestProperty("User-Agent", UA); c.setRequestProperty("HH-User-Agent", UA)
            try {
                val code = c.responseCode
                log?.log("Подсказка регионов: $url → HTTP $code за ${(System.nanoTime() - start) / 1_000_000} мс")
                if (code != 200) emptyList() else parse(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
            } finally { c.disconnect() }
        } catch (e: Exception) {
            log?.log("Подсказка регионов недоступна (${e.javaClass.simpleName}), используется встроенный справочник")
            emptyList()
        }
    }

    /** Живые подсказки впереди, затем офлайн; без дублей по ID. */
    fun merge(live: List<Area>, offline: List<Area>, limit: Int = 20): List<Area> =
        (live + offline).distinctBy { it.id }.take(limit)
}
