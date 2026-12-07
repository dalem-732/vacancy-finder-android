package ru.vacancyfinder.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.View
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** Кэш аватаров Telegram-каналов во внутренней папке приложения (files/tg_avatars). */
object TgAvatars {
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())
    private val memory = HashMap<String, Bitmap>()
    private val failed = HashSet<String>()

    private fun dir(ctx: Context) = File(ctx.filesDir, "tg_avatars").apply { mkdirs() }
    private fun file(ctx: Context, name: String) = File(dir(ctx), name.lowercase() + ".img")

    fun cached(ctx: Context, name: String): Bitmap? {
        memory[name.lowercase()]?.let { return it }
        val f = file(ctx, name)
        if (!f.exists()) return null
        val b = try { BitmapFactory.decodeFile(f.path) } catch (e: Exception) { null }
        if (b != null) memory[name.lowercase()] = b
        return b
    }

    /** Скачать аватар в фоне, если его нет в кэше; onLoaded вызывается в главном потоке. */
    fun load(ctx: Context, name: String, url: String, onLoaded: (Bitmap) -> Unit) {
        if (url.isEmpty() || !url.startsWith("https://")) return
        val key = name.lowercase()
        if (memory.containsKey(key) || key in failed || file(ctx, name).exists()) return
        val app = ctx.applicationContext
        pool.execute {
            val bytes = try {
                val c = URL(url).openConnection() as HttpURLConnection
                try {
                    c.connectTimeout = 8000; c.readTimeout = 8000
                    c.setRequestProperty("User-Agent", BROWSER_UA)
                    if (c.responseCode == 200) c.inputStream.use { it.readBytes() } else null
                } finally { c.disconnect() }
            } catch (e: Exception) { null }
            val bmp = bytes?.let { try { BitmapFactory.decodeByteArray(it, 0, it.size) } catch (e: Exception) { null } }
            if (bmp == null || bytes == null) { synchronized(failed) { failed += key }; return@execute }
            try { file(app, name).writeBytes(bytes) } catch (_: Exception) { }
            memory[key] = bmp
            main.post { onLoaded(bmp) }
        }
    }
}

/** Круглый аватар канала; без картинки — цветной круг с первой буквой названия. */
class AvatarView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private var bitmap: Bitmap? = null
    private var letter = "?"
    private var bg = Color.rgb(120, 144, 156)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER }

    fun set(bitmap: Bitmap?, title: String, name: String) {
        this.bitmap = bitmap
        val src = title.ifBlank { name }
        letter = src.trimStart('@').firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "?"
        val colors = intArrayOf(0xFF5C6BC0.toInt(), 0xFF26A69A.toInt(), 0xFFEF5350.toInt(), 0xFFFFA726.toInt(), 0xFF42A5F5.toInt(), 0xFFAB47BC.toInt(), 0xFF66BB6A.toInt())
        bg = colors[(name.lowercase().hashCode() and 0x7fffffff) % colors.size]
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val r = minOf(width, height) / 2f
        val cx = width / 2f; val cy = height / 2f
        val b = bitmap
        if (b != null) {
            val shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            val scale = (2 * r) / minOf(b.width, b.height)
            val m = android.graphics.Matrix()
            m.setScale(scale, scale)
            m.postTranslate(cx - b.width * scale / 2, cy - b.height * scale / 2)
            shader.setLocalMatrix(m)
            paint.shader = shader
            canvas.drawCircle(cx, cy, r, paint)
            paint.shader = null
        } else {
            paint.color = bg
            canvas.drawCircle(cx, cy, r, paint)
            textPaint.textSize = r * 1.05f
            val fm = textPaint.fontMetrics
            canvas.drawText(letter, cx, cy - (fm.ascent + fm.descent) / 2, textPaint)
        }
    }
}
