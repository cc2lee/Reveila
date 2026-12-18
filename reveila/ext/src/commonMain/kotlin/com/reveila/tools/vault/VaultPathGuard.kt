package com.reveila.tools.vault
import com.reveila.system.io.PlatformFileSystem

/**
 * Deterministic filesystem sandbox guardrail that restricts AI agent file operations
 * to an explicit allowlist of Knowledge Vault / Reference Document roots.
 */
object VaultPathGuard {
    const val DEFAULT_OUTPUT_SUBFOLDER = "AI-Generated"

    private val invalidFilenameChars = Regex("[<>:\"|?*\\u0000-\\u001F]")

    /**
     * Normalizes a filesystem path to forward-slash form without trailing slash
     * (except root `/` or Windows drive root `C:/`) for reliable boundary comparisons.
     */
    fun canonicalizeForComparison(rawPath: String, fs: PlatformFileSystem = PlatformFileSystem()): String {
        val normalized = fs.normalize(rawPath.trim()).replace('\\', '/')
        return if (normalized.length > 1 && normalized.endsWith("/") && !(normalized.length == 3 && normalized[1] == ':')) {
            normalized.trimEnd('/')
        } else {
            normalized
        }
    }

    /**
     * Returns true if [candidatePath] is equal to or strictly inside any root in [allowedRoots].
     * Uses path-separator boundary checks so `/vault-other` never matches `/vault`, and rejects `..` traversal.
     */
    fun isPathWithinAllowedRoots(
        candidatePath: String,
        allowedRoots: List<String>,
        fs: PlatformFileSystem = PlatformFileSystem()
    ): Boolean {
        if (candidatePath.isBlank() || allowedRoots.isEmpty()) return false
        val rawForward = candidatePath.replace('\\', '/')
        if (rawForward.split('/').any { it == ".." }) return false

        val candidate = canonicalizeForComparison(candidatePath, fs)
        return allowedRoots.any { root ->
            if (root.isBlank()) return@any false
            val normRoot = canonicalizeForComparison(root, fs)
            if (normRoot.isEmpty()) return@any false
            val ignoreCase = isWindowsStylePath(normRoot) || isWindowsStylePath(candidate)
            if (candidate.equals(normRoot, ignoreCase = ignoreCase)) {
                true
            } else {
                val prefix = if (normRoot.endsWith("/")) normRoot else "$normRoot/"
                candidate.startsWith(prefix, ignoreCase = ignoreCase)
            }
        }
    }

    /**
     * Resolves the default AI-generated document output directory inside [vaultRoot].
     */
    fun resolveDefaultOutputDir(
        vaultRoot: String,
        subfolder: String = DEFAULT_OUTPUT_SUBFOLDER,
        fs: PlatformFileSystem = PlatformFileSystem()
    ): String {
        require(vaultRoot.isNotBlank()) { "Vault root directory must not be blank." }
        val cleanSub = sanitizeRelativeSubfolder(subfolder)
        return if (cleanSub.isEmpty()) {
            fs.normalize(vaultRoot)
        } else {
            fs.toSafePath(vaultRoot, cleanSub)
        }
    }

    /**
     * Resolves a directory inside the dedicated AI Generated Docs root [aiDocsRoot].
     * Unlike [resolveDefaultOutputDir], [aiDocsRoot] is already the top-level AI Generated Docs
     * directory (decoupled from the swappable Knowledge Vault), so an empty [subfolder] — or a
     * redundant `"AI-Generated"` subfolder when [aiDocsRoot] is already the AI docs root —
     * resolves directly to [aiDocsRoot] instead of double-nesting `AI-Generated/AI-Generated`.
     */
    fun resolveAiDocsDir(
        aiDocsRoot: String,
        subfolder: String = "",
        fs: PlatformFileSystem = PlatformFileSystem()
    ): String {
        require(aiDocsRoot.isNotBlank()) { "AI Generated Docs directory must not be blank." }
        val cleanSub = normalizeAiDocsSubfolder(subfolder)
        return if (cleanSub.isEmpty()) {
            fs.normalize(aiDocsRoot)
        } else {
            fs.toSafePath(aiDocsRoot, cleanSub)
        }
    }

