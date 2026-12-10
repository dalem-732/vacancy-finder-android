package ru.vacancyfinder.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.OffsetDateTime

private fun res(name: String): String =
    TgChannelsLogicTest::class.java.classLoader!!.getResourceAsStream(name)!!.readBytes().toString(Charsets.UTF_8)

class TgChannelsLogicTest {
    @Test fun parseNameVariants() {
        assertEquals("jobforjunior", TgChannels.parseName("@jobforjunior"))
        assertEquals("jobforjunior", TgChannels.parseName("jobforjunior"))
        assertEquals("jobforjunior", TgChannels.parseName("  jobforjunior \n"))
        assertEquals("jobforjunior", TgChannels.parseName("t.me/jobforjunior"))
        assertEquals("jobforjunior", TgChannels.parseName("https://t.me/jobforjunior"))
        assertEquals("jobforjunior", TgChannels.parseName("http://t.me/s/jobforjunior"))
        assertEquals("jobforjunior", TgChannels.parseName("https://t.me/jobforjunior/8645"))
        assertEquals("jobforjunior", TgChannels.parseName("https://telegram.me/s/jobforjunior?before=100"))
        assertEquals("JobForJunior", TgChannels.parseName("HTTPS://T.ME/JobForJunior"))
    }

    @Test fun shareTextWithLink() {
        assertEquals("jobforjunior", TgChannels.parseName("Job for Junior\nhttps://t.me/jobforjunior"))
        assertEquals("young_june", TgChannels.parseName("Смотри канал https://t.me/s/young_june — вакансии для джунов"))
        assertNull(TgChannels.parseName("https://t.me/+AbCdEf123456"))
        assertNull(TgChannels.parseName("https://t.me/joinchat/AAAAAEkk2WdoDrB4"))
        assertNull(TgChannels.parseName("привет"))
        assertNull(TgChannels.parseName(""))
        assertNull(TgChannels.parseName("abc")) // короче 4 символов
    }

    @Test fun oldSavedChannelsBecomeEnabled() {
        // Настройки, сохранённые версией 1.2: только tg_channels, без tg_channel_info.
        val old = """{"days":3,"sections":[],"sources":["hh","telegram"],"tg_channels":["jobforjunior","young_june"]}"""
        val c = AppConfig.fromJson(JSONObject(old))
        assertEquals(listOf("jobforjunior", "young_june"), c.tgChannels)
        assertEquals(listOf(TgChannel("jobforjunior"), TgChannel("young_june")), c.tgChannelList())
        assertTrue(c.tgChannelList().all { it.enabled })
        assertEquals(listOf("jobforjunior", "young_june"), c.enabledTgChannels())
    }

    @Test fun disabledChannelsAreNotPolled() {
        val c = sampleConfig(sources = listOf("telegram")).withTgChannels(listOf(
            TgChannel("jobforjunior"), TgChannel("young_june", enabled = false), TgChannel("forpython")))
        val urls = TelegramSource().requests(c, OffsetDateTime.parse("2026-12-08T00:00:00+03:00")).map { it.url }
        assertEquals(listOf("https://t.me/s/jobforjunior", "https://t.me/s/forpython"), urls)
        // Список имён для старого формата содержит и выключенные.
        assertEquals(listOf("jobforjunior", "young_june", "forpython"), c.tgChannels)
        val stored = AppConfig.fromJson(c.toJson())
        assertEquals(c.tgChannelList(), stored.tgChannelList())
        assertFalse(stored.tgChannelList()[1].enabled)
    }

    @Test fun validationCountsEnabledChannels() {
        val base = sampleConfig(sources = listOf("telegram")).withTgChannels(listOf(TgChannel("jobforjunior", enabled = false)))
        val e = assertThrows(IllegalArgumentException::class.java) { base.validate() }
        assertTrue(e.message!!, e.message!!.contains("включённый Telegram-канал"))
        base.withTgChannels(listOf(TgChannel("jobforjunior", enabled = false), TgChannel("x_chan"))).validate()
        val none = sampleConfig(sources = listOf("telegram")).withTgChannels(emptyList())
        val e2 = assertThrows(IllegalArgumentException::class.java) { none.validate() }
        assertTrue(e2.message!!.contains("нужен хотя бы один Telegram-канал"))
    }

