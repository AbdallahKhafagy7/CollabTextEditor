# Collaborative Plain Text Editor — Technical Report

## 1. Architecture & Design

### Two-Layer Tree CRDT
The document model uses a custom two-layer CRDT implemented in `src/main/java/crdt/`:
- **Outer layer (`BlockCRDT`)**: Orders blocks (each block holds up to 10 lines) via a **slot tree** rooted at `0:0000000000` (`rootSlot`). Each `Slot` stores its `id`, `parent`, `children` (sorted descending by `BlockId`), and at most one `BlockNode` (`block`). Document order is computed by pre-order DFS over `rootSlot`, skipping empty slots and tombstoned (`deleted`) blocks.
- **Inner layer (`CharacterCRDT`)**: Each `BlockNode` owns an independent `CharacterCRDT` causal tree rooted at `0:0000000000`. Characters are attached under `parentId` with `children` sorted descending by `CharacterId`, and visible text is obtained by pre-order DFS skipping tombstones.
- **Unified replica & snapshot (`DocumentReplica` / `DocumentSnapshot`)**: `DocumentReplica` extends `BlockCRDT` with dependency parking buffers (`pendingBlock` and `pendingChars`), ensuring out-of-order network deliveries never throw and are automatically drained when missing parent slots, blocks, or characters arrive. The exact same `DocumentReplica` and `DocumentSnapshot` classes are shared across:
  1. Client (`CollaborativeDocumentController`)
  2. Server (`DocumentHub`, one `DocumentReplica` per active `docId`)
  3. SQLite persistence (`DatabaseManager.saveSnapshot` / `loadSnapshot`)
  4. Offline convergence harness (`ConvergenceTest`)

### Lamport Clock & Tie-Breaking
`LocalClock` maintains a per-client counter formatted as a 10-digit zero-padded string (`%010d`), so lexicographical string comparison matches numeric order. Every remote operation and snapshot load updates the local clock via `observe()`. Both `CharacterId` and `BlockId` compare `(clock, userId)`: higher `clock` wins, with `userId` breaking ties deterministically.

### Tombstones & Per-Attribute LWW Stamps
- **Characters (`CharacterNode`)**: Store `value`, `author` (`userId`), `deleted`, `bold`, `italic`, and three independent Last-Writer-Wins (LWW) `CharacterId` stamps: `delOp` (for `DELETE`/`RESTORE`), `boldOp`, and `italicOp` (for `FORMAT`). An update applies only when `opId.compareTo(stamp) > 0`. `INSERT` never resurrects an existing `charId`.
- **Blocks (`BlockNode`)**: Store `slot`, `slotOp` (LWW stamp for `INSERT_BLOCK`/`MOVE`), `deleted`, and `delOp` (LWW stamp for `DELETE_BLOCK`/`RESTORE_BLOCK`).

---

## 2. Deterministic Conflict Rules

