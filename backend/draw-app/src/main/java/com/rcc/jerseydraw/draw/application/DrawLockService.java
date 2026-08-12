package com.rcc.jerseydraw.draw.application;

import com.rcc.draw.draw.domain.AttendanceStatus;
import com.rcc.draw.draw.domain.DrawAction;
import com.rcc.draw.draw.domain.DrawStateMachine;
import com.rcc.draw.draw.domain.DrawStatus;
import com.rcc.draw.draw.domain.ParticipationStatus;
import com.rcc.draw.draw.domain.allocation.Allocation;
import com.rcc.draw.draw.domain.allocation.AllocationResult;
import com.rcc.draw.draw.domain.allocation.DrawAllocationEngine;
import com.rcc.draw.verification.Commitment;
import com.rcc.draw.verification.CommitmentDocument;
import com.rcc.draw.verification.CommitmentService;
import com.rcc.jerseydraw.audit.AuditService;
import com.rcc.jerseydraw.batch.BatchEntity;
import com.rcc.jerseydraw.batch.BatchRepository;
import com.rcc.jerseydraw.colour.JerseyColourEntity;
import com.rcc.jerseydraw.colour.JerseyColourRepository;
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
import com.rcc.jerseydraw.verification.DrawCommitmentFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The official randomisation moment.
 *
 * Everything here happens in one transaction that either produces a complete draw or leaves no trace.
 * There is deliberately no partial-success path: a state where twelve of twenty batches have colours
 * would be unrecoverable, because the fair thing to do next would be to re-run the allocation, and
 * re-running it is exactly what must never happen.
 *
 * <h2>Concurrency</h2>
 *
 * The draw row is read under a pessimistic write lock before anything else. Two simultaneous lock
 * requests therefore serialise: the first allocates and commits; the second waits, re-reads a draw
 * that is already LOCKED, and returns that existing result rather than shuffling again. The unique
 * indexes on {@code draw_allocations} remain as a backstop if that reasoning is ever wrong.
 *
 * <h2>What is not an input</h2>
 *
 * Attendance. It is not read, not passed to the engine, and not consulted in any branch below. Every
 * batch whose eligibility is ELIGIBLE receives a colour whether its leader is at the venue, stuck in
 * traffic, or never coming — and the strongest way to guarantee that is for this method to have no
 * access to the answer.
 */
@Service
public class DrawLockService {

    private static final Logger log = LoggerFactory.getLogger(DrawLockService.class);

    public record LockOutcome(
            String drawCode,
            DrawStatus status,
            Instant lockedAt,
            String algorithmVersion,
            int allocatedCount,
            int unusedColourCount,
            String commitmentHash,
            String commitmentDisplay,
            boolean alreadyLocked) {
    }

    private final DrawRepository drawRepository;
    private final DrawParticipantRepository participantRepository;
    private final DrawAllocationRepository allocationRepository;
    private final BatchRepository batchRepository;
    private final JerseyColourRepository colourRepository;
    private final DrawAllocationEngine allocationEngine;
    private final CommitmentService commitmentService;
    private final DrawCommitmentFactory commitmentFactory;
    private final DrawValidationService validationService;
    private final AuditService auditService;
    private final DrawEventPublisher eventPublisher;
    private final CategoryRoundService categoryRoundService;

    public DrawLockService(DrawRepository drawRepository,
                           DrawParticipantRepository participantRepository,
                           DrawAllocationRepository allocationRepository,
                           BatchRepository batchRepository,
                           JerseyColourRepository colourRepository,
                           DrawAllocationEngine allocationEngine,
                           CommitmentService commitmentService,
                           DrawCommitmentFactory commitmentFactory,
                           DrawValidationService validationService,
                           AuditService auditService,
                           DrawEventPublisher eventPublisher,
                           CategoryRoundService categoryRoundService) {
        this.drawRepository = drawRepository;
        this.participantRepository = participantRepository;
        this.allocationRepository = allocationRepository;
        this.batchRepository = batchRepository;
        this.colourRepository = colourRepository;
        this.allocationEngine = allocationEngine;
        this.commitmentService = commitmentService;
        this.commitmentFactory = commitmentFactory;
        this.validationService = validationService;
        this.auditService = auditService;
        this.eventPublisher = eventPublisher;
        this.categoryRoundService = categoryRoundService;
    }