    @Test fun freshInstallHasNoChannelsAndNoStarter() {
        assertTrue(AppConfig().tgChannels.isEmpty())
        assertTrue(AppConfig().tgChannelInfo.isEmpty())
        assertFalse(AppConfig().toJson().has("tg_channel_info"))
        assertTrue(TgChannels.STARTER.size in 10..TgChannels.LIMIT)
        assertEquals(TgChannels.STARTER.size, TgChannels.STARTER.map { it.name.lowercase() }.toSet().size)
        TgChannels.STARTER.forEach { assertTrue(it.name, AppConfig.TG_NAME.matches(it.name)) }
    }

    @Test fun backupKeepsEnabledFlagsAndMetadata() {
        val list = listOf(
            TgChannel("jobforjunior", title = "Job for Junior", avatarUrl = "https://cdn4.telesco.pe/file/a.jpg",
                lastPostAt = "2026-12-07T18:54:58+00:00", check = TgChannel.CHECK_OK),
            TgChannel("young_june", enabled = false, check = TgChannel.CHECK_UNVERIFIED),
        )
        val state = BackupState(config = sampleConfig().withTgChannels(list))
        val text = Backup.export(state, "1.3 (4)", "2026-12-08T00:00:00+03:00")
        val back = Backup.parse(text)
        assertEquals(list, back.config.tgChannelList())
        // Старый формат: tg_channels — массив строк со всеми каналами.
        val app = JSONObject(text).getJSONObject("app")
        assertEquals(listOf("jobforjunior", "young_june"), (0 until app.getJSONArray("tg_channels").length()).map { app.getJSONArray("tg_channels").getString(it) })
    }

    @Test fun backupFromOldVersionAndPythonConfig() {
        val oldBackup = JSONObject(Backup.export(BackupState(config = sampleConfig()), "1.2 (3)", "x"))
        oldBackup.getJSONObject("app").put("tg_channels", JSONArray(listOf("@jobforjunior", "https://t.me/young_june")))
        oldBackup.getJSONObject("app").remove("tg_channel_info")
        val s = Backup.parse(oldBackup.toString())
        assertEquals(listOf(TgChannel("jobforjunior"), TgChannel("young_june")), s.config.tgChannelList())

        val py = JSONObject(sampleConfig().toJson(withApp = false).toString()).put("tg_channels", JSONArray(listOf("forpython", "fordevops")))
        val p = Backup.parse(py.toString())
        assertTrue(p.fromPythonConfig)
        assertEquals(listOf("forpython", "fordevops"), p.config.enabledTgChannels())
    }

    @Test fun parseChannelPages() {
        val ok = TgChannels.parsePage(res("telegram_channel_jobforjunior.html"))
        assertEquals(TgChannels.PageStatus.OK, ok.status)
        assertEquals("Job for Junior", ok.title)
        assertTrue(ok.avatarUrl, ok.avatarUrl.startsWith("https://cdn") && ok.avatarUrl.endsWith(".jpg"))
        assertEquals("2026-12-07T18:54:58+00:00", ok.lastPostAt)

        val nf = TgChannels.parsePage(res("telegram_not_found.html"))
        assertEquals(TgChannels.PageStatus.NOT_FOUND, nf.status)
        assertEquals("", nf.title)

        val group = TgChannels.parsePage(res("telegram_no_preview_group.html"))
        assertEquals(TgChannels.PageStatus.NO_PREVIEW, group.status)
        assertEquals("Вакансии Системный Администратор, DevOps", group.title)
    }

