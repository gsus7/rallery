package com.winegrower.rallery.docs

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.hslf.usermodel.HSLFSlideShow
import org.apache.poi.hslf.usermodel.HSLFTextShape
import org.apache.poi.hwpf.HWPFDocument
import org.apache.poi.ss.usermodel.Cell
import org.apache.poi.ss.usermodel.CellType
import org.apache.poi.ss.usermodel.DataFormatter
import org.apache.poi.ss.usermodel.DateUtil
import org.apache.poi.ss.usermodel.WorkbookFactory
import org.apache.poi.xslf.usermodel.XMLSlideShow
import org.apache.poi.xslf.usermodel.XSLFTable
import org.apache.poi.xslf.usermodel.XSLFTextShape
import org.apache.poi.xwpf.usermodel.IBodyElement
import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.apache.poi.xwpf.usermodel.XWPFParagraph
import org.apache.poi.xwpf.usermodel.XWPFTable
import java.io.File
import java.io.FileInputStream
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.ZipFile

object DocumentReader {
    /** Fewer letters on a page than this: it must be a picture. */
    private const val FEW_LETTERS = 10
    private const val MAX_SCANS = 30
    /** Enough for small print on an A4 page. */
    private const val SCAN_WIDTH = 1700
    private const val MAX_LETTERS = 3_000_000
    /** Larger files would take too much memory for something that nobody asked for. */
    private const val MAX_SIZE = 15L * 1024 * 1024

    fun isPdf(name: String) = name.endsWith(".pdf", true)

    /** The kinds that are read like a book rather than looked up like a table. */
    fun isProse(name: String) = name.substringAfterLast('.').lowercase() in setOf("txt", "md", "rtf", "doc", "docx", "odt", "epub", "fb2", "html", "htm")

    fun readBook(file: File): Book = try {
        read(file)
    } catch (e: Throwable) {
        // Errors too: a huge or unusual document must not take the whole app down.
        Log.w("DocumentReader", "Cannot read ${file.extension}", e)
        Book("Не удалось прочитать файл внутри приложения.\n${e.message}\nОткройте его через другое приложение.")
    }

