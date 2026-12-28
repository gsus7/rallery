package com.winegrower.rallery.core

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** Capture time in milliseconds and latitude with longitude, as written inside a file. */
data class FileDetails(val taken: Long? = null, val place: Pair<Double, Double>? = null)

/** Without this permission the system cuts geotags out of files, even with access to all of them. */
fun canReadPlace(context: Context): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
    context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED

/** An unreadable or empty file simply has no details. */
fun readFileDetails(path: String, kind: String): FileDetails = runCatching {
    if (kind == "video") videoDetails(path) else photoDetails(path)
}.getOrDefault(FileDetails())

private fun photoDetails(path: String): FileDetails {
    val exif = ExifInterface(path)
    val taken = exifTime(exif, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_OFFSET_TIME_ORIGINAL)
        ?: exifTime(exif, ExifInterface.TAG_DATETIME_DIGITIZED, ExifInterface.TAG_OFFSET_TIME_DIGITIZED)
    return FileDetails(taken, exif.latLong?.let { it[0] to it[1] })
}

/** Without an offset the camera clock is taken as local time here, so the photo keeps the day it shows. */
private fun exifTime(exif: ExifInterface, tag: String, offsetTag: String): Long? {
    val text = exif.getAttribute(tag) ?: return null
    val offset = exif.getAttribute(offsetTag)?.trim()?.takeIf { it.matches(Regex("[+-]\\d\\d:\\d\\d")) }
    return runCatching {
        SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).apply {
            timeZone = if (offset != null) TimeZone.getTimeZone("GMT$offset") else TimeZone.getDefault()
        }.parse(text)?.time
    }.getOrNull()
}

/** The system reads the date of videos itself; only the place, written like "+55.7500+037.6100/", is missing. */
private fun videoDetails(path: String): FileDetails {
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(path)
        val text = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION).orEmpty()
        val parts = Regex("([+-]\\d+(?:\\.\\d+)?)([+-]\\d+(?:\\.\\d+)?)").find(text)?.groupValues
        return FileDetails(place = parts?.let { it[1].toDouble() to it[2].toDouble() })
    } finally {
        retriever.release()
    }
}
