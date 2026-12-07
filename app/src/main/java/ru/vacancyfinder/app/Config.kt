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
    val areaId: String = "2",
    val cityName: String = "Санкт-Петербург",
    val includeRemote: Boolean = true,
    val excludedEmployers: List<String> = DEFAULT_EXCLUDED_EMPLOYERS,
    val includeTitleWords: List<String> = emptyList(),
    val excludeTitleWords: List<String> = DEFAULT_EXCLUDE_TITLE_WORDS,
    val sections: List<Section> = DEFAULT_SECTIONS,
    /** Включённые источники (id из SourceCatalog). */
    val sources: List<String> = SourceCatalog.DEFAULT_ON,
    /** Ключевые слова для сайтов без синтаксиса hh.ru (Habr, GeekJob, Труд всем, rabota.ru, SuperJob). */
    val keywords: List<String> = DEFAULT_KEYWORDS,
    /** Публичные Telegram-каналы с вакансиями (читаются через t.me/s/канал). */
    val tgChannels: List<String> = DEFAULT_TG_CHANNELS,
    /** Опыт не указан на сайте → считать «1–3 года» (иначе такие вакансии пропускаются). */
    val unknownExperience: Boolean = true,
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
        }
    }

    /** Та же проверка, что validate_config() в hh_parser.py. Бросает IllegalArgumentException с текстом на русском. */
    fun validate(): AppConfig {
        fun require(ok: Boolean, msg: String) { if (!ok) throw IllegalArgumentException("Настройки: $msg") }
        require(days in 1..365, "дней: целое 1–365")
        require(maxPages in 1..5, "страниц: целое 1–5")
        require(delaySeconds in 3.0..3600.0, "пауза: число 3–3600 секунд")
        require(areaId.isNotEmpty() && areaId.all { it.isDigit() } && areaId.toLong() > 0, "ID региона: положительное число")
        require(cityName.isNotBlank(), "город: непустая строка")
        require(sections.isNotEmpty(), "нужен хотя бы один раздел")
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
        val needKeywords = sources.any { it in SourceCatalog.KEYWORD_SOURCES }
        require(!needKeywords || keywords.isNotEmpty(), "нужны ключевые слова для Habr/GeekJob/Труд всем/rabota.ru/SuperJob")
        require(keywords.size <= 40, "не больше 40 ключевых слов")
        require("telegram" !in sources || tgChannels.isNotEmpty(), "нужен хотя бы один Telegram-канал")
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
                sources = list(o, "sources", d.sources).filter { it in SourceCatalog.IDS }.distinct().ifEmpty { d.sources },
                keywords = list(o, "keywords", d.keywords),
                tgChannels = list(o, "tg_channels", d.tgChannels).map { normalizeChannel(it) }.filter { it.isNotEmpty() }.distinct(),
                unknownExperience = o.optBoolean("unknown_experience", d.unknownExperience),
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

val DEFAULT_EXCLUDED_EMPLOYERS = listOf(
    "алабуг", "сбер", "sber", "т банк", "тбанк", "тинькофф", "t bank", "tbank", "tinkoff",
    "мтс банк", "мтсбанк", "втб", "vtb", "альфа банк", "альфабанк", "alfa bank", "alfabank",
    "газпромбанк", "газпром банк", "gazprombank", "россельхоз", "рсхб", "домклик", "domclick",
    "псб", "промсвязьбанк",
)

val DEFAULT_SECTIONS = listOf(
    Section(
        "Разработка", "development",
        listOf(
            "frontend OR фронтенд OR backend OR бэкенд OR fullstack OR фулстек",
            "Python OR React OR JavaScript OR TypeScript OR Node.js",
            "программист",
        ),
        listOf("noExperience", "between1And3"), preset = "dev",
    ),
    Section(
        "Вайбкодинг и AI", "ai",
        listOf(
            "\"vibe coder\" OR вайбкодер OR вайбкодинг OR low-code OR no-code",
            "\"AI developer\" OR \"AI engineer\" OR \"prompt engineer\" OR \"промпт инженер\"",
            "n8n OR \"Make.com\" OR \"Make\" OR \"ИИ разработчик\" OR \"разработчик ИИ\"",
        ),
        listOf("noExperience", "between1And3"), preset = "ai",
    ),
    Section(
        "DevOps, SRE и администрирование", "admin",
        listOf(
            "DevOps OR SRE OR Docker OR Kubernetes OR \"CI/CD\" OR Linux",
            "\"системный администратор\" OR сисадмин OR эникейщик OR \"сетевой инженер\"",
            "\"помощник системного администратора\" OR \"младший системный администратор\"",
            "\"монтажник слаботочных\" OR \"монтажник СКС\" OR \"техник ЦОД\"",
            "\"оператор ЧПУ\" OR \"наладчик ЧПУ\" OR \"оператор станков\" OR \"наладчик станков\"",
            "\"техник терминалов\" OR \"техник банкоматов\" OR \"сервисный инженер\" OR \"техник касс\"",
        ),
        listOf("noExperience"), preset = "devops",
    ),
)

/** Ключевые слова по умолчанию — как в ежедневной подборке (Habr, rabota.ru, SuperJob, Труд всем). */
val DEFAULT_KEYWORDS = listOf(
    "junior", "стажер", "программист", "разработчик", "frontend", "backend", "python", "react",
    "fullstack", "devops", "системный администратор", "вайб-кодер", "n8n", "no-code", "AI",
)

/** Каналы, которые читает ежедневная подборка (только публичные, без входа в Telegram). */
val DEFAULT_TG_CHANNELS = listOf(
    "jobforjunior", "jun_jobs", "frontend_job",
    "pythonrabota", "remote_it", "ai_jobs_ru", "nocode_jobs", "n8n_jobs", "vibe_coding_jobs",
    "habr_career", "it_vacancy", "itjobs_ru", "getitrussia",
)

/** Слова-исключения по умолчанию. 1С — кириллицей и латиницей (в названиях встречаются оба написания). */
val DEFAULT_EXCLUDE_TITLE_WORDS = listOf("c", "c++", "с++", "c/c++", "си", "1С", "1C")

/** Миграция v1.3: добавить исключение 1С/1C в сохранённые настройки, если его там нет. */
fun AppConfig.withOneCExcluded(): AppConfig {
    val have = excludeTitleWords.map { Classifier.lower(it).trim() }.toSet()
    val add = listOf("1С", "1C").filter { Classifier.lower(it) !in have }
    return if (add.isEmpty()) this else copy(excludeTitleWords = excludeTitleWords + add)
}
