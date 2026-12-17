package crdt;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;


public class CollaborativeDocumentController {

    private final DocumentReplica document;
    private final LocalClock localClock;
    private final int localUserId;
    private final UndoRedoManager undoManager = new UndoRedoManager();
    private final Set<String> seen = new HashSet<>();      
    private final List<Outgoing> queued = new ArrayList<>();

    // current action
    private List<UndoRedoManager.Item> group;
    private List<Outgoing> out;

    // where the caret should go after the last action
    private BlockId resultBlock;
    private int resultCaret = -1;

    public CollaborativeDocumentController(int localUserId) {
        this.document = new DocumentReplica();
        this.localUserId = localUserId;
        this.localClock = new LocalClock(localUserId);
    }

    //getters

    public DocumentReplica getDocument() { return document; }
    public int getLocalUserId() { return localUserId; }
    public UndoRedoManager getUndoManager() { return undoManager; }
    public String renderText() { return document.getDocumentText(); }
    public BlockId getResultBlockId() { return resultBlock; }
    public int getResultCaret() { return resultCaret; }

    /** Ops created outside a user action (e.g. a fresh first block); the UI sends them. */
    public List<Outgoing> takeQueued() {
        List<Outgoing> r = new ArrayList<>(queued);
        queued.clear();
        return r;
    }

    /** After a snapshot / DB load: advance the clock past everything in the document. */
    public void loadDocument(BlockCRDT other) {
        document.loadFrom(other);
        localClock.observe(LocalClock.pad(document.maxClock()));
        undoManager.clear();
        seen.clear();
    }

    /** Id of the first visible block; creates the shared initial block (0,1) if the document is empty. */
    public BlockId createFirstBlock() {
        List<BlockNode> visible = document.getVisibleBlocks();
        if (!visible.isEmpty()) return visible.get(0).id;
        BlockId first = new BlockId(0, LocalClock.pad(1));
        if (document.findBlock(first) == null) {
            BlockOperation op = BlockOperation.insert(first, document.getRootId());
            document.apply(op);
            seen.add(blockKey(op));
            return first;
        }
        begin();
        BlockId nb = freshBlockId();
        emitBlock(BlockOperation.insert(nb, document.getRootId()));
        queued.addAll(commit(true));
        return nb;
    }

    // plumbing 

    private void begin() { group = new ArrayList<>(); out = new ArrayList<>(); }

    private int actionCounter = 0;

    private List<Outgoing> commit(boolean recordUndo) {
        List<Outgoing> r = out;
        // all ops of one action share a group id, so a remote user can undo the whole action at once
        String g = localUserId + ":" + (++actionCounter) + ":" + localClock.getCounter();
        for (Outgoing o : r) {
            if (o.charOp != null) o.charOp.group = g;
            if (o.blockOp != null) o.blockOp.group = g;
        }
        if (recordUndo && !group.isEmpty()) undoManager.pushLocal(new UndoRedoManager.Entry(group));
        group = null;
        out = null;
        return r;
    }

    private BlockId freshBlockId() { return new BlockId(localUserId, localClock.next().clock); }

    private static String charKey(Operation op) { return "C" + op.type + op.charId + op.opId; }
    private static String blockKey(BlockOperation op) { return "B" + op.type + op.blockId + op.opId; }

    private void emitChar(BlockId blockId, Operation op) {
        document.apply(blockId, op);
        seen.add(charKey(op));
        out.add(Outgoing.ofChar(blockId, op));
        group.add(UndoRedoManager.Item.ofChar(blockId, op));
    }

    private void emitBlock(BlockOperation op) {
        document.apply(op);
        seen.add(blockKey(op));
        out.add(Outgoing.ofBlock(op));
        group.add(UndoRedoManager.Item.ofBlock(op));
    }

    private BlockNode requireBlock(BlockId blockId) {
        BlockNode block = document.findBlock(blockId);
        if (block == null || block.deleted) throw new IllegalArgumentException("Block not found: " + blockId);
        return block;
    }

    private CharacterId insertChar(BlockId blockId, CharacterId parent, char c, boolean bold, boolean italic, int author) {
        return insertChar(blockId, parent, c, bold, italic, author, null);
    }

    /** origin != null: this char is a split/merge copy of origin (duplicates are hidden, see BlockCRDT). */
    private CharacterId insertChar(BlockId blockId, CharacterId parent, char c, boolean bold, boolean italic, int author,
                                   CharacterId origin) {
        CharacterId id = localClock.next();
        Operation op = Operation.insert(id, parent, c, bold, italic);
        op.author = author;
        op.origin = origin;
        emitChar(blockId, op);
        return id;
    }

