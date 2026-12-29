package com.winegrower.rallery.editor

import android.content.res.AssetManager
import android.graphics.Typeface

/** Fonts for text layers. All but the first are bundled, and each of them has Cyrillic letters. Some are heavy as they are. */
enum class TextFont(val title: String, private val file: String?, val hasBold: Boolean) {
    Plain("Обычный", null, hasBold = true),
    Serif("С засечками", "PlayfairDisplay.ttf", hasBold = true),
    Narrow("Узкий", "Oswald.ttf", hasBold = true),
    Poster("Плакатный", "RussoOne.ttf", hasBold = false),
    Round("Круглый", "Comfortaa.ttf", hasBold = true),
    Hand("От руки", "Caveat.ttf", hasBold = true),
    Brush("Кистью", "Lobster.ttf", hasBold = false);

    private val loaded = arrayOfNulls<Typeface>(2)

    /** Kept after the first use: the screen and the saving thread share it. */
    @Synchronized
    fun typeface(bold: Boolean): Typeface = loaded[if (bold) 1 else 0] ?: load(bold).also { loaded[if (bold) 1 else 0] = it }

    private fun load(bold: Boolean): Typeface {
        val system = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        if (file == null) return system
        val builder = Typeface.Builder(assets, "fonts/$file")
        if (hasBold) builder.setFontVariationSettings("'wght' ${if (bold) 700 else 400}")
        return builder.build() ?: system
    }

    companion object {
        /** Set when the app starts. */
        lateinit var assets: AssetManager
    }
}