    @Transactional(propagation = Propagation.REQUIRED, isolation = Isolation.READ_COMMITTED)
    public LockOutcome lockOfficialDraw(String drawCode, String actorId) {
        // 1. Take the row lock first. Nothing below is safe without it.
        DrawEntity draw = drawRepository.findByDrawCodeForUpdate(drawCode)
                .orElseThrow(() -> ApiException.notFound("DRAW_NOT_FOUND", "No draw " + drawCode + "."));

        // 2. A retried lock returns the original result instead of drawing a second time.
        if (draw.getStatus().hasAllocations()) {
            return existingOutcome(draw, true);
        }
        if (draw.getStatus() == DrawStatus.CANCELLED) {
            throw ApiException.conflict("DRAW_CANCELLED",
                    "Draw " + drawCode + " was cancelled and cannot be locked. Create a new draw.");
        }

        // 2a. Ceremony order. Junior cannot be locked until Senior has completed, and this refusal is
        //     here — inside the transaction that would otherwise allocate — rather than in the browser.
        categoryRoundService.assertLockOrder(draw);

        // 3. Load the official inputs.
        //
        //    For a category round these are that category's batches only, so a Senior lock cannot touch a
        //    Junior batch. The colour list is deliberately *not* filtered: each round is offered every
        //    active colour, which is what makes the pool reset between rounds and lets a Senior and a
        //    Junior hold the same colour. Uniqueness within a round is the database's job, via
        //    UNIQUE(draw_id, colour_id).
        List<BatchEntity> activeBatches = categoryRoundService.activeBatchesFor(draw);
        List<BatchEntity> eligibleBatches = activeBatches.stream()
                .filter(batch -> batch.getEligibilityStatus() == ParticipationStatus.ELIGIBLE)
                .toList();
        List<JerseyColourEntity> activeColours =
                colourRepository.findByEventIdAndActiveTrueOrderByDisplayOrderAscSlotNumberAsc(draw.getEventId());

        // 4. Capacity, checked before the state machine so a failure names the actual problem rather
        //    than reporting a generic invalid transition. Surplus colours are legal; a shortfall is not.
        if (eligibleBatches.isEmpty()) {
            throw ApiException.conflict("NO_ELIGIBLE_BATCHES", "This draw has no eligible batches.");
        }
        if (eligibleBatches.size() > activeColours.size()) {
            throw ApiException.conflict("NOT_ENOUGH_COLOURS", eligibleBatches.size()
                    + " eligible batches but only " + activeColours.size() + " active colours.");
        }

        // 5. Re-check the full rule set inside the transaction, not merely when the admin screen last
        //    rendered. The gap between those two moments is exactly where a batch gets withdrawn.
        DrawValidationService.ValidationReport report = validationService.validate(draw);
        if (!report.canLock()) {
            String failing = report.rules().stream()
                    .filter(rule -> !rule.passed())
                    .map(DrawValidationService.Rule::id)
                    .collect(Collectors.joining(", "));
            throw ApiException.conflict("VALIDATION_FAILED",
                    "The draw cannot be locked; failing rules: " + failing + ".");
        }

        advanceToReadyThenLock(draw, report);

        // 6. Freeze the participant snapshot: this exact list, under these exact names.
        Map<Long, DrawParticipantEntity> participants = syncAndFreezeParticipants(draw, activeBatches, eligibleBatches);

        List<Long> eligibleBatchIds = eligibleBatches.stream().map(BatchEntity::getId).sorted().toList();
        List<Long> offeredColourIds = activeColours.stream().map(JerseyColourEntity::getId).sorted().toList();

        // 7-9. The one and only shuffle. Attendance is not among the arguments.
        AllocationResult result = allocationEngine.allocate(eligibleBatchIds, offeredColourIds);

        // 10. Verify the bijection before anything is written.
        verifyBijection(result, eligibleBatchIds, offeredColourIds);

        Instant lockedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);

