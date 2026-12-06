package com.klipper.app.ui

import android.net.Uri
import android.graphics.Color
import android.widget.VideoView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.klipper.app.EditorState
import com.klipper.app.model.Word
import com.klipper.app.video.SubtitleDrawing
import com.klipper.app.video.SubtitleStyle
import com.klipper.app.video.subtitlePresets
import kotlinx.coroutines.delay

@Composable
fun ClipEditor(ed: EditorState, a: Actions) {
    var start by remember(ed.clip.id) { mutableDoubleStateOf(ed.clip.startSec) }
    var end by remember(ed.clip.id) { mutableDoubleStateOf(ed.clip.endSec) }
    var style by remember(ed.clip.id) { mutableStateOf(ed.style) }
    var title by remember(ed.clip.id) { mutableStateOf(ed.clip.title) }
    var tags by remember(ed.clip.id) { mutableStateOf(ed.clip.hashtags.joinToString(" ") { "#$it" }) }
    var controls by remember { mutableStateOf(true) }
    val video = ed.video
    val source = video?.file ?: ed.clip.file
    var view by remember(source) { mutableStateOf<VideoView?>(null) }
    var ready by remember(source) { mutableStateOf(false) }
    var playing by remember(source) { mutableStateOf(false) }
    var pos by remember(source) { mutableIntStateOf(0) }
    var playerError by remember(source) { mutableStateOf(false) }
    val from = video?.from ?: ed.clip.startSec
    val loMs = ((start - from) * 1000).toInt()
    val hiMs = ((end - from) * 1000).toInt()
    val phrases = remember(video) { SubtitleDrawing.phrases(video?.words.orEmpty()) }
    val latestLo by rememberUpdatedState(loMs)
    val latestHi by rememberUpdatedState(hiMs)
    fun seek(t: Int) {
        val p = t.coerceIn(loMs, hiMs)
        pos = p
        view?.seekTo(p)
    }
    fun pause() { view?.pause(); playing = false }
    LaunchedEffect(view, ready, playing, loMs, hiMs) {
        if (ready && playing) {
            while (true) {
                val p = view?.currentPosition ?: break
                if (p >= hiMs) {
                    pause()
                    seek(hiMs)
                    break
                }
                pos = p
                delay(32)
            }
        }
    }

    Dialog(onDismissRequest = a.closeEditor, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val localView = LocalView.current
        val window = (localView.parent as? DialogWindowProvider)?.window
        SideEffect {
            if (window != null) {
                val insets = WindowCompat.getInsetsController(window, localView)
                insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (controls) insets.show(WindowInsetsCompat.Type.systemBars()) else insets.hide(WindowInsetsCompat.Type.systemBars())
            }
        }
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(10.dp)) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = ClipShape,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = a.closeEditor) { Text("Закрыть") }
                        TextButton(onClick = { controls = !controls }) {
                            Text(if (controls) "На весь экран" else "Редактировать")
                        }
                        Button(onClick = {
                            pause()
                            a.applyEdit(start, end, style, title, tags.split(Regex("[,\\s]+")))
                        }, enabled = !ed.busy, shape = ControlShape) { Text("Применить") }
                    }
                }
                if (ed.busy && video == null) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("Готовлю предпросмотр с запасом по краям…")
                }
                if (ed.busy && video != null) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("Рендерю только этот клип…")
                }
                ed.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (playerError) Text("Не удалось открыть видео предпросмотра", color = MaterialTheme.colorScheme.error)
                run {
                    BoxWithConstraints(Modifier.fillMaxWidth().weight(if (controls) 1.2f else 1f), contentAlignment = Alignment.Center) {
                        val frameWidth = minOf(maxWidth, maxHeight * (9f / 16f))
                        if (frameWidth > 0.dp) {
                            Box(Modifier.width(frameWidth).aspectRatio(9f / 16f).background(androidx.compose.ui.graphics.Color.Black)) {
                                key(source) { AndroidView(factory = { ctx ->
                                    VideoView(ctx).also { player ->
                                        player.setOnPreparedListener {
                                            player.seekTo(latestLo)
                                            pos = latestLo
                                            ready = true
                                        }
                                        player.setOnCompletionListener { playing = false; pos = latestHi }
                                        player.setOnErrorListener { _, _, _ -> playerError = true; ready = false; playing = false; true }
                                        player.setVideoURI(Uri.fromFile(source))
                                        view = player
                                    }
                                }, modifier = Modifier.fillMaxSize(), onReset = null, onRelease = { it.stopPlayback() }) }
                                if (video != null && ed.subtitles) {
                                    val phrase = SubtitleDrawing.phraseAt(phrases, pos / 1000.0)
                                    val currentStyle by rememberUpdatedState(style)
                                    CaptionCanvas(
                                        phrase.ifEmpty { if (playing || !controls) emptyList() else sampleCaption },
                                        pos / 1000.0, style,
                                        Modifier.fillMaxSize().pointerInput(ed.clip.id, ed.busy) {
                                            if (!ed.busy) detectDragGestures { change, drag ->
                                                change.consume()
                                                style = currentStyle.copy(x = (currentStyle.x + drag.x / size.width).coerceIn(0f, 1f),
                                                    y = (currentStyle.y + drag.y / size.height).coerceIn(0f, 1f))
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(enabled = ready, onClick = { seek(pos - 5000) }) { Text("−5 с") }
                        TextButton(enabled = ready, onClick = {
                            if (playing) pause() else {
                                if (pos >= hiMs || pos < loMs) seek(loMs)
                                view?.start()
                                playing = true
                            }
                        }) { Text(if (playing) "Пауза" else "Пуск") }
                        TextButton(enabled = ready, onClick = { seek(pos + 5000) }) { Text("+5 с") }
                        Text("${fmtTime((pos - loMs).coerceAtLeast(0) / 1000.0)} / ${fmtTime(end - start)}")
                    }
                    Slider(value = pos.coerceIn(loMs, hiMs).toFloat(), onValueChange = { pause(); seek(it.toInt()) },
                        valueRange = loMs.toFloat()..hiMs.toFloat(), enabled = ready)
                    if (controls) Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())) {
                        if (video == null) {
                            OutlinedButton(onClick = a.prepareEditor, enabled = !ed.busy) {
                                Text(if (ed.error == null) "Подрезать и настроить субтитры" else "Повторить подготовку")
                            }
                        } else {
                        val startMin = ed.min.toFloat()
                        val startMax = minOf((ed.originalStart + 5).toFloat(), (end - 0.5).toFloat())
                        val endMin = maxOf((ed.originalEnd - 5).toFloat(), (start + 0.5).toFloat())
                        val endMax = ed.max.toFloat()
                        if (startMax > startMin) {
                            Text("Начало: %.1f с (%+.1f с)".format(start, start - ed.originalStart))
                            Slider(start.toFloat().coerceIn(startMin, startMax), {
                                pause(); start = it.toDouble().coerceIn(ed.min, minOf(ed.originalStart + 5, end - 0.5))
                                val t = ((start - from) * 1000).toInt(); pos = t; view?.seekTo(t)
                            }, valueRange = startMin..startMax, enabled = !ed.busy)
                        }
                        if (endMax > endMin) {
                            Text("Конец: %.1f с (%+.1f с)".format(end, end - ed.originalEnd))
                            Slider(end.toFloat().coerceIn(endMin, endMax), {
                                pause(); end = it.toDouble().coerceIn(maxOf(ed.originalEnd - 5, start + 0.5), ed.max)
                                val t = ((end - from) * 1000).toInt(); pos = t; view?.seekTo(t)
                            }, valueRange = endMin..endMax, enabled = !ed.busy)
                        }
                        if (ed.subtitles) {
                            Text("Стиль субтитров")
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                for ((label, preset) in subtitlePresets) OutlinedButton(onClick = {
                                    style = preset.copy(x = style.x, y = style.y)
                                }, enabled = !ed.busy) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(label)
                                        CaptionCanvas(sampleCaption, 0.7, preset.copy(y = 0.5f, size = preset.size * 2),
                                            Modifier.width(130.dp).height(32.dp).background(androidx.compose.ui.graphics.Color.DarkGray))
                                    }
                                }
                            }
                            LabeledSlider("Горизонталь", style.x, 0f..1f, !ed.busy) { style = style.copy(x = it) }
                            LabeledSlider("Вертикаль", style.y, 0f..1f, !ed.busy) { style = style.copy(y = it) }
                            LabeledSlider("Размер", style.size.toFloat(), 28f..112f, !ed.busy) { style = style.copy(size = it.toInt()) }
                            LabeledSlider("Обводка", style.outline, 0f..14f, !ed.busy) { style = style.copy(outline = it) }
                            LabeledSlider("Тень", style.shadow, 0f..16f, !ed.busy) { style = style.copy(shadow = it) }
                            Row(Modifier.horizontalScroll(rememberScrollState())) {
                                for ((name, font) in listOf("Обычный" to "sans-serif", "С засечками" to "serif", "Моно" to "monospace"))
                                    TextButton(onClick = { style = style.copy(font = font) }, enabled = !ed.busy) { Text(name) }
                            }
                            Text("Цвет текста")
                            Palette(false, !ed.busy) { style = style.copy(color = it) }
                            Text("Фон")
                            Palette(true, !ed.busy) { style = style.copy(background = it) }
                        }
                        }
                        OutlinedTextField(title, { title = it.take(120) }, label = { Text("Название") },
                            enabled = !ed.busy, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(tags, { tags = it.take(320) }, label = { Text("Хэштеги через пробел") },
                            enabled = !ed.busy, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}

private val sampleCaption = listOf(Word("Вот", 0.0, 0.5), Word("это", 0.5, 1.0), Word("момент!", 1.0, 1.5))

@Composable
private fun CaptionCanvas(words: List<Word>, time: Double, style: SubtitleStyle, modifier: Modifier) {
    Canvas(modifier) {
        drawIntoCanvas {
            val c = it.nativeCanvas
            val save = c.save()
            c.scale(size.width / SubtitleDrawing.WIDTH, size.height / SubtitleDrawing.HEIGHT)
            SubtitleDrawing.draw(c, words, time, style)
            c.restoreToCount(save)
        }
    }
}

@Composable
private fun Palette(background: Boolean, enabled: Boolean, onColor: (Int) -> Unit) {
    val colors = listOf("Белый" to Color.WHITE, "Жёлтый" to Color.YELLOW, "Бирюзовый" to Color.CYAN,
        "Розовый" to Color.MAGENTA, "Чёрный" to Color.BLACK)
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        if (background) TextButton(onClick = { onColor(Color.TRANSPARENT) }, enabled = enabled) { Text("Без фона") }
        for ((name, value) in colors) TextButton(onClick = {
            onColor(if (background) (value and 0x00FFFFFF) or 0x96000000.toInt() else value)
        }, enabled = enabled) { Text(name) }
    }
}
