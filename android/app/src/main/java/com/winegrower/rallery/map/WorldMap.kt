package com.winegrower.rallery.map

import android.content.Context
import android.graphics.Path
import android.util.LruCache
import java.lang.ref.SoftReference
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Inflater
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.tan

/** Web Mercator, the whole world being 0..1 in both directions. */
fun mercatorX(lon: Double): Double = (lon + 180) / 360

fun mercatorY(lat: Double): Double =
    0.5 - ln(tan(PI / 4 + Math.toRadians(lat.coerceIn(-85.05, 85.05)) / 2)) / (2 * PI)

private fun latitude(y: Double) = Math.toDegrees(2 * atan(exp((0.5 - y) * 2 * PI)) - PI / 2)

/** Distance between two near points of the map in kilometres. */
fun kilometres(x1: Double, y1: Double, x2: Double, y2: Double): Double =
    hypot(x1 - x2, y1 - y2) * 40_075 * cos(Math.toRadians(latitude((y1 + y2) / 2)))

data class TileKey(val level: Int, val x: Int, val y: Int)

enum class Layer(val id: Int, val filled: Boolean) {
    LAND(1, true), LAKE(2, true), RIVER(3, false), ROAD(4, false), BORDER(5, false), REGION(6, false)
}

/** Paths are in 1/[WorldMap.EXTENT] of the tile's side. */
class Tile(val paths: Map<Layer, Path>)

class City(val name: String, val latin: String, val x: Double, val y: Double, val population: Int, val country: String) {
    /** Roughly how far the built-up area reaches. */
    val radiusKm: Double get() = 0.02 * population.toDouble().pow(0.45)
    val lat: Double get() = latitude(y)
    val lon: Double get() = x * 360 - 180
}

class Country(val name: String, val x: Double, val y: Double, val minZoom: Float)

/** The bundled map; tools/build_map.py describes the file. Everything here is read on a background thread. */
class WorldMap private constructor(private val file: ByteBuffer) {
    private class Shape(val layer: Layer, val points: FloatArray)

    private val entries = HashMap<TileKey, IntArray>()
    private val decoded = LruCache<TileKey, List<Shape>>(24)
    private val tiles = LruCache<TileKey, Tile>(48)
    val countries: List<Country>
    /** Most populous first. */
    val cities: List<City>

    init {
        file.position(MAGIC.length)
        val count = file.int
        repeat(count) {
            val key = TileKey(file.get().toInt() and 255, file.short.toInt() and 0xFFFF, file.short.toInt() and 0xFFFF)
            entries[key] = intArrayOf(file.int, file.int)
        }
        val start = file.position()
        entries.values.forEach { it[0] += start }
        countries = Reader(inflate(TileKey(255, 1, 0))!!).run {
            List(varint()) { Country(text(), position(), position(), byte() / 10f) }
        }
        cities = Reader(inflate(TileKey(255, 0, 0))!!).run {
            List(varint()) {
                City(text(), text(), position(), position(), varint(), countries.getOrNull(byte())?.name.orEmpty())
            }
        }
    }

    /** Null where there is only sea. Levels past the last stored one are cut out of it. */
    @Synchronized
    fun tile(key: TileKey): Tile? {
        tiles.get(key)?.let { return it }
        val shapes = if (key.level <= STORED_LEVEL) shapes(key) else cutOut(key)
        if (shapes.isEmpty()) return null
        return Tile(shapes.groupBy { it.layer }.mapValues { (layer, list) -> path(layer, list) }).also { tiles.put(key, it) }
    }

    private fun path(layer: Layer, shapes: List<Shape>) = Path().apply {
        fillType = Path.FillType.EVEN_ODD
        for (shape in shapes) {
            val p = shape.points
            moveTo(p[0], p[1])
            for (i in 2 until p.size step 2) lineTo(p[i], p[i + 1])
            if (layer.filled) close()
        }
    }

    private fun shapes(key: TileKey): List<Shape> {
        decoded.get(key)?.let { return it }
        val reader = Reader(inflate(key) ?: return emptyList())
        val list = ArrayList<Shape>()
        while (reader.hasMore) {
            val id = reader.byte()
            val layer = Layer.entries.first { it.id == id }
            repeat(reader.varint()) {
                val points = FloatArray(reader.varint() * 2)
                var x = 0
                var y = 0
                for (i in points.indices step 2) {
                    x += reader.signed()
                    y += reader.signed()
                    points[i] = x.toFloat()
                    points[i + 1] = y.toFloat()
                }
                list.add(Shape(layer, points))
            }
        }
        decoded.put(key, list)
        return list
    }

