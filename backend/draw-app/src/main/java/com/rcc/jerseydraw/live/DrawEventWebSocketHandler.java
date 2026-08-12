package com.rcc.jerseydraw.live;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rcc.jerseydraw.batch.BatchEntity;
import com.rcc.jerseydraw.batch.BatchRepository;
import com.rcc.jerseydraw.draw.persistence.DrawEntity;
import com.rcc.jerseydraw.draw.persistence.DrawRepository;
import com.rcc.jerseydraw.event.EventRepository;
import com.rcc.jerseydraw.security.TeamSessionEntity;
import com.rcc.jerseydraw.security.TeamTokenService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.time.Instant;
import java.util.Optional;

/**
 * The live endpoints: {@code /ws/draw/{drawCode}} for one round, {@code /ws/event/{eventCode}} for the
 * whole ceremony.
 *
 * Plain WebSocket with JSON frames rather than STOMP over SockJS. The traffic here is one-directional
 * server-to-client broadcast on a single topic per draw, so STOMP's subscription management, acknowledgement
 * modes and message brokers would all be machinery for a problem this does not have — and it would put a
 * SockJS and stomp.js dependency into a bundle that a team leader downloads over venue wifi. The browser's
 * native WebSocket needs nothing.
 *
 * <h2>What a client may send</h2>
 *
 * Almost nothing, and nothing that changes a draw. Two frames are accepted:
 *
 * - {@code IDENTIFY} with a team token, so the server can attribute the connection to a batch, refresh that
 *   team's last-seen time, and let the admin see who is actually connected. Authorisation is derived from the
 *   token, exactly as on REST; an unrecognised token is ignored rather than answered, so the socket cannot be
 *   used to probe for valid tokens. Works on both draw-scoped and event-scoped sockets.
 * - {@code PING}, answered with {@code PONG}, so a client behind a proxy that drops idle connections can keep
 *   one alive and can measure round-trip latency.
 *
 * Everything else is discarded. There is no frame that locks a draw, reveals a colour or changes attendance,
 * because those are authenticated REST commands and this transport has no authority.
 */
