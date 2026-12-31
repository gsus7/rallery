package com.winegrower.rallery.ui

import android.app.Application
import android.content.Context
import android.database.ContentObserver
import android.graphics.Bitmap
import android.net.Uri
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import coil.imageLoader
import com.winegrower.rallery.audio.MusicPlayer
import com.winegrower.rallery.backup.Backups
import com.winegrower.rallery.core.FolderItem
import com.winegrower.rallery.core.GroupBy
import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.core.MediaRepository
import com.winegrower.rallery.core.PersonItem
import com.winegrower.rallery.core.Playlist
import com.winegrower.rallery.core.SimilarGroup
import com.winegrower.rallery.core.StoryItem
import com.winegrower.rallery.core.canReadPlace
import com.winegrower.rallery.core.hasAllFilesAccess
import com.winegrower.rallery.core.optStringOrEmpty
import com.winegrower.rallery.core.previewBytes
import com.winegrower.rallery.editor.BackdropFill
import com.winegrower.rallery.editor.CaptureInfo
import com.winegrower.rallery.editor.CollageSession
import com.winegrower.rallery.editor.CutOutSession
import com.winegrower.rallery.editor.EditorSession
import com.winegrower.rallery.editor.MediaEditor
import com.winegrower.rallery.editor.StickerStore
import com.winegrower.rallery.editor.StoryFilm
import com.winegrower.rallery.faces.FaceIndexer
import com.winegrower.rallery.notice.StoryNotices
import com.winegrower.rallery.safe.Safe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.time.LocalTime
import kotlinx.coroutines.withContext

/** One opened overlay; [id] keys its saved UI state such as scroll position. */
data class StackEntry(val id: Long, val screen: Screen)

sealed interface Screen {
    data object Photos : Screen
    data object Videos : Screen
    data object Documents : Screen
    data object Audio : Screen
    data object Trash : Screen
    data object People : Screen
    data object Hidden : Screen
    data object Favorites : Screen
    data object Safe : Screen
    data class SafeViewer(val index: Int) : Screen
    data class DocumentFolder(val path: String, val name: String) : Screen
    /** The music of one artist, album or folder. */
    data class Tracks(val by: GroupBy, val key: String, val title: String) : Screen
    data class Viewer(val ids: List<String>, val index: Int) : Screen
    data class Story(val story: StoryItem) : Screen
    /** With [find], opens where it stands in the text. */
    data class Document(val item: MediaItem, val find: String? = null) : Screen
    data class PlaylistTracks(val id: String) : Screen
    /** Choosing music for a playlist. */
    data class PlaylistAdd(val id: String) : Screen
    data class Editor(val item: MediaItem) : Screen
    data class CutOut(val item: MediaItem) : Screen
    data object Similar : Screen
    data object Undated : Screen
    data object Backup : Screen
    data class Collage(val items: List<MediaItem>) : Screen
    data class Person(val person: PersonItem) : Screen
    data object Equalizer : Screen
    data object Player : Screen
    /** With an [item], opens at the place where it was taken. */
    data class Map(val item: MediaItem? = null) : Screen
    /** Photos chosen on the map. */
    data class Place(val title: String, val ids: List<String>) : Screen
}

/** A password is needed for the safe, or a new safe; [then] goes on with the key. */
data class SafeRequest(val kind: Kind, val then: (ByteArray) -> Unit) {
    enum class Kind { Create, Open, Change }
}

/** Files on their way into the safe or out of it; [part] goes from 0 to 1. */
data class SafeMove(val inside: Boolean, val number: Int, val count: Int, val part: Float)

/** Where saving or loading a copy is. */
sealed interface BackupStep {
    data class Working(val text: String) : BackupStep
    data class Password(val wrong: Boolean) : BackupStep
    data class Done(val title: String, val text: String) : BackupStep
}

