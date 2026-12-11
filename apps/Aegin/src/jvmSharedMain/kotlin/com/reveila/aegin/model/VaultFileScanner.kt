package com.reveila.aegin.model

import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.util.zip.InflaterInputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Shared JVM/Android recursive scanner and lightweight document text extractor
 * for the Knowledge Vault.
 *
 * All file reads use explicit read-only [Files.newInputStream] (`StandardOpenOption.READ`)
 * inside `.use {}` blocks so no exclusive file or directory locks are ever held on Windows.
 */
object VaultFileScanner {
    val SUPPORTED_EXTENSIONS: Set<String> = setOf(
        "md", "txt", "json", "docx", "pdf", "csv", "log", "xml", "yaml", "yml", "html"
    )
    const val LEGACY_STUB_MARKER: String =
        "This document is indexed in your local Reference Documents vector store"

    /** Cap single-file reads to 25 MB to avoid stalling scans on giant binaries. */
    private const val MAX_FILE_BYTES: Long = 25L * 1024L * 1024L

    data class ScannedVaultFile(
        val file: File,
        val relativePath: String
    )

    /**
     * Recursively collects supported readable files inside [rootDir], skipping hidden dot directories
     * and hidden files, returning deterministic relative paths separated by `/`.
     */
    fun collectSupportedFiles(rootDir: File): List<ScannedVaultFile> {
        if (!rootDir.exists() || !rootDir.isDirectory) return emptyList()
        return rootDir.walkTopDown()
            .onEnter { dir -> dir == rootDir || !dir.name.startsWith(".") }
            .filter { file ->
                file.isFile &&
                    !file.name.startsWith(".") &&
                    file.extension.lowercase() in SUPPORTED_EXTENSIONS
            }
            .map { file ->
                val relPath = file.relativeTo(rootDir).invariantSeparatorsPath
                ScannedVaultFile(file = file, relativePath = relPath)
            }
            .sortedBy { it.relativePath.lowercase() }
            .toList()
    }

    /**
     * Extracts plain text from a supported vault document (`.docx`, `.pdf`, or text-based formats).
     */
    fun extractFileText(file: File): String {
        return try {
            if (!file.isFile || file.length() > MAX_FILE_BYTES) return ""
            when (file.extension.lowercase()) {
                "docx" -> extractDocxText(file)
                "pdf" -> extractPdfText(file)
                else -> readBytesShared(file).toString(Charsets.UTF_8)
            }
        } catch (_: Exception) {
            ""
        }
    }

    private fun readBytesShared(file: File): ByteArray {
        return Files.newInputStream(file.toPath(), StandardOpenOption.READ).use { input ->
            input.readBytes()
        }
    }

    fun extractDocxText(file: File): String {
        val sb = StringBuilder()
        try {
            Files.newInputStream(file.toPath(), StandardOpenOption.READ).use { fis ->
                ZipInputStream(fis).use { zip ->
                    var entry = zip.nextEntry
                    while (entry != null) {
                        if (entry.name == "word/document.xml") {
                            val factory = DocumentBuilderFactory.newInstance()
                            val builder = factory.newDocumentBuilder()
                            val doc = builder.parse(zip)
                            val nodes = doc.getElementsByTagName("w:t")
                            for (i in 0 until nodes.length) {
                                sb.append(nodes.item(i).textContent).append(" ")
                            }
                            break
                        }
                        entry = zip.nextEntry
                    }
                }
            }
        } catch (_: Exception) {
        }
        return sb.toString().trim()
    }

