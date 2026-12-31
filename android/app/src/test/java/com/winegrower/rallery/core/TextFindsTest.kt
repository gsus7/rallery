package com.winegrower.rallery.core

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Test

class TextFindsTest {
    private fun of(text: String, kind: Find.Kind) = findInText(text).filter { it.kind == kind }.map { it.target }

    @Test
    fun findsPhones() {
        for ((text, number) in listOf(
            "Тел.: 8 (912) 345-67-89" to "89123456789",
            "+7 912 345 67 89 Анна" to "+79123456789",
            "Доставка 8-800-555-35-35!" to "88005553535",
            "тел (495) 123-45-67" to "84951234567",
            "79123456789" to "+79123456789",
            "Минск +375 29 123-45-67" to "+375291234567",
        )) assertEquals(text, listOf(number), of(text, Find.Kind.Phone))
    }

    @Test
    fun otherNumbersAreNoPhones() {
        for (text in listOf(
            "ИНН 7825706086", "ФН 9282440300123456", "2019-05-04 12-34-56", "Счёт 40817810099910004312", "519,37 600,00 80,63", "ОГРН 1027700132195",
        )) assertEquals(text, emptyList<String>(), of(text, Find.Kind.Phone))
    }

    @Test
    fun findsLinksAndMail() {
        val text = "Сайт: www.pochta.ru, пишите info@shop.example.com.\nhttps://example.org/a?b=1). почта.рф и Example.com/скидка"
        assertEquals(listOf("https://www.pochta.ru", "https://example.org/a?b=1", "https://почта.рф", "https://Example.com/скидка"), of(text, Find.Kind.Link))
        assertEquals(listOf("info@shop.example.com"), of(text, Find.Kind.Mail))
        for (none in listOf("Масло 82.5", "г.Москва ул.Мира", "файл.txt", "т.е. и т.д.", "a.ruble")) assertEquals(none, emptyList<String>(), of(none, Find.Kind.Link))
    }

    private fun code(text: String): Find {
        val code = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 300, 300, mapOf(com.google.zxing.EncodeHintType.CHARACTER_SET to "UTF-8"))
        val pixels = IntArray(400 * 400) { at ->
            val (x, y) = at % 400 - 50 to at / 400 - 50
            if (x in 0 until 300 && y in 0 until 300 && code[x, y]) 0xFF202020.toInt() else 0xFFE0E0E0.toInt()
        }
        return findInCode(readCodes(pixels, 400, 400).single())
    }

    @Test
    fun readsCodes() {
        assertEquals(Find(Find.Kind.Link, "https://example.org/меню"), code("https://example.org/меню"))
        assertEquals(Find(Find.Kind.Wifi, "Дом, пароль: tulip42", "tulip42"), code("WIFI:T:WPA;S:Дом;P:tulip42;;"))
        assertEquals("+79123456789", code("tel:+79123456789").target)
        assertEquals(Find.Kind.Code, code("t=20230405T1230&s=519.37&fn=9282440300123456").kind)
        assertEquals(Find.Kind.Code, code("intent://scan/#Intent;scheme=x;end").kind)
        assertEquals(emptyList<Any>(), readCodes(IntArray(400 * 400) { -1 }, 400, 400))
    }
}
