package com.rcc.jerseydraw.draw.application;

import com.rcc.draw.draw.domain.AttendanceStatus;
import com.rcc.draw.draw.domain.DrawStatus;
import com.rcc.draw.draw.domain.ParticipationStatus;
import com.rcc.jerseydraw.batch.BatchEntity;
import com.rcc.jerseydraw.batch.BatchRepository;
import com.rcc.jerseydraw.colour.JerseyColourRepository;
import com.rcc.jerseydraw.draw.domain.DrawCategory;
import com.rcc.jerseydraw.draw.domain.RevealStatus;
import com.rcc.jerseydraw.draw.persistence.DrawAllocationRepository;
import com.rcc.jerseydraw.draw.persistence.DrawEntity;
import com.rcc.jerseydraw.draw.persistence.DrawParticipantEntity;
import com.rcc.jerseydraw.draw.persistence.DrawParticipantRepository;
import com.rcc.jerseydraw.draw.persistence.DrawRepository;
import com.rcc.jerseydraw.event.EventEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * One read for the whole ceremony: both rounds, their counts, and what the committee may do next.
 *
 * <h2>Why the derived flags are computed here</h2>
 *
 * {@code canLockSenior}, {@code canLockJunior} and {@code eventStatus} are answers to questions about
 * ceremony order, and ceremony order is a backend rule. If the admin screen worked them out from two
 * statuses, there would be two implementations of the ordering rule — the real one in
 * {@link CategoryRoundService} and a second one in TypeScript — and the moment they disagreed the button
 * would be enabled for something the server refuses. The flags exist so the UI can render, never so it can
 * decide: every one of them is re-checked inside the transaction that performs the operation.
 *
 * <h2>Event status is derived, not stored</h2>
 *
 * There is no event state column. A stored one would be a second source of truth that could contradict the
 * rounds it summarises, and the interesting states are all simple functions of the two round statuses.
 *
 * <h2>Redaction</h2>
 *
 * Nothing here can carry an allocation. This class reads batches, colours, participants and the two draw
 * rows; it never touches {@code draw_allocations} and holds no colour field for a batch. The commitment
 * hash is published because it is meant to be — it is the promise that the sealed results have not moved —
 * while the nonce that would make it invertible is not read at all.
 */
@Service
public class EventOverviewService {

    /**
     * Where the ceremony has got to.
     *
     * Deliberately more specific than the round statuses it is derived from, because the admin screen's
     * next action differs between "Senior is locked but not yet open" and "Senior is live".
     */
    public enum EventStatus {
        SETUP,
        SENIOR_LOCKED,
        SENIOR_LIVE,
        SENIOR_COMPLETED,
        JUNIOR_LOCKED,
        JUNIOR_LIVE,
        COMPLETED
    }

    public record CategoryCounts(
            int eligible,
            int ready,
            int notReady,
            int absent,
            int allocated,
            int revealed,
            int pending) {
    }

    /**
     * One round, as the committee sees it before anything is revealed.
     *
     * No per-batch entries and no colours. This is the ceremony's shape, not its contents.
     *
     * @param waitingFor       the round that must complete first, or null when nothing is blocking this one
     * @param membershipFrozen whether batches can still move in or out of this category
     */
    public record RoundView(
            DrawCategory category,
            String drawCode,
            int roundOrder,
            DrawStatus status,
            CategoryCounts counts,
            int activeColours,
            String commitmentHash,
            String commitmentDisplay,
            String algorithmVersion,
            Instant lockedAt,
            Instant startedAt,
            Instant completedAt,
            boolean canLock,
            boolean canOpen,
            boolean canComplete,
            boolean membershipFrozen,
            DrawCategory waitingFor) {
    }

