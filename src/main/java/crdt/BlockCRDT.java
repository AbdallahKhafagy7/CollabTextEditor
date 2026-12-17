package crdt;
import java.util.*;

/**
 * Block layer. Document order = DFS over a slot tree (children sorted descending by id).
 * Each block sits in exactly one slot; empty slots are skipped.
 */
public class BlockCRDT {
    public static final int MIN_BLOCK_LINES = 2;
    public static final int MAX_BLOCK_LINES = 10;

    public static class Slot {
        public final BlockId id;
        public final BlockId parent;
        public final List<Slot> children = new ArrayList<>();
        public BlockNode block;
        Slot(BlockId id, BlockId parent) { this.id = id; this.parent = parent; }
    }

    protected final Slot rootSlot = new Slot(new BlockId(0, LocalClock.ZERO), null);
    protected final Map<BlockId, Slot> slots = new HashMap<>();
    protected final Map<BlockId, BlockNode> blockMap = new HashMap<>();

    public BlockCRDT() {
        slots.put(rootSlot.id, rootSlot);
    }

    // ───────────── duplicate split/merge copies ─────────────
    // A split or merge copies characters into another block (copy.origin = original id). If two users split or
    // merge the same text at the same time, the same original gets two visible copies. Rule (deterministic):
    // among the visible copies of one original, only the one with the highest id is shown.
    private boolean dirty = true;
    private final Set<CharacterId> shadowed = new HashSet<>();

    void markDirty() { dirty = true; }

    boolean isShadowed(CharacterNode n) {
        if (dirty) rebuildShadowed();
        return shadowed.contains(n.id);
    }

    private void rebuildShadowed() {
        dirty = false;                       // set first: the walk below reads only deleted flags
        shadowed.clear();
        Map<CharacterId, CharacterNode> winner = new HashMap<>();
        for (BlockNode b : getVisibleBlocks()) {
            for (CharacterNode n : b.CharacterCRDT.getAllNodes()) {
                if (n.deleted) continue;
                CharacterNode w = winner.get(n.key());
                if (w == null) { winner.put(n.key(), n); continue; }
                if (n.id.compareTo(w.id) > 0) { shadowed.add(w.id); winner.put(n.key(), n); }
                else shadowed.add(n.id);
            }
        }
    }

    /** Every non-deleted char (in visible blocks) that shares this key, as {blockId, node}. */
    public List<Object[]> copiesOf(CharacterId key) {
        List<Object[]> out = new ArrayList<>();
        for (BlockNode b : getVisibleBlocks())
            for (CharacterNode n : b.CharacterCRDT.getAllNodes())
                if (!n.deleted && n.key().equals(key)) out.add(new Object[]{b.id, n});
        return out;
    }

    private BlockNode newBlock(BlockId id, BlockId slot) {
        BlockNode b = new BlockNode(id, slot);
        b.CharacterCRDT.owner = this;
        return b;
    }

    /** Id of the root slot (parent slot of the first block). */
    public BlockId getRootId() {
        return rootSlot.id;
    }

    public BlockNode findBlock(BlockId id) {
        return blockMap.get(id);
    }

    public Slot findSlot(BlockId id) {
        return slots.get(id);
    }

    private Slot slotOf(BlockId id) {
        return (id == null) ? rootSlot : slots.get(id);
    }

    private Slot addSlot(BlockId id, Slot parent) {
        Slot s = new Slot(id, parent.id);
        slots.put(id, s);
        parent.children.add(s);
        parent.children.sort((a, b) -> b.id.compareTo(a.id)); // descending
        return s;
    }

