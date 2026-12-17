package crdt;
import java.util.*;


public class CharacterCRDT {
    private final CharacterNode root;
    private final Map<CharacterId, CharacterNode> charMap;
    BlockCRDT owner;   // document this block belongs to (hides duplicate split/merge copies)

    /** Hidden = deleted, or a duplicate copy of a char that is shown somewhere else (see BlockCRDT.isShadowed). */
    private boolean hidden(CharacterNode n) {
        return n.deleted || (owner != null && owner.isShadowed(n));
    }

    private void collectText(CharacterNode node, StringBuilder sb) {
        if (node != root && !hidden(node)) {
            sb.append(node.value);
        }
        for (CharacterNode child : node.children) {
            collectText(child, sb);
        }
    }

    public CharacterCRDT(){
        root = CharacterNode.createRoot();
        charMap = new HashMap<>();
        charMap.put(root.id, root);
    }

    public CharacterId getRootId() {
        return root.id;
    }

    // ops whose target/parent is not here yet; retried after every successful insert
    private final List<Operation> pending = new ArrayList<>();

    public int pendingCount() {
        return pending.size();
    }

    /** Idempotent, order-independent. Unknown parent/target -> parked in pending. */
    public void apply(Operation op){
        if (owner != null) owner.markDirty();
        if (!tryApply(op)) {
            pending.add(op);
            return;
        }
        if (op.type == Operation.Type.INSERT) drainPending();
    }

    public void insert(Operation op){ apply(op); }
    public void delete(Operation op){ apply(op); }
    public void format(Operation op){ apply(op); }

    private void drainPending() {
        boolean progress = true;
        while (progress && !pending.isEmpty()) {
            progress = false;
            for (Iterator<Operation> it = pending.iterator(); it.hasNext(); ) {
                if (tryApply(it.next())) {
                    it.remove();
                    progress = true;
                }
            }
        }
    }

    /** @return false only if a dependency (parent / target) is missing. */
    private boolean tryApply(Operation op) {
        CharacterId opId = (op.opId != null) ? op.opId : CharacterNode.NO_OP;
        switch (op.type) {
            case INSERT: {
                if (charMap.containsKey(op.charId)) return true; // never resurrect
                CharacterNode parent = (op.parentId == null) ? root : charMap.get(op.parentId);
                if (parent == null) return false;
                CharacterNode node = new CharacterNode(op.charId, op.parentId, op.value, op.bold, op.italic);
                node.author = op.author;
                node.origin = op.origin;
                charMap.put(node.id, node);
                parent.children.add(node);
                parent.children.sort((a, b) -> b.id.compareTo(a.id)); // descending (clock, userId)
                return true;
            }
            case DELETE:
            case RESTORE: {
                CharacterNode node = charMap.get(op.charId);
                if (node == null) return false;
                if (opId.compareTo(node.delOp) > 0) {
                    node.delOp = opId;
                    node.deleted = (op.type == Operation.Type.DELETE);
                }
                return true;
            }
            case FORMAT: {
                CharacterNode node = charMap.get(op.charId);
                if (node == null) return false;
                boolean isBold = (op.attr == Operation.Attr.BOLD);
                if (!op.prevRecorded) {
                    op.prevValue = isBold ? node.bold : node.italic;
                    op.prevRecorded = true;
                }
                if (isBold) {
                    if (opId.compareTo(node.boldOp) > 0) { node.boldOp = opId; node.bold = op.attrValue; }
                } else {
                    if (opId.compareTo(node.italicOp) > 0) { node.italicOp = opId; node.italic = op.attrValue; }
                }
                return true;
            }
        }
        return true;
    }

    public CharacterNode findNode(CharacterId id){
        return charMap.get(id);
    }

    public String getText() {
        StringBuilder sb = new StringBuilder();
        collectText(root, sb);
        return sb.toString();
    }
    private void collectVisible(CharacterNode node, List<CharacterNode> result) {
        if (node != root && !hidden(node)) {
            result.add(node);
        }
        for (CharacterNode child : node.children) {
            collectVisible(child, result);
        }
    }
    public List<CharacterNode> getVisibleCharacters() {
        List<CharacterNode> result = new ArrayList<>();
        collectVisible(root, result);
        return result;
    }
    public void tombstoneAll() {
        if (owner != null) owner.markDirty();
        for (CharacterNode node : charMap.values()) {
            if (node != root) {
                node.deleted = true;
            }
        }
    }
    public CharacterId insertText(String text, LocalClock clock) {
        CharacterId parent = getRootId();
        CharacterId lastInserted = null;

        for (char c : text.toCharArray()) {
            CharacterId newId = clock.next();
            Operation op = Operation.insert(newId, parent, c);
            op.author = clock.getUserId();
            apply(op);
            parent = newId;
            lastInserted = newId;
        }

        return lastInserted;
    }
    public int getMaxCounterForUser(int userId) {
        int maxCounter = 0;

        for (CharacterId id : charMap.keySet()) {
            if (id.userId == userId) {
                try {
                    int value = (int) Long.parseLong(id.clock);
                    if (value > maxCounter) maxCounter = value;
                } catch (NumberFormatException ignored) { }
            }
        }

        return maxCounter;
    }

