package ru.vacancyfinder.app

import org.junit.Assert.*
import org.junit.Test

class ClassifierTest {
    private val cfg = sampleConfig()
    private fun vac(title: String, exp: String = "noExperience", employer: String = "ООО Ромашка",
                    area: String = "2", remote: Boolean = false) = Vacancy(
        id = "1", name = title, employerName = employer, areaId = area, areaName = "",
        experienceId = exp, experienceName = "", salary = null, salaryDisplay = null, scheduleId = "fullDay",
        workFormats = if (remote) listOf("REMOTE") else listOf("ON_SITE"), publishedAt = null)

    @Test fun hasWordWholeWord() {
        val ex = cfg.excludeTitleWords
        fun excluded(t: String) = ex.any { Classifier.hasWord(it, t) }
        assertTrue(excluded("Программист C"))
        assertTrue(excluded("Программист C/C++"))
        assertTrue(excluded("Разработчик С++ (кириллица)"))
        assertTrue(excluded("Программист Си"))
        assertTrue(excluded("Junior C++ developer"))
        assertFalse(excluded("Программист C#"))
        assertTrue(excluded("Программист 1С")) // v1.3: 1С исключён по умолчанию
        assertFalse(excluded("Python разработчик"))
        assertFalse(excluded("React developer"))
        assertFalse(excluded("Сисадмин"))
        assertTrue(Classifier.hasWord("frontend", "Junior Front-end / Frontend"))
    }

    @Test fun sections() {
        assertEquals("Разработка", Classifier.classify(vac("Junior Python developer"), cfg))
        assertEquals("Разработка", Classifier.classify(vac("Программист C#"), cfg))
        assertNull(Classifier.classify(vac("Программист 1С", "between1And3"), cfg)) // v1.3: 1С исключён
        val no1c = cfg.copy(excludeTitleWords = listOf("c", "c++", "с++", "c/c++", "си"))
        assertEquals("Разработка", Classifier.classify(vac("Программист 1С", "between1And3"), no1c))
        assertNull(Classifier.classify(vac("Программист C++"), cfg))
        assertNull(Classifier.classify(vac("Python developer", "between1And3"), cfg)) // 1–3 года только junior
        assertEquals("Разработка", Classifier.classify(vac("Junior Python developer", "between1And3"), cfg))
        assertNull(Classifier.classify(vac("Junior Python developer", "between3And6"), cfg))
        assertNull(Classifier.classify(vac("Программист", "moreThan6"), cfg))
        assertEquals("Вайбкодинг и AI", Classifier.classify(vac("Вайбкодер", "between1And3", remote = true, area = "1"), cfg))
        assertNull(Classifier.classify(vac("Lead AI engineer"), cfg))
        assertEquals("DevOps, SRE и администрирование", Classifier.classify(vac("Junior DevOps"), cfg))
        assertNull(Classifier.classify(vac("DevOps-инженер", "between1And3"), cfg))
        assertEquals("DevOps, SRE и администрирование", Classifier.classify(vac("Стажер DevOps", "between1And3"), cfg))
        assertEquals("DevOps, SRE и администрирование", Classifier.classify(vac("Монтажник СКС"), cfg))
        assertNull(Classifier.classify(vac("Монтажник СКС", remote = true, area = "1"), cfg)) // руками — только СПб
    }

    @Test fun locationRules() {
        assertNull(Classifier.classify(vac("Junior Python developer", area = "1"), cfg)) // Москва офис
        assertEquals("Разработка", Classifier.classify(vac("Junior Python developer", area = "1", remote = true), cfg))
        assertNull(Classifier.classify(vac("Junior Python developer", area = "1", remote = true), cfg.copy(includeRemote = false)))
    }

    @Test fun excludedEmployers() {
        listOf("Т-Банк", "Сбер", "СберТех", "ВТБ", "Альфа-Банк", "МТС Банк", "Газпромбанк", "РСХБ", "Домклик", "ПСБ",
            "Алабуга Политех", "Тинькофф").forEach {
            assertNull(it, Classifier.classify(vac("Junior Python developer", employer = it), cfg))
        }
        assertEquals("Разработка", Classifier.classify(vac("Junior Python developer", employer = "МТС"), cfg))
    }

    @Test fun salary() {
        assertEquals("не указана", Classifier.salaryText(null))
        assertEquals("60 000–90 000 RUR на руки", Classifier.salaryText(Salary(60000, 90000, "RUR", false)))
        assertEquals("до 1 000 USD", Classifier.salaryText(Salary(null, 1000, "USD", null)))
    }

    @Test fun configRoundTripAndValidate() {
        val c = AppConfig.fromJson(cfg.toJson()).validate()
        assertEquals(cfg, c)
        assertEquals(listOf("noExperience"), c.sections[2].allowedExperience)
        assertThrows(IllegalArgumentException::class.java) { cfg.copy(days = 0).validate() }
        assertThrows(IllegalArgumentException::class.java) { cfg.copy(delaySeconds = 1.0).validate() }
        assertThrows(IllegalArgumentException::class.java) { cfg.copy(maxPages = 6).validate() }
        assertThrows(IllegalArgumentException::class.java) { cfg.copy(areaId = "spb").validate() }
    }
}
