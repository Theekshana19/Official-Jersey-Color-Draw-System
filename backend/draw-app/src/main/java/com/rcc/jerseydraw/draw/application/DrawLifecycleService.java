package com.rcc.jerseydraw.draw.application;

import com.rcc.draw.draw.domain.AttendanceStatus;
import com.rcc.draw.draw.domain.DrawAction;
import com.rcc.draw.draw.domain.DrawStateMachine;
import com.rcc.draw.draw.domain.DrawStatus;
import com.rcc.draw.draw.domain.ParticipationStatus;
import com.rcc.jerseydraw.audit.AuditService;
import com.rcc.jerseydraw.batch.BatchEntity;
import com.rcc.jerseydraw.batch.BatchRepository;
import com.rcc.jerseydraw.draw.domain.DrawCategory;
import com.rcc.jerseydraw.draw.domain.RevealStatus;
import com.rcc.jerseydraw.draw.persistence.DrawEntity;
import com.rcc.jerseydraw.draw.persistence.DrawParticipantEntity;
import com.rcc.jerseydraw.draw.persistence.DrawParticipantRepository;
import com.rcc.jerseydraw.draw.persistence.DrawRepository;
import com.rcc.jerseydraw.live.DrawEventPublisher;
import com.rcc.jerseydraw.live.DrawEventType;
import com.rcc.jerseydraw.colour.JerseyColourRepository;
import com.rcc.jerseydraw.event.EventRepository;
import com.rcc.jerseydraw.live.DrawLiveEvent;
import com.rcc.jerseydraw.shared.ApiException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Moves a draw through its lifecycle, and guards the operations that must stop working once it is
 * locked.
 *
 * The legal transitions are decided by the frozen core's {@link DrawStateMachine} rather than by
 * conditionals here, so the shape of the ceremony is stated once and tested exhaustively — including
 * every illegal pair. Note what has no method on this class: reshuffle, regenerate, swap, reassign,
 * reset, unlock. They are absent rather than guarded, so no sequence of HTTP calls can reach them.
 */
@Service
public class DrawLifecycleService {

    private final DrawRepository drawRepository;
    private final DrawParticipantRepository participantRepository;
    private final BatchRepository batchRepository;
    private final DrawValidationService validationService;
    private final AuditService auditService;
    private final DrawEventPublisher eventPublisher;
    private final CategoryRoundService categoryRoundService;
    private final JerseyColourRepository colourRepository;
    private final EventRepository eventRepository;

    public DrawLifecycleService(DrawRepository drawRepository,
                               DrawParticipantRepository participantRepository,
                               BatchRepository batchRepository,
                               DrawValidationService validationService,
                               AuditService auditService,
                               DrawEventPublisher eventPublisher,
                               CategoryRoundService categoryRoundService,
                               JerseyColourRepository colourRepository,
                               EventRepository eventRepository) {
        this.drawRepository = drawRepository;
        this.participantRepository = participantRepository;
        this.batchRepository = batchRepository;
        this.validationService = validationService;
        this.auditService = auditService;
        this.eventPublisher = eventPublisher;
        this.categoryRoundService = categoryRoundService;
        this.colourRepository = colourRepository;
        this.eventRepository = eventRepository;
    }

    /** Publishes a lifecycle transition with the counts that go with it. */
    private void publishState(DrawEntity draw, DrawEventType type) {
        eventPublisher.publish(draw.getId(), draw.getDrawCode(), type,
                new DrawLiveEvent.StatePayload(draw.getStatus().name()));
    }

    @Transactional(readOnly = true)
    public DrawEntity requireDraw(String drawCode) {
        return drawRepository.findByDrawCode(drawCode)
                .orElseThrow(() -> ApiException.notFound("DRAW_NOT_FOUND", "No draw " + drawCode + "."));
    }

    @Transactional
    public DrawEntity createDraw(Long eventId, String drawCode, String actorId) {
        drawRepository.findByDrawCode(drawCode).ifPresent(existing -> {
            throw ApiException.conflict("DRAW_CODE_TAKEN", "Draw " + drawCode + " already exists.");
        });
        DrawEntity draw = drawRepository.save(new DrawEntity(eventId, drawCode));

        List<BatchEntity> batches = batchRepository.findByEventIdAndActiveTrueOrderByBatchYearAsc(eventId);
        participantRepository.saveAll(batches.stream()
                .map(batch -> new DrawParticipantEntity(draw.getId(), batch.getId(), AttendanceStatus.NOT_READY))
                .toList());

        auditService.recordAdmin(draw.getId(), AuditService.DRAW_CREATED, actorId, payload(
                "drawCode", drawCode, "participants", batches.size()));
        return draw;
    }

