package com.rcc.jerseydraw.live;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Holds the open sockets for each draw and fans events out to them.
 *
 * <h2>One public stream, no private channels</h2>
 *
 * Every client — admin, twenty phones, the projector — subscribes to the same per-draw stream, and every
 * event on it is redacted to what a member of the audience may see. There is deliberately no per-team topic:
 * a channel named after a predictable batch id is not authorisation, and the alternative of securing twenty
 * private channels buys nothing, because no client needs private live data. A team's own colour arrives in
 * the REST response to its own reveal, over an authenticated call.
 *
 * That means the redaction question for WebSocket has a one-line answer: the payload records in
 * {@link DrawLiveEvent} are the only shapes that go out, and none of them can carry an unrevealed colour.
 *
 * <h2>Delivery</h2>
 *
 * Best-effort by design. A send failure closes the socket rather than being retried, because the client's
 * reconnect path already handles this correctly: it re-reads a REST snapshot and rebases its sequence number.
 * Trying to guarantee delivery here would duplicate that logic and get it subtly wrong.
 */
@Component
public class DrawEventBroadcaster {

    private static final Logger log = LoggerFactory.getLogger(DrawEventBroadcaster.class);

    /**
     * How long a single send may take before the session is considered stuck, and how much may queue up for a
     * slow client. Twenty teams finishing at once means twenty events fanned to every screen within a few
     * hundred milliseconds, so there has to be some headroom — but a client that cannot keep up is better
     * disconnected than allowed to consume memory, because reconnecting resyncs it from REST anyway.
     */
    private static final int SEND_TIME_LIMIT_MS = 5_000;
    private static final int SEND_BUFFER_LIMIT_BYTES = 512 * 1024;

    /** Keyed by session id so the raw session from a close callback can find its decorated counterpart. */
    private final Map<String, Map<String, WebSocketSession>> sessionsByDraw = new ConcurrentHashMap<>();
    private final ObjectMapper objectMapper;

