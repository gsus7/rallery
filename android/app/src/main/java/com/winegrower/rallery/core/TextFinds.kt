package com.winegrower.rallery.core

import android.graphics.Bitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.Result
import com.google.zxing.client.result.EmailAddressParsedResult
import com.google.zxing.client.result.ResultParser
import com.google.zxing.client.result.TelParsedResult
import com.google.zxing.client.result.URIParsedResult
import com.google.zxing.client.result.WifiParsedResult
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.multi.qrcode.QRCodeMultiReader
import com.winegrower.rallery.editor.MediaEditor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Something in a photo that can be used: [target] is what to call, open, write to or copy. */
data class Find(val kind: Kind, val label: String, val target: String = label) {
    enum class Kind { Phone, Link, Mail, Wifi, Code }
}

private val MAIL = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,}""")
private val LINK = Regex(
    """(?<![\p{L}\d@.-])(?:https?://[^\s<>"«»]+|(?:[\p{L}\d-]+\.)+""" +
        """(?:ru|рф|com|org|net|by|ua|kz|su|info|me|io|online|shop|site|store|app|dev|gov|edu|eu|tv|cc)(?![\p{L}\d-]|\.\p{L})(?:[/?][^\s<>"«»]*)?)""",
    RegexOption.IGNORE_CASE,
)
private val WEB = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
private val PHONE = Regex("""(?<![\d.,№#-])\+?\d(?:[ ()–-]{0,3}\d){9,14}(?![\d%]|[.,]\d)""")

/** Phone numbers, links and addresses in [text], in the order they stand there. */
fun findInText(text: String): List<Find> {
    val found = mutableListOf<Pair<Int, Find>>()
    val mails = MAIL.findAll(text).toList()
    for (mail in mails) found += mail.range.first to Find(Find.Kind.Mail, mail.value)
    for (link in LINK.findAll(text)) {
        if (mails.any { link.range.first in it.range }) continue
        val value = link.value.trimEnd('.', ',', ';', ':', '!', '?', ')', '\'')
        val target = if (value.contains("://")) value else "https://$value"
        found += link.range.first to Find(Find.Kind.Link, value, target)
    }
    for (phone in PHONE.findAll(text)) {
        val digits = phone.value.filter(Char::isDigit)
        val formatted = phone.value.any { it == '(' || it == '-' || it == '–' }
        val number = when {
            phone.value.startsWith('+') -> "+$digits"
            // Numbers of tax payers, accounts and receipts have ten digits and more as well.
            digits.length == 11 && digits[0] in "78" && digits[1] in "34589" -> if (digits[0] == '7') "+$digits" else digits
            digits.length == 10 && formatted && digits[0] in "34589" -> "8$digits"
            else -> continue
        }
        found += phone.range.first to Find(Find.Kind.Phone, phone.value.trim(), number)
    }
    return found.sortedBy { it.first }.map { it.second }.distinctBy { it.kind to it.target.lowercase() }
}

/** What a code says, as something to use. */
fun findInCode(result: Result): Find = when (val parsed = ResultParser.parseResult(result)) {
    // Only what a browser opens: another scheme could start any app.
    is URIParsedResult -> if (WEB.matches(parsed.uri)) Find(Find.Kind.Link, parsed.uri) else Find(Find.Kind.Code, result.text)
    is TelParsedResult -> Find(Find.Kind.Phone, parsed.number, parsed.number.filter { it.isDigit() || it == '+' })
    is EmailAddressParsedResult -> parsed.tos?.firstOrNull()?.let { Find(Find.Kind.Mail, it) } ?: Find(Find.Kind.Code, result.text)
    is WifiParsedResult ->
        if (parsed.password.isNullOrEmpty()) Find(Find.Kind.Wifi, "${parsed.ssid}, без пароля", parsed.ssid) else Find(Find.Kind.Wifi, "${parsed.ssid}, пароль: ${parsed.password}", parsed.password)
    // The parser takes no links with Russian letters.
    else -> Find(if (WEB.matches(result.text)) Find.Kind.Link else Find.Kind.Code, result.text)
}

/** The QR codes and similar ones in a picture. */
fun readCodes(pixels: IntArray, width: Int, height: Int): List<Result> {
    val hints = mapOf(
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE, BarcodeFormat.DATA_MATRIX, BarcodeFormat.AZTEC),
    )
    val source = RGBLuminanceSource(width, height, pixels)
    // The first way copes with shadows, the second one with coarse print.
    for (picture in listOf(BinaryBitmap(HybridBinarizer(source)), BinaryBitmap(GlobalHistogramBinarizer(source)))) {
        try {
            return QRCodeMultiReader().decodeMultiple(picture, hints).distinctBy { it.text }
        } catch (e: NotFoundException) {
            // Perhaps another kind of code.
        }
        try {
            return listOf(MultiFormatReader().decode(picture, hints))
        } catch (e: ReaderException) {
            continue
        }
    }
    return emptyList()
}

suspend fun readCodes(path: String): List<Find> = withContext(Dispatchers.Default) {
    // A code in a large photo may be small, but a blurred one is only read when shrunk.
    for (side in listOf(2400, 1000)) {
        val photo: Bitmap = MediaEditor.load(path, side) ?: return@withContext emptyList()
        val pixels = IntArray(photo.width * photo.height)
        photo.getPixels(pixels, 0, photo.width, 0, 0, photo.width, photo.height)
        val (width, height) = photo.width to photo.height
        photo.recycle()
        val found = readCodes(pixels, width, height)
        if (found.isNotEmpty()) return@withContext found.map(::findInCode)
    }
    emptyList()
}
