package ru.vacancyfinder.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.time.OffsetDateTime
import kotlin.math.abs

/**
 * Экран «Telegram-каналы»: список каналов с аватаром, названием, @именем, выключателем и удалением
 * (кнопка или свайп, с «Отменить»), добавление с проверкой через t.me/s/, подборка для старта,
 * статистика последнего поиска. Изменения сохраняются сразу.
 * Сюда же приходит «Поделиться» из Telegram (ACTION_SEND text/plain со ссылкой t.me).
 */
class TgChannelsActivity : Activity() {
    private lateinit var store: Store
    private lateinit var pal: Palette
    private lateinit var list: LinearLayout
    private lateinit var summary: TextView
    private lateinit var undoBar: LinearLayout
    private lateinit var undoText: TextView
    private val main = Handler(Looper.getMainLooper())

    private var channels: MutableList<TgChannel> = mutableListOf()
    private var deleted: Pair<Int, TgChannel>? = null
    private val hideUndo = Runnable { undoBar.visibility = View.GONE; deleted = null }

    /** Для тестов и снимков экрана: не ходить в сеть за аватарами и проверками. */
    var networkEnabled = !isRobolectric()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        AppTheme.apply(this)
        super.onCreate(savedInstanceState)
        store = Store(this)
        pal = AppTheme.palette(this)
        title = "Telegram-каналы"
        actionBar?.setDisplayHomeAsUpEnabled(true)

