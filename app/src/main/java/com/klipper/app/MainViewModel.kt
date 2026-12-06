package com.klipper.app

import android.app.Application
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.klipper.app.analysis.ClipMetadata
import com.klipper.app.analysis.Motion
import com.klipper.app.analysis.AudioFeatures
import com.klipper.app.analysis.MomentFinder
import com.klipper.app.export.Exporter
import com.klipper.app.model.BannerConfig
import com.klipper.app.model.CamRect
import com.klipper.app.model.ClipItem
import com.klipper.app.model.Layout
import com.klipper.app.model.Moment
import com.klipper.app.model.Settings
import com.klipper.app.model.Signal
import com.klipper.app.model.PeakPosition
import com.klipper.app.model.SubtitleMode
import com.klipper.app.speech.captionDecision
import com.klipper.app.model.Word
import com.klipper.app.speech.VoskManager
import com.klipper.app.twitch.AutoClips
import com.klipper.app.twitch.SharedVod
import com.klipper.app.twitch.VodInFlight
import com.klipper.app.twitch.TwitchSignals
import com.klipper.app.twitch.TwitchVod
import com.klipper.app.video.ClipRenderer
import com.klipper.app.video.FaceCamLocator
import com.klipper.app.video.SubtitleStyle
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.vosk.Model
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class Phase { IDLE, RUNNING, DONE }

data class EditVideo(val file: File, val from: Double, val to: Double, val words: List<Word>)
data class EditorState(val clip: ClipItem, val min: Double, val max: Double, val originalStart: Double,
    val originalEnd: Double, val style: SubtitleStyle, val subtitles: Boolean,
    val video: EditVideo? = null, val busy: Boolean = true, val error: String? = null)

