package com.klipper.app.video

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.media3.effect.BitmapOverlay
import com.klipper.app.model.Word
import kotlin.math.max
import kotlin.math.min

object SubtitleDrawing {
    const val WIDTH = 1080
    const val HEIGHT = 1920
    fun phrases(words: List<Word>): List<List<Word>> {
        val result = mutableListOf<MutableList<Word>>()
        for (word in words.sortedBy { it.startSec }) {
            val last = result.lastOrNull()
            if (last == null || last.size >= 3 || word.startSec - last.last().endSec > 0.6) {
                result.add(mutableListOf(word))
            } else last.add(word)
        }
        return result
    }
    fun phraseAt(phrases: List<List<Word>>, time: Double): List<Word> =
        phrases.firstOrNull { time >= it.first().startSec && time <= it.last().endSec + 0.15 } ?: emptyList()

    fun draw(canvas: Canvas, words: List<Word>, time: Double, style: SubtitleStyle) {
        if (words.isEmpty()) return
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = style.size.toFloat()
            typeface = Typeface.create(style.font, if (style.bold) Typeface.BOLD else Typeface.NORMAL)
        }
        val texts = words.map { it.text.uppercase() }
        val line = texts.joinToString(" ")
        val padding = 24f + style.outline + style.shadow
        val maxWidth = WIDTH - padding * 2
        p.textSize *= min(1f, maxWidth / max(1f, p.measureText(line)))
        val w = p.measureText(line)
        val h = p.descent() - p.ascent()
        val left = (style.x * WIDTH - w / 2).coerceIn(padding, max(padding, WIDTH - padding - w))
        val top = (style.y * HEIGHT - h / 2).coerceIn(padding, HEIGHT - padding - h)
        val baseline = top - p.ascent()
        p.color = style.background
        canvas.drawRoundRect(left - 12, top - 6, left + w + 12, top + h + 6, 12f, 12f, p)
        var x = left
        texts.forEachIndexed { index, text ->
            if (style.outline > 0f) {
                p.style = Paint.Style.STROKE
                p.strokeWidth = style.outline * 2
                p.strokeJoin = Paint.Join.ROUND
                p.color = Color.BLACK
                canvas.drawText(text, x, baseline, p)
            }
            p.style = Paint.Style.FILL
            p.color = if ((style.highlight && time >= words[index].startSec && time < words[index].endSec) ||
                (style.accents && index % 2 == 0)) style.accent else style.color
            if (style.shadow > 0f) p.setShadowLayer(style.shadow, 1f, style.shadow / 2, Color.BLACK)
            canvas.drawText(text, x, baseline, p)
            p.clearShadowLayer()
            x += p.measureText("$text ")
        }
    }
}

data class SubtitleStyle(
    val x: Float = 0.5f, val y: Float = 0.725f, val size: Int = 64,
    val font: String = "sans-serif", val color: Int = Color.WHITE,
    val outline: Float = 0f, val shadow: Float = 0f,
    val background: Int = Color.argb(150, 0, 0, 0), val bold: Boolean = true,
    val highlight: Boolean = false, val accents: Boolean = false, val accent: Int = Color.YELLOW
)

val subtitlePresets = listOf(
    "Классический" to SubtitleStyle(),
    "Минималистичный" to SubtitleStyle(size = 52, bold = false, background = Color.TRANSPARENT),
    "Крупный жирный" to SubtitleStyle(size = 96, font = "sans-serif-black"),
    "Активное слово" to SubtitleStyle(highlight = true, outline = 3f),
    "Цветные акценты" to SubtitleStyle(accents = true, accent = Color.CYAN),
    "Обводка и тень" to SubtitleStyle(outline = 8f, shadow = 8f, background = Color.TRANSPARENT)
)

class SubtitleOverlay(words: List<Word>, private val style: SubtitleStyle) : BitmapOverlay() {
    private val phrases = SubtitleDrawing.phrases(words)
    private val empty = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    private var last = emptyList<Word>()
    private var active = -1
    private var bitmap = empty
    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        val t = presentationTimeUs / 1e6
        val phrase = SubtitleDrawing.phraseAt(phrases, t)
        if (phrase.isEmpty()) return empty
        val word = if (style.highlight) phrase.indexOfFirst { t >= it.startSec && t < it.endSec } else -1
        if (phrase != last || word != active) {
            last = phrase
            active = word
            bitmap = Bitmap.createBitmap(SubtitleDrawing.WIDTH, SubtitleDrawing.HEIGHT, Bitmap.Config.ARGB_8888)
            SubtitleDrawing.draw(Canvas(bitmap), phrase, t, style)
        }
        return bitmap
    }
}
