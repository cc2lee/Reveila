# Cline Workspace & Project Rules

## 1. Strict Workspace Boundary (CRITICAL)
- **Root Lock:** Only read, search, list, create, or modify files inside the current workspace root directory.
- **No Parent Traversal:** Never use `..` in file paths or terminal commands to navigate outside the workspace root.
- **No System/Home Scanning:** Never access `C:\`, `C:\Users\`, Desktop, Documents, Downloads, or unrelated drives/directories.
- **Out-of-Bounds Dependencies:** If a task appears to require inspecting an external SDK (e.g., `C:\IDE\Android\SDK\`), ask for explicit permission before running any command referencing that path.

## 2. Build System & Tooling
- **Build Tool:** Use **Gradle with Kotlin DSL** (`build.gradle.kts`, `settings.gradle.kts`). Never introduce Maven (`pom.xml`) or Groovy (`build.gradle`) scripts.
- **Shell / Hooks:** Assume Windows 11 with **PowerShell 7 (`pwsh.exe`)** for scripts and Git hooks. Do not use legacy `powershell.exe` syntax or bash-only commands unless explicitly inside a cross-platform script.
- **Ignore Generated Artifacts:** Never scan or edit `build/`, `.gradle/`, `.kotlin/`, `node_modules/`, or `cmake-build-*/` directories.

## 3. Architecture & Language Conventions
- **Backend / Core:** Java 17/21 and Spring Boot 3.5.9 (where applicable); keep module boundaries clean and aligned with existing ADRs (e.g., ADR 0013 broker/RBAC security patterns, ADR 0021 Server-Driven UI).
- **Multiplatform:** Kotlin Multiplatform (KMP) and Compose Multiplatform for shared core and UI logic. Preserve existing `commonMain`, `androidMain`, `desktopMain` / `jvmMain` source-set separations.
- **Native / JNI Bridge:** C++ JNI and CMake for `llama.cpp` bindings (`libllama_jni.so`). Do not alter JNI function signatures or CMake toolchain paths without explicitly confirming the matching Kotlin/Java `external` declarations.
- **Database / Storage:** PostgreSQL with `pgvector` for vector/embedding storage.

## 4. Safe Execution & Verification
- Before making multi-file refactors across Gradle modules or JNI boundaries, summarize the plan and affected files in Plan mode first.
- Prefer running targeted Gradle tasks (e.g., `:module:compileKotlin`, `:module:test`) rather than full clean builds unless requested.