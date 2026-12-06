package com.klipper.app.analysis

import android.content.Context
import org.tensorflow.lite.task.audio.classifier.AudioClassifier

/** Модель из APK, выводы по секундным окнам декодированного моно PCM 16 кГц. */
internal class Yamnet(context: Context) : AutoCloseable {
    private val classifier = AudioClassifier.createFromFile(context, "yamnet.tflite")
    private val input = classifier.createInputTensorAudio()
    private val samples = FloatArray(15600)
    data class Event(val laugh: Double, val scream: Double, val other: Double, val speech: Double)
    fun classify(pcm: ShortArray): Event {
        for (i in samples.indices) samples[i] = (pcm.getOrNull(i)?.toInt() ?: 0) / 32768f
        input.load(samples)
        val labels = classifier.classify(input).flatMap { it.categories }
        fun score(vararg names: String): Double = labels.filter { label -> names.any { it.equals(label.label, true) } }
            .maxOfOrNull { it.score.toDouble() } ?: 0.0
        return Event(score("Laughter", "Giggle", "Chuckle, chortle", "Snicker", "Belly laugh"),
            score("Screaming", "Shout", "Yell", "Whoop"), score("Applause", "Cheering", "Explosion", "Gunshot, gunfire"),
            score("Speech", "Conversation", "Narration, monologue"))
    }
    override fun close() = classifier.close()
}