    private void deleteChar(BlockId blockId, CharacterId id) {
        BlockNode b = document.findBlock(blockId);
        CharacterNode n = (b == null) ? null : b.CharacterCRDT.findNode(id);
        List<Object[]> copies = (n == null) ? new ArrayList<>() : document.copiesOf(n.key());
        emitChar(blockId, Operation.delete(id, localClock.next()));
        // hidden duplicate copies of the same char (concurrent split/merge) go too, so they cannot reappear
        for (Object[] c : copies) {
            CharacterNode dup = (CharacterNode) c[1];
            if (!dup.id.equals(id)) emitChar((BlockId) c[0], Operation.delete(dup.id, localClock.next()));
        }
    }

    private static int lineCount(BlockNode b) {
        int lines = 1;
        for (CharacterNode n : b.CharacterCRDT.getVisibleCharacters()) if (n.value == '\n') lines++;
        return lines;
    }

    /** True if one more line fits in this block (a block holds at most MAX_BLOCK_LINES lines). */
    private boolean hasRoomForLine(BlockId blockId) {
        return lineCount(document.findBlock(blockId)) < BlockCRDT.MAX_BLOCK_LINES;
    }

    private CharacterId parentForIndex(BlockNode block, int visibleIndex) {
        List<CharacterNode> visible = block.CharacterCRDT.getVisibleCharacters();
        if (visibleIndex <= 0 || visible.isEmpty()) return block.CharacterCRDT.getRootId();
        if (visibleIndex > visible.size()) visibleIndex = visible.size();
        return visible.get(visibleIndex - 1).id;
    }

    //character actions
    public List<Outgoing> localInsertChar(BlockId blockId, int visibleIndex, char value, boolean bold, boolean italic) {
        BlockNode block = requireBlock(blockId);
        begin();
        insertChar(blockId, parentForIndex(block, visibleIndex), value, bold, italic, localUserId);
        resultBlock = blockId;
        resultCaret = Math.max(0, visibleIndex) + 1;
        return commit(true);
    }

    /** Deletes the character BEFORE the 1-based visibleIndex (Backspace: caret; Delete: caret+1). */
    public List<Outgoing> localDeleteChar(BlockId blockId, int visibleIndex) {
        BlockNode block = requireBlock(blockId);
        List<CharacterNode> visible = block.CharacterCRDT.getVisibleCharacters();
        if (visibleIndex <= 0 || visibleIndex > visible.size()) return new ArrayList<>();
        begin();
        deleteChar(blockId, visible.get(visibleIndex - 1).id);
        resultBlock = blockId;
        resultCaret = visibleIndex - 1;
        return commit(true);
    }

    /** Deletes visible chars [from, to) of one block as one undo entry. */
    public List<Outgoing> localDeleteRange(BlockId blockId, int from, int to) {
        BlockNode block = requireBlock(blockId);
        List<CharacterNode> visible = new ArrayList<>(block.CharacterCRDT.getVisibleCharacters());
        from = Math.max(0, from);
        to = Math.min(to, visible.size());
        if (from >= to) return new ArrayList<>();
        begin();
        for (int i = from; i < to; i++) deleteChar(blockId, visible.get(i).id);
        resultBlock = blockId;
        resultCaret = from;
        return commit(true);
    }

    /** Explicit true/false on visible chars [from, to): one FORMAT op per char, one undo entry. */
    public List<Outgoing> localFormatRange(BlockId blockId, int from, int to, Operation.Attr attr, boolean value) {
        BlockNode block = requireBlock(blockId);
        List<CharacterNode> visible = new ArrayList<>(block.CharacterCRDT.getVisibleCharacters());
        from = Math.max(0, from);
        to = Math.min(to, visible.size());
        if (from >= to) return new ArrayList<>();
        begin();
        for (int i = from; i < to; i++) {
            CharacterNode n = visible.get(i);
            boolean cur = (attr == Operation.Attr.BOLD) ? n.bold : n.italic;
            if (cur == value) continue;
            emitChar(blockId, Operation.format(n.id, attr, value, localClock.next()));
        }
        resultBlock = blockId;
        resultCaret = to;
        return commit(true);
    }

    // block / compound actions

