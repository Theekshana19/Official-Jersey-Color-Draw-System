package com.rcc.jerseydraw.draw.application;

import com.rcc.draw.draw.domain.DrawStatus;
import com.rcc.draw.draw.domain.ParticipationStatus;
import com.rcc.jerseydraw.batch.BatchEntity;
import com.rcc.jerseydraw.batch.BatchRepository;
import com.rcc.jerseydraw.draw.domain.DrawCategory;
import com.rcc.jerseydraw.draw.persistence.DrawEntity;
import com.rcc.jerseydraw.draw.persistence.DrawRepository;
import com.rcc.jerseydraw.shared.ApiException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

/**
 * The rules that make two category rounds one ceremony.
 *
 * Three questions live here, and nowhere else:
 *
 * <ol>
 *   <li><b>Who is in a round?</b> A round's batches are the eligible batches whose category matches it.
 *       Attendance is not consulted, and cannot be: it is not a parameter of any method below.</li>
 *   <li><b>When may a round lock?</b> Senior whenever it is valid; Junior only once Senior has
 *       COMPLETED.</li>
 *   <li><b>When is membership frozen?</b> The moment that category's round has allocations.</li>
 * </ol>
 *
 * All three are enforced here, in the service layer, inside the same transaction as the operation they
 * govern — not in the browser. A disabled button is a courtesy to the operator; a direct POST to the
 * Junior lock endpoint while Senior is still live gets a 409 from this class.
 *
 * <h2>What is deliberately not here</h2>
 *
 * No year arithmetic. The committee's 1992-2008 / 2009-2025 split is seed data and two convenience
 * buttons; this class only ever reads the category a batch was stored with, so moving 2008 into Junior
 * is a data change with no code consequence.
 */
@Service
public class CategoryRoundService {

    /** A round holding allocations is a round whose membership is history. */
    private static final List<DrawStatus> WITH_ALLOCATIONS =
            List.of(DrawStatus.LOCKED, DrawStatus.LIVE, DrawStatus.COMPLETED);

    private final DrawRepository drawRepository;
    private final BatchRepository batchRepository;

    public CategoryRoundService(DrawRepository drawRepository, BatchRepository batchRepository) {
        this.drawRepository = drawRepository;
        this.batchRepository = batchRepository;
    }

    // ------------------------------------------------------------------ membership

    /**
     * The batches a round allocates: eligible, active, and in this round's category.
     *
     * For a draw with no category — one created before the Senior/Junior split — this is every eligible
     * batch, exactly as it always was. That is what keeps the existing suites meaningful rather than
     * retrofitting a category onto draws that never had one.
     */
    @Transactional(readOnly = true)
    public List<BatchEntity> eligibleBatchesFor(DrawEntity draw) {
        List<BatchEntity> eligible = batchRepository
                .findByEventIdAndActiveTrueAndEligibilityStatusOrderByBatchYearAsc(
                        draw.getEventId(), ParticipationStatus.ELIGIBLE);
        if (draw.getCategory() == null) {
            return eligible;
        }
        return eligible.stream()
                .filter(batch -> draw.getCategory() == batch.getDrawCategory())
                .toList();
    }

    /** Every active batch in this round's category, eligible or not — the participant list. */
    @Transactional(readOnly = true)
    public List<BatchEntity> activeBatchesFor(DrawEntity draw) {
        if (draw.getCategory() == null) {
            return batchRepository.findByEventIdAndActiveTrueOrderByBatchYearAsc(draw.getEventId());
        }
        return batchRepository.findByEventIdAndActiveTrueAndDrawCategoryOrderByBatchYearAsc(
                draw.getEventId(), draw.getCategory());
    }

    // ------------------------------------------------------------------ ceremony order

