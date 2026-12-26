Perform a read-only audit of `memory-bank/` and propose a rationalization plan. Do **not** edit, move, rename, or delete any files yet.
Check for:
1. **Superseded or overlapping ADRs:** Flag any ADRs that conflict with or are replaced by newer ones (e.g., `0008` vs. `0021`/`0022`, or earlier architecture ADRs vs. newly created ADRs).
2. **Duplicated content:** Identify overlap across `ADR/`, `Architecture/`, `Development/`, `Technical Specifications/`, and `Publish/`.
3. **Archive candidates:** Recommend files to move to `memory-bank/Archive/` or mark `Status: Superseded by ADR XXXX` instead of deleting.
4. **Index & path drift:** Note mismatches between actual files on disk, `memory-bank/README.md`, `memory-bank/decisionLog.md`, and `.clinerules/02-memory-bank.md`.


Return a concise Markdown table with: `File`, `Issue`, `Recommended Action (Keep / Merge / Mark Superseded / Archive)`, and `Target File / Notes`.