/** A story being saved as a video; [file] is there when it is done. */
data class Film(val progress: Float, val file: File? = null)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val repo = MediaRepository(app)
    private val indexer = FaceIndexer(app, repo)
    val hiddenLock = HiddenLock(app)
    val safe = Safe(app)
    private val backups = Backups(app, repo)
    private val notices = StoryNotices(app)
    /** Notifications about stories. */
    var noticesOn by mutableStateOf(notices.enabled)
        private set
    var noticeTime by mutableStateOf(notices.time)
        private set
    var noticesOffered by mutableStateOf(notices.offered)
        private set
    var noticesAllowed by mutableStateOf(notices.allowed)
        private set
    /** Done when the library can be asked. */
    private val ready = CompletableDeferred<Unit>()
    /** Null when nothing is going on. */
    var backupStep by mutableStateOf<BackupStep?>(null)
        private set
    /** It is time to remind of a new copy. */
    var backupDue by mutableStateOf(false)
        private set
    var backupReminds by mutableStateOf(backups.reminds)
        private set
    /** For the copy whose place is just being chosen. */
    var backupPassword: String? = null
    var lastBackup by mutableStateOf(backups.last)
        private set

    var tab by mutableStateOf<Screen>(Screen.Photos)
        private set
    var stack by mutableStateOf<List<StackEntry>>(emptyList())
        private set
    val overlay: Screen? get() = stack.lastOrNull()?.screen
    /** Hidden files are open, or something that was opened from them. */
    val insideHidden: Boolean get() = stack.any { it.screen == Screen.Hidden }
    val insideSafe: Boolean get() = stack.any { it.screen == Screen.Safe }
    /** Null until it is known whether there is a safe. */
    var safeExists by mutableStateOf<Boolean?>(null)
        private set
    var safeOpen by mutableStateOf(false)
        private set
    var safeItems by mutableStateOf<List<MediaItem>>(emptyList())
        private set
    /** Files in the safe that could not be read. */
    var safeDamaged by mutableIntStateOf(0)
        private set
    var safeRequest by mutableStateOf<SafeRequest?>(null)
        private set
    var safeMove by mutableStateOf<SafeMove?>(null)
        private set
    private var safeJob: Job? = null
    // Starts from the clock so ids never match state saved by a previous process.
    private var nextEntryId = System.currentTimeMillis()
    var dataVersion by mutableIntStateOf(0)
        private set
    var scanning by mutableStateOf(false)
        private set
    var scanMessage by mutableStateOf("Загрузка…")
        private set
    var query by mutableStateOf("")
    var photos by mutableStateOf<List<MediaItem>>(emptyList())
        private set
    var videos by mutableStateOf<List<MediaItem>>(emptyList())
        private set
    var documents by mutableStateOf<List<MediaItem>>(emptyList())
        private set
    private val ui = app.getSharedPreferences("ui", Context.MODE_PRIVATE)
    /** Paths of the documents opened last, the latest first. */
    var recentDocuments by mutableStateOf(ui.getString("recent_documents", "").orEmpty().split('\n').filter { it.isNotEmpty() })
        private set
    var audio by mutableStateOf<List<MediaItem>>(emptyList())
        private set
    var stories by mutableStateOf<List<StoryItem>>(emptyList())
        private set
    var playlists by mutableStateOf<List<Playlist>>(emptyList())
        private set
    /** Tracks to be put into a playlist: the dialog that asks into which one is open. */
    var forPlaylist by mutableStateOf<List<String>?>(null)
    var people by mutableStateOf<List<PersonItem>>(emptyList())
        private set
    var hiddenPeople by mutableStateOf<List<PersonItem>>(emptyList())
        private set
    var audioFolders by mutableStateOf<List<FolderItem>>(emptyList())
        private set
    var trash by mutableStateOf<List<MediaItem>>(emptyList())
        private set
    var hidden by mutableStateOf<List<MediaItem>>(emptyList())
        private set
    var favorites by mutableStateOf<List<MediaItem>>(emptyList())
        private set
    /** Photos and videos whose day nobody knows. */
    var undated by mutableStateOf<List<MediaItem>>(emptyList())
        private set
    /** Null until they are looked for. */
    var similar by mutableStateOf<List<SimilarGroup>?>(null)
        private set
    /** Photos still to be looked at for [similar]. */
    var looksLeft by mutableIntStateOf(0)
        private set
    /** Photos whose text is not searchable yet. */
    var wordsLeft by mutableIntStateOf(0)
        private set
    /** Documents whose text is not searchable yet. */
    var textsLeft by mutableIntStateOf(0)
        private set
    /** The system seems to be hiding where photos were taken. */
    var placesHidden by mutableStateOf(false)
        private set
    var faceStatus by mutableStateOf("")
        private set
    private val messageQueue = Channel<String>(Channel.BUFFERED)
    val messages = messageQueue.receiveAsFlow()
    private var refreshJob: Job? = null
    private var searchJob: Job? = null
    private var watchJob: Job? = null
    private val scanMutex = Mutex()
    private var foreground = false
    private var editor: EditorSession? = null
    private var cutOut: CutOutSession? = null
    private var collage: Pair<Screen.Collage, CollageSession>? = null
    private var libraryDirty = false
    private val libraryObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = onLibraryChanged()
    }

    val music = MusicPlayer(app) { notify("Не удалось прочитать трек") }
    private var faceJob: Job? = null
    private var detailsJob: Job? = null
    private var similarJob: Job? = null
    private var wordsJob: Job? = null
    private var filmJob: Job? = null
    var film by mutableStateOf<Film?>(null)
        private set

    init {
        notices.ensure()
        val ctx = getApplication<Application>()
        ctx.contentResolver.registerContentObserver(Uri.parse("content://media/external"), true, libraryObserver)
        viewModelScope.launch {
            runCatching { repo.setup() }
                .onSuccess { result -> result.optStringOrEmpty("warning").takeIf { it.isNotBlank() }?.let(::notify) }
                .onFailure { notify("Не удалось открыть базу: ${it.message}") }
            ready.complete(Unit)
            // Show the saved library right away; the scan then brings it up to date.
            refresh().join()
            checkBackup()
            startScan()
        }
    }

    fun selectTab(screen: Screen) {
        stack = emptyList()
        hiddenLock.opened = false
        lockSafe()
        tab = screen
    }

    fun open(screen: Screen) {
        if (screen is Screen.Document) rememberDocument(screen.item.path)
        stack = stack + StackEntry(nextEntryId++, screen)
    }

    private fun rememberDocument(path: String) {
        recentDocuments = (listOf(path) + (recentDocuments - path)).take(30)
        ui.edit().putString("recent_documents", recentDocuments.joinToString("\n")).apply()
    }

    fun back(): Boolean {
        if (stack.isEmpty()) return false
        if (overlay is Screen.Editor) editor = null
        if (overlay is Screen.CutOut) cutOut = null
        if (overlay is Screen.Collage) collage = null
        stack = stack.dropLast(1)
        if (!insideHidden) hiddenLock.opened = false
        if (!insideSafe) lockSafe()
        return true
    }

    /** Back to where hidden files were opened from. */
    fun leaveHidden() {
        while (insideHidden) back()
    }

    fun lockSafe() {
        if (safeRequest?.kind != SafeRequest.Kind.Create) safeRequest = null
        if (!safeOpen) return
        Safe.openKey = null
        safeOpen = false
        safeItems = emptyList()
        // Pictures from the safe must not wait in memory for the next one who looks.
        getApplication<Application>().imageLoader.memoryCache?.clear()
    }

    /** Opens the safe with the key that the phone keeps, if the lock of the phone has let the user in here. */
    suspend fun openSafe() {
        safeExists = withContext(Dispatchers.IO) { safe.exists() }
        if (safeExists != true || safeOpen || !hiddenLock.active || !hiddenLock.opened) return
        withContext(Dispatchers.IO) { safe.openHere() }?.let { showSafe(it) }
    }

    /** Returns false if the password is wrong. */
    suspend fun openSafe(password: String): Boolean {
        val key = withContext(Dispatchers.Default) { safe.open(password) } ?: return false
        showSafe(key)
        return true
    }

    private suspend fun showSafe(key: ByteArray) {
        val (items, damaged) = withContext(Dispatchers.IO) {
            if (safeJob?.isActive != true) safe.tidy()
            safe.list(key)
        }
        // It may have been left meanwhile.
        if (!insideSafe) return
        Safe.openKey = key
        safeItems = items
        safeDamaged = damaged
        safeExists = true
        safeOpen = true
    }

    fun requestSafe(kind: SafeRequest.Kind, then: (ByteArray) -> Unit = {}) {
        safeRequest = SafeRequest(kind, then)
    }

    fun closeSafeRequest() {
        safeRequest = null
    }

    /** Answers [safeRequest]; returns what is wrong, or null. */
    suspend fun answerSafe(request: SafeRequest, password: String): String? = try {
        val key = withContext(Dispatchers.Default) {
            when (request.kind) {
                SafeRequest.Kind.Create -> safe.create(password)
                SafeRequest.Kind.Open -> safe.open(password)
                SafeRequest.Kind.Change -> checkNotNull(Safe.openKey) { "Сейф закрыт" }.also { safe.lock(it, password) }
            }
        }
        if (key == null) {
            "Пароль не подходит"
        } else {
            if (safeRequest === request) safeRequest = null
            safeExists = true
            if (request.kind == SafeRequest.Kind.Change) notify("Пароль изменён")
            request.then(key)
            null
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("AppViewModel", "The safe did not answer", e)
        e.message ?: "Не получилось"
    }

    fun createSafe() = requestSafe(SafeRequest.Kind.Create) { key -> viewModelScope.launch { showSafe(key) } }

    /** Encrypts the files and takes them out of the gallery; asks for a password first if it has to. */
    fun toSafe(items: List<MediaItem>) {
        viewModelScope.launch {
            val exists = withContext(Dispatchers.IO) { safe.exists() }
            val key = if (exists) withContext(Dispatchers.IO) { safe.openHere() } else null
            if (key != null) moveToSafe(key, items)
            else requestSafe(if (exists) SafeRequest.Kind.Open else SafeRequest.Kind.Create) { moveToSafe(it, items) }
        }
    }

    private fun moveToSafe(key: ByteArray, items: List<MediaItem>) = moveSafe(true, items) { item, onPart ->
        val preview = previewBytes(getApplication(), item)
        withContext(Dispatchers.IO) { safe.put(key, item, preview, onPart) }
    }

    fun fromSafe(items: List<MediaItem>) {
        val key = Safe.openKey ?: return
        moveSafe(false, items) { item, onPart ->
            withContext(Dispatchers.IO) {
                val file = safe.take(key, item, onPart)
                // The file is back for good, whatever happens to its caption.
                withContext(NonCancellable) { runCatching { repo.adopt(item, file) }.onFailure { Log.w("AppViewModel", "Adopting failed", it) } }
            }
        }
    }

    private fun moveSafe(inside: Boolean, items: List<MediaItem>, move: suspend (MediaItem, onPart: (Float) -> Unit) -> Unit) {
        if (safeJob?.isActive == true) {
            notify("Подождите: сейф ещё занят")
            return
        }
        safeJob = viewModelScope.launch {
            val job = checkNotNull(coroutineContext[Job])
            withContext(Dispatchers.IO) { safe.tidy() }
            val moved = mutableListOf<MediaItem>()
            var trouble: String? = null
            try {
                // A scan under way would bring back what has just left.
                scanMutex.withLock {
                    try {
                        for ((i, item) in items.withIndex()) {
                            safeMove = SafeMove(inside, i + 1, items.size, 0f)
                            move(item) { part ->
                                job.ensureActive()
                                safeMove = SafeMove(inside, i + 1, items.size, part)
                            }
                            moved += item
                        }
                    } finally {
                        if (inside && moved.isNotEmpty()) withContext(NonCancellable) { repo.forget(moved) }
                    }
                }
            } catch (e: CancellationException) {
                trouble = "Остановлено"
            } catch (e: Exception) {
                Log.w("AppViewModel", "Moving failed", e)
                trouble = e.message ?: "Ошибка"
            } finally {
                safeMove = null
            }
            withContext(NonCancellable) {
                notify(listOfNotNull(trouble, if (moved.isEmpty() && trouble != null) null else (if (inside) "В сейфе: " else "Возвращено: ") + moved.size).joinToString(". "))
                if (safeOpen) Safe.openKey?.let { showSafe(it) }
                if (!inside) libraryDirty = true
                refresh().join()
                if (!inside && foreground) scheduleScan()
            }
        }
    }

    fun stopSafeMove() {
        safeJob?.cancel()
    }

    fun deleteFromSafe(items: List<MediaItem>) {
        viewModelScope.launch {
            val failed = withContext(Dispatchers.IO) { items.count { runCatching { safe.delete(it) }.isFailure } }
            notify(if (failed == 0) "Удалено" else "Не удалось удалить: $failed")
            Safe.openKey?.let { showSafe(it) }
        }
    }

    private fun backupWork(text: String, work: suspend () -> BackupStep?) {
        if (backupStep is BackupStep.Working) return
        backupStep = BackupStep.Working(text)
        viewModelScope.launch {
            backupStep = try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("AppViewModel", "The copy failed", e)
                withContext(Dispatchers.IO) { backups.tidy() }
                BackupStep.Done("Не получилось", e.message ?: "Неизвестная ошибка")
            }
        }
    }

    fun saveBackup(target: Uri, locked: Boolean) {
        val password = backupPassword
        backupPassword = null
        backupWork("Сохраняю копию") {
            if (locked && password == null) {
                // The app was closed while the place was being chosen.
                withContext(Dispatchers.IO) { backups.discard(target) }
                error("Пароль не сохранился, начните ещё раз")
            }
            backups.save(target, password)
            lastBackup = backups.last
            checkBackup()
            BackupStep.Done("Копия сохранена", if (locked) "Она зашифрована: без пароля её не открыть." else "Она не зашифрована, храните её у себя.")
        }
    }

    fun fetchBackup(source: Uri) = backupWork("Открываю копию") { if (backups.fetch(source)) BackupStep.Password(wrong = false) else loadBackup() }

    fun unlockBackup(password: String) = backupWork("Открываю копию") { if (backups.unlock(password)) loadBackup() else BackupStep.Password(wrong = true) }

    private suspend fun loadBackup(): BackupStep {
        val loaded = scanMutex.withLock {
            // Only files that are known already can get back what belongs to them.
            repo.rescan()
            backups.load()
        }
        music.equalizer?.reload()
        checkBackup()
        refresh().join()
        startBackgroundWork()
        val text = buildList {
            add("Найдено файлов: ${loaded.found}.")
            if (loaded.lost > 0) add("Не найдено: ${loaded.lost}. Если вы ещё не перенесли их на этот телефон, перенесите и загрузите копию ещё раз.")
            if (loaded.stickers > 0) add("Новых стикеров: ${loaded.stickers}.")
        }
        return BackupStep.Done("Копия загружена", text.joinToString("\n\n"))
    }

    private suspend fun checkBackup() {
        // Before the core is ready there is nothing to remind of.
        backupDue = try {
            backups.isDue()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    fun snoozeBackup() {
        backups.snooze()
        backupDue = false
    }

    fun remindOfBackup(value: Boolean) {
        backups.reminds = value
        backupReminds = value
        viewModelScope.launch { checkBackup() }
    }

    fun closeBackup() {
        if (backupStep is BackupStep.Password) viewModelScope.launch(Dispatchers.IO) { backups.tidy() }
        backupStep = null
    }

    fun editorFor(item: MediaItem): EditorSession =
        editor?.takeIf { it.item.path == item.path } ?: EditorSession(item).also { editor = it }

    fun cutOutFor(item: MediaItem): CutOutSession =
        cutOut?.takeIf { it.item.path == item.path } ?: CutOutSession(item).also { cutOut = it }

    /** [fill] may have to read an image first; null brings the own background back. */
    fun setBackdrop(session: EditorSession, fill: suspend () -> BackdropFill?) {
        viewModelScope.launch {
            try {
                if (!session.setBackdrop(getApplication(), fill())) notify("Обведите то, что должно остаться")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("AppViewModel", "Changing the background failed", e)
                notify(e.message ?: "Не удалось изменить фон")
            }
        }
    }

    fun eraseMarked(session: EditorSession) {
        viewModelScope.launch {
            try {
                session.eraseMarked()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("AppViewModel", "Erasing failed", e)
                notify(e.message ?: "Не удалось убрать")
            } catch (e: OutOfMemoryError) {
                notify("Не хватает памяти для этого фото")
            }
        }
    }

    fun setNotices(on: Boolean, time: LocalTime = noticeTime) {
        notices.set(on, time)
        checkNotices()
    }

    fun checkNotices() {
        noticesOn = notices.enabled
        noticeTime = notices.time
        noticesOffered = notices.offered
        noticesAllowed = notices.allowed
    }

    /** From a notification, perhaps of yesterday. */
    fun openNotifiedStory(id: String) {
        viewModelScope.launch {
            ready.await()
            val story = notices.story(id) ?: return@launch
            val items = runCatching { repo.storyItems(story.itemIds) }.getOrDefault(emptyList())
            val left = items.filter { !it.trashed && !it.hidden && File(it.path).exists() }
            if (left.isEmpty()) {
                notify("Этих фото больше нет")
                return@launch
            }
            leaveHidden()
            if ((overlay as? Screen.Story)?.story?.id == id) return@launch
            open(Screen.Story(story.copy(itemIds = left.map { it.id }, count = left.size)))
        }
    }

    /** Takes a watched story off the shelf, so that another one can take its place. */
    fun storySeen(story: StoryItem) {
        viewModelScope.launch {
            runCatching {
                repo.storySeen(story.id)
                stories = repo.stories()
            }.onFailure { Log.w("AppViewModel", "Marking a story failed", it) }
        }
    }

    fun collageFor(screen: Screen.Collage): CollageSession =
        collage?.takeIf { it.first === screen }?.second ?: CollageSession(screen.items).also { collage = screen to it }

    fun loadCollage(session: CollageSession) {
        viewModelScope.launch {
            val lost = session.load()
            if (lost > 0) notify("Не удалось открыть фото: $lost")
        }
    }

    fun putIntoCollage(session: CollageSession, path: String, at: Int?) {
        viewModelScope.launch {
            try {
                session.put(path, at)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notify(e.message ?: "Не удалось открыть фото")
            }
        }
    }

    fun saveCollage(session: CollageSession) {
        val made = session.collage ?: return
        if (session.saving) return
        session.saving = true
        viewModelScope.launch {
            try {
                val saved = MediaEditor.saveCollage(made, session::picture)
                repo.notifyMedia(listOf(saved.absolutePath))
                notify("Сохранено: ${saved.name}")
                if (collage?.second === session) back()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notify(e.message ?: "Не удалось сохранить")
            } finally {
                session.saving = false
            }
        }
    }

    /** Runs a step of cutting out; [nothing] is said if it returns false. */
    fun cutting(nothing: String, work: suspend () -> Boolean) {
        viewModelScope.launch {
            try {
                if (!work()) notify(nothing)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("AppViewModel", "Cutting out failed", e)
                notify("Не получилось вырезать")
            }
        }
    }

    fun saveSticker(session: CutOutSession, group: String, sticker: Bitmap) {
        viewModelScope.launch {
            try {
                StickerStore(getApplication()).save(group, sticker)
                notify("Стикер сохранён")
                if (cutOut === session) back()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notify(e.message ?: "Не удалось сохранить стикер")
            }
        }
    }

    fun saveEdit(session: EditorSession) {
        if (session.saving) return
        session.saving = true
        viewModelScope.launch {
            try {
                val saved = MediaEditor.saveDocument(File(session.item.path), session.item.taken, session.document, session::picture)
                repo.notifyMedia(listOf(saved.absolutePath))
                notify("Сохранено: ${saved.name}")
                if (editor === session) back()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notify(e.message ?: "Не удалось сохранить")
            } finally {
                session.saving = false
            }
        }
    }

    fun notify(message: String) {
        messageQueue.trySend(message)
    }

    fun search(text: String) {
        query = text
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            delay(200)
            refresh()
        }
    }

    fun startScan() {
        viewModelScope.launch { scan(quiet = false) }
    }

    /** Called when the app is shown or hidden; changes made meanwhile are picked up on return. */
    fun setForeground(value: Boolean) {
        foreground = value
        if (value && libraryDirty) scheduleScan()
        if (value) viewModelScope.launch { checkBackup() }
        // A new day has its own stories.
        if (value && stories.isNotEmpty()) viewModelScope.launch { stories = runCatching { repo.stories() }.getOrDefault(stories) }
    }

    private fun onLibraryChanged() {
        libraryDirty = true
        if (foreground) scheduleScan()
    }

    /** One scan per burst of changes. Runs on the main thread, like every access to [libraryDirty]. */
    private fun scheduleScan() {
        if (watchJob?.isActive == true) return
        watchJob = viewModelScope.launch {
            while (libraryDirty && foreground) {
                delay(1500)
                scan(quiet = true)
            }
        }
    }

    private suspend fun scan(quiet: Boolean) = scanMutex.withLock {
        if (!hasAllFilesAccess(getApplication())) {
            // Scanning now would look like an empty library; try again once access is granted.
            libraryDirty = true
            return@withLock
        }
        libraryDirty = false
        if (!quiet) {
            scanning = true
            scanMessage = "Сканирование медиатеки…"
        }
        try {
            if (repo.rescan() > 0) {
                refresh().join()
                startBackgroundWork()
            } else if (!quiet) {
                startBackgroundWork()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            notify(e.message ?: "Ошибка сканирования")
        } finally {
            scanning = false
        }
    }

    /** Reloads every list; a newer call replaces one still in flight. */
    private fun refresh(): Job {
        refreshJob?.cancel()
        return viewModelScope.launch {
            try {
                refreshAll()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notify(e.message ?: "Не удалось прочитать библиотеку")
            }
        }.also { refreshJob = it }
    }

    private suspend fun refreshAll() {
        val query = query
        val towns = repo.townsIn(query)
        photos = repo.list("image", query, towns).items
        videos = repo.list("video", query, towns).items
        // Their screens search by themselves.
        documents = repo.list("document", "").items
        audio = repo.list("audio", "").items
        stories = runCatching { repo.stories() }.getOrDefault(emptyList())
        showPeople(runCatching { repo.people() }.getOrDefault(emptyList()))
        playlists = runCatching { repo.playlists() }.getOrDefault(emptyList())
        audioFolders = runCatching { repo.audioFolders() }.getOrDefault(emptyList())
        trash = runCatching { repo.trashList() }.getOrDefault(emptyList())
        hidden = runCatching { repo.hiddenItems() }.getOrDefault(emptyList())
        favorites = runCatching { repo.favorites() }.getOrDefault(emptyList())
        undated = runCatching { repo.undated() }.getOrDefault(emptyList())
        dataVersion++
    }

    private suspend fun refreshPlaylists() {
        playlists = repo.playlists()
    }

    /** Into the playlist with this [id], or into a new one called [name]. */
    fun addToPlaylist(id: String?, name: String?, tracks: Collection<String>) = act(null, ::refreshPlaylists) {
        val (_, added) = repo.editPlaylist(id, name, add = tracks)
        if (tracks.isNotEmpty()) notify(if (added == 0) "Уже есть в плейлисте" else "Добавлено в плейлист: $added")
    }

    fun removeFromPlaylist(id: String, tracks: Collection<String>) = act("Убрано из плейлиста", ::refreshPlaylists) { repo.editPlaylist(id, remove = tracks) }
    fun orderPlaylist(id: String, tracks: List<String>) = act(null, ::refreshPlaylists) { repo.editPlaylist(id, order = tracks) }
    fun renamePlaylist(id: String, name: String) = act(null, ::refreshPlaylists) { repo.editPlaylist(id, name) }
    fun deletePlaylist(id: String) = act("Плейлист удалён", ::refreshPlaylists) { repo.deletePlaylist(id) }

    private suspend fun refreshMusic() {
        audioFolders = repo.audioFolders()
        stories = repo.stories()
    }

    private fun showPeople(all: List<PersonItem>) {
        people = all.filter { !it.hidden }
        hiddenPeople = all.filter { it.hidden }
    }

    private suspend fun refreshPeople() {
        showPeople(repo.people())
        dataVersion++
    }

    /** Updates the flag in the loaded lists instead of reading the whole library again. */
    private suspend fun applyFavorite(ids: Collection<String>, value: Boolean) {
        if (refreshJob?.isActive == true) {
            refresh()
            return
        }
        val changed = ids.toSet()
        fun patch(list: List<MediaItem>) = list.map { if (it.id in changed) it.copy(favorite = value) else it }
        photos = patch(photos)
        videos = patch(videos)
        documents = patch(documents)
        audio = patch(audio)
        hidden = patch(hidden)
        favorites = repo.favorites()
        dataVersion++
    }

    fun trash(ids: Collection<String>) = act("В корзине") { repo.trash(ids) }
    fun restore(ids: Collection<String>) = act("Восстановлено") { repo.restore(ids) }
    fun deleteForever(ids: Collection<String>) = act("Удалено") { repo.deleteForever(ids) }
    fun emptyTrash() = act("Корзина очищена") { repo.emptyTrash() }
    fun favorite(ids: Collection<String>, value: Boolean) = act(if (value) "В избранном" else "Убрано из избранного", { applyFavorite(ids, value) }) {
        repo.setFavorite(ids, value)
    }
    fun caption(ids: Collection<String>, text: String) = act(if (ids.size > 1) "Подписано: ${ids.size}" else null) { repo.setCaption(ids, text) }
    fun hide(ids: Collection<String>, value: Boolean) = act(if (value) "Скрыто" else "Показано") {
        repo.setHidden(ids, value)
    }
    /** [write] puts the dates into the files as well, where they survive a move to another phone. */
    fun setDates(items: List<MediaItem>, dates: List<Long>, write: Boolean) = act("Дата изменена") {
        repo.setDates(items.map { it.id }.zip(dates).toMap())
        if (write) {
            val failed = withContext(Dispatchers.IO) {
                items.zip(dates).count { (item, date) -> item.kind != "image" || !CaptureInfo.writeDate(File(item.path), date) }
            }
            repo.notifyMedia(items.map { it.path })
            if (failed > 0) notify("В сами файлы дату записать не удалось: $failed. В Rallery она изменена")
        }
    }

    fun resetDates(items: List<MediaItem>) = act("Дата взята из файла") {
        repo.setDates(items.associate { it.id to null })
        repo.rescan()
    }

    fun saveFilm(title: String, items: List<MediaItem>, music: String?) {
        if (film != null) return
        film = Film(0f)
        filmJob = viewModelScope.launch {
            try {
                if (items.size > StoryFilm.MAX_PAGES) notify("В видео войдут первые ${StoryFilm.MAX_PAGES} фото")
                val file = StoryFilm.save(getApplication(), title, items.take(StoryFilm.MAX_PAGES), music) { film = Film(it) }
                repo.notifyMedia(listOf(file.absolutePath))
                film = Film(1f, file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("AppViewModel", "Saving a story failed", e)
                film = null
                notify(if (e is IllegalStateException && e.message != null) e.message!! else "Не удалось сохранить видео")
            } catch (e: OutOfMemoryError) {
                film = null
                notify("Не хватает памяти для видео")
            }
        }
    }

    /** Closes the message about a finished video, or gives up on an unfinished one. */
    fun closeFilm() {
        filmJob?.cancel()
        film = null
    }

    fun chooseStoryMusic(story: StoryItem, path: String?) {
        viewModelScope.launch {
            runCatching {
                repo.setStoryMusic(story.id, path)
                stories = repo.stories()
            }.onFailure { Log.w("AppViewModel", "Choosing music failed", it) }
        }
    }

    fun rename(id: String, name: String) = act("Переименовано") { repo.rename(id, name) }
    fun move(id: String, dest: String) = act("Перемещено") { repo.move(id, dest) }
    fun copy(id: String, dest: String) = act("Скопировано") { repo.copy(id, dest) }
    fun setFolderStories(path: String, enabled: Boolean) = act(null, ::refreshMusic) { repo.setFolderStories(path, enabled) }
    fun setTrackStories(id: String, enabled: Boolean) = act(null, ::refreshMusic) { repo.setTrackStories(id, enabled) }
    fun namePerson(id: String, name: String) = act("Имя сохранено", ::refreshPeople) { repo.namePerson(id, name) }
    fun hidePerson(id: String, hidden: Boolean) = act(null, ::refreshPeople) { repo.hidePerson(id, hidden) }
    fun mergePeople(ids: Collection<String>) = act("Объединено", ::refreshPeople) { repo.mergePeople(ids) }
    fun splitMedia(personId: String, ids: Collection<String>) = act("Отделено в нового человека", ::refreshPeople) {
        repo.splitMedia(personId, ids)
    }

    /** Keeps working after the viewer is closed: a large photo takes a while to set. */
    fun setWallpaper(item: MediaItem) = act("Обои установлены", {}) { MediaActions.setWallpaper(getApplication(), item) }

    private fun startBackgroundWork() {
        readDetails()
        startFaceIndex()
        readWords()
    }

    /** Looks inside the files for dates and places the system does not tell. Each file is read once. */
    fun readDetails() {
        if (detailsJob?.isActive == true) return
        detailsJob = viewModelScope.launch {
            var changed = 0
            var shown = SystemClock.elapsedRealtime()
            try {
                while (true) {
                    while (overlay is Screen.Viewer || overlay is Screen.Story) delay(500)
                    val (read, different) = repo.readDetails(100)
                    changed += different
                    if (read == 0) break
                    // A long first run shows its progress, but does not reload the lists all the time.
                    if (changed > 0 && SystemClock.elapsedRealtime() - shown > 5000) {
                        refresh().join()
                        changed = 0
                        shown = SystemClock.elapsedRealtime()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("AppViewModel", "Reading details stopped", e)
            }
            if (changed > 0) refresh().join()
            // Some systems show places without the permission: ask for it only if none came through.
            val library = photos + videos
            placesHidden = library.isNotEmpty() && library.none { it.lat != null } && !canReadPlace(getApplication())
        }
    }

    /** Looks at new photos and groups them again. The first time takes a while, so what is found is shown on the way. */
    fun findSimilar() {
        similarJob?.cancel()
        similarJob = viewModelScope.launch {
            try {
                var shown = 0L
                do {
                    while (overlay is Screen.Viewer || overlay is Screen.Story) delay(500)
                    looksLeft = repo.readLooks(30)
                    if (looksLeft == 0 || SystemClock.elapsedRealtime() - shown > 3000) {
                        similar = repo.similar()
                        shown = SystemClock.elapsedRealtime()
                    }
                } while (looksLeft > 0)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                looksLeft = 0
                notify(e.message ?: "Не удалось найти похожие фото")
            }
        }
    }

    /** Makes the text in documents and photos searchable. This is heavy work: it comes last and gives way to everything else. */
    private fun readWords() {
        if (wordsJob?.isActive == true) return
        wordsJob = viewModelScope.launch {
            val power = getApplication<Application>().getSystemService(PowerManager::class.java)
            val battery = getApplication<Application>().getSystemService(BatteryManager::class.java)
            suspend fun waitForQuiet() {
                while (!foreground || overlay.let { it != null && it !is Screen.Similar } || power.isPowerSaveMode) delay(500)
            }
            // On battery it rests as long as it works, so that the phone stays cool.
            suspend fun rest(start: Long) = delay(if (battery.isCharging) 20 else SystemClock.elapsedRealtime() - start)
            // Documents are few and quick, so they do not wait for the faces.
            suspend fun readDocument(): Boolean {
                waitForQuiet()
                var start = SystemClock.elapsedRealtime()
                val left = try {
                    repo.readNextDocument {
                        rest(start)
                        waitForQuiet()
                        start = SystemClock.elapsedRealtime()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("AppViewModel", "Reading a document failed", e)
                    null
                }
                textsLeft = left ?: 0
                rest(start)
                return left != null
            }
            try {
                detailsJob?.join()
                while (readDocument()) Unit
                faceJob?.join()
                var shown = SystemClock.elapsedRealtime()
                var unseen = false
                do {
                    while (readDocument()) Unit
                    waitForQuiet()
                    val start = SystemClock.elapsedRealtime()
                    wordsLeft = repo.readNextWords()
                    unseen = true
                    if (query.isNotEmpty() && SystemClock.elapsedRealtime() - shown > 5000) {
                        refresh().join()
                        shown = SystemClock.elapsedRealtime()
                        unseen = false
                    }
                    rest(start)
                } while (wordsLeft > 0)
                if (unseen && query.isNotEmpty()) refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                wordsLeft = 0
                Log.w("AppViewModel", "Reading text stopped", e)
            } finally {
                withContext(NonCancellable) { repo.closeReader() }
            }
        }
    }

    /** The text in a photo, or null if it could not be read. */
    suspend fun wordsOf(item: MediaItem): String? = try {
        repo.words(item.id)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("AppViewModel", "Reading text failed", e)
        null
    }

    private fun startFaceIndex() {
        // A running job picks up new photos by itself; two at once would share one interpreter.
        if (faceJob?.isActive == true) return
        faceJob = viewModelScope.launch(Dispatchers.Default) {
            while (isActive) {
                // Leave the CPU and storage to photo decoding while the user is swiping.
                while (overlay is Screen.Viewer || overlay is Screen.Story) delay(500)
                val n = runCatching { indexer.indexBatch(8) }.getOrDefault(0)
                if (n == 0) {
                    faceStatus = "Лица проиндексированы"
                    showPeople(runCatching { repo.people() }.getOrDefault(emptyList()))
                    break
                }
                faceStatus = "Индексация лиц…"
                showPeople(runCatching { repo.people() }.getOrDefault(emptyList()))
                delay(50)
            }
        }
    }

    private fun act(ok: String?, reload: suspend () -> Unit = { refresh() }, block: suspend () -> Unit) {
        viewModelScope.launch {
            runCatching {
                block()
                reload()
            }
                .onSuccess { if (ok != null) notify(ok) }
                .onFailure {
                    // Part of the work may have been done: show the actual state.
                    refresh()
                    notify(it.message ?: "Ошибка")
                }
        }
    }

    override fun onCleared() {
        getApplication<Application>().contentResolver.unregisterContentObserver(libraryObserver)
        indexer.close()
        music.close()
        super.onCleared()
    }
}