    /**
     * Enter: a block holds up to MAX_BLOCK_LINES lines, so Enter inserts a '\n' character inside the block.
     * When the block is already full, Enter splits it instead (a new block starts).
     */
    public List<Outgoing> localEnter(BlockId blockId, int visibleIndex) {
        requireBlock(blockId);
        if (!hasRoomForLine(blockId)) return localSplitBlock(blockId, visibleIndex);
        begin();
        BlockNode block = document.findBlock(blockId);
        insertChar(blockId, parentForIndex(block, visibleIndex), '\n', false, false, localUserId);
        resultBlock = blockId;
        resultCaret = Math.max(0, visibleIndex) + 1;
        return commit(true);
    }

    /** Split block: at the end of a block = INSERT_BLOCK; in the middle = tail deleted + copied into the new block. */
    public List<Outgoing> localSplitBlock(BlockId blockId, int visibleIndex) {
        requireBlock(blockId);
        begin();
        BlockId nb = doEnter(blockId, visibleIndex);
        resultBlock = nb;
        resultCaret = 0;
        return commit(true);
    }

    private BlockId doEnter(BlockId blockId, int visibleIndex) {
        BlockNode b = requireBlock(blockId);
        List<CharacterNode> visible = new ArrayList<>(b.CharacterCRDT.getVisibleCharacters());
        BlockId nb = freshBlockId();
        emitBlock(BlockOperation.insert(nb, b.slot));
        int idx = Math.max(0, visibleIndex);
        if (idx < visible.size()) {
            List<CharacterNode> tail = new ArrayList<>(visible.subList(idx, visible.size()));
            for (CharacterNode n : tail) deleteChar(blockId, n.id);
            CharacterId parent = document.findBlock(nb).CharacterCRDT.getRootId();
            for (CharacterNode n : tail) parent = insertChar(nb, parent, n.value, n.bold, n.italic, n.author, n.key());
        }
        return nb;
    }

    /** Backspace at position 0: copy this block's text to the end of the previous block, delete this block. */
    public List<Outgoing> localMergeWithPrevious(BlockId blockId) {
        BlockNode cur = requireBlock(blockId);
        List<BlockNode> blocks = document.getVisibleBlocks();
        int idx = blocks.indexOf(cur);
        if (idx <= 0) return new ArrayList<>();
        BlockNode prev = blocks.get(idx - 1);
        List<CharacterNode> prevVisible = prev.CharacterCRDT.getVisibleCharacters();
        int prevSize = prevVisible.size();
        CharacterId parent = prevVisible.isEmpty() ? prev.CharacterCRDT.getRootId() : prevVisible.get(prevSize - 1).id;
        List<CharacterNode> mine = new ArrayList<>(cur.CharacterCRDT.getVisibleCharacters());
        begin();
        for (CharacterNode n : mine) parent = insertChar(prev.id, parent, n.value, n.bold, n.italic, n.author, n.key());
        emitBlock(BlockOperation.delete(blockId, freshBlockId()));
        resultBlock = prev.id;
        resultCaret = prevSize;
        return commit(true);
    }

    /** Paste text at a caret; '\n' starts a new block (same as Enter). One undo entry. */
    public List<Outgoing> localPasteText(BlockId blockId, int visibleIndex, String text, boolean bold, boolean italic) {
        return localPasteText(blockId, visibleIndex, text, bold, italic, (List<Integer>) null);
    }

    /** Paste text with one optional author for every inserted character. */
    public List<Outgoing> localPasteText(BlockId blockId, int visibleIndex, String text,
                                         boolean bold, boolean italic, Integer author) {
        List<Integer> authors = author == null ? null
                : Collections.nCopies(text == null ? 0 : text.length(), author);
        return localPasteText(blockId, visibleIndex, text, bold, italic, authors);
    }

    /** Paste text with per-character authors. */
    public List<Outgoing> localPasteText(BlockId blockId, int visibleIndex, String text,
                                         boolean bold, boolean italic, List<Integer> authors) {
        int length = text == null ? 0 : text.length();
        return localPasteText(blockId, visibleIndex, text,
                Collections.nCopies(length, bold), Collections.nCopies(length, italic), authors);
    }

