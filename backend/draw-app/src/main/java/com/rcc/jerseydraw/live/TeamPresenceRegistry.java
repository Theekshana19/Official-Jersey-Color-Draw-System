package com.rcc.jerseydraw.live;

import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Who is actually connected right now — not who has been issued a link.
 *
 * Presence is in-memory on purpose. A backend restart clears it; leaders reconnect, re-IDENTIFY, and the
 * next REST snapshot is correct again. Persisting "connected" would lie after a restart until every phone
 * happened to touch the server.
 *
 * Refcounts matter: a leader with two tabs open must not flip to offline when only one tab closes.
 */
@Component
public class TeamPresenceRegistry {

    private final Map<String, Map<Long, AtomicInteger>> connectedByDraw = new ConcurrentHashMap<>();

    /** @return true when this is the first live connection for the batch on this draw */
    public boolean connect(String drawCode, long batchId) {
        AtomicInteger count = connectedByDraw
                .computeIfAbsent(drawCode, key -> new ConcurrentHashMap<>())
                .computeIfAbsent(batchId, key -> new AtomicInteger(0));
        return count.incrementAndGet() == 1;
    }

    /** @return true when the batch has no remaining live connections on this draw */
    public boolean disconnect(String drawCode, long batchId) {
        Map<Long, AtomicInteger> draw = connectedByDraw.get(drawCode);
        if (draw == null) {
            return false;
        }
        AtomicInteger count = draw.get(batchId);
        if (count == null) {
            return false;
        }
        int remaining = count.decrementAndGet();
        if (remaining <= 0) {
            draw.remove(batchId, count);
            return true;
        }
        return false;
    }

    public boolean isConnected(String drawCode, long batchId) {
        Map<Long, AtomicInteger> draw = connectedByDraw.get(drawCode);
        if (draw == null) {
            return false;
        }
        AtomicInteger count = draw.get(batchId);
        return count != null && count.get() > 0;
    }

    public Set<Long> connectedBatchIds(String drawCode) {
        Map<Long, AtomicInteger> draw = connectedByDraw.get(drawCode);
        if (draw == null || draw.isEmpty()) {
            return Set.of();
        }
        return Collections.unmodifiableSet(draw.keySet());
    }
}