    /** @return false only if a dependency (parent slot / block) is missing; the caller may park the op. */
    public boolean tryApply(BlockOperation op) {
        dirty = true;
        BlockId opId = (op.opId != null) ? op.opId : BlockNode.NO_OP;
        switch (op.type) {
            case INSERT_BLOCK: {
                if (blockMap.containsKey(op.blockId)) return true;   // idempotent
                Slot parent = slotOf(op.parentSlot);
                if (parent == null) return false;
                if (slots.containsKey(op.blockId)) return true;
                Slot s = addSlot(op.blockId, parent);
                BlockNode b = newBlock(op.blockId, op.blockId);
                blockMap.put(b.id, b);
                s.block = b;
                return true;
            }
            case DELETE_BLOCK:
            case RESTORE_BLOCK: {
                BlockNode b = blockMap.get(op.blockId);
                if (b == null) return false;
                if (opId.compareTo(b.delOp) > 0) {
                    b.delOp = opId;
                    b.deleted = (op.type == BlockOperation.Type.DELETE_BLOCK);
                }
                return true;
            }
            case MOVE: {
                BlockNode b = blockMap.get(op.blockId);
                if (b == null) return false;
                Slot parent = slotOf(op.parentSlot);
                if (parent == null) return false;
                if (op.opId == null) return true;
                if (!slots.containsKey(op.opId)) addSlot(op.opId, parent);
                if (op.prevSlot == null) op.prevSlot = b.slot;
                if (op.opId.compareTo(b.slotOp) > 0) {
                    Slot old = slots.get(b.slot);
                    if (old != null && old.block == b) old.block = null;
                    b.slot = op.opId;
                    b.slotOp = op.opId;
                    slots.get(op.opId).block = b;
                }
                return true;
            }
        }
        return true;
    }

    /** Plain apply (no parking). DocumentReplica overrides this with parking. */
    public void apply(BlockOperation op) {
        tryApply(op);
    }

    public void insertBlock(BlockOperation op) {
        apply(op);
    }

    public void deleteBlock(BlockOperation op) {
        apply(op);
    }

    // ─────────────────────────────── reading ───────────────────────────────

    /** All blocks in document order, deleted ones included. */
    public List<BlockNode> getAllBlocksInOrder() {
        List<BlockNode> out = new ArrayList<>();
        Deque<Slot> st = new ArrayDeque<>();
        st.push(rootSlot);
        while (!st.isEmpty()) {
            Slot s = st.pop();
            if (s.block != null) out.add(s.block);
            for (int i = s.children.size() - 1; i >= 0; i--) st.push(s.children.get(i));
        }
        return out;
    }

    public List<BlockNode> getVisibleBlocks() {
        List<BlockNode> out = new ArrayList<>();
        for (BlockNode b : getAllBlocksInOrder()) if (!b.deleted) out.add(b);
        return out;
    }

    public String getDocumentText() {
        StringBuilder sb = new StringBuilder();
        List<BlockNode> blocks = getVisibleBlocks();
        for (int i = 0; i < blocks.size(); i++) {
            sb.append(blocks.get(i).CharacterCRDT.getText());
            if (i < blocks.size() - 1) sb.append("\n");
        }
        return sb.toString();
    }

    public String copyBlock(BlockId blockId) {
        BlockNode block = blockMap.get(blockId);
        if (block == null || block.deleted) return "";
        return block.CharacterCRDT.getText();
    }

    /** Canonical full dump (slots, blocks, every char field in DFS order) for convergence checks. */
    public String dump() {
        StringBuilder sb = new StringBuilder();
        Deque<Slot> st = new ArrayDeque<>();
        st.push(rootSlot);
        while (!st.isEmpty()) {
            Slot s = st.pop();
            sb.append("S ").append(s.id).append(" p=").append(s.parent).append('\n');
            if (s.block != null) {
                BlockNode b = s.block;
                sb.append(" B ").append(b.id).append(" slot=").append(b.slot).append(" slotOp=").append(b.slotOp)
                  .append(" del=").append(b.deleted).append(" delOp=").append(b.delOp).append('\n');
                b.CharacterCRDT.dump(sb);
            }
            for (int i = s.children.size() - 1; i >= 0; i--) st.push(s.children.get(i));
        }
        return sb.toString();
    }

    /** Highest clock counter seen anywhere in this replica; feed to LocalClock.observe after a load. */
    public long maxClock() {
        long max = 0;
        for (BlockId id : slots.keySet()) max = Math.max(max, parse(id.clock));
        for (BlockNode b : blockMap.values()) {
            max = Math.max(max, parse(b.slotOp.clock));
            max = Math.max(max, parse(b.delOp.clock));
            max = Math.max(max, b.CharacterCRDT.maxClock());
        }
        return max;
    }

