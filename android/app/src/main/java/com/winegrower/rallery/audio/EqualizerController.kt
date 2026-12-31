package com.winegrower.rallery.audio

import android.content.Context
import android.media.audiofx.Equalizer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray

class EqualizerController(context: Context) {
    private val prefs = context.getSharedPreferences("rallery_eq", Context.MODE_PRIVATE)
    private var equalizer: Equalizer? = null
    // The system effect cannot be observed; screens read this to redraw after a change.
    private var revision by mutableIntStateOf(0)

    var enabled: Boolean
        get() = revision >= 0 && prefs.getBoolean("enabled", false)
        set(value) {
            prefs.edit().putBoolean("enabled", value).apply()
            runCatching { equalizer?.enabled = value }
            revision++
        }

    fun attach(sessionId: Int) {
        release()
        if (sessionId == 0) return
        equalizer = runCatching { Equalizer(0, sessionId) }.getOrNull()
        reload()
    }

    /** Takes over what is saved. */
    fun reload() {
        revision++
        val eq = equalizer ?: return
        runCatching {
            eq.enabled = enabled
            val saved = prefs.getString("bands", null)
            if (saved != null) {
                val arr = JSONArray(saved)
                for (i in 0 until minOf(arr.length(), eq.numberOfBands.toInt())) {
                    eq.setBandLevel(i.toShort(), arr.getInt(i).toShort())
                }
            }
        }
    }

    fun bands(): List<Band> {
        val eq = equalizer.takeIf { revision >= 0 } ?: return emptyList()
        return runCatching {
            (0 until eq.numberOfBands).map { i ->
                Band(
                    index = i,
                    centerHz = eq.getCenterFreq(i.toShort()) / 1000,
                    level = eq.getBandLevel(i.toShort()).toInt(),
                    min = eq.bandLevelRange[0].toInt(),
                    max = eq.bandLevelRange[1].toInt(),
                )
            }
        }.getOrDefault(emptyList())
    }

    fun setBand(index: Int, level: Int) {
        val eq = equalizer ?: return
        runCatching { eq.setBandLevel(index.toShort(), level.toShort()) }
        val arr = JSONArray()
        bands().forEach { arr.put(it.level) }
        prefs.edit().putString("bands", arr.toString()).apply()
        revision++
    }

    fun presets(): List<String> {
        val eq = equalizer ?: return emptyList()
        return runCatching { (0 until eq.numberOfPresets).map { eq.getPresetName(it.toShort()) } }.getOrDefault(emptyList())
    }

    fun usePreset(index: Int) {
        val eq = equalizer ?: return
        runCatching { eq.usePreset(index.toShort()) }
        val arr = JSONArray()
        bands().forEach { arr.put(it.level) }
        prefs.edit().putString("bands", arr.toString()).apply()
        revision++
    }

    fun supported(): Boolean = revision >= 0 && equalizer != null

    fun release() {
        runCatching { equalizer?.release() }
        equalizer = null
        revision++
    }

    data class Band(val index: Int, val centerHz: Int, val level: Int, val min: Int, val max: Int)
}
