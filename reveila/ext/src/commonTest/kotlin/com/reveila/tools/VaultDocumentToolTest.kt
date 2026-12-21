package com.reveila.tools

import com.reveila.ai.ReveilaToolCoordinator
import com.reveila.tools.vault.VaultDocumentTool
import com.reveila.tools.vault.VaultPathGuard
import com.reveila.system.io.PlatformFileSystem
import com.reveila.util.Uuid
import com.reveila.util.json.JsonUtil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VaultDocumentToolTest {

    private fun createTempRoot(prefix: String): String {
        val fs = PlatformFileSystem()
        val root = fs.resolve(fs.getDefaultSystemHome(), "temp-test-$prefix-${Uuid.randomUuid().take(8)}")
        fs.createDirectories(root)
        return root
    }

    @Test
    fun pathGuardBlocksTraversalAndSiblingPrefixEscape() {
        val allowed = listOf("/workspace/vault")
        assertTrue(VaultPathGuard.isPathWithinAllowedRoots("/workspace/vault", allowed))
        assertTrue(VaultPathGuard.isPathWithinAllowedRoots("/workspace/vault/AI-Generated/todo.md", allowed))
        assertFalse(VaultPathGuard.isPathWithinAllowedRoots("/workspace/vault-evil/secret.txt", allowed))
        assertFalse(VaultPathGuard.isPathWithinAllowedRoots("/workspace/vault/../etc/passwd", allowed))
        assertFalse(VaultPathGuard.isPathWithinAllowedRoots("/etc/passwd", allowed))
    }

    @Test
    fun resolveAiDocsDirAvoidsDoubleNestingDefaultSubfolder() {
        val fs = PlatformFileSystem()
        val aiRoot = createTempRoot("ai-docs-nest")
        try {
            assertEquals(
                VaultPathGuard.canonicalizeForComparison(aiRoot, fs),
                VaultPathGuard.canonicalizeForComparison(
                    VaultPathGuard.resolveAiDocsDir(aiRoot, subfolder = VaultPathGuard.DEFAULT_OUTPUT_SUBFOLDER, fs = fs),
                    fs
                )
            )
            assertEquals(
                VaultPathGuard.canonicalizeForComparison(fs.resolve(aiRoot, "resumes"), fs),
                VaultPathGuard.canonicalizeForComparison(
                    VaultPathGuard.resolveAiDocsDir(aiRoot, subfolder = "AI-Generated/resumes", fs = fs),
                    fs
                )
            )
        } finally {
            fs.delete(aiRoot, recursive = true)
        }
    }

    @Test
    fun saveBatchWritesThreeFormatsIntoDedicatedAiDocsFolder() {
        val fs = PlatformFileSystem()
        val aiDocsRoot = createTempRoot("ai-docs")
        try {
            val tool = VaultDocumentTool(aiDocsRootProvider = { aiDocsRoot }, fs = fs)
            val resultJson = tool.execute(
                mapOf(
                    "action" to "save_batch",
                    "files" to listOf(
                        mapOf("filename" to "todo.txt", "content" to "1. Ship Aegin"),
                        mapOf("filename" to "todo.md", "content" to "- [ ] Ship Aegin"),
                        mapOf("filename" to "todo.json", "content" to """{"tasks":["Ship Aegin"]}""")
                    )
                )
            )
            val parsed = JsonUtil.parseJsonStringToMap(resultJson)
            assertEquals(true, parsed["ok"])
            assertEquals(3, (parsed["count"] as Number).toInt())

            val outDir = VaultPathGuard.resolveAiDocsDir(aiDocsRoot, fs = fs)
            assertTrue(fs.exists(fs.resolve(outDir, "todo.txt")))
            assertTrue(fs.exists(fs.resolve(outDir, "todo.md")))
            assertTrue(fs.exists(fs.resolve(outDir, "todo.json")))
            assertEquals("- [ ] Ship Aegin", fs.readText(fs.resolve(outDir, "todo.md")))
        } finally {
            fs.delete(aiDocsRoot, recursive = true)
        }
    }

    @Test
    fun aiMemoryPersistsAcrossKnowledgeVaultSwapsAndSupportsSearchAndRead() {
        val fs = PlatformFileSystem()
        val systemHome = createTempRoot("sys-home")
        val project1Vault = createTempRoot("vault-proj1")
        val project2Vault = createTempRoot("vault-proj2")
        try {
            val coordinator = ReveilaToolCoordinator(
                systemHome = systemHome,
                secretManagerProvider = { null },
                downloadManagerProvider = { null }
            )
            coordinator.setActiveVaultRoot(project1Vault)

            // 1. Before saving, searching for resume returns 0 matches so AI knows to ask the user
            val initialSearch = JsonUtil.parseJsonStringToMap(
                coordinator.vaultDocumentTool.execute(mapOf("action" to "search", "query" to "resume"))
            )
            assertEquals(true, initialSearch["ok"])
            assertEquals(0, (initialSearch["matchCount"] as Number).toInt())

            // 2. Save user personal info and resume into AI Generated Docs
            val saveResume = JsonUtil.parseJsonStringToMap(
                coordinator.vaultDocumentTool.execute(
                    mapOf(
                        "action" to "save",
                        "filename" to "resume.md",
                        "content" to "# Jane Doe\nStaff Kotlin Engineer\nEmail: jane@example.com\nPhone: 555-0199"
                    )
                )
            )
            assertEquals(true, saveResume["ok"])
            val savedPath = saveResume["savedPath"].toString()
            assertFalse(
                VaultPathGuard.isPathWithinAllowedRoots(savedPath, listOf(project1Vault), fs),
                "AI Generated Docs must not be stored inside the swappable Knowledge Vault folder"
            )

            // 3. Swap Knowledge Vault to a completely different project folder (project 2)
            coordinator.setActiveVaultRoot(project2Vault)
            assertEquals(
                VaultPathGuard.canonicalizeForComparison(project2Vault, fs),
                VaultPathGuard.canonicalizeForComparison(coordinator.getActiveVaultRoot(), fs)
            )

            // 4. AI Generated Docs memory is still intact and searchable/readable
            val searchAfterSwap = JsonUtil.parseJsonStringToMap(
                coordinator.vaultDocumentTool.execute(mapOf("action" to "search", "query" to "resume jane"))
            )
            assertEquals(true, searchAfterSwap["ok"])
            assertEquals(1, (searchAfterSwap["matchCount"] as Number).toInt())

            val readAfterSwap = JsonUtil.parseJsonStringToMap(
                coordinator.vaultDocumentTool.execute(mapOf("action" to "read", "filename" to "resume.md"))
            )
            assertEquals(true, readAfterSwap["ok"])
            assertEquals(true, readAfterSwap["found"])
            assertTrue(readAfterSwap["content"].toString().contains("jane@example.com"))
        } finally {
            fs.delete(systemHome, recursive = true)
            fs.delete(project1Vault, recursive = true)
            fs.delete(project2Vault, recursive = true)
        }
    }

    @Test
    fun saveAndReadBlockOutOfRootTargetDirAndTraversalFilenames() {
        val fs = PlatformFileSystem()
        val aiDocsRoot = createTempRoot("ai-docs-guard")
        val outsideRoot = createTempRoot("outside-dir")
        try {
            val tool = VaultDocumentTool(aiDocsRootProvider = { aiDocsRoot }, fs = fs)

            val escapeDirResp = JsonUtil.parseJsonStringToMap(
                tool.execute(
                    mapOf(
                        "action" to "save",
                        "filename" to "leak.txt",
                        "content" to "nope",
                        "targetDir" to outsideRoot
                    )
                )
            )
            assertEquals(false, escapeDirResp["ok"])
            assertEquals(true, escapeDirResp["blocked"])

            val traversalResp = JsonUtil.parseJsonStringToMap(
                tool.execute(
                    mapOf(
                        "action" to "save",
                        "filename" to "../escape.txt",
                        "content" to "nope"
                    )
                )
            )
            assertEquals(false, traversalResp["ok"])
            assertEquals(true, traversalResp["blocked"])

            val readTraversalResp = JsonUtil.parseJsonStringToMap(
                tool.execute(
                    mapOf(
                        "action" to "read",
                        "path" to "../outside-secret.txt"
                    )
                )
            )
            assertEquals(false, readTraversalResp["ok"])
            assertEquals(true, readTraversalResp["blocked"])
        } finally {
            fs.delete(aiDocsRoot, recursive = true)
            fs.delete(outsideRoot, recursive = true)
        }
    }

    @Test
    fun buildPromptContextLiveScansManifestKeywordHitsAndMemoryIntent() {
        val fs = PlatformFileSystem()
        val aiDocsRoot = createTempRoot("ai-memory-prompt")
        try {
            // Empty directory returns blank context
            assertEquals("", VaultDocumentTool.buildPromptContext(aiDocsRoot, "hello", fs = fs))

            fs.writeText(
                fs.resolve(aiDocsRoot, "personal-info.md"),
                "Name: Jane Doe\nPreferred Airline: Delta\nHome Airport: ORD\n"
            )
            fs.writeText(
                fs.resolve(aiDocsRoot, "project-notes.md"),
                "Project Helios launches on May 14 with budget 250000 USD."
            )
            // Hidden file and binary file should not be read as text excerpts
            fs.writeText(fs.resolve(aiDocsRoot, ".hidden-secret.md"), "should be ignored")
            fs.writeBytes(fs.resolve(aiDocsRoot, "diagram.png"), byteArrayOf(1, 2, 3, 4))

            // 1. Unrelated query still gets a compact manifest without dumping irrelevant file bodies
            val unrelated = VaultDocumentTool.buildPromptContext(aiDocsRoot, "What is the capital of France?", fs = fs)
            assertTrue(unrelated.contains("Saved AI Memory files"))
            assertTrue(unrelated.contains("personal-info.md"))
            assertTrue(unrelated.contains("project-notes.md"))
            assertFalse(unrelated.contains(".hidden-secret.md"))
            assertFalse(unrelated.contains("Project Helios launches"))

            // 2. Keyword query injects matched snippet live
            val matched = VaultDocumentTool.buildPromptContext(aiDocsRoot, "When does Helios launch?", fs = fs)
            assertTrue(matched.contains("[AI Memory: project-notes.md]"))
            assertTrue(matched.contains("May 14"))
            assertFalse(matched.contains("[AI Memory: diagram.png]"))

            // 3. Explicit memory-intent query surfaces priority profile/personal files even without literal term hits
            val memoryIntent = VaultDocumentTool.buildPromptContext(aiDocsRoot, "What do you remember about me?", fs = fs)
            assertTrue(memoryIntent.contains("[AI Memory: personal-info.md]"))
            assertTrue(memoryIntent.contains("Jane Doe"))

            // 4. Small local budget stays compact
            val smallBudget = VaultDocumentTool.buildPromptContext(
                aiDocsRoot = aiDocsRoot,
                query = "What do you remember about me?",
                isSmallLocal = true,
                fs = fs
            )
            assertTrue(smallBudget.length <= 1400)
            assertTrue(smallBudget.contains("personal-info.md"))
        } finally {
            fs.delete(aiDocsRoot, recursive = true)
        }
    }
}