    @Test fun checkResultsAndHints() {
        val c = TgChannel("jobforjunior")
        assertEquals(TgChannel.CHECK_UNVERIFIED, TgChannels.applyCheck(c, TgChannels.CheckResult.Network("UnknownHostException")).check)
        val ok = TgChannels.applyCheck(c, TgChannels.CheckResult.Page(TgChannels.parsePage(res("telegram_channel_jobforjunior.html"))))
        assertEquals(TgChannel.CHECK_OK, ok.check); assertEquals("Job for Junior", ok.title)
        // Сетевая ошибка не стирает прежнюю успешную проверку.
        assertEquals(TgChannel.CHECK_OK, TgChannels.applyCheck(ok, TgChannels.CheckResult.Network("x")).check)

        val now = OffsetDateTime.parse("2026-12-08T00:00:00+03:00")
        assertNull(TgChannels.problemHint(ok, null, now))
        assertTrue(TgChannels.problemHint(ok.copy(lastPostAt = "2026-09-01T10:00:00+00:00"), null, now)!!.contains("Нет постов"))
        assertTrue(TgChannels.problemHint(c.copy(check = TgChannel.CHECK_NOT_FOUND), null, now)!!.contains("не найден"))
        assertTrue(TgChannels.problemHint(c, TgSearchStat(0, TgSearchStat.NOT_FOUND, ""), now)!!.contains("не найден"))
    }

    @Test fun statsJsonRoundTrip() {
        val m = mapOf("jobforjunior" to TgSearchStat(3, TgSearchStat.OK, "2026-12-08T10:00:00+03:00", "2026-12-07T18:54:58+00:00"))
        assertEquals(m, tgStatsFromJson(tgStatsToJson(m)))
        assertTrue(tgStatsFromJson("broken").isEmpty())
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TgSearchStatsTest {
    private val now = OffsetDateTime.parse("2026-12-08T12:00:00+03:00")
    private val page = res("telegram_channel_jobforjunior.html")

    @Test fun perChannelStatsFromSearch() {
        val c = sampleConfig(sources = listOf("telegram")).withTgChannels(listOf(
            TgChannel("jobforjunior"), TgChannel("nosuch_channel_x"), TgChannel("young_june", enabled = false)))
        val f = Fetcher { url ->
            when {
                url.contains("jobforjunior") -> HttpResponse(200, page)
                else -> HttpResponse(200, res("telegram_not_found.html"))
            }
        }
        val out = MultiSearch(c, f, f, sleeper = {}, now = { now }).run(emptySet(), false)
        val st = out.tgChannelStats
        assertEquals(setOf("jobforjunior", "nosuch_channel_x"), st.keys) // выключенный не опрашивался
        assertEquals(TgSearchStat.OK, st["jobforjunior"]!!.status)
        assertEquals(out.items.count { it.source == "telegram" && it.url.contains("jobforjunior") }, st["jobforjunior"]!!.found)
        assertEquals("2026-12-07T18:54:58+00:00", st["jobforjunior"]!!.lastPostAt)
        assertEquals(TgSearchStat.NOT_FOUND, st["nosuch_channel_x"]!!.status)

        val store = Store(RuntimeEnvironment.getApplication())
        store.config = c
        store.recordTgSearch(out)
        assertEquals(st, store.tgSearchStats)
        val saved = store.config.tgChannelList().associateBy { it.name }
        assertEquals("2026-12-07T18:54:58+00:00", saved["jobforjunior"]!!.lastPostAt)
        assertEquals(TgChannel.CHECK_NOT_FOUND, saved["nosuch_channel_x"]!!.check)
    }

    @Test fun unreachableTelegram() {
        val c = sampleConfig(sources = listOf("telegram")).withTgChannels(listOf(TgChannel("jobforjunior"), TgChannel("young_june")))
        val f = Fetcher { throw java.net.ConnectException("Failed to connect to t.me") }
        val out = MultiSearch(c, f, f, sleeper = {}, now = { now }).run(emptySet(), false)
        assertEquals(TgSearchStat.UNREACHABLE, out.tgChannelStats["jobforjunior"]!!.status)
    }
}
