package com.winegrower.rallery.core

import android.content.Context
import android.graphics.drawable.BitmapDrawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Size
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.decode.ImageSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.Options
import coil.size.Precision
import coil.size.Scale
import kotlinx.coroutines.runInterruptible
import okio.Buffer
import okio.Path.Companion.toOkioPath
import java.io.File
import java.io.IOException

private const val THUMB_PX = 384
private const val DETAIL_PX = 4096

/** Coil model for a small preview, served from the system thumbnail cache when possible. */
data class MediaThumb(val uri: String, val path: String, val mime: String)

class MediaThumbFetcher(private val data: MediaThumb, private val options: Options) : Fetcher {
    override suspend fun fetch(): FetchResult {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && data.uri.startsWith("content://")) {
            try {
                val bitmap = runInterruptible {
                    options.context.contentResolver.loadThumbnail(Uri.parse(data.uri), Size(THUMB_PX, THUMB_PX), null)
                }
                // Not flagged as sampled: a system thumbnail may be smaller than THUMB_PX, and Coil
                // would then reject the cached copy and fetch it again every time.
                return DrawableResult(BitmapDrawable(options.context.resources, bitmap), false, DataSource.DISK)
            } catch (e: IOException) {
                if (data.mime.startsWith("audio/")) throw e
                // No system thumbnail: decode the original below.
            }
        }
        if (data.mime.startsWith("audio/")) {
            val cover = runInterruptible { embeddedCover(data.path) } ?: throw IOException("No cover")
            return SourceResult(ImageSource(Buffer().write(cover), options.context), null, DataSource.DISK)
        }
        return SourceResult(ImageSource(File(data.path).toOkioPath()), data.mime, DataSource.DISK)
    }

    class Factory : Fetcher.Factory<MediaThumb> {
        override fun create(data: MediaThumb, options: Options, imageLoader: ImageLoader): Fetcher =
            MediaThumbFetcher(data, options)
    }
}

private fun embeddedCover(path: String): ByteArray? {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(path)
        retriever.embeddedPicture
    } catch (e: RuntimeException) {
        null
    } finally {
        retriever.release()
    }
}

/** Files from other apps may have no path, only a content address. */
private fun MediaItem.source(): Any = if (path.isEmpty()) Uri.parse(uri) else File(path)

private fun MediaItem.thumbKey() = "thumb:$id:$mtime"

fun thumbRequest(context: Context, item: MediaItem): ImageRequest = ImageRequest.Builder(context)
    .data(MediaThumb(item.uri, item.path, item.mime))
    .memoryCacheKey(item.thumbKey())
    .size(THUMB_PX)
    .scale(Scale.FILL)
    .precision(Precision.INEXACT)
    .build()

/** Full-screen image; shows the cached thumbnail until the original is decoded. */
fun fullRequest(context: Context, item: MediaItem): ImageRequest = ImageRequest.Builder(context)
    .data(item.source())
    .placeholderMemoryCacheKey(item.thumbKey())
    .crossfade(false)
    // Only here: thumbnails in the grid stay still.
    .decoderFactory(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) ImageDecoderDecoder.Factory() else GifDecoder.Factory())
    .build()

/** Sharper version for zooming. The size is a power-of-two fraction, so decoding never needs the whole original. */
fun detailRequest(context: Context, item: MediaItem): ImageRequest {
    val longest = maxOf(item.width, item.height)
    var size = if (longest > 0) longest else DETAIL_PX
    while (size > DETAIL_PX) size = (size + 1) / 2
    return ImageRequest.Builder(context)
        .data(item.source())
        .size(size)
        .scale(Scale.FIT)
        .precision(Precision.INEXACT)
        .memoryCachePolicy(CachePolicy.DISABLED)
        .crossfade(false)
        .build()
}
