package com.winegrower.rallery.map

import org.junit.Assert.assertEquals
import org.junit.Test

class TownSearchTest {
    @Test
    fun splitsTownFromOtherWords() {
        assertEquals(listOf("Сочи" to ""), townReadings(" Сочи "))
        assertEquals(listOf("Сочи" to "2023"), townReadings("Сочи 2023"))
        assertEquals(listOf("Сочи" to "2023"), townReadings("2023 Сочи"))
        assertEquals(listOf("Сочи" to "апрель 2023"), townReadings("Сочи, апрель 2023"))
        assertEquals(
            listOf("Нижний Новгород" to "", "Нижний" to "Новгород", "Новгород" to "Нижний"),
            townReadings("Нижний Новгород"),
        )
    }

    @Test
    fun leavesOutWhatIsNotATown() {
        for (query in listOf("", "Со", "2023", "05.04.2023", "май", "Май 2023", "IMG_2023")) {
            assertEquals(query, emptyList<Pair<String, String>>(), townReadings(query))
        }
    }
}
