package com.rcc.jerseydraw.live;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rcc.jerseydraw.draw.domain.DrawCategory;
import com.rcc.jerseydraw.draw.persistence.DrawEntity;
import com.rcc.jerseydraw.draw.persistence.DrawRepository;
import com.rcc.jerseydraw.event.EventEntity;
import com.rcc.jerseydraw.event.EventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/**
 * Records a live event and arranges for it to be broadcast — in that order, and only if the command that
 * caused it actually committed.
 *
 * <h2>Why the broadcast waits for the commit</h2>
 *
 * Publishing inline would let a client learn about a reveal that then rolled back. The projector would show
 * a result the database does not hold, and no amount of later correction removes it from the room's memory.
 * So the event is persisted inside the caller's transaction — sharing its fate — and the network send is
 * registered as an after-commit callback.
 *
 * {@code Propagation.MANDATORY} enforces the first half of that: this cannot be called outside a
 * transaction, so an event can never exist without a committed cause.
 */
@Service
public class DrawEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(DrawEventPublisher.class);

    private final DrawEventRepository repository;
    private final DrawEventBroadcaster broadcaster;
    private final ObjectMapper objectMapper;
    private final DrawRepository drawRepository;
    private final EventRepository eventRepository;

    public DrawEventPublisher(DrawEventRepository repository,
                              DrawEventBroadcaster broadcaster,
                              ObjectMapper objectMapper,
                              DrawRepository drawRepository,
                              EventRepository eventRepository) {
        this.repository = repository;
        this.broadcaster = broadcaster;
        this.objectMapper = objectMapper;
        this.drawRepository = drawRepository;
        this.eventRepository = eventRepository;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public DrawLiveEvent publish(Long drawId, String drawCode, DrawEventType type, Object payload) {
        // Claim a sequence number by incrementing the draw's counter in one statement, so concurrent
        // commands serialise on that row rather than racing.
        repository.incrementSequence(drawId);
        Long sequence = repository.currentSequence(drawId);
        if (sequence == null) {
            throw new IllegalStateException("No draw " + drawId + " to sequence an event against.");
        }

        Instant occurredAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        String eventId = UUID.randomUUID().toString();

        /*
         * Round identity, read from the draw row rather than passed in by each caller.
         *
         * Deliberate: a caller that had to supply the category could supply the wrong one, and every event
         * would then be mislabelled on the projector. Reading it here means the label always matches the row
         * the sequence number came from. The draw is already in the persistence context at this point — the
         * command that is publishing has it loaded — so this costs nothing.
         */
        RoundIdentity round = identify(drawId);

        DrawLiveEvent event = new DrawLiveEvent(
                eventId, round.eventCode(), drawCode, round.category(), round.roundOrder(),
                type, sequence, occurredAt, payload);

        repository.save(new DrawEventEntity(
                drawId, sequence, eventId, type, toJson(payload), occurredAt));

        scheduleBroadcast(event);
        return event;
    }

    /**
     * Sends after the transaction commits, or not at all.
     *
     * If there is no active synchronisation — which should not happen given MANDATORY propagation, but is
     * cheap to handle — the event is sent immediately rather than dropped, since it has already been
     * persisted.
     */
    private void scheduleBroadcast(DrawLiveEvent event) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            broadcaster.broadcast(event);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                broadcaster.broadcast(event);
            }

            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) {
                    // Deliberately silent on the wire: the cause rolled back, so as far as every client is
                    // concerned nothing happened. Logged because a rollback here is worth knowing about.
                    log.warn("Not broadcasting {} seq {} for draw {}: transaction did not commit",
                            event.eventType(), event.sequenceNumber(), event.drawCode());
                }
            }
        });
    }

    /** Where a round sits: which event owns it, and which round of that event it is. */
    private record RoundIdentity(String eventCode, DrawCategory category, Integer roundOrder) {
    }

    private RoundIdentity identify(Long drawId) {
        DrawEntity draw = drawRepository.findById(drawId).orElse(null);
        if (draw == null) {
            return new RoundIdentity(null, null, null);
        }
        String eventCode = eventRepository.findById(draw.getEventId())
                .map(EventEntity::getEventCode)
                .orElse(null);
        return new RoundIdentity(eventCode, draw.getCategory(), draw.getRoundOrder());
    }

    private String toJson(Object payload) {
        if (payload == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            // The event still matters even if the diagnostic copy of its payload cannot be written.
            log.error("Could not serialise payload for the event log", e);
            return null;
        }
    }
}
