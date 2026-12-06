package com.klipper.app.twitch

import java.net.URI

object SharedVod {
    private val urls = Regex("(?i)(?<![a-z0-9@_./-])https?://[^\\s<>\\\"']+")
    private val hosts = setOf("twitch.tv", "www.twitch.tv", "m.twitch.tv")
    private val path = Regex("/videos/([0-9]{6,20})/?")

    fun extractId(text: String): String? = urls.findAll(text.take(16_384)).firstNotNullOfOrNull { hit ->
        val uri = runCatching { URI(hit.value.trimEnd('.', ',', '!', ')', ']', '}', ';')) }.getOrNull()
        if (uri == null || uri.host?.lowercase() !in hosts || uri.userInfo != null || uri.port != -1) null
        else path.matchEntire(uri.rawPath.orEmpty())?.groupValues?.get(1)
    }

    fun url(id: String) = "https://www.twitch.tv/videos/$id"
}

/** Manual intake and the existing periodic worker share this in-process reservation. */
internal object VodInFlight {
    private val ids = mutableSetOf<String>()
    @Synchronized fun acquire(id: String): Boolean = ids.add(id)
    @Synchronized fun release(id: String) { ids.remove(id) }
}
