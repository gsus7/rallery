package com.winegrower.rallery.editor

import android.util.Log
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

/** Carries the capture date, place and camera over to an edited copy, so it stays next to the original. */
object CaptureInfo {
    private const val TAG = "CaptureInfo"
    private const val MINUTE = 60_000L
    private const val MAX_OFFSET = 14 * 60 * MINUTE
    private const val SECONDS_1904_TO_1970 = 2_082_844_800L

    // Orientation, size and thumbnail are left out: they describe the original pixels.
    private val PHOTO_TAGS = listOf(
        ExifInterface.TAG_DATETIME,
        ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_OFFSET_TIME,
        ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
        ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
        ExifInterface.TAG_SUBSEC_TIME,
        ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
        ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,
        ExifInterface.TAG_GPS_LATITUDE,
        ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_ALTITUDE,
        ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_DATESTAMP,
        ExifInterface.TAG_GPS_TIMESTAMP,
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MODEL,
        ExifInterface.TAG_LENS_MAKE,
        ExifInterface.TAG_LENS_MODEL,
        ExifInterface.TAG_EXPOSURE_TIME,
        ExifInterface.TAG_F_NUMBER,
        ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
        ExifInterface.TAG_FOCAL_LENGTH,
        ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
        ExifInterface.TAG_FLASH,
        ExifInterface.TAG_ARTIST,
        ExifInterface.TAG_COPYRIGHT,
    )

    /** [taken] is the moment the library shows for the original. */
    fun copyPhoto(original: File, copy: File, taken: Long) {
        val dated = try {
            val from = ExifInterface(original)
            val to = ExifInterface(copy)
            for (tag in PHOTO_TAGS) from.getAttribute(tag)?.let { to.setAttribute(tag, it) }
            val date = from.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.let(::wallClock)
            if (date != null && from.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL) == null) {
                // Without an offset Android ignores a date that is far from the file's own time.
                to.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, offset(date, taken))
            }
            to.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            to.saveAttributes()
            date != null
        } catch (e: Exception) {
            // The edit itself is saved; only the details are lost.
            Log.w(TAG, "Capture details were not copied", e)
            false
        }
        if (!dated) copyFileTime(original, copy)
    }

    /** Writes the date into the photo itself, without touching the picture; false if this kind of file cannot hold it. */
    fun writeDate(file: File, taken: Long): Boolean = try {
        val time = file.lastModified()
        val zone = TimeZone.getDefault()
        val text = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).apply { timeZone = zone }.format(taken)
        ExifInterface(file).run {
            for (tag in listOf(ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED)) setAttribute(tag, text)
            val offset = offset(taken + zone.getOffset(taken), taken)
            for (tag in listOf(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, ExifInterface.TAG_OFFSET_TIME_DIGITIZED)) setAttribute(tag, offset)
            saveAttributes()
        }
        file.setLastModified(time)
        true
    } catch (e: Exception) {
        Log.w(TAG, "The date was not written", e)
        false
    }

    /** A trimmed video is stamped with the current time; puts [taken] into its header instead. */
    fun copyVideo(original: File, copy: File, taken: Long) {
        try {
            RandomAccessFile(copy, "rw").use { file ->
                val moov = findBox(file, "moov", 0, file.length()) ?: return@use
                val mvhd = findBox(file, "mvhd", moov.first, moov.second) ?: return@use
                file.seek(mvhd.first)
                val wide = file.readInt() ushr 24 == 1
                val seconds = taken / 1000 + SECONDS_1904_TO_1970
                if (wide) file.writeLong(seconds) else file.writeInt(seconds.toInt())
            }
        } catch (e: Exception) {
            Log.w(TAG, "Capture date was not copied", e)
        }
        copyFileTime(original, copy)
    }

    private fun copyFileTime(original: File, copy: File) {
        val time = original.lastModified()
        if (time > 0) copy.setLastModified(time)
    }

    private fun wallClock(text: String): Long? = runCatching {
        SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
            isLenient = false
        }.parse(text)?.time
    }.getOrNull()

    /** Offset that makes the camera clock match [taken], or the phone's own one if they are unrelated. */
    private fun offset(wallClock: Long, taken: Long): String {
        var shift = wallClock - taken
        if (abs(shift) > MAX_OFFSET) shift = TimeZone.getDefault().getOffset(wallClock).toLong()
        val quarters = Math.round(shift / (15.0 * MINUTE))
        val minutes = abs(quarters) * 15
        return String.format(Locale.US, "%s%02d:%02d", if (quarters < 0) "-" else "+", minutes / 60, minutes % 60)
    }

    /** Start and end of the contents of the first box called [name] between [from] and [to]. */
    private fun findBox(file: RandomAccessFile, name: String, from: Long, to: Long): Pair<Long, Long>? {
        var at = from
        while (at + 8 <= to) {
            file.seek(at)
            var size = file.readInt().toLong() and 0xFFFFFFFFL
            val type = ByteArray(4).also { file.readFully(it) }.toString(Charsets.ISO_8859_1)
            var header = 8L
            if (size == 1L) {
                size = file.readLong()
                header = 16L
            } else if (size == 0L) {
                size = to - at
            }
            if (size < header || at + size > to) return null
            if (type == name) return (at + header) to (at + size)
            at += size
        }
        return null
    }
}
