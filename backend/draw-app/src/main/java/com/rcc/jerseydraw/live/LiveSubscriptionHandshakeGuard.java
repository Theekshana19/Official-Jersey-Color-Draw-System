package com.rcc.jerseydraw.live;

import com.rcc.jerseydraw.draw.persistence.DrawRepository;
import com.rcc.jerseydraw.event.EventRepository;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Turns away a subscription to something that does not exist, before the WebSocket is established.
 *
 * <h2>Why at the handshake rather than after connecting</h2>
 *
 * The handler used to accept the upgrade and then close the session with {@code NOT_ACCEPTABLE}. That looks
 * equivalent and is not: closing a session from inside {@code afterConnectionEstablished}, before the
 * connection is fully open, left a Tomcat client waiting on a socket that was neither usable nor properly
 * closed. A test that subscribed to an unknown event took **697 seconds** to finish, against roughly five
 * seconds for every other test in the same class — the client sat until an idle timeout expired.
 *
 * Rejecting during the handshake avoids that entirely, and gives the caller a plain HTTP 404 they can
 * actually act on rather than a socket that opens and then dies for no stated reason.
 *
 * <h2>What this is not</h2>
 *
 * Not authorisation. The live stream is a public, redacted broadcast — every payload is already safe for the
 * audience, so there is nothing here to authorise. This only ensures a subscriber is watching a real round or
 * a real event, so that typos fail immediately instead of looking like a silent ceremony.
 */
@Component
public class LiveSubscriptionHandshakeGuard implements HandshakeInterceptor {

    private final DrawRepository drawRepository;
    private final EventRepository eventRepository;
    private final TransactionTemplate transactionTemplate;

    public LiveSubscriptionHandshakeGuard(DrawRepository drawRepository,
                                          EventRepository eventRepository,
                                          TransactionTemplate transactionTemplate) {
        this.drawRepository = drawRepository;
        this.eventRepository = eventRepository;
        this.transactionTemplate = transactionTemplate;
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request,
                                   ServerHttpResponse response,
                                   WebSocketHandler handler,
                                   Map<String, Object> attributes) {
        String path = request.getURI().getPath();
        String code = lastSegment(path);
        if (code == null || code.isBlank()) {
            response.setStatusCode(HttpStatus.BAD_REQUEST);
            return false;
        }

        boolean known = Boolean.TRUE.equals(transactionTemplate.execute(status -> path.contains("/ws/event/")
                ? eventRepository.findByEventCode(code).isPresent()
                : drawRepository.findByDrawCode(code).isPresent()));

        if (!known) {
            response.setStatusCode(HttpStatus.NOT_FOUND);
            return false;
        }
        return true;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request,
                              ServerHttpResponse response,
                              WebSocketHandler handler,
                              Exception exception) {
        // Nothing to do: the handler registers the session itself, so there is no state to unwind here.
    }

    private static String lastSegment(String path) {
        if (path == null) {
            return null;
        }
        int index = path.lastIndexOf('/');
        if (index < 0 || index == path.length() - 1) {
            return null;
        }
        return URLDecoder.decode(path.substring(index + 1), StandardCharsets.UTF_8);
    }
}
