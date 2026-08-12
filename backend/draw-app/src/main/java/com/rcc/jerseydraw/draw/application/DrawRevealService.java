package com.rcc.jerseydraw.draw.application;

import com.rcc.draw.draw.domain.AttendanceStatus;
import com.rcc.draw.draw.domain.DrawStatus;
import com.rcc.jerseydraw.audit.AuditService;
import com.rcc.jerseydraw.batch.BatchEntity;
import com.rcc.jerseydraw.batch.BatchRepository;
import com.rcc.jerseydraw.colour.ColourView;
import com.rcc.jerseydraw.colour.JerseyColourRepository;
import com.rcc.jerseydraw.draw.domain.RevealMethod;
import com.rcc.jerseydraw.draw.domain.RevealStatus;
import com.rcc.jerseydraw.draw.persistence.DrawAllocationEntity;
import com.rcc.jerseydraw.draw.persistence.DrawAllocationRepository;
import com.rcc.jerseydraw.draw.persistence.DrawEntity;
import com.rcc.jerseydraw.draw.persistence.DrawParticipantEntity;
import com.rcc.jerseydraw.draw.persistence.DrawParticipantRepository;
import com.rcc.jerseydraw.draw.persistence.DrawRepository;
import com.rcc.jerseydraw.live.DrawEventPublisher;
import com.rcc.jerseydraw.live.DrawEventType;
import com.rcc.jerseydraw.live.DrawLiveEvent;
import com.rcc.jerseydraw.shared.ApiException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Releasing a result, and publishing it.
 *
 * Nothing here generates anything. There is no pool of remaining colours to draw from, no random
 * number generator on any code path, and no write to {@code draw_allocations} at all — the row this
 * service returns was written once, during the lock, and is only being read.
 *
 * <h2>Idempotency</h2>
 *
 * The first call fixes {@code revealedAt} and the method permanently. Every later call returns exactly
 * the same facts and is never an error. That is what makes a double-tapped button, a retried HTTP
 * request, a page refresh and a reconnection all safe: the value is protected, not the request.
 *
 * "One spin" means no re-roll. It does not mean one animation, and a leader whose phone dropped
 * mid-spin must be able to get back to their own result — so being locked out is the one outcome this
 * service will never produce.
 */
@Service
public class DrawRevealService {

    public record RevealedResult(
            Long batchId,
            String displayName,
            String badgeInitials,
            ColourView colour,
            boolean firstReveal,
            Instant revealedAt,
            RevealMethod method) {
    }

    private final DrawRepository drawRepository;
    private final DrawParticipantRepository participantRepository;
    private final DrawAllocationRepository allocationRepository;
    private final BatchRepository batchRepository;
    private final JerseyColourRepository colourRepository;
    private final AuditService auditService;
    private final DrawEventPublisher eventPublisher;

    public DrawRevealService(DrawRepository drawRepository,
                             DrawParticipantRepository participantRepository,
                             DrawAllocationRepository allocationRepository,
                             BatchRepository batchRepository,
                             JerseyColourRepository colourRepository,
                             AuditService auditService,
                             DrawEventPublisher eventPublisher) {
        this.drawRepository = drawRepository;
        this.participantRepository = participantRepository;
        this.allocationRepository = allocationRepository;
        this.batchRepository = batchRepository;
        this.colourRepository = colourRepository;
        this.auditService = auditService;
        this.eventPublisher = eventPublisher;
    }

