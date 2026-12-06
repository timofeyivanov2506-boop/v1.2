package com.klipper.app.analysis

import com.klipper.app.model.PeakPosition
import com.klipper.app.model.Settings
import com.klipper.app.model.Signal
import com.klipper.app.model.Word
import com.klipper.app.twitch.TwitchSignals
import org.junit.Assert.*
import org.junit.Test

class MomentFinderTest {
    @Test fun refinedChatPeaksBeforeViewerReaction() {
        val layers = MomentFinder.Layers(200)
        MomentFinder.addRefinedChat(layers, listOf(TwitchSignals.ChatPoint(100.0, 5.0, 0f, 0.8f)),
            listOf(TwitchSignals.ChatPoint(40.0, 0.25)))
        val m = MomentFinder.rank(layers, Settings(), 198.0, setOf(Signal.CHAT), emptyList(), 1).single()
        assertEquals(90.0, m.peakSec, 0.01)
        assertTrue(m.startSec < m.peakSec && m.peakSec < m.endSec)
    }
    @Test fun movementCanProduceCandidateWithoutSound() {
        val layers = MomentFinder.Layers(200)
        MomentFinder.addMotion(layers, listOf(90.0 to 0.95))
        val m = MomentFinder.rank(layers, Settings(), 198.0, setOf(Signal.MOTION), emptyList(), 1).single()
        assertEquals(90.0, m.peakSec, 0.01)
        assertTrue("движение в кадре" in m.tags)
    }
    @Test fun lowerWeightReducesRankScore() {
        val l = MomentFinder.Layers(200)
        l.loud[90] = 0.95
        val normal = MomentFinder.rank(l, Settings(), 198.0, setOf(Signal.LOUD), emptyList(), 1).single()
        val down = MomentFinder.rank(l, Settings(), 198.0, setOf(Signal.LOUD), emptyList(), 1,
            mapOf(Signal.LOUD to 0.30)).single()
        assertTrue(down.score < normal.score)
    }
    @Test fun placementNearStartRetainsContext() {
        val l = MomentFinder.Layers(210)
        l.motion[100] = 0.9
        fun pick(near: Boolean) = MomentFinder.rank(l, Settings(peakPosition = if (near) PeakPosition.START else PeakPosition.CENTER), 200.0,
            setOf(Signal.MOTION), emptyList(), 1).single()
        val center = pick(false)
        val early = pick(true)
        assertTrue(early.startSec > center.startSec)
        assertTrue(early.startSec + 2 < early.peakSec && early.endSec - 2 > early.peakSec)
    }
    @Test fun observedAudioCanAlignDelayedChat() {
        val l = MomentFinder.Layers(200)
        l.scream[87] = 0.9
        MomentFinder.addRefinedChat(l, listOf(TwitchSignals.ChatPoint(100.0, 5.0, quotes =
            listOf(TwitchSignals.ChatQuote(100.0, "Вау")))), listOf(TwitchSignals.ChatPoint(40.0, 0.25)))
        val m = MomentFinder.rank(l, Settings(), 198.0, setOf(Signal.CHAT), emptyList(), 1).single()
        assertEquals(87.0, m.peakSec, 0.01)
        assertEquals(listOf("Вау"), m.chatQuotes)
    }
    @Test fun metadataUsesLocalWordFrequency() {
        val (title, tags) = ClipMetadata.make(listOf("это", "победа", "раунд", "победа").mapIndexed { i, w ->
            Word(w, i.toDouble(), i + 0.25)
        }, "интересный момент")
        assertTrue(title.startsWith("Победа"))
        assertEquals(listOf("победа", "раунд", "клип"), tags)
    }
}
