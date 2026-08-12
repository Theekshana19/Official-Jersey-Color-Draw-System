package com.rcc.jerseydraw.committeetest;

import com.rcc.draw.draw.domain.ParticipationStatus;
import com.rcc.draw.draw.domain.allocation.Allocation;
import com.rcc.draw.draw.domain.allocation.AllocationResult;
import com.rcc.draw.draw.domain.allocation.DrawAllocationEngine;
import com.rcc.jerseydraw.batch.BatchEntity;
import com.rcc.jerseydraw.colour.ColourView;
import com.rcc.jerseydraw.colour.JerseyColourEntity;
import com.rcc.jerseydraw.colour.JerseyColourRepository;
import com.rcc.jerseydraw.draw.application.CategoryRoundService;
import com.rcc.jerseydraw.draw.persistence.DrawEntity;
import com.rcc.jerseydraw.draw.persistence.DrawRepository;
import com.rcc.jerseydraw.shared.ApiException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * COMMITTEE_TEST_ONLY — see this package's README for how to remove it.
 *
 * Runs the production allocation engine on the real batch and colour lists, returns the mapping, and forgets
 * it. The committee can run it as often as they like before the ceremony.
 *
 * <h2>Why this shares the engine instead of copying it</h2>
 *
 * {@code drawAllocationEngine} below is the very same singleton bean that {@code DrawLockService} uses for
 * the official draw — same class, same {@code SecureRandom}, same instance in the container. There is no
 * test shuffler, demo randomiser or second implementation anywhere in this codebase, because a fairness
 * demonstration of a different algorithm than the real one would be worse than no demonstration: it would
 * manufacture confidence in code that never runs the ceremony.
 *
 * The inputs are assembled exactly as the lock assembles them — eligible batches for <em>this draw's
 * category</em> (Senior 1992–2008 or Junior 2009–2025), and every active colour for the event — so what
 * the committee watches is the real thing, on the real data for that round.
 *
 * <h2>Why it cannot touch the official draw</h2>
 *
 * Look at the constructor. It takes the engine and read-only lookups. It does not have, and must never
 * be given, {@code DrawAllocationRepository}, {@code DrawParticipantRepository}, {@code AuditService},
 * {@code CommitmentService} or {@code DrawEventPublisher}. That absence is the guarantee: there is no path
 * from this class to an allocation row, a draw status, a commitment or a broadcast, no matter what a later
 * edit did to the method bodies below. {@code @Transactional(readOnly = true)} says the same thing to the
 * persistence layer, and {@code FairnessTestSafetyTest} proves it against a real database.
 *
 * The draw is read for one reason only — to find out which event and category's batches to use. Its status is
 * not checked and not changed, so the committee can run this before the draw is locked, after it is locked,
 * or in the middle of a live ceremony without affecting anything.
 */
@Service
public class FairnessTestService {

    private final DrawAllocationEngine drawAllocationEngine;
    private final DrawRepository drawRepository;
    private final CategoryRoundService categoryRoundService;
    private final JerseyColourRepository colourRepository;

    public FairnessTestService(DrawAllocationEngine drawAllocationEngine,
                              DrawRepository drawRepository,
                              CategoryRoundService categoryRoundService,
                              JerseyColourRepository colourRepository) {
        this.drawAllocationEngine = drawAllocationEngine;
        this.drawRepository = drawRepository;
        this.categoryRoundService = categoryRoundService;
        this.colourRepository = colourRepository;
    }

