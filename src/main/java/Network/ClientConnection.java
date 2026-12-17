package Network;

import com.google.gson.Gson;
import crdt.*;

import jakarta.websocket.ContainerProvider;
import jakarta.websocket.WebSocketContainer;
import org.springframework.web.socket.*;
import org.springframework.web.socket.client.WebSocketClient;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;

/**
 * Client side of the WebSocket. mode: CREATE (new document), JOIN (target = sharing code),
 * OPEN (target = editor code, joins as editor) or LIST (only asks the server for the document list).
 */
public class ClientConnection extends TextWebSocketHandler {
    private static final int MAX_IMPORT_MESSAGE_SIZE = 128 * 1024 * 1024;

    private WebSocketSession session;
    private final Gson gson = new Gson();
    private final ui.EditorUI editorUI;
    private final String serverUrl;
    private final String mode;
    private final String target;

    public ClientConnection(ui.EditorUI editorUI, String serverUrl, String mode, String target) {
        this.editorUI  = editorUI;
        this.serverUrl = serverUrl;
        this.mode      = mode;
        this.target    = target == null ? "" : target;
    }

    /** @return true if connected; on failure the UI shows an alert (no stack trace). */
    public boolean connect() {
        try {
            WebSocketContainer container = ContainerProvider.getWebSocketContainer();
            container.setDefaultMaxTextMessageBufferSize(MAX_IMPORT_MESSAGE_SIZE);
            container.setDefaultMaxBinaryMessageBufferSize(MAX_IMPORT_MESSAGE_SIZE);
            WebSocketClient client = new StandardWebSocketClient(container);
            client.execute(this, serverUrl).get();
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            editorUI.onConnectionFailed("Connection interrupted.");
        } catch (ExecutionException e) {
            editorUI.onConnectionFailed("Could not connect to " + serverUrl + ". Is the server running and the address correct?");
        } catch (RuntimeException e) {
            editorUI.onConnectionFailed("Invalid server address: " + serverUrl);
        }
        return false;
    }

    public void disconnect() {
        if (session != null && session.isOpen()) {
            try { session.close(CloseStatus.NORMAL); } catch (IOException ignored) { }
        }
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        this.session = session;
        if ("LIST".equals(mode)) {
            sendWrapper(new MessageWrapper("LIST", new HashMap<String, String>(), ""));
        } else {
            editorUI.onConnected();
            sendPresence();
        }
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        try {
            MessageWrapper wrapper = gson.fromJson(message.getPayload(), MessageWrapper.class);
            Map<?, ?> event = (wrapper.data != null && wrapper.data.isJsonObject())
                    ? gson.fromJson(wrapper.data, Map.class) : null;

            if ("CHAR".equals(wrapper.kind)) {
                Operation op = gson.fromJson(wrapper.data, Operation.class);
                editorUI.onRemoteOperationReceived(BlockId.fromString(wrapper.blockId), op);
            } else if ("BLOCK".equals(wrapper.kind)) {
                editorUI.onRemoteBlockOperationReceived(gson.fromJson(wrapper.data, BlockOperation.class));
            } else if ("PRESENCE".equals(wrapper.kind) && event != null) {
                String action = String.valueOf(event.get("action"));
                int uid = intOf(event.get("userId"));
                if ("JOIN".equals(action)) editorUI.onUserJoined(uid, String.valueOf(event.get("username")), String.valueOf(event.get("color")));
                else if ("LEAVE".equals(action)) editorUI.onUserLeft(uid);
            } else if ("CURSOR".equals(wrapper.kind) && event != null) {
                Double caret = (Double) event.get("caretPos");
                editorUI.onRemoteCursorUpdated(intOf(event.get("userId")), String.valueOf(event.get("username")), String.valueOf(event.get("color")),
                        String.valueOf(event.get("blockId")), caret == null ? 0 : caret.intValue(),
                        intOf(event.get("selectionStart")), intOf(event.get("selectionEnd")));
            } else if ("SESSION".equals(wrapper.kind) && event != null) {
                String action = String.valueOf(event.get("action"));
                if ("REJECT".equals(action)) {
                    editorUI.onSessionJoinRejected(String.valueOf(event.get("reason")));
                } else if ("ACCEPT".equals(action)) {
                    editorUI.onSessionAccepted(str(event, "role"), str(event, "docId"), str(event, "name"),
                            str(event, "editorCode"), str(event, "viewerCode"), str(event, "color"));
                } else if ("RENAMED".equals(action)) {
                    editorUI.onDocumentRenamed(str(event, "name"));
                } else if ("DELETED".equals(action)) {
                    editorUI.onSessionDeleted();
                }
            } else if ("SNAPSHOT".equals(wrapper.kind)) {
                editorUI.onRemoteDocumentSnapshotReceived(
                        BlockCRDT.fromSnapshot(gson.fromJson(wrapper.data, DocumentSnapshot.class)));
            } else if ("LIST".equals(wrapper.kind) && event != null) {
                List<String[]> docs = new ArrayList<>();
                Object arr = event.get("documents");
                if (arr instanceof List) {
                    for (Object o : (List<?>) arr) {
                        Map<?, ?> m = (Map<?, ?>) o;
                        docs.add(new String[]{String.valueOf(m.get("id")), String.valueOf(m.get("name"))});
                    }
                }
                editorUI.onDocumentList(docs);
                disconnect();
            }
        } catch (Exception e) {
            System.err.println("Error parsing message: " + e.getMessage());
        }
    }

