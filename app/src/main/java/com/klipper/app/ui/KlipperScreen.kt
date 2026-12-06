@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.klipper.app.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.ui.draw.rotate
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.ButtonDefaults
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import com.klipper.app.R
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.klipper.app.Phase
import com.klipper.app.UiState
import com.klipper.app.model.ClipItem
import com.klipper.app.model.Layout
import com.klipper.app.model.Settings
import com.klipper.app.model.PeakPosition
import com.klipper.app.model.SubtitleMode
import com.klipper.app.model.Signal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class Actions(
    val pickVideo: () -> Unit,
    val pickBanner: () -> Unit,
    val removeBanner: () -> Unit,
    val setLink: (String) -> Unit,
    val start: () -> Unit,
    val cancel: () -> Unit,
    val settings: ((Settings) -> Settings) -> Unit,
    val setTab: (Int) -> Unit,
    val toggleSelect: (Long) -> Unit,
    val selectAll: (Boolean) -> Unit,
    val replaceSelected: () -> Unit,
    val saveClip: (Long) -> Unit,
    val saveAll: () -> Unit,
    val makeZip: () -> Unit,
    val share: (Uri, String) -> Unit,
    val clearHistory: () -> Unit,
    val clearMessage: () -> Unit,
    val configureAuto: (String) -> Unit,
    val openEditor: (Long) -> Unit,
    val prepareEditor: () -> Unit,
    val closeEditor: () -> Unit,
    val applyEdit: (Double, Double, com.klipper.app.video.SubtitleStyle, String, List<String>) -> Unit
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KlipperScreen(state: UiState, a: Actions) {
    state.editor?.let { ClipEditor(it, a) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.message) {
        state.message?.let { snackbar.showSnackbar(it); a.clearMessage() }
    }
    val colors = MaterialTheme.colorScheme
    val navColors = NavigationBarItemDefaults.colors(
        indicatorColor = colors.primaryContainer,
        selectedIconColor = colors.onPrimaryContainer,
        selectedTextColor = colors.onSurface,
        unselectedIconColor = colors.onSurfaceVariant,
        unselectedTextColor = colors.onSurfaceVariant
    )
    val selected = state.clips.count { it.selected }
    val busy = state.phase == Phase.RUNNING || state.replacing.isNotEmpty()

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            Column {
                if (state.tab == 1 && (selected > 0 || state.replacing.isNotEmpty())) ReplaceBar(state, selected, a)
                NavigationBar(containerColor = colors.surfaceContainer, tonalElevation = 0.dp) {
                    NavigationBarItem(colors = navColors, selected = state.tab == 0, onClick = { a.setTab(0) },
                        icon = { Icon(painterResource(R.drawable.ic_nav_start), null) }, label = { Text("Старт") })
                    NavigationBarItem(colors = navColors, selected = state.tab == 1, onClick = { a.setTab(1) },
                        icon = {
                            BadgedBox(badge = { if (state.clips.isNotEmpty()) Badge { Text("${state.clips.size}") } }) {
                                Icon(painterResource(R.drawable.ic_nav_clips), null)
                            }
                        }, label = { Text("Клипы") })
                    NavigationBarItem(colors = navColors, selected = state.tab == 2, onClick = { a.setTab(2) },
                        icon = { Icon(painterResource(R.drawable.ic_nav_search), null) }, label = { Text("Поиск") })
                    NavigationBarItem(colors = navColors, selected = state.tab == 3, onClick = { a.setTab(3) },
                        icon = { Icon(painterResource(R.drawable.ic_nav_look), null) }, label = { Text("Вид") })
                    NavigationBarItem(colors = navColors, selected = state.tab == 4, onClick = { a.setTab(4) },
                        icon = { Icon(painterResource(R.drawable.ic_nav_banner), null) }, label = { Text("Баннер") })
                }
            }
        }
    ) { pad ->
        Surface(Modifier.padding(pad).fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            when (state.tab) {
                0 -> StartTab(state, a, busy)
                1 -> ClipsTab(state, a)
                2 -> SearchTab(state, a, busy)
                3 -> LookTab(state, a, busy)
                else -> BannerTab(state, a, busy)
            }
        }
    }
}