@Component
public class DrawEventWebSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(DrawEventWebSocketHandler.class);

    static final String DRAW_CODE_ATTRIBUTE = "drawCode";
    private static final String IDENTIFIED_BATCH_ATTRIBUTE = "identifiedBatchId";
    private static final String IDENTIFIED_DRAW_CODE_ATTRIBUTE = "identifiedDrawCode";
    private static final String IDENTIFIED_DRAW_ID_ATTRIBUTE = "identifiedDrawId";

    private final DrawEventBroadcaster broadcaster;
    private final DrawEventPublisher publisher;
    private final DrawRepository drawRepository;
    private final DrawEventRepository eventRepository;
    private final BatchRepository batchRepository;
    private final EventRepository eventCatalogue;
    private final TeamTokenService tokenService;
    private final TeamPresenceRegistry presenceRegistry;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;

    public DrawEventWebSocketHandler(DrawEventBroadcaster broadcaster,
                                     DrawEventPublisher publisher,
                                     DrawRepository drawRepository,
                                     DrawEventRepository eventRepository,
                                     BatchRepository batchRepository,
                                     EventRepository eventCatalogue,
                                     TeamTokenService tokenService,
                                     TeamPresenceRegistry presenceRegistry,
                                     TransactionTemplate transactionTemplate,
                                     ObjectMapper objectMapper) {
        this.broadcaster = broadcaster;
        this.publisher = publisher;
        this.drawRepository = drawRepository;
        this.eventRepository = eventRepository;
        this.batchRepository = batchRepository;
        this.eventCatalogue = eventCatalogue;
        this.tokenService = tokenService;
        this.presenceRegistry = presenceRegistry;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        String code = lastPathSegment(session);
        if (code == null) {
            session.close(CloseStatus.BAD_DATA.withReason("No code in the path"));
            return;
        }

        /*
         * Two shapes of subscription on one handler.
         *
         * /ws/event/{eventCode} follows the whole ceremony: both rounds, in order, on one connection. That is
         * what the projector and the control centre want, and it is why the operator never has to switch URLs
         * when Senior finishes and Junior begins.
         *
         * /ws/draw/{drawCode} follows a single round, which is what a team leader's phone wants — it has no
         * use for the other category's traffic.
         *
         * Neither confers any authority. Both deliver the same redacted payloads, so subscribing at the event
         * level reveals nothing a round-level subscriber could not already see.
         */
        if (isEventSubscription(session)) {
            attachToEvent(session, code);
            return;
        }

        Optional<DrawEntity> draw = findDraw(code);
        if (draw.isEmpty()) {
            session.close(CloseStatus.NOT_ACCEPTABLE.withReason("Unknown draw"));
            return;
        }
        String drawCode = code;

        session.getAttributes().put(DRAW_CODE_ATTRIBUTE, drawCode);
        broadcaster.register(drawCode, session);

        // Tell the client where the server is, so it can tell "new" from "already seen" the moment it has a
        // REST snapshot. Without this a client joining mid-ceremony cannot establish a baseline.
        Long currentSequence = transactionTemplate.execute(status ->
                eventRepository.currentSequence(draw.get().getId()));

        broadcaster.sendTo(drawCode, session, new DrawLiveEvent.Hello(
                drawCode,
                currentSequence == null ? 0L : currentSequence,
                Instant.now(),
                "Live notifications only. Commands go over REST."));
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        JsonNode frame;
        try {
            frame = objectMapper.readTree(message.getPayload());
        } catch (Exception ignored) {
            return; // Unparseable input from a client is not worth a response.
        }

        String subscriptionKey = (String) session.getAttributes().get(DRAW_CODE_ATTRIBUTE);
        String type = frame.path("type").asText("");
        switch (type) {
            case "PING" -> broadcaster.sendTo(subscriptionKey, session, java.util.Map.of(
                    "eventType", "PONG", "serverTime", Instant.now().toString()));
            case "IDENTIFY" -> identify(session, subscriptionKey, frame.path("token").asText(null));
            default -> {
                // Nothing else is accepted. Silence rather than an error, so this cannot be used to
                // enumerate what the server understands.
            }
        }
    }

    /**
     * Attributes the connection to a batch using its token.
     *
     * Emits {@code TEAM_CONNECTED} so the admin can see which leaders are actually on the system, and
     * refreshes last-seen so that presence survives a backend restart as a timestamp rather than as in-memory
     * state that would come back wrong.
     *
     * On an event-scoped socket the token's own draw is used — a Junior leader may identify while Senior is
     * live without switching URLs.
     */
    private void identify(WebSocketSession session, String subscriptionKey, String token) {
        if (token == null || token.isBlank() || subscriptionKey == null) {
            return;
        }
        // Already identified: refreshing the timestamp is fine, re-announcing is noise.
        boolean firstTime = session.getAttributes().get(IDENTIFIED_BATCH_ATTRIBUTE) == null;

        try {
            transactionTemplate.executeWithoutResult(status -> {
                TeamSessionEntity teamSession = tokenService.resolve(token);
                DrawEntity draw = drawRepository.findById(teamSession.getDrawId()).orElseThrow();
                String drawCode = draw.getDrawCode();

                if (!subscriptionKey.startsWith("event:") && !drawCode.equals(subscriptionKey)) {
                    // A token for a different draw than this socket is watching; treat as unrecognised.
                    throw new IllegalStateException("Token does not belong to " + subscriptionKey);
                }

                session.getAttributes().put(IDENTIFIED_BATCH_ATTRIBUTE, teamSession.getBatchId());
                session.getAttributes().put(IDENTIFIED_DRAW_CODE_ATTRIBUTE, drawCode);
                session.getAttributes().put(IDENTIFIED_DRAW_ID_ATTRIBUTE, draw.getId());

                if (firstTime) {
                    boolean becameConnected = presenceRegistry.connect(drawCode, teamSession.getBatchId());
                    if (becameConnected) {
                        BatchEntity batch = batchRepository.findById(teamSession.getBatchId()).orElseThrow();
                        publisher.publish(draw.getId(), drawCode, DrawEventType.TEAM_CONNECTED,
                                new DrawLiveEvent.TeamConnectedPayload(
                                        batch.getId(), batch.getDisplayName(), batch.badgeInitials()));
                    }
                }
            });
        } catch (RuntimeException failure) {
            // Unrecognised or mismatched token. No response, so the socket cannot be used to probe tokens.
            log.debug("Ignoring an IDENTIFY frame on {}", subscriptionKey);
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        String subscriptionKey = (String) session.getAttributes().get(DRAW_CODE_ATTRIBUTE);
        if (subscriptionKey != null) {
            broadcaster.unregister(subscriptionKey, session, status);
        }

        Long batchId = (Long) session.getAttributes().get(IDENTIFIED_BATCH_ATTRIBUTE);
        String drawCode = (String) session.getAttributes().get(IDENTIFIED_DRAW_CODE_ATTRIBUTE);
        Long drawId = (Long) session.getAttributes().get(IDENTIFIED_DRAW_ID_ATTRIBUTE);
        if (batchId == null || drawCode == null || drawId == null) {
            return;
        }

        if (!presenceRegistry.disconnect(drawCode, batchId)) {
            return;
        }

        try {
            transactionTemplate.executeWithoutResult(tx -> {
                BatchEntity batch = batchRepository.findById(batchId).orElse(null);
                if (batch == null) {
                    return;
                }
                publisher.publish(drawId, drawCode, DrawEventType.TEAM_DISCONNECTED,
                        new DrawLiveEvent.TeamDisconnectedPayload(
                                batch.getId(), batch.getDisplayName(), batch.badgeInitials()));
            });
        } catch (RuntimeException failure) {
            log.debug("Could not publish TEAM_DISCONNECTED for batch {} on {}", batchId, drawCode, failure);
        }
    }

    /**
     * Attaches a ceremony-wide subscriber.
     *
     * The greeting's {@code currentSequence} is deliberately 0 here. Sequence numbers are per round, so a
     * single number cannot describe two of them, and inventing a combined one would give the client's gap
     * detector something meaningless to compare against. An event-level subscriber therefore treats every
     * arriving event as a prompt to re-read the REST snapshot — which is what the projector already does, and
     * why it survives a reconnect without needing history.
     */
    private void attachToEvent(WebSocketSession session, String eventCode) throws Exception {
        boolean known = Boolean.TRUE.equals(transactionTemplate.execute(status ->
                eventCatalogue.findByEventCode(eventCode).isPresent()));
        if (!known) {
            session.close(CloseStatus.NOT_ACCEPTABLE.withReason("Unknown event"));
            return;
        }

        String key = DrawEventBroadcaster.eventKey(eventCode);
        session.getAttributes().put(DRAW_CODE_ATTRIBUTE, key);
        broadcaster.register(key, session);

        broadcaster.sendTo(key, session, new DrawLiveEvent.Hello(
                eventCode,
                0L,
                Instant.now(),
                "Ceremony-wide notifications for every round. Re-read REST on each event; commands go over REST."));
    }

    private static boolean isEventSubscription(WebSocketSession session) {
        String path = session.getUri() == null ? null : session.getUri().getPath();
        return path != null && path.contains("/ws/event/");
    }

    private Optional<DrawEntity> findDraw(String drawCode) {
        return transactionTemplate.execute(status -> drawRepository.findByDrawCode(drawCode));
    }

    private static String lastPathSegment(WebSocketSession session) {
        String path = session.getUri() == null ? null : session.getUri().getPath();
        if (path == null) {
            return null;
        }
        int index = path.lastIndexOf('/');
        if (index < 0 || index == path.length() - 1) {
            return null;
        }
        return java.net.URLDecoder.decode(path.substring(index + 1), java.nio.charset.StandardCharsets.UTF_8);
    }
}