data class UiState(
    val tab: Int = 0,
    val videoUri: Uri? = null,
    val videoName: String = "",
    val bannerName: String = "",
    val link: String = "",
    val settings: Settings = Settings(),
    val phase: Phase = Phase.IDLE,
    val progress: Float = 0f,
    val completedStages: Int = 0,
    val status: String = "",
    val clips: List<ClipItem> = emptyList(),
    val replacing: Set<Long> = emptySet(),
    val replaceStatus: String = "",
    val zipUri: Uri? = null,
    val notes: List<String> = emptyList(),
    val error: String? = null,
    val message: String? = null,
    val editor: EditorState? = null,
    val autoChannel: String = ""
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    companion object {
        internal const val TOTAL_STAGES = 6
        private val speechModelLock = Mutex()
        private var instance: MainViewModel? = null
        @Synchronized internal fun shared(app: Application): MainViewModel =
            instance ?: MainViewModel(app).also { instance = it }
    }
    private val prefs = app.getSharedPreferences("klipper", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(UiState(settings = loadSettings(), bannerName = prefs.getString("ban_name", "") ?: "",
        autoChannel = AutoClips.prefs(app).getString("channel", "").orEmpty(),
        link = prefs.getString("run_link", "").orEmpty(),
        videoUri = prefs.getString("run_uri", null)?.let(Uri::parse),
        videoName = if (prefs.contains("run_uri")) "Предыдущий файл" else "",
        error = if (prefs.contains("run_link") || prefs.contains("run_uri"))
            "Предыдущая обработка прервана. Запусти её заново, чтобы начать с исходного видео." else null))
    val state: StateFlow<UiState> = _state
    private var job: Job? = null
    private data class PendingRun(val uri: Uri?, val link: String, val vodId: String?, val settings: Settings)
    private var pendingRun: PendingRun? = null

    internal fun acceptShare(text: String) {
        val id = SharedVod.extractId(text)
        if (id == null) {
            _state.update { it.copy(tab = 0, error = "Нужна ссылка на запись Twitch: twitch.tv/videos/…") }
            return
        }
        val st = _state.value
        if (st.phase == Phase.RUNNING || st.replacing.isNotEmpty() || st.editor != null) {
            toast(if (pendingRun?.vodId == id) "Эта запись уже обрабатывается" else "Сначала закончи текущую операцию и отправь ссылку снова")
            return
        }
        val ctx = getApplication<Application>()
        if (prefs.getBoolean("processed_vod_$id", false) || AutoClips.prefs(ctx).getBoolean("done_$id", false)) {
            toast("Эта запись уже обработана. Для повторного поиска вставь ссылку вручную.")
            return
        }
        _state.update { it.copy(tab = 0, link = SharedVod.url(id), error = null) }
        start()
    }
    private var nextId = 1L

    // Что помним о текущем стриме, чтобы заменять клипы без повторов.
    private class AudioCover(val uri: Uri, val baseSec: Double, val fromSec: Double, val toSec: Double)
    private class Session(
        val key: String, val localUri: Uri?, val vod: TwitchVod.Resolved?, val dur: Double,
        var pool: List<Moment>, val used: MutableList<Double>
    ) {
        var cam: CamRect? = null
        var layout: Layout? = null
    }
    private var session: Session? = null

    private data class ClipRecipe(
        val initialStart: Double, val initialEnd: Double, val layout: Layout, val cam: CamRect,
        val focus: Float?, val settings: Settings, val banner: BannerConfig?, val style: SubtitleStyle, val subtitleEnabled: Boolean
    )
    private val recipes = mutableMapOf<Long, ClipRecipe>()
    private var editorJob: Job? = null
    private var editorSource: Pair<Uri, Double>? = null
    private var editorTemp: File? = null

    fun openEditor(id: Long) {
        val st = _state.value
        if (st.phase == Phase.RUNNING || st.replacing.isNotEmpty() || st.editor != null) return
        val clip = st.clips.firstOrNull { it.id == id } ?: return
        val recipe = recipes[id] ?: return
        val sess = session ?: return
        val lo = max(0.0, recipe.initialStart - 5)
        val hi = min(sess.dur, recipe.initialEnd + 5)
        _state.update { it.copy(editor = EditorState(clip, lo, hi, recipe.initialStart, recipe.initialEnd,
            recipe.style, recipe.subtitleEnabled, busy = false)) }
    }

    fun prepareEditor() {
        val ed = _state.value.editor ?: return
        if (ed.busy || ed.video != null) return
        val recipe = recipes[ed.clip.id] ?: return
        val sess = session ?: return
        val ctx = getApplication<Application>()
        val lo = ed.min
        val hi = ed.max
        _state.update { it.copy(editor = it.editor?.copy(busy = true, error = null)) }
        editorJob = viewModelScope.launch {
            val temp = File(ctx.cacheDir, "edit-${UUID.randomUUID()}").apply { mkdirs() }
            editorTemp = temp
            var keep = false
            try {
                val (uri, offset) = if (sess.vod != null) {
                    val piece = withContext(Dispatchers.IO) {
                        TwitchVod.downloadVideoRange(ctx, sess.vod, lo, hi, "e${System.nanoTime()}") { !isActive }
                    }
                    withContext(Dispatchers.IO) { check(piece.file.renameTo(File(temp, "source.ts"))) { "Не удалось сохранить фрагмент" } }
                    TwitchVod.uriOf(File(temp, "source.ts")) to piece.offsetSec
                } else sess.localUri!! to lo
                editorSource = uri to offset
                val len = hi - lo
                val vosk = VoskManager(ctx)
                val model = openModel(ctx, vosk, recipe.settings, recipe.subtitleEnabled)
                val words = try {
                    check(!recipe.subtitleEnabled || model != null) { "Распознавание речи недоступно. Исходный клип не изменён." }
                    if (model == null) emptyList() else withContext(Dispatchers.Default) {
                        com.klipper.app.speech.correctWords(vosk.transcribe(model, uri, offset, offset + len, {}) { !isActive }, recipe.settings.dictionary)
                    }
                } finally { model?.close() }
                val proxy = File(temp, "preview.mp4")
                ClipRenderer.render(ctx, uri, offset, offset + len, recipe.layout, recipe.cam,
                    emptyList(), recipe.style.size, proxy, focusX = recipe.focus)
                _state.update { it.copy(editor = it.editor?.copy(video = EditVideo(proxy, lo, hi, words), busy = false)) }
                keep = true
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                _state.update { it.copy(editor = it.editor?.copy(busy = false, error = e.message ?: "Ошибка предпросмотра")) }
            } finally {
                if (!keep) withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { temp.deleteRecursively() }
            }
        }
    }

    fun closeEditor() {
        val worker = editorJob
        val temp = editorTemp
        editorJob = null
        editorTemp = null
        editorSource = null
        _state.update { it.copy(editor = null) }
        worker?.cancel()
        if (temp != null) viewModelScope.launch(Dispatchers.IO) { worker?.join(); temp.deleteRecursively() }
    }

    fun applyEdit(start: Double, end: Double, style: SubtitleStyle, title: String, tags: List<String>) {
        val ed = _state.value.editor ?: return
        if (ed.busy) return
        val recipe = recipes[ed.clip.id] ?: return
        require(start >= ed.min && end <= ed.max && start < end &&
            abs(start - recipe.initialStart) <= 5.001 && abs(end - recipe.initialEnd) <= 5.001)
        val ctx = getApplication<Application>()
        val newTitle = title.trim().take(120)
        val cleanTags = tags.map { it.trim().trimStart('#') }.filter { it.isNotEmpty() }.distinct().take(12)
        if (start == ed.clip.startSec && end == ed.clip.endSec && style == recipe.style) {
            _state.update { st -> st.copy(clips = st.clips.map { c -> if (c.id == ed.clip.id)
                c.copy(title = newTitle, hashtags = cleanTags,
                        speechExcerpt = if (start == c.startSec && end == c.endSec) c.speechExcerpt else "",
                        viewerTitle = if (c.peakSec in start..end) c.viewerTitle else "",
                        chatQuotes = if (c.peakSec in start..end) c.chatQuotes else emptyList()) else c }, zipUri = null) }
            closeEditor()
            return
        }
        val video = ed.video ?: return
        val (uri, offset) = editorSource ?: return
        val temp = editorTemp
        _state.update { it.copy(editor = it.editor?.copy(busy = true, error = null)) }
        editorJob = viewModelScope.launch {
            val f = File(ctx.filesDir, "clips/klip_${stamp(ed.clip.peakSec)}_${UUID.randomUUID()}.mp4")
            var committed = false
            try {
                val a = start - video.from
                val b = end - video.from
                val words = if (!ed.subtitles) emptyList() else video.words.filter { it.endSec > a && it.startSec < b }
                    .map { it.copy(startSec = max(0.0, it.startSec - a), endSec = min(b - a, it.endSec - a)) }
                val bannerOk = ClipRenderer.render(ctx, uri, offset + a, offset + b, recipe.layout, recipe.cam,
                    words, style.size, f, recipe.banner, recipe.focus, style)
                check(f.isFile && f.length() > 0) { "Не удалось сохранить клип" }
                val old = ed.clip
                recipes[old.id] = recipe.copy(style = style)
                _state.update { st -> st.copy(editor = null, zipUri = null, clips = st.clips.map { c ->
                    if (c.id == old.id) c.copy(file = f, startSec = start, endSec = end, savedUri = null,
                        title = newTitle, hashtags = cleanTags,
                        speechExcerpt = if (start == c.startSec && end == c.endSec) c.speechExcerpt else "",
                        viewerTitle = if (c.peakSec in start..end) c.viewerTitle else "",
                        chatQuotes = if (c.peakSec in start..end) c.chatQuotes else emptyList()) else c
                }) }
                committed = true
                old.file.delete()
                if (recipe.banner != null && !bannerOk) toast("Клип сохранён, но баннер не вошёл в результат")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                _state.update { it.copy(editor = it.editor?.copy(busy = false, error = e.message ?: "Ошибка рендера")) }
            } finally {
                if (committed) {
                    editorTemp = null
                    editorSource = null
                    temp?.deleteRecursively()
                } else {
                    f.delete()
                    File(f.parentFile, f.nameWithoutExtension + "_base.mp4").delete()
                }
            }
        }
    }

    fun configureAuto(raw: String) {
        val channel = raw.trim().lowercase().removePrefix("https://www.twitch.tv/").trimEnd('/')
        if (channel.isNotEmpty() && !AutoClips.valid.matches(channel)) {
            toast("Введи логин канала Twitch")
            return
        }
        AutoClips.configure(getApplication<Application>(), channel)
        _state.update { it.copy(autoChannel = channel) }
        toast(if (channel.isEmpty()) "Автонарезка отключена" else "Автонарезка включена для $channel")
    }

    internal suspend fun processArchive(id: String): Int {
        val ctx = getApplication<Application>()
        val dir = File(ctx.filesDir, "auto/$id")
        try {
            process(ctx, null, "https://www.twitch.tv/videos/$id", loadSettings().copy(avoidRepeats = false), dir)
            val result = _state.value.clips
            val listing = result.joinToString("\n") { c ->
                "${c.file.name}: ${c.title} ${c.hashtags.joinToString(" ") { "#$it" }}"
            }
            val zip = withContext(Dispatchers.IO) { Exporter.saveZip(ctx, result.map { it.file }, listing, "klipper_vod_$id.zip") }
            check(zip != null) { "Не удалось сохранить ZIP" }
            return result.size
        } finally { withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { dir.deleteRecursively() } }
    }

    // ---------- настройки ----------
    private fun loadSettings(): Settings {
        val d = Settings()
        val sig = prefs.getString("signals", null)?.split(",")
            ?.mapNotNull { runCatching { Signal.valueOf(it) }.getOrNull() }?.toSet()
        return Settings(
            clips = prefs.getInt("clips", d.clips),
            minGapSeconds = prefs.getInt("gap", d.minGapSeconds),
            skipStartSeconds = prefs.getInt("skip_start", d.skipStartSeconds),
            skipEndSeconds = prefs.getInt("skip_end", d.skipEndSeconds),
            minClipSeconds = prefs.getInt("minclip", d.minClipSeconds),
            maxClipSeconds = prefs.getInt("maxclip", d.maxClipSeconds),
            signals = if (sig.isNullOrEmpty()) d.signals else if (prefs.getBoolean("signals_v1", false)) sig else sig + Signal.MOTION,
            deepSearch = prefs.getBoolean("deep", d.deepSearch),
            avoidRepeats = prefs.getBoolean("norepeat", d.avoidRepeats),
            skipCasino = prefs.getBoolean("casino", d.skipCasino),
            subtitleMode = runCatching { SubtitleMode.valueOf(prefs.getString("subtitle_mode", "").orEmpty()) }
                .getOrElse { if (prefs.getBoolean("subs", true)) SubtitleMode.ALWAYS else SubtitleMode.OFF },
            subtitleQuality = prefs.getInt("subtitle_quality", d.subtitleQuality).coerceIn(0, 100),
            language = prefs.getString("lang", d.language) ?: d.language,
            layout = runCatching { Layout.valueOf(prefs.getString("layout", d.layout.name)!!) }.getOrDefault(d.layout),
            subtitleSize = prefs.getInt("subsize", d.subtitleSize),
            bannerPath = prefs.getString("ban_path", d.bannerPath) ?: d.bannerPath,
            bannerIsVideo = prefs.getBoolean("ban_vid", d.bannerIsVideo),
            bannerEnabled = prefs.getBoolean("ban_on", d.bannerEnabled),
            bannerPause = true,
            bannerImageSeconds = prefs.getInt("ban_sec", d.bannerImageSeconds),
            accurateRussian = prefs.getBoolean("speech_big_ru", false),
            dictionary = prefs.getString("speech_dictionary", "").orEmpty(),
            peakPosition = runCatching { PeakPosition.valueOf(prefs.getString("peak_position", "").orEmpty()) }
                .getOrElse { if (prefs.getBoolean("peak_near_start", false)) PeakPosition.START else PeakPosition.CENTER }
        )
    }

    fun updateSettings(f: (Settings) -> Settings) {
        _state.update { it.copy(settings = f(it.settings)) }
        val s = _state.value.settings
        prefs.edit().putInt("gap", s.minGapSeconds).putInt("skip_start", s.skipStartSeconds).putInt("skip_end", s.skipEndSeconds).putInt("clips", s.clips).putInt("minclip", s.minClipSeconds).putInt("maxclip", s.maxClipSeconds)
            .putString("signals", s.signals.joinToString(",") { it.name }).putBoolean("signals_v1", true)
            .putBoolean("deep", s.deepSearch).putBoolean("norepeat", s.avoidRepeats).putBoolean("casino", s.skipCasino)
            .putBoolean("subs", s.subtitles).putString("subtitle_mode", s.subtitleMode.name).putInt("subtitle_quality", s.subtitleQuality).putString("lang", s.language).putString("layout", s.layout.name).putInt("subsize", s.subtitleSize)
            .putString("ban_path", s.bannerPath).putBoolean("ban_vid", s.bannerIsVideo).putBoolean("ban_on", s.bannerEnabled)
            .putInt("ban_sec", s.bannerImageSeconds).putBoolean("speech_big_ru", s.accurateRussian)
            .putString("speech_dictionary", s.dictionary).putString("peak_position", s.peakPosition.name).apply()
    }

    fun setTab(i: Int) { _state.update { it.copy(tab = i) } }
    fun clearMessage() { _state.update { it.copy(message = null) } }
    private fun toast(text: String) { _state.update { it.copy(message = text) } }

    /** Баннер: копируем выбранный файл внутрь приложения (картинка или видео), чтобы он не пропал. */
    fun setBanner(uri: Uri) {
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val mime = ctx.contentResolver.getType(uri) ?: ""
                    val isVideo = mime.startsWith("video/")
                    if (!isVideo && !mime.startsWith("image/")) error("нужна картинка или видео")
                    var name = "баннер"
                    ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                        val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (i >= 0 && c.moveToFirst()) name = c.getString(i)
                    }
                    ctx.filesDir.listFiles { f -> f.name.startsWith("banner_") }?.forEach { it.delete() }
                    val dest = File(ctx.filesDir, "banner_${System.currentTimeMillis()}." + (if (isVideo) "mp4" else "img"))
                    ctx.contentResolver.openInputStream(uri)!!.use { i -> dest.outputStream().use { o -> i.copyTo(o) } }
                    Triple(dest, isVideo, name)
                }
            }
            res.onSuccess { (f, v, n) ->
                prefs.edit().putString("ban_name", n).apply()
                updateSettings { it.copy(bannerEnabled = true, bannerPath = f.absolutePath, bannerIsVideo = v) }
                _state.update { it.copy(bannerName = n, error = null) }
            }.onFailure { e -> _state.update { it.copy(error = "Баннер: ${e.message}") } }
        }
    }

    fun removeBanner() {
        val path = _state.value.settings.bannerPath
        if (path.isNotEmpty()) File(path).delete()
        prefs.edit().remove("ban_name").apply()
        updateSettings { it.copy(bannerEnabled = false, bannerPath = "", bannerIsVideo = false) }
        _state.update { it.copy(bannerName = "") }
    }

    fun setVideo(uri: Uri) {
        val ctx = getApplication<Application>()
        var name = "видео"
        ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (i >= 0 && c.moveToFirst()) name = c.getString(i)
        }
        _state.update { it.copy(videoUri = uri, videoName = name, error = null) }
    }

    fun setLink(text: String) { _state.update { it.copy(link = text, error = null) } }

    fun cancel() {
        if (job?.isActive == true) job?.cancel()
        else pendingRun?.let { finishRun(it, "Остановлено", clearCheckpoint = true) }
    }

    // ---------- история: что уже было в клипах ----------
    private fun loadUsed(key: String): List<Double> =
        (prefs.getString("used_$key", "") ?: "").split(",").mapNotNull { it.toDoubleOrNull() }

    private fun saveUsed(key: String, list: List<Double>) {
        prefs.edit().putString("used_$key", list.takeLast(400).joinToString(",")).apply()
    }

    fun clearHistory() {
        val e = prefs.edit()
        prefs.all.keys.filter { it.startsWith("used_") }.forEach { e.remove(it) }
        e.apply()
        session?.used?.clear()
        toast("История очищена: прошлые моменты снова могут попасть в клипы")
    }

    // ---------- запуск ----------
    fun start() {
        val st = _state.value
        val link = st.link.trim()
        if (st.videoUri == null && link.isEmpty()) return
        if (st.phase == Phase.RUNNING || st.replacing.isNotEmpty() || st.editor != null) return
        val id = if (link.isEmpty()) null else TwitchVod.parseId(link)
        if (link.isNotEmpty() && id == null) {
            _state.update { it.copy(error = "Укажи ссылку на запись Twitch") }
            return
        }
        if (id != null && !VodInFlight.acquire(id)) {
            toast("Эта запись уже обрабатывается")
            return
        }
        val run = PendingRun(st.videoUri.takeIf { id == null }, id?.let(SharedVod::url).orEmpty(), id, st.settings)
        pendingRun = run
        val checkpoint = prefs.edit().remove("run_link").remove("run_uri")
        if (id != null) checkpoint.putString("run_link", run.link) else checkpoint.putString("run_uri", run.uri.toString())
        if (!checkpoint.commit()) {
            finishRun(run, "Не удалось сохранить задачу", clearCheckpoint = false, error = true)
            return
        }
        session = null
        recipes.clear()
        _state.update {
            it.copy(phase = Phase.RUNNING, progress = 0f, completedStages = 0, status = "Открываю источник…", clips = emptyList(), zipUri = null,
                error = null, notes = emptyList(), replacing = emptySet())
        }
        try {
            ProcessingService.start(getApplication<Application>(), process = true)
        } catch (e: Exception) {
            finishRun(run, "Android не разрешил запустить обработку. Запусти её с открытого экрана Клиппера.", clearCheckpoint = false, error = true)
        }
    }

    private fun finishRun(run: PendingRun, text: String, clearCheckpoint: Boolean, error: Boolean = false) {
        if (pendingRun !== run) return
        pendingRun = null
        run.vodId?.let(VodInFlight::release)
        if (clearCheckpoint) prefs.edit().remove("run_link").remove("run_uri").apply()
        if (error || _state.value.phase != Phase.DONE) _state.update { it.copy(phase = Phase.IDLE, status = text,
            error = text.takeIf { error }, message = text.takeUnless { error }) }
    }

    internal fun runFromService(scope: CoroutineScope, notifyResult: (String) -> Unit): Job? {
        val run = pendingRun ?: return null
        if (job?.isActive == true) return job
        val ctx = getApplication<Application>()
        val worker = scope.launch(start = CoroutineStart.LAZY) {
            var text = "Обработка прервана. Открой Клиппер, чтобы начать заново."
            var clear = false
            var error = true
            try {
                withTimeout(ProcessingService.MAX_MILLIS) { process(ctx, run.uri, run.link, run.settings) }
                check(_state.value.clips.isNotEmpty()) { "Не удалось создать ни одного клипа" }
                text = _state.value.status
                clear = true
                error = false
                run.vodId?.let { prefs.edit().putBoolean("processed_vod_$it", true).apply() }
            } catch (e: TimeoutCancellationException) {
                text = "Обработка остановлена: превышен лимит в 2 часа"
            } catch (e: CancellationException) {
                if (scope.isActive) {
                    text = "Обработка остановлена"
                    clear = true
                    error = false
                }
            } catch (e: Exception) {
                text = "Не удалось обработать видео: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                finishRun(run, text, clear, error)
                notifyResult(text)
            }
        }
        job = worker
        worker.start()
        return worker
    }

    private fun stage(completed: Int, text: String) =
        _state.update { it.copy(status = text, completedStages = completed) }

    private fun status(text: String, p: Float? = null) =
        _state.update { it.copy(status = text, progress = p ?: it.progress) }

    private fun note(text: String) = _state.update { it.copy(notes = it.notes + text) }

    private fun mediaDuration(ctx: Context, uri: Uri): Double {
        val m = MediaMetadataRetriever()
        return try {
            m.setDataSource(ctx, uri)
            (m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000.0
        } finally { m.release() }
    }

    private suspend fun openModel(ctx: Context, vosk: VoskManager, s: Settings, need: Boolean): Model? {
        if (!need) return null
        return try {
            withContext(Dispatchers.IO) {
                speechModelLock.withLock {
                    fun open(lang: String): Model {
                        if (!vosk.hasModel(lang)) status(if (lang == "ru-big") "Скачиваю Vosk 0.42 (1,8 ГБ)…" else "Скачиваю мобильную модель речи…")
                        return vosk.ensureModel(lang, { !isActive }) { p -> _state.update { it.copy(progress = 0.4f + p * 0.05f) } }
                    }
                    if (s.language == "ru" && s.accurateRussian) {
                        val am = ctx.getSystemService(android.app.ActivityManager::class.java)
                        val info = android.app.ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
                        if (am != null && !am.isLowRamDevice && !info.lowMemory && info.totalMem >= 7_000_000_000L) {
                            try { open("ru-big") }
                            catch (e: CancellationException) { throw e }
                            catch (e: Exception) {
                                note("Большая модель недоступна (${e.message}). Используется мобильная модель.")
                                open("ru")
                            }
                        } else {
                            note("Большая модель отключена из-за ограничений памяти. Используется мобильная модель.")
                            open("ru")
                        }
                    } else open(s.language)
                }
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            note("Распознавание речи недоступно (${e.message}). Клипы будут без субтитров, восклицания не учитываются.")
            null
        }
    }

    private class Timings {
        private val durations = java.util.concurrent.ConcurrentHashMap<String, Long>()
        suspend fun <T> span(stage: String, block: suspend () -> T): T {
            val start = android.os.SystemClock.elapsedRealtime()
            try { return block() } finally {
                durations.merge(stage, android.os.SystemClock.elapsedRealtime() - start) { a, b -> a + b }
            }
        }
        fun text(): String = listOf("Скачивание", "Обработка аудио", "Распознавание речи", "Анализ чата", "Поиск моментов", "Рендеринг")
            .joinToString(" · ") { stage -> durations[stage]?.let { "$stage: ${"%.2f".format(it / 1000.0)} с" } ?: "$stage: не выполнялось" }
    }

    private fun featureTags(c: ClipItem): Set<Signal> = c.tags.mapNotNull { tag -> when {
        tag.startsWith("клипы зрителей") -> Signal.VIEWER_CLIPS
        tag == "реакция чата" -> Signal.CHAT
        tag == "смех" -> Signal.LAUGH
        tag == "крик" -> Signal.SCREAM
        tag == "громкий момент" || tag == "звуковое событие" -> Signal.LOUD
        tag == "движение в кадре" -> Signal.MOTION
        tag == "восклицания" -> Signal.EXCLAIM
        else -> null
    } }.toSet()

    private fun rate(c: ClipItem, disliked: Boolean) {
        val sess = session ?: return
        val key = "rating_${sess.key}_${c.peakSec}"
        val score = org.json.JSONObject().put("features", org.json.JSONArray(featureTags(c).map { it.name }))
            .put("score", c.score).put("start", c.startSec).put("end", c.endSec).put("peak", c.peakSec)
            .put("tags", org.json.JSONArray(c.tags)).put("at", System.currentTimeMillis())
        prefs.edit().apply { if (disliked) putString(key, score.toString()) else remove(key) }.apply()
    }

    private fun tunedWeights(): Map<Signal, Double> {
        val counts = mutableMapOf<String, Int>()
        val latest = prefs.all.filterKeys { it.startsWith("rating_") }.values.mapNotNull {
            runCatching { org.json.JSONObject(it as String) }.getOrNull()
        }.sortedByDescending { it.optLong("at") }.take(200)
        for (item in latest) {
            val f = item.optJSONArray("features") ?: continue
            for (i in 0 until f.length()) counts.merge(f.optString(i), 1) { a, b -> a + b }
        }
        return Signal.values().associateWith { it.weight * (1.0 - (counts[it.name] ?: 0) * 0.035).coerceAtLeast(0.55) }
    }

    private suspend fun process(ctx: Context, localUri: Uri?, link: String, s: Settings, output: File = File(ctx.filesDir, "clips")) {
        val times = Timings()
        val weights = tunedWeights()
        // 0. источник: ссылка Twitch (приоритет) или файл
        val vod: TwitchVod.Resolved? = if (link.isNotEmpty()) {
            status("Подключаюсь к Twitch…", 0.01f)
            times.span("Скачивание") { withContext(Dispatchers.IO) { TwitchVod.resolve(link) } }
        } else null
        val dur = vod?.durationSec ?: withContext(Dispatchers.IO) { mediaDuration(ctx, localUri!!) }
        require(dur > 10) { "Не удалось прочитать видео (или оно короче 10 секунд)" }
        val key = if (vod != null) "vod_${vod.id}" else "file_${localUri.toString().hashCode()}"

        val used = ArrayList<Double>()
        if (s.avoidRepeats) used += loadUsed(key)
        if (used.isNotEmpty()) note("Не повторяю моменты из прошлых клипов по этому стриму: ${used.size}.")

        val eff = s.signals.toMutableSet()
        val layers = MomentFinder.Layers(dur.toInt() + 2)
        val gap = MomentFinder.gapFor(dur, s)
        val tmp = ArrayList<File>()
        val cover = ArrayList<AudioCover>()

        stage(1, "Готовлю источники для поиска…")
        // 1. Twitch: клипы зрителей и чат (секунды)
        var baseline = emptyList<TwitchSignals.ChatPoint>()
        if (vod != null && eff.any { it.fromTwitch }) {
            status("Смотрю клипы зрителей и чат…", 0.04f)
            val r = times.span("Анализ чата") { withContext(Dispatchers.IO) { TwitchSignals.load(vod.id, dur) { !isActive } } }
            baseline = r.chat
            currentCoroutineContext().ensureActive()
            MomentFinder.addTwitch(layers, r)
            note("Twitch: клипов зрителей ${r.clips.size}, замеров чата ${r.chat.size}.")
        }
        val pre = if (vod != null) times.span("Поиск моментов") { MomentFinder.rank(layers, s, dur, eff, used, max(18, s.clips * 3), weights) } else emptyList()
        var deep = s.deepSearch
        if (vod != null && pre.size < 3) {
            // Twitch почти ничего не отдал: слушаем весь звук (дольше), включая громкость, крики и смех
            note("Клипов зрителей и чата мало, поэтому слушаю звук всей записи (это дольше).")
            eff += setOf(Signal.LOUD, Signal.SCREAM, Signal.LAUGH)
            deep = true
        }
        val needFeatures = Signal.MOTION in eff || Signal.SCREAM in eff || Signal.LOUD in eff || (Signal.LAUGH in eff && (vod == null || deep))
        val needSpeech = Signal.EXCLAIM in eff

        stage(2, "Готовлю звук для анализа…")
        // 2. звук: весь (файл на телефоне или глубокий поиск) или только вокруг находок Twitch
        try {
            if (vod == null) {
                if (needFeatures) {
                    status("Слушаю звук…", 0.1f)
                    val f = withContext(Dispatchers.Default) {
                        times.span("Обработка аудио") { AudioFeatures.analyze(ctx, localUri!!, { !isActive }, { p ->
                            _state.update { it.copy(progress = 0.1f + p * 0.3f, status = "Слушаю звук… ${(p * 100).toInt()}%") }
                        }, dur) }
                    }
                    MomentFinder.addAudio(layers, f, 0.0)
                }
                cover += AudioCover(localUri!!, 0.0, 0.0, dur)
            } else if (deep && (needFeatures || needSpeech)) {
                status("Скачиваю звук записи…", 0.06f)
                val audio = withContext(Dispatchers.IO) {
                    times.span("Скачивание") { TwitchVod.downloadAudio(ctx, vod, { !isActive }) { p ->
                        _state.update { it.copy(progress = 0.06f + p * 0.14f, status = "Скачиваю звук записи… ${(p * 100).toInt()}%") }
                    } }
                }
                currentCoroutineContext().ensureActive()
                tmp += audio
                val u = TwitchVod.uriOf(audio)
                if (needFeatures) {
                    val f = withContext(Dispatchers.Default) {
                        times.span("Обработка аудио") { AudioFeatures.analyze(ctx, u, { !isActive }, { p ->
                            _state.update { it.copy(progress = 0.2f + p * 0.2f, status = "Слушаю звук… ${(p * 100).toInt()}%") }
                        }, dur) }
                    }
                    MomentFinder.addAudio(layers, f, 0.0)
                }
                cover += AudioCover(u, 0.0, 0.0, dur)
            } else if (needFeatures || needSpeech) {
                val wins = ArrayList<Pair<Double, Double>>()
                for (m in pre.sortedBy { it.peakSec }) {
                    val a = max(0.0, m.peakSec - 50); val b = min(dur, m.peakSec + 50)
                    if (wins.isNotEmpty() && a <= wins.last().second + 10) wins[wins.size - 1] = wins.last().first to max(wins.last().second, b)
                    else wins += a to b
                }
                for ((i, w) in wins.withIndex()) {
                    status("Слушаю звук возле находок ${i + 1}/${wins.size}…", 0.08f + 0.3f * i / wins.size)
                    val piece = withContext(Dispatchers.IO) {
                        times.span("Скачивание") { TwitchVod.downloadAudioRange(ctx, vod, w.first, w.second, "a${UUID.randomUUID()}") { !isActive } }
                    }
                    tmp += piece.file
                    val u = TwitchVod.uriOf(piece.file)
                    if (needFeatures) {
                        val f = withContext(Dispatchers.Default) { times.span("Обработка аудио") { AudioFeatures.analyze(ctx, u, { !isActive }) } }
                        MomentFinder.addAudio(layers, f, piece.baseSec)
                    }
                    cover += AudioCover(u, piece.baseSec, w.first, w.second)
                }
            }
            currentCoroutineContext().ensureActive()

            stage(3, "Ищу интересные моменты…")
            // 3. рейтинг моментов по всем выбранным признакам
            suspend fun rank() = times.span("Поиск моментов") { MomentFinder.rank(layers, s, dur, eff, used, max(60, s.clips * 6), weights) }
            if (Signal.MOTION in eff && localUri != null && vod == null) {
                status("Проверяю движение в кадре…", 0.40f)
                val step = max(4, (dur / 900).toInt())
                val samples = times.span("Поиск моментов") { withContext(Dispatchers.IO) {
                    Motion.sample(ctx, localUri, (step / 2 until dur.toInt() step step).map { it.toDouble() }) { !isActive }
                } }
                MomentFinder.addMotion(layers, samples)
            }
            var ranked = rank()
            if (vod != null && eff.any { it == Signal.CHAT || it == Signal.LAUGH }) {
                status("Уточняю реакцию чата…", 0.41f)
                val pts = times.span("Анализ чата") { withContext(Dispatchers.IO) {
                    TwitchSignals.refine(vod.id, ranked.take(30).map { it.peakSec }, dur) { !isActive }
                } }
                MomentFinder.addRefinedChat(layers, pts, baseline)
                note("Уточняющий проход чата: ${pts.size} замеров.")
                ranked = rank()
            }
            if (vod != null && Signal.MOTION in eff) {
                val scan = (ranked.take(18).map { it.peakSec } + (1..12).map { dur * it / 13 }).distinctBy { (it / 8).toInt() }
                status("Проверяю движение в записи Twitch…", 0.42f)
                for (p in scan) {
                    currentCoroutineContext().ensureActive()
                    val chunk = times.span("Скачивание") { withContext(Dispatchers.IO) {
                        try { TwitchVod.downloadVideoRange(ctx, vod, max(0.0, p - 3), min(dur, p + 3), "motion${UUID.randomUUID()}") { !isActive } }
                        catch (e: java.io.IOException) { null }
                    } } ?: continue
                    try {
                        val samples = times.span("Поиск моментов") { withContext(Dispatchers.IO) {
                            Motion.sample(ctx, TwitchVod.uriOf(chunk.file), listOf(-2, 0, 2).map { p - chunk.baseSec + it }) { !isActive }
                        } }
                        MomentFinder.addMotion(layers, samples, chunk.baseSec)
                    } finally { chunk.file.delete() }
                }
                ranked = rank()
            }
            require(ranked.isNotEmpty()) { "Не нашёл интересных моментов. Включи больше признаков во вкладке «Поиск»." }

            stage(4, "Анализирую речь и уточняю подборку…")
            // 4. восклицания: слушаем речь вокруг лучших кандидатов
            val vosk = VoskManager(ctx)
            val model = times.span("Распознавание речи") { openModel(ctx, vosk, s, true) }
            try {
                if (model != null && cover.isNotEmpty()) {
                    val top = min(ranked.size, max(s.clips * 2, 12))
                    val boosted = ArrayList<Moment>()
                    for (i in 0 until top) {
                        val m = ranked[i]
                        val c = cover.firstOrNull { m.peakSec - 10 >= it.fromSec - 1 && m.peakSec + 10 <= it.toSec + 1 }
                        if (c == null) { boosted += m; continue }
                        status("Слушаю речь ${i + 1}/$top…", 0.4f + 0.2f * i / top)
                        val ft = m.peakSec - c.baseSec
                        val words = withContext(Dispatchers.Default) {
                            times.span("Распознавание речи") { vosk.transcribe(model, c.uri, max(0.0, ft - 10), ft + 10, {}) { !isActive } }
                        }
                        val (ex, _) = VoskManager.exclaimScore(words)
                        var mm = if (needSpeech) MomentFinder.withExclaim(m, ex, weights.getValue(Signal.EXCLAIM)) else m
                        val speechText = words.joinToString(" ") { it.text.lowercase() }
                        val waiting = listOf("главное меню", "выбор режима", "в лобби", "ждём игроков", "поиск матча", "main menu", "in the lobby", "waiting for players", "matchmaking", "afk", "афк")
                        if (waiting.any { it in speechText }) mm = mm.copy(score = mm.score * 0.55)
                        val tick = m.peakSec.toInt().coerceIn(0, layers.n - 1)
                        if (words.isEmpty() && layers.motionKnown[tick] && layers.motion[tick] < 0.12 && layers.quiet[tick] > 0.35)
                            mm = mm.copy(score = mm.score * 0.68)
                        if (s.skipCasino && VoskManager.isCasino(words)) mm = mm.copy(score = mm.score - 3.0)
                        boosted += mm
                    }
                    ranked = (boosted + ranked.drop(top)).filter { it.score > 0.0 }.sortedByDescending { it.score }
                }
                tmp.forEach { it.delete() }
                tmp.clear()

                val sess = Session(key, localUri, vod, dur, ranked, used)
                session = sess
                val picked = pickNew(sess, s.clips, gap)
                require(picked.isNotEmpty()) { "Не нашёл интересных моментов" }
                if (picked.size < s.clips) note("Интересных моментов нашлось меньше, чем просили: ${picked.size} из ${s.clips}. Слабые не добавляю.")

                stage(5, "Готовлю клипы…")
                output.apply { deleteRecursively(); mkdirs() }
                val items = renderMoments(ctx, sess, picked, model, s, output, times) { text, p -> status(text, p) }
                check(items.isNotEmpty()) { "Не удалось создать ни одного клипа" }
                sess.used += items.map { it.peakSec }
                if (output == File(ctx.filesDir, "clips")) saveUsed(key, sess.used)
                note("Время этапов (сумма задач, включая параллельные): " + times.text())
                _state.update {
                    it.copy(phase = Phase.DONE, completedStages = TOTAL_STAGES, progress = 1f, status = "Готово: ${items.size} клипов", clips = items, tab = 1)
                }
            } finally {
                model?.close()
            }
        } finally {
            tmp.forEach { it.delete() }
        }
    }

    /** Лучшие моменты, которых ещё не было (ни в клипах, ни среди отклонённых). */
    private fun pickNew(sess: Session, count: Int, gap: Double): List<Moment> {
        val out = ArrayList<Moment>()
        val kindCount = mutableMapOf<String, Int>()
        val kindCap = if (count < 3) count else (count + 1) / 2
        for (m in sess.pool.sortedByDescending { it.score }) {
            if (out.size >= count) break
            if (m.score <= 0.0) continue
            if (sess.used.any { abs(it - m.peakSec) < gap }) continue
            if (out.any { abs(it.peakSec - m.peakSec) < gap }) continue
            val kind = m.tags.firstOrNull()?.substringBefore(" (") ?: "другое"
            if ((kindCount[kind] ?: 0) >= kindCap) continue
            out += m
            kindCount.merge(kind, 1) { a, b -> a + b }
        }
        return out.sortedBy { it.peakSec }
    }

    /** Скачивает куски, делает субтитры, ищет вебку и монтирует клипы. */
    private suspend fun renderMoments(
        ctx: Context, sess: Session, ms: List<Moment>, model: Model?, s: Settings,
        output: File = File(ctx.filesDir, "clips"), times: Timings = Timings(), report: (String, Float) -> Unit
    ): List<ClipItem> {
        val vosk = VoskManager(ctx)
        val dir = output.apply { mkdirs() }
        val tag = System.nanoTime()
        val vod = sess.vod
        val sourceFiles = java.util.concurrent.ConcurrentLinkedQueue<File>()
        val partialOutputs = ArrayList<File>()
        var complete = false
        try {
        class Job1(val m: Moment, val src: Uri, val from: Double, val to: Double, val temp: File?)

        // 1. исходники и субтитры
        val sem = Semaphore(if (s.language == "ru" && s.accurateRussian) 1 else 3)
        val finished = AtomicInteger(0)
        report("Готовлю моменты 0/${ms.size}…", 0.45f)
        val jobs: List<Job1> = coroutineScope {
            ms.mapIndexed { i, m ->
                async(Dispatchers.IO) {
                    sem.withPermit {
                        val st = m.startSec; val en = m.endSec
                        var words: List<Word> = emptyList()
                        val job: Job1
                        if (vod != null) {
                            val piece = times.span("Скачивание") { TwitchVod.downloadVideoRange(ctx, vod, st, en, "c${tag}_$i") { !isActive } }
                            sourceFiles.add(piece.file)
                            val u = TwitchVod.uriOf(piece.file)
                            if (model != null) {
                                words = withContext(Dispatchers.Default) {
                                    times.span("Распознавание речи") { vosk.transcribe(model, u, piece.offsetSec, piece.offsetSec + (en - st), {}) { !isActive } }
                                }
                            }
                            job = Job1(m.copy(words = words), u, piece.offsetSec, piece.offsetSec + (en - st), piece.file)
                        } else {
                            val u = sess.localUri!!
                            if (model != null) {
                                words = withContext(Dispatchers.Default) { times.span("Распознавание речи") { vosk.transcribe(model, u, st, en, {}) { !isActive } } }
                            }
                            job = Job1(m.copy(words = words), u, st, en, null)
                        }
                        synchronized(finished) {
                            val n = finished.incrementAndGet()
                            report("Готовлю моменты $n/${ms.size}…", 0.45f + 0.3f * n / ms.size)
                        }
                        job
                    }
                }
            }.awaitAll()
        }

        // 2. вебка стримера (ищем один раз на стрим)
        if (sess.layout == null) {
            var layout = s.layout
            var cam = CamRect()
            if (layout == Layout.FACECAM) {
                report("Ищу вебку стримера…", 0.78f)
                val frames = ArrayList<Pair<Uri, Double>>()
                if (vod != null) jobs.take(8).forEach { j ->
                    listOf(0.3, 0.7).forEach { frames += j.src to (j.from + (j.to - j.from) * it) }
                } else listOf(0.1, 0.2, 0.3, 0.4, 0.5, 0.6, 0.7, 0.8, 0.9).forEach { frames += sess.localUri!! to sess.dur * it }
                val found = withContext(Dispatchers.IO) { FaceCamLocator.locate(ctx, frames) }
                if (found != null) {
                    cam = found.rect
                    note("Вебка стримера найдена: лицо на ${found.seen} из ${found.total} кадров.")
                } else {
                    // неуверенная рамка даёт кривой кадр, поэтому лучше без вебки
                    layout = Layout.GAME
                    note("Вебку стримера уверенно найти не получилось, клипы собраны без неё: игра на весь экран.")
                }
            }
            sess.cam = cam; sess.layout = layout
        }
        val layout = sess.layout ?: Layout.GAME
        val cam = sess.cam ?: CamRect()

        // клипы, где стример показывает только вебку на весь экран (одно крупное лицо)
        report("Проверяю, где вебка на весь экран…", 0.81f)
        val fullCam = withContext(Dispatchers.IO) {
            FaceCamLocator.fullscreenScenes(ctx, jobs.map { Triple(it.src, it.from, it.to) })
        }
        val fullCount = fullCam.count { it != null }
        if (fullCount > 0) note("В $fullCount клипах стример показывает только вебку на весь экран: они собраны одним кадром вокруг лица.")

        // 3. монтаж
        val banner = if (s.bannerEnabled && s.bannerPath.isNotEmpty() && File(s.bannerPath).exists())
            BannerConfig(File(s.bannerPath), s.bannerIsVideo, s.bannerImageSeconds, true) else null
        if (s.bannerEnabled && banner == null) note("Баннер не выбран или файл пропал, клипы будут без баннера.")
        var bannerOk = 0
        val out = ArrayList<ClipItem>()
        for ((i, j) in jobs.withIndex()) {
            report("Монтирую клип ${i + 1}/${jobs.size}…", 0.82f + 0.17f * i / jobs.size)
            val id = nextId++
            val f = File(dir, "klip_%s_%d.mp4".format(stamp(j.m.peakSec), id))
            partialOutputs.add(f)
            val captions = captionDecision(j.m.words, s.subtitleMode, s.subtitleQuality)
            val withBanner = times.span("Рендеринг") { ClipRenderer.render(
                ctx, j.src, j.from, j.to, layout, cam,
                com.klipper.app.speech.correctWords(captions.words, s.dictionary), s.subtitleSize, f, banner, fullCam[i]
            ) }
            if (withBanner) bannerOk++
            j.temp?.delete()
            recipes[id] = ClipRecipe(j.m.startSec, j.m.endSec, layout, cam, fullCam[i], s, banner,
                SubtitleStyle(size = s.subtitleSize), captions.words.isNotEmpty())
            val (title, hashtags) = ClipMetadata.make(j.m.words, j.m.reason)
            out += ClipItem(id, f, j.m.startSec, j.m.endSec, j.m.peakSec, j.m.score, j.m.reason, j.m.tags,
                title = title, hashtags = hashtags,
                subtitleNote = if (s.subtitles && model == null) "Модель распознавания недоступна" else captions.note,
                speechExcerpt = j.m.words.filter { it.startSec >= (j.m.peakSec - j.m.startSec - 3).coerceAtLeast(0.0) && it.startSec < (j.m.peakSec - j.m.startSec + 5) }.take(14).joinToString(" ") { it.text },
                viewerTitle = j.m.viewerTitle, chatQuotes = j.m.chatQuotes)
        }
        if (banner != null) {
            note(if (bannerOk == jobs.size) "Баннер вставлен во все клипы ($bannerOk)."
                 else "Баннер вставился в $bannerOk из ${jobs.size} клипов: на остальных телефон не смог его собрать.")
        }
        complete = true
        return out
        } finally {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                sourceFiles.forEach { it.delete() }
                if (!complete) partialOutputs.forEach { it.delete() }
            }
        }
    }

    // ---------- выбор и замена клипов ----------
    fun toggleSelect(id: Long) {
        val clip = _state.value.clips.firstOrNull { it.id == id } ?: return
        rate(clip, !clip.selected)
        _state.update { st -> st.copy(clips = st.clips.map { if (it.id == id) it.copy(selected = !it.selected) else it }) }
    }

    fun selectAll(on: Boolean) {
        _state.update { st -> st.copy(clips = st.clips.map { it.copy(selected = on) }) }
    }

    /** Заменяет отмеченные клипы другими моментами из того же стрима. Повторов не будет. */
    fun replaceSelected() {
        val st = _state.value
        val chosen = st.clips.filter { it.selected }
        if (chosen.isEmpty() || st.phase == Phase.RUNNING || st.replacing.isNotEmpty() || st.editor != null) return
        val sess = session
        if (sess == null) {
            _state.update { it.copy(error = "Замена недоступна: приложение перезапускалось. Запусти поиск заново на вкладке «Старт».") }
            return
        }
        val ctx = getApplication<Application>()
        val s = st.settings
        _state.update { it.copy(replacing = chosen.map { c -> c.id }.toSet(), replaceStatus = "Ищу другие моменты…", error = null) }
        runCatching { ProcessingService.start(ctx) }
        job = viewModelScope.launch {
            try {
                // отмеченные тоже считаем использованными: они больше не вернутся
                val gap = MomentFinder.gapFor(sess.dur, s)
                val picks = pickNew(sess, chosen.size, gap)
                if (picks.isEmpty()) {
                    _state.update { it.copy(replacing = emptySet(), clips = it.clips.map { c -> c.copy(selected = false) }) }
                    toast("Больше интересных моментов в этом стриме не нашлось. Попробуй включить «Глубокий поиск» во вкладке «Поиск».")
                    return@launch
                }
                val vosk = VoskManager(ctx)
                val model = openModel(ctx, vosk, s, true)
                val items = try {
                    renderMoments(ctx, sess, picks, model, s) { text, p ->
                        _state.update { it.copy(replaceStatus = text, progress = p) }
                    }
                } finally { model?.close() }
                sess.used += items.map { it.peakSec }
                saveUsed(sess.key, sess.used)
                _state.update { cur ->
                    val replaced = chosen.take(items.size).map { it.id }
                    val byOld = replaced.zip(items).toMap()
                    val newList = cur.clips.map { c -> byOld[c.id] ?: c.copy(selected = false) }
                    chosen.take(items.size).forEach { recipes.remove(it.id); it.file.delete() }
                    cur.copy(clips = newList, replacing = emptySet(), replaceStatus = "")
                }
                if (items.size < chosen.size) {
                    toast("Нашлось замен: ${items.size} из ${chosen.size}. Других интересных моментов нет.")
                } else toast("Заменено клипов: ${items.size}")
            } catch (e: CancellationException) {
                _state.update { it.copy(replacing = emptySet(), replaceStatus = "") }
            } catch (e: Throwable) {
                _state.update { it.copy(replacing = emptySet(), replaceStatus = "", error = "Замена не удалась: ${e.message ?: e.javaClass.simpleName}") }
            } finally {
                ProcessingService.stop(ctx)
            }
        }
    }

    // ---------- сохранение ----------
    fun saveClip(id: Long) {
        val ctx = getApplication<Application>()
        val c = _state.value.clips.firstOrNull { it.id == id } ?: return
        viewModelScope.launch {
            val uri = withContext(Dispatchers.IO) { Exporter.saveClip(ctx, c.file) }
            _state.update { st -> st.copy(clips = st.clips.map { if (it.id == id) it.copy(savedUri = uri) else it }) }
            toast(if (uri != null) "Сохранено в Видео/Клиппер" else "Не удалось сохранить")
        }
    }

    fun saveAll() {
        val ctx = getApplication<Application>()
        val todo = _state.value.clips.filter { it.savedUri == null }
        if (todo.isEmpty()) { toast("Все клипы уже в галерее"); return }
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) { todo.associate { it.id to Exporter.saveClip(ctx, it.file) } }
            _state.update { st -> st.copy(clips = st.clips.map { c -> saved[c.id]?.let { c.copy(savedUri = it) } ?: c }) }
            toast("Сохранено клипов: ${saved.values.count { it != null }}. Они в Видео/Клиппер")
        }
    }

    fun makeZip() {
        val ctx = getApplication<Application>()
        val clips = _state.value.clips
        if (clips.isEmpty()) return
        viewModelScope.launch {
            val z = withContext(Dispatchers.IO) {
                val listing = clips.joinToString("\n") {
                    "${it.file.name}: ${it.title} ${it.hashtags.joinToString(" ") { tag -> "#$tag" }} | ${stamp(it.startSec)}–${stamp(it.endSec)}, оценка ${"%.1f".format(it.score)}, ${it.reason}"
                }
                Exporter.saveZip(ctx, clips.map { it.file }, listing)
            }
            _state.update { it.copy(zipUri = z) }
            toast(if (z != null) "ZIP лежит в Загрузки/Клиппер" else "Не удалось собрать ZIP")
        }
    }

    private fun stamp(sec: Double): String {
        val t = sec.toInt()
        return "%d-%02d-%02d".format(t / 3600, t % 3600 / 60, t % 60)
    }
}
