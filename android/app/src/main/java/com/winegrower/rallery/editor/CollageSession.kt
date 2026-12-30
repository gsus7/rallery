package com.winegrower.rallery.editor

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.winegrower.rallery.core.MediaItem

/** A collage being put together. Kept by the view model, so turning the phone loses nothing. */
class CollageSession(private val items: List<MediaItem>) {
    /** Null until the photos are read. */
    var collage by mutableStateOf<Collage?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    var selected by mutableStateOf<Int?>(null)

    /** The next cell tapped changes places with the selected one. */
    var swapping by mutableStateOf(false)
    var changed by mutableStateOf(false)
        private set
    var saving by mutableStateOf(false)
    private var loading = false
    private val pictures = HashMap<String, Bitmap>()

    /** Returns how many of the photos could not be read. */
    suspend fun load(): Int {
        if (collage != null || loading) return 0
        loading = true
        val shots = items.mapNotNull { read(it.path) }
        if (shots.size < CollageLayout.MIN) failed = true else collage = Collage(shots)
        return items.size - shots.size
    }

    fun picture(shot: Shot): Bitmap? = pictures[shot.path]

    fun edit(change: (Collage) -> Collage) {
        val old = collage ?: return
        if (saving) return
        collage = change(old)
        if (collage != old) changed = true
    }

    /** Puts a photo into cell [at], or into a new one. */
    suspend fun put(path: String, at: Int?) {
        val shot = checkNotNull(read(path)) { "Не удалось открыть фото" }
        edit { old ->
            if (at != null && at in old.shots.indices) old.copy(shots = old.shots.toMutableList().apply { this[at] = shot })
            else if (old.shots.size < CollageLayout.MAX) old.withShots(old.shots + shot)
            else old
        }
    }

    fun remove(at: Int) {
        selected = null
        edit { old -> if (old.shots.size > CollageLayout.MIN) old.withShots(old.shots.filterIndexed { i, _ -> i != at }) else old }
    }

    fun tap(at: Int?) {
        val from = selected
        if (swapping && from != null && at != null) edit { it.swap(from, at) }
        selected = if (at == from && !swapping) null else at
        swapping = false
    }

    private suspend fun read(path: String): Shot? {
        val bitmap = pictures[path] ?: MediaEditor.load(path, PREVIEW_PX) ?: return null
        pictures[path] = bitmap
        return Shot(path, bitmap.width, bitmap.height)
    }

    private companion object {
        const val PREVIEW_PX = 1280
    }
}
