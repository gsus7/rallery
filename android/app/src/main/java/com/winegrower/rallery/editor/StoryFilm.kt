package com.winegrower.rallery.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem as Media3Item
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.OverlaySettings
import androidx.media3.effect.Presentation
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.google.common.collect.ImmutableList
import com.winegrower.rallery.core.MediaItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.min

/** Saves a story as a video that looks like the story on the screen: pages fade into each other, photos come slowly closer. */
@androidx.annotation.OptIn(UnstableApi::class)
object StoryFilm {
    const val MAX_PAGES = 60
    private const val WIDTH = 1080
    private const val HEIGHT = 1920
    private const val PHOTO_MS = 3500L
    private const val LONGEST_VIDEO_MS = 15_000L
    private const val FADE_US = 350_000L
    private const val ZOOM = 1.08f
    /** Share of the progress for reading the photos. */
    private const val PREPARING = 0.15f

    private class Page(val item: EditedMediaItem, val lastFrame: File?, val lastZoom: Float)

    suspend fun save(context: Context, title: String, items: List<MediaItem>, music: String?, onProgress: (Float) -> Unit): File {
        val work = File(context.cacheDir, "film")
        val folder = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "Rallery")
        val draft = File(folder, ".film.mp4.tmp")
        try {
            val pages = withContext(Dispatchers.IO) {
                work.deleteRecursively()
                check(work.mkdirs()) { "Не хватает места" }
                check(folder.isDirectory || folder.mkdirs()) { "Не удалось создать папку для видео" }
                val pages = mutableListOf<Page>()
                for ((n, item) in items.withIndex()) {
                    ensureActive()
                    page(work, n, item, pages.lastOrNull(), silent = music != null)?.let { pages += it }
                    withContext(Dispatchers.Main) { onProgress(PREPARING * (n + 1) / items.size) }
                }
                pages
            }
            check(pages.isNotEmpty()) { "Не удалось прочитать фото" }
            val sequences = mutableListOf(EditedMediaItemSequence(pages.map { it.item }))
            if (music != null) {
                val track = EditedMediaItem.Builder(Media3Item.fromUri(Uri.fromFile(File(music)))).setRemoveVideo(true).build()
                sequences += EditedMediaItemSequence(listOf(track), true)
            }
            val composition = Composition.Builder(sequences)
                .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
                // Photos between videos with sound need silence of their own.
                .experimentalSetForceAudioTrack(music == null && items.any { it.kind == "video" })
                .build()
            withContext(Dispatchers.Main) { export(context, composition, draft) { onProgress(PREPARING + (1 - PREPARING) * it) } }
            return withContext(Dispatchers.IO) {
                val name = title.replace(Regex("[\\\\/:*?\"<>|]"), " ").trim().ifEmpty { "Сторис" }
                val dest = MediaEditor.unique(folder, "$name ${LocalDate.now()}.mp4")
                check(draft.renameTo(dest)) { "Не удалось сохранить видео" }
                dest
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                draft.delete()
                work.deleteRecursively()
            }
        }
    }

    private suspend fun export(context: Context, composition: Composition, dest: File, onProgress: (Float) -> Unit) = coroutineScope {
        val transformer = Transformer.Builder(context).setVideoMimeType(MimeTypes.VIDEO_H264).setAudioMimeType(MimeTypes.AUDIO_AAC).build()
        val watch = launch {
            val holder = ProgressHolder()
            while (true) {
                if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress / 100f)
                delay(200)
            }
        }
        try {
            suspendCancellableCoroutine { cont ->
                transformer.addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, result: ExportResult) {
                        if (cont.isActive) cont.resume(Unit)
                    }

                    override fun onError(composition: Composition, result: ExportResult, exception: ExportException) {
                        if (cont.isActive) cont.resumeWithException(exception)
                    }
                })
                transformer.start(composition, dest.absolutePath)
            }
        } finally {
            watch.cancel()
            // Does nothing once it is finished.
            transformer.cancel()
        }
    }

    /** Null for a file that cannot be read. */
    private suspend fun page(work: File, n: Int, item: MediaItem, before: Page?, silent: Boolean): Page? {
        val fade = before?.lastFrame?.let { OverlayEffect(ImmutableList.of<TextureOverlay>(FadingPage(it, before.lastZoom))) }
        if (item.kind == "video") {
            val length = min(item.durationMs, LONGEST_VIDEO_MS)
            if (length <= 0) return null
            val media = Media3Item.Builder()
                .setUri(Uri.fromFile(File(item.path)))
                .setClippingConfiguration(Media3Item.ClippingConfiguration.Builder().setEndPositionMs(length).build())
                .build()
            val effects = listOfNotNull(Presentation.createForWidthAndHeight(WIDTH, HEIGHT, Presentation.LAYOUT_SCALE_TO_FIT), fade)
            val edited = EditedMediaItem.Builder(media).setRemoveAudio(silent).setEffects(Effects(emptyList(), effects)).build()
            val last = runCatching { frameAt(item.path, length) }.getOrNull()?.let { frame -> File(work, "$n.jpg").also { fit(frame, it, crop = false) } }
            return Page(edited, last, 1f)
        }
        val photo = MediaEditor.load(item.path, 4096) ?: return null
        val file = File(work, "$n.jpg").also { fit(photo, it, crop = true) }
        val media = Media3Item.Builder().setUri(Uri.fromFile(file)).setMimeType(MimeTypes.IMAGE_JPEG).setImageDurationMs(PHOTO_MS).build()
        val effects = listOfNotNull<Effect>(Approach(), fade)
        val edited = EditedMediaItem.Builder(media).setFrameRate(30).setEffects(Effects(emptyList(), effects)).build()
        return Page(edited, file, ZOOM)
    }

    private fun frameAt(path: String, ms: Long): Bitmap? {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(path)
            return retriever.getFrameAtTime((ms - 50).coerceAtLeast(0) * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
        } finally {
            retriever.release()
        }
    }

    /** Draws the picture onto a whole page and frees it. */
    private fun fit(picture: Bitmap, dest: File, crop: Boolean) {
        val page = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        page.eraseColor(android.graphics.Color.BLACK)
        val across = WIDTH / picture.width.toFloat()
        val down = HEIGHT / picture.height.toFloat()
        val scale = if (crop) max(across, down) else min(across, down)
        val matrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate((WIDTH - picture.width * scale) / 2, (HEIGHT - picture.height * scale) / 2)
        }
        Canvas(page).drawBitmap(picture, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
        picture.recycle()
        val written = dest.outputStream().use { page.compress(Bitmap.CompressFormat.JPEG, 94, it) }
        page.recycle()
        check(written) { "Не хватает места" }
    }

    /** Counts from the first frame of a page, whatever the time of the whole film is. */
    private class PageClock {
        private var start = -1L

        fun at(timeUs: Long): Long {
            if (start < 0) start = timeUs
            return timeUs - start
        }
    }

    private class Approach : MatrixTransformation {
        private val clock = PageClock()

        override fun getMatrix(presentationTimeUs: Long): Matrix {
            val scale = 1 + (ZOOM - 1) * (clock.at(presentationTimeUs) / (PHOTO_MS * 1000f)).coerceIn(0f, 1f)
            return Matrix().apply { setScale(scale, scale) }
        }
    }

    /** The page before this one, vanishing. */
    private class FadingPage(private val file: File, private val zoom: Float) : BitmapOverlay() {
        private val clock = PageClock()
        // Read when its turn comes: all pages together would not fit into the memory.
        private var page: Bitmap? = null

        override fun getBitmap(presentationTimeUs: Long): Bitmap =
            page ?: (BitmapFactory.decodeFile(file.path) ?: Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)).also { page = it }

        override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings = OverlaySettings.Builder()
            .setAlphaScale((1 - clock.at(presentationTimeUs) / FADE_US.toFloat()).coerceIn(0f, 1f))
            .setScale(zoom, zoom)
            .build()

        override fun release() {
            super.release()
            page?.recycle()
            page = null
        }
    }
}
