package ru.vacancyfinder.app

import org.junit.Assert.*
import org.junit.Test

/** 1.2/1.4: свежая установка стартует с нейтральными настройками, сохранённые настройки не теряются. */
class NeutralDefaultsTest {
    private val personal = listOf("санкт", "петербург", "алабуг", "сбер", "втб", "тинькофф", "1с", "c++", "чпу", "банкомат")

    @Test fun freshConfigIsNeutral() {
        val c = AppConfig()
        assertEquals("", c.areaId); assertEquals("", c.cityName)
        assertTrue(c.excludedEmployers.isEmpty()); assertTrue(c.includeTitleWords.isEmpty()); assertTrue(c.excludeTitleWords.isEmpty())
        assertTrue(c.sections.isEmpty()); assertFalse(c.isConfigured)
        c.validate()
        val json = Classifier.lower(c.toJson().toString())
        for (w in personal) assertFalse("в настройках по умолчанию есть «$w»", json.contains(w))
    }

    @Test fun presetsHaveNoPersonalTerms() {
        for (p in Presets.ALL.filter { it.id in setOf("dev", "ai", "devops") }) {
            val q = Classifier.lower(p.queries.joinToString(" "))
            for (w in personal) assertFalse("пресет ${p.id}: «$w»", q.contains(w))
        }
    }

    @Test fun emptyConfigSearchMakesNoRequests() {
        var calls = 0
        val f = Fetcher { calls++; HttpResponse(200, "") }
        val out = SearchEngine(AppConfig(), f, sleeper = {}).run(emptySet(), false)
        assertTrue(out.items.isEmpty()); assertEquals(NOT_CONFIGURED, out.warning); assertEquals(0, calls)
    }

    @Test fun remoteOnlyWithoutRegion() {
        val c = AppConfig(sections = SAMPLE_SECTIONS.take(1))
        c.validate()
        assertEquals(listOf("work_format" to "REMOTE"), SearchEngine(c, Fetcher { HttpResponse(200, "") }).scopes())
        assertThrows(IllegalArgumentException::class.java) { c.copy(includeRemote = false).validate() }
    }

    @Test fun savedSettingsSurviveUpdate() {
        // Настройки, сохранённые прошлой версией, читаются как есть — новые пустые значения по умолчанию их не затирают.
        val old = sampleConfig()
        val restored = AppConfig.fromJson(old.toJson())
        assertEquals(old, restored)
        assertEquals("2", restored.areaId); assertTrue(restored.isConfigured)
    }

    @Test fun emptyConfigMultiSearchMakesNoRequests() {
        var calls = 0
        val f = Fetcher { calls++; HttpResponse(200, "") }
        val out = MultiSearch(AppConfig(), f, f, sleeper = {}).run(emptySet(), false)
        assertTrue(out.items.isEmpty()); assertEquals(NOT_CONFIGURED, out.warning); assertEquals(0, calls)
    }

    @Test fun keywordsFallBackToSectionTerms() {
        val c = AppConfig(sections = listOf(Section("QA", "custom", listOf("QA OR тестировщик"), listOf("noExperience"))))
        assertFalse(c.effectiveKeywords().isEmpty())
        assertTrue(c.effectiveKeywords().any { Classifier.lower(it).contains("тестировщик") })
        assertEquals(listOf("x1"), c.copy(keywords = listOf("x1")).effectiveKeywords())
        assertTrue(AppConfig().tgChannels.isEmpty()); assertTrue(AppConfig().keywords.isEmpty())
    }
}
