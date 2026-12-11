package com.reveila.aegin.model

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.DeflaterOutputStream
import kotlin.test.Test
import kotlin.test.assertTrue

class VaultFileScannerPdfTest {

    private fun flate(text: String): ByteArray {
        val baos = ByteArrayOutputStream()
        DeflaterOutputStream(baos).use { it.write(text.toByteArray(Charsets.ISO_8859_1)) }
        return baos.toByteArray()
    }

    @Test
    fun `extractPdfText decodes ToUnicode CMap subsetted fonts and leaves no file lock`() {
        val tempDir = Files.createTempDirectory("aegin-pdf-test").toFile()
        val pdfFile = File(tempDir, "statement_sample.pdf")

        // Build a minimal PDF with FlateDecode /ToUnicode CMap (2-byte CIDs like Chrome/Skia PDFs)
        // Map CIDs: 0003->' ', 0010->'$', 0011..001A->'0'..'9', 0020->'.', 0030->'W', 0031->'e', 0032->'k', 0033->'l', 0034->'y'
        val cmapSource = """
            /CIDInit /ProcSet findresource begin
            12 dict begin
            begincmap
            1 begincodespacerange
            <0000> <FFFF>
            endcodespacerange
            7 beginbfchar
            <0003> <0020>
            <0010> <0024>
            <0020> <002E>
            <0030> <0057>
            <0031> <0065>
            <0032> <006B>
            <0033> <006C>
            <0034> <0079>
            endbfchar
            1 beginbfrange
            <0011> <001A> <0030>
            endbfrange
            endcmap
            end
            end
        """.trimIndent()

        // Content stream: "Weekly $373.42" encoded with the subsetted CIDs above
        // W(0030) e(0031) e(0031) k(0032) l(0033) y(0034) ' '(0003) $(0010) 3(0014) 7(0018) 3(0014) .(0020) 4(0015) 2(0013)
        val contentSource = """
            BT
            /F1 12 Tf
            <00300031003100320033003400030010001400180014002000150013> Tj
            ET
        """.trimIndent()

        val cmapFlated = flate(cmapSource)
        val contentFlated = flate(contentSource)

        val pdfBytes = ByteArrayOutputStream().apply {
            write("%PDF-1.4\n".toByteArray(Charsets.ISO_8859_1))
            write("1 0 obj\n<< /Type /Page /Resources << /Font << /F1 2 0 R >> >> /Contents 4 0 R >>\nendobj\n".toByteArray(Charsets.ISO_8859_1))
            write("2 0 obj\n<< /Type /Font /Subtype /Type0 /ToUnicode 3 0 R >>\nendobj\n".toByteArray(Charsets.ISO_8859_1))
            write("3 0 obj\n<< /Filter /FlateDecode /Length ${cmapFlated.size} >>\nstream\n".toByteArray(Charsets.ISO_8859_1))
            write(cmapFlated)
            write("\nendstream\nendobj\n".toByteArray(Charsets.ISO_8859_1))
            write("4 0 obj\n<< /Filter /FlateDecode /Length ${contentFlated.size} >>\nstream\n".toByteArray(Charsets.ISO_8859_1))
            write(contentFlated)
            write("\nendstream\nendobj\n%%EOF\n".toByteArray(Charsets.ISO_8859_1))
        }.toByteArray()

        pdfFile.writeBytes(pdfBytes)

        val extracted = VaultFileScanner.extractPdfText(pdfFile)
        assertTrue(extracted.contains("Weekly"), "Expected 'Weekly' in extracted PDF text, got: $extracted")
        assertTrue(extracted.contains("$373.42"), "Expected '$373.42' in extracted PDF text, got: $extracted")

        // Verify zero file/folder lock remains on Windows by renaming & deleting immediately after scan
        val renamed = File(tempDir, "statement_renamed.pdf")
        assertTrue(pdfFile.renameTo(renamed), "Scanned PDF file should not be locked")
        assertTrue(renamed.delete(), "Scanned PDF file should be deletable immediately")
        assertTrue(tempDir.delete(), "Scanned directory should not be locked")
    }
}
