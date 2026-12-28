package com.winegrower.rallery.ui

import android.app.WallpaperManager
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.content.FileProvider
import androidx.print.PrintHelper
import com.winegrower.rallery.core.MediaItem
import java.io.File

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

    fun openWith(context: Context, item: MediaItem) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uriFor(context, item), item.mime.ifBlank { "*/*" })
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Открыть через"))
    }

    fun setWallpaper(context: Context, item: MediaItem) {
        val bmp = BitmapFactory.decodeFile(item.path) ?: return
        WallpaperManager.getInstance(context).setBitmap(bmp)
    }

    fun setContactPhoto(context: Context, item: MediaItem) {
        val intent = Intent(Intent.ACTION_ATTACH_DATA).apply {
            setDataAndType(uriFor(context, item), "image/*")
            putExtra("mimeType", "image/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Фото контакта"))
    }

    fun printImage(context: Context, item: MediaItem) {
        val helper = PrintHelper(context)
        helper.scaleMode = PrintHelper.SCALE_MODE_FIT
        val bmp = BitmapFactory.decodeFile(item.path) ?: return
        helper.printBitmap(item.name, bmp)
    }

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