    private static int intOf(Object o) {
        return (o instanceof Number) ? ((Number) o).intValue() : 0;
    }

    private static String str(Map<?, ?> m, String key) {
        Object v = m.get(key);
        return v == null ? "" : String.valueOf(v);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        this.session = null;
        if (!"LIST".equals(mode)) editorUI.onDisconnected();
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable throwable) {
        System.err.println("WebSocket error: " + throwable.getMessage());
        if (!"LIST".equals(mode)) editorUI.onDisconnected();
    }

    public void sendOperation(Operation op, BlockId blockId) {
        sendWrapper(new MessageWrapper("CHAR", op, blockId.toString()));
    }

    public void sendBlockOperation(BlockOperation op, BlockId blockId) {
        sendWrapper(new MessageWrapper("BLOCK", op, blockId.toString()));
    }

    public void sendCursor(String blockId, int caretPos, int start, int end) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("blockId", blockId);
        payload.put("caretPos", caretPos);
        payload.put("selectionStart", start);
        payload.put("selectionEnd", end);
        sendWrapper(new MessageWrapper("CURSOR", payload, blockId));
    }

    public void sendRename(String name) {
        Map<String, String> payload = new HashMap<>();
        payload.put("name", name);
        sendWrapper(new MessageWrapper("RENAME", payload, ""));
    }

    public void sendDeleteSession() {
        Map<String, String> payload = new HashMap<>();
        payload.put("action", "DELETE");
        sendWrapper(new MessageWrapper("SESSION", payload, ""));
    }

    public boolean isConnected() {
        return session != null && session.isOpen();
    }

    private void sendPresence() {
        Map<String, Object> payload = new HashMap<>();
        payload.put("action", "JOIN");
        payload.put("username", editorUI.getUsername());
        payload.put("userId", editorUI.getUserId());
        payload.put("color", editorUI.getUserColor());
        payload.put("joinType", mode);
        if ("JOIN".equals(mode)) payload.put("code", target);
        if ("OPEN".equals(mode)) payload.put("code", target);
        sendWrapper(new MessageWrapper("PRESENCE", payload, ""));
    }

    private void sendWrapper(MessageWrapper wrapper) {
        if (session == null || !session.isOpen()) return;
        try {
            session.sendMessage(new TextMessage(gson.toJson(wrapper)));
        } catch (IOException e) {
            System.err.println("Send failed: " + e.getMessage());
        }
    }
}
