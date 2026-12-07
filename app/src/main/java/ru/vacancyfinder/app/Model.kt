package ru.vacancyfinder.app

/** Зарплата из HH-Lux compensation (или API salary). */
data class Salary(val from: Number?, val to: Number?, val currency: String, val gross: Boolean?)

/** Вакансия, нормализованная как в normalize_web(). */
data class Vacancy(
    val id: String,
    val name: String,
    val employerName: String?,
    val areaId: String?,
    val areaName: String,
    val experienceId: String?,
    val experienceName: String,
    val salary: Salary?,
    val salaryDisplay: String?,
    val scheduleId: String?,
    val workFormats: List<String>,
    val publishedAt: String?,
    val dateFiltered: Boolean = true,
    /** Источник: hh, habr, getmatch, geekjob, trudvsem, rabota, superjob, telegram. */
    val source: String = "hh",
    /** Ссылка на вакансию (для hh.ru вычисляется по id). */
    val link: String? = null,
    /** Сайт сам указал уровень Junior (аналог слова junior в названии). */
    val levelJunior: Boolean = false,
) {
    val url: String get() = link ?: "https://hh.ru/vacancy/$id"
    val isRemote: Boolean get() = scheduleId == "remote" || workFormats.any { it == "REMOTE" }
}

/** Найденная вакансия для показа (аналог элемента found{} в main()). */
data class FoundVacancy(
    val id: String,
    val section: String,
    val title: String,
    val employer: String,
    val salary: String,
    val location: String,
    val experience: String,
    val url: String,
    val publishedAt: String, // ISO в МСК или ""
    val dateNote: String,
    val isNew: Boolean,
    val source: String = "hh",
)

class StopSearch(message: String) : Exception(message)

/** Источник недоступен (блок, проверка «вы не робот», вход, незнакомая разметка): пропускаем только его. */
class SourceBlocked(message: String) : Exception(message)

data class PageResult(val items: List<Vacancy>, val pages: Int?)