    public record NewCeremony(int series, String seniorDrawCode, String juniorDrawCode) {
    }

    /**
     * Starts a fresh Senior+Junior pair after the previous ceremony completed.
     *
     * Old rounds and commitments stay in the database. New DRAFT rounds get a new series number and
     * new participants snapshotted from currently active batches in each category — almost brand new.
     */
    @Transactional
    public NewCeremony startNewCeremony(Long eventId, String actorId) {
        if (categoryRoundService.currentRound(eventId, DrawCategory.SENIOR).isPresent()
                || categoryRoundService.currentRound(eventId, DrawCategory.JUNIOR).isPresent()) {
            throw ApiException.conflict("CEREMONY_STILL_OPEN",
                    "Finish or cancel the open Senior/Junior rounds before starting a new ceremony.");
        }

        Integer max = drawRepository.maxCeremonySeries(eventId);
        int series = (max == null ? 0 : max) + 1;
        String seniorCode = "RCC-2026-" + String.format("%03d", series) + "-S";
        String juniorCode = "RCC-2026-" + String.format("%03d", series) + "-J";

        createCategoryRound(eventId, seniorCode, DrawCategory.SENIOR, series, actorId);
        createCategoryRound(eventId, juniorCode, DrawCategory.JUNIOR, series, actorId);

        return new NewCeremony(series, seniorCode, juniorCode);
    }

    private DrawEntity createCategoryRound(Long eventId, String drawCode, DrawCategory category,
                                           int series, String actorId) {
        drawRepository.findByDrawCode(drawCode).ifPresent(existing -> {
            throw ApiException.conflict("DRAW_CODE_TAKEN", "Draw " + drawCode + " already exists.");
        });
        DrawEntity draw = new DrawEntity(eventId, drawCode);
        draw.assignCategory(category);
        draw.assignCeremonySeries(series);
        DrawEntity saved = drawRepository.save(draw);
        final Long drawId = saved.getId();

        List<BatchEntity> batches = categoryRoundService.activeBatchesFor(saved).stream()
                .filter(batch -> batch.getEligibilityStatus() == ParticipationStatus.ELIGIBLE)
                .toList();
        // Brand-new ceremony: everyone starts NOT_READY.
        participantRepository.saveAll(batches.stream()
                .map(batch -> new DrawParticipantEntity(drawId, batch.getId(), AttendanceStatus.NOT_READY))
                .toList());

        auditService.recordAdmin(drawId, AuditService.DRAW_CREATED, actorId, payload(
                "drawCode", drawCode,
                "category", category.name(),
                "ceremonySeries", series,
                "participants", batches.size()));
        return saved;
    }

    @Transactional
    public void markReadyForDraw(String drawCode, String actorId) {
        DrawEntity draw = lockRow(drawCode);
        DrawValidationService.ValidationReport report = validationService.validate(draw);
        DrawStatus next = DrawStateMachine.apply(draw.getStatus(), DrawAction.MARK_READY_FOR_DRAW,
                DrawStateMachine.TransitionContext.validated(report.canLock()));
        draw.changeStatus(next);
        auditService.recordAdmin(draw.getId(), AuditService.DRAW_MARKED_READY, actorId, payload());
        publishState(draw, DrawEventType.DRAW_STATE_CHANGED);
    }

    @Transactional
    public void returnToDraft(String drawCode, String actorId) {
        DrawEntity draw = lockRow(drawCode);
        DrawStatus next = DrawStateMachine.apply(draw.getStatus(), DrawAction.RETURN_TO_DRAFT,
                DrawStateMachine.TransitionContext.validated(false));
        draw.changeStatus(next);
        auditService.recordAdmin(draw.getId(), AuditService.DRAW_RETURNED_TO_DRAFT, actorId, payload());
        publishState(draw, DrawEventType.DRAW_STATE_CHANGED);
    }

    @Transactional
    public void openCeremony(String drawCode, String actorId) {
        DrawEntity draw = lockRow(drawCode);
        DrawStateMachine.apply(draw.getStatus(), DrawAction.OPEN_CEREMONY,
                DrawStateMachine.TransitionContext.progress(1, 0));
        draw.openCeremony(Instant.now());
        auditService.recordAdmin(draw.getId(), AuditService.CEREMONY_OPENED, actorId, payload());
        publishState(draw, DrawEventType.CEREMONY_OPENED);
    }

