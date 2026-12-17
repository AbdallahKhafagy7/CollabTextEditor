import crdt.*;
import java.util.*;

/**
 * Convergence harness (no Maven needed).
 *   javac -d out src/main/java/crdt/*.java src/main/java/ConvergenceTest.java
 *   java -cp out ConvergenceTest <seed> [count]      (count seeds: seed, seed+1, ...)
 * Fake network: random delay (=> random reordering), ~20% duplicates. Convergence = identical canonical dump
 * (slots, blocks, every char field in DFS order) on all replicas and no parked ops left.
 */
public class ConvergenceTest {

    // ───────────────────────── fake network ─────────────────────────
    static class Ev { long t, seq; int to; Outgoing o; }

    static class Net {
        final Random r;
        final List<CollaborativeDocumentController> reps = new ArrayList<>();
        final PriorityQueue<Ev> q = new PriorityQueue<>((a, b) -> a.t != b.t ? Long.compare(a.t, b.t) : Long.compare(a.seq, b.seq));
        long now = 0, seq = 0;
        Net(Random r, int n, int firstUserId) {
            this.r = r;
            for (int i = 0; i < n; i++) {
                CollaborativeDocumentController c = new CollaborativeDocumentController(firstUserId + i * 7);
                c.createFirstBlock();                       // shared initial block (0,1), nothing sent
                reps.add(c);
            }
        }
        void send(int from, List<Outgoing> ops) {
            for (Outgoing o : ops) {
                for (int to = 0; to < reps.size(); to++) {
                    if (to == from) continue;
                    post(to, o, 1 + r.nextInt(60));
                    if (r.nextInt(100) < 20) post(to, o, 1 + r.nextInt(120));   // duplicate
                }
            }
        }
        void post(int to, Outgoing o, long delay) {
            Ev e = new Ev(); e.t = now + delay; e.seq = seq++; e.to = to; e.o = o; q.add(e);
        }
        void advance(long dt) {
            now += dt;
            while (!q.isEmpty() && q.peek().t <= now) deliver(q.poll());
        }
        void flush() {
            while (!q.isEmpty()) { Ev e = q.poll(); now = Math.max(now, e.t); deliver(e); }
        }
        void deliver(Ev e) {
            CollaborativeDocumentController c = reps.get(e.to);
            if (e.o.kind == Outgoing.Kind.CHAR) c.applyRemoteCharOperation(e.o.blockId, e.o.charOp.copy());
            else c.applyRemoteBlockOperation(e.o.blockOp.copy());
        }
        /** run a local action on replica i and send its ops */
        void act(int i, List<Outgoing> ops) { send(i, ops); }
        CollaborativeDocumentController c(int i) { return reps.get(i); }
    }

    // ───────────────────────── helpers ─────────────────────────
    static List<BlockNode> vis(CollaborativeDocumentController c) { return c.getDocument().getVisibleBlocks(); }
    static int len(BlockNode b) { return b.CharacterCRDT.getVisibleCharacters().size(); }

    static void typeText(Net n, int i, BlockId b, int at, String s) {
        for (int k = 0; k < s.length(); k++) n.act(i, n.c(i).localInsertChar(b, at + k, s.charAt(k), false, false));
    }

    /** replica 0 builds the base text (one block per \n-separated part, via explicit splits), everyone gets it. */
    static void base(Net n, String text) {
        String[] parts = text.split("\n", -1);
        for (int k = 0; k < parts.length; k++) {
            List<BlockNode> v = vis(n.c(0));
            BlockNode last = v.get(v.size() - 1);
            if (k > 0) { n.act(0, n.c(0).localSplitBlock(last.id, len(last))); last = vis(n.c(0)).get(v.size()); }
            n.act(0, n.c(0).localPasteText(last.id, 0, parts[k], false, false));
        }
        n.flush();
    }

