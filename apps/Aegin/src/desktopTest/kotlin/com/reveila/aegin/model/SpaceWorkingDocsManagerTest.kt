package com.reveila.aegin.model

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SpaceWorkingDocsManagerTest {

    @Test
    fun isolatesWorkingDocsPerSpaceAndReflectsExternalOsEditsLive() {
        val tempRoot = Files.createTempDirectory("aegin-working-test").toFile()
        try {
            val financeDir = SpaceWorkingDocsManager.resolveSpaceDir(tempRoot, "nov-finances", createIfMissing = true)
            val stmt = File(financeDir, "statement.txt")
            stmt.writeText("11/02 RaceTrac -43.92\n11/06 Instant Transfer -421.40")

            val financeCtx = SpaceWorkingDocsManager.buildPromptContext(tempRoot, "nov-finances")
            assertTrue(financeCtx.contains("statement.txt"))
            assertTrue(financeCtx.contains("RaceTrac"))
            assertTrue(financeCtx.contains("Do NOT modify the Reference Library"))

            // Other space remains completely isolated
            val otherCtx = SpaceWorkingDocsManager.buildPromptContext(tempRoot, "main-space")
            assertEquals("", otherCtx)

            // Deleting the file via OS file manager is reflected immediately on next live read
            stmt.delete()
            val afterDeleteCtx = SpaceWorkingDocsManager.buildPromptContext(tempRoot, "nov-finances")
            assertEquals("", afterDeleteCtx)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun oversizedSpaceWorkingFolderFallsBackToManifest() {
        val tempRoot = Files.createTempDirectory("aegin-working-manifest").toFile()
        try {
            val spaceDir = SpaceWorkingDocsManager.resolveSpaceDir(tempRoot, "big-project", createIfMissing = true)
            for (i in 1..12) {
                File(spaceDir, "draft_$i.txt").writeText("Draft $i notes for big project.")
            }

            val ctx = SpaceWorkingDocsManager.buildPromptContext(tempRoot, "big-project", maxInlineFiles = 10)
            assertTrue(ctx.contains("Manifest (oversized working set"))
            assertTrue(ctx.contains("draft_1.txt"))
            assertTrue(ctx.contains("draft_12.txt"))
            assertFalse(ctx.contains("[Working File 1/12:"))
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
