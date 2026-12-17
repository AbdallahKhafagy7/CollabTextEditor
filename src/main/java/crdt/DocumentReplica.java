package crdt;

import java.util.*;


public class DocumentReplica extends BlockCRDT {
    private final List<BlockOperation> pendingBlock = new ArrayList<>();
    private final Map<BlockId, List<Operation>> pendingChars = new HashMap<>();

    public static DocumentReplica fromSnapshot(DocumentSnapshot s) {
        DocumentReplica d = new DocumentReplica();
        d.loadSnapshot(s);
        return d;
    }

    @Override
    public void loadSnapshot(DocumentSnapshot s) {
        pendingBlock.clear();
        pendingChars.clear();
        super.loadSnapshot(s);
    }

    public int pendingCount() {
        int n = pendingBlock.size();
        for (List<Operation> l : pendingChars.values()) n += l.size();
        return n;
    }

    @Override
    public void apply(BlockOperation op) {
        if (!tryApply(op)) {
            pendingBlock.add(op);
            return;
        }
        if (op.type == BlockOperation.Type.INSERT_BLOCK) flushChars(op.blockId);
        if (op.type == BlockOperation.Type.INSERT_BLOCK || op.type == BlockOperation.Type.MOVE) drain();
    }

    public void apply(BlockId blockId, Operation op) {
        BlockNode b = findBlock(blockId);
        if (b == null) {
            pendingChars.computeIfAbsent(blockId, k -> new ArrayList<>()).add(op);
            return;
        }
        b.CharacterCRDT.apply(op);   
    }

    private void flushChars(BlockId blockId) {
        List<Operation> l = pendingChars.remove(blockId);
        if (l == null) return;
        BlockNode b = findBlock(blockId);
        for (Operation o : l) b.CharacterCRDT.apply(o);
    }

    private void drain() {
        boolean progress = true;
        while (progress && !pendingBlock.isEmpty()) {
            progress = false;
            for (Iterator<BlockOperation> it = pendingBlock.iterator(); it.hasNext(); ) {
                BlockOperation p = it.next();
                if (tryApply(p)) {
                    it.remove();
                    progress = true;
                    if (p.type == BlockOperation.Type.INSERT_BLOCK) flushChars(p.blockId);
                }
            }
        }
    }
}
