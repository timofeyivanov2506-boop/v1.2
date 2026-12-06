package com.klipper.app.speech

import com.klipper.app.model.Word

internal fun alignedWord(text: String, start: Double, end: Double, offset: Double, duration: Double): Word? {
    if (!duration.isFinite() || duration <= 0 || !start.isFinite() || !end.isFinite() || !offset.isFinite()) return null
    val from = (start + offset).coerceIn(0.0, duration)
    val to = (end + offset).coerceIn(0.0, duration)
    return if (to > from && text.isNotBlank()) Word(text, from, to) else null
}

// Только явно заданные однозначные пары отдельных токенов. Время слов не меняется.
internal fun correctWords(words: List<Word>, dictionary: String): List<Word> {
    val token = Regex("[\\p{L}\\p{N}_.’-]+")
    val pairs = dictionary.lineSequence().mapNotNull { row ->
        val fields = row.split('=')
        if (fields.size != 2) return@mapNotNull null
        val from = fields[0].trim(); val to = fields[1].trim()
        if (token.matches(from) && token.matches(to)) from.lowercase() to to else null
    }.groupBy({ it.first }, { it.second }).mapValues { (_, values) -> values.distinct().singleOrNull() }
    return words.map { word -> pairs[word.text.lowercase()]?.let { word.copy(text = it) } ?: word }
}
