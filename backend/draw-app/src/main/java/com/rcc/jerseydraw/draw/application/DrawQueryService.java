package com.rcc.jerseydraw.draw.application;

import com.rcc.draw.draw.domain.AttendanceStatus;
import com.rcc.draw.draw.domain.DrawStatus;
import com.rcc.draw.draw.domain.ParticipationStatus;
import com.rcc.draw.verification.CommitmentDocument;
import com.rcc.draw.verification.VerificationService;
import com.rcc.jerseydraw.batch.BatchEntity;
import com.rcc.jerseydraw.batch.BatchRepository;
import com.rcc.jerseydraw.colour.ColourView;
import com.rcc.jerseydraw.colour.JerseyColourEntity;
import com.rcc.jerseydraw.colour.JerseyColourRepository;
import com.rcc.jerseydraw.draw.domain.DrawCategory;
import com.rcc.jerseydraw.draw.domain.PublicLivePhase;
import com.rcc.jerseydraw.draw.domain.RevealMethod;
import com.rcc.jerseydraw.draw.domain.RevealStatus;
import com.rcc.jerseydraw.draw.persistence.DrawAllocationEntity;
import com.rcc.jerseydraw.draw.persistence.DrawAllocationRepository;
import com.rcc.jerseydraw.draw.persistence.DrawEntity;
import com.rcc.jerseydraw.draw.persistence.DrawParticipantEntity;
import com.rcc.jerseydraw.draw.persistence.DrawParticipantRepository;
import com.rcc.jerseydraw.draw.persistence.DrawRepository;
import com.rcc.jerseydraw.event.EventEntity;
import com.rcc.jerseydraw.event.EventRepository;
import com.rcc.jerseydraw.live.TeamPresenceRegistry;
import com.rcc.jerseydraw.security.TeamSessionEntity;
import com.rcc.jerseydraw.security.TeamSessionRepository;
import com.rcc.jerseydraw.shared.ApiException;
import com.rcc.jerseydraw.verification.DrawCommitmentFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Every read path, and the single place that decides what each surface is allowed to see.
 *
 * <h2>Redaction</h2>
 *
 * This class is the reason the frontend cannot leak a hidden result: it has no method that returns an
 * unrevealed colour to anybody, including an administrator. The allocation table is loaded here and
 * filtered here, so there is no DTO in the codebase capable of carrying a sealed allocation out to a
 * controller.
 *
 * Concretely:
 *
 * - {@link #adminOverview} returns counts and the commitment. Per-participant entries carry a reveal
 *   status and never a colour.
 * - {@link #publicLive} returns colours only for participants at {@code REVEALED}. Sealed entries carry
 *   a display name and nothing else, because the projector is a public surface on a shared network.
 * - {@link #teamState} returns a colour only for the one batch the resolved token names, and only once
 *   that batch has started revealing.
 * - The nonce is returned only once the draw is {@code COMPLETED}, by {@link #verificationPackage}.
 */
@Service
public class DrawQueryService {

    // --- response shapes ---

    public record Counts(
            int eligibleBatches,
            int activeColours,
            int ready,
            int notReady,
            int absent,
            int allocated,
            int revealed,
            int pending,
            int linkIssued,
            int connected,
            int waiting,
            int spinning,
            int offline) {
    }

    public record AdminParticipant(
            Long batchId,
            int batchYear,
            String displayName,
            String badgeInitials,
            ParticipationStatus participationStatus,
            AttendanceStatus attendanceStatus,
            RevealStatus revealState,
            RevealMethod revealMethod,
            Instant revealedAt,
            boolean includedInAllocation,
            boolean linkIssued,
            boolean connected,
            PublicLivePhase livePhase,
            DrawCategory category) {
    }

    public record AdminOverview(
            String eventName,
            String drawCode,
            DrawStatus status,
            Counts counts,
            String commitmentHash,
            String commitmentDisplay,
            String algorithmVersion,
            Instant lockedAt,
            Instant startedAt,
            Instant completedAt,
            Instant cancelledAt,
            String cancellationReason,
            List<AdminParticipant> participants) {
    }

    public record TeamBatch(Long id, String displayName, String badgeInitials) {
    }

    /**
     * What one team leader's phone is entitled to know.
     *
     * The round-context fields exist so a Junior leader can be told *why* their draw has not opened without
     * being told anything about the round that is running. {@code waitingForCategory} names the round ahead of
     * theirs; {@code waitingForRevealed} and {@code waitingForAllocated} are its progress as two integers.
     * Counts, never colours: "17 of 20 revealed" says how far the Senior ceremony has got and nothing about
     * who received what, and there is no field on this record capable of carrying another round's allocation.
     */
    public record TeamState(
            TeamBatch batch,
            String drawCode,
            DrawCategory category,
            Integer roundOrder,
            DrawStatus drawStatus,
            AttendanceStatus attendanceStatus,
            ParticipationStatus participationStatus,
            boolean canReveal,
            RevealStatus revealState,
            ColourView colour,
            Instant revealedAt,
            RevealMethod method,
            List<ColourView> wheelColours,
            DrawCategory waitingForCategory,
            int waitingForRevealed,
            int waitingForAllocated) {
    }

    public record PublicRevealed(
            Long batchId,
            String displayName,
            String badgeInitials,
            ColourView colour,
            Instant revealedAt,
            RevealMethod method) {
    }

    public record PublicPending(Long batchId, String displayName, String badgeInitials) {
    }

    /**
     * Identity + live phase for one batch on the public screen.
     *
     * {@code colour} is populated only when {@code livePhase} is {@link PublicLivePhase#REVEALED}; sealed
     * allocations never appear here.
     */
    public record PublicBatchCard(
            Long batchId,
            String displayName,
            String badgeInitials,
            PublicLivePhase livePhase,
            AttendanceStatus attendanceStatus,
            boolean linkIssued,
            boolean connected,
            ColourView colour,
            Instant revealedAt,
            RevealMethod method) {
    }

    public record PublicLiveState(
            String eventName,
            String drawCode,
            DrawStatus status,
            Counts counts,
            String commitmentDisplay,
            Instant lockedAt,
            List<PublicRevealed> revealed,
            List<PublicPending> nowDrawing,
            List<PublicPending> pending,
            List<PublicBatchCard> batches) {
    }

    public record VerificationAllocation(Long batchId, Long colourId) {
    }

    public record VerificationPackage(
            String canonicalFormVersion,
            String drawCode,
            Long eventId,
            Instant lockedAt,
            String algorithm,
            List<Long> batches,
            List<Long> colours,
            List<VerificationAllocation> allocations,
            String nonce,
            String commitmentHash,
            String canonicalForm,
            boolean verified,
            String summary) {
    }

    private final EventRepository eventRepository;
    private final BatchRepository batchRepository;
    private final JerseyColourRepository colourRepository;
    private final DrawParticipantRepository participantRepository;
    private final DrawAllocationRepository allocationRepository;
    private final DrawRepository drawRepository;
    private final DrawCommitmentFactory commitmentFactory;
    private final VerificationService verificationService;
    private final TeamPresenceRegistry presenceRegistry;
    private final TeamSessionRepository teamSessionRepository;

    public DrawQueryService(EventRepository eventRepository,
                            BatchRepository batchRepository,
                            JerseyColourRepository colourRepository,
                            DrawParticipantRepository participantRepository,
                            DrawAllocationRepository allocationRepository,
                            DrawRepository drawRepository,
                            DrawCommitmentFactory commitmentFactory,
                            VerificationService verificationService,
                            TeamPresenceRegistry presenceRegistry,
                            TeamSessionRepository teamSessionRepository) {
        this.eventRepository = eventRepository;
        this.batchRepository = batchRepository;
        this.colourRepository = colourRepository;
        this.participantRepository = participantRepository;
        this.allocationRepository = allocationRepository;
        this.drawRepository = drawRepository;
        this.commitmentFactory = commitmentFactory;
        this.verificationService = verificationService;
        this.presenceRegistry = presenceRegistry;
        this.teamSessionRepository = teamSessionRepository;
    }

    @Transactional(readOnly = true)
    public AdminOverview adminOverview(DrawEntity draw) {
        Context context = context(draw);
        PresenceView presence = presence(draw);

        List<AdminParticipant> participants = context.participants.stream()
                .sorted(Comparator.comparingInt(participant ->
                        context.batchesById.get(participant.getBatchId()).getBatchYear()))
                .map(participant -> {
                    BatchEntity batch = context.batchesById.get(participant.getBatchId());
                    boolean linkIssued = presence.linkIssued(batch.getId());
                    boolean connected = presenceRegistry.isConnected(draw.getDrawCode(), batch.getId());
                    PublicLivePhase livePhase = derivePhase(draw, participant, presence, connected);
                    return new AdminParticipant(
                            batch.getId(),
                            batch.getBatchYear(),
                            batch.getDisplayName(),
                            batch.badgeInitials(),
                            batch.getEligibilityStatus(),
                            participant.getAttendanceStatus(),
                            participant.getRevealStatus(),
                            participant.getRevealMethod(),
                            participant.getRevealedAt(),
                            participant.isIncludedInAllocation(),
                            linkIssued,
                            connected,
                            livePhase,
                            batch.getDrawCategory());
                })
                .toList();

        return new AdminOverview(
                context.event.getName(),
                draw.getDrawCode(),
                draw.getStatus(),
                counts(draw, context, presence),
                draw.getCommitmentHash(),
                display(draw.getCommitmentHash()),
                draw.getAlgorithmVersion(),
                draw.getLockedAt(),
                draw.getStartedAt(),
                draw.getCompletedAt(),
                draw.getCancelledAt(),
                draw.getCancellationReason(),
                participants);
        // Note: no allocation is loaded into this response. The colour of an unrevealed batch is not
        // available to an admin through any endpoint.
    }

    @Transactional(readOnly = true)
    public TeamState teamState(DrawEntity draw, Long batchId) {
        Context context = context(draw);
        BatchEntity batch = context.batchesById.get(batchId);
        if (batch == null) {
            throw ApiException.notFound("BATCH_NOT_FOUND", "No such batch in this event.");
        }
        DrawParticipantEntity participant = context.participants.stream()
                .filter(candidate -> candidate.getBatchId().equals(batchId))
                .findFirst()
                .orElseThrow(() -> ApiException.notFound("NOT_A_PARTICIPANT",
                        "This batch is not a participant in this draw."));

        RevealStatus revealStatus = participant.getRevealStatus();

        // The colour is attached only once this batch has begun revealing. Before that it is absent from
        // the payload entirely, rather than present behind a flag a client has to remember to respect.
        ColourView colour = null;
        if (revealStatus.isReleased()) {
            colour = allocationRepository.findByDrawIdAndBatchId(draw.getId(), batchId)
                    .map(DrawAllocationEntity::getColourId)
                    .map(context.coloursById::get)
                    .map(ColourView::of)
                    .orElse(null);
        }

        boolean canReveal = draw.getStatus() == DrawStatus.LIVE
                && participant.getAttendanceStatus() == AttendanceStatus.READY
                && revealStatus == RevealStatus.UNREVEALED;

        // Every colour, so the wheel can be built before the reveal. This leaks nothing: the wheel face
        // shows all twenty to everyone by design.
        List<ColourView> wheelColours = context.activeColours.stream().map(ColourView::of).toList();

        // The round ahead of this one, if this leader is waiting on it. Progress only.
        DrawCategory waitingFor = null;
        int waitingRevealed = 0;
        int waitingAllocated = 0;
        if (draw.getCategory() != null && !draw.getStatus().hasAllocations()) {
            DrawCategory previous = draw.getCategory().mustFollow();
            if (previous != null) {
                DrawEntity earlier = peerRound(draw, previous).orElse(null);
                if (earlier != null && earlier.getStatus() != DrawStatus.COMPLETED) {
                    waitingFor = previous;
                    waitingAllocated = (int) allocationRepository.countByDrawId(earlier.getId());
                    waitingRevealed = (int) participantRepository.countByDrawIdAndRevealStatus(
                            earlier.getId(), RevealStatus.REVEALED);
                }
            }
        }

        return new TeamState(
                new TeamBatch(batch.getId(), batch.getDisplayName(), batch.badgeInitials()),
                draw.getDrawCode(),
                draw.getCategory(),
                draw.getRoundOrder(),
                draw.getStatus(),
                participant.getAttendanceStatus(),
                batch.getEligibilityStatus(),
                canReveal,
                revealStatus,
                colour,
                participant.getRevealedAt(),
                participant.getRevealMethod(),
                wheelColours,
                waitingFor,
                waitingRevealed,
                waitingAllocated);
    }

    @Transactional(readOnly = true)
    public PublicLiveState publicLive(DrawEntity draw) {
        Context context = context(draw);
        PresenceView presence = presence(draw);
        Map<Long, DrawAllocationEntity> allocationsByBatch = context.allocations.stream()
                .collect(Collectors.toMap(DrawAllocationEntity::getBatchId, Function.identity()));

        List<PublicRevealed> revealed = context.participants.stream()
                .filter(participant -> participant.getRevealStatus() == RevealStatus.REVEALED)
                .sorted(Comparator.comparing(DrawParticipantEntity::getRevealedAt,
                        Comparator.nullsLast(Comparator.naturalOrder())))
                .map(participant -> {
                    BatchEntity batch = context.batchesById.get(participant.getBatchId());
                    DrawAllocationEntity allocation = allocationsByBatch.get(participant.getBatchId());
                    if (allocation == null) {
                        return null;
                    }
                    return new PublicRevealed(
                            batch.getId(),
                            batch.getDisplayName(),
                            batch.badgeInitials(),
                            ColourView.of(context.coloursById.get(allocation.getColourId())),
                            participant.getRevealedAt(),
                            participant.getRevealMethod());
                })
                .filter(java.util.Objects::nonNull)
                .toList();

        // Mid-spin and sealed entries carry identity only. There is no colour in these objects to leak,
        // which is a stronger property than choosing not to render one.
        List<PublicPending> nowDrawing = context.participants.stream()
                .filter(participant -> participant.getRevealStatus() == RevealStatus.REVEALING)
                .map(participant -> toPending(context, participant))
                .toList();

        List<PublicPending> pending = context.participants.stream()
                .filter(DrawParticipantEntity::isIncludedInAllocation)
                .filter(participant -> participant.getRevealStatus() == RevealStatus.UNREVEALED)
                .sorted(Comparator.comparingInt(participant ->
                        context.batchesById.get(participant.getBatchId()).getBatchYear()))
                .map(participant -> toPending(context, participant))
                .toList();

        // Eligible participants for this round — presence is visible before lock, when nothing is allocated.
        List<PublicBatchCard> batches = context.participants.stream()
                .filter(participant -> {
                    BatchEntity batch = context.batchesById.get(participant.getBatchId());
                    return batch != null && batch.getEligibilityStatus() == ParticipationStatus.ELIGIBLE;
                })
                .sorted(Comparator.comparingInt(participant ->
                        context.batchesById.get(participant.getBatchId()).getBatchYear()))
                .map(participant -> toBatchCard(draw, context, presence, allocationsByBatch, participant))
                .toList();

        return new PublicLiveState(
                context.event.getName(),
                draw.getDrawCode(),
                draw.getStatus(),
                counts(draw, context, presence),
                display(draw.getCommitmentHash()),
                draw.getLockedAt(),
                revealed,
                nowDrawing,
                pending,
                batches);
    }

    /**
     * The published verification package, available only once the draw is complete.
     *
     * Before completion this refuses, because the nonce is what stops the twenty allocations being
     * brute-forced out of the hash that has been on the projector since the lock. Releasing it early
     * would hand over every unrevealed result.
     */
    @Transactional(readOnly = true)
    public VerificationPackage verificationPackage(DrawEntity draw) {
        if (draw.getStatus() != DrawStatus.COMPLETED) {
            throw ApiException.conflict("DRAW_NOT_COMPLETED",
                    "The verification package is published when the draw completes.");
        }
        Context context = context(draw);

        List<Long> batchIds = context.participants.stream()
                .filter(DrawParticipantEntity::isIncludedInAllocation)
                .map(DrawParticipantEntity::getBatchId)
                .sorted()
                .toList();
        List<Long> colourIds = context.activeColours.stream()
                .map(JerseyColourEntity::getId)
                .sorted()
                .toList();

        CommitmentDocument document = commitmentFactory.build(
                draw, batchIds, colourIds, context.allocations, draw.getCommitmentNonce());
        VerificationService.VerificationOutcome outcome =
                verificationService.verify(document, draw.getCommitmentHash());

        return new VerificationPackage(
                CommitmentDocument.FORMAT_VERSION,
                draw.getDrawCode(),
                draw.getEventId(),
                draw.getLockedAt(),
                draw.getAlgorithmVersion(),
                batchIds,
                colourIds,
                context.allocations.stream()
                        .sorted(Comparator.comparing(DrawAllocationEntity::getBatchId))
                        .map(row -> new VerificationAllocation(row.getBatchId(), row.getColourId()))
                        .toList(),
                draw.getCommitmentNonce(),
                draw.getCommitmentHash(),
                outcome.canonicalForm(),
                outcome.matches(),
                outcome.summary());
    }

    // --- internals ---

    private record Context(
            EventEntity event,
            Map<Long, BatchEntity> batchesById,
            List<JerseyColourEntity> activeColours,
            Map<Long, JerseyColourEntity> coloursById,
            List<DrawParticipantEntity> participants,
            List<DrawAllocationEntity> allocations) {
    }

    /**
     * Link issuance and last-seen for one draw, plus whether this round is blocked on a prior category.
     */
    private record PresenceView(
            Set<Long> linkIssuedBatchIds,
            Map<Long, Instant> lastSeenByBatchId,
            boolean waitingOnPrevious) {

        boolean linkIssued(long batchId) {
            return linkIssuedBatchIds.contains(batchId);
        }

        Instant lastSeen(long batchId) {
            return lastSeenByBatchId.get(batchId);
        }
    }

    private Context context(DrawEntity draw) {
        EventEntity event = eventRepository.findById(draw.getEventId())
                .orElseThrow(() -> ApiException.notFound("EVENT_NOT_FOUND", "No such event."));
        Map<Long, BatchEntity> batchesById = batchRepository
                .findByEventIdAndActiveTrueOrderByBatchYearAsc(draw.getEventId()).stream()
                .collect(Collectors.toMap(BatchEntity::getId, Function.identity()));
        List<JerseyColourEntity> activeColours = colourRepository
                .findByEventIdAndActiveTrueOrderByDisplayOrderAscSlotNumberAsc(draw.getEventId());
        Map<Long, JerseyColourEntity> coloursById = colourRepository
                .findByEventIdOrderByDisplayOrderAscSlotNumberAsc(draw.getEventId()).stream()
                .collect(Collectors.toMap(JerseyColourEntity::getId, Function.identity()));
        List<DrawParticipantEntity> participants = participantRepository.findByDrawId(draw.getId()).stream()
                .filter(participant -> batchesById.containsKey(participant.getBatchId()))
                .toList();
        List<DrawAllocationEntity> allocations = allocationRepository.findByDrawId(draw.getId());

        return new Context(event, batchesById, activeColours, coloursById, participants, allocations);
    }

    private PresenceView presence(DrawEntity draw) {
        List<TeamSessionEntity> sessions = teamSessionRepository.findByDrawIdAndActiveTrue(draw.getId());
        Set<Long> linkIssued = new HashSet<>();
        Map<Long, Instant> lastSeen = new HashMap<>();
        for (TeamSessionEntity session : sessions) {
            linkIssued.add(session.getBatchId());
            Instant seen = session.getLastSeenAt();
            if (seen != null) {
                lastSeen.merge(session.getBatchId(), seen, (a, b) -> a.isAfter(b) ? a : b);
            }
        }
        return new PresenceView(linkIssued, lastSeen, waitingOnPrevious(draw));
    }

    /**
     * Same rule as {@link #teamState}: Junior (or any round with {@code mustFollow}) is blocked while the
     * earlier round exists and is not {@code COMPLETED}, and only before this round has allocations.
     */
    private boolean waitingOnPrevious(DrawEntity draw) {
        if (draw.getCategory() == null || draw.getStatus().hasAllocations()) {
            return false;
        }
        DrawCategory previous = draw.getCategory().mustFollow();
        if (previous == null) {
            return false;
        }
        DrawEntity earlier = peerRound(draw, previous).orElse(null);
        return earlier != null && earlier.getStatus() != DrawStatus.COMPLETED;
    }

    /**
     * Same-series peer round. After Start New there are multiple draws per category; looking up by
     * category alone is no longer unique.
     */
    private Optional<DrawEntity> peerRound(DrawEntity draw, DrawCategory category) {
        if (draw.getCeremonySeries() != null) {
            return drawRepository.findByEventIdAndCeremonySeriesAndCategory(
                    draw.getEventId(), draw.getCeremonySeries(), category);
        }
        return drawRepository.findOpenByEventIdAndCategory(draw.getEventId(), category);
    }

    private PublicLivePhase derivePhase(DrawEntity draw,
                                        DrawParticipantEntity participant,
                                        PresenceView presence,
                                        boolean connected) {
        if (participant.getAttendanceStatus() == AttendanceStatus.ABSENT) {
            return PublicLivePhase.ABSENT;
        }

        RevealStatus revealStatus = participant.getRevealStatus();
        if (revealStatus == RevealStatus.REVEALED) {
            return PublicLivePhase.REVEALED;
        }
        if (revealStatus == RevealStatus.REVEALING) {
            return PublicLivePhase.SPINNING;
        }

        long batchId = participant.getBatchId();
        if (!presence.linkIssued(batchId)) {
            return PublicLivePhase.AWAITING_LINK;
        }

        if (connected) {
            // Waiting on the previous category round takes priority over "just early".
            if (presence.waitingOnPrevious()) {
                return PublicLivePhase.WAITING;
            }
            if (draw.getStatus() == DrawStatus.LIVE
                    && participant.getAttendanceStatus() == AttendanceStatus.READY
                    && revealStatus == RevealStatus.UNREVEALED) {
                return PublicLivePhase.READY;
            }
            // LIVE + NOT_READY, or early (DRAFT / READY_FOR_DRAW / LOCKED) without a prior-round block.
            return PublicLivePhase.CONNECTED;
        }

        if (presence.lastSeen(batchId) != null) {
            return PublicLivePhase.OFFLINE;
        }
        return PublicLivePhase.LINK_ISSUED;
    }

    private PublicBatchCard toBatchCard(DrawEntity draw,
                                        Context context,
                                        PresenceView presence,
                                        Map<Long, DrawAllocationEntity> allocationsByBatch,
                                        DrawParticipantEntity participant) {
        BatchEntity batch = context.batchesById.get(participant.getBatchId());
        boolean linkIssued = presence.linkIssued(batch.getId());
        boolean connected = presenceRegistry.isConnected(draw.getDrawCode(), batch.getId());
        PublicLivePhase livePhase = derivePhase(draw, participant, presence, connected);

        ColourView colour = null;
        Instant revealedAt = null;
        RevealMethod method = null;
        if (livePhase == PublicLivePhase.REVEALED) {
            DrawAllocationEntity allocation = allocationsByBatch.get(participant.getBatchId());
            if (allocation != null) {
                colour = ColourView.of(context.coloursById.get(allocation.getColourId()));
            }
            revealedAt = participant.getRevealedAt();
            method = participant.getRevealMethod();
        }

        return new PublicBatchCard(
                batch.getId(),
                batch.getDisplayName(),
                batch.badgeInitials(),
                livePhase,
                participant.getAttendanceStatus(),
                linkIssued,
                connected,
                colour,
                revealedAt,
                method);
    }

    private PublicPending toPending(Context context, DrawParticipantEntity participant) {
        BatchEntity batch = context.batchesById.get(participant.getBatchId());
        return new PublicPending(participant.getBatchId(), batch.getDisplayName(), batch.badgeInitials());
    }

    private Counts counts(DrawEntity draw, Context context, PresenceView presence) {
        List<DrawParticipantEntity> eligible = context.participants.stream()
                .filter(participant -> {
                    BatchEntity batch = context.batchesById.get(participant.getBatchId());
                    return batch != null && batch.getEligibilityStatus() == ParticipationStatus.ELIGIBLE;
                })
                .toList();

        int revealed = (int) context.participants.stream()
                .filter(participant -> participant.getRevealStatus() == RevealStatus.REVEALED)
                .count();
        int allocated = context.allocations.size();

        int linkIssued = 0;
        int connected = 0;
        int waiting = 0;
        int spinning = 0;
        int offline = 0;
        for (DrawParticipantEntity participant : eligible) {
            boolean isConnected = presenceRegistry.isConnected(draw.getDrawCode(), participant.getBatchId());
            if (presence.linkIssued(participant.getBatchId())) {
                linkIssued++;
            }
            if (isConnected) {
                connected++;
            }
            PublicLivePhase phase = derivePhase(draw, participant, presence, isConnected);
            switch (phase) {
                case WAITING -> waiting++;
                case SPINNING -> spinning++;
                case OFFLINE -> offline++;
                default -> {
                }
            }
        }

        return new Counts(
                eligible.size(),
                context.activeColours.size(),
                attendance(eligible, AttendanceStatus.READY),
                attendance(eligible, AttendanceStatus.NOT_READY),
                attendance(eligible, AttendanceStatus.ABSENT),
                allocated,
                revealed,
                Math.max(0, allocated - revealed),
                linkIssued,
                connected,
                waiting,
                spinning,
                offline);
    }

    private static int attendance(List<DrawParticipantEntity> participants, AttendanceStatus status) {
        return (int) participants.stream()
                .filter(participant -> participant.getAttendanceStatus() == status)
                .count();
    }

    private static String display(String hashHex) {
        if (hashHex == null) {
            return null;
        }
        String upper = hashHex.toUpperCase();
        return upper.substring(0, 8) + "…" + upper.substring(upper.length() - 4);
    }
}
