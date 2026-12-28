package com.winegrower.rallery.docs

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Log
import org.apache.poi.hslf.usermodel.HSLFSlideShow
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.hwpf.HWPFDocument
import org.apache.poi.ss.usermodel.WorkbookFactory
import org.apache.poi.xslf.usermodel.XMLSlideShow
import org.apache.poi.xwpf.usermodel.XWPFDocument
import java.io.File
import java.io.FileInputStream
import java.util.zip.ZipFile

object DocumentReader {
    fun readText(file: File): String {
        val ext = file.extension.lowercase()
        return try {
            when (ext) {
                "txt", "md", "csv", "json", "xml", "html", "log", "rtf" -> file.readText()
                "docx" -> readDocx(file)
                "doc" -> FileInputStream(file).use { HWPFDocument(it).documentText }
                "xlsx", "xls" -> readWorkbook(file)
                "pptx" -> readPptx(file)
                "ppt" -> readPpt(file)
                "epub" -> readZipText(file, listOf(".xhtml", ".html", ".htm"))
                "fb2" -> file.readText().replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ")
                "odt", "ods", "odp" -> readZipText(file, listOf("content.xml")).replace(Regex("<[^>]+>"), " ")
                else -> file.readText()
            }
        } catch (e: Throwable) {
            // Errors too: a huge or unusual document must not take the whole app down.
            Log.w("DocumentReader", "Cannot read $ext", e)
            "Не удалось прочитать файл внутри приложения.\n${e.message}\nОткройте его через другое приложение."
        }
    }

    fun pdfPageCount(file: File): Int =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { it.pageCount }
        }

    fun renderPdfPage(file: File, index: Int, width: Int): Bitmap? =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                if (index !in 0 until renderer.pageCount) return null
                renderer.openPage(index).use { page ->
                    val h = (width.toFloat() / page.width * page.height).toInt().coerceAtLeast(1)
                    val bmp = Bitmap.createBitmap(width, h, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(android.graphics.Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp
                }
            }
        }

    private fun readDocx(file: File): String = FileInputStream(file).use { input ->
        XWPFDocument(input).use { doc ->
            doc.paragraphs.joinToString("\n") { it.text }
        }
    }

    private fun readWorkbook(file: File): String = FileInputStream(file).use { input ->
        val wb = if (file.extension.equals("xls", true)) HSSFWorkbook(input) else WorkbookFactory.create(input)
        wb.use { workbook ->
            buildString {
                for (s in 0 until workbook.numberOfSheets) {
                    val sheet = workbook.getSheetAt(s)
                    appendLine("=== ${sheet.sheetName} ===")
                    for (row in sheet) {
                        appendLine(row.joinToString("\t") { it.toString() })
                    }
                }
            }
        }
    }

    private fun readPptx(file: File): String = FileInputStream(file).use { input ->
        XMLSlideShow(input).use { ppt ->
            ppt.slides.mapIndexed { i, slide ->
                val text = slide.shapes.joinToString("\n") { shape ->
                    (shape as? org.apache.poi.xslf.usermodel.XSLFTextShape)?.text.orEmpty()
                }
                "Слайд ${i + 1}\n$text"
            }.joinToString("\n\n")
        }
    }

    private fun readPpt(file: File): String = FileInputStream(file).use { input ->
        HSLFSlideShow(input).use { ppt ->
            ppt.slides.mapIndexed { i, slide ->
                "Слайд ${i + 1}\n${slide.title.orEmpty()}\n${slide.slideNumber}"
            }.joinToString("\n\n")
        }
    }

    private fun readZipText(file: File, suffixes: List<String>): String = ZipFile(file).use { zip ->
        zip.entries().asSequence()
            .filter { entry -> suffixes.any { entry.name.endsWith(it, true) } }
            .joinToString("\n\n") { entry ->
                zip.getInputStream(entry).bufferedReader().readText().replace(Regex("<[^>]+>"), " ")
            }
    }
}