| # | Concurrency Case | Deterministic Resolution Rule |
|---|---|---|
| 1 | **Same-position inserts** | Concurrent `INSERT` ops share the same `parentId`. Sibling `children` are sorted descending by `CharacterId` `(clock, userId)`, so the higher Lamport clock (then higher `userId`) always orders first. |
| 2 | **Delete vs insert** | Deleted characters and blocks stay in the tree as tombstones (`deleted = true`). Concurrent inserts referencing a deleted parent attach cleanly; `INSERT` is idempotent and never resurrects deleted nodes. |
| 3 | **Overlapping formatting (bold/italic)** | `FORMAT` updates `bold` and `italic` independently using per-attribute LWW stamps (`boldOp`, `italicOp`). Higher `opId` wins per attribute per character, so concurrent bold and italic edits both survive. |
| 4 | **Concurrent block splits** | `localSplitBlock` inserts a new block under the current block's `slot`, deletes the suffix characters from the original block, and inserts copies into the new block. Every copy stores `origin` = the id of the original character. If two users split the same block at once, the same original gets two visible copies; rule: **among the visible copies of one original, only the copy with the highest `CharacterId` is shown** (`BlockCRDT.isShadowed`). Every replica sees the same copies, so every replica hides the same ones and no text is duplicated. Deleting a character also deletes its hidden copies, so they never reappear. |
| 5 | **Concurrent block merges** | `localMergeWithPrevious` appends copies (with `origin`) of the current block's visible characters to the previous visible block and emits `DELETE_BLOCK`. Two concurrent merges of the same block create two copies of each character; the same highest-id rule as row 4 shows only one. Tombstones and LWW `delOp` keep everything else consistent. |
| 6 | **Block delete vs edits inside the block** | Deleted `BlockNode`s remain in `blockMap` with their `CharacterCRDT` intact. `DocumentReplica.apply(blockId, op)` routes character ops into deleted blocks silently; if `RESTORE_BLOCK` later wins (`opId > delOp`), those edits reappear in order. |
| 7 | **Copy/paste vs concurrent edits** | `localPasteText` emits a single undo group of sequential `INSERT` ops (and `INSERT_BLOCK` on `\n`), each linked to its causal parent. Concurrent remote edits interleave deterministically via causal parent links and descending ID order. |
| 8 | **Concurrent block moves** | `MOVE` creates a new slot under `parentSlot` keyed by `op.opId` and updates `b.slot`/`b.slotOp` only if `op.opId > b.slotOp`. Old slots become empty (skipped in DFS), so all replicas converge on the single highest-`opId` position with no cycles or duplicates. |
| 9 | **Undo/redo vs remote edits** | Undo/redo generates inverse ops (`DELETE` ↔ `RESTORE`, `FORMAT` to `prevValue`, `INSERT_BLOCK` ↔ `DELETE_BLOCK`, `MOVE` to `prevSlot`) with **fresh** `opId`s. As normal LWW ops, they only overwrite older stamps and yield to newer remote ops. |
| 10 | **Concurrent Replace All / typing inside a match** | `localReplaceAllText` deletes only the exact matched `CharacterId`s per block and inserts replacement chars after the preceding visible char (keeping the first char's `bold`/`italic`). Characters typed concurrently inside or next to a match have distinct IDs and survive on all replicas. |

---

## 3. Block-Start Rule
A block holds up to 10 lines (`BlockCRDT.MAX_BLOCK_LINES = 10`). `Enter` (and every `\n` in pasted or imported text) inserts a `'\n'` character inside the current block; once the block already has 10 lines, `Enter` splits it and a new block starts. So a long document is stored as blocks of 10 lines each, with the last block holding the remainder. `Ctrl+Enter` splits the block at the caret explicitly (Split block operation).

---

## 4. Undo/Redo Design
- **Per-client stack (`UndoRedoManager`)**: Stores `Entry` groups (one user action = one entry), capped at `CAP = 50`. Stack state is strictly local and never synced over the network.
- **Inverse ops with fresh `opId`s**: `CollaborativeDocumentController.invert()` walks an entry in reverse and emits inverse character/block ops stamped with fresh `localClock.next()` / `freshBlockId()` IDs, broadcasting them as ordinary operations.
- **Shared stack behavior**: Remote operations received from collaborators are also pushed onto the local undo stack (`pushUndo`, without clearing redo); any new local edit clears the redo stack (`pushLocal`).
- **Remote actions undo as one unit**: every op carries a `group` id (one per user action). Consecutive remote ops with the same `group` are added to one undo entry, so undoing a collaborator's paste removes the whole pasted text, not one character.

---

## 5. Database Schema (SQLite)
Defined in `src/main/java/Database/DatabaseManager.java` (`collaborative_editor.db`). IDs are stored as `"userId:clock"`:

- **`documents`**: `(doc_id TEXT PRIMARY KEY, name TEXT NOT NULL)`
- **`sharing_codes`**: `(code TEXT PRIMARY KEY, doc_id TEXT NOT NULL, role TEXT NOT NULL)` (`role` is `'EDITOR'` or `'VIEWER'`)
- **`blocks`**: `(doc_id TEXT NOT NULL, block_id TEXT NOT NULL, slot TEXT, slot_op TEXT, deleted INTEGER NOT NULL, del_op TEXT, PRIMARY KEY (doc_id, block_id))`
- **`slots`**: `(doc_id TEXT NOT NULL, slot_id TEXT NOT NULL, parent TEXT, PRIMARY KEY (doc_id, slot_id))`
- **`chars`**: `(doc_id TEXT NOT NULL, block_id TEXT NOT NULL, char_id TEXT NOT NULL, parent_id TEXT, value TEXT, code INTEGER NOT NULL, author INTEGER NOT NULL, deleted INTEGER NOT NULL, bold INTEGER NOT NULL, italic INTEGER NOT NULL, del_op TEXT, bold_op TEXT, italic_op TEXT, origin TEXT, PRIMARY KEY (doc_id, block_id, char_id))` (`origin` = original char of a split/merge copy)

---

## 6. Bonus Features
- **2.1 Convergence Test Harness (`ConvergenceTest.java`)**: Simulates 3–4 replicas over a randomized delay/reordering network with ~20% duplicate packet delivery across 11 scenarios (`a`–`k`; `j` and `k` check concurrent merges without duplication, remote-paste undo and the 10-line block rule), verifying `pendingCount() == 0` and byte-for-byte identical `DocumentReplica.dump()` across all replicas.
- **2.2 Authorship Highlighting (`EditorUI`)**: The **Authors** toolbar toggle colors text by author using an 8-color palette (`AUTHOR_PALETTE[rank % 8]`) ordered by sorted distinct `author` IDs across the whole document (including tombstones so all clients assign identical colors) and displays an **Authors (text colors)** legend in the right-hand users panel.
- **2.3 ID-Targeted Replace All (`Find/Replace`, `Ctrl+H`)**: Searches within each block individually, deletes only the exact matched `CharacterId`s, inserts the replacement chain inheriting the first matched character's `bold`/`italic` styling, and records the entire replacement as one undo entry while preserving concurrent typing inside matches.

---

## 7. Known Limitations
1. **Single-block selection & Replace All**: Text selection and `Find/Replace` matches do not span across block boundaries (they do span lines inside one block).
2. **Block size after merges / concurrent Enter**: A merge (Backspace at the start of a block) or two users pressing Enter in the same nearly full block at once can leave a block with more than 10 lines; the next Enter in it starts a new block. A short document (or the last block) can have fewer than 2 lines.
3. **Shared undo stack ordering**: Undoing your own edit after remote edits arrive requires pressing `Ctrl+Z` multiple times because incoming remote operations sit on top of the local undo stack.

---

## 8. 10-Line Examiner Demo Script
1. Start the server: run `Server_DB_Init` (`localhost:8080`, WebSocket `/ws`).
2. Launch Client 1 (`ui.EditorUI`), click **Create New Session**, enter username `Alice`, click **Create**, and copy the **Editor** and **Viewer** codes from the top bar.
3. Launch Client 2 (`ui.EditorUI`), click **Join Existing Session**, enter `Bob` and the **Editor** code; launch Client 3, join as `Carol` using the **Viewer** code (verify toolbar edit buttons and typing are disabled).
4. In Alice and Bob's windows, type concurrently on the same line, press `Enter` to add lines (a new block starts every 10 lines; `Ctrl+Enter` splits a block), and toggle **B** / **I** formatting over overlapping ranges—confirm both windows converge identically with distinct cursor colors.
5. Click **▲ Block** / **▼ Block** (or press `Alt+Up` / `Alt+Down`) in Alice's window to reorder a paragraph and verify Bob and Carol update immediately.
6. Click **Authors** in Alice's toolbar to show per-author text colors and the **Authors (text colors)** legend in the users panel.
7. Press `Ctrl+H` (or click **Find/Replace**), replace a word across blocks via **Replace All**, and press `Ctrl+Z` once to undo the whole Replace All atomically.
8. Click **Rename**, give the document a name, then stop and restart `Server_DB_Init`.
9. Reopen Client 1 (`ui.EditorUI`), click **Open File** -> **Show files**, and open the renamed document to verify full SQLite persistence across server restarts.
10. Run the convergence harness in terminal: `javac -d out src/main/java/crdt/*.java src/main/java/ConvergenceTest.java` then `java -cp out ConvergenceTest 1 30` (or `ConvergenceTest 1`).