    static String check(Net n) {
        n.flush();
        String d0 = n.c(0).getDocument().dump();
        for (int i = 0; i < n.reps.size(); i++) {
            int p = n.c(i).getDocument().pendingCount();
            if (p != 0) return "replica " + i + " still has " + p + " parked ops";
            String d = n.c(i).getDocument().dump();
            if (!d.equals(d0)) {
                String[] a = d0.split("\n"), b = d.split("\n");
                for (int k = 0; k < Math.max(a.length, b.length); k++) {
                    String x = k < a.length ? a[k] : "<end>", y = k < b.length ? b[k] : "<end>";
                    if (!x.equals(y)) return "replica 0 vs " + i + " differ at line " + k + ":\n   " + x + "\n   " + y
                            + "\n   text0=" + show(n.c(0).renderText()) + "\n   text" + i + "=" + show(n.c(i).renderText());
                }
                return "dump length differs";
            }
            if (!n.c(i).renderText().equals(n.c(0).renderText())) return "visible text differs on replica " + i;
        }
        return null;
    }
    static String show(String s) { return "\"" + s.replace("\n", "\\n") + "\""; }

    // ───────────────────────── scenarios ─────────────────────────
    interface Scn { void run(Net n, Random r); }

    static void sa(Net n, Random r) {            // (a) concurrent inserts at same position
        base(n, "ab");
        BlockId b = vis(n.c(0)).get(0).id;
        for (int i = 0; i < n.reps.size(); i++) typeText(n, i, b, 1, "" + (char) ('x' + i) + (char) ('p' + i) + (char) ('0' + i));
        n.advance(r.nextInt(20));
        for (int i = 0; i < n.reps.size(); i++) typeText(n, i, b, 0, "" + (char) ('A' + i));
    }

    static void sb(Net n, Random r) {            // (b) concurrent splits of the same block
        base(n, "hello world");
        BlockId b = vis(n.c(0)).get(0).id;
        for (int i = 0; i < n.reps.size(); i++) n.act(i, n.c(i).localSplitBlock(b, i == 2 ? 3 : 5));
        n.flush();
        String t = n.c(0).renderText().replace("\n", "");
        if (!t.equals("hello world")) throw new RuntimeException("concurrent split duplicated/lost text: " + show(n.c(0).renderText()));
        n.act(0, n.c(0).localMergeWithPrevious(vis(n.c(0)).get(vis(n.c(0)).size() - 1).id));
    }

    static void sj(Net n, Random r) {            // (j) two users merge the same block at once: no duplicated text
        base(n, "abc\ndef");
        for (int i = 0; i < n.reps.size(); i++) n.act(i, n.c(i).localMergeWithPrevious(vis(n.c(i)).get(1).id));
        n.flush();
        if (!n.c(0).renderText().equals("abcdef")) throw new RuntimeException("concurrent merge duplicated text: " + show(n.c(0).renderText()));
        n.act(1, n.c(1).localDeleteChar(vis(n.c(1)).get(0).id, 4));          // delete 'd': must not reappear
        n.flush();
        if (!n.c(0).renderText().equals("abcef")) throw new RuntimeException("deleted copy reappeared: " + show(n.c(0).renderText()));
    }

    static void sk(Net n, Random r) {            // (k) remote paste is undone as ONE action; Enter fills a block up to 10 lines
        base(n, "x");
        BlockId b = vis(n.c(0)).get(0).id;
        n.act(0, n.c(0).localPasteText(b, 1, "hello", false, false));
        n.flush();
        n.act(1, n.c(1).undo());
        n.flush();
        if (!n.c(0).renderText().equals("x")) throw new RuntimeException("remote paste undo left " + show(n.c(0).renderText()));
        for (int k = 0; k < 12; k++) n.act(0, n.c(0).localEnter(vis(n.c(0)).get(vis(n.c(0)).size() - 1).id,
                len(vis(n.c(0)).get(vis(n.c(0)).size() - 1))));
        n.flush();
        if (vis(n.c(0)).size() != 2) throw new RuntimeException("expected 2 blocks (10 lines + rest), got " + vis(n.c(0)).size());
    }

    static void sc(Net n, Random r) {            // (c) block deleted while others edit inside it
        base(n, "one\ntwo\nthree");
        BlockId b2 = vis(n.c(0)).get(1).id;
        n.act(0, n.c(0).localDeleteBlock(b2));
        typeText(n, 1, b2, 1, "XY");
        n.act(2, n.c(2).localFormatRange(b2, 0, 3, Operation.Attr.BOLD, true));
        n.act(1, n.c(1).localEnter(b2, 1));
        if (n.reps.size() > 3) n.act(3, n.c(3).localDeleteRange(b2, 0, 2));
        n.advance(r.nextInt(40));
        n.act(0, n.c(0).undo());                  // undo the block delete (RESTORE vs edits)
    }

