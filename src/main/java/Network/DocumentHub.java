package Network;

import Database.DatabaseManager;
import com.google.gson.*;
import crdt.*;

import java.util.*;

/**
 * All server logic, free of Spring so it can be tested headlessly.
 * One DocumentReplica per active document; every editor op is applied here, relayed, and autosaved.
 * Everything is synchronized on the hub (course project: simplest correct thing).
 */
public class DocumentHub {

    /** One WebSocket connection. */
    public interface Conn { void send(String json); void close(); }

    private static class Client {
        final String id; final Conn conn;
        String docId, role, username = "", color = "#3498db";
        int userId;
        Client(String id, Conn conn) { this.id = id; this.conn = conn; }
        boolean joined() { return docId != null; }
    }

    private static class Doc {
        final String id; final DocumentReplica replica; boolean dirty;
        final List<Client> clients = new ArrayList<>();
        Doc(String id, DocumentReplica replica) { this.id = id; this.replica = replica; }
    }

    private static final String[] COLORS = {"#e74c3c", "#3498db", "#2ecc71", "#f39c12"};   // 4 cursor colors per document
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    private final Gson gson = new Gson();
    private final DatabaseManager db;
    private final Map<String, Client> clients = new HashMap<>();
    private final Map<String, Doc> docs = new HashMap<>();
    private final Random rnd = new Random();

    public DocumentHub(DatabaseManager db) { this.db = db; }

    public synchronized void onOpen(String id, Conn conn) { clients.put(id, new Client(id, conn)); }

    public synchronized void onClose(String id) {
        Client c = clients.remove(id);
        if (c == null || !c.joined()) return;
        Doc d = docs.get(c.docId);
        c.docId = null;
        if (d == null) return;
        d.clients.remove(c);
        JsonObject p = new JsonObject();
        p.addProperty("action", "LEAVE");
        p.addProperty("username", c.username);
        p.addProperty("userId", c.userId);
        broadcast(d, null, json("PRESENCE", p, ""));
        if (d.clients.isEmpty()) {            // last user left: save and free memory
            if (d.dirty) save(d);
            docs.remove(d.id);
        }
    }

    /** Called every 5 s: saves documents that changed. */
    public synchronized void autosave() {
        for (Doc d : docs.values()) if (d.dirty) save(d);
    }

    public synchronized void onMessage(String id, String text) {
        Client c = clients.get(id);
        if (c == null) return;
        try {
            JsonObject w = JsonParser.parseString(text).getAsJsonObject();
            String kind = str(w, "kind", "");
            JsonElement dataEl = w.get("data");
            JsonObject data = (dataEl != null && dataEl.isJsonObject()) ? dataEl.getAsJsonObject() : new JsonObject();

            if ("LIST".equals(kind)) { sendList(c); return; }
            if ("PRESENCE".equals(kind) && !c.joined() && "JOIN".equals(str(data, "action", ""))) { join(c, data); return; }
            if (!c.joined()) return;
            Doc d = docs.get(c.docId);
            if (d == null) return;
            boolean editor = "EDITOR".equals(c.role);

            switch (kind) {
                case "CHAR": {
                    if (!editor) return;                                  // viewers cannot edit
                    Operation op = gson.fromJson(data, Operation.class);
                    d.replica.apply(BlockId.fromString(str(w, "blockId", "")), op);
                    d.dirty = true;
                    broadcast(d, c, json("CHAR", data, str(w, "blockId", "")));
                    break;
                }
                case "BLOCK": {
                    if (!editor) return;
                    BlockOperation op = gson.fromJson(data, BlockOperation.class);
                    d.replica.apply(op);
                    d.dirty = true;
                    broadcast(d, c, json("BLOCK", data, str(w, "blockId", "")));
                    break;
                }
                case "CURSOR": {
                    JsonObject p = new JsonObject();                      // whitelist: nothing else is relayed
                    p.addProperty("username", c.username);
                    p.addProperty("userId", c.userId);
                    p.addProperty("color", c.color);
                    p.addProperty("blockId", str(data, "blockId", ""));
                    p.addProperty("caretPos", data.has("caretPos") ? data.get("caretPos").getAsInt() : 0);
                    for (String key : new String[]{"selectionStart", "selectionEnd"}) {
                        if (data.has(key)) p.addProperty(key, data.get(key).getAsInt());
                    }
                    broadcast(d, c, json("CURSOR", p, ""));
                    break;
                }
                case "RENAME": {
                    if (!editor) return;
                    String name = str(data, "name", "").trim();
                    if (name.isEmpty()) return;
                    if (name.length() > 100) name = name.substring(0, 100);
                    db.renameDocument(d.id, name);
                    JsonObject p = new JsonObject();
                    p.addProperty("action", "RENAMED");
                    p.addProperty("name", name);
                    broadcast(d, null, json("SESSION", p, ""));
                    break;
                }
                case "SESSION": {
                    if (editor && "DELETE".equals(str(data, "action", ""))) deleteDocument(d);
                    break;
                }
                default:
                    break;                                                // SNAPSHOT etc. from clients: ignored
            }
        } catch (Exception e) {
            System.err.println("Bad message ignored: " + e.getMessage());
        }
    }

    // ───────────────────────── join / create ─────────────────────────

