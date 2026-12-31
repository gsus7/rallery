package com.winegrower.rallery.core

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class NameDateTest {
    private val zone = ZoneId.of("Europe/Moscow")
    private fun ms(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
    private val copied = ms("2024-01-10T09:00:00")
    private fun check(name: String, expected: String?) = assertEquals(name, expected?.let(::ms), dateFromName(name, copied, zone))

    @Test
    fun readsDateWithTime() {
        for (name in listOf(
            "IMG_20190504_123456.jpg", "20190504_123456.jpg", "20190504123456.jpg", "VID_20190504_123456789.mp4",
            "Screenshot_2019-05-04-12-34-56-123_com.app.png", "Screenshot_20190504-123456_App.jpg",
            "photo_2019-05-04_12-34-56.jpg", "2019-05-04 12.34.56.jpg", "signal-2019-05-04-123456.jpg",
            "WhatsApp Image 2019-05-04 at 12.34.56.jpeg", "WhatsApp Image 2019-05-04 at 12.34.56 PM.jpeg",
        )) check(name, "2019-05-04T12:34:56")
        check("WhatsApp Image 2019-05-04 at 1.34.56 PM (2).jpeg", "2019-05-04T13:34:56")
        check("PXL_20210102_030405678.jpg", "2021-01-02T06:04:05")
        assertEquals(1_556_960_000_000, dateFromName("FB_IMG_1556960000000.jpg", copied, zone))
    }

    @Test
    fun readsDateOnly() {
        check("IMG-20190504-WA0001.jpg", "2019-05-04T12:00:01")
        check("VID-20190504-WA0012.mp4", "2019-05-04T12:00:12")
        check("IMG-20240110-WA0003.jpg", "2024-01-10T09:00:00")
        check("20190504_996199.jpg", "2019-05-04T12:00:00")
        for (name in listOf("04.05.2019.jpg", "Дача 4-5-2019 (3).jpg", "4 мая 2019.jpg", "Праздник, 04_мая_2019 г.jpg")) check(name, "2019-05-04T12:00:00")
        check("31 декабря 2018.jpg", "2018-12-31T12:00:00")
    }

    @Test
    fun readsOtherWaysToWriteTheTime() {
        for (name in listOf("04.05.2019 12.34.56.jpg", "04-05-2019_12-34-56.png", "190504_123456.jpg")) check(name, "2019-05-04T12:34:56")
        for (name in listOf("1556960000000.jpg", "IMG_1556960000000.jpg")) assertEquals(name, 1_556_960_000_000, dateFromName(name, copied, zone))
    }

    @Test
    fun aFolderCanTellTheDay() {
        val dates = NameDates(zone)
        fun of(path: String) = dates.of(path, path.substringAfterLast('/'), copied)
        assertEquals(ms("2019-05-04T12:00:00"), of("/sdcard/Pictures/2019-05-04 Дача/DSC_0001.jpg"))
        assertEquals(ms("2018-01-02T03:04:05"), of("/sdcard/Pictures/2019-05-04 Дача/20180102_030405.jpg"))
        for (path in listOf("/sdcard/Backup 2019-05-04/DSC_1.jpg", "/sdcard/DCIM/100CANON/DSC_1.jpg", "/sdcard/2030-01-01/DSC_1.jpg")) assertEquals(null, of(path))
    }

    @Test
    fun hintsAtTheMonth() {
        val today = LocalDate.of(2024, 1, 10)
        for ((path, text) in listOf(
            "/storage/emulated/0/Pictures/Отпуск июль 2019/DSC_0001.jpg" to "июль 2019",
            "/storage/emulated/0/2019/05/DSC_0001.jpg" to "май 2019",
            "/storage/emulated/0/Лето 2018/DSC_0001.jpg" to "лето 2018",
            "/storage/1234-2021/Фото/2017/DSC_2001.jpg" to "2017 год",
            "/storage/emulated/0/DCIM/мама март 2020.jpg" to "март 2020",
            "/storage/emulated/0/DCIM/DSC_2001.jpg" to null,
            "/storage/emulated/0/Планы 2031/a.jpg" to null,
        )) assertEquals(path, text, dateHint(path, today)?.text)
    }

    @Test
    fun severalPhotosKeepTheirOrder() {
        assertEquals(listOf(5000L, 7000L, 6000L), shiftedDates(listOf(10, 90, 30), 5000, keepGaps = false))
        assertEquals(listOf(5000L, 5080L, 5020L), shiftedDates(listOf(10, 90, 30), 5000, keepGaps = true))
    }

    @Test
    fun ignoresOtherNumbers() {
        for (name in listOf(
            "DSC_0001.jpg", "20191304.jpg", "IMG_20190230_120000.jpg", "120190504.jpg", "201905041.jpg",
            "5210987654321012345_y.jpg", "IMG-20260504-WA0001.jpg", "9956960000000.jpg", "1.2.3.2019.jpg", "32.05.2019.jpg", "194504_123456.jpg", "123456_123456.jpg", "19050504.jpg", "",
        )) check(name, null)
    }
}