    public void loadFrom(CharacterCRDT other) {
        if (other == null) return;

        charMap.clear();
        root.children.clear();
        root.deleted = false;

        Map<CharacterId, CharacterNode> clonedById = new HashMap<>();
        cloneChildren(other.root, root, clonedById);
        charMap.put(root.id, root);
        charMap.putAll(clonedById);
    }

    private void cloneChildren(CharacterNode sourceParent,
                               CharacterNode targetParent,
                               Map<CharacterId, CharacterNode> clonedById) {
        for (CharacterNode sourceChild : sourceParent.children) {
            CharacterNode cloned = new CharacterNode(
                    sourceChild.id,
                    sourceChild.parentId,
                    sourceChild.value,
                    sourceChild.bold,
                    sourceChild.italic
            );
            cloned.deleted = sourceChild.deleted;
            cloned.author = sourceChild.author;
            cloned.origin = sourceChild.origin;
            cloned.delOp = sourceChild.delOp;
            cloned.boldOp = sourceChild.boldOp;
            cloned.italicOp = sourceChild.italicOp;
            targetParent.children.add(cloned);
            clonedById.put(cloned.id, cloned);
            cloneChildren(sourceChild, cloned, clonedById);
        }
    }

    /** All real nodes (root excluded) sorted by id: parents always before children. */
    public List<CharacterNode> getAllNodes() {
        List<CharacterNode> l = new ArrayList<>();
        for (CharacterNode n : charMap.values()) if (n != root) l.add(n);
        l.sort((a, b) -> a.id.compareTo(b.id));
        return l;
    }

    /** Snapshot load: insert every row, then copy the exact stored fields. */
    public void loadRows(List<DocumentSnapshot.CharRow> rows) {
        List<DocumentSnapshot.CharRow> sorted = new ArrayList<>(rows);
        sorted.sort((a, b) -> a.id.compareTo(b.id));
        for (DocumentSnapshot.CharRow r : sorted) {
            Operation op = Operation.insert(r.id, r.parentId, r.value, r.bold, r.italic);
            op.author = r.author;
            op.origin = r.origin;
            apply(op);
        }
        for (DocumentSnapshot.CharRow r : sorted) {
            CharacterNode n = charMap.get(r.id);
            if (n == null) continue;
            n.deleted = r.deleted;
            n.bold = r.bold;
            n.italic = r.italic;
            n.author = r.author;
            if (r.delOp != null) n.delOp = r.delOp;
            if (r.boldOp != null) n.boldOp = r.boldOp;
            if (r.italicOp != null) n.italicOp = r.italicOp;
        }
    }

    public long maxClock() {
        long max = 0;
        for (CharacterNode n : charMap.values()) {
            max = Math.max(max, c(n.id));
            max = Math.max(max, c(n.delOp));
            max = Math.max(max, c(n.boldOp));
            max = Math.max(max, c(n.italicOp));
        }
        return max;
    }

    private static long c(CharacterId id) {
        if (id == null || id.clock == null || id.clock.length() != 10) return 0;
        try { return Long.parseLong(id.clock); } catch (NumberFormatException e) { return 0; }
    }

    /** Canonical dump, DFS order, every field (for convergence checks). */
    public void dump(StringBuilder sb) {
        Deque<CharacterNode> st = new ArrayDeque<>();
        st.push(root);
        while (!st.isEmpty()) {
            CharacterNode n = st.pop();
            if (n != root) {
                sb.append("  C ").append(n.id).append(" p=").append(n.parentId).append(" v=").append((int) n.value)
                  .append(" a=").append(n.author).append(" o=").append(n.origin).append(" d=").append(n.deleted).append(" b=").append(n.bold)
                  .append(" i=").append(n.italic).append(" dop=").append(n.delOp).append(" bop=").append(n.boldOp)
                  .append(" iop=").append(n.italicOp).append('\n');
            }
            for (int i = n.children.size() - 1; i >= 0; i--) st.push(n.children.get(i));
        }
    }
}
