package com.reveila.tools

import com.reveila.ai.KnowledgeVault
import com.reveila.tools.vault.KnowledgeVaultTool
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KnowledgeVaultPaginationAndGrepTest {

    @Test
    fun readDocumentContentSupportsOffsetPaginationToEndOfFile() {
        val vault = KnowledgeVault()
        val fullText = (1..250).joinToString("\n") { i ->
            "2026-11-${(i % 28 + 1).toString().padStart(2, '0')} | Merchant_$i | -$${i}.25"
        }
        vault.indexDocument(
            id = "finance/ledger.txt",
            content = fullText
        )

        val page1 = vault.readDocumentContent("finance/ledger.txt", maxChars = 4000, offset = 0)
        assertTrue(page1.contains("chars 0..4000 of ${fullText.length}"))
        assertTrue(page1.contains("offset=4000"))
        assertTrue(page1.contains("Merchant_1"))

        val page2 = vault.readDocumentContent("finance/ledger.txt", maxChars = 4000, offset = 4000)
        assertTrue(page2.contains("chars 4000..8000 of ${fullText.length}"))

        // Jump to final page
        val lastOffset = (fullText.length - 500).coerceAtLeast(0)
        val lastPage = vault.readDocumentContent("finance/ledger.txt", maxChars = 4000, offset = lastOffset)
        assertTrue(lastPage.contains("end of file"))
        assertTrue(lastPage.contains("Merchant_250"))
    }

    @Test
    fun searchInDocumentFindsMatchesAcrossEntireLargeFileWithOrTerms() {
        val vault = KnowledgeVault()
        val lines = mutableListOf<String>()
        for (i in 1..1000) {
            when (i) {
                12 -> lines.add("11/02 RaceTrac fuel -43.92")
                512 -> lines.add("11/11 Instant Transfer Fee -8.60")
                987 -> lines.add("11/28 RaceTrac fuel -66.72")
                else -> lines.add("11/15 Misc entry #$i -1.00")
            }
        }
        vault.indexDocument(
            id = "finance/big-statement.txt",
            content = lines.joinToString("\n")
        )

        val tool = KnowledgeVaultTool { vault }
        val res = tool.execute(
            mapOf(
                "action" to "grep",
                "path" to "finance/big-statement.txt",
                "query" to "RaceTrac|Fee",
                "contextLines" to 0
            )
        )

        assertTrue(res.contains("3 matching line(s)"))
        assertTrue(res.contains("L12:"))
        assertTrue(res.contains("L512:"))
        assertTrue(res.contains("L987:"))
        assertTrue(res.contains("-66.72"))
    }

    @Test
    fun knowledgeVaultToolScalesReadBudgetByModelClass() {
        val vault = KnowledgeVault()
        val bigDoc = "A".repeat(42_000)
        vault.indexDocument(
            id = "finance/42k.txt",
            content = bigDoc
        )
        val tool = KnowledgeVaultTool { vault }

        // Local model gets conservative 6,000 char default
        val localRead = tool.execute(
            mapOf(
                "action" to "read_file",
                "path" to "finance/42k.txt",
                "_modelClass" to "local"
            )
        )
        assertTrue(localRead.contains("chars 0..6000 of 42000"))

        // Cloud model (e.g. DeepSeek) gets generous 24,000 char default and up to 60,000 explicit
        val cloudDefaultRead = tool.execute(
            mapOf(
                "action" to "read_file",
                "path" to "finance/42k.txt",
                "_modelClass" to "cloud"
            )
        )
        assertTrue(cloudDefaultRead.contains("chars 0..24000 of 42000"))

        val cloudFullRead = tool.execute(
            mapOf(
                "action" to "read_file",
                "path" to "finance/42k.txt",
                "maxChars" to 50_000,
                "_modelClass" to "cloud"
            )
        )
        assertTrue(cloudFullRead.contains("(42000 chars, complete)"))
        assertFalse(cloudFullRead.contains("truncated"))
    }

    @Test
    fun buildFolderDossierSwitchesToCatalogManifestWhenOversized() {
        val vault = KnowledgeVault()
        // 15 files exceeds default maxInlineFiles = 12
        for (i in 1..15) {
            vault.indexDocument(
                id = "archive/doc_$i.txt",
                content = "Document $i summary content with important project notes."
            )
        }

        val dossier = vault.buildFolderDossier(scopePaths = listOf("archive/"))
        assertTrue(dossier.contains("[Vault Catalog Manifest — Scope Too Large for Inline Dump]"))
        assertTrue(dossier.contains("Total Files: 15"))
        assertTrue(dossier.contains("archive/doc_1.txt"))
        assertTrue(dossier.contains("archive/doc_15.txt"))
        assertTrue(dossier.contains("action=\"grep\""))
    }
}