    @Transactional(readOnly = true)
    public FairnessTestResult run(String drawCode) {
        DrawEntity draw = drawRepository.findByDrawCode(drawCode)
                .orElseThrow(() -> ApiException.notFound("DRAW_NOT_FOUND", "No such draw."));

        // Same membership rule as DrawLockService: Senior or Junior only — never both at once.
        List<BatchEntity> eligibleBatches = categoryRoundService.eligibleBatchesFor(draw).stream()
                .filter(batch -> batch.getEligibilityStatus() == ParticipationStatus.ELIGIBLE)
                .toList();
        List<JerseyColourEntity> activeColours =
                colourRepository.findByEventIdAndActiveTrueOrderByDisplayOrderAscSlotNumberAsc(
                        draw.getEventId());

        String scope = draw.getCategory() == null
                ? "eligible"
                : draw.getCategory().name().charAt(0)
                        + draw.getCategory().name().substring(1).toLowerCase();

        // The same two refusals the official lock makes, for the same reasons. Reported here rather than
        // thrown from the engine, so the committee sees a sentence instead of a validation exception.
        if (eligibleBatches.isEmpty()) {
            throw ApiException.conflict("NO_ELIGIBLE_BATCHES",
                    "This " + scope + " round has no eligible batches.");
        }
        if (eligibleBatches.size() > activeColours.size()) {
            throw ApiException.conflict("NOT_ENOUGH_COLOURS", eligibleBatches.size()
                    + " eligible " + scope + " batches but only " + activeColours.size()
                    + " active colours.");
        }

        List<Long> batchIds = eligibleBatches.stream().map(BatchEntity::getId).sorted().toList();
        List<Long> colourIds = activeColours.stream().map(JerseyColourEntity::getId).sorted().toList();

        // The production engine, on production data. Nothing below writes anything.
        AllocationResult result = drawAllocationEngine.allocate(batchIds, colourIds);

        Map<Long, BatchEntity> batchesById = eligibleBatches.stream()
                .collect(Collectors.toMap(BatchEntity::getId, Function.identity()));
        Map<Long, JerseyColourEntity> coloursById = activeColours.stream()
                .collect(Collectors.toMap(JerseyColourEntity::getId, Function.identity()));

        List<FairnessTestResult.Assignment> assignments = new ArrayList<>(result.allocations().size());
        for (Allocation allocation : result.allocations()) {
            BatchEntity batch = batchesById.get(allocation.batchId());
            JerseyColourEntity colour = coloursById.get(allocation.colourId());
            assignments.add(new FairnessTestResult.Assignment(
                    batch.getId(),
                    batch.getBatchYear(),
                    batch.getDisplayName(),
                    batch.badgeInitials(),
                    batch.getBadgeUrl(),
                    ColourView.of(colour)));
        }
        // Presentation order only. The engine returns ascending by batch id; the committee reads the list by
        // batch year, which is how the batches are named on screen.
        assignments.sort((left, right) -> Integer.compare(left.batchYear(), right.batchYear()));

        List<ColourView> unused = result.unusedColourIds().stream()
                .map(coloursById::get)
                .map(ColourView::of)
                .toList();

        return new FairnessTestResult(
                UUID.randomUUID().toString(),
                Instant.now(),
                result.algorithmVersion(),
                false,
                summarise(result, batchIds.size(), colourIds.size()),
                assignments,
                unused);
    }

    /**
     * Checks the engine's output here, rather than describing it and hoping.
     *
     * These numbers are what the committee is being shown, so they are counted from the result: distinct
     * pairs, colours issued more than once, batches left out. A bug in the engine would have to survive
     * these counts, the engine's own bijection self-check, and 56 domain tests to reach the screen — and if
     * it somehow did, {@code validOneToOne} would come back false and the page would say so.
     */
    private FairnessTestResult.Summary summarise(AllocationResult result, int teams, int coloursOffered) {
        Set<Long> batchesSeen = new HashSet<>();
        Set<Long> coloursSeen = new HashSet<>();
        Set<String> pairs = new HashSet<>();
        int duplicateColours = 0;

        for (Allocation allocation : result.allocations()) {
            batchesSeen.add(allocation.batchId());
            if (!coloursSeen.add(allocation.colourId())) {
                duplicateColours++;
            }
            pairs.add(allocation.batchId() + ":" + allocation.colourId());
        }

        int unassignedTeams = teams - batchesSeen.size();
        boolean valid = duplicateColours == 0
                && unassignedTeams == 0
                && pairs.size() == teams
                && coloursSeen.size() == teams;

        return new FairnessTestResult.Summary(
                teams,
                coloursOffered,
                coloursSeen.size(),
                pairs.size(),
                duplicateColours,
                unassignedTeams,
                valid);
    }
}
