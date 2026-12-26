Perform a read-only link and path check across `memory-bank/` and `.clinerules/`. Do **not** edit any files yet.
Check for:
1. **Broken Markdown links:** Any `[text](path)` or image/diagram links (`.md`, `.mmd`, `.svg`) pointing to files that no longer exist or were moved (including into `memory-bank/Archive/`).
2. **Stale plain-text file paths:** Any inline code references like ``memory-bank/...`` or ADR numbers/filenames inside `memory-bank/README.md`, `memory-bank/decisionLog.md`, and `.clinerules/02-memory-bank.md` that do not match actual files on disk.
3. **Orphaned files:** Any files inside `memory-bank/` that are not referenced in `memory-bank/README.md`.

Output a concise Markdown table with: `Source File`, `Line / Reference`, `Broken Target`, and `Suggested Fix`.