    public DrawEventBroadcaster(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * Wraps the session so concurrent sends are serialised properly.
     *
     * This is not optional. Several commands committing at the same moment broadcast from different threads,
     * and a raw Tomcat session rejects a second write while the first is still in flight — which surfaced as
     * events silently going missing under load, because the failed send closed the socket. Synchronising
     * around {@code sendMessage} is not sufficient, since the underlying write completes asynchronously;
     * Spring's decorator is the mechanism that handles it.
     */
    public void register(String drawCode, WebSocketSession session) {
        WebSocketSession serialised = new ConcurrentWebSocketSessionDecorator(
                session, SEND_TIME_LIMIT_MS, SEND_BUFFER_LIMIT_BYTES);
        sessionsByDraw.computeIfAbsent(drawCode, key -> new ConcurrentHashMap<>())
                .put(session.getId(), serialised);
        log.info("Live client attached to {} ({} attached)", drawCode, connectionCount(drawCode));
    }

    /**
     * @param status why the socket closed. Logged because on event day "the projector went blank" needs an
     *               answer, and the difference between a leader locking their phone (NORMAL / GOING_AWAY) and
     *               the server giving up on a slow client (SESSION_NOT_RELIABLE) is the whole diagnosis.
     */
    public void unregister(String drawCode, WebSocketSession session, CloseStatus status) {
        Map<String, WebSocketSession> sessions = sessionsByDraw.get(drawCode);
        if (sessions != null) {
            sessions.remove(session.getId());
        }
        log.info("Live client detached from {} with {} ({} attached)",
                drawCode, status, connectionCount(drawCode));
    }

    public int connectionCount(String drawCode) {
        Map<String, WebSocketSession> sessions = sessionsByDraw.get(drawCode);
        return sessions == null ? 0 : sessions.size();
    }

    /**
     * The key an event-level subscriber registers under.
     *
     * Prefixed so an event code and a draw code can never collide in the one registry — {@code RCC-LEGENDS-2026}
     * and {@code RCC-2026-001-S} are different namespaces and must stay that way.
     */
    public static String eventKey(String eventCode) {
        return "event:" + eventCode;
    }

    /**
     * Fans one event out to its round's subscribers and to the event's subscribers.
     *
     * Two audiences, one send loop. A team leader's phone is watching one round — its own — and has no use for
     * the other category's traffic. The projector and the control centre are watching the ceremony, which is
     * both rounds in order, and must not have to reconnect to a different URL when Senior finishes. Rather
     * than making the projector open two sockets and stitch them together, an event-level subscriber receives
     * every round's events on one connection and labels each from the envelope's {@code category}.
     *
     * A client subscribed to both would receive an event twice, which is harmless by design: events carry an
     * {@code eventId} and correctness never depends on exactly-once delivery.
     */
    public void broadcast(DrawLiveEvent event) {
        String frame = serialise(event);
        if (frame == null) {
            return;
        }
        deliver(sessionsByDraw.get(event.drawCode()), frame, event);
        if (event.eventCode() != null) {
            deliver(sessionsByDraw.get(eventKey(event.eventCode())), frame, event);
        }
    }

    private void deliver(Map<String, WebSocketSession> sessions, String frame, DrawLiveEvent event) {
        if (sessions == null || sessions.isEmpty()) {
            return;
        }
        for (WebSocketSession session : sessions.values()) {
            sendTo(session, frame, event);
        }
    }

    /**
     * Sends one frame to one client: the HELLO greeting, or a PONG.
     *
     * Takes the draw code so the session can be looked up in the registry, because the handler holds the raw
     * Tomcat session and the raw session must never be written to directly. HELLO is sent on the container
     * thread at the exact moment other connections are being announced to everybody, so a raw write here is
     * a write racing a broadcast on the same endpoint — Tomcat rejects the second one with the endpoint in
     * state {@code TEXT_PARTIAL_WRITING}, and the failure handling below then drops a client that had just
     * successfully connected. Twenty phones connecting at once lost three of them to precisely this.
     */
    public void sendTo(String drawCode, WebSocketSession session, Object message) {
        String frame = serialise(message);
        if (frame != null) {
            sendTo(serialisedFor(drawCode, session), frame, null);
        }
    }

    /**
     * The registered, write-serialising wrapper for a session, or the session itself if it is not registered
     * — which happens only when a socket is being rejected before registration, where a plain write is safe
     * because no broadcast can reach it.
     */
    private WebSocketSession serialisedFor(String drawCode, WebSocketSession session) {
        Map<String, WebSocketSession> sessions = sessionsByDraw.get(drawCode);
        WebSocketSession registered = sessions == null ? null : sessions.get(session.getId());
        return registered == null ? session : registered;
    }

    private void sendTo(WebSocketSession session, String frame, DrawLiveEvent event) {
        if (!session.isOpen()) {
            return;
        }
        try {
            // Safe to call from any thread: the session is a ConcurrentWebSocketSessionDecorator.
            session.sendMessage(new TextMessage(frame));
        } catch (IOException | RuntimeException failure) {
            // RuntimeException on purpose. A client that exceeds the decorator's buffer or send-time limit
            // gets a SessionLimitExceededException, and letting that escape would abandon the rest of the
            // fan-out loop — one leader on bad wifi would stop the projector from being updated.
            log.warn("Dropping live client after a failed send{}",
                    event == null ? "" : " of " + event.eventType() + " seq " + event.sequenceNumber(),
                    failure);
            closeQuietly(session);
        }
    }

    private void closeQuietly(WebSocketSession session) {
        try {
            session.close();
        } catch (IOException ignored) {
            // Already gone; the handler's afterConnectionClosed will unregister it.
        }
    }

    private String serialise(Object message) {
        try {
            return objectMapper.writeValueAsString(message);
        } catch (Exception failure) {
            log.error("Could not serialise a live message", failure);
            return null;
        }
    }
}