    private class PdfToUnicodeCMap(
        val codeByteLength: Int,
        val map: Map<Int, String>
    ) {
        fun decode(bytes: ByteArray): String {
            if (bytes.isEmpty()) return ""
            val sb = StringBuilder(bytes.size)
            var i = 0
            while (i < bytes.size) {
                var matched: String? = null
                if (codeByteLength >= 2 && i + 1 < bytes.size) {
                    val code2 = ((bytes[i].toInt() and 0xFF) shl 8) or (bytes[i + 1].toInt() and 0xFF)
                    matched = map[code2]
                    if (matched != null) {
                        sb.append(matched)
                        i += 2
                        continue
                    }
                }
                val code1 = bytes[i].toInt() and 0xFF
                matched = map[code1]
                if (matched != null) {
                    sb.append(matched)
                    i += 1
                } else if (codeByteLength >= 2 && i + 1 < bytes.size) {
                    // Fallback: advance 2 bytes for 2-byte CID fonts when glyph isn't in CMap
                    val code2 = ((bytes[i].toInt() and 0xFF) shl 8) or (bytes[i + 1].toInt() and 0xFF)
                    if (code2 in 32..126) sb.append(code2.toChar())
                    i += 2
                } else {
                    if (code1 in 32..126 || code1 == 9 || code1 == 10) {
                        sb.append(code1.toChar())
                    }
                    i += 1
                }
            }
            return sb.toString()
        }
    }

    private data class PdfStreamEntry(
        val objNum: Int?,
        val dictHeader: String,
        val decodedLatin: String
    )

    /**
     * Pure-JVM/Android PDF text extractor supporting:
     * - Uncompressed and `/FlateDecode` streams (linear index scan, zero regex backtracking)
     * - `/ToUnicode` CMap tables (`beginbfchar` and `beginbfrange`, 1-byte and 2-byte CIDs)
     * - Font resource mapping (`/F1 ... Tf`) so subsetted TrueType/Skia/Chromium PDFs decode cleanly
     * - `BT...ET` text blocks, `Tj`/`TJ`/`'`/`"` operators, escaped literals, and UTF-16BE / hex strings
     */
    fun extractPdfText(file: File, maxOutputChars: Int = 80_000): String {
        val rawBytes = try {
            if (!file.isFile || file.length() > MAX_FILE_BYTES) return ""
            readBytesShared(file)
        } catch (_: Exception) {
            return ""
        }
        if (rawBytes.isEmpty()) return ""

        val latin = String(rawBytes, Charsets.ISO_8859_1)

        // 1. Extract and decompress all stream ... endstream blocks using linear indexOf scanning
        val streams = extractAllPdfStreams(latin)

        // 2. Parse all /ToUnicode CMap streams (keyed by their PDF object number)
        val cmapsByObjNum = linkedMapOf<Int, PdfToUnicodeCMap>()
        val allCmaps = mutableListOf<PdfToUnicodeCMap>()
        for (entry in streams) {
            val text = entry.decodedLatin
            if (text.contains("beginbfchar") || text.contains("beginbfrange")) {
                val parsed = parseToUnicodeCMap(text)
                if (parsed != null) {
                    if (entry.objNum != null) {
                        cmapsByObjNum[entry.objNum] = parsed
                    }
                    allCmaps.add(parsed)
                }
            }
        }

        // 3. Map PDF font resource names (e.g. "/F1", "/TT0") -> Font object -> /ToUnicode CMap
        val fontNameToCmap = buildFontToCmapMap(latin, cmapsByObjNum)
        val fallbackCmap = if (allCmaps.size == 1) {
            allCmaps.first()
        } else if (allCmaps.isNotEmpty()) {
            mergeCmaps(allCmaps)
        } else {
            null
        }

        // 4. Extract text from content streams
        val extracted = StringBuilder()
        for (entry in streams) {
            if (extracted.length >= maxOutputChars) break
            val contentText = entry.decodedLatin
            // Skip CMap streams themselves
            if (contentText.contains("beginbfchar") || contentText.contains("beginbfrange")) continue
            if (contentText.contains("BT") && (contentText.contains("Tj") || contentText.contains("TJ"))) {
                val blockText = extractPdfTextOperators(contentText, fontNameToCmap, fallbackCmap)
                if (blockText.isNotBlank()) {
                    if (extracted.isNotEmpty()) extracted.append('\n')
                    extracted.append(blockText)
                }
            }
        }

        // 5. Fallback: scan top-level uncompressed PDF text operators if no streams yielded text
        if (extracted.isBlank() && latin.contains("BT")) {
            extracted.append(extractPdfTextOperators(latin, fontNameToCmap, fallbackCmap))
        }

        return extracted.toString()
            .replace(Regex("[ \\t]{2,}"), " ")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
            .take(maxOutputChars)
    }

