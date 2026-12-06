package com.klipper.app.analysis

import com.klipper.app.model.Word

object ClipMetadata {
    private val stop = setOf("это", "просто", "если", "здесь", "очень", "вообще", "когда", "этого", "этот", "этим", "тогда", "того", "вот", "типа", "сейчас", "значит", "потому", "который", "может", "этот", "того", "чтобы", "куда", "куда-то",
        "this", "that", "with", "from", "just", "have", "what", "there", "they", "your", "really", "like", "then", "some", "about", "would")
    private val token = Regex("[\\p{L}][\\p{L}\\p{N}_]{2,30}")
    fun make(words: List<Word>, reason: String): Pair<String, List<String>> {
        val keys = token.findAll(words.joinToString(" ") { it.text }.lowercase()).map { it.value }
            .filterNot { it in stop }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }
            .take(5).map { it.key }
        val title = keys.take(3).joinToString(" · ").replaceFirstChar { it.titlecase() }.ifBlank { reason.substringBefore(" + ").replaceFirstChar { it.titlecase() } }
        return title to (keys + "клип").distinct()
    }
}