        // 11-13. Commit to the result: canonical document, secret nonce, SHA-256.
        String nonce = commitmentService.newNonce();
        CommitmentDocument document = commitmentFactory.buildForLock(
                draw.getDrawCode(), draw.getEventId(), lockedAt, result.algorithmVersion(),
                eligibleBatchIds, offeredColourIds, result.allocations(), nonce);
        Commitment commitment = commitmentService.commit(document);

        // 14-16. Persist allocations and the lock in the same transaction as everything above.
        List<DrawAllocationEntity> rows = result.allocations().stream()
                .map(allocation -> new DrawAllocationEntity(
                        draw.getId(), allocation.batchId(), allocation.colourId()))
                .toList();
        allocationRepository.saveAll(rows);

        draw.applyLock(result.algorithmVersion(), commitment.hashHex(), nonce, lockedAt);
        drawRepository.save(draw);
        participantRepository.saveAll(participants.values());

        // A last check against what the database now actually holds, rather than what we intended it
        // to hold. If a constraint or a trigger has changed under us, this transaction rolls back.
        long persisted = allocationRepository.countByDrawId(draw.getId());
        if (persisted != eligibleBatchIds.size()) {
            throw new IllegalStateException("Persisted " + persisted + " allocations for "
                    + eligibleBatchIds.size() + " eligible batches; rolling back.");
        }

        // 17. Audit. Counts and the commitment only — never what was allocated to whom.
        int unused = offeredColourIds.size() - eligibleBatchIds.size();
        auditService.recordAdmin(draw.getId(), AuditService.DRAW_LOCKED, actorId, orderedPayload(
                "drawCode", draw.getDrawCode(),
                "eligibleBatches", eligibleBatchIds.size(),
                "offeredColours", offeredColourIds.size(),
                "unusedColours", unused,
                "algorithmVersion", result.algorithmVersion()));
        auditService.recordAdmin(draw.getId(), AuditService.ALLOCATIONS_GENERATED, actorId, orderedPayload(
                "allocationCount", rows.size()));
        auditService.recordAdmin(draw.getId(), AuditService.COMMITMENT_PUBLISHED, actorId, orderedPayload(
                "commitmentHash", commitment.hashHex(),
                "formatVersion", commitment.formatVersion()));

        // Broadcast after the transaction commits, so no client can learn of a lock that rolled back.
        eventPublisher.publish(draw.getId(), draw.getDrawCode(), DrawEventType.DRAW_LOCKED,
                new DrawLiveEvent.LockedPayload(rows.size(), unused, result.algorithmVersion(),
                        commitment.hashHex(), commitment.displayForm(), lockedAt));

        log.info("Draw {} locked: {} allocations, {} colours unused, commitment {}",
                draw.getDrawCode(), rows.size(), unused, commitment.displayForm());