    private static long parse(String c) {
        if (c == null || c.length() != 10) return 0;
        try { return Long.parseLong(c); } catch (NumberFormatException e) { return 0; }
    }

    // ─────────────────────────────── snapshot ───────────────────────────────

    public DocumentSnapshot toSnapshot() {
        DocumentSnapshot snap = new DocumentSnapshot();
        List<Slot> slotList = new ArrayList<>(slots.values());
        slotList.remove(rootSlot);
        slotList.sort((a, b) -> a.id.compareTo(b.id));       // parents before children
        for (Slot s : slotList) {
            DocumentSnapshot.SlotRow r = new DocumentSnapshot.SlotRow();
            r.id = s.id;
            r.parent = s.parent;
            snap.slots.add(r);
        }
        List<BlockNode> blockList = new ArrayList<>(blockMap.values());
        blockList.sort((a, b) -> a.id.compareTo(b.id));
        for (BlockNode b : blockList) {
            DocumentSnapshot.BlockRow r = new DocumentSnapshot.BlockRow();
            r.id = b.id;
            r.slot = b.slot;
            r.slotOp = b.slotOp;
            r.deleted = b.deleted;
            r.delOp = b.delOp;
            snap.blocks.add(r);
            for (CharacterNode n : b.CharacterCRDT.getAllNodes()) {
                DocumentSnapshot.CharRow c = new DocumentSnapshot.CharRow();
                c.blockId = b.id;
                c.id = n.id;
                c.parentId = n.parentId;
                c.value = n.value;
                c.author = n.author;
                c.origin = n.origin;
                c.deleted = n.deleted;
                c.bold = n.bold;
                c.italic = n.italic;
                c.delOp = n.delOp;
                c.boldOp = n.boldOp;
                c.italicOp = n.italicOp;
                snap.chars.add(c);
            }
        }
        return snap;
    }

    public void loadSnapshot(DocumentSnapshot s) {
        dirty = true;
        slots.clear();
        blockMap.clear();
        rootSlot.children.clear();
        rootSlot.block = null;
        slots.put(rootSlot.id, rootSlot);
        if (s == null) return;

        List<DocumentSnapshot.SlotRow> todo = new ArrayList<>(s.slots);
        todo.sort((a, b) -> a.id.compareTo(b.id));
        boolean progress = true;
        while (progress && !todo.isEmpty()) {
            progress = false;
            for (Iterator<DocumentSnapshot.SlotRow> it = todo.iterator(); it.hasNext(); ) {
                DocumentSnapshot.SlotRow r = it.next();
                Slot parent = slotOf(r.parent);
                if (parent != null) {
                    if (!slots.containsKey(r.id)) addSlot(r.id, parent);
                    it.remove();
                    progress = true;
                }
            }
        }
        for (DocumentSnapshot.BlockRow r : s.blocks) {
            BlockNode b = newBlock(r.id, r.slot);
            b.slotOp = (r.slotOp != null) ? r.slotOp : r.id;
            b.deleted = r.deleted;
            b.delOp = (r.delOp != null) ? r.delOp : BlockNode.NO_OP;
            blockMap.put(b.id, b);
            Slot sl = slots.get(r.slot);
            if (sl != null) sl.block = b;
        }
        Map<BlockId, List<DocumentSnapshot.CharRow>> byBlock = new HashMap<>();
        for (DocumentSnapshot.CharRow c : s.chars) {
            byBlock.computeIfAbsent(c.blockId, k -> new ArrayList<>()).add(c);
        }
        for (Map.Entry<BlockId, List<DocumentSnapshot.CharRow>> e : byBlock.entrySet()) {
            BlockNode b = blockMap.get(e.getKey());
            if (b != null) b.CharacterCRDT.loadRows(e.getValue());
        }
    }

    public static BlockCRDT fromSnapshot(DocumentSnapshot s) {
        BlockCRDT d = new BlockCRDT();
        d.loadSnapshot(s);
        return d;
    }

    /** Kept for the old UI call site; copies via a snapshot. */
    public void loadFrom(BlockCRDT other) {
        if (other == null) return;
        loadSnapshot(other.toSnapshot());
    }
}
