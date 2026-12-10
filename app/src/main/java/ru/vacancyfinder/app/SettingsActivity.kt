package ru.vacancyfinder.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.AutoCompleteTextView
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Filter
import android.widget.Filterable
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.time.LocalDate
import java.time.OffsetDateTime

/** Экран настроек: регион по названию, универсальные разделы, фон, резервная копия, логирование. */
class SettingsActivity : Activity() {
    private lateinit var store: Store
    private lateinit var form: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var pal: Palette
    private var appliedDark = false

    private class SectionViews(
        val preset: String, val kind: String, val name: EditText, val queries: EditText,
        val exp: Map<String, CheckBox>, val include: EditText, val exclude: EditText,
    )

    private lateinit var days: EditText
    private lateinit var pages: EditText
    private lateinit var delay: EditText
    private lateinit var region: AutoCompleteTextView
    private lateinit var regionInfo: TextView
    private lateinit var area: EditText
    private lateinit var remote: Switch
    private lateinit var employers: EditText
    private lateinit var excludeWords: EditText
    private lateinit var includeWords: EditText
    private lateinit var bg: Switch
    private lateinit var bgHours: EditText
    private lateinit var logSize: TextView
    private val sourceSwitches = LinkedHashMap<String, Switch>()
    private lateinit var keywords: EditText
    private lateinit var tgButton: Button
    private lateinit var unknownExp: Switch
    private val sectionViews = mutableListOf<SectionViews>()
    private val sectionHeaders = mutableListOf<View>()
    private var pendingIncludeSeen = false

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        AppTheme.apply(this)
        appliedDark = AppTheme.isDark(this)
        super.onCreate(savedInstanceState)
        store = Store(this)
        pal = AppTheme.palette(this)
        title = "Настройки поиска"
        form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(8), dp(14), dp(32)) }
        scroll = ScrollView(this).apply { id = R.id.settings_scroll; addView(form) }
        setContentView(scroll)
        val draft = savedInstanceState?.getString("draft")?.let {
            try { AppConfig.fromJson(JSONObject(it)) } catch (e: Exception) { null }
        }
        pendingIncludeSeen = savedInstanceState?.getBoolean("include_seen") ?: false
        build(draft ?: store.config, savedInstanceState?.getBoolean("bg") ?: store.backgroundEnabled,
            savedInstanceState?.getString("bg_hours") ?: store.backgroundHours.toString())
        savedInstanceState?.let { b ->
            // Сырой текст числовых полей — чтобы не потерять даже недописанное значение.
            b.getString("days")?.let { days.setText(it) }; b.getString("pages")?.let { pages.setText(it) }
            b.getString("delay")?.let { delay.setText(it) }; b.getString("area")?.let { area.setText(it) }
            b.getString("region")?.let { region.setText(it, false) }
        }
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("draft", draft().toJson().toString())
        out.putBoolean("bg", bg.isChecked); out.putString("bg_hours", bgHours.text.toString())
        out.putString("days", days.text.toString()); out.putString("pages", pages.text.toString())
        out.putString("delay", delay.text.toString()); out.putString("area", area.text.toString())
        out.putString("region", region.text.toString()); out.putBoolean("include_seen", pendingIncludeSeen)
    }

    override fun onResume() {
        super.onResume()
        if (AppTheme.isDark(this) != appliedDark) { recreate(); return }
        updateLogSize()
        if (::tgButton.isInitialized) tgButton.text = tgButtonText(store.config)
    }

    override fun onCreateOptionsMenu(menu: android.view.Menu): Boolean { AppTheme.addToggle(this, menu); return true }
    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean =
        AppTheme.handle(this, item) || super.onOptionsItemSelected(item)

    // ---------- построение формы ----------
    private fun header(t: String) = TextView(this).apply {
        text = t; textSize = 18f; setTypeface(null, Typeface.BOLD); setTextColor(pal.header); setPadding(0, dp(18), 0, dp(4))
    }.also { form.addView(it) }

    private fun hint(t: String) = TextView(this).apply { text = t; textSize = 12f; setTextColor(pal.muted) }.also { form.addView(it) }

    private fun label(t: String) = TextView(this).apply { text = t; textSize = 14f; setTextColor(pal.secondary); setPadding(0, dp(8), 0, 0) }
        .also { form.addView(it) }

    private fun field(lbl: String, value: String, type: Int = InputType.TYPE_CLASS_TEXT, lines: Int = 1): EditText {
        label(lbl)
        return EditText(this).apply {
            setText(value)
            inputType = if (lines > 1) type or InputType.TYPE_TEXT_FLAG_MULTI_LINE else type
            if (lines > 1) { minLines = 2; maxLines = lines; isSingleLine = false }
            isSaveEnabled = false // состояние восстанавливаем сами (draft)
            form.addView(this)
        }
    }

    private fun button(t: String, parent: ViewGroup = form, weight: Boolean = false, onClick: () -> Unit) =
        Button(this).apply { text = t; isSaveEnabled = false; setOnClickListener { onClick() } }.also {
            if (weight) parent.addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) else parent.addView(it)
        }

    private fun lines(e: EditText): List<String> = e.text.toString().split('\n').map { it.trim() }.filter { it.isNotEmpty() }

    private fun build(c: AppConfig, bgEnabled: Boolean, bgHoursText: String) {
        form.removeAllViews(); sectionViews.clear(); sectionHeaders.clear()
        header("Общие")
        days = field("Свежесть, дней (1–365)", c.days.toString(), InputType.TYPE_CLASS_NUMBER)
        pages = field("Страниц на запрос (1–5, по 50 вакансий)", c.maxPages.toString(), InputType.TYPE_CLASS_NUMBER)
        delay = field("Пауза между запросами, сек (не меньше 3)", trimNum(c.delaySeconds), InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)

        header("Источники")
        sourceSwitches.clear()
        for (info in SourceCatalog.ALL) {
            sourceSwitches[info.id] = Switch(this).apply {
                text = info.title; textSize = 16f; isChecked = info.id in c.sources; isSaveEnabled = false; setPadding(0, dp(10), 0, 0)
                form.addView(this)
            }
            hint(info.note)
        }
        keywords = field("Ключевые слова для Habr, GeekJob, Труд всем, rabota.ru, SuperJob, remote-job.ru (по одному в строке; пусто — слова из запросов разделов)", c.keywords.joinToString("\n"), lines = 8)
        hint("На этих сайтах нет синтаксиса OR, поэтому ищем по простым словам, а раздел определяется по названию вакансии — по тем же правилам, что и для hh.ru.")
        tgButton = button(tgButtonText(store.config)) { startActivity(Intent(this, TgChannelsActivity::class.java)) }.apply { isAllCaps = false }
        hint("Список каналов, выключатели, проверка каналов и подборка для старта. Изменения на экране каналов сохраняются сразу.")
        unknownExp = Switch(this).apply {
            text = "Если сайт не указал опыт — считать «1–3 года»"; isChecked = c.unknownExperience; isSaveEnabled = false; setPadding(0, dp(10), 0, 0)
            form.addView(this)
        }
        hint("Выключите, чтобы показывать только вакансии с явно указанным опытом. Требование «от 3 лет» в описании распознаётся и исключается.")

        header("Регион")
        label("Город или регион — начните вводить название")
        region = AutoCompleteTextView(this).apply {
            setText(c.cityName, false); threshold = 2; isSaveEnabled = false; isSingleLine = true
            hint = "Например: Санкт-Петербург, Колпино, Казань"
            val adapter = AreaAdapter()
            setAdapter(adapter)
            setOnItemClickListener { _, _, pos, _ ->
                val a = adapter.getItem(pos)
                setText(a.baseName, false); setSelection(text.length)
                area.setText(a.id)
                Logs.ifEnabled(this@SettingsActivity)?.log("Выбран регион: ${a.display}, ID ${a.id}")
            }
            form.addView(this)
        }
        regionInfo = hint("")
        area = field("ID региона hh.ru (заполняется сам; можно ввести вручную)", c.areaId, InputType.TYPE_CLASS_NUMBER)
        area.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
            override fun afterTextChanged(s: Editable?) = updateRegionInfo()
        })
        updateRegionInfo()
        remote = Switch(this).apply { text = "Искать удалёнку из любого региона"; isChecked = c.includeRemote; isSaveEnabled = false; setPadding(0, dp(10), 0, 0) }
        form.addView(remote)

        header("Исключения")
        employers = field("Исключить компании (по одной в строке, часть названия)", c.excludedEmployers.joinToString("\n"), lines = 8)
        excludeWords = field("Исключить слова в названии (по одному в строке)", c.excludeTitleWords.joinToString("\n"), lines = 6)
        hint("Короткие слова (до 3 букв) и слова с + # / ищутся целиком: «c» не задевает C# и React, «си» — «Системный».")
        includeWords = field("Обязательные слова в названии (пусто — любые)", c.includeTitleWords.joinToString("\n"), lines = 4)

        header("Разделы (${c.sections.size})")
        hint("Нажмите на поле «Тип раздела», чтобы выбрать профессию: запросы заполнятся сами, их можно править.")
        c.sections.forEachIndexed { i, s -> sectionBlock(i, s, c.sections.size) }
        button("+ Добавить раздел") { pickPreset(null) }

        header("Фоновая проверка")
        bg = Switch(this).apply { text = "Проверять новые вакансии в фоне и присылать уведомление"; isChecked = bgEnabled; isSaveEnabled = false }
        form.addView(bg)
        bgHours = field("Интервал проверки, часов (1–24)", bgHoursText, InputType.TYPE_CLASS_NUMBER)
        hint("Android может сдвигать время проверки для экономии батареи.")

        button("Сохранить") { save(silent = false) }
        button("Сбросить к значениям по умолчанию") {
            AlertDialog.Builder(this).setMessage("Вернуть настройки поиска по умолчанию?")
                .setPositiveButton("Да") { _, _ -> store.resetConfig(); rebuild(store.config); toast("Настройки сброшены") }
                .setNegativeButton("Нет", null).show()
        }
        button("Очистить список просмотренных") { store.clearSeen(); toast("Все вакансии снова будут считаться новыми") }

        header("Резервная копия")
        hint("Файл JSON можно сохранить куда угодно (память телефона, Google Диск, Telegram) и потом восстановить. Подходит и config.json от Python-скрипта.")
        button("Сохранить настройки в файл") { askExport() }
        button("Восстановить из файла") { startImport() }

        header("Логирование")
        CheckBox(this).apply {
            text = "Режим логирования"; isChecked = store.logging; isSaveEnabled = false
            setOnCheckedChangeListener { _, on ->
                store.logging = on
                if (on) Logs.get(this@SettingsActivity).log("Логирование включено, версия ${Logs.appVersion(this@SettingsActivity)}")
                updateLogSize()
            }
            form.addView(this)
        }
        hint("Пишутся запросы к сайтам, ответы, время, решения по каждой вакансии и ошибки. Куки и токены вырезаются. Размер — не больше ~2 МБ.")
        logSize = hint("")
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        button("Отправить лог", row, weight = true) { shareLog() }
        button("Очистить лог", row, weight = true) { Logs.get(this).clear(); updateLogSize(); toast("Лог очищен") }
        form.addView(row)
        updateLogSize()
    }

    private fun sectionBlock(i: Int, s: Section, count: Int) {
        val presetId = s.presetId
        val preset = Presets.byId(presetId)
        sectionHeaders.add(header("${i + 1}. ${s.name}"))
        label("Тип раздела")
        form.addView(TextView(this).apply {
            text = "▾  " + (preset?.title ?: "Свой раздел")
            textSize = 16f; setTextColor(pal.link); setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply { cornerRadius = dp(6).toFloat(); setStroke(dp(1), pal.muted); setColor(pal.cardOld) }
            contentDescription = "Тип раздела: ${preset?.title ?: "Свой раздел"}. Нажмите, чтобы выбрать"
            isClickable = true; isFocusable = true
            setOnClickListener { pickPreset(i) }
        })
        val name = field("Название раздела", s.name)
        val q = field("Поисковые запросы hh.ru (по одному в строке, синтаксис hh.ru)", s.queries.joinToString("\n"), lines = 8)
        label("Допустимый опыт")
        val exp = EXPERIENCE_NAMES.mapValues { (code, lbl) ->
            CheckBox(this).apply { text = lbl; isChecked = code in s.allowedExperience; isSaveEnabled = false; form.addView(this) }
        }
        val inc = field("Обязательные слова для раздела", s.includeTitleWords.joinToString("\n"), lines = 3)
        val exc = field("Исключить слова для раздела", s.excludeTitleWords.joinToString("\n"), lines = 3)
        sectionViews.add(SectionViews(presetId, s.kind, name, q, exp, inc, exc))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        button("▲ Выше", row, weight = true) { moveSection(i, -1) }.apply { isEnabled = i > 0 }
        button("▼ Ниже", row, weight = true) { moveSection(i, 1) }.apply { isEnabled = i < count - 1 }
        button("Удалить", row, weight = true) { deleteSection(i) }
        form.addView(row)
    }

    // ---------- черновик (несохранённые правки) ----------
    private fun draft(): AppConfig {
        val cur = store.config
        return AppConfig(
            days = days.text.toString().toIntOrNull() ?: cur.days,
            maxPages = pages.text.toString().toIntOrNull() ?: cur.maxPages,
            delaySeconds = delay.text.toString().replace(',', '.').toDoubleOrNull() ?: cur.delaySeconds,
            areaId = area.text.toString().trim(),
            cityName = region.text.toString().trim(),
            includeRemote = remote.isChecked,
            sources = sourceSwitches.filterValues { it.isChecked }.keys.toList(),
            keywords = lines(keywords),
            // Каналы правятся на отдельном экране и сохраняются там сразу — берём актуальный список из хранилища.
            tgChannels = store.config.tgChannels,
            tgChannelInfo = store.config.tgChannelInfo,
            unknownExperience = unknownExp.isChecked,
            excludedEmployers = lines(employers), excludeTitleWords = lines(excludeWords), includeTitleWords = lines(includeWords),
            sections = sectionViews.map { v ->
                Section(v.name.text.toString().trim(), v.kind, lines(v.queries), v.exp.filterValues { it.isChecked }.keys.toList(),
                    lines(v.include), lines(v.exclude), v.preset)
            },
        )
    }

    private fun rebuild(c: AppConfig, keepScroll: Boolean = true) {
        val y = scroll.scrollY
        val bgOn = bg.isChecked; val hours = bgHours.text.toString()
        build(c, bgOn, hours)
        if (keepScroll) scroll.post { scroll.scrollTo(0, y) }
    }

    private fun uniqueName(base: String, names: List<String>): String {
        if (base !in names) return base
        var n = 2
        while ("$base $n" in names) n++
        return "$base $n"
    }

    private fun pickPreset(index: Int?) {
        val titles = Presets.ALL.map { it.title }.toTypedArray()
        val current = index?.let { sectionViews[it].preset }
        AlertDialog.Builder(this)
            .setTitle(if (index == null) "Новый раздел" else "Тип раздела")
            .setSingleChoiceItems(titles, Presets.ALL.indexOfFirst { it.id == current }) { d, which ->
                d.dismiss()
                val p = Presets.ALL[which]
                val d0 = draft()
                val others = d0.sections.filterIndexed { j, _ -> j != index }.map { it.name }
                val name = uniqueName(if (p.id == "custom") "Мой раздел" else p.title, others)
                val sec = p.toSection(name)
                val list = d0.sections.toMutableList()
                if (index == null) list.add(sec) else list[index] = sec
                rebuild(d0.copy(sections = list), keepScroll = index != null)
                if (index == null) scroll.post { scroll.smoothScrollTo(0, sectionHeaders.lastOrNull()?.top ?: 0) }
                if (p.id == "custom") toast("Впишите поисковые запросы для своего раздела")
            }
            .setNegativeButton("Отмена", null).show()
    }

    private fun moveSection(i: Int, delta: Int) {
        val d0 = draft(); val list = d0.sections.toMutableList()
        val j = i + delta
        if (j !in list.indices) return
        java.util.Collections.swap(list, i, j)
        rebuild(d0.copy(sections = list))
    }

    private fun deleteSection(i: Int) {
        val d0 = draft()
        AlertDialog.Builder(this).setMessage("Удалить раздел «${d0.sections[i].name}»?")
            .setPositiveButton("Удалить") { _, _ -> rebuild(d0.copy(sections = d0.sections.filterIndexed { j, _ -> j != i })) }
            .setNegativeButton("Отмена", null).show()
    }

    // ---------- регион ----------
    private fun updateRegionInfo() {
        if (!::regionInfo.isInitialized) return
        val id = area.text.toString().trim()
        val a = if (id.isEmpty()) null else AreaIndex.get(this).byId(id)
        regionInfo.text = when {
            id.isEmpty() -> "Регион не выбран — ищем только удалённые вакансии. Выберите город из подсказок, чтобы искать и офисные."
            a == null -> "ID $id нет во встроенном справочнике (может быть, это новый регион hh.ru)"
            else -> "ID $id — ${a.display}" + if (a.country != a.name && a.country != a.parent) ", ${a.country}" else ""
        }
    }

    private inner class AreaAdapter : BaseAdapter(), Filterable {
        private var items: List<Area> = emptyList()
        override fun getCount() = items.size
        override fun getItem(position: Int): Area = items[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = (convertView as? TextView) ?: TextView(this@SettingsActivity).apply {
                setPadding(dp(14), dp(12), dp(14), dp(12)); textSize = 15f
            }
            val a = items[position]
            val second = listOf(a.country.takeIf { it.isNotEmpty() && it != a.name && it != a.parent }, "ID ${a.id}").filterNotNull().joinToString(" · ")
            val sp = android.text.SpannableString(a.display + "\n" + second)
            sp.setSpan(android.text.style.RelativeSizeSpan(0.8f), a.display.length + 1, sp.length, 0)
            sp.setSpan(android.text.style.ForegroundColorSpan(pal.muted), a.display.length + 1, sp.length, 0)
            v.text = sp
            v.setTextColor(pal.text)
            return v
        }
        override fun getFilter() = object : Filter() {
            override fun performFiltering(constraint: CharSequence?): FilterResults {
                val q = constraint?.toString() ?: ""
                val offline = AreaIndex.get(this@SettingsActivity).search(q)
                val live = AreaSuggest.fetch(q, Logs.ifEnabled(this@SettingsActivity)) // фоновый поток фильтра
                val list = AreaSuggest.merge(live, offline)
                return FilterResults().apply { values = list; count = list.size }
            }
            @Suppress("UNCHECKED_CAST")
            override fun publishResults(constraint: CharSequence?, results: FilterResults?) {
                items = (results?.values as? List<Area>) ?: emptyList()
                if (items.isEmpty()) notifyDataSetInvalidated() else notifyDataSetChanged()
            }
            override fun convertResultToString(resultValue: Any?) = (resultValue as? Area)?.baseName ?: ""
        }
    }

    // ---------- сохранение ----------
    private fun trimNum(d: Double) = if (d == Math.floor(d)) d.toLong().toString() else d.toString()
    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    private fun save(silent: Boolean): Boolean {
        try {
            if (days.text.toString().toIntOrNull() == null) throw IllegalArgumentException("Настройки: дней — нужно число")
            if (pages.text.toString().toIntOrNull() == null) throw IllegalArgumentException("Настройки: страниц — нужно число")
            if (delay.text.toString().replace(',', '.').toDoubleOrNull() == null) throw IllegalArgumentException("Настройки: пауза — нужно число")
            val cfg = draft().validate()
            val hours = bgHours.text.toString().toIntOrNull()
            if (hours == null || hours !in 1..24) throw IllegalArgumentException("Настройки: интервал — целое 1–24 часа")
            store.config = cfg
            store.backgroundHours = hours
            store.backgroundEnabled = bg.isChecked
            if (bg.isChecked && Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            BackgroundScheduler.apply(this)
            Logs.ifEnabled(this)?.log("Настройки сохранены: разделов ${cfg.sections.size}, регион ${cfg.areaId} (${cfg.cityName}), источники: ${cfg.sources.joinToString()}")
            if (!silent) toast("Сохранено")
            return true
        } catch (e: IllegalArgumentException) {
            toast(e.message ?: "Ошибка в настройках")
            return false
        }
    }

    // ---------- резервная копия ----------
    private fun askExport() {
        val seenCount = store.seen().size
        val cb = CheckBox(this).apply { text = "Включить список просмотренных вакансий ($seenCount)"; isChecked = pendingIncludeSeen }
        val box = LinearLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(cb) }
        AlertDialog.Builder(this).setTitle("Сохранить настройки в файл")
            .setMessage("Сначала будут сохранены текущие изменения на экране.")
            .setView(box)
            .setPositiveButton("Выбрать место") { _, _ ->
                if (!save(silent = true)) return@setPositiveButton
                pendingIncludeSeen = cb.isChecked
                val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/json").putExtra(Intent.EXTRA_TITLE, "vacancy-finder-settings-${LocalDate.now(HhParser.MSK)}.json")
                try { @Suppress("DEPRECATION") startActivityForResult(i, REQ_EXPORT) } catch (e: Exception) { toast("Нет приложения для выбора файла") }
            }
            .setNegativeButton("Отмена", null).show()
    }

    private fun startImport() {
        // Любой файл: провайдеры по-разному помечают .json; содержимое всё равно проверяется.
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        try { @Suppress("DEPRECATION") startActivityForResult(i, REQ_IMPORT) } catch (e: Exception) { toast("Нет приложения для выбора файла") }
    }

    @Deprecated("Activity API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        when (requestCode) {
            REQ_EXPORT -> exportTo(uri)
            REQ_IMPORT -> importFrom(uri)
        }
    }

    private fun currentState(includeSeen: Boolean) = BackupState(
        config = store.config, darkTheme = store.darkTheme, onlyNew = store.onlyNew,
        backgroundEnabled = store.backgroundEnabled, backgroundHours = store.backgroundHours, logging = store.logging,
        seenIds = if (includeSeen) store.seen().toList() else null,
    )

    private fun exportTo(uri: Uri) {
        try {
            val text = Backup.export(currentState(pendingIncludeSeen), Logs.appVersion(this), OffsetDateTime.now(HhParser.MSK).toString())
            val os = try { contentResolver.openOutputStream(uri, "wt") } catch (e: Exception) { contentResolver.openOutputStream(uri, "w") }
            (os ?: throw IllegalStateException("файл не открылся")).use { it.write(text.toByteArray(Charsets.UTF_8)) }
            Logs.ifEnabled(this)?.log("Настройки сохранены в файл (${text.length} симв., просмотренные: $pendingIncludeSeen)")
            toast("Настройки сохранены в файл")
        } catch (e: Exception) {
            Logs.ifEnabled(this)?.error("сохранение в файл", e)
            AlertDialog.Builder(this).setTitle("Не удалось сохранить").setMessage(e.message ?: e.javaClass.simpleName)
                .setPositiveButton("OK", null).show()
        }
    }

    private fun importFrom(uri: Uri) {
        val state = try {
            val bytes = contentResolver.openInputStream(uri)?.use { s ->
                val b = s.readBytes(); if (b.size > 5_000_000) throw IllegalArgumentException("Файл слишком большой для настроек."); b
            } ?: throw IllegalArgumentException("Файл не открылся.")
            Backup.parse(bytes.toString(Charsets.UTF_8))
        } catch (e: Exception) {
            Logs.ifEnabled(this)?.error("восстановление из файла", e)
            AlertDialog.Builder(this).setTitle("Не удалось восстановить")
                .setMessage((if (e is IllegalArgumentException) e.message else null) ?: "Файл повреждён или не является файлом настроек (${e.javaClass.simpleName}).")
                .setPositiveButton("OK", null).show()
            return
        }
        AlertDialog.Builder(this).setTitle("Восстановить настройки?")
            .setMessage(Backup.summary(state) + "\n\nТекущие настройки будут заменены.")
            .setPositiveButton("Восстановить") { _, _ -> apply(state) }
            .setNegativeButton("Отмена", null).show()
    }

    private fun apply(s: BackupState) {
        store.config = s.config
        if (!s.fromPythonConfig) {
            store.onlyNew = s.onlyNew; store.backgroundHours = s.backgroundHours
            store.backgroundEnabled = s.backgroundEnabled; store.logging = s.logging
        }
        s.seenIds?.let { store.replaceSeen(it) }
        BackgroundScheduler.apply(this)
        Logs.ifEnabled(this)?.log("Настройки восстановлены из файла: разделов ${s.config.sections.size}")
        toast("Настройки восстановлены")
        if (!s.fromPythonConfig && s.darkTheme != store.darkTheme) { store.darkTheme = s.darkTheme; recreateClean(); return }
        build(store.config, store.backgroundEnabled, store.backgroundHours.toString())
    }

    /** Пересоздать экран без черновика (после восстановления из файла). */
    private fun recreateClean() { finish(); startActivity(Intent(this, SettingsActivity::class.java)); overridePendingTransition(0, 0) }

    private fun updateLogSize() {
        if (!::logSize.isInitialized) return
        val bytes = Logs.get(this).sizeBytes()
        val size = if (bytes < 1024 * 1024) String.format(java.util.Locale("ru"), "%.1f КБ", bytes / 1024.0)
            else String.format(java.util.Locale("ru"), "%.2f МБ", bytes / 1048576.0)
        logSize.text = "Размер лога: $size" + if (!store.logging) " (логирование выключено)" else ""
    }

    private fun shareLog() {
        try { startActivity(Logs.shareIntent(this)) } catch (e: Exception) { toast("Не удалось отправить лог: ${e.message}") }
    }

    private fun tgButtonText(c: AppConfig): String {
        val all = c.tgChannelList()
        val on = all.count { it.enabled }
        return when {
            all.isEmpty() -> "Telegram-каналы: нет"
            on == all.size -> "Telegram-каналы: ${all.size}"
            else -> "Telegram-каналы: ${all.size} (включено $on)"
        }
    }

    companion object {
        const val REQ_EXPORT = 41
        const val REQ_IMPORT = 42
    }
}
