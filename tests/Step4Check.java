import crdt.*;
import java.util.*;

/** javac -d /tmp/out src/main/java/crdt/*.java tests/Step4Check.java && java -cp /tmp/out Step4Check */
public class Step4Check {
    static int fails = 0;
    static void check(String n, boolean ok) { System.out.println((ok ? "PASS " : "FAIL ") + n); if (!ok) fails++; }
    static void deliver(List<Outgoing> outs, CollaborativeDocumentController to) {
        for (Outgoing o : outs) {
            if (o.kind == Outgoing.Kind.CHAR) to.applyRemoteCharOperation(o.blockId, o.charOp.copy());
            else to.applyRemoteBlockOperation(o.blockOp.copy());
        }
    }
    static String fmt(CollaborativeDocumentController c, BlockId b) {
        StringBuilder sb = new StringBuilder();
        for (CharacterNode n : c.getDocument().findBlock(b).CharacterCRDT.getVisibleCharacters())
            sb.append(n.bold ? 'B' : '-').append(n.italic ? 'I' : '-').append(' ');
        return sb.toString().trim();
    }

    public static void main(String[] x) {
        CollaborativeDocumentController a = new CollaborativeDocumentController(1);
        CollaborativeDocumentController b = new CollaborativeDocumentController(2);
        BlockId blk = a.createFirstBlock(); b.createFirstBlock();
        deliver(a.localPasteText(blk, 0, "abcdefgh", false, false), b);

        // a: bold a-e (0..5); b at the same time: un-bold c-h after first making it bold-able
        a.localFormatRange(blk, 0, 5, Operation.Attr.BOLD, true);
        check("bold selection a-e", fmt(a, blk).startsWith("B- B- B- B- B- --"));
        a.undo();
        check("undo bold", !fmt(a, blk).contains("B"));
        a.redo();
        check("redo bold", fmt(a, blk).startsWith("B- B- B- B- B-"));

        // fresh pair for the concurrency test, run both delivery orders and many shuffles
        boolean ok = true;
        for (int seed = 0; seed < 30; seed++) {
            CollaborativeDocumentController p = new CollaborativeDocumentController(10);
            CollaborativeDocumentController q = new CollaborativeDocumentController(20);
            BlockId pb = p.createFirstBlock(); q.createFirstBlock();
            deliver(p.localPasteText(pb, 0, "abcdefgh", false, false), q);
            // everything bold first (agreed state)
            deliver(p.localFormatRange(pb, 0, 8, Operation.Attr.BOLD, true), q);
            List<Outgoing> o1 = p.localFormatRange(pb, 0, 5, Operation.Attr.BOLD, false);   // p: un-bold a-e
            List<Outgoing> o2 = q.localFormatRange(pb, 2, 8, Operation.Attr.ITALIC, true);  // q: italic c-h
            List<Outgoing> o3 = q.localFormatRange(pb, 3, 6, Operation.Attr.BOLD, false);   // q: un-bold d-f (overlaps p)
            List<Outgoing> toQ = new ArrayList<>(o1), toP = new ArrayList<>(o2);
            toP.addAll(o3);
            Random r = new Random(seed);
            Collections.shuffle(toQ, r); Collections.shuffle(toP, r);
            deliver(toQ, q); deliver(toP, p);
            deliver(toQ, q);                                          // duplicates
            ok &= p.getDocument().dump().equals(q.getDocument().dump()) && fmt(p, pb).equals(fmt(q, pb));
        }
        check("overlapping bold/un-bold/italic converge (30 shuffles + duplicates)", ok);
        System.out.println(fails == 0 ? "ALL PASS" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