    private fun extractAllPdfStreams(latin: String): List<PdfStreamEntry> {
        val result = mutableListOf<PdfStreamEntry>()
        val objHeaderRegex = Regex("(\\d+)\\s+\\d+\\s+obj\\b")
        var pos = 0
        val len = latin.length
        while (pos < len) {
            val streamIdx = latin.indexOf("stream", pos)
            if (streamIdx < 0) break
            // Ensure "stream" is not part of "endstream" or another identifier
            if (streamIdx > 0 && latin[streamIdx - 1].isLetter()) {
                pos = streamIdx + 6
                continue
            }
            var dataStart = streamIdx + 6
            if (dataStart < len && latin[dataStart] == '\r') dataStart++
            if (dataStart < len && latin[dataStart] == '\n') {
                dataStart++
            } else {
                pos = streamIdx + 6
                continue
            }
            val endIdx = latin.indexOf("endstream", dataStart)
            if (endIdx < 0) break

            var dataEnd = endIdx
            if (dataEnd > dataStart && latin[dataEnd - 1] == '\n') dataEnd--
            if (dataEnd > dataStart && latin[dataEnd - 1] == '\r') dataEnd--

            val headerStart = (streamIdx - 512).coerceAtLeast(0)
            val dictHeader = latin.substring(headerStart, streamIdx)
            val objNum = objHeaderRegex.findAll(dictHeader).lastOrNull()?.groupValues?.get(1)?.toIntOrNull()

            val streamLatin = latin.substring(dataStart, dataEnd)
            val decoded = if (dictHeader.contains("/FlateDecode", ignoreCase = true)) {
                decompressFlate(streamLatin.toByteArray(Charsets.ISO_8859_1)) ?: streamLatin
            } else {
                streamLatin
            }
            result.add(PdfStreamEntry(objNum = objNum, dictHeader = dictHeader, decodedLatin = decoded))
            pos = endIdx + 9
        }
        return result
    }

