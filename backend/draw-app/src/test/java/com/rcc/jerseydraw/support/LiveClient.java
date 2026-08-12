package com.rcc.jerseydraw.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * A real WebSocket client for tests.
 *
 * Deliberately a genuine socket against a running server rather than a mocked handler: the properties being
 * checked — that events arrive, in order, with the right contents, to twenty clients at once — are properties
 * of the transport, and a mock would assert only that the code calls itself.
 */
public class LiveClient implements AutoCloseable {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final WebSocketSession session;
    private final List<JsonNode> frames;

    private LiveClient(WebSocketSession session, List<JsonNode> frames) {
        this.session = session;
        this.frames = frames;
    }

    /** Subscribes to one round. */
    public static LiveClient connect(int port, String drawCode) {
        return open("ws://localhost:" + port + "/ws/draw/" + drawCode);
    }

    /** Subscribes to the whole ceremony: every round of one event on one connection. */
    public static LiveClient connectEvent(int port, String eventCode) {
        return open("ws://localhost:" + port + "/ws/event/" + eventCode);
    }

    private static LiveClient open(String url) {
        List<JsonNode> frames = new CopyOnWriteArrayList<>();

        TextWebSocketHandler handler = new TextWebSocketHandler() {
            @Override
            protected void handleTextMessage(WebSocketSession session, TextMessage message)
                    throws Exception {
                frames.add(MAPPER.readTree(message.getPayload()));
            }
        };

        try {
            WebSocketSession session = new StandardWebSocketClient()
                    .execute(handler, url)
                    .get(10, TimeUnit.SECONDS);
            return new LiveClient(session, frames);
        } catch (Exception e) {
            throw new IllegalStateException("Could not open a live connection", e);
        }
    }

    public List<JsonNode> allFrames() {
        return frames;
    }

    /** Only the sequenced events, ignoring the HELLO greeting and any PONG. */
    public List<JsonNode> events() {
        return frames.stream()
                .filter(frame -> frame.has("sequenceNumber") && frame.has("eventType"))
                .toList();
    }

    public List<String> eventTypes() {
        return events().stream().map(event -> event.path("eventType").asText()).toList();
    }

    /** The greeting, waited for rather than assumed: it arrives a moment after the handshake returns. */
    public JsonNode hello() {
        long deadline = System.currentTimeMillis() + 5_000;
        while (true) {
            JsonNode hello = frames.stream()
                    .filter(frame -> frame.has("currentSequence"))
                    .findFirst()
                    .orElse(null);
            if (hello != null) {
                return hello;
            }
            if (System.currentTimeMillis() >= deadline) {
                throw new AssertionError("No HELLO frame was received");
            }
            sleep(25);
        }
    }

    public void identify(String token) {
        send("{\"type\":\"IDENTIFY\",\"token\":\"" + token + "\"}");
    }

    public void send(String frame) {
        try {
            session.sendMessage(new TextMessage(frame));
        } catch (IOException e) {
            throw new IllegalStateException("Could not send on the live connection", e);
        }
    }

    /** Waits for at least {@code count} events, so tests do not race the network. */
    public void awaitEvents(int count, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (events().size() >= count) {
                return;
            }
            sleep(25);
        }
        throw new AssertionError("Expected at least " + count + " events but saw "
                + events().size() + ": " + eventTypes());
    }

    /** Waits for an event of a given type, returning it. */
    public JsonNode awaitEvent(String eventType, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            for (JsonNode event : events()) {
                if (eventType.equals(event.path("eventType").asText())) {
                    return event;
                }
            }
            sleep(25);
        }
        throw new AssertionError("Never saw " + eventType + "; got " + eventTypes());
    }

    public boolean isOpen() {
        return session.isOpen();
    }

    @Override
    public void close() {
        try {
            session.close(CloseStatus.NORMAL);
        } catch (IOException ignored) {
            // Already gone.
        }
    }

    public static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
