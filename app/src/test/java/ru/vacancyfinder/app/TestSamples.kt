package ru.vacancyfinder.app

// Тестовый набор настроек (пример конфигурации для parity-тестов с Python-скриптом).
// В приложении настройки по умолчанию пустые — см. AppConfig.

val SAMPLE_EXCLUDED_EMPLOYERS = listOf(
    "алабуг", "сбер", "sber", "т банк", "тбанк", "тинькофф", "t bank", "tbank", "tinkoff",
    "мтс банк", "мтсбанк", "втб", "vtb", "альфа банк", "альфабанк", "alfa bank", "alfabank",
    "газпромбанк", "газпром банк", "gazprombank", "россельхоз", "рсхб", "домклик", "domclick",
    "псб", "промсвязьбанк",
)

val SAMPLE_SECTIONS = listOf(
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

val SAMPLE_KEYWORDS = listOf(
    "junior", "стажер", "программист", "разработчик", "frontend", "backend", "python", "react",
    "fullstack", "devops", "системный администратор", "вайб-кодер", "n8n", "no-code", "AI",
)

val SAMPLE_TG_CHANNELS = listOf(
    "jobforjunior", "jun_jobs", "frontend_job",
    "pythonrabota", "remote_it", "ai_jobs_ru", "nocode_jobs", "n8n_jobs", "vibe_coding_jobs",
    "habr_career", "it_vacancy", "itjobs_ru", "getitrussia",
)

val SAMPLE_EXCLUDE_TITLE_WORDS = listOf("c", "c++", "с++", "c/c++", "си", "1С", "1C")

fun sampleConfig(
    days: Int = 3, maxPages: Int = 3, delaySeconds: Double = 3.0,
    areaId: String = "2", cityName: String = "Санкт-Петербург", includeRemote: Boolean = true,
    excludedEmployers: List<String> = SAMPLE_EXCLUDED_EMPLOYERS, includeTitleWords: List<String> = emptyList(),
    excludeTitleWords: List<String> = SAMPLE_EXCLUDE_TITLE_WORDS, sections: List<Section> = SAMPLE_SECTIONS,
    sources: List<String> = SourceCatalog.DEFAULT_ON, keywords: List<String> = SAMPLE_KEYWORDS,
    tgChannels: List<String> = SAMPLE_TG_CHANNELS, unknownExperience: Boolean = true,
) = AppConfig(days, maxPages, delaySeconds, areaId, cityName, includeRemote, excludedEmployers, includeTitleWords, excludeTitleWords, sections, sources, keywords, tgChannels, unknownExperience)
