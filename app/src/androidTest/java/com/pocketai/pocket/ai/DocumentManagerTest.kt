package com.pocketai.pocket.ai

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * On-device tests for the lightweight DOCX/XLSX parsers and PdfBox. These
 * replace the Apache POI implementation, so extraction behavior is guarded.
 */
@RunWith(AndroidJUnit4::class)
class DocumentManagerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manager = DocumentManager(context)

    @Test
    fun extractsTextFromDocx() {
        val file = zipFile("sample.docx") { zip ->
            zip.putNextEntry(ZipEntry("word/document.xml"))
            zip.write(
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:body><w:p><w:r><w:t>Hello </w:t></w:r><w:r><w:t>docx</w:t></w:r></w:p></w:body>
                </w:document>
                """.trimIndent().toByteArray()
            )
        }

        val text = manager.extractTextFromUri(Uri.fromFile(file))
        assertTrue(text, text.contains("Hello docx"))
    }

    @Test
    fun extractsSharedStringsAndInlineTextFromXlsx() {
        val file = zipFile("sample.xlsx") { zip ->
            zip.putNextEntry(ZipEntry("xl/sharedStrings.xml"))
            zip.write(
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <si><t>Hello</t></si><si><t>sheet</t></si>
                </sst>
                """.trimIndent().toByteArray()
            )
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
            zip.write(
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    <row>
                      <c t="s"><v>0</v></c>
                      <c t="s"><v>1</v></c>
                      <c t="inlineStr"><is><t>inline</t></is></c>
                    </row>
                  </sheetData>
                </worksheet>
                """.trimIndent().toByteArray()
            )
        }

        val text = manager.extractTextFromUri(Uri.fromFile(file))
        assertTrue(text, text.contains("Hello") && text.contains("sheet") && text.contains("inline"))
    }

    @Test
    fun extractsTextFromPdf() {
        val file = File(context.cacheDir, "sample.pdf")
        PDDocument().use { document ->
            val page = PDPage()
            document.addPage(page)
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 12f)
                stream.showText("Hello pdf")
                stream.endText()
            }
            document.save(file)
        }

        val text = manager.extractTextFromUri(Uri.fromFile(file))
        assertTrue(text, text.contains("Hello pdf"))
    }

    private fun zipFile(name: String, block: (ZipOutputStream) -> Unit): File {
        val file = File(context.cacheDir, name)
        ZipOutputStream(file.outputStream()).use(block)
        return file
    }
}
