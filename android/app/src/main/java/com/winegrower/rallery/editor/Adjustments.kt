package com.winegrower.rallery.editor

import android.graphics.ColorMatrix

/** Ready looks; [recipe] adds its steps to a matrix. */
enum class PhotoFilter(val title: String, private val recipe: ColorMatrix.() -> Unit) {
    None("Без фильтра", {}),
    Vivid("Яркий", { saturate(1.35f); contrast(1.1f) }),
    Warm("Тёплый", { tint(1.1f, 1.01f, 0.86f) }),
    Cold("Холодный", { tint(0.88f, 1f, 1.12f) }),
    Film("Плёнка", { saturate(0.85f); tint(0.88f, 0.86f, 0.8f, 26f, 22f, 28f) }),
    Vintage("Винтаж", { saturate(0.55f); tint(0.95f, 0.85f, 0.68f, 24f, 18f, 22f) }),
    Sepia("Сепия", { saturate(0f); tint(1.08f, 0.9f, 0.68f, 8f, 4f, 0f) }),
    Mono("Ч/Б", { saturate(0f) }),
    Noir("Нуар", { saturate(0f); contrast(1.45f) });

    fun matrix() = ColorMatrix().apply(recipe)
}

private fun ColorMatrix.saturate(value: Float) = postConcat(ColorMatrix().apply { setSaturation(value) })

private fun ColorMatrix.contrast(value: Float) = (127.5f * (1 - value)).let { tint(value, value, value, it, it, it) }

private fun ColorMatrix.tint(r: Float, g: Float, b: Float, addR: Float = 0f, addG: Float = 0f, addB: Float = 0f) = postConcat(
    ColorMatrix(
        floatArrayOf(
            r, 0f, 0f, 0f, addR,
            0f, g, 0f, 0f, addG,
            0f, 0f, b, 0f, addB,
            0f, 0f, 0f, 1f, 0f,
        ),
    ),
)

/** Turning and colours of the photo itself. The filter goes over all the other colour settings. */
data class Adjustments(
    val rotate: Float = 0f,
    val flip: Boolean = false,
    val brightness: Float = 0f,
    val contrast: Float = 1f,
    val saturation: Float = 1f,
    val warmth: Float = 0f,
    val filter: PhotoFilter = PhotoFilter.None,
    val filterStrength: Float = 1f,
) {
    val recolors get() = brightness != 0f || contrast != 1f || saturation != 1f || warmth != 0f || filter != PhotoFilter.None

    fun colorMatrix(): FloatArray {
        val matrix = ColorMatrix()
        matrix.saturate(saturation)
        val add = brightness * 255f
        matrix.tint(contrast, contrast, contrast, add, add, add)
        matrix.tint(1 + warmth * WARMTH, 1f, 1 - warmth * WARMTH)
        if (filter != PhotoFilter.None) {
            val plain = ColorMatrix().array
            val full = filter.matrix().array
            matrix.postConcat(ColorMatrix(FloatArray(20) { plain[it] + (full[it] - plain[it]) * filterStrength }))
        }
        return matrix.array
    }

    /** Sets the sliders so that a dull or tinted photo uses the whole range of brightness. */
    fun improvedFor(pixels: IntArray): Adjustments {
        if (pixels.isEmpty()) return this
        val levels = IntArray(256)
        var (reds, blues) = 0L to 0L
        for (pixel in pixels) {
            val (r, g, b) = Triple(pixel shr 16 and 255, pixel shr 8 and 255, pixel and 255)
            levels[(r * 299 + g * 587 + b * 114) / 1000]++
            reds += r
            blues += b
        }
        // A few stray pixels must not decide.
        val rare = pixels.size / 200
        fun edge(order: IntProgression): Int {
            var seen = 0
            return order.first { level -> seen += levels[level]; seen > rare }
        }
        val dark = edge(0..255)
        val light = edge(255 downTo 0)
        val contrast = (245f / (light - dark).coerceAtLeast(1)).coerceIn(1f, 1.5f)
        // Black comes down to black, but a photo that is bright all over stays bright.
        val add = maxOf(5 - contrast * dark, minOf(250 - contrast * light, 0f)) / 255f
        // Only a part of the way to neutral: a sunset has to stay warm.
        val cast = (blues - reds) / (blues + reds).coerceAtLeast(1).toFloat() / WARMTH
        return copy(
            brightness = add.coerceIn(-0.5f, 0.5f),
            contrast = contrast,
            saturation = 1.1f,
            warmth = (cast * 0.3f).coerceIn(-0.35f, 0.35f),
        )
    }

    private companion object {
        const val WARMTH = 0.2f
    }
}
