import Database.DatabaseManager;
import Network.DocumentHub;
import Network.MessageWrapper;
import com.google.gson.*;
import crdt.*;
import java.util.*;

/** Headless server check (no Spring, no SQLite): hub + in-memory fake DB that round-trips snapshots through Gson. */
public class Step6Check {
    static final Gson gson = new Gson();
    static int fails = 0;
    static void check(String what, boolean ok) { System.out.println((ok ? "ok   " : "FAIL ") + what); if (!ok) fails++; }

    static class FakeDb extends DatabaseManager {
        Map<String, String> names = new LinkedHashMap<>(), snaps = new HashMap<>();
        Map<String, String[]> codes = new HashMap<>();   // docId -> {editor, viewer}
        FakeDb() { super(true); }
        public void createDocument(String d, String n, String e, String v) { names.put(d, n); codes.put(d, new String[]{e, v}); }
        public boolean codeOrDocExists(String x) { if (names.containsKey(x)) return true; for (String[] c : codes.values()) if (x.equals(c[0]) || x.equals(c[1])) return true; return false; }
        public boolean documentExists(String d) { return names.containsKey(d); }
        public Map<String, String> validateCode(String code) {
            for (Map.Entry<String, String[]> e : codes.entrySet()) {
                Map<String, String> m = new HashMap<>(); m.put("doc_id", e.getKey());
                if (code.equals(e.getValue()[0])) { m.put("role", "EDITOR"); return m; }
                if (code.equals(e.getValue()[1])) { m.put("role", "VIEWER"); return m; }
            }
            return null;
        }
        public String getCode(String d, String role) { return codes.get(d)[role.equals("EDITOR") ? 0 : 1]; }
        public String getDocumentName(String d) { return names.get(d); }
        public void renameDocument(String d, String n) { names.put(d, n); }
        public List<Map<String, String>> getAllDocuments() { List<Map<String, String>> l = new ArrayList<>(); for (Map.Entry<String, String> e : names.entrySet()) { Map<String, String> m = new HashMap<>(); m.put("id", e.getKey()); m.put("name", e.getValue()); l.add(m); } return l; }
        public void deleteDocument(String d) { names.remove(d); codes.remove(d); snaps.remove(d); }
        public void saveSnapshot(String d, DocumentSnapshot s) { snaps.put(d, gson.toJson(s)); }
        public DocumentSnapshot loadSnapshot(String d) { String j = snaps.get(d); return j == null ? new DocumentSnapshot() : gson.fromJson(j, DocumentSnapshot.class); }
    }

    static class C implements DocumentHub.Conn {
        final String id; final DocumentHub hub; final CollaborativeDocumentController ctl;
        final List<String> inbox = new ArrayList<>(); final List<String> all = new ArrayList<>();
        boolean closed; String color = "", role = "", editorCode, viewerCode, docId; List<JsonObject> lists = new ArrayList<>();
        C(DocumentHub hub, String id, int uid) { this.hub = hub; this.id = id; ctl = new CollaborativeDocumentController(uid); hub.onOpen(id, this); }
        public void send(String j) { inbox.add(j); all.add(j); }
        public void close() { closed = true; }
        void join(String type, String code, String docId) {
            JsonObject p = new JsonObject(); p.addProperty("action", "JOIN"); p.addProperty("username", "u" + id);
            p.addProperty("userId", ctl.getLocalUserId()); p.addProperty("color", "#123456"); p.addProperty("joinType", type);
            if (code != null) p.addProperty("code", code); if (docId != null) p.addProperty("docId", docId);
            hub.onMessage(id, gson.toJson(new MessageWrapper("PRESENCE", p, "")));
            pump();
        }
        void pump() {
            for (String m : new ArrayList<>(inbox)) {
                JsonObject w = JsonParser.parseString(m).getAsJsonObject(); String k = w.get("kind").getAsString();
                JsonElement d = w.get("data");
                if (k.equals("SESSION") && d.getAsJsonObject().get("action").getAsString().equals("ACCEPT")) {
                    JsonObject o = d.getAsJsonObject(); color = o.get("color").getAsString(); role = o.get("role").getAsString();
                    docId = o.has("docId") ? o.get("docId").getAsString() : null;
                    editorCode = o.has("editorCode") ? o.get("editorCode").getAsString() : null;
                    viewerCode = o.has("viewerCode") ? o.get("viewerCode").getAsString() : null;
                } else if (k.equals("SNAPSHOT")) ctl.loadDocument(BlockCRDT.fromSnapshot(gson.fromJson(d, DocumentSnapshot.class)));
                else if (k.equals("CHAR")) ctl.applyRemoteCharOperation(BlockId.fromString(w.get("blockId").getAsString()), gson.fromJson(d, Operation.class));
                else if (k.equals("BLOCK")) ctl.applyRemoteBlockOperation(gson.fromJson(d, BlockOperation.class));
                else if (k.equals("LIST")) lists.add(d.getAsJsonObject());
            }
            inbox.clear();
        }
        void send(List<Outgoing> ops) {
            for (Outgoing o : ops) {
                MessageWrapper w = o.kind == Outgoing.Kind.CHAR ? new MessageWrapper("CHAR", o.charOp, o.blockId.toString())
                                                                 : new MessageWrapper("BLOCK", o.blockOp, o.blockId.toString());
                hub.onMessage(id, gson.toJson(w));
            }
        }
        BlockId first() { return ctl.getDocument().getVisibleBlocks().get(0).id; }
        void type(String s) { for (char ch : s.toCharArray()) send(ctl.localInsertChar(first(), ctl.getDocument().getVisibleBlocks().get(0).CharacterCRDT.getVisibleCharacters().size(), ch, false, false)); }
    }