    private fun cutOut(key: TileKey): List<Shape> {
        val shift = key.level - STORED_LEVEL
        val parts = 1 shl shift
        val side = EXTENT.toFloat() / parts
        val left = (key.x and (parts - 1)) * side
        val top = (key.y and (parts - 1)) * side
        val margin = 16f / parts
        return shapes(TileKey(STORED_LEVEL, key.x shr shift, key.y shr shift)).flatMap { shape ->
            clip(shape, left - margin, top - margin, left + side + margin, top + side + margin)
        }.onEach { shape ->
            val p = shape.points
            for (i in p.indices step 2) {
                p[i] = (p[i] - left) * parts
                p[i + 1] = (p[i + 1] - top) * parts
            }
        }
    }

    private fun clip(shape: Shape, left: Float, top: Float, right: Float, bottom: Float): List<Shape> {
        val p = shape.points
        var minX = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (i in p.indices step 2) {
            minX = minOf(minX, p[i]); maxX = maxOf(maxX, p[i])
            minY = minOf(minY, p[i + 1]); maxY = maxOf(maxY, p[i + 1])
        }
        if (maxX < left || minX > right || maxY < top || minY > bottom) return emptyList()
        if (minX >= left && maxX <= right && minY >= top && maxY <= bottom) return listOf(Shape(shape.layer, p.copyOf()))
        if (!shape.layer.filled) return clipLine(shape, left, top, right, bottom)
        var ring = p
        for (edge in 0..3) {
            val axis = edge and 1
            val limit = when (edge) { 0 -> left; 1 -> top; 2 -> right; else -> bottom }
            ring = clipRing(ring, axis, limit, keepAbove = edge < 2)
            if (ring.size < 6) return emptyList()
        }
        return listOf(Shape(shape.layer, ring))
    }

    private fun clipRing(ring: FloatArray, axis: Int, limit: Float, keepAbove: Boolean): FloatArray {
        val out = Floats()
        var a = ring.size - 2
        for (b in ring.indices step 2) {
            val inA = if (keepAbove) ring[a + axis] >= limit else ring[a + axis] <= limit
            val inB = if (keepAbove) ring[b + axis] >= limit else ring[b + axis] <= limit
            if (inA != inB) {
                val t = (limit - ring[a + axis]) / (ring[b + axis] - ring[a + axis])
                val other = ring[a + 1 - axis] + t * (ring[b + 1 - axis] - ring[a + 1 - axis])
                if (axis == 0) out.add(limit, other) else out.add(other, limit)
            }
            if (inB) out.add(ring[b], ring[b + 1])
            a = b
        }
        return out.toArray()
    }

    /** Keeps whole segments that touch the area: a line may stick out, but it cannot be seen there. */
    private fun clipLine(shape: Shape, left: Float, top: Float, right: Float, bottom: Float): List<Shape> {
        val p = shape.points
        val result = ArrayList<Shape>()
        var run = Floats()
        fun flush() {
            if (run.size >= 4) result.add(Shape(shape.layer, run.toArray()))
            run = Floats()
        }
        for (i in 0 until p.size - 2 step 2) {
            val outside = maxOf(p[i], p[i + 2]) < left || minOf(p[i], p[i + 2]) > right ||
                maxOf(p[i + 1], p[i + 3]) < top || minOf(p[i + 1], p[i + 3]) > bottom
            if (outside) {
                flush()
            } else {
                if (run.size == 0) run.add(p[i], p[i + 1])
                run.add(p[i + 2], p[i + 3])
            }
        }
        flush()
        return result
    }

    /** The town a place belongs to: a big city reaches further than a village next to it. */
    fun cityAt(x: Double, y: Double): City? = nearest(x, y, 60, 0)

    /** Like [cityAt], but names the known town nearby rather than a village right here. */
    fun mainCityAt(x: Double, y: Double): City? = nearest(x, y, 10, 15_000) ?: cityAt(x, y)

    private fun nearest(x: Double, y: Double, withinKm: Int, population: Int): City? {
        // A box first: the exact distance is slow for the whole list.
        val reach = 0.004 / cos(Math.toRadians(latitude(y))).coerceAtLeast(0.1)
        return cities.asSequence()
            .takeWhile { it.population >= population }
            .filter { it.x - x < reach && x - it.x < reach && it.y - y < reach && y - it.y < reach }
            .map { it to kilometres(it.x, it.y, x, y) - it.radiusKm }
            .minByOrNull { it.second }
            ?.takeIf { it.second < withinKm }?.first
    }