    /**
     * Releases the allocation that already exists for this batch.
     *
     * @param requireReady true for a team driving its own reveal, false for an admin acting on a team's
     *                     behalf. Attendance gates who may press the button; it has never gated what
     *                     the answer is.
     */
    @Transactional
    public RevealedResult release(Long drawId, Long batchId, RevealMethod method, boolean requireReady) {
        // The draw row is taken under a WRITE lock first, before the participant row.
        //
        // This ordering is load-bearing, not defensive. Publishing a sequenced event increments a counter on
        // this same row, so a plain read here would take a shared lock that later has to be upgraded — and
        // two teams revealing at the same moment would each hold a shared lock while waiting for the other to
        // release it. That is a textbook lock-upgrade deadlock, and it is exactly what SQL Server reported
        // under a five-team simultaneous reveal before this was changed. Acquiring the write lock up front
        // costs a brief serialisation and removes the cycle entirely.
        DrawEntity draw = drawRepository.findByIdForUpdate(drawId)
                .orElseThrow(() -> ApiException.notFound("DRAW_NOT_FOUND", "No such draw."));

        if (draw.getStatus() != DrawStatus.LIVE) {
            throw ApiException.conflict("DRAW_NOT_LIVE", "The ceremony is not open.");
        }

        // Row lock, so a double-tapped SPIN arriving on two threads cannot both write a first reveal.
        DrawParticipantEntity participant = participantRepository.findForUpdate(drawId, batchId)
                .orElseThrow(() -> ApiException.notFound("NOT_A_PARTICIPANT",
                        "This batch is not a participant in this draw."));

        DrawAllocationEntity allocation = allocationRepository.findByDrawIdAndBatchId(drawId, batchId)
                .orElseThrow(() -> ApiException.conflict("NO_ALLOCATION",
                        "This batch has no allocation in this draw."));

        if (requireReady && participant.getAttendanceStatus() != AttendanceStatus.READY
                && !participant.getRevealStatus().isReleased()) {
            throw ApiException.conflict("TEAM_NOT_READY",
                    "This team is not marked ready at the venue yet.");
        }

        boolean firstReveal = participant.release(method, Instant.now());
        participantRepository.save(participant);

        BatchEntity batch = batchRepository.findById(batchId)
                .orElseThrow(() -> ApiException.notFound("BATCH_NOT_FOUND", "No such batch."));
        ColourView colour = colourRepository.findById(allocation.getColourId())
                .map(ColourView::of)
                .orElseThrow(() -> ApiException.notFound("COLOUR_NOT_FOUND", "Allocated colour is missing."));

        if (firstReveal) {
            // Recording the colour here is safe: this batch has just been told it, so the audit log is
            // not revealing anything that is still secret.
            auditService.recordTeam(drawId, AuditService.RESULT_RELEASED, batchId, payload(
                    "method", method.name(),
                    "colourSlot", colour.colourNumber(),
                    "colourName", colour.name()));

            // Identity only. The audience learns that this batch is spinning, not what it got — the whole
            // point of the two-stage reveal is that the room finds out when the wheel stops.
            eventPublisher.publish(drawId, draw.getDrawCode(), DrawEventType.TEAM_REVEAL_STARTED,
                    new DrawLiveEvent.RevealStartedPayload(
                            batchId, batch.getDisplayName(), batch.badgeInitials()));
        } else {
            auditService.recordTeam(drawId, AuditService.RESULT_REPLAYED, batchId, payload(
                    "originalMethod", participant.getRevealMethod().name()));
        }

        return new RevealedResult(batchId, batch.getDisplayName(), batch.badgeInitials(), colour,
                firstReveal, participant.getRevealedAt(), participant.getRevealMethod());
    }

    /**
     * Moves a released result to REVEALED, which is what publishes it to the projector and the results
     * wall.
     *
     * Separate from {@link #release} on purpose: the wall should update when the animation finishes, not
     * the instant the phone learned the answer, or every reveal would be spoiled several seconds before
     * the wheel stopped.
     */
    @Transactional
    public void publish(Long drawId, Long batchId) {
        // Same lock ordering as release(): the draw row first, then the participant. Mixing the two orders
        // between these methods would reintroduce the deadlock from the other direction.
        DrawEntity draw = drawRepository.findByIdForUpdate(drawId)
                .orElseThrow(() -> ApiException.notFound("DRAW_NOT_FOUND", "No such draw."));

        DrawParticipantEntity participant = participantRepository.findForUpdate(drawId, batchId)
                .orElseThrow(() -> ApiException.notFound("NOT_A_PARTICIPANT",
                        "This batch is not a participant in this draw."));

        if (participant.getRevealStatus() == RevealStatus.UNREVEALED) {
            throw ApiException.conflict("NOT_REVEALING", "This batch has not started revealing.");
        }
        if (participant.getRevealStatus() == RevealStatus.REVEALED) {
            return; // Already published. A replay must not re-announce it.
        }

        participant.publish();
        participantRepository.save(participant);
        auditService.recordTeam(drawId, AuditService.RESULT_PUBLISHED, batchId, payload());

        // The one event that may carry a colour, and only the colour of the batch that just finished.
        BatchEntity batch = batchRepository.findById(batchId)
                .orElseThrow(() -> ApiException.notFound("BATCH_NOT_FOUND", "No such batch."));
        ColourView colour = allocationRepository.findByDrawIdAndBatchId(drawId, batchId)
                .flatMap(allocation -> colourRepository.findById(allocation.getColourId()))
                .map(ColourView::of)
                .orElseThrow(() -> ApiException.notFound("COLOUR_NOT_FOUND", "Allocated colour is missing."));

        eventPublisher.publish(drawId, draw.getDrawCode(), DrawEventType.TEAM_REVEALED,
                new DrawLiveEvent.RevealedPayload(
                        batchId, batch.getDisplayName(), batch.badgeInitials(), colour,
                        participant.getRevealedAt(), participant.getRevealMethod()));
    }

    private static Map<String, Object> payload(Object... keyValues) {
        Map<String, Object> payload = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            payload.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return payload;
    }
}