    static void sd(Net n, Random r) {            // (d) overlapping bold / un-bold / italic ranges
        base(n, "abcdefghij");
        BlockId b = vis(n.c(0)).get(0).id;
        n.act(0, n.c(0).localFormatRange(b, 0, 6, Operation.Attr.BOLD, true));
        n.act(1, n.c(1).localFormatRange(b, 3, 9, Operation.Attr.BOLD, false));
        n.act(2, n.c(2).localFormatRange(b, 2, 8, Operation.Attr.ITALIC, true));
        if (n.reps.size() > 3) n.act(3, n.c(3).localFormatRange(b, 5, 10, Operation.Attr.BOLD, true));
        n.advance(r.nextInt(40));
        n.act(1, n.c(1).localFormatRange(b, 0, 10, Operation.Attr.ITALIC, false));
        n.act(0, n.c(0).undo());
    }

    static void se(Net n, Random r) {            // (e) concurrent MOVE of one block
        base(n, "b0\nb1\nb2\nb3");
        List<BlockNode> v = vis(n.c(0));
        BlockId b1 = v.get(1).id;
        n.act(0, n.c(0).localMoveBlock(b1, v.get(3).id));
        n.act(1, n.c(1).localMoveBlock(b1, null));
        n.act(2, n.c(2).localMoveBlock(b1, v.get(2).id));
        n.act(2, n.c(2).localMoveBlock(v.get(2).id, v.get(0).id));
        n.advance(r.nextInt(40));
        n.act(1, n.c(1).undo());
        n.act(0, n.c(0).localMoveBlock(v.get(0).id, v.get(3).id));
    }

    static void sf(Net n, Random r) {            // (f) undo / redo mixed in
        base(n, "hello\nworld");
        for (int k = 0; k < 60; k++) {
            int i = r.nextInt(n.reps.size());
            if (r.nextInt(100) < 40) n.act(i, r.nextBoolean() ? n.c(i).undo() : n.c(i).redo());
            else fuzzStep(n, r, i);
            if (r.nextBoolean()) n.advance(r.nextInt(40));
        }
    }

    static void sg(Net n, Random r) {            // (g) random fuzz, 200 mixed ops
        base(n, "seed text\nsecond line");
        for (int k = 0; k < 200; k++) {
            fuzzStep(n, r, r.nextInt(n.reps.size()));
            if (r.nextInt(100) < 50) n.advance(r.nextInt(50));
        }
    }

    static void sh(Net n, Random r) {            // (h) replace-all vs concurrent typing inside / next to a match
        base(n, "foo bar foo\nfoo");
        BlockId b0 = vis(n.c(0)).get(0).id, b1 = vis(n.c(0)).get(1).id;
        n.act(0, n.c(0).localReplaceAllText("foo", "XY", true));
        n.act(1, n.c(1).localInsertChar(b0, 1, 'Z', false, false));          // inside the first match
        n.act(2, n.c(2).localInsertChar(b0, 3, 'Q', false, false));          // right after the first match
        n.act(2, n.c(2).localInsertChar(b1, 0, 'W', true, false));           // right before the match in block 2
        if (n.reps.size() > 3) n.act(3, n.c(3).localFormatRange(b0, 0, 3, Operation.Attr.BOLD, true));
        n.advance(r.nextInt(40));
        n.flush();
        for (int i = 0; i < n.reps.size(); i++) {
            String t = n.c(i).renderText();
            if (!t.contains("Z") || !t.contains("Q") || !t.contains("W")) throw new RuntimeException("concurrent typing lost: " + show(t));
        }
        // undo of the replace-all by its author: sees remote entries on top first, so undo everything it can
        for (int k = 0; k < 40; k++) n.act(0, n.c(0).undo());
    }

    static void si(Net n, Random r) {            // (i) replace-all by two (three) users at once
        base(n, "foo bar foo\nbar foo");
        n.act(0, n.c(0).localReplaceAllText("foo", "AA", true));
        n.act(1, n.c(1).localReplaceAllText("foo", "B", false));
        n.act(2, n.c(2).localReplaceAllText("bar", "", true));
        n.advance(r.nextInt(40));
        n.act(1, n.c(1).localReplaceAllText("AA", "C", true));
        n.act(2, n.c(2).undo());
    }

