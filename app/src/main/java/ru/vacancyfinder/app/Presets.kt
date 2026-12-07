package ru.vacancyfinder.app

/** Готовый тип раздела: при выборе заполняет запросы и фильтры (их можно править). */
data class SectionPreset(
    val id: String,
    val title: String,
    val kind: String, // логика классификации: development | ai | admin | custom
    val queries: List<String>,
    val allowedExperience: List<String> = listOf("noExperience", "between1And3"),
    val includeTitleWords: List<String> = emptyList(),
    val excludeTitleWords: List<String> = emptyList(),
) {
    fun toSection(name: String = title) = Section(name, kind, queries, allowedExperience, includeTitleWords, excludeTitleWords, id)
}

object Presets {
    private val JR = listOf("noExperience", "between1And3")
    private val ANY = EXPERIENCE_NAMES.keys.toList()

    val ALL: List<SectionPreset> = listOf(
        SectionPreset("dev", "Разработка (junior)", "development", listOf(
            "программист OR разработчик OR developer",
            "frontend OR backend OR fullstack OR фронтенд OR бэкенд"), JR),
        SectionPreset("frontend", "Frontend", "custom", listOf(
            "frontend OR фронтенд OR \"front-end\" OR React OR Vue OR Angular",
            "верстальщик OR \"HTML-верстальщик\" OR JavaScript OR TypeScript")),
        SectionPreset("backend", "Backend", "custom", listOf(
            "backend OR бэкенд OR бекенд OR \"back-end\"",
            "Python OR Java OR Go OR Golang OR PHP OR \"Node.js\" OR \".NET\"")),
        SectionPreset("fullstack", "Fullstack", "custom", listOf("fullstack OR фулстек OR \"full stack\" OR \"full-stack\"")),
        SectionPreset("mobile", "Мобильная разработка", "custom", listOf(
            "Android OR iOS OR Kotlin OR Swift OR Flutter OR \"React Native\"",
            "\"мобильный разработчик\" OR \"разработчик мобильных приложений\"")),
        SectionPreset("ai", "Вайбкодинг и AI", "ai", listOf(
            "\"AI developer\" OR \"prompt engineer\" OR \"промпт инженер\" OR \"разработчик ИИ\"",
            "low-code OR no-code OR n8n OR вайбкодинг"), JR),
        SectionPreset("devops", "DevOps, SRE и администрирование", "admin", listOf(
            "DevOps OR SRE OR Kubernetes OR \"CI/CD\"",
            "\"системный администратор\" OR сисадмин OR \"сетевой инженер\""), listOf("noExperience")),
        SectionPreset("qa", "Тестирование / QA", "custom", listOf(
            "QA OR тестировщик OR \"инженер по тестированию\" OR \"специалист по тестированию\"",
            "\"QA automation\" OR AQA OR автотестировщик OR \"автоматизация тестирования\"")),
        SectionPreset("data", "Аналитика данных", "custom", listOf(
            "\"аналитик данных\" OR \"data analyst\" OR \"BI-аналитик\" OR \"BI аналитик\"",
            "\"data scientist\" OR \"data engineer\" OR \"ML engineer\" OR \"машинное обучение\"")),
        SectionPreset("analyst", "Системная и бизнес-аналитика", "custom", listOf(
            "\"системный аналитик\" OR \"бизнес-аналитик\" OR \"бизнес аналитик\" OR \"business analyst\" OR \"system analyst\"",
            "\"продуктовый аналитик\" OR \"аналитик требований\"")),
        SectionPreset("design", "Дизайн, UX/UI", "custom", listOf(
            "дизайнер OR \"UX/UI\" OR \"UI/UX\" OR \"веб-дизайнер\" OR \"product designer\"",
            "\"графический дизайнер\" OR \"дизайнер интерфейсов\" OR иллюстратор OR \"motion-дизайнер\"")),
        SectionPreset("support", "Техподдержка", "custom", listOf(
            "\"техническая поддержка\" OR \"технической поддержки\" OR helpdesk OR \"service desk\" OR support",
            "\"специалист поддержки\" OR \"оператор поддержки\" OR \"инженер поддержки\"")),
        SectionPreset("1c", "1С", "custom", listOf("1С OR 1C OR \"программист 1С\" OR \"разработчик 1С\" OR \"консультант 1С\"")),
        SectionPreset("infosec", "Информационная безопасность", "custom", listOf(
            "\"информационной безопасности\" OR \"информационная безопасность\" OR пентестер OR pentest",
            "SOC OR \"security engineer\" OR \"аналитик SOC\" OR \"специалист по защите информации\"")),
        SectionPreset("gamedev", "GameDev", "custom", listOf(
            "Unity OR \"Unreal Engine\" OR \"game developer\" OR \"разработчик игр\"",
            "геймдизайнер OR \"game designer\" OR \"гейм-дизайнер\" OR \"3D-художник\"")),
        SectionPreset("pm", "Менеджмент проектов", "custom", listOf(
            "\"менеджер проектов\" OR \"project manager\" OR \"руководитель проектов\" OR \"scrum master\"",
            "\"product manager\" OR \"продакт-менеджер\" OR \"менеджер продукта\" OR \"project coordinator\"")),
        SectionPreset("marketing", "Маркетинг", "custom", listOf(
            "маркетолог OR \"интернет-маркетолог\" OR SMM OR таргетолог OR SEO",
            "\"контент-менеджер\" OR копирайтер OR \"email-маркетолог\" OR \"PR-менеджер\"")),
        SectionPreset("sales", "Продажи", "custom", listOf(
            "\"менеджер по продажам\" OR \"специалист по продажам\" OR \"менеджер по работе с клиентами\"",
            "\"аккаунт-менеджер\" OR \"account manager\" OR \"менеджер активных продаж\"")),
        SectionPreset("workers", "Рабочие специальности", "custom", listOf(
            "электромонтажник OR электрик OR слесарь OR сварщик OR монтажник OR наладчик",
            "\"оператор станков\" OR кладовщик OR комплектовщик OR водитель OR курьер")),
        SectionPreset("custom", "Свой раздел", "custom", emptyList()),
    )

    fun byId(id: String?): SectionPreset? = ALL.firstOrNull { it.id == id }

    /** Миграция старых настроек (без поля preset): по типу, затем по названию. */
    fun infer(kind: String, name: String): String = when (kind) {
        "development" -> "dev"
        "ai" -> "ai"
        "admin" -> "devops"
        else -> ALL.firstOrNull { it.kind == "custom" && it.title.equals(name.trim(), ignoreCase = true) }?.id ?: "custom"
    }
}
