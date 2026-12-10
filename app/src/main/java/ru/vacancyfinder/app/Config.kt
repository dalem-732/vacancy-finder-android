package ru.vacancyfinder.app

import org.json.JSONArray
import org.json.JSONObject

/** Раздел подборки — то же, что sections[] в config.json Python-скрипта. */
data class Section(
    val name: String,
    val kind: String, // development | ai | admin | custom
    val queries: List<String>,
    val allowedExperience: List<String>,
    val includeTitleWords: List<String> = emptyList(),
    val excludeTitleWords: List<String> = emptyList(),
    /** Тип раздела из Presets (только для интерфейса). Пусто — вычисляется по kind/имени. */
    val preset: String = "",
) {
    val presetId: String get() = preset.ifEmpty { Presets.infer(kind, name) }
}

/** Настройки поиска — зеркало config.json (без output_files). */
data class AppConfig(
    val days: Int = 3,
    val maxPages: Int = 3,
    val delaySeconds: Double = 3.0,
    val areaId: String = "",
    val cityName: String = "",
    val includeRemote: Boolean = true,
    val excludedEmployers: List<String> = emptyList(),
    val includeTitleWords: List<String> = emptyList(),
    val excludeTitleWords: List<String> = emptyList(),
    val sections: List<Section> = emptyList(),
    /** Включённые источники (id из SourceCatalog). */
    val sources: List<String> = SourceCatalog.DEFAULT_ON - "telegram",
    /** Ключевые слова для сайтов без синтаксиса hh.ru (Habr, GeekJob, Труд всем, rabota.ru, SuperJob). */
    val keywords: List<String> = emptyList(),
    /** Публичные Telegram-каналы с вакансиями (читаются через t.me/s/канал), включая выключенные. */
    val tgChannels: List<String> = emptyList(),
    /** Опыт не указан на сайте → считать «1–3 года» (иначе такие вакансии пропускаются). */
    val unknownExperience: Boolean = true,
    /**
     * Сведения о каналах: включён/выключен, название, аватар, дата последнего поста, итог проверки.
     * Пусто у настроек из версий до 1.3 — тогда все каналы из tgChannels считаются включёнными.
     */
    val tgChannelInfo: List<TgChannel> = emptyList(),
) {
    /** withApp=false — строго формат config.json Python-скрипта (с output_files, без preset). */
    fun toJson(withApp: Boolean = true): JSONObject = JSONObject().apply {
        put("days", days); put("max_pages", maxPages); put("delay_seconds", delaySeconds)
        put("area_id", areaId); put("city_name", cityName); put("include_remote", includeRemote)
        put("excluded_employers", JSONArray(excludedEmployers))
        put("include_title_words", JSONArray(includeTitleWords))
        put("exclude_title_words", JSONArray(excludeTitleWords))
        if (!withApp) put("output_files", JSONObject().put("markdown", "vacancies.md").put("json", "vacancies.json")
            .put("seen", "seen_ids.txt").put("debug", "debug.html"))
        put("sections", JSONArray().apply {
            sections.forEach { s ->
                put(JSONObject().apply {
                    put("name", s.name); put("kind", s.kind)
                    put("queries", JSONArray(s.queries))
                    put("allowed_experience", JSONArray(s.allowedExperience))
                    put("include_title_words", JSONArray(s.includeTitleWords))
                    put("exclude_title_words", JSONArray(s.excludeTitleWords))
                    if (withApp) put("preset", s.presetId)
                })
            }
        })
        if (withApp) {
            put("sources", JSONArray(sources)); put("keywords", JSONArray(keywords))
            put("tg_channels", JSONArray(tgChannels)); put("unknown_experience", unknownExperience)
            // 1.4: какие источники приложение знало при сохранении — новые сайты из следующих версий включатся один раз.
            put("known_sources", JSONArray(SourceCatalog.ALL.map { it.id }))
            if (tgChannelInfo.isNotEmpty()) put("tg_channel_info", TgChannels.toJson(tgChannelList()))
        }
    }

    /** Та же проверка, что validate_config() в hh_parser.py. Бросает IllegalArgumentException с текстом на русском. */
    fun validate(): AppConfig {
        fun require(ok: Boolean, msg: String) { if (!ok) throw IllegalArgumentException("Настройки: $msg") }
        require(days in 1..365, "дней: целое 1–365")
        require(maxPages in 1..5, "страниц: целое 1–5")
        require(delaySeconds in 3.0..3600.0, "пауза: число 3–3600 секунд")
        require(areaId.isEmpty() || (areaId.all { it.isDigit() } && areaId.length <= 9 && areaId.toLong() > 0), "ID региона: положительное число или пусто")
        require(areaId.isEmpty() || cityName.isNotBlank(), "укажите название города для выбранного региона")
        require(areaId.isNotEmpty() || includeRemote, "выберите регион или включите удалёнку")
        require(sections.size <= 30, "не больше 30 разделов")
        sections.forEach { s ->
            require(s.name.isNotBlank(), "пустое имя раздела")
            require(s.kind in KINDS, "неверный тип раздела")
            require(s.queries.isNotEmpty(), "у раздела «${s.name}» нет запросов")
            require(s.allowedExperience.isNotEmpty(), "у раздела «${s.name}» не выбран опыт")
            require(EXPERIENCE_NAMES.keys.containsAll(s.allowedExperience), "неверный код опыта")
        }
        require(sections.map { it.name }.toSet().size == sections.size, "имена разделов должны различаться")
        require(sources.isNotEmpty(), "включите хотя бы один источник")
        require(SourceCatalog.IDS.containsAll(sources), "неизвестный источник")
        require(keywords.size <= 40, "не больше 40 ключевых слов")
        require("telegram" !in sources || enabledTgChannels().isNotEmpty(),
            if (tgChannels.isEmpty()) "нужен хотя бы один Telegram-канал" else "нужен хотя бы один включённый Telegram-канал")
        require(tgChannels.size <= 40, "не больше 40 Telegram-каналов")
        tgChannels.forEach { require(TG_NAME.matches(it), "неверное имя Telegram-канала «$it» (латиница, цифры, _)") }
        return this
    }

    companion object {
        val KINDS = setOf("development", "ai", "admin", "custom")
        val TG_NAME = Regex("[A-Za-z][A-Za-z0-9_]{3,63}")

        /** «@name», «t.me/name», «https://t.me/s/name» → «name». */
        fun normalizeChannel(s: String): String = s.trim().removePrefix("https://").removePrefix("http://")
            .removePrefix("t.me/").removePrefix("s/").removePrefix("@").trim('/').substringBefore('?').substringBefore('/')

        fun fromJson(o: JSONObject): AppConfig {
            val d = AppConfig()
            fun list(obj: JSONObject, key: String, def: List<String>): List<String> {
                val a = obj.optJSONArray(key) ?: return def
                return (0 until a.length()).map { a.optString(it, "") }.map { it.trim() }.filter { it.isNotEmpty() }
            }
            val secs = o.optJSONArray("sections")?.let { a ->
                (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { s ->
                    Section(
                        name = s.optString("name", ""), kind = s.optString("kind", "custom"),
                        queries = list(s, "queries", emptyList()),
                        allowedExperience = list(s, "allowed_experience", emptyList()),
                        includeTitleWords = list(s, "include_title_words", emptyList()),
                        excludeTitleWords = list(s, "exclude_title_words", emptyList()),
                    ).let { sec -> sec.copy(preset = s.optString("preset", "").ifEmpty { Presets.infer(sec.kind, sec.name) }) }
                }
            } ?: d.sections
            return AppConfig(
                days = o.optInt("days", d.days), maxPages = o.optInt("max_pages", d.maxPages),
                delaySeconds = o.optDouble("delay_seconds", d.delaySeconds),
                areaId = o.optString("area_id", d.areaId), cityName = o.optString("city_name", d.cityName),
                includeRemote = o.optBoolean("include_remote", d.includeRemote),
                excludedEmployers = list(o, "excluded_employers", d.excludedEmployers),
                includeTitleWords = list(o, "include_title_words", d.includeTitleWords),
                excludeTitleWords = list(o, "exclude_title_words", d.excludeTitleWords),
                sections = secs,
                sources = (if (o.has("sources")) SourceCatalog.migrate(list(o, "sources", d.sources), o.optJSONArray("known_sources")?.let { list(o, "known_sources", emptyList()) })
                    else d.sources).filter { it in SourceCatalog.IDS }.distinct().ifEmpty { d.sources },
                keywords = list(o, "keywords", d.keywords),
                tgChannels = list(o, "tg_channels", d.tgChannels).map { normalizeChannel(it) }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() },
                unknownExperience = o.optBoolean("unknown_experience", d.unknownExperience),
                tgChannelInfo = TgChannels.fromJson(o.optJSONArray("tg_channel_info")),
            )
        }
    }
}

