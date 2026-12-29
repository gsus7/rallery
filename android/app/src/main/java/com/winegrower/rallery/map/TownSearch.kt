package com.winegrower.rallery.map

import org.json.JSONArray
import org.json.JSONObject

private val MONTHS = setOf(
    "январь", "февраль", "март", "апрель", "май", "июнь", "июль", "август", "сентябрь", "октябрь", "ноябрь", "декабрь",
)

/**
 * Ways to read a search as a town and other words: "Сочи 2023" is a town "Сочи 2023", or "Сочи" and "2023",
 * or "2023" and "Сочи". Readings that cannot be a town are left out.
 */
fun townReadings(query: String): List<Pair<String, String>> {
    val words = query.split(' ', ',', '\n', '\t').filter { it.isNotEmpty() }
    val readings = ArrayList<Pair<String, String>>()
    fun add(town: List<String>, rest: List<String>) {
        val name = town.joinToString(" ")
        // Two letters would bring up half of the world, and "май" is not Майкоп.
        if (name.count { it.isLetter() } < 3 || name.any { it.isDigit() } || town.any { it.lowercase() in MONTHS }) return
        readings.add(name to rest.joinToString(" "))
    }
    add(words, emptyList())
    if (words.size > 6) return readings
    for (i in 1 until words.size) {
        add(words.take(i), words.drop(i))
        add(words.drop(i), words.take(i))
    }
    return readings
}

/** The readings of a search as JSON for the core; [find] gives towns of that name and how far they reach. */
fun townQueries(query: String, find: (String) -> List<Pair<City, Double>>): String {
    val result = JSONArray()
    for ((name, rest) in townReadings(query)) {
        val places = JSONArray()
        for ((city, km) in find(name)) places.put(JSONArray().put(city.lat).put(city.lon).put(km))
        if (places.length() > 0) result.put(JSONObject().put("rest", rest).put("places", places))
    }
    return result.toString()
}
