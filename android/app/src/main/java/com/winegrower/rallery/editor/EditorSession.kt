package com.winegrower.rallery.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.winegrower.rallery.core.MediaItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/** [x] and [y] move the middle of the photo, in screen pixels. */
data class Zoom(val scale: Float = 1f, val x: Float = 0f, val y: Float = 0f)

enum class DrawTool(val title: String, val shape: ShapeKind? = null) {
    Brush("Кисть"),
    Eraser("Ластик"),
    Blur("Размытие"),
    Arrow("Стрелка", ShapeKind.Arrow),
    Frame("Рамка", ShapeKind.Frame),
    Oval("Овал", ShapeKind.Oval),
    Line("Линия", ShapeKind.Line),
}

/** [filled] is for frames and ovals, [blur] for blurring. */
data class Brush(
    val tool: DrawTool = DrawTool.Brush,
    val color: Int = Color.RED,
    val widthDp: Float = 8f,
    val filled: Boolean = false,
    val blur: BlurStyle = BlurStyle(),
) {
    val erase get() = tool == DrawTool.Eraser
}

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

    /** For the screen only: saving works on another thread. */
    val blurs = BlurCache()

    val changed get() = past.isNotEmpty()
    private val marking get() = tab == "erase" && marks.isNotEmpty()
    val canUndo get() = changed || marking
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

    fun picture(path: String): Bitmap? = pictures[path]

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
        if (marking) {
            marks = marks.dropLast(1)
            return
        }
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

    /** Chooses brightness, contrast, saturation and warmth for this photo; the sliders show them. */
    fun improve() {
        val photo = photo ?: return
        val scale = 256f / max(photo.width, photo.height)
        val small = Bitmap.createScaledBitmap(photo, (photo.width * scale).toInt().coerceAtLeast(1), (photo.height * scale).toInt().coerceAtLeast(1), true)
        val pixels = IntArray(small.width * small.height)
        small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
        edit { it.copy(adjustments = it.adjustments.improvedFor(pixels)) }
    }

    /** What is painted over to be removed from the photo; not a part of the document yet. */
    var marks by mutableStateOf<List<BrushStroke>>(emptyList())
        private set
    var markWidthDp by mutableStateOf(28f)
    var erasing by mutableStateOf(false)
        private set

    /** Paints over something that has to go. [view] maps the photo to the screen. */
    fun startMarking(view: Matrix, x: Float, y: Float, width: Float): Live? {
        val back = Matrix()
        if (saving || erasing || !view.invert(back)) return null
        val at = floatArrayOf(x, y).also(back::mapPoints)
        val stroke = BrushStroke(at[0], at[1], back.mapRadius(width), Color.RED, false)
        marks = marks + stroke
        return object : Live {
            override fun extend(x: Float, y: Float) {
                val to = floatArrayOf(x, y).also(back::mapPoints)
                stroke.extend(to[0], to[1])
                strokeVersion++
            }

            override fun finish() {
                stroke.finish()
                strokeVersion++
            }

            override fun cancel() {
                marks = marks - stroke
            }
        }
    }

    fun clearMarks() {
        marks = emptyList()
    }

    /** Removes what is marked and fills the place with what is around it. */
    suspend fun eraseMarked() {
        if (marks.isEmpty() || erasing || saving) return
        erasing = true
        try {
            val repairs = ThingEraser.erase(item.path, document, marks)
            edit { it.copy(repairs = it.repairs + repairs) }
            marks = emptyList()
            if (document.backdrop == null) {
                lastMask = null
                cutOut.forget()
            }
        } finally {
            erasing = false
        }
    }

    /** The present look of the photo, to pick colours from. */
    suspend fun snapshot(): Bitmap? {
        val photo = photo ?: return null
        val document = document
        return withContext(Dispatchers.Default) { MediaEditor.snapshot(photo, document, 1024, ::picture) }
    }

    /** Finds the subject of the photo and lets the user correct it. */
    val cutOut = CutOutSession(item)

    /** The subject is being looked for. */
    var finding by mutableStateOf(false)
        private set

    /** The user is showing by hand what stays in front of the background. */
    var correcting by mutableStateOf(false)
        private set
    private var wanted: BackdropFill? = null

    /** Survives turning the background off, so that it need not be corrected twice. */
    private var lastMask: Bitmap? = null

    /** Null brings the own background back. Returns false if the user has to show the subject first. */
    suspend fun setBackdrop(context: Context, fill: BackdropFill?): Boolean {
        if (fill == null) {
            edit { it.copy(backdrop = null) }
            return true
        }
        if (finding || saving) return true
        var mask = document.backdrop?.mask ?: lastMask
        if (mask == null) {
            finding = true
            try {
                cutOut.load(context, document)
            } finally {
                finding = false
            }
            check(!cutOut.failed) { "Не удалось открыть фото" }
            if (cutOut.empty) {
                wanted = fill
                correct()
                return false
            }
            mask = cutOut.result()
        }
        lastMask = mask
        edit { it.copy(backdrop = Backdrop(mask, fill)) }
        return true
    }

    /** Slider moves and gestures: only the look of the background that is already there. */
    fun changeBackdrop(change: (BackdropFill) -> BackdropFill) = edit("backdrop") { doc ->
        doc.copy(backdrop = doc.backdrop?.let { it.copy(fill = change(it.fill)) })
    }

    suspend fun backdropPicture(path: String): BackdropFill = document.backdropPicture(path, openPicture(path))

    fun correct() {
        cutOut.start(document.backdrop?.mask ?: lastMask)
        correcting = true
    }

    fun endCorrecting(apply: Boolean) {
        val fill = document.backdrop?.fill ?: wanted
        correcting = false
        wanted = null
        if (!apply || fill == null) return
        val mask = cutOut.result()
        lastMask = mask
        edit { it.copy(backdrop = Backdrop(mask, fill)) }
    }

    private suspend fun openPicture(path: String): Bitmap =
        checkNotNull(pictures[path] ?: MediaEditor.load(path, PICTURE_PX)) { "Не удалось открыть картинку" }.also { pictures[path] = it }

    suspend fun addPicture(path: String, kind: String = "Картинка") {
        val bitmap = openPicture(path)
        val content = LayerContent.Picture(path, bitmap.width, bitmap.height)
        addLayer(kind, content) { it.placeInMiddle(bitmap.width.toFloat(), bitmap.height.toFloat()) }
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

    /** Hides every area, given in photo pixels, in one step. */
    fun addBlurs(areas: List<RectF>) {
        val style = brush.blur.copy(oval = true)
        val layers = areas.map { area ->
            val id = nextId++
            Layer(id, "Размытие $id", LayerContent.Blur(area.width(), area.height(), style), Matrix().apply { setTranslate(area.centerX(), area.centerY()) })
        }
        // Under everything else: only the photo itself was searched, and frames or text around a face stay whole.
        edit { it.copy(layers = layers + it.layers) }
    }

    /** Remembers the present state; the result brings it back as if nothing had happened since. */
    private fun rollback(): () -> Unit {
        val before = listOf(past, future)
        val (oldDocument, oldSelected) = document to selected
        return {
            document = oldDocument
            past = before[0]
            future = before[1]
            selected = oldSelected
        }
    }

    /**
     * Starts to draw with the chosen tool at a point of the screen, where [view] maps the photo to the screen
     * and [width] is the thickness of the line there. Returns null if there is nothing to erase.
     */
    fun startDrawing(view: Matrix, x: Float, y: Float, width: Float): Live? =
        if (brush.tool.shape != null || brush.tool == DrawTool.Blur) startShape(view, x, y, width) else startStroke(view, x, y, width)

    /** A new layer that stretches from the first point to the finger. It appears once the finger has moved. */
    private fun startShape(view: Matrix, startX: Float, startY: Float, width: Float): Live? {
        val back = Matrix()
        if (!view.invert(back)) return null
        val undoAll = rollback()
        val base = document
        val brush = brush
        val id = nextId++
        return object : Live {
            private var shown = false

            override fun extend(x: Float, y: Float) {
                val (dx, dy) = x - startX to y - startY
                if (!shown && hypot(dx, dy) < MIN_SHAPE_PX) return
                val kind = brush.tool.shape
                val content = if (kind != null) LayerContent.Shape(kind, dx, dy, width, brush.color, brush.filled && kind.hasInside)
                else LayerContent.Blur(abs(dx).coerceAtLeast(1f), abs(dy).coerceAtLeast(1f), brush.blur)
                // The layer is measured in pixels of the screen, so it is upright there however the photo is turned.
                val matrix = Matrix().apply {
                    setTranslate(startX + dx / 2, startY + dy / 2)
                    postConcat(back)
                }
                edit(this) { base.copy(layers = base.layers + Layer(id, "${brush.tool.title} $id", content, matrix)) }
                selected = id
                shown = true
            }

            override fun finish() = seal()

            override fun cancel() {
                undoAll()
                seal()
            }
        }
    }

    /** Draws on the selected drawing or on a new one. */
    private fun startStroke(view: Matrix, x: Float, y: Float, width: Float): Live? {
        fun drawable(layer: Layer?) = layer?.takeIf { it.visible && it.content is LayerContent.Drawing }
        var target = drawable(document.layer(selected))
        if (target == null && brush.erase) target = document.layers.lastOrNull { drawable(it) != null }
        if (target == null && brush.erase) return null
        val undoAll = rollback()
        val isNew = target == null
        val layer = target ?: nextId++.let { Layer(it, "Рисунок $it", LayerContent.Drawing(emptyList())) }
        val toLayer = Matrix()
        if (!Matrix(view).apply { preConcat(layer.matrix) }.invert(toLayer)) return null
        selected = layer.id
        val at = floatArrayOf(x, y).also(toLayer::mapPoints)
        val stroke = BrushStroke(at[0], at[1], toLayer.mapRadius(width), brush.color, brush.erase)
        val content = layer.content as LayerContent.Drawing
        val drawn = layer.copy(content = LayerContent.Drawing(content.strokes + stroke))
        edit { doc -> if (isNew) doc.copy(layers = doc.layers + drawn) else doc.withLayer(layer.id) { drawn } }
        return object : Live {
            override fun extend(x: Float, y: Float) {
                val to = floatArrayOf(x, y).also(toLayer::mapPoints)
                stroke.extend(to[0], to[1])
                strokeVersion++
            }

            override fun finish() {
                stroke.finish()
                strokeVersion++
            }

            override fun cancel() = undoAll()
        }
    }

    /** Something being drawn right now. */
    interface Live {
        fun extend(x: Float, y: Float)
        fun finish()

        /** Takes it back as if it had never begun. */
        fun cancel()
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
        const val MIN_SHAPE_PX = 16f
    }
}
