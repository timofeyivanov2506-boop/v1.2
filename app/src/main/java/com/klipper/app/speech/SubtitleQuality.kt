package com.klipper.app.speech

import com.klipper.app.model.SubtitleMode
import com.klipper.app.model.Word

/** Vosk confidence is a heuristic, not an estimate of WER. One clear word is enough. */
internal data class CaptionDecision(val words: List<Word>, val note: String? = null)

internal fun captionDecision(words: List<Word>, mode: SubtitleMode, threshold: Int): CaptionDecision {
    if (mode == SubtitleMode.OFF) return CaptionDecision(emptyList(), "Субтитры выключены в настройках")
    val valid = words.filter { it.text.any(Char::isLetterOrDigit) && it.startSec.isFinite() &&
        it.endSec.isFinite() && it.endSec > it.startSec }
    if (valid.isEmpty()) return CaptionDecision(emptyList(), "Нет распознанных слов для субтитров")
    if (mode == SubtitleMode.AUTO) {
        val scores = valid.mapNotNull { it.confidence?.takeIf { score -> score in 0.0..1.0 } }
        if (scores.isEmpty()) return CaptionDecision(emptyList(), "Нет данных об уверенности распознавания")
        val quality = scores.average()
        if (quality < threshold.coerceIn(0, 100) / 100.0) return CaptionDecision(emptyList(),
            "Низкая уверенность распознавания: ${kotlin.math.floor(quality * 100).toInt()}% (слов: ${valid.size})")
    }
    return CaptionDecision(valid)
}
