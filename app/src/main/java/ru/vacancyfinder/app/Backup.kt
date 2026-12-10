package ru.vacancyfinder.app

import org.json.JSONArray
import org.json.JSONObject

/** Всё, что сохраняется в файл резервной копии. */
data class BackupState(
    val config: AppConfig,
    val darkTheme: Boolean = false,
    val onlyNew: Boolean = false,
    val backgroundEnabled: Boolean = false,
    val backgroundHours: Int = 4,
    val logging: Boolean = false,
    val seenIds: List<String>? = null, // null — список просмотренных не сохраняли
    val fromPythonConfig: Boolean = false,
)

/**
 * Формат файла:
 * { "format": "vacancy-finder-settings", "schema_version": 1, "app_version": "...", "exported_at": "...",
 *   "config": { …ровно формат config.json Python-скрипта… },
 *   "app": { "section_presets": [...], "dark_theme": false, ... },
 *   "seen_ids": [...]   // необязательно }
 * Восстановление принимает и такой файл, и «голый» config.json от hh_parser.py.
 */
object Backup {
    const val FORMAT = "vacancy-finder-settings"
    const val SCHEMA_VERSION = 1

    fun export(state: BackupState, appVersion: String, exportedAt: String): String {
        val o = JSONObject()
        o.put("format", FORMAT); o.put("schema_version", SCHEMA_VERSION)
        o.put("app_version", appVersion); o.put("exported_at", exportedAt)
        o.put("config", state.config.toJson(withApp = false))
        o.put("app", JSONObject().apply {
            put("section_presets", JSONArray(state.config.sections.map { it.presetId }))
            put("dark_theme", state.darkTheme); put("only_new", state.onlyNew)
            put("background_enabled", state.backgroundEnabled); put("background_hours", state.backgroundHours)
            put("logging", state.logging)
            put("sources", JSONArray(state.config.sources)); put("keywords", JSONArray(state.config.keywords))
            put("known_sources", JSONArray(SourceCatalog.ALL.map { it.id }))
            put("tg_channels", JSONArray(state.config.tgChannels)); put("unknown_experience", state.config.unknownExperience)
            // 1.3: выключатели и сведения о каналах (название, аватар, последний пост, итог проверки).
            if (state.config.tgChannelInfo.isNotEmpty()) put("tg_channel_info", TgChannels.toJson(state.config.tgChannelList()))
        })
        state.seenIds?.let { o.put("seen_ids", JSONArray(it.sorted())) }
        return o.toString(2)
    }

    private fun bad(msg: String): Nothing = throw IllegalArgumentException(msg)

    fun parse(text: String): BackupState {
        val root = try { JSONObject(text.trim().removePrefix("\uFEFF")) } catch (e: Exception) {
            bad("Файл не похож на настройки: это не JSON-объект.")
        }
        val isBackup = root.has("format") || root.has("config")
        if (isBackup) {
            if (root.optString("format") != FORMAT && root.optString("format") != "hh-vacancies-settings") bad("Неизвестный формат файла «${root.optString("format")}».")
            val ver = root.optInt("schema_version", -1)
            if (ver < 1) bad("В файле нет версии схемы.")
            if (ver > SCHEMA_VERSION) bad("Файл создан более новой версией приложения (схема $ver). Обновите приложение.")
        } else if (!root.has("sections")) {
            bad("В файле нет настроек поиска (нет поля sections).")
        }
        val cfgJson = if (isBackup) root.optJSONObject("config") ?: bad("В файле нет блока config.") else root
        val app = root.optJSONObject("app") ?: JSONObject()
        if (cfgJson.optJSONArray("sections") == null) bad("Поле sections должно быть списком разделов.")
        cfgJson.optJSONArray("sections")?.let { arr ->
            for (i in 0 until arr.length()) if (arr.optJSONObject(i) == null) bad("Раздел №${i + 1} записан неверно.")
        }
        var config = AppConfig.fromJson(cfgJson)
        app.optJSONArray("section_presets")?.let { p ->
            config = config.copy(sections = config.sections.mapIndexed { i, s ->
                val id = p.optString(i, "")
                if (Presets.byId(id) != null) s.copy(preset = id) else s
            })
        }
        fun strings(key: String) = app.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } }
        strings("sources")?.let { config = config.copy(sources = SourceCatalog.migrate(it, strings("known_sources"))) }
        strings("keywords")?.let { config = config.copy(keywords = it) }
        strings("tg_channels")?.let { l -> config = config.copy(tgChannels = l.map { AppConfig.normalizeChannel(it) }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }) }
        app.optJSONArray("tg_channel_info")?.let { config = config.copy(tgChannelInfo = TgChannels.fromJson(it)) }
        if (app.has("unknown_experience")) config = config.copy(unknownExperience = app.optBoolean("unknown_experience", true))
        try { config.validate() } catch (e: IllegalArgumentException) { bad("Ошибка в файле. ${e.message}") }
        val hours = app.optInt("background_hours", 4)
        val seen = root.optJSONArray("seen_ids")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } }
        return BackupState(
            config = config,
            darkTheme = app.optBoolean("dark_theme", false),
            onlyNew = app.optBoolean("only_new", false),
            backgroundEnabled = app.optBoolean("background_enabled", false),
            backgroundHours = if (hours in 1..24) hours else 4,
            logging = app.optBoolean("logging", false),
            seenIds = seen,
            fromPythonConfig = !isBackup,
        )
    }

    fun summary(s: BackupState): String = buildString {
        if (s.fromPythonConfig) append("Файл config.json Python-скрипта.\n")
        append(if (s.config.areaId.isEmpty()) "Регион: не выбран (только удалёнка)" else "Регион: ${s.config.cityName} (ID ${s.config.areaId})")
        append(if (s.config.includeRemote) " + удалёнка\n" else "\n")
        append("Свежесть: ${s.config.days} дн., страниц: ${s.config.maxPages}\n")
        append("Источники: ${s.config.sources.joinToString(", ") { SourceCatalog.title(it) }}\n")
        append("Разделы (${s.config.sections.size}): ${s.config.sections.joinToString(", ") { it.name }}\n")
        append("Исключено компаний: ${s.config.excludedEmployers.size}, слов: ${s.config.excludeTitleWords.size}\n")
        if (!s.fromPythonConfig) append("Тема: ${if (s.darkTheme) "тёмная" else "светлая"}, фоновая проверка: ${if (s.backgroundEnabled) "каждые ${s.backgroundHours} ч" else "выкл."}\n")
        append(if (s.seenIds != null) "Просмотренных вакансий: ${s.seenIds.size} (заменят текущий список)" else "Список просмотренных не меняется")
    }
}
