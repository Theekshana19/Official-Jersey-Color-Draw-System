package com.rcc.jerseydraw.event;

import com.rcc.jerseydraw.shared.ApiException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Resolves which event an admin request refers to.
 *
 * The committee runs one tournament at a time, so the endpoints accept an optional event code and fall
 * back to the single active event. Falling back only when exactly one is active — rather than picking
 * the newest — means a second event appearing turns into a clear error instead of silently retargeting
 * every batch and colour edit.
 */
@Service
public class EventLookup {

    private final EventRepository repository;

    public EventLookup(EventRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public EventEntity resolve(String eventCode) {
        if (eventCode != null && !eventCode.isBlank()) {
            return repository.findByEventCode(eventCode)
                    .orElseThrow(() -> ApiException.notFound("EVENT_NOT_FOUND", "No event " + eventCode + "."));
        }
        List<EventEntity> active = repository.findAll().stream()
                .filter(event -> "ACTIVE".equals(event.getStatus()))
                .toList();
        if (active.isEmpty()) {
            throw ApiException.notFound("EVENT_NOT_FOUND", "There is no active event.");
        }
        if (active.size() > 1) {
            throw ApiException.badRequest("EVENT_AMBIGUOUS",
                    "More than one active event; specify eventCode.");
        }
        return active.getFirst();
    }
}