    public static void main(String[] a) {
        FakeDb db = new FakeDb();
        DocumentHub hub = new DocumentHub(db);

        C A = new C(hub, "A", 111); A.join("CREATE", null, null);
        check("creator is EDITOR and gets both 6-char codes", A.role.equals("EDITOR") && A.editorCode.length() == 6 && A.viewerCode.length() == 6 && !A.editorCode.equals(A.viewerCode));
        C B = new C(hub, "B", 222); B.join("JOIN", A.editorCode, null);
        C V = new C(hub, "V", 333); V.join("JOIN", A.viewerCode, null);
        check("joiner with editor code is EDITOR and sees both codes", B.role.equals("EDITOR") && A.editorCode.equals(B.editorCode) && A.viewerCode.equals(B.viewerCode));
        check("viewer is VIEWER and gets NO codes", V.role.equals("VIEWER") && V.editorCode == null && V.viewerCode == null);
        check("viewer receives no docId", V.docId == null);
        C X = new C(hub, "X", 444); X.join("JOIN", "ZZZZZZ", null);
        check("bad code rejected", X.all.size() == 1 && X.all.get(0).contains("REJECT"));
        C O = new C(hub, "O", 445); O.join("OPEN", "ZZZZZZ", null);
        check("OPEN with invalid editor code rejected", O.all.size() == 1 && O.all.get(0).contains("REJECT"));

        A.type("Hello");
        B.pump(); V.pump();
        B.send(B.ctl.localFormatRange(B.first(), 0, 2, Operation.Attr.BOLD, true));
        A.pump(); V.pump();
        check("editors and viewer converge on 'Hello'", A.ctl.renderText().equals("Hello") && B.ctl.renderText().equals("Hello") && V.ctl.renderText().equals("Hello"));
        check("bold relayed", V.ctl.getDocument().getVisibleBlocks().get(0).CharacterCRDT.getVisibleCharacters().get(0).bold);
        String before = V.ctl.renderText();
        V.send(V.ctl.localInsertChar(V.first(), 0, 'Z', false, false));   // viewer tries to edit
        A.pump(); B.pump();
        check("viewer edit blocked (editors unchanged)", A.ctl.renderText().equals(before) && B.ctl.renderText().equals(before));

        StringBuilder relayedToViewer = new StringBuilder();
        for (String m : V.all) relayedToViewer.append(m);
        boolean leak = false;
        for (C c : new C[]{A, B, V}) for (String m : c.all) if (m.contains("sessionId")) leak = true;
        check("no 'sessionId' in any server->client JSON", !leak);
        check("viewer never received an editor code", !relayedToViewer.toString().contains(A.editorCode));

        // cursor relay is sanitized
        hub.onMessage("A", "{\"kind\":\"CURSOR\",\"data\":{\"blockId\":\"[0, 0000000001]\",\"caretPos\":3,\"sessionId\":\"SECRET\",\"editorCode\":\"SECRET\"}}");
        boolean cursorOk = false; for (String m : V.all) if (m.contains("\"CURSOR\"")) cursorOk = !m.contains("SECRET") && m.contains("caretPos");
        check("cursor relayed without extra fields", cursorOk);

        // RENAME: viewer ignored, editor ok
        hub.onMessage("V", "{\"kind\":\"RENAME\",\"data\":{\"name\":\"hacked\"}}");
        check("viewer cannot rename", db.names.get(A.docId).equals("Untitled Document"));
        hub.onMessage("B", "{\"kind\":\"RENAME\",\"data\":{\"name\":\"My Doc\"}}");
        check("editor rename stored", db.names.get(A.docId).equals("My Doc"));

        // client SNAPSHOT is ignored
        hub.onMessage("A", gson.toJson(new MessageWrapper("SNAPSHOT", new DocumentSnapshot(), "")));
        // autosave + restart
        hub.autosave();
        String dumpA = A.ctl.getDocument().dump();
        DocumentHub hub2 = new DocumentHub(db);                       // "restart"
        C D = new C(hub2, "D", 555); D.join("OPEN", A.editorCode, null);
        check("after restart OPEN joins as EDITOR with content", D.role.equals("EDITOR") && D.ctl.renderText().equals("Hello"));
        check("after restart canonical dump identical (formatting/ids/ops intact)", D.ctl.getDocument().dump().equals(dumpA));
        C E = new C(hub2, "E", 666); E.join("JOIN", D.viewerCode, null);
        check("viewer after restart sees content, no codes", E.ctl.renderText().equals("Hello") && E.editorCode == null);
        D.type("!"); E.pump();
        check("ops flow after restart", E.ctl.renderText().equals("Hello!"));

        // last user leaves -> saved
        D.type("?"); hub2.onClose("D"); hub2.onClose("E");
        check("saved when last user left", db.loadSnapshot(A.docId).chars.size() >= 7);

        // LIST
        C L = new C(hub2, "L", 777); hub2.onMessage("L", "{\"kind\":\"LIST\"}"); L.pump();
        check("LIST returns the document name", !L.lists.isEmpty() && L.lists.get(0).toString().contains("My Doc"));

        // DELETE by viewer ignored, by editor closes everyone
        C F = new C(hub2, "F", 888); F.join("JOIN", A.editorCode, null);
        C G = new C(hub2, "G", 999); G.join("JOIN", A.viewerCode, null);
        hub2.onMessage("G", "{\"kind\":\"SESSION\",\"data\":{\"action\":\"DELETE\"}}");
        check("viewer cannot delete", db.documentExists(A.docId) && !F.closed);
        hub2.onMessage("F", "{\"kind\":\"SESSION\",\"data\":{\"action\":\"DELETE\"}}");
        check("editor delete removes doc and closes sessions", !db.documentExists(A.docId) && F.closed && G.closed);

        // Step 7: cursor colors = lowest free of 4 per document
        FakeDb db3 = new FakeDb(); DocumentHub h3 = new DocumentHub(db3);
        C c1 = new C(h3, "c1", 1); c1.join("CREATE", null, null);
        C c2 = new C(h3, "c2", 2); c2.join("JOIN", c1.editorCode, null);
        C c3 = new C(h3, "c3", 3); c3.join("JOIN", c1.viewerCode, null);
        C c4 = new C(h3, "c4", 4); c4.join("JOIN", c1.editorCode, null);
        check("4 users get 4 distinct colors", new HashSet<>(Arrays.asList(c1.color, c2.color, c3.color, c4.color)).size() == 4);
        String freed = c2.color; h3.onClose("c2");
        C c5 = new C(h3, "c5", 5); c5.join("JOIN", c1.editorCode, null);
        check("a freed color is reused first", c5.color.equals(freed));
        boolean pres = false; for (String m : c1.all) if (m.contains("PRESENCE") && m.contains("\"userId\":3") && m.contains("username")) pres = true;
        check("presence carries userId + username", pres);

        System.out.println(fails == 0 ? "ALL PASS" : fails + " FAILED");
        if (fails > 0) System.exit(1);
    }
}
