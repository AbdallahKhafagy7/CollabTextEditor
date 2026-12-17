import crdt.*;
import java.util.*;

/** javac -d /tmp/out src/main/java/crdt/*.java tests/Step1Check.java && java -cp /tmp/out Step1Check */
public class Step1Check {
    static int fails = 0;
    static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS " : "FAIL ") + name);
        if (!ok) fails++;
    }
    static CharacterId id(int u, long c) { return new CharacterId(u, LocalClock.pad(c)); }

    static void shuffleApply(CharacterCRDT t, List<Operation> ops, long seed) {
        List<Operation> l = new ArrayList<>(ops);
        Collections.shuffle(l, new Random(seed));
        for (Operation o : l) t.apply(o);
    }

    public static void main(String[] a) {
        CharacterId root = new CharacterId(0, LocalClock.ZERO);

        // 1. duplicate insert after delete stays deleted
        CharacterCRDT t = new CharacterCRDT();
        Operation ins = Operation.insert(id(1, 1), root, 'A');
        t.apply(ins);
        t.apply(Operation.delete(id(1, 1), id(1, 2)));
        t.apply(ins);
        check("dup insert after delete stays deleted", t.getText().isEmpty() && t.findNode(id(1, 1)).deleted);

        // 2. child before parent -> AB
        t = new CharacterCRDT();
        t.apply(Operation.insert(id(1, 2), id(1, 1), 'B'));
        check("child parked", t.pendingCount() == 1 && t.getText().isEmpty());
        t.apply(Operation.insert(id(1, 1), root, 'A'));
        check("child-before-parent converges to AB", t.getText().equals("AB") && t.pendingCount() == 0);

        // 2b. delete before insert arrives
        t = new CharacterCRDT();
        t.apply(Operation.delete(id(1, 1), id(2, 5)));
        t.apply(Operation.insert(id(1, 1), root, 'A'));
        check("delete-before-insert converges (deleted)", t.getText().isEmpty());

        // 3. bold vs italic concurrent, every order
        List<Operation> ops = new ArrayList<>();
        ops.add(Operation.insert(id(1, 1), root, 'A'));
        ops.add(Operation.format(id(1, 1), Operation.Attr.BOLD, true, id(1, 2)));
        ops.add(Operation.format(id(1, 1), Operation.Attr.ITALIC, true, id(2, 2)));
        boolean ok = true;
        for (long s = 0; s < 20; s++) {
            CharacterCRDT x = new CharacterCRDT();
            shuffleApply(x, ops, s);
            CharacterNode n = x.findNode(id(1, 1));
            ok &= n.bold && n.italic;
        }
        check("bold + italic concurrent: both apply in any order", ok);

        // 3b. bold vs un-bold: higher opId wins in any order
        ops = new ArrayList<>();
        ops.add(Operation.insert(id(1, 1), root, 'A'));
        ops.add(Operation.format(id(1, 1), Operation.Attr.BOLD, true, id(1, 5)));
        ops.add(Operation.format(id(1, 1), Operation.Attr.BOLD, false, id(2, 5)));
        ok = true;
        for (long s = 0; s < 20; s++) {
            CharacterCRDT x = new CharacterCRDT();
            shuffleApply(x, ops, s);
            ok &= !x.findNode(id(1, 1)).bold;
        }
        check("bold vs un-bold: (5,2) beats (5,1) in any order", ok);

        // 3c. format on deleted char still applies
        t = new CharacterCRDT();
        t.apply(Operation.insert(id(1, 1), root, 'A'));
        t.apply(Operation.delete(id(1, 1), id(1, 2)));
        t.apply(Operation.format(id(1, 1), Operation.Attr.BOLD, true, id(1, 3)));
        check("format applies to deleted char", t.findNode(id(1, 1)).bold);

        // 3d. delete vs restore LWW, any order
        ops = new ArrayList<>();
        ops.add(Operation.insert(id(1, 1), root, 'A'));
        ops.add(Operation.delete(id(1, 1), id(1, 2)));
        ops.add(Operation.restore(id(1, 1), id(2, 3)));
        ops.add(Operation.delete(id(3, 1), id(3, 1))); // unknown target, parked forever
        ok = true;
        for (long s = 0; s < 20; s++) {
            CharacterCRDT x = new CharacterCRDT();
            shuffleApply(x, ops, s);
            ok &= x.getText().equals("A");
        }
        check("restore (higher opId) beats delete in any order", ok);

        // 4. concurrent inserts at same position: YXAB
        ops = new ArrayList<>();
        ops.add(Operation.insert(id(1, 1), root, 'A'));
        ops.add(Operation.insert(id(1, 2), id(1, 1), 'B'));
        ops.add(Operation.insert(id(1, 3), root, 'X'));
        ops.add(Operation.insert(id(2, 3), root, 'Y'));
        ok = true;
        for (long s = 0; s < 30; s++) {
            CharacterCRDT x = new CharacterCRDT();
            shuffleApply(x, ops, s);
            ok &= x.getText().equals("YXAB");
        }
        check("concurrent inserts at start give YXAB in any order", ok);

        // 5. ids compare right past 6000 and clock observe
        LocalClock c = new LocalClock(7);
        CharacterId prev = c.next();
        ok = true;
        for (int i = 0; i < 7000; i++) {
            CharacterId n = c.next();
            ok &= prev.compareTo(n) < 0;
            prev = n;
        }
        check("ids strictly increasing past 6000", ok);
        c.observe(LocalClock.pad(50000));
        check("observe jumps counter", c.next().clock.equals(LocalClock.pad(50001)));
        c.observe(LocalClock.pad(10));
        check("observe never goes backwards", c.next().clock.equals(LocalClock.pad(50002)));

        System.out.println(fails == 0 ? "ALL PASS" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
