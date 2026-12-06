package com.klipper.app.speech

import com.klipper.app.model.SubtitleMode
import com.klipper.app.model.Word
import org.junit.Assert.*
import org.junit.Test

class SubtitleQualityTest {
    private val clear = Word("Да", 0.2, 0.4, 0.9)
    private val unsure = clear.copy(confidence = 0.4)

    @Test fun autoKeepsOneClearWord() {
        val result = captionDecision(listOf(clear), SubtitleMode.AUTO, 65)
        assertEquals(listOf(clear), result.words)
        assertNull(result.note)
    }

    @Test fun autoChecksThresholdAndReportsUnavailableConfidence() {
        assertNotNull(captionDecision(listOf(clear), SubtitleMode.AUTO, 95).note)
        assertTrue(captionDecision(listOf(unsure), SubtitleMode.AUTO, 65).words.isEmpty())
        assertNotNull(captionDecision(listOf(clear.copy(confidence = null)), SubtitleMode.AUTO, 65).note)
    }

    @Test fun alwaysIgnoresConfidenceButRejectsInvalidWords() {
        assertEquals(listOf(unsure), captionDecision(listOf(unsure), SubtitleMode.ALWAYS, 99).words)
        assertTrue(captionDecision(listOf(clear.copy(text = "…"), clear.copy(endSec = 0.1)), SubtitleMode.ALWAYS, 0).words.isEmpty())
    }

    @Test fun offIgnoresEvenGoodResults() {
        assertTrue(captionDecision(listOf(clear), SubtitleMode.OFF, 0).words.isEmpty())
    }
}