val EXPERIENCE_NAMES = linkedMapOf(
    "noExperience" to "Нет опыта",
    "between1And3" to "От 1 года до 3 лет",
    "between3And6" to "От 3 до 6 лет",
    "moreThan6" to "Более 6 лет",
)






/** Ключевые слова для сайтов без синтаксиса hh.ru; если не заданы — слова из запросов разделов. */
fun AppConfig.effectiveKeywords(): List<String> =
    keywords.ifEmpty { sections.flatMap { Classifier.sectionTerms(it) }.map { it.replace("\"", "").trim() }.filter { it.length >= 2 }.distinctBy { Classifier.lower(it) }.take(15) }

/** Поиск настроен: есть хотя бы один раздел. Свежая установка начинает с пустых настроек. */
val AppConfig.isConfigured: Boolean get() = sections.isNotEmpty()

const val NOT_CONFIGURED = "Поиск не настроен: откройте «Настройки» и добавьте хотя бы один раздел (тип вакансий), при желании — регион и исключения."

/** Миграция v1.3: добавить исключение 1С/1C в сохранённые настройки, если его там нет. */
fun AppConfig.withOneCExcluded(): AppConfig {
    val have = excludeTitleWords.map { Classifier.lower(it).trim() }.toSet()
    val add = listOf("1С", "1C").filter { Classifier.lower(it) !in have }
    return if (add.isEmpty()) this else copy(excludeTitleWords = excludeTitleWords + add)
}
