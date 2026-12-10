package com.pocketai.pocket.ai

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * Extracts plain text from supported documents.
 *
 * DOCX and XLSX are ZIP+XML formats, so basic text extraction needs only the
 * platform XML parser. This replaces Apache POI, which pulled several megabytes
 * of BouncyCastle data into the APK for a feature that only reads text.
 */
class DocumentManager(private val context: Context) {

    init {
        // PDFBox-Android needs its bundled resources registered before parsing.
        PDFBoxResourceLoader.init(context.applicationContext)
    }

    fun extractTextFromUri(uri: Uri): String {
        return try {
            val mimeType = context.contentResolver.getType(uri) ?: ""
            val name = displayName(uri).lowercase()
            val text = context.contentResolver.openInputStream(uri)?.use { input ->
                when {
                    mimeType.contains("pdf", ignoreCase = true) || name.endsWith(".pdf") ->
                        extractFromPdf(input)
                    mimeType.contains("msword", ignoreCase = true) || name.endsWith(".doc") ->
                        "Legacy .doc files are not supported. Save the file as .docx and try again."
                    mimeType.contains("word", ignoreCase = true) || name.endsWith(".docx") ->
                        extractFromDocx(input)
                    mimeType.contains("spreadsheetml", ignoreCase = true) || name.endsWith(".xlsx") ->
                        extractFromXlsx(input)
                    mimeType.contains("ms-excel", ignoreCase = true) || name.endsWith(".xls") ->
                        "Legacy .xls files are not supported. Save the file as .xlsx and try again."
                    mimeType.contains("csv", ignoreCase = true) || name.endsWith(".csv") ||
                        mimeType.contains("text", ignoreCase = true) || name.endsWith(".txt") ->
                        input.bufferedReader().readText()
                    else -> "Unsupported file type: $mimeType"
                }
            } ?: "Could not open file."

            if (text.length > MAX_TEXT_CHARS) {
                text.take(MAX_TEXT_CHARS) + "\n[Document truncated]"
            } else {
                text
            }
        } catch (e: Exception) {
            "Error reading document: ${e.message}"
        }
    }

    /** Some content providers report octet-stream; use the real file name then. */
    private fun displayName(uri: Uri): String {
        return try {
            context.contentResolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
                ?: uri.lastPathSegment.orEmpty()
        } catch (_: Exception) {
            uri.lastPathSegment.orEmpty()
        }
    }

    private fun extractFromPdf(input: InputStream): String {
        return PDDocument.load(input).use { document ->
            PDFTextStripper().getText(document)
        }
    }

    private fun extractFromDocx(input: InputStream): String {
        val text = StringBuilder()
        ZipInputStream(input).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (entry.name == "word/document.xml") {
                    readDocxDocument(zip, text)
                    break
                }
                entry = zip.nextEntry
            }
        }
        return text.toString().ifBlank { "No readable text found in this document." }
    }

    private fun readDocxDocument(input: InputStream, text: StringBuilder) {
        val parser = newParser(input)
        var inText = false
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "t" -> inText = true
                    "tab" -> text.append('\t')
                    "br", "cr" -> text.append('\n')
                }
                XmlPullParser.TEXT -> if (inText) text.append(parser.text)
                XmlPullParser.END_TAG -> when (parser.name) {
                    "t" -> inText = false
                    "p" -> text.append('\n')
                }
            }
            event = parser.next()
        }
    }

    private fun extractFromXlsx(input: InputStream): String {
        val bytes = input.readBytes()
        val sharedStrings = readSharedStrings(bytes)
        val output = StringBuilder()
        var sheetNumber = 0

        ZipInputStream(bytes.inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (entry.name.startsWith("xl/worksheets/sheet") && entry.name.endsWith(".xml")) {
                    sheetNumber++
                    output.append("Sheet ").append(sheetNumber).append('\n')
                    readWorksheet(zip, sharedStrings, output)
                    output.append('\n')
                }
                entry = zip.nextEntry
            }
        }
        return output.toString().ifBlank { "No readable text found in this spreadsheet." }
    }

    private fun readSharedStrings(bytes: ByteArray): List<String> {
        ZipInputStream(bytes.inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (entry.name == "xl/sharedStrings.xml") {
                    return readSharedStringXml(zip)
                }
                entry = zip.nextEntry
            }
        }
        return emptyList()
    }

    private fun readSharedStringXml(input: InputStream): List<String> {
        val strings = mutableListOf<String>()
        val current = StringBuilder()
        val parser = newParser(input)
        var inText = false
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> if (parser.name == "t") inText = true
                XmlPullParser.TEXT -> if (inText) current.append(parser.text)
                XmlPullParser.END_TAG -> when (parser.name) {
                    "t" -> inText = false
                    "si" -> {
                        strings.add(current.toString())
                        current.clear()
                    }
                }
            }
            event = parser.next()
        }
        return strings
    }

    private fun readWorksheet(
        input: InputStream,
        sharedStrings: List<String>,
        output: StringBuilder
    ) {
        val parser = newParser(input)
        val cell = StringBuilder()
        var cellType = ""
        var inValue = false
        var inInlineText = false
        var event = parser.eventType

        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "c" -> cellType = parser.getAttributeValue(null, "t") ?: ""
                    "v" -> inValue = true
                    "t" -> if (cellType == "inlineStr") inInlineText = true
                }
                XmlPullParser.TEXT -> {
                    if (inValue || inInlineText) cell.append(parser.text)
                }
                XmlPullParser.END_TAG -> when (parser.name) {
                    "v" -> {
                        inValue = false
                        if (cellType == "s") {
                            val index = cell.toString().trim().toIntOrNull()
                            cell.clear()
                            sharedStrings.getOrNull(index ?: -1)?.let { cell.append(it) }
                        }
                    }
                    "t" -> inInlineText = false
                    "c" -> {
                        output.append(cell).append('\t')
                        cell.clear()
                    }
                    "row" -> output.append('\n')
                }
            }
            event = parser.next()
        }
    }

    private fun newParser(input: InputStream): XmlPullParser {
        return XmlPullParserFactory.newInstance().newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            setInput(input, null)
        }
    }

    private companion object {
        const val MAX_TEXT_CHARS = 100_000
    }
}