    /** Paste text with per-character formatting and authors. */
    public List<Outgoing> localPasteText(BlockId blockId, int visibleIndex, String text,
                                         List<Boolean> bold, List<Boolean> italic, List<Integer> authors) {
        requireBlock(blockId);
        if (text == null || text.isEmpty()) return new ArrayList<>();
        begin();
        BlockId curBlock = blockId;
        int curIdx = Math.max(0, visibleIndex);
        CharacterId parent = parentForIndex(document.findBlock(curBlock), curIdx);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\r') continue;
            if (c == '\n' && hasRoomForLine(curBlock)) {
                parent = insertChar(curBlock, parent, '\n', false, false, localUserId);
                curIdx++;
            } else if (c == '\n') {
                curBlock = doEnter(curBlock, curIdx);
                curIdx = 0;
                parent = document.findBlock(curBlock).CharacterCRDT.getRootId();
            } else if (c >= 32 && c != 127) {
                boolean charBold = bold != null && i < bold.size() && Boolean.TRUE.equals(bold.get(i));
                boolean charItalic = italic != null && i < italic.size() && Boolean.TRUE.equals(italic.get(i));
                int charAuthor = authors != null && i < authors.size() && authors.get(i) != null
                        ? authors.get(i) : localUserId;
                parent = insertChar(curBlock, parent, c, charBold, charItalic, charAuthor);
                curIdx++;
            }
        }
        resultBlock = curBlock;
        resultCaret = curIdx;
        return commit(true);
    }

    /** Import: delete every block, then build the new document (with <b>/<i> tags) as ordinary ops. */
    public List<Outgoing> localReplaceAll(String serialized) {
        begin();
        for (BlockNode b : new ArrayList<>(document.getVisibleBlocks())) {
            emitBlock(BlockOperation.delete(b.id, freshBlockId()));
        }
        BlockId first = freshBlockId();
        emitBlock(BlockOperation.insert(first, document.getRootId()));
        BlockId cur = first;
        CharacterId parent = document.findBlock(cur).CharacterCRDT.getRootId();
        boolean bold = false, italic = false;
        String s = serialized == null ? "" : serialized;
        for (int i = 0; i < s.length(); ) {
            if (s.startsWith("<b>", i)) { bold = true; i += 3; continue; }
            if (s.startsWith("</b>", i)) { bold = false; i += 4; continue; }
            if (s.startsWith("<i>", i)) { italic = true; i += 3; continue; }
            if (s.startsWith("</i>", i)) { italic = false; i += 4; continue; }
            char c;
            if (s.startsWith("&lt;", i)) { c = '<'; i += 4; }
            else if (s.startsWith("&gt;", i)) { c = '>'; i += 4; }
            else if (s.startsWith("&amp;", i)) { c = '&'; i += 5; }
            else { c = s.charAt(i++); }
            if (c == '\r') continue;
            if (c == '\n' && hasRoomForLine(cur)) {
                parent = insertChar(cur, parent, '\n', bold, italic, localUserId);
            } else if (c == '\n') {
                BlockId nb = freshBlockId();
                emitBlock(BlockOperation.insert(nb, document.findBlock(cur).slot));
                cur = nb;
                parent = document.findBlock(cur).CharacterCRDT.getRootId();
            } else {
                parent = insertChar(cur, parent, c, bold, italic, localUserId);
            }
        }
        resultBlock = first;
        resultCaret = 0;
        return commit(true);
    }

    private int lastReplaceCount;
    public int getLastReplaceCount() { return lastReplaceCount; }

    public List<Outgoing> localReplaceAllText(String find, String replacement, boolean matchCase) {
        lastReplaceCount = 0;
        if (find == null || find.isEmpty()) return new ArrayList<>();
        String repl = replacement == null ? "" : replacement;
        begin();
        for (BlockNode b : new ArrayList<>(document.getVisibleBlocks())) {
            List<CharacterNode> vis = new ArrayList<>(b.CharacterCRDT.getVisibleCharacters());
            int i = 0;
            while (i + find.length() <= vis.size()) {
                boolean hit = true;
                for (int k = 0; k < find.length() && hit; k++) {
                    char x = vis.get(i + k).value, y = find.charAt(k);
                    hit = matchCase ? x == y : Character.toLowerCase(x) == Character.toLowerCase(y);
                }
                if (!hit) { i++; continue; }
                CharacterNode first = vis.get(i);
                CharacterId parent = (i == 0) ? b.CharacterCRDT.getRootId() : vis.get(i - 1).id;
                for (int k = 0; k < find.length(); k++) deleteChar(b.id, vis.get(i + k).id);
                for (int k = 0; k < repl.length(); k++) {
                    char c = repl.charAt(k);
                    if (c < 32 || c == 127) continue;
                    parent = insertChar(b.id, parent, c, first.bold, first.italic, localUserId);
                }
                lastReplaceCount++;
                i += find.length();
            }
        }
        resultBlock = null;
        resultCaret = -1;
        return commit(true);
    }

    public List<Outgoing> localDeleteBlock(BlockId blockId) {
        requireBlock(blockId);
        begin();
        emitBlock(BlockOperation.delete(blockId, freshBlockId()));
        resultBlock = blockId;
        resultCaret = 0;
        return commit(true);
    }

    /** Move a block to directly after afterBlockId (null = to the very top). */
    public List<Outgoing> localMoveBlock(BlockId blockId, BlockId afterBlockId) {
        requireBlock(blockId);
        BlockId parentSlot = document.getRootId();
        if (afterBlockId != null) {
            BlockNode after = document.findBlock(afterBlockId);
            if (after == null) return new ArrayList<>();
            parentSlot = after.slot;
        }
        begin();
        emitBlock(BlockOperation.move(blockId, parentSlot, freshBlockId()));
        resultBlock = blockId;
        resultCaret = -1;
        return commit(true);
    }

    // remote
    public void applyRemoteCharOperation(BlockId blockId, Operation op) {
        localClock.observe(op.charId);
        localClock.observe(op.opId);
        if (!seen.add(charKey(op))) return;                      // duplicate delivery
        document.apply(blockId, op);
        pushRemote(UndoRedoManager.Item.ofChar(blockId, op), op.group);   // remote edits are undoable; redo is kept
    }

    public void applyRemoteBlockOperation(BlockOperation op) {
        localClock.observe(op.blockId == null ? null : op.blockId.clock);
        localClock.observe(op.opId == null ? null : op.opId.clock);
        if (!seen.add(blockKey(op))) return;
        document.apply(op);
        pushRemote(UndoRedoManager.Item.ofBlock(op), op.group);
    }

    // remote ops of one action (same group id, e.g. a paste) form ONE undo entry
    private String lastRemoteGroup;
    private UndoRedoManager.Entry lastRemoteEntry;

    private void pushRemote(UndoRedoManager.Item item, String grp) {
        if (grp != null && grp.equals(lastRemoteGroup) && undoManager.peekUndo() == lastRemoteEntry) {
            lastRemoteEntry.items.add(item);
            return;
        }
        List<UndoRedoManager.Item> items = new ArrayList<>();
        items.add(item);
        lastRemoteEntry = new UndoRedoManager.Entry(items);
        lastRemoteGroup = grp;
        undoManager.pushUndo(lastRemoteEntry);
    }

    // undo / redo

    public List<Outgoing> undo() {
        UndoRedoManager.Entry e = undoManager.popUndo();
        if (e == null) return new ArrayList<>();
        begin();
        UndoRedoManager.Entry inverse = invert(e);
        undoManager.pushRedo(inverse);
        return commit(false);
    }

    public List<Outgoing> redo() {
        UndoRedoManager.Entry e = undoManager.popRedo();
        if (e == null) return new ArrayList<>();
        begin();
        UndoRedoManager.Entry inverse = invert(e);
        undoManager.pushUndo(inverse);
        return commit(false);
    }

    /** Applies + records the inverse of every item (last first) with FRESH opIds; returns them as an entry. */
    private UndoRedoManager.Entry invert(UndoRedoManager.Entry e) {
        resultBlock = null;
        resultCaret = -1;
        for (int i = e.items.size() - 1; i >= 0; i--) {
            UndoRedoManager.Item it = e.items.get(i);
            if (it.charOp != null) {
                Operation o = it.charOp;
                Operation inv = null;
                switch (o.type) {
                    case INSERT:  inv = Operation.delete(o.charId, localClock.next()); break;
                    case DELETE:  inv = Operation.restore(o.charId, localClock.next()); break;
                    case RESTORE: inv = Operation.delete(o.charId, localClock.next()); break;
                    case FORMAT:  inv = Operation.format(o.charId, o.attr, o.prevValue, localClock.next()); break;
                }
                if (inv != null) {
                    emitChar(it.blockId, inv);
                    resultBlock = it.blockId;
                }
            } else {
                BlockOperation o = it.blockOp;
                BlockOperation inv = null;
                switch (o.type) {
                    case INSERT_BLOCK:  inv = BlockOperation.delete(o.blockId, freshBlockId()); break;
                    case DELETE_BLOCK:  inv = BlockOperation.restore(o.blockId, freshBlockId()); break;
                    case RESTORE_BLOCK: inv = BlockOperation.delete(o.blockId, freshBlockId()); break;
                    case MOVE:
                        if (o.prevSlot != null) inv = BlockOperation.move(o.blockId, o.prevSlot, freshBlockId());
                        break;
                }
                if (inv != null) {
                    emitBlock(inv);
                    if (inv.type != BlockOperation.Type.DELETE_BLOCK) resultBlock = o.blockId;
                }
            }
        }
        return new UndoRedoManager.Entry(group);
    }
}