    /**
     * The text to search in, page by page; formats without pages give one. What cannot be read is empty.
     * [scan] reads pages that are pictures, [onPage] is called before every page and may wait.
     */
    suspend fun pages(context: Context, file: File, scan: (suspend (Bitmap) -> String)?, onPage: suspend (index: Int, count: Int) -> Unit): List<String> =
        withContext(Dispatchers.IO) {
            try {
                if (isPdf(file.name)) pdfPages(context, file, scan, onPage) else listOf(if (file.length() > MAX_SIZE) "" else read(file).text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w("DocumentReader", "No text in ${file.extension}: $e")
                emptyList()
            }
        }

    private suspend fun pdfPages(context: Context, file: File, scan: (suspend (Bitmap) -> String)?, onPage: suspend (Int, Int) -> Unit): List<String> {
        val pages = mutableListOf<String>()
        var drawn: PdfPages? = null
        try {
            PdfText(context, file).use { pdf ->
                var letters = 0
                var scans = 0
                for (index in 0 until pdf.count) {
                    onPage(index, pdf.count)
                    var text = try {
                        pdf.page(index).text
                    } catch (e: Throwable) {
                        Log.w("DocumentReader", "Cannot read a page: $e")
                        ""
                    }
                    if (scan != null && scans < MAX_SCANS && text.count { it.isLetter() } < FEW_LETTERS) {
                        scans++
                        val from = drawn ?: PdfPages.open(file).also { drawn = it }
                        from.draw(index, SCAN_WIDTH)?.let { picture ->
                            val read = scan(picture)
                            picture.recycle()
                            if (read.length > text.length) text = read
                        }
                    }
                    pages += text
                    letters += text.length
                    if (letters > MAX_LETTERS) break
                }
            }
        } finally {
            drawn?.close()
        }
        return pages
    }

    private fun read(file: File): Book = when (file.extension.lowercase()) {
        "docx" -> bookOf(readDocx(file), tidy = false).let { if (it.headings.isEmpty()) guessChapters(it.text) else it }
        "epub" -> readZip(file) { names, zip -> epubBook(names, zip) }
        "odt" -> readZip(file) { _, zip -> bookFromTags(zip("content.xml").orEmpty()) }
        "fb2", "html", "htm" -> bookFromTags(decode(file.readBytes()))
        "txt", "md", "doc", "rtf" -> guessChapters(readPlain(file), markdown = file.extension.equals("md", true))
        else -> Book(readPlain(file))
    }

    private fun readPlain(file: File): String = when (file.extension.lowercase()) {
        "doc" -> FileInputStream(file).use { input -> HWPFDocument(input).use { it.documentText.replace('\r', '\n').replace('\u0007', '\t') } }
        "xlsx", "xls" -> readWorkbook(file)
        "pptx" -> readPptx(file)
        "ppt" -> readPpt(file)
        "rtf" -> rtfText(String(file.readBytes(), Charsets.ISO_8859_1))
        "ods", "odp" -> readZip(file) { _, zip -> withoutTags(zip("content.xml").orEmpty()) }
        else -> decode(file.readBytes())
    }

    private fun readDocx(file: File): String = FileInputStream(file).use { input ->
        XWPFDocument(input).use { doc -> doc.bodyElements.joinToString("\n", transform = ::docxText) }
    }

    private val HEADING_STYLE = Regex("heading (\\d)", RegexOption.IGNORE_CASE)

    private fun docxText(element: IBodyElement): String = when (element) {
        is XWPFParagraph -> {
            // The number of a style depends on the language of Word, its name does not.
            val style = element.styleID?.let { element.document.styles?.getStyle(it)?.name }
            val level = style?.let { HEADING_STYLE.matchEntire(it) }?.groupValues?.get(1)?.toInt()
            val text = element.text.withoutMarks()
            if (level == null || text.isBlank()) text else marked(text, level).trimEnd('\n')
        }
        is XWPFTable -> element.rows.joinToString("\n") { row -> row.tableCells.joinToString("\t") { it.text } }
        else -> ""
    }

    private fun readWorkbook(file: File): String = FileInputStream(file).use { input ->
        val wb = if (file.extension.equals("xls", true)) HSSFWorkbook(input) else WorkbookFactory.create(input)
        wb.use { workbook ->
            val format = DataFormatter(Locale("ru"))
            // Shows the results that the file keeps, not the formulas.
            format.setUseCachedValuesForFormulaCells(true)
            buildString {
                for (sheet in workbook) {
                    appendLine("=== ${sheet.sheetName} ===")
                    for (row in sheet) appendLine(row.joinToString("\t") { dateIn(it) ?: format.formatCellValue(it) })
                }
            }
        }
    }

    /** The usual date format of Excel is month first, whatever the language of the phone. */
    private fun dateIn(cell: Cell): String? {
        val type = if (cell.cellType == CellType.FORMULA) cell.cachedFormulaResultType else cell.cellType
        if (type != CellType.NUMERIC || !DateUtil.isCellDateFormatted(cell)) return null
        val date = cell.localDateTimeCellValue ?: return null
        // A time of day without a date is a part of the day zero.
        val pattern = if (cell.numericCellValue < 1) "HH:mm" else if (date.toLocalTime() == LocalTime.MIDNIGHT) "dd.MM.yyyy" else "dd.MM.yyyy HH:mm"
        return DateTimeFormatter.ofPattern(pattern).format(date)
    }

    private fun slides(texts: List<List<String>>) =
        texts.mapIndexed { i, shapes -> "Слайд ${i + 1}\n${shapes.filter { it.isNotBlank() }.joinToString("\n")}" }.joinToString("\n\n")

    private fun readPptx(file: File): String = FileInputStream(file).use { input ->
        XMLSlideShow(input).use { ppt ->
            slides(
                ppt.slides.map { slide ->
                    slide.shapes.map { shape ->
                        when (shape) {
                            is XSLFTextShape -> shape.text
                            is XSLFTable -> shape.rows.joinToString("\n") { row -> row.cells.joinToString("\t") { it.text } }
                            else -> ""
                        }
                    }
                },
            )
        }
    }

    private fun readPpt(file: File): String = FileInputStream(file).use { input ->
        HSLFSlideShow(input).use { ppt -> slides(ppt.slides.map { slide -> slide.shapes.map { (it as? HSLFTextShape)?.text.orEmpty() } }) }
    }

    private fun <T> readZip(file: File, work: (names: List<String>, read: (String) -> String?) -> T): T = ZipFile(file).use { zip ->
        work(zip.entries().asSequence().map { it.name }.toList()) { name -> zip.getEntry(name)?.let { decode(zip.getInputStream(it).use { input -> input.readBytes() }) } }
    }
}
