package crdt;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/** Per-client undo/redo stacks. An entry is a list of ops (one user action). Nothing here is ever sent. */
public class UndoRedoManager {
    public static final int CAP = 50;

    public static class Item {
        public final BlockId blockId;          // block of a char op, or the block itself
        public final Operation charOp;         // exactly one of charOp / blockOp is set
        public final BlockOperation blockOp;

        private Item(BlockId blockId, Operation charOp, BlockOperation blockOp) {
            this.blockId = blockId;
            this.charOp = charOp;
            this.blockOp = blockOp;
        }
        public static Item ofChar(BlockId blockId, Operation op) { return new Item(blockId, op, null); }
        public static Item ofBlock(BlockOperation op) { return new Item(op.blockId, null, op); }
    }

    public static class Entry {
        public final List<Item> items;
        public Entry(List<Item> items) { this.items = new ArrayList<>(items); }
    }

    private final Deque<Entry> undoStack = new ArrayDeque<>();
    private final Deque<Entry> redoStack = new ArrayDeque<>();

    /** New local action: clears redo. */
    public void pushLocal(Entry e) {
        pushUndo(e);
        redoStack.clear();
    }

    /** Remote op (or a redo result): does not touch redo. */
    public void pushUndo(Entry e) {
        undoStack.addFirst(e);
        while (undoStack.size() > CAP) undoStack.removeLast();
    }

    public void pushRedo(Entry e) {
        redoStack.addFirst(e);
        while (redoStack.size() > CAP) redoStack.removeLast();
    }

    public Entry peekUndo() { return undoStack.peekFirst(); }
    public Entry popUndo() { return undoStack.pollFirst(); }
    public Entry popRedo() { return redoStack.pollFirst(); }
    public int undoSize() { return undoStack.size(); }
    public int redoSize() { return redoStack.size(); }

    public void clear() {
        undoStack.clear();
        redoStack.clear();
    }
}