@Composable
private fun StartHero(version: String) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.padding(top = 16.dp).fillMaxWidth(),
        color = colors.primaryContainer,
        contentColor = colors.onPrimaryContainer,
        shape = HeroShape
    ) {
        BoxWithConstraints {
            val showMotif = maxWidth >= 305.dp && LocalDensity.current.fontScale <= 1.3f
            Row(Modifier.padding(horizontal = 20.dp, vertical = 22.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(shape = ControlShape, color = colors.secondaryContainer, contentColor = colors.onSecondaryContainer) {
                        Text(if (version.isNotBlank()) "СТУДИЯ КЛИПОВ · $version" else "СТУДИЯ КЛИПОВ",
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp), style = MaterialTheme.typography.labelSmall)
                    }
                    Text("Клиппер", style = MaterialTheme.typography.displaySmall)
                    Text("Превращай моменты стрима в вертикальные клипы.", style = MaterialTheme.typography.bodyMedium)
                }
                if (showMotif) Box(Modifier.size(60.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(49.dp).rotate(-22f).background(colors.tertiaryContainer, RoundedCornerShape(17.dp)))
                    Box(Modifier.size(43.dp).rotate(14f).background(colors.primary, RoundedCornerShape(23.dp, 12.dp, 23.dp, 12.dp)))
                    Icon(painterResource(R.drawable.ic_nav_start), contentDescription = null, tint = colors.onPrimary,
                        modifier = Modifier.size(23.dp))
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Старт
@Composable
private fun StartTab(state: UiState, a: Actions, busy: Boolean) {
    val running = state.phase == Phase.RUNNING
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val version = remember { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "" }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            StartHero(version)
        }
        item {
            Section("Откуда брать стрим") {
                OutlinedTextField(
                    value = state.link, onValueChange = a.setLink, enabled = !busy, singleLine = true,
                    label = { Text("Ссылка на запись Twitch") },
                    placeholder = { Text("twitch.tv/videos/123456789") },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { clipboard.getText()?.text?.let { a.setLink(it) } }, enabled = !busy) { Text("Вставить ссылку") }
                    OutlinedButton(onClick = a.pickVideo, enabled = !busy) {
                        Text(if (state.videoUri == null) "Видеофайл" else "Файл: ${state.videoName.take(18)}")
                    }
                }
                if (state.link.isNotBlank() && state.videoUri != null) {
                    Text("Заполнена ссылка, поэтому файл не используется.", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(
                    "Работает с публичными записями. Записи только для подписчиков или удалённые не скачаются. Нарезай чужие стримы с разрешения автора.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        item {
            if (running) {
                Section("Идёт поиск") {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text("${state.status} · этапов: ${state.completedStages}/${com.klipper.app.MainViewModel.TOTAL_STAGES}")
                    OutlinedButton(onClick = a.cancel) { Text("Остановить") }
                }
            } else {
                GradientActionButton("Найти моменты и сделать клипы", a.start,
                    !busy && (state.videoUri != null || state.link.isNotBlank()))
            }
        }
        item {
            var channel by remember(state.autoChannel) { mutableStateOf(state.autoChannel) }
            Section("Автонарезка Twitch", "Android проверяет канал примерно раз в 15 минут. Новые завершённые записи идут в очередь; результат появится в Загрузки/Клиппер.") {
                OutlinedTextField(value = channel, onValueChange = { channel = it },
                    label = { Text("Логин канала") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    Button(onClick = { a.configureAuto(channel) }, enabled = channel.isNotBlank()) { Text("Включить") }
                    if (state.autoChannel.isNotBlank()) TextButton(onClick = { a.configureAuto("") }) { Text("Отключить") }
                }
                if (state.autoChannel.isNotBlank()) Text("Канал: ${state.autoChannel}")
            }
        }
        state.error?.let { e ->
            item { Text(e, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
        }
        if (state.phase == Phase.DONE && !running) {
            item {
                Section("Готово: ${state.clips.size} клипов") {
                    Text("Посмотри их, отметь те, что не понравились, и приложение подберёт другие моменты без повторов.",
                        style = MaterialTheme.typography.bodyMedium)
                    Button(onClick = { a.setTab(1) }) { Text("Открыть клипы") }
                }
            }
        }
        if (state.notes.isNotEmpty()) {
            item {
                Section("Что происходило") {
                    state.notes.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

// ---------------------------------------------------------------- Клипы
@Composable
private fun ClipsTab(state: UiState, a: Actions) {
    var playingId by remember { mutableStateOf<Long?>(null) }
    if (state.clips.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Клипов пока нет", style = MaterialTheme.typography.titleLarge)
                Text("Запусти поиск на вкладке «Старт». Готовые клипы появятся здесь, их можно смотреть прямо в приложении.",
                    textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = { a.setTab(0) }) { Text("К поиску") }
            }
        }
        return
    }
    val allSelected = state.clips.all { it.selected }
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column(Modifier.padding(top = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Клипы: ${state.clips.size}", style = MaterialTheme.typography.headlineSmall)
                Text("Нажми на кадр, чтобы посмотреть. Не понравился клип? Отметь его галочкой и нажми «Заменить»: найдётся другой момент из этого же стрима, которого ещё не было.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = a.saveAll) { Text("Сохранить все") }
                    OutlinedButton(onClick = a.makeZip) { Text("Собрать ZIP") }
                    state.zipUri?.let { z -> OutlinedButton(onClick = { a.share(z, "application/zip") }) { Text("Поделиться ZIP") } }
                    TextButton(onClick = { a.selectAll(!allSelected) }) { Text(if (allSelected) "Снять отметки" else "Отметить все") }
                }
            }
        }
        items(state.clips, key = { it.id }) { c ->
            ClipCard(c, c.id in state.replacing, playingId == c.id,
                onPlay = { playingId = if (playingId == c.id) null else c.id }, a = a)
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun ClipCard(c: ClipItem, replacing: Boolean, playing: Boolean, onPlay: () -> Unit, a: Actions) {
    Card(
        shape = ClipShape,
        colors = CardDefaults.cardColors(
            containerColor = if (c.selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.width(128.dp).aspectRatio(9f / 16f)) {
                VideoPreview(c.file, playing && !replacing, onPlay, Modifier.fillMaxSize())
                if (replacing) {
                    Box(Modifier.fillMaxSize().padding(0.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(c.title.ifBlank { "Момент ${fmtTime(c.peakSec)}" }, style = MaterialTheme.typography.titleMedium)
                Text("${(c.endSec - c.startSec).toInt()} с · оценка ${"%.1f".format(c.score)}",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (c.hashtags.isNotEmpty()) Text(c.hashtags.joinToString(" ") { "#$it" })
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    OutlinedButton(onClick = { a.openEditor(c.id) }, enabled = !replacing) { Text("Редактор") }
                    TextButton(onClick = { a.toggleSelect(c.id) }, enabled = !replacing) {
                        Text(if (c.selected) "Отменить оценку" else "Не нравится")
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (c.savedUri == null) OutlinedButton(onClick = { a.saveClip(c.id) }, enabled = !replacing) { Text("Сохранить") }
                    else Text("В галерее", modifier = Modifier.padding(8.dp))
                    c.savedUri?.let { u -> OutlinedButton(onClick = { a.share(u, "video/mp4") }) { Text("Поделиться") } }
                }
            }
        }
        c.subtitleNote?.let { Text(it, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp), style = MaterialTheme.typography.bodySmall) }
        val signals = c.tags.filter { it != "интересный момент" }
        if (signals.isNotEmpty() || c.speechExcerpt.isNotBlank() || c.viewerTitle.isNotBlank() || c.chatQuotes.isNotEmpty()) {
            Surface(
                Modifier.padding(horizontal = 8.dp, vertical = 6.dp).fillMaxWidth(),
                shape = ClipShape, color = MaterialTheme.colorScheme.surfaceContainerHigh
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Что здесь интересного", style = MaterialTheme.typography.titleSmall)
                    if (signals.isNotEmpty()) Text("Сигналы поиска: ${signals.joinToString(", ")}", style = MaterialTheme.typography.bodySmall)
                    if (c.speechExcerpt.isNotBlank()) Text("Авторасшифровка: «${c.speechExcerpt}»", style = MaterialTheme.typography.bodySmall)
                    if (c.viewerTitle.isNotBlank()) Text("Название зрительского клипа: «${c.viewerTitle}»", style = MaterialTheme.typography.bodySmall)
                    c.chatQuotes.forEach { Text("Реакция чата: «$it»", style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
}

@Composable
private fun GradientActionButton(label: String, click: () -> Unit, enabled: Boolean, modifier: Modifier = Modifier.fillMaxWidth()) {
    val colors = MaterialTheme.colorScheme
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val corner by animateDpAsState(if (pressed) 16.dp else 32.dp, label = "actionCorners")
    Button(onClick = click, enabled = enabled, modifier = modifier,
        interactionSource = interactions, shape = RoundedCornerShape(corner),
        colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent, contentColor = colors.onPrimaryContainer),
        contentPadding = PaddingValues(0.dp)) {
        val background = if (enabled) Modifier.background(Brush.horizontalGradient(listOf(colors.primaryContainer, androidx.compose.ui.graphics.lerp(colors.primaryContainer, colors.tertiaryContainer, 0.25f)))) else Modifier
        Box(Modifier.fillMaxWidth().then(background).padding(horizontal = 14.dp, vertical = 15.dp), contentAlignment = Alignment.Center) {
            Text(label, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun ReplaceBar(state: UiState, selected: Int, a: Actions) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, tonalElevation = 3.dp) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.replacing.isNotEmpty()) {
                LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth())
                Text(state.replaceStatus.ifEmpty { "Заменяю клипы…" }, style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = a.cancel) { Text("Остановить") }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GradientActionButton("Заменить выбранные ($selected)", a.replaceSelected, true, Modifier.weight(1f))
                    TextButton(onClick = { a.selectAll(false) }) { Text("Снять") }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Поиск
@Composable
private fun SearchTab(state: UiState, a: Actions, busy: Boolean) {
    val s = state.settings
    fun toggle(sig: Signal, on: Boolean) {
        val next = if (on) s.signals + sig else s.signals - sig
        if (next.isNotEmpty()) a.settings { it.copy(signals = next) }
    }
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column(Modifier.padding(top = 20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Как искать моменты", style = MaterialTheme.typography.headlineSmall)
                Text("Чем больше признаков совпало в одном месте (например, смех в чате и крик), тем выше момент в списке.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        item {
            Section("Положение главного момента") {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PeakPosition.entries.forEach { position ->
                        FilterChip(selected = s.peakPosition == position, onClick = { a.settings { it.copy(peakPosition = position) } },
                            enabled = !busy, label = { Text(position.title) })
                    }
                }
            }
        }
        item {
            Section("Из Twitch (быстро, секунды)") {
                Signal.values().filter { it.fromTwitch }.forEach { sig ->
                    SwitchRow(sig.title, sig.hint, sig in s.signals, !busy) { toggle(sig, it) }
                }
            }
        }
        item {
            Section("По звуку и речи (дольше)") {
                Signal.values().filter { !it.fromTwitch }.forEach { sig ->
                    SwitchRow(sig.title, sig.hint, sig in s.signals, !busy) { toggle(sig, it) }
                }
                HorizontalDivider()
                SwitchRow(
                    "Глубокий поиск по всему звуку",
                    "Слушает звук всей записи, а не только вокруг находок Twitch. Находит больше моментов без реакции чата, но на длинных стримах это минуты.",
                    s.deepSearch, !busy
                ) { on -> a.settings { it.copy(deepSearch = on) } }
            }
        }
        item {
            Section("Сколько и какой длины") {
                LabeledSlider("Клипов: ${s.clips}", s.clips.toFloat(), 3f..20f, !busy) { v -> a.settings { it.copy(clips = v.toInt()) } }
                Text("Длина клипа: ${s.minClipSeconds}–${s.maxClipSeconds} с", style = MaterialTheme.typography.bodyMedium)
                RangeSlider(
                    value = s.minClipSeconds.toFloat()..s.maxClipSeconds.toFloat(),
                    onValueChange = { r ->
                        val lo = r.start.toInt(); val hi = maxOf(r.endInclusive.toInt(), lo + 5)
                        a.settings { it.copy(minClipSeconds = lo, maxClipSeconds = hi) }
                    },
                    valueRange = 15f..90f, enabled = !busy
                )
            }
        }
        item {
            Section("Без повторов") {
                SwitchRow(
                    "Не повторять прошлые моменты",
                    "Если ты уже делал клипы из этого стрима, те же моменты не попадут в новые.",
                    s.avoidRepeats, !busy
                ) { on -> a.settings { it.copy(avoidRepeats = on) } }
                SwitchRow(
                    "Пропускать казино и слоты",
                    "Моменты, где стример говорит про казино, ставки и слоты, уходят вниз списка.",
                    s.skipCasino, !busy
                ) { on -> a.settings { it.copy(skipCasino = on) } }
                OutlinedButton(onClick = a.clearHistory, enabled = !busy) { Text("Забыть историю клипов") }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

// ---------------------------------------------------------------- Вид
@Composable
private fun LookTab(state: UiState, a: Actions, busy: Boolean) {
    val s = state.settings
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { Text("Как выглядят клипы", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 20.dp)) }
        item {
            Section("Раскладка", "Вебка стримера ищется автоматически. Если найти её уверенно не удалось, клип собирается без вебки.") {
                Layout.values().forEach { l ->
                    FilterChip(selected = s.layout == l, onClick = { a.settings { it.copy(layout = l) } },
                        label = { Text(l.title) }, enabled = !busy)
                }
            }
        }
        item {
            Section("Субтитры") {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SubtitleMode.entries.forEach { mode ->
                        FilterChip(selected = s.subtitleMode == mode, onClick = { a.settings { it.copy(subtitleMode = mode) } },
                            enabled = !busy, shape = ControlShape, label = { Text(mode.title) })
                    }
                }
                if (s.subtitleMode == SubtitleMode.AUTO) {
                    LabeledSlider("Порог уверенности Vosk: ${s.subtitleQuality}%", s.subtitleQuality.toFloat(), 0f..100f, !busy) { v ->
                        a.settings { it.copy(subtitleQuality = v.toInt()) }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = s.language == "ru", onClick = { a.settings { it.copy(language = "ru") } },
                        label = { Text("Речь: русский") }, enabled = !busy)
                    FilterChip(selected = s.language == "en", onClick = { a.settings { it.copy(language = "en") } },
                        label = { Text("English") }, enabled = !busy)
                }
                if (s.language == "ru") {
                    SwitchRow("Повышенная точность (Vosk 0.42)", "Офлайн после скачивания 1,8 ГБ. Требует много памяти; на неподходящем устройстве используется мобильная модель.", s.accurateRussian, !busy) { on ->
                        a.settings { it.copy(accurateRussian = on) }
                    }
                }
                var dictionary by remember { mutableStateOf(s.dictionary) }
                OutlinedTextField(dictionary, { dictionary = it.take(8000) }, enabled = !busy, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Словарь имён и игровых терминов") }, minLines = 2, maxLines = 5,
                    supportingText = { Text("Одна пара слов на строку: как услышано=как писать. Спорные пары пропускаются.") })
                OutlinedButton(onClick = { a.settings { it.copy(dictionary = dictionary) } }, enabled = !busy && dictionary != s.dictionary) {
                    Text("Сохранить словарь")
                }
                LabeledSlider("Размер субтитров: ${s.subtitleSize}", s.subtitleSize.toFloat(), 40f..96f, !busy) { v ->
                    a.settings { it.copy(subtitleSize = v.toInt()) }
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

// ---------------------------------------------------------------- Баннер
@Composable
private fun BannerTab(state: UiState, a: Actions, busy: Boolean) {
    val s = state.settings
    var playing by remember { mutableStateOf(false) }
    val hasBanner = s.bannerPath.isNotEmpty() && File(s.bannerPath).exists()
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { Text("Баннер", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 20.dp)) }
        item {
            Section("Как работает баннер",
                "Баннер встаёт ровно в середину каждого клипа на всю ширину экрана. Пока он идёт, клип стоит на паузе (и картинка, и звук), а баннер играет с обычной скоростью и со своим звуком. Клип становится длиннее на время баннера.") {
                OutlinedButton(onClick = a.pickBanner, enabled = !busy) {
                    Text(if (hasBanner) "Выбрать другой баннер" else "Выбрать баннер (картинка или видео)")
                }
            }
        }
        if (hasBanner) {
            item {
                Section("Твой баннер: ${state.bannerName}") {
                    if (s.bannerIsVideo) {
                        VideoPreview(File(s.bannerPath), playing, { playing = !playing },
                            Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                        Text("Нажми, чтобы посмотреть. Видео-баннер идёт целиком (не дольше 12 секунд).",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        val img by produceState<ImageBitmap?>(null, s.bannerPath) {
                            value = withContext(Dispatchers.IO) {
                                runCatching {
                                    val o = BitmapFactory.Options().apply { inSampleSize = 2 }
                                    BitmapFactory.decodeFile(s.bannerPath, o)?.asImageBitmap()
                                }.getOrNull()
                            }
                        }
                        img?.let {
                            Image(bitmap = it, contentDescription = null, contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxWidth())
                        }
                        LabeledSlider("Сколько показывать картинку: ${s.bannerImageSeconds} с", s.bannerImageSeconds.toFloat(), 2f..10f, !busy) { v ->
                            a.settings { it.copy(bannerImageSeconds = v.toInt()) }
                        }
                    }
                    SwitchRow("Вставлять баннер в клипы", null, s.bannerEnabled, !busy) { on -> a.settings { it.copy(bannerEnabled = on) } }
                    TextButton(onClick = a.removeBanner, enabled = !busy) { Text("Убрать баннер") }
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}
