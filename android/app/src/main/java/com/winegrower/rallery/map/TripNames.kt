package com.winegrower.rallery.map

import android.content.Context
import com.winegrower.rallery.core.StoryItem

/** Puts the names of towns into the titles of trips: "Сочи, апрель 2023". */
class TripNames(private val context: Context) {
    // Reading the map takes a moment, so what was found is kept between launches.
    private val saved = context.getSharedPreferences("trip_names", Context.MODE_PRIVATE)

    @Synchronized
    fun apply(stories: List<StoryItem>): List<StoryItem> {
        val names = HashMap<String, String>()
        val result = stories.map { story ->
            if (story.places.isEmpty()) return@map story
            val key = "${story.id}:${story.places.hashCode()}"
            val name = saved.getString(key, null) ?: runCatching { tripName(WorldMap.get(context), story.places) }.getOrDefault("")
            names[key] = name
            if (name.isEmpty()) story else story.copy(title = "$name, ${story.whenText}")
        }
        // Stories come and go, but a name once found stays useful.
        if (names.any { (key, name) -> saved.getString(key, null) != name }) {
            saved.edit().apply { names.forEach { (key, name) -> putString(key, name) } }.apply()
        }
        return result
    }
}

/** The main town of the trip, or two if the second one has a good third of the photos. Empty far from any town. */
private fun tripName(map: WorldMap, places: List<Pair<Double, Double>>): String {
    val towns = places.mapNotNull { (lat, lon) -> map.mainCityAt(mercatorX(lon), mercatorY(lat))?.name }
        .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }
    val first = towns.firstOrNull() ?: return ""
    val second = towns.getOrNull(1)
    return if (second == null || second.value * 3 < places.size) first.key else "${first.key} и ${second.key}"
}