        return new LockOutcome(draw.getDrawCode(), DrawStatus.LOCKED, lockedAt,
                result.algorithmVersion(), rows.size(), unused,
                commitment.hashHex(), commitment.displayForm(), false);
    }

    /**
     * Walks the frozen state machine from wherever the draw is to LOCKED.
     *
     * The Phase 0 state machine only permits LOCK from READY_FOR_DRAW, while the Phase 2 admin screen
     * offers a single "Lock & start" button from a draw that is still DRAFT. Both are frozen, and both
     * are right: READY_FOR_DRAW means exactly "validation passes", which has just been established, so a
     * draw sitting in DRAFT with passing validation is one legal transition away from being lockable.
     *
     * So rather than relaxing the state machine or adding a step to the UI, the lock performs both
     * transitions inside the one transaction — each still checked by the frozen core, so no illegal
     * sequence becomes reachable. Recorded as a resolved contract mismatch in the Phase 3 report.
     */
    private void advanceToReadyThenLock(DrawEntity draw, DrawValidationService.ValidationReport report) {
        if (draw.getStatus() == DrawStatus.DRAFT) {
            DrawStatus ready = DrawStateMachine.apply(draw.getStatus(), DrawAction.MARK_READY_FOR_DRAW,
                    DrawStateMachine.TransitionContext.validated(report.canLock()));
            draw.changeStatus(ready);
        }
        DrawStateMachine.apply(draw.getStatus(), DrawAction.LOCK,
                DrawStateMachine.TransitionContext.validated(report.canLock()));
    }

    /**
     * Ensures every active batch has a participant row, then records the frozen decision for each.
     *
     * Batches that are not eligible keep their participant row — they were part of the event — but are
     * marked as not included in the allocation, so the record shows they were considered and excluded
     * rather than simply missing.
     */
    private Map<Long, DrawParticipantEntity> syncAndFreezeParticipants(
            DrawEntity draw, List<BatchEntity> activeBatches, List<BatchEntity> eligibleBatches) {

        Map<Long, DrawParticipantEntity> existing = participantRepository.findByDrawId(draw.getId()).stream()
                .collect(Collectors.toMap(DrawParticipantEntity::getBatchId, participant -> participant,
                        (a, b) -> a, LinkedHashMap::new));
        Set<Long> eligibleIds = eligibleBatches.stream().map(BatchEntity::getId).collect(Collectors.toSet());

        for (BatchEntity batch : activeBatches) {
            DrawParticipantEntity participant = existing.get(batch.getId());
            if (participant == null) {
                participant = new DrawParticipantEntity(draw.getId(), batch.getId(), AttendanceStatus.NOT_READY);
                existing.put(batch.getId(), participant);
            }
            participant.freezeSnapshot(batch.getDisplayName(), batch.getEligibilityStatus(),
                    eligibleIds.contains(batch.getId()));
        }
        return existing;
    }

    /**
     * Independent re-check of the engine's own self-check.
     *
     * The engine verifies its bijection and the database enforces it with two unique indexes. This is
     * the third check, and it is here because the cost of being wrong is a tournament with two batches
     * in the same jersey, while the cost of the check is a few microseconds once per event.
     */
    private void verifyBijection(AllocationResult result, List<Long> eligibleBatchIds, List<Long> offeredColourIds) {
        if (result.allocations().size() != eligibleBatchIds.size()) {
            throw new IllegalStateException("Engine returned " + result.allocations().size()
                    + " allocations for " + eligibleBatchIds.size() + " batches.");
        }
        Set<Long> batches = result.allocations().stream().map(Allocation::batchId).collect(Collectors.toSet());
        Set<Long> colours = result.allocations().stream().map(Allocation::colourId).collect(Collectors.toSet());

        if (batches.size() != result.allocations().size()) {
            throw new IllegalStateException("A batch received more than one colour.");
        }
        if (colours.size() != result.allocations().size()) {
            throw new IllegalStateException("A colour was allocated to more than one batch.");
        }
        if (!batches.equals(Set.copyOf(eligibleBatchIds))) {
            throw new IllegalStateException("Allocated batches do not match the eligible batch list.");
        }
        if (!Set.copyOf(offeredColourIds).containsAll(colours)) {
            throw new IllegalStateException("An allocated colour was never offered to this draw.");
        }
    }

    private LockOutcome existingOutcome(DrawEntity draw, boolean alreadyLocked) {
        int allocated = (int) allocationRepository.countByDrawId(draw.getId());
        int offered = colourRepository
                .findByEventIdAndActiveTrueOrderByDisplayOrderAscSlotNumberAsc(draw.getEventId()).size();
        return new LockOutcome(draw.getDrawCode(), draw.getStatus(), draw.getLockedAt(),
                draw.getAlgorithmVersion(), allocated, Math.max(0, offered - allocated),
                draw.getCommitmentHash(), displayOf(draw.getCommitmentHash()), alreadyLocked);
    }

    private static String displayOf(String hashHex) {
        if (hashHex == null) {
            return null;
        }
        String upper = hashHex.toUpperCase();
        return upper.substring(0, 8) + "…" + upper.substring(upper.length() - 4);
    }

    private static Map<String, Object> orderedPayload(Object... keyValues) {
        Map<String, Object> payload = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            payload.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return payload;
    }
}
