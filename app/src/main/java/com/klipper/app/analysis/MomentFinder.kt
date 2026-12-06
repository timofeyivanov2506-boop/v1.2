package com.klipper.app.analysis

import com.klipper.app.model.Moment
import com.klipper.app.model.Settings
import com.klipper.app.model.Signal
import com.klipper.app.twitch.TwitchSignals
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Собирает «интересность» каждой секунды из нескольких признаков и находит лучшие моменты.
 * Чем больше разных признаков совпало в одном месте (чат + смех + крик + клипы зрителей), тем выше момент.
 */
object MomentFinder {

    /** Слои признаков по секундам записи, значения 0..1 (клипы зрителей могут быть больше). */
    class Layers(val n: Int) {
        val clips = DoubleArray(n)
        val chatRate = DoubleArray(n)
        val chatHype = DoubleArray(n)
        val laughChat = DoubleArray(n)
        val laughAudio = DoubleArray(n)
        val scream = DoubleArray(n)
        val loud = DoubleArray(n)
        val exclaim = DoubleArray(n)
        val motion = DoubleArray(n)
        val motionKnown = BooleanArray(n)
        val quiet = DoubleArray(n)
        val speech = DoubleArray(n)
        val events = DoubleArray(n)
        var clipList: List<TwitchSignals.ViewerClip> = emptyList()
        val chatQuotes = mutableListOf<TwitchSignals.ChatQuote>()
    }

    private fun bump(a: DoubleArray, center: Int, half: Int, h: Double, add: Boolean = false) {
        if (h <= 0.0) return
        for (d in -half..half) {
            val i = center + d
            if (i !in a.indices) continue
            val v = h * (1.0 - abs(d) / (half + 1.0))
            a[i] = if (add) a[i] + v else max(a[i], v)
        }
    }

    /** Клипы зрителей и чат (из Twitch). */
    fun addTwitch(l: Layers, sig: TwitchSignals.Result) {
        l.clipList = sig.clips
        // клипы зрителей: чем больше просмотров и чем больше людей нарезали одно и то же место, тем выше
        for (c in sig.clips) {
            val peak = (c.offsetSec + c.durSec * 0.5).toInt()
            bump(l.clips, peak, 20, 0.35 + ln(1.0 + c.views) / 6.0, add = true)
        }
        if (sig.chat.size >= 8) {
            val rates = sig.chat.map { it.perSec }.sorted()
            val med = rates[rates.size / 2]
            val mad = sig.chat.map { abs(it.perSec - med) }.sorted()[sig.chat.size / 2] * 1.4826 + 0.05
            val laughBase = sig.chat.map { it.laugh.toDouble() }.sorted()[sig.chat.size / 2]
            val hypeBase = sig.chat.map { it.hype.toDouble() }.sorted()[sig.chat.size / 2]
            val half = max(20, ((sig.chat.getOrNull(1)?.sec ?: 40.0) - sig.chat[0].sec).toInt() / 2 + 10)
            for (p in sig.chat) {
                val c = p.sec.toInt() - 10
                bump(l.chatRate, c, half, ((p.perSec - med) / mad / 5.0).coerceIn(0.0, 1.0))
                bump(l.laughChat, c, half, ((p.laugh - laughBase) / 0.25).coerceIn(0.0, 1.0))
                bump(l.chatHype, c, half, ((p.hype - hypeBase) / 0.25).coerceIn(0.0, 1.0))
            }
        }
    }

    fun addRefinedChat(l: Layers, points: List<TwitchSignals.ChatPoint>, baseline: List<TwitchSignals.ChatPoint>) {
        val rates = (baseline.ifEmpty { points }).map { it.perSec }.sorted()
        if (rates.isEmpty()) return
        val med = rates[rates.size / 2]
        for (p in points) {
            l.chatQuotes.addAll(p.quotes)
            val nominal = p.sec.toInt() - 10
            val corroborated = (p.sec.toInt() - 15..p.sec.toInt() - 5).filter { it in 0 until l.n }
                .maxByOrNull { i -> maxOf(l.events[i], l.scream[i], l.loud[i], l.clips[i].coerceAtMost(1.0)) - abs(i - nominal) * 0.04 }
            val c = corroborated?.takeIf { i -> maxOf(l.events[i], l.scream[i], l.loud[i], l.clips[i]) >= 0.35 } ?: nominal
            bump(l.chatRate, c, 5, ((p.perSec - med) / (med + 0.5) / 3).coerceIn(0.0, 1.0))
            bump(l.chatHype, c, 5, (p.hype * p.perSec / (med + 0.5)).coerceIn(0.0, 1.0))
            bump(l.laughChat, c, 5, (p.laugh * p.perSec / (med + 0.5)).coerceIn(0.0, 1.0))
        }
    }

