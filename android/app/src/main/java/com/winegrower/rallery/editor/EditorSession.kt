package com.winegrower.rallery.editor

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.winegrower.rallery.core.MediaItem

/** [x] and [y] move the middle of the photo, in screen pixels. */
data class Zoom(val scale: Float = 1f, val x: Float = 0f, val y: Float = 0f)

data class Brush(val color: Int = Color.RED, val widthDp: Float = 8f, val erase: Boolean = false)

/** An open photo with its undo history. Kept by the view model, so turning the phone loses nothing. */
class EditorSession(val item: MediaItem) {
    var photo by mutableStateOf<Bitmap?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    var document by mutableStateOf(EditorDocument(1, 1))
        private set
    var selected by mutableStateOf<Long?>(null)
    var brush by mutableStateOf(Brush())

    /** Enlargement of the canvas while drawing; not a part of the document. */
    var zoom by mutableStateOf(Zoom())
    var tab by mutableStateOf("adjust")
    var saving by mutableStateOf(false)

    /** Changes with every point of an unfinished stroke, which the document itself does not notice. */
    var strokeVersion by mutableIntStateOf(0)
        private set
    private var past by mutableStateOf<List<EditorDocument>>(emptyList())
    private var future by mutableStateOf<List<EditorDocument>>(emptyList())
    private var openEdit: Any? = null
    private var nextId = 1L
    private val pictures = HashMap<String, Bitmap>()

    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()

    suspend fun load() {
        if (photo != null) return
        val loaded = MediaEditor.preview(item.path)
        val size = MediaEditor.size(item.path)
        if (loaded == null || size == null) {
            failed = true
            return
        }
        document = EditorDocument(size.first, size.second)
        photo = loaded
    }

    fun picture(layer: Layer): Bitmap? = (layer.content as? LayerContent.Picture)?.let { pictures[it.path] }

    /** Changes that share a [key] become one undo step until [seal] is called. */
    fun edit(key: Any? = null, change: (EditorDocument) -> EditorDocument) {
        val changed = change(document)
        if (changed == document) return
        if (key == null || key != openEdit) past = past + document
        future = emptyList()
        openEdit = key
        document = changed
    }

    /** Ends a slider move or a gesture. */
    fun seal() {
        openEdit = null
    }

    fun undo() {
        val previous = past.lastOrNull() ?: return
        future = future + document
        past = past.dropLast(1)
        show(previous)
    }

    fun redo() {
        val next = future.lastOrNull() ?: return
        past = past + document
        future = future.dropLast(1)
        show(next)
    }

    private fun show(version: EditorDocument) {
        openEdit = null
        document = version
        if (version.layer(selected) == null) selected = null
    }

    suspend fun addPicture(path: String) {
        val bitmap = checkNotNull(pictures[path] ?: MediaEditor.load(path, PICTURE_PX)) { "Не удалось открыть картинку" }
        pictures[path] = bitmap
        val content = LayerContent.Picture(path, bitmap.width, bitmap.height)
        addLayer("Картинка", content) { it.placeInMiddle(bitmap.width.toFloat(), bitmap.height.toFloat()) }
    }

    /** Adds a text layer, or changes the text of layer [id] in place. */
    fun putLabel(id: Long?, label: LayerContent.Label) {
        if (id != null) {
            edit { doc -> doc.withLayer(id) { it.copy(name = label.title(), content = label) } }
            return
        }
        val size = label.bounds()
        addLayer("Текст", label, label.title()) { it.placeInMiddle(size.width(), size.height()) }
    }

    private fun LayerContent.Label.title() = text.lineSequence().first { it.isNotBlank() }.trim().take(24)

    fun addDrawing() = addLayer("Рисунок", LayerContent.Drawing(emptyList())) { Matrix() }

    private fun addLayer(kind: String, content: LayerContent, name: String? = null, place: (EditorDocument) -> Matrix) {
        val id = nextId++
        edit { it.copy(layers = it.layers + Layer(id, name ?: "$kind $id", content, place(it))) }
        selected = id
    }

    fun removeLayer(id: Long) {
        edit { doc -> doc.copy(layers = doc.layers.filter { it.id != id }) }
        if (selected == id) selected = null
    }

    /**
     * Starts a stroke at a point of the screen, where [view] maps the photo to the screen. Draws on the
     * selected drawing or on a new one. Returns null if there is nothing to erase.
     */
    fun startStroke(view: Matrix, x: Float, y: Float, width: Float): LiveStroke? {
        fun drawable(layer: Layer?) = layer?.takeIf { it.visible && it.content is LayerContent.Drawing }
        var target = drawable(document.layer(selected))
        if (target == null && brush.erase) target = document.layers.lastOrNull { drawable(it) != null }
        if (target == null && brush.erase) return null
        val before = listOf(past, future)
        val (oldDocument, oldSelected) = document to selected
        val isNew = target == null
        val layer = target ?: nextId++.let { Layer(it, "Рисунок $it", LayerContent.Drawing(emptyList())) }
        selected = layer.id
        val toLayer = Matrix()
        if (!Matrix(view).apply { preConcat(layer.matrix) }.invert(toLayer)) return null
        val at = floatArrayOf(x, y).also(toLayer::mapPoints)
        val stroke = BrushStroke(at[0], at[1], toLayer.mapRadius(width), brush.color, brush.erase)
        val content = layer.content as LayerContent.Drawing
        val drawn = layer.copy(content = LayerContent.Drawing(content.strokes + stroke))
        edit { doc -> if (isNew) doc.copy(layers = doc.layers + drawn) else doc.withLayer(layer.id) { drawn } }
        return LiveStroke(stroke, toLayer) {
            document = oldDocument
            past = before[0]
            future = before[1]
            selected = oldSelected
        }
    }

    /** [cancel] takes the stroke back as if it had never begun. */
    inner class LiveStroke(private val stroke: BrushStroke, private val toLayer: Matrix, val cancel: () -> Unit) {
        fun extend(x: Float, y: Float) {
            val at = floatArrayOf(x, y).also(toLayer::mapPoints)
            stroke.extend(at[0], at[1])
            strokeVersion++
        }

        fun finish() {
            stroke.finish()
            strokeVersion++
        }
    }

    /** Applies a finger movement, given in screen pixels, to the selected layer. */
    fun transformSelected(view: Matrix, gesture: Matrix) {
        val layer = document.layer(selected)?.takeIf { it.visible } ?: return
        val back = Matrix()
        if (!view.invert(back)) return
        val matrix = Matrix(layer.matrix).apply {
            postConcat(view)
            postConcat(gesture)
            postConcat(back)
        }
        edit("transform:${layer.id}") { doc -> doc.withLayer(layer.id) { it.copy(matrix = matrix) } }
    }

    /** Whether [layer] lies under a point of the screen. */
    fun touches(layer: Layer, view: Matrix, x: Float, y: Float): Boolean {
        val back = Matrix()
        if (!Matrix(view).apply { preConcat(layer.matrix) }.invert(back)) return false
        val at = floatArrayOf(x, y).also(back::mapPoints)
        return layer.visible && layer.bounds()?.contains(at[0], at[1]) == true
    }

    fun layerAt(view: Matrix, x: Float, y: Float): Layer? = document.layers.lastOrNull { touches(it, view, x, y) }

    private companion object {
        const val PICTURE_PX = 1536
    }
}
