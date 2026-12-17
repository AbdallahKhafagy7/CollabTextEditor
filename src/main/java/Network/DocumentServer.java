package Network;

import Database.DatabaseManager;
import jakarta.annotation.Nonnull;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Thin Spring adapter: wraps sessions (safe concurrent sends) and forwards everything to DocumentHub. */
@Component
public class DocumentServer extends TextWebSocketHandler {
    private static final int SEND_TIME_LIMIT_MS = 10_000;
    private static final int BUFFER_LIMIT = 128 * 1024 * 1024;

    private final DocumentHub hub = new DocumentHub(new DatabaseManager());
    private final Map<String, WebSocketSession> sessions = new ConcurrentHashMap<>();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "autosave");
        t.setDaemon(true);
        return t;
    });

    public DocumentServer() {
        timer.scheduleWithFixedDelay(() -> {
            try { hub.autosave(); } catch (Exception e) { System.err.println("Autosave failed: " + e.getMessage()); }
        }, 5, 5, TimeUnit.SECONDS);
    }

    @Override
    public void afterConnectionEstablished(@Nonnull WebSocketSession session) {
        WebSocketSession safe = new ConcurrentWebSocketSessionDecorator(session, SEND_TIME_LIMIT_MS, BUFFER_LIMIT);
        sessions.put(session.getId(), safe);
        hub.onOpen(session.getId(), new DocumentHub.Conn() {
            @Override public void send(String json) {
                try { if (safe.isOpen()) safe.sendMessage(new TextMessage(json)); } catch (Exception ignored) { }
            }
            @Override public void close() {
                try { safe.close(CloseStatus.NORMAL); } catch (Exception ignored) { }
            }
        });
    }

    @Override
    public void afterConnectionClosed(@Nonnull WebSocketSession session, @Nonnull CloseStatus status) {
        sessions.remove(session.getId());
        hub.onClose(session.getId());
    }

    @Override
    public void handleTextMessage(@Nonnull WebSocketSession session, @Nonnull TextMessage message) {
        hub.onMessage(session.getId(), message.getPayload());
    }

    @PreDestroy
    public void shutdown() {
        timer.shutdownNow();
        hub.autosave();
    }
}
