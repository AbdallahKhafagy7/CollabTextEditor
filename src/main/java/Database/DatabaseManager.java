package Database;

import crdt.BlockId;
import crdt.CharacterId;
import crdt.DocumentSnapshot;

import java.sql.*;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class DatabaseManager {
    private static final String DB_URL = "jdbc:sqlite:" + System.getProperty("editor.db", "collaborative_editor.db");
    protected Connection conn;

    public DatabaseManager() {
        try {
            conn = DriverManager.getConnection(DB_URL);
            initializeDatabase();
        } catch (SQLException e) {
            System.err.println("Database connection failed: " + e.getMessage());
        }
    }

    protected DatabaseManager(boolean noDb) { }

    private void initializeDatabase() throws SQLException {
        try (Statement st = conn.createStatement()) {
            
            try (ResultSet rs = st.executeQuery("PRAGMA table_info(documents)")) {
                while (rs.next()) {
                    if ("crdt_state".equals(rs.getString("name"))) {
                        st.execute("DROP TABLE documents");
                        st.execute("DROP TABLE IF EXISTS sharing_codes");
                        st.execute("DROP TABLE IF EXISTS exported_files");
                        break;
                    }
                }
            }
            st.execute("CREATE TABLE IF NOT EXISTS documents (doc_id TEXT PRIMARY KEY, name TEXT NOT NULL)");
            st.execute("CREATE TABLE IF NOT EXISTS sharing_codes (code TEXT PRIMARY KEY, doc_id TEXT NOT NULL, role TEXT NOT NULL)");
            st.execute("CREATE TABLE IF NOT EXISTS blocks (doc_id TEXT NOT NULL, block_id TEXT NOT NULL, slot TEXT, slot_op TEXT, "
                    + "deleted INTEGER NOT NULL, del_op TEXT, PRIMARY KEY (doc_id, block_id))");
            st.execute("CREATE TABLE IF NOT EXISTS slots (doc_id TEXT NOT NULL, slot_id TEXT NOT NULL, parent TEXT, "
                    + "PRIMARY KEY (doc_id, slot_id))");
            st.execute("CREATE TABLE IF NOT EXISTS chars (doc_id TEXT NOT NULL, block_id TEXT NOT NULL, char_id TEXT NOT NULL, "
                    + "parent_id TEXT, value TEXT, code INTEGER NOT NULL, author INTEGER NOT NULL, deleted INTEGER NOT NULL, "
                    + "bold INTEGER NOT NULL, italic INTEGER NOT NULL, del_op TEXT, bold_op TEXT, italic_op TEXT, origin TEXT, "
                    + "PRIMARY KEY (doc_id, block_id, char_id))");
            boolean hasOrigin = false;                       // older database files: add the origin column
            try (ResultSet rs = st.executeQuery("PRAGMA table_info(chars)")) {
                while (rs.next()) if ("origin".equals(rs.getString("name"))) hasOrigin = true;
            }
            if (!hasOrigin) st.execute("ALTER TABLE chars ADD COLUMN origin TEXT");
        }
    }

    //id helpers
    private static String s(BlockId id) { return id == null ? null : id.userId + ":" + id.clock; }
    private static String s(CharacterId id) { return id == null ? null : id.userId + ":" + id.clock; }
    private static BlockId b(String v) {
        if (v == null) return null;
        int i = v.indexOf(':');
        return new BlockId(Integer.parseInt(v.substring(0, i)), v.substring(i + 1));
    }
    private static CharacterId c(String v) {
        if (v == null) return null;
        int i = v.indexOf(':');
        return new CharacterId(Integer.parseInt(v.substring(0, i)), v.substring(i + 1));
    }

    //documents / codes
    public synchronized void createDocument(String docId, String name, String editorCode, String viewerCode) {
        try {
            exec("INSERT INTO documents (doc_id, name) VALUES (?, ?)", docId, name);
            exec("INSERT INTO sharing_codes (code, doc_id, role) VALUES (?, ?, 'EDITOR')", editorCode, docId);
            exec("INSERT INTO sharing_codes (code, doc_id, role) VALUES (?, ?, 'VIEWER')", viewerCode, docId);
        } catch (SQLException e) { e.printStackTrace(); }
    }

    public synchronized boolean codeOrDocExists(String value) {
        return one("SELECT 1 FROM sharing_codes WHERE code = ?", value) != null
                || one("SELECT 1 FROM documents WHERE doc_id = ?", value) != null;
    }

    public synchronized boolean documentExists(String docId) {
        return one("SELECT 1 FROM documents WHERE doc_id = ?", docId) != null;
    }

    /** @return {doc_id, role} or null */
    public synchronized Map<String, String> validateCode(String code) {
        try (PreparedStatement p = conn.prepareStatement("SELECT doc_id, role FROM sharing_codes WHERE code = ?")) {
            p.setString(1, code);
            try (ResultSet rs = p.executeQuery()) {
                if (rs.next()) {
                    Map<String, String> m = new HashMap<>();
                    m.put("doc_id", rs.getString(1));
                    m.put("role", rs.getString(2));
                    return m;
                }
            }
        } catch (SQLException e) { e.printStackTrace(); }
        return null;
    }

    public synchronized String getCode(String docId, String role) {
        try (PreparedStatement p = conn.prepareStatement("SELECT code FROM sharing_codes WHERE doc_id = ? AND role = ?")) {
            p.setString(1, docId);
            p.setString(2, role);
            try (ResultSet rs = p.executeQuery()) { if (rs.next()) return rs.getString(1); }
        } catch (SQLException e) { e.printStackTrace(); }
        return "";
    }

    public synchronized String getDocumentName(String docId) {
        String n = one("SELECT name FROM documents WHERE doc_id = ?", docId);
        return n == null ? "Untitled Document" : n;
    }

    public synchronized void renameDocument(String docId, String newName) {
        try { exec("UPDATE documents SET name = ? WHERE doc_id = ?", newName, docId); }
        catch (SQLException e) { e.printStackTrace(); }
    }

    public synchronized List<Map<String, String>> getAllDocuments() {
        List<Map<String, String>> docs = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT doc_id, name FROM documents ORDER BY name, doc_id")) {
            while (rs.next()) {
                Map<String, String> d = new HashMap<>();
                d.put("id", rs.getString(1));
                d.put("name", rs.getString(2));
                docs.add(d);
            }
        } catch (SQLException e) { e.printStackTrace(); }
        return docs;
    }

    public synchronized void deleteDocument(String docId) {
        try {
            for (String t : new String[]{"chars", "blocks", "slots", "sharing_codes", "documents"}) {
                exec("DELETE FROM " + t + " WHERE doc_id = ?", docId);
            }
        } catch (SQLException e) { e.printStackTrace(); }
    }

    //content
    public synchronized void saveSnapshot(String docId, DocumentSnapshot snap) {
        try {
            conn.setAutoCommit(false);
            try {
                exec("DELETE FROM chars WHERE doc_id = ?", docId);
                exec("DELETE FROM blocks WHERE doc_id = ?", docId);
                exec("DELETE FROM slots WHERE doc_id = ?", docId);
                try (PreparedStatement p = conn.prepareStatement("INSERT INTO slots (doc_id, slot_id, parent) VALUES (?, ?, ?)")) {
                    for (DocumentSnapshot.SlotRow r : snap.slots) {
                        p.setString(1, docId); p.setString(2, s(r.id)); p.setString(3, s(r.parent));
                        p.addBatch();
                    }
                    p.executeBatch();
                }
                try (PreparedStatement p = conn.prepareStatement(
                        "INSERT INTO blocks (doc_id, block_id, slot, slot_op, deleted, del_op) VALUES (?, ?, ?, ?, ?, ?)")) {
                    for (DocumentSnapshot.BlockRow r : snap.blocks) {
                        p.setString(1, docId); p.setString(2, s(r.id)); p.setString(3, s(r.slot)); p.setString(4, s(r.slotOp));
                        p.setInt(5, r.deleted ? 1 : 0); p.setString(6, s(r.delOp));
                        p.addBatch();
                    }
                    p.executeBatch();
                }
                try (PreparedStatement p = conn.prepareStatement(
                        "INSERT INTO chars (doc_id, block_id, char_id, parent_id, value, code, author, deleted, bold, italic, del_op, bold_op, italic_op, origin) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                    for (DocumentSnapshot.CharRow r : snap.chars) {
                        p.setString(1, docId); p.setString(2, s(r.blockId)); p.setString(3, s(r.id)); p.setString(4, s(r.parentId));
                        p.setString(5, Character.isSurrogate(r.value) ? "?" : String.valueOf(r.value));
                        p.setInt(6, r.value); p.setInt(7, r.author);
                        p.setInt(8, r.deleted ? 1 : 0); p.setInt(9, r.bold ? 1 : 0); p.setInt(10, r.italic ? 1 : 0);
                        p.setString(11, s(r.delOp)); p.setString(12, s(r.boldOp)); p.setString(13, s(r.italicOp));
                        p.setString(14, s(r.origin));
                        p.addBatch();
                    }
                    p.executeBatch();
                }
                conn.commit();
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(true);
            }
        } catch (SQLException e) { e.printStackTrace(); }
    }

    public synchronized DocumentSnapshot loadSnapshot(String docId) {
        DocumentSnapshot snap = new DocumentSnapshot();
        try {
            try (PreparedStatement p = conn.prepareStatement("SELECT slot_id, parent FROM slots WHERE doc_id = ?")) {
                p.setString(1, docId);
                try (ResultSet rs = p.executeQuery()) {
                    while (rs.next()) {
                        DocumentSnapshot.SlotRow r = new DocumentSnapshot.SlotRow();
                        r.id = b(rs.getString(1)); r.parent = b(rs.getString(2));
                        snap.slots.add(r);
                    }
                }
            }
            try (PreparedStatement p = conn.prepareStatement("SELECT block_id, slot, slot_op, deleted, del_op FROM blocks WHERE doc_id = ?")) {
                p.setString(1, docId);
                try (ResultSet rs = p.executeQuery()) {
                    while (rs.next()) {
                        DocumentSnapshot.BlockRow r = new DocumentSnapshot.BlockRow();
                        r.id = b(rs.getString(1)); r.slot = b(rs.getString(2)); r.slotOp = b(rs.getString(3));
                        r.deleted = rs.getInt(4) != 0; r.delOp = b(rs.getString(5));
                        snap.blocks.add(r);
                    }
                }
            }
            try (PreparedStatement p = conn.prepareStatement(
                    "SELECT block_id, char_id, parent_id, code, author, deleted, bold, italic, del_op, bold_op, italic_op, origin FROM chars WHERE doc_id = ?")) {
                p.setString(1, docId);
                try (ResultSet rs = p.executeQuery()) {
                    while (rs.next()) {
                        DocumentSnapshot.CharRow r = new DocumentSnapshot.CharRow();
                        r.blockId = b(rs.getString(1)); r.id = c(rs.getString(2)); r.parentId = c(rs.getString(3));
                        r.value = (char) rs.getInt(4); r.author = rs.getInt(5);
                        r.deleted = rs.getInt(6) != 0; r.bold = rs.getInt(7) != 0; r.italic = rs.getInt(8) != 0;
                        r.delOp = c(rs.getString(9)); r.boldOp = c(rs.getString(10)); r.italicOp = c(rs.getString(11));
                        r.origin = c(rs.getString(12));
                        snap.chars.add(r);
                    }
                }
            }
        } catch (SQLException e) { e.printStackTrace(); }
        return snap;
    }

    //tiny helpers
    private void exec(String sql, String... args) throws SQLException {
        try (PreparedStatement p = conn.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) p.setString(i + 1, args[i]);
            p.executeUpdate();
        }
    }

    private String one(String sql, String arg) {
        try (PreparedStatement p = conn.prepareStatement(sql)) {
            p.setString(1, arg);
            try (ResultSet rs = p.executeQuery()) { if (rs.next()) return rs.getString(1); }
        } catch (SQLException e) { e.printStackTrace(); }
        return null;
    }
}