    /**
     * Resolves and validates a target file path inside the dedicated AI Generated Docs root
     * [aiDocsRoot] (or an explicitly allowed [explicitTargetDir]).
     */
    fun resolveSafeAiDocsSavePath(
        aiDocsRoot: String,
        filename: String,
        subfolder: String = "",
        explicitTargetDir: String? = null,
        extraAllowedRoots: List<String> = emptyList(),
        fs: PlatformFileSystem = PlatformFileSystem()
    ): String {
        require(aiDocsRoot.isNotBlank()) { "AI Generated Docs directory must not be blank." }
        val cleanFilename = sanitizeFilename(filename)
        val allowedRoots = (listOf(aiDocsRoot) + extraAllowedRoots).filter { it.isNotBlank() }

        val targetDir = if (!explicitTargetDir.isNullOrBlank()) {
            val normalizedTarget = fs.normalize(explicitTargetDir.trim())
            if (!isPathWithinAllowedRoots(normalizedTarget, allowedRoots, fs)) {
                throw SecurityException(
                    "Access denied: target directory '$explicitTargetDir' is outside allowed AI Generated Docs / Knowledge Vault roots."
                )
            }
            normalizedTarget
        } else {
            resolveAiDocsDir(aiDocsRoot, subfolder, fs)
        }

        val resolvedFile = fs.toSafePath(targetDir, cleanFilename)
        if (!isPathWithinAllowedRoots(resolvedFile, allowedRoots, fs)) {
            throw SecurityException(
                "Access denied: resolved path '$resolvedFile' escapes allowed AI Generated Docs / Knowledge Vault roots."
            )
        }
        return resolvedFile
    }

    /**
     * Resolves and validates a relative or absolute file path for reading/deleting inside
     * [aiDocsRoot] (or [extraAllowedRoots]).
     */
    fun resolveSafeAiDocsReadPath(
        aiDocsRoot: String,
        rawPath: String,
        subfolder: String = "",
        extraAllowedRoots: List<String> = emptyList(),
        fs: PlatformFileSystem = PlatformFileSystem()
    ): String {
        require(aiDocsRoot.isNotBlank()) { "AI Generated Docs directory must not be blank." }
        val trimmed = rawPath.trim()
        require(trimmed.isNotEmpty()) { "Document path must not be blank." }
        if (trimmed.replace('\\', '/').split('/').any { it == ".." }) {
            throw SecurityException("Invalid path '$rawPath': '..' traversal is not allowed.")
        }
        val allowedRoots = (listOf(aiDocsRoot) + extraAllowedRoots).filter { it.isNotBlank() }
        val isAbsolute = trimmed.startsWith("/") || trimmed.startsWith("\\") || isWindowsStylePath(trimmed)
        val resolved = if (isAbsolute) {
            fs.normalize(trimmed)
        } else {
            val baseDir = resolveAiDocsDir(aiDocsRoot, subfolder, fs)
            val cleanRel = normalizeAiDocsRelativePath(trimmed)
            fs.toSafePath(baseDir, cleanRel)
        }
        if (!isPathWithinAllowedRoots(resolved, allowedRoots, fs)) {
            throw SecurityException(
                "Access denied: path '$rawPath' is outside allowed AI Generated Docs / Knowledge Vault roots."
            )
        }
        return resolved
    }

    private fun normalizeAiDocsSubfolder(rawSubfolder: String?): String {
        val clean = sanitizeRelativeSubfolder(rawSubfolder)
        if (clean.equals(DEFAULT_OUTPUT_SUBFOLDER, ignoreCase = true)) return ""
        val prefix = "$DEFAULT_OUTPUT_SUBFOLDER/"
        if (clean.startsWith(prefix, ignoreCase = true)) {
            return clean.substring(prefix.length)
        }
        return clean
    }