    static void fuzzStep(Net n, Random r, int i) {
        CollaborativeDocumentController c = n.c(i);
        List<BlockNode> v = vis(c);
        if (v.isEmpty()) { c.createFirstBlock(); n.act(i, c.takeQueued()); return; }
        BlockNode b = v.get(r.nextInt(v.size()));
        int L = len(b), p = r.nextInt(100);
        List<Outgoing> out;
        if (p < 34) out = c.localInsertChar(b.id, r.nextInt(L + 1), (char) ('a' + r.nextInt(26)), r.nextInt(4) == 0, r.nextInt(5) == 0);
        else if (p < 44) out = c.localDeleteChar(b.id, 1 + r.nextInt(Math.max(1, L)));
        else if (p < 49) { int a = r.nextInt(L + 1), e = r.nextInt(L + 1); out = c.localDeleteRange(b.id, Math.min(a, e), Math.max(a, e)); }
        else if (p < 59) { int a = r.nextInt(L + 1), e = r.nextInt(L + 1);
            out = c.localFormatRange(b.id, Math.min(a, e), Math.max(a, e), r.nextBoolean() ? Operation.Attr.BOLD : Operation.Attr.ITALIC, r.nextBoolean()); }
        else if (p < 67) out = c.localEnter(b.id, r.nextInt(L + 1));
        else if (p < 71) out = c.localMergeWithPrevious(b.id);
        else if (p < 75) out = c.localPasteText(b.id, r.nextInt(L + 1), r.nextBoolean() ? "QW\nER" : "zz", r.nextBoolean(), false);
        else if (p < 79) out = c.localDeleteBlock(b.id);
        else if (p < 85) out = c.localMoveBlock(b.id, r.nextInt(4) == 0 ? null : v.get(r.nextInt(v.size())).id);
        else if (p < 92) out = c.undo();
        else if (p < 98) out = c.redo();
        else if (r.nextBoolean()) out = c.localReplaceAllText(String.valueOf((char) ('a' + r.nextInt(6))), r.nextBoolean() ? "ZZ" : "", r.nextBoolean());
        else out = c.localReplaceAll("ab\n<b>cd</b>\nef");
        n.act(i, out);
    }

    static final String[] NAMES = {"a", "b", "c", "d", "e", "f", "g", "h", "i", "j", "k"};
    static final Scn[] SCN = {ConvergenceTest::sa, ConvergenceTest::sb, ConvergenceTest::sc, ConvergenceTest::sd,
                              ConvergenceTest::se, ConvergenceTest::sf, ConvergenceTest::sg,
                              ConvergenceTest::sh, ConvergenceTest::si, ConvergenceTest::sj, ConvergenceTest::sk};

    /** @return number of failed scenarios for this seed */
    static int runSeed(long seed, boolean quiet) {
        StringBuilder line = new StringBuilder("seed=" + seed);
        int fails = 0;
        for (int s = 0; s < SCN.length; s++) {
            Random r = new Random(seed * 1000 + s);
            int reps = 3 + r.nextInt(2);
            Net n = new Net(r, reps, 1 + r.nextInt(1000000));
            String err;
            try {
                SCN[s].run(n, r);
                err = check(n);
            } catch (Throwable t) {
                StringBuilder sb = new StringBuilder(t.toString());
                for (int k = 0; k < Math.min(4, t.getStackTrace().length); k++) sb.append("\n   at ").append(t.getStackTrace()[k]);
                err = "exception " + sb;
            }
            line.append(' ').append(NAMES[s]).append(':').append(err == null ? "PASS" : "FAIL");
            if (err != null) { fails++; System.err.println("FAIL seed=" + seed + " scenario " + NAMES[s] + " (" + reps + " replicas): " + err); }
        }
        if (!quiet || fails > 0) System.out.println(line);
        return fails;
    }

    public static void main(String[] args) {
        long seed = args.length > 0 ? Long.parseLong(args[0]) : 1;
        int count = args.length > 1 ? Integer.parseInt(args[1]) : 1;
        int failedSeeds = 0;
        for (int k = 0; k < count; k++) if (runSeed(seed + k, count > 1) > 0) failedSeeds++;
        System.out.println("SUMMARY: " + (count - failedSeeds) + "/" + count + " seeds PASS (seeds " + seed + ".." + (seed + count - 1) + ")");
        if (failedSeeds > 0) System.exit(1);
    }
}