    public record EventOverview(
            String eventCode,
            String eventName,
            EventStatus eventStatus,
            int activeColours,
            int uncategorisedEligibleBatches,
            List<RoundView> rounds,
            boolean canLockSenior,
            boolean canOpenSenior,
            boolean canLockJunior,
            boolean canOpenJunior,
            /**
             * True when both current category rounds are terminal ({@code COMPLETED} or
             * {@code CANCELLED}) and no open DRAFT/LOCKED/LIVE round remains — Start New is allowed.
             */
            boolean canStartNew) {
    }

    private final DrawRepository drawRepository;
    private final BatchRepository batchRepository;
    private final JerseyColourRepository colourRepository;
    private final DrawParticipantRepository participantRepository;
    private final DrawAllocationRepository allocationRepository;
    private final CategoryRoundService categoryRoundService;
    private final DrawValidationService validationService;

    public EventOverviewService(DrawRepository drawRepository,
                                BatchRepository batchRepository,
                                JerseyColourRepository colourRepository,
                                DrawParticipantRepository participantRepository,
                                DrawAllocationRepository allocationRepository,
                                CategoryRoundService categoryRoundService,
                                DrawValidationService validationService) {
        this.drawRepository = drawRepository;
        this.batchRepository = batchRepository;
        this.colourRepository = colourRepository;
        this.participantRepository = participantRepository;
        this.allocationRepository = allocationRepository;
        this.categoryRoundService = categoryRoundService;
        this.validationService = validationService;
    }

    @Transactional(readOnly = true)
    public EventOverview overview(EventEntity event) {
        int activeColours = colourRepository
                .findByEventIdAndActiveTrueOrderByDisplayOrderAscSlotNumberAsc(event.getId()).size();

        Map<DrawCategory, DrawEntity> roundsByCategory = new EnumMap<>(DrawCategory.class);
        Integer series = drawRepository.maxCeremonySeries(event.getId());
        List<DrawEntity> currentRounds = series == null || series == 0
                ? drawRepository.findByEventIdAndCategoryIsNotNullOrderByRoundOrderAsc(event.getId())
                : drawRepository.findByEventIdAndCeremonySeriesAndCategoryIsNotNullOrderByRoundOrderAsc(
                        event.getId(), series);
        // Prefer open rounds when a new series was started; otherwise show the latest series (completed).
        for (DrawCategory category : DrawCategory.values()) {
            categoryRoundService.currentRound(event.getId(), category)
                    .or(() -> currentRounds.stream()
                            .filter(round -> round.getCategory() == category)
                            .findFirst())
                    .ifPresent(round -> roundsByCategory.put(category, round));
        }

        List<RoundView> rounds = new ArrayList<>();
        for (DrawCategory category : DrawCategory.values()) {
            DrawEntity round = roundsByCategory.get(category);
            if (round != null) {
                rounds.add(view(round, activeColours));
            }
        }

        long uncategorised = batchRepository
                .findByEventIdAndActiveTrueAndEligibilityStatusOrderByBatchYearAsc(
                        event.getId(), ParticipationStatus.ELIGIBLE)
                .stream()
                .filter(batch -> batch.getDrawCategory() == null)
                .count();

        RoundView senior = rounds.stream()
                .filter(round -> round.category() == DrawCategory.SENIOR).findFirst().orElse(null);
        RoundView junior = rounds.stream()
                .filter(round -> round.category() == DrawCategory.JUNIOR).findFirst().orElse(null);

        return new EventOverview(
                event.getEventCode(),
                event.getName(),
                statusOf(senior, junior),
                activeColours,
                (int) uncategorised,
                rounds,
                senior != null && senior.canLock(),
                senior != null && senior.canOpen(),
                junior != null && junior.canLock(),
                junior != null && junior.canOpen(),
                senior != null && junior != null
                        && isTerminal(senior.status())
                        && isTerminal(junior.status())
                        && categoryRoundService.currentRound(event.getId(), DrawCategory.SENIOR).isEmpty()
                        && categoryRoundService.currentRound(event.getId(), DrawCategory.JUNIOR).isEmpty());
    }

    private static boolean isTerminal(DrawStatus status) {
        return status == DrawStatus.COMPLETED || status == DrawStatus.CANCELLED;
    }