    fun addMotion(l: Layers, samples: List<Pair<Double, Double>>, base: Double = 0.0) {
        for ((t, v) in samples) {
            val c = (t + base).toInt()
            bump(l.motion, c, 4, v)
            for (i in c - 2..c + 2) if (i in l.motionKnown.indices) l.motionKnown[i] = true
        }
    }

    /** Признаки звука для куска записи, который начинается на [baseSec] секунде записи. */
    fun addAudio(l: Layers, f: AudioFeatures.Result, baseSec: Double) {
        for (i in 0 until f.seconds) {
            val t = (baseSec + i).toInt()
            if (t !in 0 until l.n) continue
            l.quiet[t] = max(l.quiet[t], f.quiet.getOrElse(i) { 0.0 })
            l.speech[t] = max(l.speech[t], f.speech.getOrElse(i) { 0.0 })
            l.events[t] = max(l.events[t], f.events.getOrElse(i) { 0.0 })
            l.loud[t] = max(l.loud[t], f.loud[i])
            l.scream[t] = max(l.scream[t], f.scream[i])
            l.laughAudio[t] = max(l.laughAudio[t], f.laugh[i])
        }
    }

    private fun skipRange(durationSec: Double, s: Settings): IntRange {
        val long = durationSec >= 1800
        val from = if (long) s.skipStartSeconds else 0
        val to = durationSec.toInt() - (if (long) s.skipEndSeconds else 0)
        return from..to
    }

    fun gapFor(durationSec: Double, s: Settings) =
        max(if (durationSec >= 1800) s.minGapSeconds else s.minClipSeconds / 2, s.maxClipSeconds).toDouble()

