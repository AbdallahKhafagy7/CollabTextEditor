import crdt.*;
import java.util.*;

/** javac -d /tmp/out src/main/java/crdt/*.java tests/Step*.java && java -cp /tmp/out Step2Check */
public class Step2Check {
    static int fails = 0;
    static void check(String n, boolean ok) { System.out.println((ok ? "PASS " : "FAIL ") + n); if (!ok) fails++; }
    static BlockId b(int u, long c) { return new BlockId(u, LocalClock.pad(c)); }
    static CharacterId ci(int u, long c) { return new CharacterId(u, LocalClock.pad(c)); }

    static void perms(List<BlockOperation> ops, int k, List<List<BlockOperation>> out) {
        if (k == ops.size()) { out.add(new ArrayList<>(ops)); return; }
        for (int i = k; i < ops.size(); i++) {
            Collections.swap(ops, k, i); perms(ops, k + 1, out); Collections.swap(ops, k, i);
        }
    }

    static String names(DocumentReplica d) {
        StringBuilder sb = new StringBuilder();
        for (BlockNode n : d.getVisibleBlocks()) sb.append(n.CharacterCRDT.getText()).append(',');
        return sb.toString();
    }

    static void label(DocumentReplica d, BlockId id, String text) {
        CharacterId p = new CharacterId(0, LocalClock.ZERO);
        long c = 1000 + id.userId * 100000L + Long.parseLong(id.clock) * 100;   // unique char ids per block
        for (char ch : text.toCharArray()) {
            CharacterId cid = ci(9, c++);
            d.apply(id, Operation.insert(cid, p, ch));
            p = cid;
        }
    }

    public static void main(String[] a) {
        BlockId root = new DocumentReplica().getRootId();
        BlockId one = b(1, 1), two = b(1, 2), neu = b(2, 3);

        // 1. insert NEW after one: one,NEW,two in every delivery order
        List<BlockOperation> ops = new ArrayList<>();
        ops.add(BlockOperation.insert(one, root));
        ops.add(BlockOperation.insert(two, one));      // parent slot of "one" = one
        ops.add(BlockOperation.insert(neu, one));      // concurrent: also after "one"
        List<List<BlockOperation>> all = new ArrayList<>();
        perms(new ArrayList<>(ops), 0, all);
        boolean ok = true;
        for (List<BlockOperation> order : all) {
            DocumentReplica d = new DocumentReplica();
            label(d, one, "one"); label(d, two, "two"); label(d, neu, "NEW"); // chars may arrive before blocks
            for (BlockOperation o : order) d.apply(o);
            ok &= names(d).equals("one,NEW,two,") && d.pendingCount() == 0;
        }
        check("one,NEW,two on all 6 delivery orders (chars parked before blocks)", ok);

        // 2. two concurrent MOVEs of b1 -> exactly one copy, identical on every order
        BlockId b1 = b(1, 1), b2 = b(1, 2), b3 = b(1, 3);
        ops = new ArrayList<>();
        ops.add(BlockOperation.insert(b1, root));
        ops.add(BlockOperation.insert(b2, b1));
        ops.add(BlockOperation.insert(b3, b2));
        ops.add(BlockOperation.move(b1, b3, b(1, 7)));   // after b3, loses
        ops.add(BlockOperation.move(b1, b2, b(2, 7)));   // after b2, wins
        all = new ArrayList<>();
        perms(new ArrayList<>(ops), 0, all);
        String ref = null; ok = true;
        for (List<BlockOperation> order : all) {
            DocumentReplica d = new DocumentReplica();
            label(d, b1, "B1"); label(d, b2, "B2"); label(d, b3, "B3");
            // duplicate the moves too
            for (BlockOperation o : order) { d.apply(o); if (o.type == BlockOperation.Type.MOVE) d.apply(o); }
            String dump = d.dump();
            if (ref == null) ref = dump;
            ok &= dump.equals(ref) && names(d).equals("B2,B1,B3,") && d.pendingCount() == 0;
        }
        check("concurrent MOVEs: B2,B1,B3, one copy, identical dumps on 120 orders", ok);

        // 3. char op for unknown block parked, then applied
        DocumentReplica d = new DocumentReplica();
        d.apply(b(1, 1), Operation.insert(ci(1, 2), new CharacterId(0, LocalClock.ZERO), 'X'));
        check("char op parked", d.pendingCount() == 1);
        d.apply(BlockOperation.insert(b(1, 1), d.getRootId()));
        check("char op applied once block arrives", d.pendingCount() == 0 && d.getDocumentText().equals("X"));

        // 4. char op on deleted block does not throw; block delete vs restore LWW
        d.apply(BlockOperation.delete(b(1, 1), b(2, 5)));
        d.apply(b(1, 1), Operation.insert(ci(3, 9), ci(1, 2), 'Y'));
        check("edit inside deleted block lands silently, block hidden",
              d.getVisibleBlocks().isEmpty() && d.findBlock(b(1, 1)).CharacterCRDT.getText().equals("XY"));
        d.apply(BlockOperation.restore(b(1, 1), b(1, 4)));   // lower opId than the delete -> loses
        check("restore with lower opId loses", d.getVisibleBlocks().isEmpty());
        d.apply(BlockOperation.restore(b(1, 1), b(3, 6)));
        check("restore with higher opId wins", d.getVisibleBlocks().size() == 1);

        // 5. snapshot round trip keeps every field
        DocumentReplica src = new DocumentReplica();
        src.apply(BlockOperation.insert(b1, root));
        src.apply(BlockOperation.insert(b2, b1));
        src.apply(BlockOperation.move(b1, b2, b(2, 7)));
        label(src, b1, "hi"); label(src, b2, "yo");
        CharacterNode n = src.findBlock(b1).CharacterCRDT.getVisibleCharacters().get(0);
        src.apply(b1, Operation.format(n.id, Operation.Attr.BOLD, true, ci(5, 50)));
        src.apply(b1, Operation.delete(src.findBlock(b1).CharacterCRDT.getVisibleCharacters().get(1).id, ci(5, 51)));
        src.findBlock(b1).CharacterCRDT.getAllNodes().get(0).author = 5;
        DocumentReplica copy = DocumentReplica.fromSnapshot(src.toSnapshot());
        check("snapshot round trip: identical dump", copy.dump().equals(src.dump()));
        check("maxClock covers op ids", src.maxClock() >= 51);

        System.out.println(fails == 0 ? "ALL PASS" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