    private RoundView view(DrawEntity round, int activeColours) {
        List<BatchEntity> eligible = categoryRoundService.eligibleBatchesFor(round);
        List<DrawParticipantEntity> participants = participantRepository.findByDrawId(round.getId());
        int allocated = (int) allocationRepository.countByDrawId(round.getId());
        int revealed = (int) participantRepository.countByDrawIdAndRevealStatus(round.getId(), RevealStatus.REVEALED);

        DrawValidationService.ValidationReport report = validationService.validate(round);
        boolean orderSatisfied = categoryRoundService.lockOrderSatisfied(round);

        return new RoundView(
                round.getCategory(),
                round.getDrawCode(),
                round.getRoundOrder() == null ? round.getCategory().roundOrder() : round.getRoundOrder(),
                round.getStatus(),
                new CategoryCounts(
                        eligible.size(),
                        attendance(participants, AttendanceStatus.READY),
                        attendance(participants, AttendanceStatus.NOT_READY),
                        attendance(participants, AttendanceStatus.ABSENT),
                        allocated,
                        revealed,
                        Math.max(0, allocated - revealed)),
                activeColours,
                round.getCommitmentHash(),
                display(round.getCommitmentHash()),
                round.getAlgorithmVersion(),
                round.getLockedAt(),
                round.getStartedAt(),
                round.getCompletedAt(),
                report.canLock() && orderSatisfied,
                round.getStatus() == DrawStatus.LOCKED,
                round.getStatus() == DrawStatus.LIVE && allocated > 0 && revealed >= allocated,
                round.getStatus().hasAllocations(),
                orderSatisfied ? null : round.getCategory().mustFollow());
    }

    /**
     * Reads the ceremony's position off the two rounds.
     *
     * Written as a sequence of "has this happened yet" checks from the end backwards, so a state that has
     * not been reached cannot be reported by accident.
     */
    private EventStatus statusOf(RoundView senior, RoundView junior) {
        DrawStatus seniorStatus = senior == null ? null : senior.status();
        DrawStatus juniorStatus = junior == null ? null : junior.status();

        if (seniorStatus == DrawStatus.COMPLETED && juniorStatus == DrawStatus.COMPLETED) {
            return EventStatus.COMPLETED;
        }
        if (juniorStatus == DrawStatus.LIVE) {
            return EventStatus.JUNIOR_LIVE;
        }
        if (juniorStatus == DrawStatus.LOCKED) {
            return EventStatus.JUNIOR_LOCKED;
        }
        if (seniorStatus == DrawStatus.COMPLETED) {
            return EventStatus.SENIOR_COMPLETED;
        }
        if (seniorStatus == DrawStatus.LIVE) {
            return EventStatus.SENIOR_LIVE;
        }
        if (seniorStatus == DrawStatus.LOCKED) {
            return EventStatus.SENIOR_LOCKED;
        }
        return EventStatus.SETUP;
    }

    private static int attendance(List<DrawParticipantEntity> participants, AttendanceStatus status) {
        return (int) participants.stream()
                .filter(participant -> participant.getAttendanceStatus() == status)
                .count();
    }

    private static String display(String hash) {
        if (hash == null || hash.length() < 12) {
            return null;
        }
        return (hash.substring(0, 8) + "…" + hash.substring(hash.length() - 4)).toUpperCase();
    }

    /** The current ceremony round for this category (open if any, else latest series). */
    @Transactional(readOnly = true)
    public Optional<DrawEntity> roundFor(Long eventId, DrawCategory category) {
        Optional<DrawEntity> open = categoryRoundService.currentRound(eventId, category);
        if (open.isPresent()) {
            return open;
        }
        Integer series = drawRepository.maxCeremonySeries(eventId);
        if (series == null || series == 0) {
            return Optional.empty();
        }
        return drawRepository.findByEventIdAndCeremonySeriesAndCategory(eventId, series, category);
    }
}
