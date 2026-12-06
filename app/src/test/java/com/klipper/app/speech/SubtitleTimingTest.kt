package com.klipper.app.speech

import com.klipper.app.model.Word
import org.junit.Assert.*
import org.junit.Test

class SubtitleTimingTest {
    @Test fun firstDecodedSampleCanBeLaterThanClipStart() {
        val word = alignedWord("раунд", 0.1, 0.4, 0.3, 1.0)!!
        assertEquals(0.4, word.startSec, 0.00001)
        assertEquals(0.7, word.endSec, 0.00001)
    }
    @Test fun clipBoundaryClipsOrDropsWord() {
        assertEquals(1.0, alignedWord("раунд", 0.8, 1.5, 0.0, 1.0)!!.endSec, 0.0)
        assertNull(alignedWord("раунд", 1.1, 1.5, 0.0, 1.0))
    }
    @Test fun dictionaryPreservesTimingAndSkipsConflicts() {
        val names = listOf(Word("аксел", 0.1, 0.4), Word("ник", 0.5, 0.7), Word("никнейм", 0.8, 1.0))
        val actual = correctWords(names, "аксел=Aksel\nник=Nick\nник=Nik")
        assertEquals(listOf(names[0].copy(text = "Aksel"), names[1], names[2]), actual)
    }
}