    private fun normalizeAiDocsRelativePath(rawRelative: String): String {
        val normalized = rawRelative.trim().replace('\\', '/').trim('/')
        val prefix = "$DEFAULT_OUTPUT_SUBFOLDER/"
        val stripped = if (normalized.startsWith(prefix, ignoreCase = true)) {
            normalized.substring(prefix.length)
        } else {
            normalized
        }
        val segments = stripped.split('/')
        for (seg in segments) {
            if (seg.isEmpty() || seg == "." || seg == "..") {
                throw SecurityException("Invalid path '$rawRelative': traversal segments are not allowed.")
            }
            if (invalidFilenameChars.containsMatchIn(seg)) {
                throw IllegalArgumentException("Invalid path '$rawRelative': contains unsupported characters.")
            }
        }
        return segments.joinToString("/")
    }

    /**
     * Resolves and validates a target file path for saving an AI-generated document.
     * Throws [IllegalArgumentException] on invalid filenames or [SecurityException] if the resolved
     * path escapes [vaultRoot] and [extraAllowedRoots].
     */
    fun resolveSafeSavePath(
        vaultRoot: String,
        filename: String,
        subfolder: String = DEFAULT_OUTPUT_SUBFOLDER,
        explicitTargetDir: String? = null,
        extraAllowedRoots: List<String> = emptyList(),
        fs: PlatformFileSystem = PlatformFileSystem()
    ): String {
        require(vaultRoot.isNotBlank()) { "Vault root directory must not be blank." }
        val cleanFilename = sanitizeFilename(filename)
        val allowedRoots = (listOf(vaultRoot) + extraAllowedRoots).filter { it.isNotBlank() }

        val targetDir = if (!explicitTargetDir.isNullOrBlank()) {
            val normalizedTarget = fs.normalize(explicitTargetDir.trim())
            if (!isPathWithinAllowedRoots(normalizedTarget, allowedRoots, fs)) {
                throw SecurityException(
                    "Access denied: target directory '$explicitTargetDir' is outside allowed Knowledge Vault roots."
                )
            }
            normalizedTarget
        } else {
            resolveDefaultOutputDir(vaultRoot, subfolder, fs)
        }

        val resolvedFile = fs.toSafePath(targetDir, cleanFilename)
        if (!isPathWithinAllowedRoots(resolvedFile, allowedRoots, fs)) {
            throw SecurityException(
                "Access denied: resolved path '$resolvedFile' escapes allowed Knowledge Vault roots."
            )
        }
        return resolvedFile
    }

    fun sanitizeFilename(rawFilename: String): String {
        val trimmed = rawFilename.trim()
        require(trimmed.isNotEmpty()) { "Filename must not be blank." }
        if (trimmed.contains('/') || trimmed.contains('\\') || trimmed.contains("..")) {
            throw SecurityException("Invalid filename '$rawFilename': path separators and '..' are not allowed.")
        }
        if (invalidFilenameChars.containsMatchIn(trimmed)) {
            throw IllegalArgumentException("Invalid filename '$rawFilename': contains unsupported characters.")
        }
        return trimmed
    }

    fun sanitizeRelativeSubfolder(rawSubfolder: String?): String {
        val trimmed = rawSubfolder?.trim().orEmpty().replace('\\', '/').trim('/')
        if (trimmed.isEmpty()) return ""
        val segments = trimmed.split('/')
        for (seg in segments) {
            if (seg.isEmpty() || seg == "." || seg == "..") {
                throw SecurityException("Invalid subfolder '$rawSubfolder': traversal segments are not allowed.")
            }
            if (invalidFilenameChars.containsMatchIn(seg)) {
                throw IllegalArgumentException("Invalid subfolder '$rawSubfolder': contains unsupported characters.")
            }
        }
        return segments.joinToString("/")
    }

    private fun isWindowsStylePath(path: String): Boolean {
        return path.length >= 2 && path[1] == ':' && path[0].isLetter()
    }
}