    @Transactional
    public void completeDraw(String drawCode, String actorId) {
        DrawEntity draw = lockRow(drawCode);
        List<DrawParticipantEntity> participants = participantRepository.findByDrawId(draw.getId());
        long allocated = participants.stream().filter(DrawParticipantEntity::isIncludedInAllocation).count();
        long revealed = participants.stream()
                .filter(participant -> participant.getRevealStatus() == RevealStatus.REVEALED)
                .count();

        DrawStateMachine.apply(draw.getStatus(), DrawAction.COMPLETE,
                DrawStateMachine.TransitionContext.progress((int) allocated, (int) revealed));
        draw.complete(Instant.now());
        auditService.recordAdmin(draw.getId(), AuditService.DRAW_COMPLETED, actorId, payload(
                "revealed", revealed, "allocated", allocated));
        eventPublisher.publish(draw.getId(), draw.getDrawCode(), DrawEventType.DRAW_COMPLETED,
                new DrawLiveEvent.CompletedPayload((int) revealed, draw.getCommitmentHash(),
                        draw.getCompletedAt()));

        announceWhatFollows(draw);
    }

    /**
     * After a round completes, says what the ceremony does next.
     *
     * Two events, and both are hints rather than instructions:
     *
     * <ul>
     *   <li>{@code NEXT_ROUND_AVAILABLE} — the following round may now be locked. It does <b>not</b> lock it.
     *       Starting the Junior draw stays a deliberate act by the committee, and the ordering rule is
     *       re-checked inside that lock's own transaction, so a client that never receives this event is only
     *       a refresh behind, never able to run out of order.</li>
     *   <li>{@code CEREMONY_COMPLETED} — every round is finished. Carries each round's commitment, which was
     *       already public, and no allocation.</li>
     * </ul>
     *
     * Published on the completed round's sequence, because that is the round whose transaction is committing;
     * an event-level subscriber sees it either way, and a subscriber watching only the next round would have
     * no sequence to place it in.
     */
    private void announceWhatFollows(DrawEntity completed) {
        if (completed.getCategory() == null) {
            return;
        }

        List<DrawEntity> rounds = drawRepository
                .findByEventIdAndCategoryIsNotNullOrderByRoundOrderAsc(completed.getEventId());

        Optional<DrawEntity> next = rounds.stream()
                .filter(round -> round.getCategory().mustFollow() == completed.getCategory())
                .filter(round -> round.getStatus() == DrawStatus.DRAFT
                        || round.getStatus() == DrawStatus.READY_FOR_DRAW)
                .findFirst();

        next.ifPresent(round -> eventPublisher.publish(completed.getId(), completed.getDrawCode(),
                DrawEventType.NEXT_ROUND_AVAILABLE,
                new DrawLiveEvent.NextRoundPayload(
                        round.getCategory(),
                        round.getDrawCode(),
                        round.getCategory().roundOrder(),
                        categoryRoundService.eligibleBatchesFor(round).size(),
                        colourRepository.findByEventIdAndActiveTrueOrderByDisplayOrderAscSlotNumberAsc(
                                round.getEventId()).size())));

        boolean everyRoundDone = !rounds.isEmpty() && rounds.stream()
                .allMatch(round -> round.getStatus() == DrawStatus.COMPLETED);
        if (everyRoundDone) {
            List<DrawLiveEvent.CeremonyCompletedPayload.RoundSummary> summaries = rounds.stream()
                    .map(round -> new DrawLiveEvent.CeremonyCompletedPayload.RoundSummary(
                            round.getCategory(),
                            round.getDrawCode(),
                            round.getCategory().roundOrder(),
                            (int) participantRepository.countByDrawIdAndRevealStatus(
                                    round.getId(), RevealStatus.REVEALED),
                            round.getCommitmentHash()))
                    .toList();

            eventPublisher.publish(completed.getId(), completed.getDrawCode(),
                    DrawEventType.CEREMONY_COMPLETED,
                    new DrawLiveEvent.CeremonyCompletedPayload(
                            eventRepository.findById(completed.getEventId())
                                    .map(event -> event.getEventCode()).orElse(null),
                            summaries,
                            completed.getCompletedAt()));
        }
    }