    /** Names that start with the text go before names that have it at the start of another word. */
    fun find(text: String, limit: Int = 20): List<City> {
        val query = text.trim()
        if (query.isEmpty()) return emptyList()
        val first = ArrayList<City>()
        val second = ArrayList<City>()
        for (city in cities) {
            if (startsWith(city.name, 0, query) || startsWith(city.latin, 0, query)) {
                first.add(city)
                if (first.size == limit) break
            } else if (second.size < limit && (hasWord(city.name, query) || hasWord(city.latin, query))) {
                second.add(city)
            }
        }
        return (first + second).take(limit)
    }

    /**
     * Every town called [text], with how far from its middle photos count as taken there. "Ростов" also means
     * Ростов-на-Дону; "Рим" does not mean Римини, but a name typed only in part still finds larger towns.
     */
    fun named(text: String): List<Pair<City, Double>> {
        val query = text.trim()
        val whole = ArrayList<Pair<City, Double>>()
        val begun = ArrayList<Pair<City, Double>>()
        for (city in cities) {
            val ends = listOf(city.name, city.latin).flatMap { name ->
                (0..name.length - query.length)
                    .filter { (it == 0 || !name[it - 1].isLetterOrDigit()) && startsWith(name, it, query) }
                    .map { it + query.length == name.length || !name[it + query.length].isLetterOrDigit() }
            }
            if (ends.any { it }) whole.add(city to city.radiusKm + 10)
            else if (ends.isNotEmpty() && city.population >= 15_000) begun.add(city to city.radiusKm + 3)
        }
        return whole.ifEmpty { begun }
    }

    private fun hasWord(name: String, query: String) =
        (1..name.length - query.length).any { !name[it - 1].isLetterOrDigit() && startsWith(name, it, query) }

    private fun startsWith(name: String, at: Int, query: String): Boolean {
        if (name.length - at < query.length) return false
        for (i in query.indices) if (fold(name[at + i]) != fold(query[i])) return false
        return true
    }

    private fun fold(c: Char): Char = when (val low = c.lowercaseChar()) {
        'ё' -> 'е'
        '-' -> ' '
        else -> low
    }

    private fun inflate(key: TileKey): ByteArray? {
        val (offset, size) = entries[key] ?: return null
        val inflater = Inflater(true)
        try {
            inflater.setInput(file.array(), offset, size)
            var out = ByteArray(size * 3 + 64)
            var length = 0
            while (!inflater.finished()) {
                if (length == out.size) out = out.copyOf(out.size * 2)
                val n = inflater.inflate(out, length, out.size - length)
                check(n > 0 || inflater.finished()) { "Damaged map" }
                length += n
            }
            return out.copyOf(length)
        } finally {
            inflater.end()
        }
    }

    private class Reader(private val data: ByteArray) {
        private var at = 0
        val hasMore get() = at < data.size

        fun byte() = data[at++].toInt() and 255

        fun varint(): Int {
            var value = 0
            var shift = 0
            while (true) {
                val b = byte()
                value = value or ((b and 127) shl shift)
                if (b < 128) return value
                shift += 7
            }
        }

        fun signed() = varint().let { (it ushr 1) xor -(it and 1) }

        fun text(): String {
            val size = varint()
            return String(data, at, size, Charsets.UTF_8).also { at += size }
        }

        fun position(): Double {
            val value = byte().toLong() or (byte().toLong() shl 8) or (byte().toLong() shl 16) or (byte().toLong() shl 24)
            return value / 4294967295.0
        }
    }

    private class Floats {
        private var data = FloatArray(32)
        var size = 0
            private set

        fun add(x: Float, y: Float) {
            if (size + 2 > data.size) data = data.copyOf(data.size * 2)
            data[size++] = x
            data[size++] = y
        }

        fun toArray(): FloatArray = data.copyOf(size)
    }

    companion object {
        const val EXTENT = 4096
        private const val MAGIC = "RMAP1"
        private const val STORED_LEVEL = 6

        // Dropped by the system when memory runs short.
        private var last = SoftReference<WorldMap>(null)

        /** Reads the map if it is not in memory: takes a moment, so never on the main thread. */
        @Synchronized
        fun get(context: Context): WorldMap = last.get() ?: load(context).also { last = SoftReference(it) }

        private fun load(context: Context): WorldMap {
            val bytes = context.assets.open("map.bin").use { it.readBytes() }
            check(String(bytes, 0, MAGIC.length, Charsets.US_ASCII) == MAGIC) { "Not a map" }
            return WorldMap(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN))
        }
    }
}