    /**
     * Refuses a lock that would run out of order.
     *
     * Junior cannot be locked until Senior is COMPLETED, and the reason is the fairness claim rather than
     * tidiness: the two commitments are what let the committee show afterwards that Junior's colours were
     * generated only after Senior's ceremony had finished. A Junior allocation minted early would still be
     * a valid draw, but nobody could prove it had not been seen first.
     */
    @Transactional(readOnly = true)
    public void assertLockOrder(DrawEntity draw) {
        DrawCategory category = draw.getCategory();
        if (category == null) {
            return;
        }
        DrawCategory prerequisite = category.mustFollow();
        if (prerequisite == null) {
            return;
        }

        Optional<DrawEntity> earlier = draw.getCeremonySeries() != null
                ? drawRepository.findByEventIdAndCeremonySeriesAndCategory(
                        draw.getEventId(), draw.getCeremonySeries(), prerequisite)
                : currentRound(draw.getEventId(), prerequisite);
        if (earlier.isEmpty()) {
            throw ApiException.conflict("PREVIOUS_ROUND_MISSING",
                    "The " + prerequisite + " round does not exist yet, so " + category
                            + " cannot be locked.");
        }
        if (earlier.get().getStatus() != DrawStatus.COMPLETED) {
            throw ApiException.conflict("PREVIOUS_ROUND_NOT_COMPLETE",
                    "The " + prerequisite + " draw is " + earlier.get().getStatus()
                            + ". " + category + " can only be locked once " + prerequisite
                            + " is complete.");
        }
    }

    /** True when this round may be locked right now, for the admin screen's button state. */
    @Transactional(readOnly = true)
    public boolean lockOrderSatisfied(DrawEntity draw) {
        try {
            assertLockOrder(draw);
            return true;
        } catch (ApiException refused) {
            return false;
        }
    }

    // ------------------------------------------------------------------ the category freeze

    /**
     * Refuses a category change that would rewrite a round that has already been drawn.
     *
     * Two directions, both refused, and the second is the one that is easy to miss:
     *
     * <ul>
     *   <li>Moving a batch <b>out</b> of a locked round would orphan an allocation that has already been
     *       made, and may already have been revealed on a projector.</li>
     *   <li>Moving a batch <b>into</b> a locked round would add a member to a set the commitment was
     *       computed over — the published hash would no longer describe the round it names.</li>
     * </ul>
     *
     * Everything else stays editable. After Senior locks, a Junior batch can still be moved between
     * categories right up until Junior locks, because no committed artefact depends on it yet.
     */
    @Transactional(readOnly = true)
    public void assertCategoryChangeAllowed(BatchEntity batch, DrawCategory target) {
        DrawCategory current = batch.getDrawCategory();
        if (current == target) {
            return;
        }

        if (current != null) {
            assertRoundOpen(batch.getEventId(), current, "moved out of");
        }
        if (target != null) {
            assertRoundOpen(batch.getEventId(), target, "moved into");
        }
    }

    private void assertRoundOpen(Long eventId, DrawCategory category, String direction) {
        currentRound(eventId, category)
                .filter(round -> WITH_ALLOCATIONS.contains(round.getStatus()))
                .ifPresent(round -> {
                    throw ApiException.conflict("CATEGORY_LOCKED",
                            "The " + category + " draw is " + round.getStatus()
                                    + ", so a batch cannot be " + direction + " it. Its allocations and "
                                    + "commitment were computed over the membership as it stood at lock time.");
                });
    }

    /** Whether this category's membership can still be edited, for the admin screen. */
    @Transactional(readOnly = true)
    public boolean membershipEditable(Long eventId, DrawCategory category) {
        return currentRound(eventId, category)
                .map(round -> !WITH_ALLOCATIONS.contains(round.getStatus()))
                .orElse(true);
    }

    /**
     * The ceremony round the operator is working on for this category: an open DRAFT/READY/LOCKED/LIVE
     * round if any, otherwise empty (both completed — Start New is available).
     */
    @Transactional(readOnly = true)
    public Optional<DrawEntity> currentRound(Long eventId, DrawCategory category) {
        return drawRepository.findOpenByEventIdAndCategory(eventId, category);
    }
}