    /**
     * The only way out of a locked draw other than completion.
     *
     * Nothing is deleted: the allocations stay, the commitment stays, and the reason and timestamp are
     * recorded permanently. A replacement is a new draw with the next code, so the abandoned attempt
     * remains part of the record rather than being overwritten by it.
     */
    @Transactional
    public void cancelDraw(String drawCode, String reason, String actorId) {
        DrawEntity draw = lockRow(drawCode);
        DrawStatus before = draw.getStatus();
        DrawStateMachine.apply(before, DrawAction.CANCEL,
                DrawStateMachine.TransitionContext.cancellation(reason));
        draw.cancel(reason, Instant.now());
        auditService.recordAdmin(draw.getId(), AuditService.DRAW_CANCELLED, actorId, payload(
                "reason", reason, "statusBefore", before.name()));
        eventPublisher.publish(draw.getId(), draw.getDrawCode(), DrawEventType.DRAW_CANCELLED,
                new DrawLiveEvent.CancelledPayload(reason, draw.getCancelledAt()));
    }

    /**
     * Attendance stays editable for the whole ceremony, including after the lock. A leader arriving late
     * is marked ready and reveals normally — nothing about any allocation changes, because attendance was
     * never an input to one.
     */
    @Transactional
    public void setAttendance(String drawCode, Long batchId, AttendanceStatus status, String actorId) {
        DrawEntity draw = requireDraw(drawCode);
        DrawParticipantEntity participant = participantRepository.findByDrawIdAndBatchId(draw.getId(), batchId)
                .orElseThrow(() -> ApiException.notFound("NOT_A_PARTICIPANT",
                        "This batch is not a participant in this draw."));
        AttendanceStatus before = participant.getAttendanceStatus();
        participant.changeAttendance(status);
        participantRepository.save(participant);
        auditService.recordAdmin(draw.getId(), AuditService.ATTENDANCE_CHANGED, actorId, payload(
                "batchId", batchId, "from", before.name(), "to", status.name()));

        BatchEntity batch = batchRepository.findById(batchId).orElseThrow();
        eventPublisher.publish(draw.getId(), draw.getDrawCode(), DrawEventType.TEAM_ATTENDANCE_CHANGED,
                new DrawLiveEvent.AttendancePayload(batchId, batch.getDisplayName(),
                        batch.badgeInitials(), status.name()));
    }

    /**
     * Eligibility is frozen at the lock. After that the allocation exists and was made against this exact
     * list, so changing who was in it would make the published commitment a lie.
     */
    @Transactional
    public void setEligibility(String drawCode, Long batchId, ParticipationStatus status, String actorId) {
        DrawEntity draw = lockRow(drawCode);
        if (draw.getStatus().hasAllocations() || draw.getStatus() == DrawStatus.CANCELLED) {
            throw ApiException.conflict("DRAW_IN_PROGRESS",
                    "Eligibility cannot change once the draw is " + draw.getStatus() + ".");
        }
        BatchEntity batch = batchRepository.findById(batchId)
                .orElseThrow(() -> ApiException.notFound("BATCH_NOT_FOUND", "No such batch."));
        ParticipationStatus before = batch.getEligibilityStatus();
        batch.changeEligibility(status);
        batchRepository.save(batch);

        // A changed participant list invalidates the validation that got us to READY_FOR_DRAW.
        if (draw.getStatus() == DrawStatus.READY_FOR_DRAW) {
            draw.changeStatus(DrawStatus.DRAFT);
        }
        auditService.recordAdmin(draw.getId(), AuditService.ELIGIBILITY_CHANGED, actorId, payload(
                "batchId", batchId, "from", before.name(), "to", status.name()));
    }

    /** Guards every setup mutation: batches and colours are frozen from the lock onwards. */
    @Transactional(readOnly = true)
    public void assertSetupEditable(String drawCode) {
        DrawEntity draw = requireDraw(drawCode);
        if (draw.getStatus().hasAllocations() || draw.getStatus() == DrawStatus.CANCELLED) {
            throw ApiException.conflict("DRAW_IN_PROGRESS",
                    "Setup is frozen because draw " + drawCode + " is " + draw.getStatus() + ".");
        }
    }

    private DrawEntity lockRow(String drawCode) {
        return drawRepository.findByDrawCodeForUpdate(drawCode)
                .orElseThrow(() -> ApiException.notFound("DRAW_NOT_FOUND", "No draw " + drawCode + "."));
    }

    private static Map<String, Object> payload(Object... keyValues) {
        Map<String, Object> payload = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            payload.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return payload;
    }
}