    private void join(Client c, JsonObject p) {
        String type = str(p, "joinType", "JOIN");
        String docId, role;
        if ("CREATE".equals(type)) {
            docId = newCode();
            String ec = newCode(), vc = newCode();
            db.createDocument(docId, "Untitled Document", ec, vc);
            DocumentReplica r = new DocumentReplica();
            r.apply(BlockOperation.insert(new BlockId(0, LocalClock.pad(1)), r.getRootId()));   // shared first block
            Doc nd = new Doc(docId, r);
            docs.put(docId, nd);
            save(nd);
            role = "EDITOR";
        } else if ("OPEN".equals(type)) {
            Map<String, String> info = db.validateCode(str(p, "code", ""));
            if (info == null || !"EDITOR".equals(info.get("role"))) { reject(c); return; }
            docId = info.get("doc_id");
            role = "EDITOR";
        } else {
            Map<String, String> info = db.validateCode(str(p, "code", ""));
            if (info == null) { reject(c); return; }
            docId = info.get("doc_id");
            role = info.get("role");
        }

        Doc d = docs.get(docId);
        if (d == null) {
            DocumentReplica r = DocumentReplica.fromSnapshot(db.loadSnapshot(docId));
            if (r.findBlock(new BlockId(0, LocalClock.pad(1))) == null && r.getAllBlocksInOrder().isEmpty())
                r.apply(BlockOperation.insert(new BlockId(0, LocalClock.pad(1)), r.getRootId()));
            d = new Doc(docId, r);
            docs.put(docId, d);
        }

        c.docId = docId;
        c.role = role;
        c.username = str(p, "username", "User");
        c.color = lowestFreeColor(d);
        c.userId = p.has("userId") ? p.get("userId").getAsInt() : 0;

        JsonObject acc = new JsonObject();
        acc.addProperty("action", "ACCEPT");
        acc.addProperty("role", role);
        acc.addProperty("name", db.getDocumentName(docId));
        acc.addProperty("color", c.color);
        if ("EDITOR".equals(role)) {                                      // codes go to editors only
            acc.addProperty("docId", docId);
            acc.addProperty("editorCode", db.getCode(docId, "EDITOR"));
            acc.addProperty("viewerCode", db.getCode(docId, "VIEWER"));
        }
        c.conn.send(json("SESSION", acc, ""));
        c.conn.send(json("SNAPSHOT", gson.toJsonTree(d.replica.toSnapshot()), ""));

        for (Client o : d.clients) c.conn.send(json("PRESENCE", presence("JOIN", o), ""));
        d.clients.add(c);
        broadcast(d, c, json("PRESENCE", presence("JOIN", c), ""));
    }

    /** Lowest of the 4 colors not used by a user currently in the document (wraps around if all 4 are taken). */
    private String lowestFreeColor(Doc d) {
        for (String col : COLORS) {
            boolean used = false;
            for (Client o : d.clients) if (col.equals(o.color)) used = true;
            if (!used) return col;
        }
        return COLORS[d.clients.size() % COLORS.length];
    }

    private JsonObject presence(String action, Client c) {
        JsonObject p = new JsonObject();
        p.addProperty("action", action);
        p.addProperty("username", c.username);
        p.addProperty("userId", c.userId);
        p.addProperty("color", c.color);
        return p;
    }

    private void reject(Client c) {
        JsonObject r = new JsonObject();
        r.addProperty("action", "REJECT");
        r.addProperty("reason", "Invalid sharing code. Please check and try again.");
        c.conn.send(json("SESSION", r, ""));
    }

    private void sendList(Client c) {
        JsonArray arr = new JsonArray();
        for (Map<String, String> m : db.getAllDocuments()) {
            JsonObject o = new JsonObject();
            o.addProperty("id", m.get("id"));
            o.addProperty("name", m.get("name"));
            arr.add(o);
        }
        JsonObject p = new JsonObject();
        p.add("documents", arr);
        c.conn.send(json("LIST", p, ""));
    }

    private void deleteDocument(Doc d) {
        JsonObject p = new JsonObject();
        p.addProperty("action", "DELETED");
        String msg = json("SESSION", p, "");
        for (Client o : new ArrayList<>(d.clients)) {
            o.docId = null;
            o.conn.send(msg);
            o.conn.close();
        }
        d.clients.clear();
        docs.remove(d.id);
        db.deleteDocument(d.id);
    }

    // ───────────────────────── helpers ─────────────────────────

    private void save(Doc d) {
        db.saveSnapshot(d.id, d.replica.toSnapshot());
        d.dirty = false;
    }

    private void broadcast(Doc d, Client except, String msg) {
        for (Client o : d.clients) if (o != except) o.conn.send(msg);
    }

    private String json(String kind, JsonElement data, String blockId) {
        return gson.toJson(new MessageWrapper(kind, data, blockId));
    }

    private static String str(JsonObject o, String key, String def) {
        JsonElement e = o.get(key);
        return (e == null || e.isJsonNull()) ? def : e.getAsString();
    }

    private String newCode() {
        while (true) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 6; i++) sb.append(ALPHABET.charAt(rnd.nextInt(ALPHABET.length())));
            String code = sb.toString();
            if (!db.codeOrDocExists(code)) return code;
        }
    }
}
