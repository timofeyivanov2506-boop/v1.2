package com.klipper.app.analysis

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import kotlin.math.abs

internal object Motion {
    /** Доля изменившихся пикселей между двумя уменьшенными кадрами внутри окна. */
    fun sample(context: Context, uri: Uri, times: List<Double>, cancelled: () -> Boolean): List<Pair<Double, Double>> {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(context, uri)
            fun frame(time: Double): IntArray? {
                val b = r.getScaledFrameAtTime((time.coerceAtLeast(0.0) * 1e6).toLong(),
                    MediaMetadataRetriever.OPTION_CLOSEST, 96, 54) ?: return null
                return try {
                    IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
                } finally { b.recycle() }
            }
            val out = mutableListOf<Pair<Double, Double>>()
            for (t in times) {
                if (cancelled()) break
                val a = frame(t - 0.45) ?: continue
                val b = frame(t + 0.45) ?: continue
                if (a.size != b.size || a.isEmpty()) continue
                fun luma(c: Int) = ((c shr 16 and 255) * 77 + (c shr 8 and 255) * 150 + (c and 255) * 29) shr 8
                val changed = a.indices.count { abs(luma(a[it]) - luma(b[it])) >= 20 }.toDouble() / a.size
                out += t to (changed / 0.55).coerceIn(0.0, 1.0)
            }
            out
        } catch (e: RuntimeException) { emptyList() } finally { r.release() }
    }
}
