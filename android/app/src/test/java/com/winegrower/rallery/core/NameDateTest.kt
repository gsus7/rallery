package com.winegrower.rallery.core

import org.junit.Assert.assertEquals
import org.junit.Test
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
    }

    @Test
    fun ignoresOtherNumbers() {
        for (name in listOf(
            "DSC_0001.jpg", "20191304.jpg", "IMG_20190230_120000.jpg", "120190504.jpg", "201905041.jpg",
            "5210987654321012345_y.jpg", "IMG-20260504-WA0001.jpg", "1556960000000.jpg", "19050504.jpg", "",
        )) check(name, null)
    }
}