    private fun decompressFlate(streamBytes: ByteArray): String? {
        return try {
            InflaterInputStream(ByteArrayInputStream(streamBytes)).use { zin ->
                zin.readBytes().toString(Charsets.ISO_8859_1)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun buildFontToCmapMap(
        latin: String,
        cmapsByObjNum: Map<Int, PdfToUnicodeCMap>
    ): Map<String, PdfToUnicodeCMap> {
        if (cmapsByObjNum.isEmpty()) return emptyMap()

        // Find font object -> ToUnicode object references: `12 0 obj ... /ToUnicode 13 0 R ... endobj`
        val fontObjToCmap = linkedMapOf<Int, PdfToUnicodeCMap>()
        val objRegex = Regex("(\\d+)\\s+\\d+\\s+obj\\b(.*?)endobj", setOf(RegexOption.DOT_MATCHES_ALL))
        val toUnicodeRefRegex = Regex("/ToUnicode\\s+(\\d+)\\s+\\d+\\s+R")
        for (m in objRegex.findAll(latin)) {
            val body = m.groupValues[2]
            if (!body.contains("/ToUnicode")) continue
            val fontObjNum = m.groupValues[1].toIntOrNull() ?: continue
            val cmapObjNum = toUnicodeRefRegex.find(body)?.groupValues?.get(1)?.toIntOrNull() ?: continue
            val cmap = cmapsByObjNum[cmapObjNum]
            if (cmap != null) {
                fontObjToCmap[fontObjNum] = cmap
            }
        }
        if (fontObjToCmap.isEmpty()) return emptyMap()

        // Find font resource aliases: `/F1 12 0 R`, `/TT0 15 0 R`, `/C2_0 18 0 R`
        val fontAliasRegex = Regex("/([A-Za-z0-9_+.-]+)\\s+(\\d+)\\s+\\d+\\s+R")
        val aliasToCmap = linkedMapOf<String, PdfToUnicodeCMap>()
        for (m in fontAliasRegex.findAll(latin)) {
            val refObjNum = m.groupValues[2].toIntOrNull() ?: continue
            val cmap = fontObjToCmap[refObjNum] ?: continue
            val alias = m.groupValues[1]
            aliasToCmap.putIfAbsent(alias, cmap)
        }
        return aliasToCmap
    }

    private fun parseToUnicodeCMap(cmapText: String): PdfToUnicodeCMap? {
        val map = linkedMapOf<Int, String>()
        var maxCodeHexLen = 2

        // Parse beginbfchar ... endbfchar
        val bfCharBlockRegex = Regex("beginbfchar\\s*(.*?)\\s*endbfchar", setOf(RegexOption.DOT_MATCHES_ALL))
        val bfCharPairRegex = Regex("<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>")
        for (block in bfCharBlockRegex.findAll(cmapText)) {
            for (pair in bfCharPairRegex.findAll(block.groupValues[1])) {
                val srcHex = pair.groupValues[1]
                val dstHex = pair.groupValues[2]
                val srcCode = srcHex.toIntOrNull(16) ?: continue
                val unicodeStr = decodeUnicodeHex(dstHex)
                if (unicodeStr.isNotEmpty()) {
                    map[srcCode] = unicodeStr
                    if (srcHex.length > maxCodeHexLen) maxCodeHexLen = srcHex.length
                }
            }
        }

        // Parse beginbfrange ... endbfrange
        val bfRangeBlockRegex = Regex("beginbfrange\\s*(.*?)\\s*endbfrange", setOf(RegexOption.DOT_MATCHES_ALL))
        val bfRangeArrayRegex = Regex("<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>\\s*\\[(.*?)\\]", setOf(RegexOption.DOT_MATCHES_ALL))
        val bfRangeSingleRegex = Regex("<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>")
        val hexTokenRegex = Regex("<([0-9A-Fa-f]+)>")

        for (block in bfRangeBlockRegex.findAll(cmapText)) {
            val body = block.groupValues[1]
            val coveredRanges = mutableListOf<IntRange>()

            for (arrMatch in bfRangeArrayRegex.findAll(body)) {
                coveredRanges.add(arrMatch.range)
                val startHex = arrMatch.groupValues[1]
                val start = startHex.toIntOrNull(16) ?: continue
                val end = arrMatch.groupValues[2].toIntOrNull(16) ?: continue
                if (startHex.length > maxCodeHexLen) maxCodeHexLen = startHex.length
                var code = start
                for (tok in hexTokenRegex.findAll(arrMatch.groupValues[3])) {
                    if (code > end) break
                    val unicodeStr = decodeUnicodeHex(tok.groupValues[1])
                    if (unicodeStr.isNotEmpty()) {
                        map[code] = unicodeStr
                    }
                    code++
                }
            }

            for (singleMatch in bfRangeSingleRegex.findAll(body)) {
                if (coveredRanges.any { singleMatch.range.first in it }) continue
                val startHex = singleMatch.groupValues[1]
                val start = startHex.toIntOrNull(16) ?: continue
                val end = singleMatch.groupValues[2].toIntOrNull(16) ?: continue
                val destStart = singleMatch.groupValues[3].toIntOrNull(16) ?: continue
                if (startHex.length > maxCodeHexLen) maxCodeHexLen = startHex.length
                val count = (end - start).coerceAtMost(4096)
                for (offset in 0..count) {
                    val cp = destStart + offset
                    if (cp in 0x0009..0x10FFFF) {
                        map[start + offset] = String(Character.toChars(cp))
                    }
                }
            }
        }

        if (map.isEmpty()) return null
        val byteLen = ((maxCodeHexLen + 1) / 2).coerceIn(1, 2)
        return PdfToUnicodeCMap(codeByteLength = byteLen, map = map)
    }

    private fun mergeCmaps(cmaps: List<PdfToUnicodeCMap>): PdfToUnicodeCMap {
        val merged = linkedMapOf<Int, String>()
        var maxByteLen = 1
        for (c in cmaps) {
            if (c.codeByteLength > maxByteLen) maxByteLen = c.codeByteLength
            for ((k, v) in c.map) {
                merged.putIfAbsent(k, v)
            }
        }
        return PdfToUnicodeCMap(codeByteLength = maxByteLen, map = merged)
    }

    private fun decodeUnicodeHex(hexRaw: String): String {
        val clean = hexRaw.trim()
        if (clean.length < 2) return ""
        val padded = if (clean.length % 2 == 1) "0$clean" else clean
        if (padded.length == 2) {
            val v = padded.toIntOrNull(16) ?: return ""
            return if (v >= 0x09) v.toChar().toString() else ""
        }
        val sb = StringBuilder(padded.length / 4)
        var i = 0
        while (i + 4 <= padded.length) {
            val unit = padded.substring(i, i + 4).toIntOrNull(16)
            if (unit != null && unit != 0) {
                sb.append(unit.toChar())
            }
            i += 4
        }
        return sb.toString()
    }

    private fun extractPdfTextOperators(
        content: String,
        fontNameToCmap: Map<String, PdfToUnicodeCMap>,
        fallbackCmap: PdfToUnicodeCMap?
    ): String {
        val out = StringBuilder()
        val btRegex = Regex("BT\\b(.*?)\\bET\\b", setOf(RegexOption.DOT_MATCHES_ALL))
        val tfRegex = Regex("/([A-Za-z0-9_+.-]+)\\s+[\\d.+-]+\\s+Tf\\b")
        val tjLiteral = Regex("\\(((?:\\\\.|[^\\\\()])*)\\)\\s*(?:Tj|'|\\\")")
        val tjArray = Regex("\\[(.*?)\\]\\s*TJ", setOf(RegexOption.DOT_MATCHES_ALL))
        val tjHex = Regex("<([0-9A-Fa-f\\s]+)>\\s*Tj")
        val elemRegex = Regex("\\(((?:\\\\.|[^\\\\()])*)\\)|<([0-9A-Fa-f\\s]+)>|(-?\\d+(?:\\.\\d+)?)")

        var currentCmap: PdfToUnicodeCMap? = fallbackCmap

        for (bt in btRegex.findAll(content)) {
            val body = bt.groupValues[1]
            val lineBuf = StringBuilder()

            // Track font switches (`/F1 12 Tf`) ordered by position within BT...ET
            val fontSwitches = tfRegex.findAll(body).map { m ->
                m.range.first to m.groupValues[1]
            }.toList()

            fun cmapAt(pos: Int): PdfToUnicodeCMap? {
                val activeFont = fontSwitches.lastOrNull { it.first < pos }?.second
                if (activeFont != null) {
                    val resolved = fontNameToCmap[activeFont]
                    if (resolved != null) {
                        currentCmap = resolved
                        return resolved
                    }
                }
                return currentCmap ?: fallbackCmap
            }

            val tokens = mutableListOf<Pair<Int, String>>()
            for (m in tjLiteral.findAll(body)) {
                val rawBytes = unescapePdfLiteralBytes(m.groupValues[1])
                val decoded = decodePdfTextBytes(rawBytes, cmapAt(m.range.first))
                tokens.add(m.range.first to decoded)
            }
            for (m in tjHex.findAll(body)) {
                val rawBytes = hexStringToBytes(m.groupValues[1])
                val decoded = decodePdfHexBytes(rawBytes, cmapAt(m.range.first))
                tokens.add(m.range.first to decoded)
            }
            for (m in tjArray.findAll(body)) {
                val arrCmap = cmapAt(m.range.first)
                val arrContent = m.groupValues[1]
                val innerBuf = StringBuilder()
                for (em in elemRegex.findAll(arrContent)) {
                    val lit = em.groupValues[1]
                    val hex = em.groupValues[2]
                    val num = em.groupValues[3]
                    when {
                        lit.isNotEmpty() -> innerBuf.append(decodePdfTextBytes(unescapePdfLiteralBytes(lit), arrCmap))
                        hex.isNotEmpty() -> innerBuf.append(decodePdfHexBytes(hexStringToBytes(hex), arrCmap))
                        num.isNotEmpty() -> {
                            val kern = num.toDoubleOrNull() ?: 0.0
                            if (kern < -180.0 && innerBuf.isNotEmpty() && !innerBuf.last().isWhitespace()) {
                                innerBuf.append(' ')
                            }
                        }
                    }
                }
                if (innerBuf.isNotEmpty()) {
                    tokens.add(m.range.first to innerBuf.toString())
                }
            }

            tokens.sortedBy { it.first }.forEach { (_, piece) ->
                if (piece.isNotBlank()) {
                    if (lineBuf.isNotEmpty() && !lineBuf.last().isWhitespace() && !piece.first().isWhitespace()) {
                        lineBuf.append(' ')
                    }
                    lineBuf.append(piece)
                }
            }

            val cleaned = lineBuf.toString().trim()
            if (cleaned.isNotBlank()) {
                if (out.isNotEmpty()) out.append('\n')
                out.append(cleaned)
            }
        }
        return out.toString()
    }

    private fun decodePdfTextBytes(rawBytes: ByteArray, cmap: PdfToUnicodeCMap?): String {
        if (rawBytes.isEmpty()) return ""
        if (cmap != null) {
            return cmap.decode(rawBytes)
        }
        return String(rawBytes, Charsets.ISO_8859_1).filter { it.code >= 32 || it == '\n' || it == '\t' }
    }

    private fun decodePdfHexBytes(rawBytes: ByteArray, cmap: PdfToUnicodeCMap?): String {
        if (rawBytes.isEmpty()) return ""
        if (rawBytes.size >= 2 && rawBytes[0] == 0xFE.toByte() && rawBytes[1] == 0xFF.toByte()) {
            return String(rawBytes, 2, rawBytes.size - 2, Charsets.UTF_16BE)
        }
        if (cmap != null) {
            return cmap.decode(rawBytes)
        }
        return String(rawBytes, Charsets.ISO_8859_1).filter { it.code >= 32 || it == '\n' || it == '\t' }
    }

    private fun unescapePdfLiteralBytes(raw: String): ByteArray {
        val out = java.io.ByteArrayOutputStream(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '\\' && i + 1 < raw.length) {
                val next = raw[i + 1]
                when (next) {
                    'n' -> { out.write('\n'.code); i += 2 }
                    'r' -> { out.write('\r'.code); i += 2 }
                    't' -> { out.write('\t'.code); i += 2 }
                    'b' -> { out.write('\b'.code); i += 2 }
                    'f' -> { out.write(' '.code); i += 2 }
                    '(', ')', '\\' -> { out.write(next.code and 0xFF); i += 2 }
                    in '0'..'7' -> {
                        var oct = ""
                        var j = i + 1
                        while (j < raw.length && j < i + 4 && raw[j] in '0'..'7') {
                            oct += raw[j]
                            j++
                        }
                        val code = oct.toIntOrNull(8) ?: 32
                        out.write(code and 0xFF)
                        i = j
                    }
                    '\n', '\r' -> { i += 2 }
                    else -> { out.write(next.code and 0xFF); i += 2 }
                }
            } else {
                out.write(ch.code and 0xFF)
                i++
            }
        }
        return out.toByteArray()
    }

    private fun hexStringToBytes(hexRaw: String): ByteArray {
        val clean = hexRaw.replace(Regex("\\s+"), "")
        if (clean.length < 2) return ByteArray(0)
        val padded = if (clean.length % 2 == 1) "${clean}0" else clean
        return ByteArray(padded.length / 2) { idx ->
            padded.substring(idx * 2, idx * 2 + 2).toIntOrNull(16)?.toByte() ?: 0x20
        }
    }
}
