package com.klipper.app.model

import java.io.File

enum class Layout(val title: String) {
    FACECAM("Вебка сверху + игра снизу"),
    GAME("Только игра (по центру)")
}

/** По чему ищем интересные моменты. */
enum class Signal(val title: String, val hint: String, val fromTwitch: Boolean, val weight: Double) {
    VIEWER_CLIPS("Клипы зрителей", "Места, которые зрители уже нарезали из этой записи. Самый надёжный признак.", true, 1.0),
    CHAT("Реакция чата", "Всплеск скорости чата и возгласы зрителей вроде «вау», «ого», POG.", true, 0.7),
    LAUGH("Смех", "Смех в чате (ахах, KEKW, LUL) и смех по звуку.", true, 0.9),
    SCREAM("Крики", "Резкий громкий крик по звуку.", false, 0.8),
    LOUD("Громкость", "Резкие всплески громкости по звуку.", false, 0.5),
    MOTION("Движение в кадре", "Изменение видеокадров, даже при отсутствии речи.", false, 0.7),
    EXCLAIM("Восклицания", "«Вау», «ничего себе», «нет», «ура» и другие возгласы в речи стримера (распознавание речи).", false, 0.7)
}

enum class SubtitleMode(val title: String) { ALWAYS("Всегда"), AUTO("Авто"), OFF("Выключены") }

enum class PeakPosition(val title: String, val fraction: Double) {
    START("В начале", 0.28), CENTER("По центру", 0.50), END("Ближе к концу", 0.72)
}

/** Настройки. */
data class Settings(
    val clips: Int = 10,
    val minClipSeconds: Int = 30,   // длина клипа подбирается в этих границах
    val maxClipSeconds: Int = 60,
    val minGapSeconds: Int = 90,
    val skipStartSeconds: Int = 180,
    val skipEndSeconds: Int = 120,
    val signals: Set<Signal> = Signal.values().toSet(),
    val deepSearch: Boolean = false,       // слушать звук всей записи (долго), а не только вокруг находок Twitch
    val avoidRepeats: Boolean = true,      // не повторять моменты, которые уже были в клипах из этого стрима
    val subtitleMode: SubtitleMode = SubtitleMode.ALWAYS,
    val subtitleQuality: Int = 65,
    val language: String = "ru",          // "ru" | "en"
    val layout: Layout = Layout.FACECAM,
    val subtitleSize: Int = 64,
    val skipCasino: Boolean = true,
    val bannerEnabled: Boolean = false,      // вставлять баннер в середине клипа
    val bannerPath: String = "",             // копия файла баннера внутри приложения
    val bannerIsVideo: Boolean = false,
    val bannerPause: Boolean = true,
    val bannerImageSeconds: Int = 4,
    val accurateRussian: Boolean = false,
    val dictionary: String = "",
    val peakPosition: PeakPosition = PeakPosition.CENTER
) {
    val subtitles: Boolean get() = subtitleMode != SubtitleMode.OFF
}

/** Баннер для вставки в клип. */
class BannerConfig(val file: File, val isVideo: Boolean, val imageSeconds: Int, val pause: Boolean)

/** Прямоугольник вебки в долях кадра (0..1). */
data class CamRect(val x: Float = 0f, val y: Float = 0f, val w: Float = 0.262f, val h: Float = 0.29f)

data class Moment(
    val peakSec: Double,
    val score: Double,
    val reason: String = "",
    val words: List<Word> = emptyList(),  // слова в окне клипа, время от начала клипа
    val startSec: Double = 0.0,
    val endSec: Double = 0.0,
    val tags: List<String> = emptyList(),
    val viewerTitle: String = "",
    val chatQuotes: List<String> = emptyList()
)

data class Word(val text: String, val startSec: Double, val endSec: Double, val confidence: Double? = null)

/** Готовый клип в списке результатов. */
data class ClipItem(
    val id: Long,
    val file: File,
    val startSec: Double,
    val endSec: Double,
    val peakSec: Double,
    val score: Double,
    val reason: String,
    val tags: List<String>,
    val savedUri: android.net.Uri? = null,   // ссылка в галерее (Movies/Клиппер), когда клип сохранён
    val title: String = "",
    val hashtags: List<String> = emptyList(),
    val selected: Boolean = false,
    val subtitleNote: String? = null,
    val speechExcerpt: String = "",
    val viewerTitle: String = "",
    val chatQuotes: List<String> = emptyList()
)
