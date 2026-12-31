package com.winegrower.rallery.ui

import android.app.WallpaperManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.content.FileProvider
import androidx.print.PrintHelper
import com.winegrower.rallery.core.Find
import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.editor.MediaEditor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private const val MAX_PHOTO_PX = 4096

object MediaActions {
    fun uriFor(context: Context, item: MediaItem): Uri {
        if (item.uri.startsWith("content://")) return Uri.parse(item.uri)
        return FileProvider.getUriForFile(context, "${context.packageName}.files", File(item.path))
    }

    fun share(context: Context, items: List<MediaItem>) {
        if (items.isEmpty()) return
        val uris = ArrayList(items.map { uriFor(context, it) })
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = items[0].mime.ifBlank { "*/*" }
                putExtra(Intent.EXTRA_STREAM, uris[0])
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "*/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            }
        }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // Read access is granted only to the files listed in the clip.
        intent.clipData = ClipData.newUri(context.contentResolver, "rallery", uris[0]).apply {
            uris.drop(1).forEach { addItem(ClipData.Item(it)) }
        }
        context.startActivity(Intent.createChooser(intent, "Поделиться"))
    }

    fun shareFile(context: Context, file: File, mime: String) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newUri(context.contentResolver, "rallery", uri)
        }
        context.startActivity(Intent.createChooser(intent, "Поделиться"))
    }

    /** Opens what was found in a photo; the dialler only shows the number. False if there is nothing to do or no app for it. */
    fun use(context: Context, find: Find): Boolean {
        val intent = when (find.kind) {
            Find.Kind.Phone -> Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", find.target, null))
            Find.Kind.Link -> Intent(Intent.ACTION_VIEW, Uri.parse(find.target))
            Find.Kind.Mail -> Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", find.target, null))
            Find.Kind.Wifi, Find.Kind.Code -> return false
        }
        return try {
            context.startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            false
        }
    }

    fun openWith(context: Context, item: MediaItem) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uriFor(context, item), item.mime.ifBlank { "*/*" })
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Открыть через"))
    }

    suspend fun setWallpaper(context: Context, item: MediaItem) {
        val bitmap = loadPhoto(item)
        withContext(Dispatchers.IO) { WallpaperManager.getInstance(context).setBitmap(bitmap) }
    }

    fun setContactPhoto(context: Context, item: MediaItem) {
        val intent = Intent(Intent.ACTION_ATTACH_DATA).apply {
            setDataAndType(uriFor(context, item), "image/*")
            putExtra("mimeType", "image/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Фото контакта"))
    }

    suspend fun printImage(context: Context, item: MediaItem) {
        val bitmap = loadPhoto(item)
        val helper = PrintHelper(context)
        helper.scaleMode = PrintHelper.SCALE_MODE_FIT
        helper.printBitmap(item.name, bitmap)
    }

    /** Large enough for a screen or a sheet of paper, small enough not to run out of memory. */
    private suspend fun loadPhoto(item: MediaItem): Bitmap =
        checkNotNull(MediaEditor.load(item.path, MAX_PHOTO_PX)) { "Не удалось открыть фото" }

    fun printText(context: Context, title: String, text: String) {
        val web = WebView(context)
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                val mgr = context.getSystemService(Context.PRINT_SERVICE) as PrintManager
                mgr.print(title, web.createPrintDocumentAdapter(title), PrintAttributes.Builder().build())
            }
        }
        web.loadDataWithBaseURL(null, "<pre>${text.replace("<", "&lt;")}</pre>", "text/html", "utf-8", null)
    }
}