        val root = FrameLayout(this)
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        summary = TextView(this).apply { textSize = 13f; setTextColor(pal.muted); setPadding(dp(14), dp(10), dp(14), dp(4)) }
        column.addView(summary)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), 0, dp(8), dp(8)) }
        column.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(8), dp(4), dp(8), dp(8)) }
        buttons.addView(Button(this).apply { text = "+ Добавить канал"; isAllCaps = false; setOnClickListener { showAddDialog(null) } },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        buttons.addView(Button(this).apply { text = "Подборка для старта"; isAllCaps = false; setOnClickListener { showStarterDialog() } },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        column.addView(buttons)
        root.addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        undoBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(8), dp(10)); visibility = View.GONE
            background = GradientDrawable().apply { cornerRadius = dp(6).toFloat(); setColor(if (AppTheme.isDark(this@TgChannelsActivity)) Color.rgb(60, 60, 60) else Color.rgb(50, 50, 50)) }
        }
        undoText = TextView(this).apply { setTextColor(Color.WHITE); textSize = 14f }
        undoBar.addView(undoText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        undoBar.addView(Button(this).apply {
            text = "Отменить"; isAllCaps = false; setTextColor(Color.rgb(255, 213, 79))
            background = null
            setOnClickListener { undoDelete() }
        })
        root.addView(undoBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
            setMargins(dp(8), 0, dp(8), dp(64))
        })
        setContentView(root)
        reload()
        if (savedInstanceState == null) handleShare(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShare(intent)
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean {
        if (item.itemId == android.R.id.home) { finish(); return true }
        return super.onOptionsItemSelected(item)
    }

    // ------------------------------------------------------------ данные
    private fun reload() {
        channels = store.config.tgChannelList().toMutableList()
        render()
    }

    /** Сохранить список. Если из-за выключения всех каналов настройки стали неверны — выключить источник Telegram. */
    private fun persist() {
        val cfg = store.config.withTgChannels(channels)
        try {
            store.config = cfg
        } catch (e: IllegalArgumentException) {
            if ("telegram" in cfg.sources && cfg.enabledTgChannels().isEmpty()) {
                store.config = cfg.copy(sources = cfg.sources - "telegram")
                toast("Все каналы выключены или удалены — источник «Telegram-каналы» выключен в настройках.")
            } else throw e
        }
    }

    private fun render() {
        list.removeAllViews()
        val enabled = channels.count { it.enabled }
        summary.text = if (channels.isEmpty()) "Каналов пока нет. Нажмите «+ Добавить канал» или добавьте подборку для старта."
            else "Каналов: ${channels.size} из ${TgChannels.LIMIT}, включено: $enabled. Выключенные каналы не опрашиваются."
        if (channels.isEmpty()) {
            list.addView(TextView(this).apply {
                text = "Список пуст"; textSize = 16f; setTextColor(pal.muted); gravity = Gravity.CENTER; setPadding(0, dp(40), 0, 0)
            })
            return
        }
        val stats = store.tgSearchStats
        val now = OffsetDateTime.now(HhParser.MSK)
        channels.forEachIndexed { i, c -> list.addView(row(i, c, stats[c.name.lowercase()], now)) }
    }

    private fun row(index: Int, c: TgChannel, stat: TgSearchStat?, now: OffsetDateTime): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(8), dp(4), dp(8))
            background = GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(pal.cardOld) }
            alpha = if (c.enabled) 1f else 0.55f
        }
        val avatar = AvatarView(this)
        avatar.set(TgAvatars.cached(this, c.name), c.title, c.name)
        if (networkEnabled) TgAvatars.load(this, c.name, c.avatarUrl) { b -> avatar.set(b, c.title, c.name) }
        card.addView(avatar, LinearLayout.LayoutParams(dp(44), dp(44)).apply { rightMargin = dp(12) })

        val text = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        text.addView(TextView(this).apply {
            this.text = c.title.ifBlank { "@${c.name}" }; textSize = 16f; setTextColor(pal.text); setTypeface(null, Typeface.BOLD)
            maxLines = 2
        })
        val second = StringBuilder("@${c.name}")
        if (!c.enabled) second.append(" · выключен")
        if (c.check == TgChannel.CHECK_UNVERIFIED) second.append(" · не проверен")
        text.addView(TextView(this).apply { this.text = second.toString(); textSize = 13f; setTextColor(pal.secondary) })
        text.addView(TextView(this).apply { this.text = statsLine(c, stat); textSize = 12f; setTextColor(pal.muted) })
        TgChannels.problemHint(c, stat, now)?.let { hint ->
            text.addView(TextView(this).apply { this.text = "⚠ $hint"; textSize = 12f; setTextColor(pal.error) })
        }
        if (c.check == TgChannel.CHECK_UNVERIFIED) {
            text.addView(TextView(this).apply {
                this.text = "Проверить ещё раз"; textSize = 13f; setTextColor(pal.link); setPadding(0, dp(4), 0, dp(2))
                setOnClickListener { recheck(c.name) }
            })
        }
        card.addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        card.addView(Switch(this).apply {
            isChecked = c.enabled
            contentDescription = if (c.enabled) "Выключить канал @${c.name}" else "Включить канал @${c.name}"
            setOnCheckedChangeListener { _, on -> setEnabled(c.name, on) }
        })
        card.addView(TextView(this).apply {
            this.text = "🗑"; textSize = 20f; setPadding(dp(10), dp(8), dp(10), dp(8))
            contentDescription = "Удалить канал @${c.name}"
            isClickable = true; isFocusable = true
            setOnClickListener { delete(c.name) }
        })
        val wrapper = FrameLayout(this).apply { setPadding(0, dp(3), 0, dp(3)) }
        wrapper.addView(card)
        attachSwipe(card, c.name)
        return wrapper
    }

    private fun statsLine(c: TgChannel, stat: TgSearchStat?): String {
        val parts = mutableListOf<String>()
        parts += when {
            stat == null -> "в последнем поиске: —"
            stat.status == TgSearchStat.OK -> "в последнем поиске: ${stat.found}"
            stat.status == TgSearchStat.NOT_FOUND -> "последний поиск: канал не найден"
            stat.status == TgSearchStat.UNREACHABLE -> "последний поиск: Telegram недоступен"
            else -> "последний поиск: ошибка запроса"
        }
        val last = c.lastPostAt.ifEmpty { stat?.lastPostAt ?: "" }
        parts += if (last.isNotEmpty()) "последний пост: ${TgChannels.formatDate(last)}" else "последний пост: неизвестно"
        return parts.joinToString("\n")
    }

    private fun setEnabled(name: String, on: Boolean) {
        val i = channels.indexOfFirst { it.name.equals(name, true) }
        if (i < 0 || channels[i].enabled == on) return
        channels[i] = channels[i].copy(enabled = on)
        persist()
        render()
    }

    private fun delete(name: String) {
        val i = channels.indexOfFirst { it.name.equals(name, true) }
        if (i < 0) return
        deleted = i to channels[i]
        channels.removeAt(i)
        persist()
        render()
        undoText.text = "Канал @$name удалён"
        undoBar.visibility = View.VISIBLE
        main.removeCallbacks(hideUndo)
        main.postDelayed(hideUndo, 6000)
    }

    private fun undoDelete() {
        val (i, c) = deleted ?: return
        main.removeCallbacks(hideUndo)
        deleted = null
        undoBar.visibility = View.GONE
        if (channels.none { it.name.equals(c.name, true) }) channels.add(i.coerceAtMost(channels.size), c)
        persist()
        render()
    }

    /** Свайп влево или вправо по строке удаляет канал. */
    private fun attachSwipe(v: View, name: String) {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var x0 = 0f; var y0 = 0f; var swiping = false
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { x0 = e.rawX; y0 = e.rawY; swiping = false; false }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - x0; val dy = e.rawY - y0
                    if (!swiping && abs(dx) > slop * 2 && abs(dx) > abs(dy) * 1.5f) {
                        swiping = true
                        view.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (swiping) { view.translationX = dx; true } else false
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!swiping) return@setOnTouchListener false
                    val dx = view.translationX
                    if (e.actionMasked == MotionEvent.ACTION_UP && abs(dx) > view.width * 0.35f) {
                        view.animate().translationX(if (dx > 0) view.width.toFloat() else -view.width.toFloat()).setDuration(150)
                            .withEndAction { delete(name) }.start()
                    } else view.animate().translationX(0f).setDuration(150).start()
                    true
                }
                else -> false
            }
        }
    }

    // ------------------------------------------------------------ проверка канала
    private fun updateChannel(name: String, f: (TgChannel) -> TgChannel) {
        val i = channels.indexOfFirst { it.name.equals(name, true) }
        if (i < 0) return
        channels[i] = f(channels[i])
        persist()
        render()
    }

    private fun recheck(name: String) {
        if (!networkEnabled) return
        toast("Проверяем @$name…")
        Thread {
            val r = TgChannels.check(name)
            main.post {
                updateChannel(name) { TgChannels.applyCheck(it, r) }
                toast(when (r) {
                    is TgChannels.CheckResult.Network -> "t.me недоступен (${r.error}). Если Telegram без VPN не открывается — включите VPN."
                    is TgChannels.CheckResult.Page -> when (r.info.status) {
                        TgChannels.PageStatus.OK -> "@$name: ${r.info.title}"
                        TgChannels.PageStatus.NOT_FOUND -> "Канал @$name не найден"
                        TgChannels.PageStatus.NO_PREVIEW -> "@$name: нет публичного просмотра постов"
                    }
                })
            }
        }.start()
    }

    // ------------------------------------------------------------ добавление
    private fun showAddDialog(prefill: String?) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val input = EditText(this).apply {
            hint = "@канал, имя или ссылка t.me/…"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            isSingleLine = true
            if (prefill != null) setText(prefill)
        }
        val status = TextView(this).apply { textSize = 14f; setPadding(0, dp(8), 0, 0); setTextColor(pal.secondary) }
        box.addView(input); box.addView(status)
        val dlg = AlertDialog.Builder(this).setTitle("Добавить Telegram-канал").setView(box)
            .setPositiveButton("Добавить", null).setNegativeButton("Закрыть", null).create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val raw = input.text.toString()
                val name = TgChannels.parseName(raw)
                when {
                    raw.isBlank() -> status.show("Введите имя канала или ссылку t.me/…", error = true)
                    name == null || !AppConfig.TG_NAME.matches(name) ->
                        status.show("Не удалось распознать имя канала. Подойдут @имя, имя или ссылка t.me/имя (латиница, цифры, _).", error = true)
                    channels.any { it.name.equals(name, true) } -> status.show("Канал @$name уже есть в списке.", error = true)
                    channels.size >= TgChannels.LIMIT -> status.show("Не больше ${TgChannels.LIMIT} Telegram-каналов.", error = true)
                    !networkEnabled -> { addChannel(TgChannel(name, check = TgChannel.CHECK_UNVERIFIED)); status.show("@$name добавлен (не проверен).") ; input.setText("") }
                    else -> {
                        dlg.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
                        status.show("Проверяем @$name на t.me…")
                        Thread {
                            val r = TgChannels.check(name)
                            main.post {
                                dlg.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
                                if (!dlg.isShowing) return@post
                                when (r) {
                                    is TgChannels.CheckResult.Network -> {
                                        addChannel(TgChannel(name, check = TgChannel.CHECK_UNVERIFIED))
                                        status.show("@$name добавлен с пометкой «не проверен»: t.me недоступен (${r.error}). " +
                                            "Если Telegram не открывается без VPN — включите VPN и нажмите «Проверить ещё раз» в списке.")
                                        input.setText("")
                                    }
                                    is TgChannels.CheckResult.Page -> when (r.info.status) {
                                        TgChannels.PageStatus.NOT_FOUND ->
                                            status.show("Канал @$name не найден. Проверьте имя — закрытые каналы и ссылки-приглашения не поддерживаются.", error = true)
                                        TgChannels.PageStatus.OK -> {
                                            addChannel(TgChannels.applyCheck(TgChannel(name), r))
                                            val last = r.info.lastPostAt.takeIf { it.isNotEmpty() }?.let { "последний пост ${TgChannels.formatDate(it)}" } ?: "постов не видно"
                                            status.show("✓ Добавлен: «${r.info.title}» (@$name), $last.")
                                            input.setText("")
                                        }
                                        TgChannels.PageStatus.NO_PREVIEW -> {
                                            addChannel(TgChannels.applyCheck(TgChannel(name), r))
                                            status.show("Добавлен: «${r.info.title}» (@$name). У него нет публичного просмотра постов (t.me/s/) — поиск по нему ничего не найдёт.")
                                            input.setText("")
                                        }
                                    }
                                }
                            }
                        }.start()
                    }
                }
            }
        }
        dlg.show()
        addDialogForTests = dlg
        addStatusForTests = status
    }

    var addDialogForTests: AlertDialog? = null
    var addStatusForTests: TextView? = null

    private fun TextView.show(t: String, error: Boolean = false) {
        text = t
        setTextColor(if (error) pal.error else pal.secondary)
    }

    private fun addChannel(c: TgChannel) {
        if (channels.any { it.name.equals(c.name, true) } || channels.size >= TgChannels.LIMIT) return
        channels.add(c)
        persist()
        render()
    }

    // ------------------------------------------------------------ подборка для старта
    private fun showStarterDialog() {
        val existing = channels.map { it.name.lowercase() }.toSet()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(4), dp(20), 0) }
        box.addView(TextView(this).apply {
            text = "Публичные каналы с вакансиями для джунов, стажёров и по направлениям. Снимите галочки с лишних. " +
                "Проверены 08.12.2026 и 10.12.2026: у всех есть публичная лента и свежие посты. Каналы, которые уже в списке, отмечены."
            textSize = 13f; setTextColor(pal.muted); setPadding(0, 0, 0, dp(6))
        })
        val checks = TgChannels.STARTER.map { s ->
            val already = s.name.lowercase() in existing
            CheckBox(this).apply {
                text = "${s.title}\n@${s.name} · ${s.topic}" + if (already) " · уже в списке" else ""
                isChecked = !already
                isEnabled = !already
                box.addView(this)
            }
        }
        val scroll = ScrollView(this).apply { addView(box) }
        val dlg = AlertDialog.Builder(this).setTitle("Подборка для старта").setView(scroll)
            .setPositiveButton("Добавить") { _, _ ->
                val picked = TgChannels.STARTER.filterIndexed { i, _ -> checks[i].isChecked && checks[i].isEnabled }
                val room = TgChannels.LIMIT - channels.size
                val add = picked.take(room.coerceAtLeast(0))
                add.forEach { s -> channels.add(TgChannel(s.name, title = s.title)) }
                persist()
                render()
                toast(if (add.size < picked.size) "Добавлено каналов: ${add.size} (лимит ${TgChannels.LIMIT})" else "Добавлено каналов: ${add.size}")
                if (networkEnabled && add.isNotEmpty()) refreshInfo(add.map { it.name })
            }
            .setNegativeButton("Отмена", null).create()
        dlg.show()
        starterDialogForTests = dlg
    }

    var starterDialogForTests: AlertDialog? = null

    /** Фоновое обновление сведений (название, аватар, последний пост) для добавленных каналов. */
    private fun refreshInfo(names: List<String>) {
        Thread {
            for (n in names) {
                val r = TgChannels.check(n)
                main.post { updateChannel(n) { TgChannels.applyCheck(it, r) } }
                Thread.sleep(700)
            }
        }.start()
    }

    /** Для снимков экрана: открыть диалог добавления и показать итог проверки. */
    fun showAddDialogForTest(prefill: String, statusText: String): AlertDialog {
        showAddDialog(prefill)
        addStatusForTests!!.text = statusText
        return addDialogForTests!!
    }

    fun showStarterDialogForTest(): AlertDialog {
        showStarterDialog()
        return starterDialogForTests!!
    }

    // ------------------------------------------------------------ «Поделиться» из Telegram
    private fun handleShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString() ?: ""
        intent.action = null // не открывать повторно при пересоздании
        val name = TgChannels.parseName(text)
        if (name == null) { toast("В отправленном тексте нет ссылки на публичный Telegram-канал."); return }
        showAddDialog(name)
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    companion object {
        fun isRobolectric() = android.os.Build.FINGERPRINT.contains("robolectric", ignoreCase = true)
    }
}