    /**
     * Лучшие моменты по выбранным признакам, по убыванию оценки.
     * @param exclude середины уже сделанных клипов: рядом с ними новых моментов не будет
     */
    fun rank(l: Layers, s: Settings, durationSec: Double, signals: Set<Signal>, exclude: List<Double>, limit: Int, weights: Map<Signal, Double> = emptyMap()): List<Moment> {
        val n = l.n
        val gap = gapFor(durationSec, s)
        val skip = skipRange(durationSec, s)
        val useClips = Signal.VIEWER_CLIPS in signals
        val useChat = Signal.CHAT in signals
        val useLaugh = Signal.LAUGH in signals
        val useScream = Signal.SCREAM in signals
        val useLoud = Signal.LOUD in signals
        val useExclaim = Signal.EXCLAIM in signals

        val total = DoubleArray(n)
        for (i in 0 until n) {
            var t = 0.0; var k = 0
            fun add(v: Double, w: Double, minForAgreement: Double = 0.3) { t += v * w; if (v >= minForAgreement) k++ }
            if (useClips) add(l.clips[i].coerceAtMost(1.5), (weights[Signal.VIEWER_CLIPS] ?: Signal.VIEWER_CLIPS.weight))
            if (i in skip) {
                if (useChat) add(max(l.chatRate[i], l.chatHype[i] * 0.9), (weights[Signal.CHAT] ?: Signal.CHAT.weight))
                if (useLaugh) add(max(l.laughChat[i], l.laughAudio[i] * 0.85), (weights[Signal.LAUGH] ?: Signal.LAUGH.weight))
                if (useScream) add(l.scream[i], (weights[Signal.SCREAM] ?: Signal.SCREAM.weight))
                if (useLoud) add(l.loud[i], (weights[Signal.LOUD] ?: Signal.LOUD.weight))
                if (useLoud) add(l.events[i], 0.65 * (weights[Signal.LOUD] ?: Signal.LOUD.weight) / Signal.LOUD.weight)
                if (Signal.MOTION in signals) add(l.motion[i], weights[Signal.MOTION] ?: Signal.MOTION.weight)
                if (useExclaim) add(l.exclaim[i], (weights[Signal.EXCLAIM] ?: Signal.EXCLAIM.weight))
            }
            // несколько разных признаков в одном месте: это точно не случайность
            val bonus = 1.0 + 0.22 * (min(k, 4) - 1).coerceAtLeast(0)
            val idle = l.motionKnown[i] && l.motion[i] < 0.08 && l.quiet[i] > 0.6 && l.speech[i] < 0.2
            total[i] = t * bonus * if (idle) 0.60 else 1.0
        }

        val order = (0 until n).filter { it < durationSec && total[it] > 0.12 }.sortedByDescending { total[it] }
        val picked = ArrayList<Int>()
        for (sec in order) {
            if (picked.size >= limit) break
            if (picked.any { abs(it - sec) < gap }) continue
            if (exclude.any { abs(it - sec) < gap }) continue
            picked += sec
        }

        val minLen = s.minClipSeconds.toDouble()
        val maxLen = max(s.maxClipSeconds.toDouble(), minLen)
        return picked.map { sec ->
            val tags = ArrayList<String>()
            val near = l.clipList.filter { abs((it.offsetSec + it.durSec * 0.5) - sec) <= 30 }
            if (useClips && near.isNotEmpty()) tags += "клипы зрителей (${near.size}, до ${near.maxOf { it.views }} просм.)"
            if (useLaugh && max(l.laughChat[sec], l.laughAudio[sec] * 0.85) >= 0.3) tags += "смех"
            if (useChat && max(l.chatRate[sec], l.chatHype[sec] * 0.9) >= 0.3) tags += "реакция чата"
            if (useScream && l.scream[sec] >= 0.3) tags += "крик"
            if (useLoud && l.loud[sec] >= 0.3) tags += "громкий момент"
            if (useExclaim && l.exclaim[sec] >= 0.3) tags += "восклицания"
            if (Signal.MOTION in signals && l.motion[sec] > 0.25) tags += "движение в кадре"
            if (useLoud && l.events[sec] > 0.3) tags += "звуковое событие"
            if (tags.isEmpty()) tags += "интересный момент"

            // окно клипа: если зрители нарезали это место, берём их границы, иначе чуть раньше пика
            var st: Double; var en: Double
            if (useClips && near.isNotEmpty()) {
                st = near.minOf { it.offsetSec } - 4.0
                en = near.maxOf { it.offsetSec + it.durSec } + 2.0
            } else {
                st = sec - 0.65 * minLen
                en = st + (minLen + maxLen) / 2
            }
            val len = (en - st).coerceIn(minLen, maxLen)
            st = sec - len * s.peakPosition.fraction
            st = st.coerceIn(0.0, max(0.0, durationSec - len))
            en = min(durationSec, st + len)
            val margin = min(2.0, len * 0.15)
            val a = bestPause(l, st, sec - margin, true)?.coerceAtLeast(0.0)
            val b = bestPause(l, en, sec + margin, false)?.coerceAtMost(durationSec)
            val windows = listOfNotNull(
                if (a != null && b != null) a to b else null,
                if (a != null) a to en else null,
                if (b != null) st to b else null
            )
            windows.firstOrNull { (from, until) -> until - from in minLen..maxLen }?.let { (from, until) -> st = from; en = until }
            val title = if (useClips) near.filter { it.title.isNotBlank() && sec >= it.offsetSec && sec <= it.offsetSec + it.durSec }
                .maxByOrNull { it.views }?.title.orEmpty() else ""
            val quotes = if (useChat || useLaugh) l.chatQuotes.asSequence().filter { it.sec - sec in 5.0..15.0 }
                .sortedBy { abs(it.sec - sec - 10) }.map { it.text }.distinct().take(2).toList() else emptyList()
            Moment(sec.toDouble(), total[sec] * 4.0, tags.joinToString(" + "), emptyList(), st, en, tags, title, quotes)
        }
    }

    private fun bestPause(l: Layers, target: Double, peak: Double, before: Boolean): Double? =
        (target.toInt() - 4..target.toInt() + 4).filter {
            it in 0 until l.n && (if (before) it < peak else it > peak) &&
                l.quiet[it] > 0.35 && l.speech[it] < 0.25 && l.events[it] < 0.30 && l.scream[it] < 0.30
        }.maxByOrNull { l.quiet[it] - abs(it - target) * 0.08 - l.speech[it] * 0.5 - l.events[it] * 0.35 }?.toDouble()

    /** Добавляет восклицания из речи к слою и пересчитывает оценку одного момента. */
    fun withExclaim(m: Moment, exclaim: Double, weight: Double): Moment {
        if (exclaim <= 0.0) return m
        val tags = if ("восклицания" in m.tags) m.tags else (m.tags.filter { it != "интересный момент" } + "восклицания")
        return m.copy(score = m.score + exclaim * weight * 4.0, tags = tags, reason = tags.joinToString(" + "))
    }
}
