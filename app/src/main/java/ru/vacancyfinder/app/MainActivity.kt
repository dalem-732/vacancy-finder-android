package ru.vacancyfinder.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.time.format.DateTimeFormatter

/** Поиск вне жизненного цикла Activity, чтобы пережить поворот экрана. */
object SearchRunner {
    interface Listener {
        fun onProgress(done: Int, total: Int, message: String)
        fun onFinished(outcome: SearchOutcome?)
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile var listener: Listener? = null
    @Volatile var cancel = false
    @Volatile var lastProgress: Triple<Int, Int, String>? = null
    /** Статус последнего поиска в памяти: переживает пересоздание экрана (смена темы, поворот). Результаты — в Store. */
    @Volatile var lastStatus: String = ""
    val isRunning get() = Store.running.get() && thread?.isAlive == true
    private var thread: Thread? = null

    fun start(context: Context): Boolean {
        val ctx = context.applicationContext
        if (!Store.running.compareAndSet(false, true)) return false
        val store = Store(ctx)
        cancel = false
        lastProgress = null
        thread = Thread {
            var outcome: SearchOutcome? = null
            try {
                val seen = store.seen()
                outcome = MultiSearch(store.config, log = Logs.ifEnabled(ctx)).run(seen, store.onlyNew,
                    progress = { d, t, m -> lastProgress = Triple(d, t, m); main.post { listener?.onProgress(d, t, m) } },
                    cancelled = { cancel })
                if (outcome.items.isNotEmpty() || outcome.warning == null) {
                    store.saveResults(outcome)
                    store.recordTgSearch(outcome)
                    store.addSeen(outcome.items.map { it.id })
                }
            } catch (e: Exception) {
                Logs.ifEnabled(ctx)?.error("поиск", e)
                outcome = null
                lastProgress = Triple(0, 0, "Ошибка: ${e.message}")
            } finally {
                Store.running.set(false)
                val o = outcome
                val useful = o != null && (o.items.isNotEmpty() || o.warning == null)
                lastStatus = when {
                    o == null -> lastProgress?.third ?: "Ошибка"
                    useful -> "Готово: запросов к сайтам — ${o.requests}."
                    else -> "⚠ Поиск не удался, показана прошлая подборка. ${o.warning}"
                }
                main.post { listener?.onFinished(o) }
            }
        }.apply { start() }
        return true
    }
}

class MainActivity : Activity(), SearchRunner.Listener {
    private lateinit var store: Store
    private lateinit var findBtn: Button
    private lateinit var stopBtn: Button
    private lateinit var progress: ProgressBar
    private lateinit var status: TextView
    private lateinit var summary: TextView
    private lateinit var list: LinearLayout

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private lateinit var pal: Palette

    private var appliedDark = false

