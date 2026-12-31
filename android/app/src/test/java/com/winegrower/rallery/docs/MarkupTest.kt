package com.winegrower.rallery.docs

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.charset.Charset

class MarkupTest {
    @Test
    fun guessesTheEncoding() {
        val old = Charset.forName("windows-1251")
        assertEquals("Привет", decode("Привет".toByteArray()))
        assertEquals("Привет", decode("Привет".toByteArray(old)))
        assertEquals("Привет", decode(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "Привет".toByteArray(Charsets.UTF_16LE)))
        val koi = "<?xml version='1.0' encoding=\"koi8-r\"?><p>Привет</p>"
        assertEquals("Привет", withoutTags(decode(koi.toByteArray(Charset.forName("koi8-r")))))
        assertEquals("", decode(ByteArray(0)))
    }

    @Test
    fun leavesTagsOut() {
        val html = "<html><head><title>x</title><style>p{}</style></head><body><h1>Глава&nbsp;1</h1>\n<p>Он &laquo;был&raquo;\n здесь &#8212; <b>т</b>ам &lt;b&gt;</p><!-- нет --><header>Да</header></body></html>"
        assertEquals("Глава 1\nОн «был» здесь — там <b>\nДа", withoutTags(html))
        assertEquals("Текст", withoutTags("<p>Текст</p><binary id='1'>AAAA</binary>"))
    }

    @Test
    fun readsRtf() {
        val rtf = "{\\rtf1\\ansi\\ansicpg1251{\\fonttbl{\\f0 Arial;}}{\\*\\generator Word;}\\f0\\fs24 \\'cf\\'f0\\'e8\\'e2\\'e5\\'f2, \\b world\\b0\\par\n\\uc1\\u1044?\\u1072? \\{1\\}}"
        assertEquals("Привет, world\nДа {1}", rtfText(rtf))
    }
}
