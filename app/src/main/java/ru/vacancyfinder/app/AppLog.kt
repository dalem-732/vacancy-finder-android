package ru.vacancyfinder.app

import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

/**
 * Режим логирования: текстовый файл в памяти приложения с ротацией
 * (app.log до 1 МБ + app.log.1 — итого не больше ~2 МБ). Всё проходит через redact().
 */
class AppLog(private val dir: File, private val maxBytes: Long = 1_000_000) {
    @Volatile var enabled: Boolean = false
    private val file get() = File(dir, "app.log")
    private val old get() = File(dir, "app.log.1")
    private val ts = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")

    fun log(message: String) {
        if (!enabled) return
        synchronized(LOCK) {
            try {
                dir.mkdirs()
                if (file.exists() && file.length() > maxBytes) { old.delete(); file.renameTo(old) }
                file.appendText("[" + OffsetDateTime.now(HhParser.MSK).format(ts) + "] " + redact(message) + "\n")
            } catch (_: Exception) { /* лог никогда не ломает поиск */ }
        }
    }

    fun error(message: String, t: Throwable) {
        val sw = StringWriter(); t.printStackTrace(PrintWriter(sw))
        log("ОШИБКА: $message\n$sw")
    }

    fun clear() = synchronized(LOCK) { file.delete(); old.delete() }

    fun sizeBytes(): Long = synchronized(LOCK) { (if (file.exists()) file.length() else 0) + (if (old.exists()) old.length() else 0) }

    /** Полный текст для отправки: шапка + старая часть + текущая. */
    fun export(header: String): String = synchronized(LOCK) {
        buildString {
            append(redact(header)).append("\n\n")
            if (old.exists()) append(old.readText())
            if (file.exists()) append(file.readText())
            if (!old.exists() && !file.exists()) append("(лог пуст — включите «Режим логирования» и запустите поиск)\n")
        }
    }

    companion object {
        val LOCK = Any()
        private val HEADER = Regex("(?i)\\b((?:set-cookie|cookie|proxy-authorization|authorization)\\s*:\\s*)[^\\n]*")
        private val PARAM = Regex("(?i)([?&;\\s\"]|^)(token|access_token|refresh_token|id_token|code|session|sessionid|sid|password|passwd|hhtoken|hhuid|_xsrf|xsrf|crypted_id|auth)=([^&\\s\"]*)")
        private val BEARER = Regex("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]+")
        private val JSON_SECRET = Regex("(?i)(\"(?:cookie|token|access_token|password|authorization)\"\\s*:\\s*)\"[^\"]*\"")

        /** Убирает куки, токены и подобное. В приложении их нет, но на всякий случай. */
        fun redact(s: String): String = s
            .replace(HEADER) { it.groupValues[1] + "<скрыто>" }
            .replace(PARAM) { it.groupValues[1] + it.groupValues[2] + "=<скрыто>" }
            .replace(BEARER) { it.groupValues[1] + "<скрыто>" }
            .replace(JSON_SECRET) { it.groupValues[1] + "\"<скрыто>\"" }
    }
}