    override fun onCreate(savedInstanceState: Bundle?) {
        AppTheme.apply(this)
        appliedDark = AppTheme.isDark(this)
        super.onCreate(savedInstanceState)
        store = Store(this)
        pal = AppTheme.palette(this)
        title = "Поиск вакансий"
        Notifier.ensureChannel(this)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), 0) }
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        findBtn = Button(this).apply { text = "Найти"; setOnClickListener { startSearch() } }
        stopBtn = Button(this).apply { text = "Стоп"; isEnabled = false; setOnClickListener { SearchRunner.cancel = true; status.text = "Останавливаю…" } }
        val settingsBtn = Button(this).apply { text = "Настройки"; setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) } }
        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        buttons.addView(findBtn, lp); buttons.addView(stopBtn, LinearLayout.LayoutParams(lp)); buttons.addView(settingsBtn, LinearLayout.LayoutParams(lp))
        root.addView(buttons)

        val onlyNew = CheckBox(this).apply {
            text = "Только новые (ещё не показанные)"
            isChecked = store.onlyNew
            setOnCheckedChangeListener { _, c -> store.onlyNew = c }
        }
        root.addView(onlyNew)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; visibility = View.GONE }
        root.addView(progress)
        status = TextView(this).apply { textSize = 13f; setTextColor(pal.secondary) }
        root.addView(status)
        summary = TextView(this).apply { textSize = 14f; setTextColor(pal.text); setPadding(0, dp(4), 0, dp(4)) }
        root.addView(summary)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(24)) }
        root.addView(ScrollView(this).apply { id = R.id.main_scroll; addView(list) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        if (AppTheme.isDark(this) != appliedDark) { recreate(); return }
        Updater.resumePendingInstall(this)
        Updater.checkOnStart(this)
        SearchRunner.listener = this
        if (SearchRunner.isRunning) {
            setRunning(true)
            summary.text = "Идёт поиск, результаты появятся по окончании."
            SearchRunner.lastProgress?.let { onProgress(it.first, it.second, it.third) }
        } else {
            setRunning(false)
            status.text = SearchRunner.lastStatus
            render(store.loadResults())
        }
    }

    override fun onPause() {
        super.onPause()
        if (SearchRunner.listener === this) SearchRunner.listener = null
    }

    override fun onCreateOptionsMenu(menu: android.view.Menu): Boolean {
        AppTheme.addToggle(this, menu)
        menu.add(0, MENU_UPDATES, 100, "Проверить обновления")
        return true
    }

    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean =
        if (item.itemId == MENU_UPDATES) { Updater.check(this, manual = true); true }
        else AppTheme.handle(this, item) || super.onOptionsItemSelected(item)

    private companion object { const val MENU_UPDATES = 0x5150 }

    private fun setRunning(r: Boolean) {
        findBtn.isEnabled = !r
        stopBtn.isEnabled = r
        progress.visibility = if (r) View.VISIBLE else View.GONE
    }

    private fun startSearch() {
        if (!store.config.isConfigured) {
            Toast.makeText(this, "Сначала настройте поиск: добавьте раздел", Toast.LENGTH_LONG).show()
            startActivity(Intent(this, SettingsActivity::class.java))
            return
        }
        if (!SearchRunner.start(this)) {
            Toast.makeText(this, "Поиск уже идёт (возможно, фоновая проверка). Попробуйте через минуту.", Toast.LENGTH_LONG).show()
            return
        }
        setRunning(true)
        list.removeAllViews()
        summary.setTextColor(pal.secondary)
        summary.text = "Идёт поиск, результаты появятся по окончании."
        status.text = "Начинаю поиск… Источников: ${store.config.sources.size}. Пауза к hh.ru ${store.config.delaySeconds.toInt()} с, к остальным сайтам 1 с — это займёт несколько минут."
    }

    override fun onProgress(done: Int, total: Int, message: String) {
        progress.progress = if (total > 0) done * 100 / total else 0
        status.text = "Запрос ${minOf(done + 1, total)} из ≈$total: $message"
    }

    override fun onFinished(outcome: SearchOutcome?) {
        setRunning(false)
        status.text = SearchRunner.lastStatus
        // Пустой неудачный поиск (блок, CAPTCHA, нет сети) не затирает прошлую подборку на экране.
        render(store.loadResults())
    }

    private fun fmtDate(iso: String): String {
        val d = SearchEngine.parseDate(iso) ?: return iso
        return d.withOffsetSameInstant(HhParser.MSK).format(DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")) + " МСК"
    }

    private fun render(o: SearchOutcome?) {
        list.removeAllViews()
        if (o == null) {
            summary.text = if (store.config.isConfigured) "Нажмите «Найти», чтобы собрать вакансии." else NOT_CONFIGURED
            return
        }
        val newCount = o.items.count { it.isNew }
        summary.text = "Собрано: ${fmtDate(o.generatedAt.toString())}. Найдено: ${o.items.size}, новых: $newCount." +
            (if (o.sourceNotes.isNotEmpty()) "\n" + o.sourceNotes.joinToString("\n") { "• $it" } else "") +
            (o.warning?.let { if (o.sourceNotes.isNotEmpty() && !it.contains("сетевых") && !it.contains("прерван"))
                "\n⚠ Неполная подборка: часть источников пропущена (см. выше)." else "\n⚠ Неполная подборка: $it" } ?: "")
        summary.setTextColor(if (o.warning != null) pal.error else pal.text)
        val sectionNames = (store.config.sections.map { it.name } + o.items.map { it.section }).distinct()
        for (name in sectionNames) {
            val subset = o.items.filter { it.section == name }
            list.addView(TextView(this).apply {
                text = "$name (${subset.size})"; textSize = 18f; setTypeface(null, Typeface.BOLD)
                setPadding(0, dp(14), 0, dp(4)); setTextColor(pal.header)
            })
            if (subset.isEmpty()) list.addView(TextView(this).apply { text = "Ничего не найдено."; setTextColor(pal.muted) })
            subset.forEach { list.addView(card(it)) }
        }
    }

    private fun card(v: FoundVacancy): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(if (v.isNew) pal.cardNew else pal.cardOld)
            }
            isClickable = true
            setOnClickListener {
                try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(v.url))) }
                catch (e: Exception) { Toast.makeText(this@MainActivity, "Нет браузера для ссылки", Toast.LENGTH_SHORT).show() }
            }
        }
        box.addView(TextView(this).apply {
            text = (if (v.isNew) "🆕 " else "") + v.title
            textSize = 16f; setTypeface(null, Typeface.BOLD); setTextColor(pal.link)
        })
        box.addView(TextView(this).apply { text = v.employer; textSize = 14f; setTextColor(pal.text) })
        box.addView(TextView(this).apply { text = "🌐 ${SourceCatalog.title(v.source)}"; textSize = 12f; setTextColor(pal.muted) })
        box.addView(TextView(this).apply { text = "💰 ${v.salary}"; textSize = 13f; setTextColor(pal.secondary) })
        box.addView(TextView(this).apply {
            text = "📍 ${v.location} · ${v.experience}\n🗓 " + (if (v.publishedAt.isNotEmpty()) fmtDate(v.publishedAt) else v.dateNote)
            textSize = 13f; setTextColor(pal.secondary)
        })
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.setMargins(0, dp(4), 0, dp(4))
        box.layoutParams = lp
        return box
    }
}
