package com.klipper.app.twitch

import org.junit.Assert.*
import org.junit.Test

class SharedVodTest {
    @Test fun canonicalizesTextLinks() {
        assertEquals("1234567890", SharedVod.extractId("Запись (https://www.twitch.tv/videos/1234567890?t=1h2m)."))
        assertEquals("1234567890", SharedVod.extractId("https://m.twitch.tv/videos/1234567890/"))
        assertEquals("https://www.twitch.tv/videos/1234567890", SharedVod.url("1234567890"))
    }

    @Test fun rejectsUnsupportedOrSpoofedLinks() {
        listOf("https://fake.twitch.tv/videos/1234567890", "https://twitch.tv.evil.test/videos/1234567890",
            "https://twitch.tv@evil.test/videos/1234567890", "https://evil.test@twitch.tv/videos/1234567890",
            "https://clips.twitch.tv/NotAVod", "https://www.twitch.tv/somechannel", "https://twitch.tv/videos/1234567890/more", "1234567890")
            .forEach { assertNull(it, SharedVod.extractId(it)) }
    }

    @Test fun reservationPreventsDuplicateUntilReleased() {
        val id = "1234567890"
        try {
            assertTrue(VodInFlight.acquire(id))
            assertFalse(VodInFlight.acquire(id))
        } finally { VodInFlight.release(id) }
        try { assertTrue(VodInFlight.acquire(id)) } finally { VodInFlight.release(id) }
    }
}
