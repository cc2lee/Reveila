package com.reveila.tools.data

import com.reveila.ai.ReveilaTool
import com.reveila.system.io.PlatformFileSystem
import com.reveila.tools.vault.VaultPathGuard
import com.reveila.util.json.JsonUtil
import kotlin.math.round

/**
 * Pure Kotlin Multiplatform structured data & spreadsheet analyzer (`data_analyzer`).
 *
 * Works identically across Mobile (Android/iOS), Desktop, and Server without requiring `terminal`
 * or external Python/Excel binaries. Reads CSV, TSV, or JSON-array files inside allowed Knowledge
 * Vault roots (verified by [VaultPathGuard]) or inline data, and supports schema inspection,
 * filtering, sorting, group-by aggregations, and sandboxed CSV/JSON export.
 */
class DataAnalyzerTool(
    private val vaultRootProvider: () -> String,
    private val extraAllowedRootsProvider: () -> List<String> = { emptyList() },
    private val fs: PlatformFileSystem = PlatformFileSystem(),
    private val aiDocsRootProvider: () -> String = {
        val root = vaultRootProvider().trim()
        if (root.isNotBlank()) VaultPathGuard.resolveDefaultOutputDir(root, fs = fs) else ""
    }
) : ReveilaTool {

    override fun getName(): String = TOOL_NAME

    override fun getDescription(): String =
        "Analyze structured tabular data (CSV, TSV, or JSON arrays) from Knowledge Vault or AI Generated Docs files or inline text " +
            "across Mobile, Desktop, and Server. Actions: inspect (schema, column types, numeric stats, sample rows), " +
            "query (filter, select columns, sort, limit), aggregate (groupBy + count/sum/avg/min/max), " +
            "export (save filtered or aggregated table as CSV/JSON to the dedicated AI Generated Docs folder). " +
            "Arguments: action, filePath? (or content?/csv?/json?), format? ('csv'|'tsv'|'json'), " +
            "filters? ([{column, op, value}]), columns?, sortBy?, sortOrder? ('asc'|'desc'), limit?, " +
            "groupBy?, metrics? ([{column, fn}]), filename?, outputFormat? ('csv'|'json')."

    override fun execute(args: Map<String, Any?>): String {
        val action = (args["action"] as? String)?.trim()?.lowercase()
            ?: when {
                args.containsKey("filename") -> "export"
                args.containsKey("groupBy") || args.containsKey("metrics") -> "aggregate"
                args.containsKey("filters") || args.containsKey("sortBy") || args.containsKey("columns") -> "query"
                else -> "inspect"
            }

        return try {
            val table = loadTable(args)
            when (action) {
                "inspect", "schema", "summary", "describe", "info" -> handleInspect(table, args)
                "query", "filter", "select", "search" -> handleQuery(table, args)
                "aggregate", "group_by", "groupby", "stats", "summarize" -> handleAggregate(table, args)
                "export", "save" -> handleExport(table, args)
                else -> JsonUtil.toJsonString(
                    mapOf("ok" to false, "error" to "Unsupported action '$action'. Use inspect, query, aggregate, or export.")
                )
            }
        } catch (se: SecurityException) {
            JsonUtil.toJsonString(mapOf("ok" to false, "blocked" to true, "error" to (se.message ?: "Access denied.")))
        } catch (e: Exception) {
            JsonUtil.toJsonString(mapOf("ok" to false, "error" to (e.message ?: "Data analysis failed.")))
        }
    }

    private data class TableData(
        val columns: List<String>,
        val rows: List<Map<String, String>>,
        val sourceLabel: String
    )

    private fun loadTable(args: Map<String, Any?>): TableData {
        val filePath = (args["filePath"] ?: args["path"])?.toString()?.trim().orEmpty()
        val inlineContent = (args["content"] ?: args["csv"] ?: args["json"] ?: args["data"])?.toString().orEmpty()
        val rawFormat = (args["format"] as? String)?.trim()?.lowercase().orEmpty()

        val (rawText, inferredFormat, sourceLabel) = if (filePath.isNotEmpty()) {
            val vaultRoot = vaultRootProvider().trim()
            val aiDocsRoot = aiDocsRootProvider().trim()
            val allowedRoots = (listOf(vaultRoot, aiDocsRoot) + extraAllowedRootsProvider()).filter { it.isNotBlank() }.distinct()
            val isAbs = filePath.startsWith("/") || filePath.startsWith("\\") ||
                (filePath.length >= 2 && filePath[1] == ':' && filePath[0].isLetter())
            val resolved = when {
                isAbs -> fs.normalize(filePath)
                VaultPathGuard.isPathWithinAllowedRoots(filePath, allowedRoots, fs) -> fs.normalize(filePath)
                vaultRoot.isNotBlank() -> fs.toSafePath(vaultRoot, filePath)
                else -> fs.normalize(filePath)
            }
            if (!VaultPathGuard.isPathWithinAllowedRoots(resolved, allowedRoots, fs)) {
                throw SecurityException("Access denied: '$filePath' is outside allowed Knowledge Vault roots.")
            }
            if (!fs.exists(resolved)) {
                throw IllegalArgumentException("Data file not found: '$filePath'")
            }
            val lowerPath = resolved.lowercase()
            val fmt = rawFormat.ifBlank {
                when {
                    lowerPath.endsWith(".json") -> "json"
                    lowerPath.endsWith(".tsv") -> "tsv"
                    else -> "csv"
                }
            }
            Triple(fs.readText(resolved), fmt, resolved)
        } else if (inlineContent.isNotBlank()) {
            val trimmed = inlineContent.trim()
            val fmt = rawFormat.ifBlank {
                if (trimmed.startsWith("[") || trimmed.startsWith("{")) "json" else "csv"
            }
            Triple(inlineContent, fmt, "inline:$fmt")
        } else {
            throw IllegalArgumentException("Either 'filePath' or inline 'content'/'csv'/'json' is required.")
        }

        return when (inferredFormat) {
            "json" -> parseJsonTable(rawText, sourceLabel)
            "tsv" -> parseDelimitedTable(rawText, '\t', sourceLabel)
            else -> parseDelimitedTable(rawText, ',', sourceLabel)
        }
    }

    private fun parseJsonTable(rawText: String, sourceLabel: String): TableData {
        val trimmed = rawText.trim()
        val list: List<Map<String, Any?>> = if (trimmed.startsWith("[")) {
            val wrapped = JsonUtil.parseJsonStringToMap("""{"rows":$trimmed}""")
            @Suppress("UNCHECKED_CAST")
            (wrapped["rows"] as? List<*>)?.mapNotNull { it as? Map<String, Any?> }.orEmpty()
        } else {
            val root = JsonUtil.parseJsonStringToMap(trimmed)
            val candidate = root.values.firstOrNull { it is List<*> } as? List<*>
            @Suppress("UNCHECKED_CAST")
            candidate?.mapNotNull { it as? Map<String, Any?> } ?: listOf(root)
        }

        val colSet = linkedSetOf<String>()
        for (row in list) {
            colSet.addAll(row.keys)
        }
        val columns = colSet.toList()
        val rows = list.map { row ->
            columns.associateWith { col -> row[col]?.toString() ?: "" }
        }
        return TableData(columns = columns, rows = rows, sourceLabel = sourceLabel)
    }

    private fun parseDelimitedTable(rawText: String, delimiter: Char, sourceLabel: String): TableData {
        val records = parseDelimitedRecords(rawText, delimiter)
            .filter { rec -> rec.any { it.isNotBlank() } }
        if (records.isEmpty()) {
            return TableData(columns = emptyList(), rows = emptyList(), sourceLabel = sourceLabel)
        }
        val headers = records.first().mapIndexed { idx, h ->
            h.trim().removePrefix("\uFEFF").ifBlank { "col_${idx + 1}" }
        }
        val rows = records.drop(1).map { rec ->
            linkedMapOf<String, String>().apply {
                headers.forEachIndexed { idx, col ->
                    put(col, rec.getOrNull(idx)?.trim() ?: "")
                }
            }
        }
        return TableData(columns = headers, rows = rows, sourceLabel = sourceLabel)
    }

    private fun parseDelimitedRecords(text: String, delimiter: Char): List<List<String>> {
        val records = mutableListOf<List<String>>()
        val currentRow = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') {
                        field.append('"')
                        i += 2
                        continue
                    } else {
                        inQuotes = false
                    }
                } else {
                    field.append(ch)
                }
            } else {
                when (ch) {
                    '"' -> inQuotes = true
                    delimiter -> {
                        currentRow.add(field.toString())
                        field.setLength(0)
                    }
                    '\r' -> {
                        if (i + 1 < text.length && text[i + 1] == '\n') i++
                        currentRow.add(field.toString())
                        field.setLength(0)
                        records.add(currentRow.toList())
                        currentRow.clear()
                    }
                    '\n' -> {
                        currentRow.add(field.toString())
                        field.setLength(0)
                        records.add(currentRow.toList())
                        currentRow.clear()
                    }
                    else -> field.append(ch)
                }
            }
            i++
        }
        if (field.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow.add(field.toString())
            records.add(currentRow.toList())
        }
        return records
    }

    private fun handleInspect(table: TableData, args: Map<String, Any?>): String {
        val sampleLimit = ((args["limit"] as? Number)?.toInt() ?: 5).coerceIn(1, 50)
        val columnProfiles = table.columns.map { col ->
            val values = table.rows.map { it[col].orEmpty() }
            val nonEmpty = values.filter { it.isNotBlank() }
            val numericVals = nonEmpty.mapNotNull { parseNumber(it) }
            val boolCount = nonEmpty.count { it.equals("true", true) || it.equals("false", true) }

            val inferredType = when {
                nonEmpty.isEmpty() -> "empty"
                numericVals.size == nonEmpty.size -> "number"
                boolCount == nonEmpty.size -> "boolean"
                else -> "string"
            }

            linkedMapOf<String, Any?>(
                "name" to col,
                "type" to inferredType,
                "nonEmptyCount" to nonEmpty.size,
                "emptyCount" to (values.size - nonEmpty.size),
                "distinctCount" to nonEmpty.toSet().size
            ).apply {
                if (numericVals.isNotEmpty() && inferredType == "number") {
                    put("min", formatNum(numericVals.min()))
                    put("max", formatNum(numericVals.max()))
                    put("sum", formatNum(numericVals.sum()))
                    put("avg", formatNum(numericVals.sum() / numericVals.size))
                }
            }
        }

        return JsonUtil.toJsonString(
            linkedMapOf(
                "ok" to true,
                "action" to "inspect",
                "source" to table.sourceLabel,
                "rowCount" to table.rows.size,
                "columnCount" to table.columns.size,
                "columns" to columnProfiles,
                "sampleRows" to table.rows.take(sampleLimit)
            )
        )
    }

    private fun handleQuery(table: TableData, args: Map<String, Any?>): String {
        val filtered = applyFilters(table.rows, args["filters"])
        val sorted = applySort(filtered, args["sortBy"]?.toString(), args["sortOrder"]?.toString())
        val limit = ((args["limit"] as? Number)?.toInt() ?: 50).coerceIn(1, 500)
        val selectedCols = extractStringList(args["columns"]).ifEmpty { table.columns }
        val projected = sorted.take(limit).map { row ->
            linkedMapOf<String, String>().apply {
                for (col in selectedCols) {
                    put(col, row[col].orEmpty())
                }
            }
        }
        return JsonUtil.toJsonString(
            linkedMapOf(
                "ok" to true,
                "action" to "query",
                "source" to table.sourceLabel,
                "totalRows" to table.rows.size,
                "matchedRows" to filtered.size,
                "returnedRows" to projected.size,
                "columns" to selectedCols,
                "rows" to projected
            )
        )
    }

    private fun handleAggregate(table: TableData, args: Map<String, Any?>): String {
        val filtered = applyFilters(table.rows, args["filters"])
        val groupByCol = (args["groupBy"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val metrics = parseMetricSpecs(args["metrics"], table)
        val aggregatedRows = computeAggregations(filtered, groupByCol, metrics)
        val sorted = applySort(aggregatedRows, args["sortBy"]?.toString(), args["sortOrder"]?.toString())
        val limit = ((args["limit"] as? Number)?.toInt() ?: 100).coerceIn(1, 500)
        val limited = sorted.take(limit)

        return JsonUtil.toJsonString(
            linkedMapOf(
                "ok" to true,
                "action" to "aggregate",
                "source" to table.sourceLabel,
                "matchedRows" to filtered.size,
                "groupBy" to (groupByCol ?: ""),
                "groupCount" to aggregatedRows.size,
                "rows" to limited
            )
        )
    }

    private fun handleExport(table: TableData, args: Map<String, Any?>): String {
        val filename = (args["filename"] as? String)?.trim().orEmpty()
        if (filename.isEmpty()) {
            return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "'filename' is required for export."))
        }
        val aiDocsRoot = aiDocsRootProvider().trim()
        val vaultRoot = vaultRootProvider().trim()
        val exportRoot = aiDocsRoot.ifBlank { vaultRoot }
        if (exportRoot.isBlank()) {
            return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "AI Generated Docs directory is not configured."))
        }

        val filtered = applyFilters(table.rows, args["filters"])
        val groupByCol = (args["groupBy"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val rawMetrics = args["metrics"]
        val resultRows: List<Map<String, String>> = if (groupByCol != null || rawMetrics != null) {
            val metrics = parseMetricSpecs(rawMetrics, table)
            applySort(computeAggregations(filtered, groupByCol, metrics), args["sortBy"]?.toString(), args["sortOrder"]?.toString())
        } else {
            val selectedCols = extractStringList(args["columns"]).ifEmpty { table.columns }
            applySort(filtered, args["sortBy"]?.toString(), args["sortOrder"]?.toString()).map { row ->
                linkedMapOf<String, String>().apply {
                    for (col in selectedCols) put(col, row[col].orEmpty())
                }
            }
        }

        val outFormat = (args["outputFormat"] as? String)?.trim()?.lowercase().orEmpty()
            .ifBlank { if (filename.lowercase().endsWith(".json")) "json" else "csv" }
        val subfolder = (args["subfolder"] as? String)?.trim().orEmpty()

        val targetPath = VaultPathGuard.resolveSafeAiDocsSavePath(
            aiDocsRoot = exportRoot,
            filename = filename,
            subfolder = subfolder,
            extraAllowedRoots = (listOf(vaultRoot) + extraAllowedRootsProvider()).filter { it.isNotBlank() },
            fs = fs
        )
        val lastSep = maxOf(targetPath.lastIndexOf('/'), targetPath.lastIndexOf('\\'))
        val parentDir = if (lastSep > 0) targetPath.substring(0, lastSep) else ""
        if (parentDir.isNotBlank() && !fs.exists(parentDir)) {
            fs.createDirectories(parentDir)
        }

        val outputText = if (outFormat == "json") {
            JsonUtil.toPrettyJsonString(mapOf("rows" to resultRows))
        } else {
            serializeCsv(resultRows)
        }
        fs.writeText(targetPath, outputText, append = false)

        return JsonUtil.toJsonString(
            linkedMapOf(
                "ok" to true,
                "action" to "export",
                "savedPath" to targetPath,
                "format" to outFormat,
                "rowCount" to resultRows.size
            )
        )
    }

    private fun serializeCsv(rows: List<Map<String, String>>): String {
        if (rows.isEmpty()) return ""
        val cols = rows.first().keys.toList()
        fun esc(v: String): String {
            return if (v.contains(',') || v.contains('"') || v.contains('\n') || v.contains('\r')) {
                "\"${v.replace("\"", "\"\"")}\""
            } else {
                v
            }
        }
        return buildString {
            appendLine(cols.joinToString(",") { esc(it) })
            for (r in rows) {
                appendLine(cols.joinToString(",") { esc(r[it].orEmpty()) })
            }
        }.trimEnd()
    }

    private data class MetricSpec(val column: String, val fn: String, val alias: String)

    private fun parseMetricSpecs(rawMetrics: Any?, table: TableData): List<MetricSpec> {
        val specs = mutableListOf<MetricSpec>()
        val list = rawMetrics as? List<*>
        if (list != null) {
            for (item in list) {
                val m = item as? Map<*, *> ?: continue
                val fn = (m["fn"] ?: m["op"] ?: "count").toString().trim().lowercase()
                val col = (m["column"] ?: m["field"] ?: "*").toString().trim()
                val alias = (m["as"] ?: m["alias"])?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: if (col == "*") fn else "${fn}_$col"
                specs.add(MetricSpec(column = col, fn = fn, alias = alias))
            }
        }
        if (specs.isEmpty()) {
            specs.add(MetricSpec(column = "*", fn = "count", alias = "count"))
            val firstNumericCol = table.columns.firstOrNull { col ->
                val nonEmpty = table.rows.map { it[col].orEmpty() }.filter { it.isNotBlank() }
                nonEmpty.isNotEmpty() && nonEmpty.all { parseNumber(it) != null }
            }
            if (firstNumericCol != null) {
                specs.add(MetricSpec(column = firstNumericCol, fn = "sum", alias = "sum_$firstNumericCol"))
            }
        }
        return specs
    }

    private fun computeAggregations(
        rows: List<Map<String, String>>,
        groupByCol: String?,
        metrics: List<MetricSpec>
    ): List<Map<String, String>> {
        val groups: Map<String, List<Map<String, String>>> = if (groupByCol != null) {
            rows.groupBy { it[groupByCol].orEmpty().ifBlank { "(empty)" } }
        } else {
            mapOf("ALL" to rows)
        }

        return groups.entries.map { (groupKey, groupRows) ->
            linkedMapOf<String, String>().apply {
                if (groupByCol != null) {
                    put(groupByCol, groupKey)
                }
                for (m in metrics) {
                    val valueStr = when (m.fn) {
                        "count" -> {
                            if (m.column == "*") groupRows.size.toString()
                            else groupRows.count { !it[m.column].isNullOrBlank() }.toString()
                        }
                        "sum" -> {
                            val nums = groupRows.mapNotNull { parseNumber(it[m.column].orEmpty()) }
                            formatNum(nums.sum())
                        }
                        "avg", "mean" -> {
                            val nums = groupRows.mapNotNull { parseNumber(it[m.column].orEmpty()) }
                            if (nums.isEmpty()) "0" else formatNum(nums.sum() / nums.size)
                        }
                        "min" -> {
                            val nums = groupRows.mapNotNull { parseNumber(it[m.column].orEmpty()) }
                            if (nums.isEmpty()) "" else formatNum(nums.min())
                        }
                        "max" -> {
                            val nums = groupRows.mapNotNull { parseNumber(it[m.column].orEmpty()) }
                            if (nums.isEmpty()) "" else formatNum(nums.max())
                        }
                        else -> ""
                    }
                    put(m.alias, valueStr)
                }
            }
        }
    }

    private fun applyFilters(rows: List<Map<String, String>>, rawFilters: Any?): List<Map<String, String>> {
        val filterList = rawFilters as? List<*> ?: return rows
        val specs = filterList.mapNotNull { it as? Map<*, *> }
        if (specs.isEmpty()) return rows

        return rows.filter { row ->
            specs.all { f ->
                val col = (f["column"] ?: f["field"])?.toString()?.trim().orEmpty()
                val op = (f["op"] ?: f["operator"] ?: "eq").toString().trim().lowercase()
                val expected = (f["value"] ?: "").toString()
                val actual = row[col].orEmpty()
                val actualNum = parseNumber(actual)
                val expectedNum = parseNumber(expected)

                when (op) {
                    "eq", "=", "==" -> if (actualNum != null && expectedNum != null) actualNum == expectedNum else actual.equals(expected, ignoreCase = true)
                    "neq", "!=", "<>" -> if (actualNum != null && expectedNum != null) actualNum != expectedNum else !actual.equals(expected, ignoreCase = true)
                    "contains" -> actual.contains(expected, ignoreCase = true)
                    "starts_with", "startswith" -> actual.startsWith(expected, ignoreCase = true)
                    "ends_with", "endswith" -> actual.endsWith(expected, ignoreCase = true)
                    "gt", ">" -> actualNum != null && expectedNum != null && actualNum > expectedNum
                    "gte", ">=" -> actualNum != null && expectedNum != null && actualNum >= expectedNum
                    "lt", "<" -> actualNum != null && expectedNum != null && actualNum < expectedNum
                    "lte", "<=" -> actualNum != null && expectedNum != null && actualNum <= expectedNum
                    else -> true
                }
            }
        }
    }

    private fun applySort(
        rows: List<Map<String, String>>,
        sortBy: String?,
        sortOrder: String?
    ): List<Map<String, String>> {
        val col = sortBy?.trim().orEmpty()
        if (col.isEmpty()) return rows
        val desc = sortOrder?.trim()?.lowercase() in setOf("desc", "descending")
        val comparator = Comparator<Map<String, String>> { a, b ->
            val av = a[col].orEmpty()
            val bv = b[col].orEmpty()
            val an = parseNumber(av)
            val bn = parseNumber(bv)
            val cmp = if (an != null && bn != null) an.compareTo(bn) else av.compareTo(bv, ignoreCase = true)
            if (desc) -cmp else cmp
        }
        return rows.sortedWith(comparator)
    }

    private fun extractStringList(raw: Any?): List<String> = when (raw) {
        is List<*> -> raw.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
        is String -> raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        else -> emptyList()
    }

    private fun parseNumber(raw: String): Double? {
        val cleaned = raw.trim().removePrefix("$").replace(",", "").removeSuffix("%")
        if (cleaned.isEmpty()) return null
        return cleaned.toDoubleOrNull()
    }

    private fun formatNum(value: Double): String {
        val rounded = round(value * 10_000.0) / 10_000.0
        val asLong = rounded.toLong()
        return if (rounded == asLong.toDouble()) asLong.toString() else rounded.toString()
    }

    companion object {
        const val TOOL_NAME = "data_analyzer"
    }
}
