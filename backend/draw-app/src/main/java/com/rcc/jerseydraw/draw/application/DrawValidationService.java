package com.rcc.jerseydraw.draw.application;

import com.rcc.draw.draw.domain.DrawStatus;
import com.rcc.draw.draw.domain.ParticipationStatus;
import com.rcc.jerseydraw.batch.BatchEntity;
import com.rcc.jerseydraw.batch.BatchRepository;
import com.rcc.jerseydraw.colour.JerseyColourEntity;
import com.rcc.jerseydraw.colour.JerseyColourRepository;
import com.rcc.jerseydraw.draw.persistence.DrawEntity;
import com.rcc.jerseydraw.draw.persistence.DrawRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The `V-*` pre-lock rules from docs/00-domain-model.md §6.
 *
 * Read by the admin screen and re-evaluated inside the lock transaction. The capacity rule is
 * {@code eligible <= colours}, never equality: a batch withdrawing on the afternoon of the ceremony
 * must not be able to block the event, so nineteen batches against twenty colours is a valid draw with
 * one colour unused.
 */
@Service
public class DrawValidationService {

    public record Rule(String id, String label, boolean passed, String detail) {
    }

    public record ValidationReport(
            List<Rule> rules,
            int eligibleBatchCount,
            int activeColourCount,
            int allocatableCount,
            int unusedColourCount,
            boolean canLock) {
    }

    private final BatchRepository batchRepository;
    private final JerseyColourRepository colourRepository;
    private final DrawRepository drawRepository;
    private final CategoryRoundService categoryRoundService;

    /**
     * Whether a missing badge blocks the lock. Defaults to {@code true}, so an official ceremony refuses
     * to run against incomplete artwork.
     *
     * The development profile sets it to {@code false}, because the badge assets do not exist yet and a
     * hard rule would mean the ceremony could not be rehearsed at all. That is an explicit, configured
     * escape hatch rather than the rule being quietly treated as satisfied — the validation report says
     * which batches are missing artwork either way, and says plainly when enforcement is off.
     */
    private final boolean requireBadgeArtwork;

    public DrawValidationService(BatchRepository batchRepository,
                                 JerseyColourRepository colourRepository,
                                 DrawRepository drawRepository,
                                 CategoryRoundService categoryRoundService,
                                 @Value("${rcc.validation.require-badge-artwork:true}")
                                 boolean requireBadgeArtwork) {
        this.batchRepository = batchRepository;
        this.colourRepository = colourRepository;
        this.drawRepository = drawRepository;
        this.categoryRoundService = categoryRoundService;
        this.requireBadgeArtwork = requireBadgeArtwork;
    }

    @Transactional(readOnly = true)
    public ValidationReport validate(DrawEntity draw) {
        List<BatchEntity> eligibleForEvent = batchRepository
                .findByEventIdAndActiveTrueAndEligibilityStatusOrderByBatchYearAsc(
                        draw.getEventId(), ParticipationStatus.ELIGIBLE);

        // The batches this draw would actually allocate: its own category's, or all of them for a draw with
        // no category. Every count below is about this round, so "9 batches, 20 colours" on a Senior screen
        // means nine Seniors rather than twenty batches the round will never touch.
        List<BatchEntity> eligible = categoryRoundService.eligibleBatchesFor(draw);
        List<JerseyColourEntity> colours = colourRepository
                .findByEventIdAndActiveTrueOrderByDisplayOrderAscSlotNumberAsc(draw.getEventId());

        List<Integer> slotNumbers = colours.stream().map(JerseyColourEntity::getSlotNumber).toList();
        Set<Integer> distinctSlots = Set.copyOf(slotNumbers);

        List<JerseyColourEntity> invalidHex = colours.stream()
                .filter(colour -> !isHex(colour.getPrimaryHex())
                        || !isHex(colour.getSecondaryHex())
                        || !isHex(colour.getAccentHex()))
                .toList();

        /*
         * V-7 became category-aware when a draw became a round.
         *
         * The original rule refused to lock while any other draw was LOCKED or LIVE, which was right when an
         * event had one draw at a time. It is now wrong in one specific case: Senior is *supposed* to be LIVE
         * while Junior sits in DRAFT, and refusing that would make the two-round ceremony impossible.
         *
         * So a round ignores a round of a different category. What it still refuses is a draw in progress
         * that is not a category round at all — an undivided draw over every batch — because that is a
         * different ceremony shape running at the same time, and one of the two is a mistake.
         *
         * The ordering rule that replaces the old protection for Junior is V-8 below; it is stricter, since
         * it requires Senior to be COMPLETED rather than merely not live.
         */
        boolean anotherDrawInProgress = drawRepository
                .findByEventIdOrderByIdDesc(draw.getEventId()).stream()
                .filter(other -> !other.getId().equals(draw.getId()))
                .filter(other -> other.getStatus() == DrawStatus.LOCKED || other.getStatus() == DrawStatus.LIVE)
                .anyMatch(other -> draw.getCategory() == null
                        || other.getCategory() == null
                        || other.getCategory() == draw.getCategory());

        List<Rule> rules = new ArrayList<>();
        rules.add(new Rule("V-1", "At least one eligible batch", !eligible.isEmpty(),
                eligible.size() + " eligible"));
        rules.add(new Rule("V-2", "Eligible batches ≤ active colours",
                !eligible.isEmpty() && eligible.size() <= colours.size(),
                eligible.size() + " batches, " + colours.size() + " colours"));
        long missingBadges = eligible.stream().filter(batch -> batch.getBadgeUrl() == null).count();
        rules.add(new Rule("V-3", "Every eligible batch has a badge",
                missingBadges == 0 || !requireBadgeArtwork,
                badgeDetail(missingBadges)));
        rules.add(new Rule("V-4", "Colour slot numbers are unique",
                distinctSlots.size() == slotNumbers.size(),
                distinctSlots.size() == slotNumbers.size() ? null : "duplicate slot numbers"));
        rules.add(new Rule("V-5", "Colour values are valid hex", invalidHex.isEmpty(),
                invalidHex.isEmpty() ? null
                        : invalidHex.stream().map(JerseyColourEntity::getName).collect(Collectors.joining(", "))));
        rules.add(new Rule("V-7", "No other draw in progress", !anotherDrawInProgress,
                draw.getStatus().name()));

        // Category rules. Reported for every draw, and passing trivially for one with no category, so the
        // admin screen shows the same rule list whichever kind of draw it is looking at.
        if (draw.getCategory() != null) {
            boolean orderSatisfied = categoryRoundService.lockOrderSatisfied(draw);
            rules.add(new Rule("V-8", "Previous category round complete", orderSatisfied,
                    orderSatisfied ? draw.getCategory().name() + " may lock"
                            : "waiting for " + draw.getCategory().mustFollow()));

            // Every eligible batch in the event must be in a category, not merely those in this round —
            // an uncategorised batch would silently sit out both rounds and receive no colour at all.
            List<BatchEntity> uncategorised = eligibleForEvent.stream()
                    .filter(batch -> batch.getDrawCategory() == null)
                    .toList();
            rules.add(new Rule("V-9", "Every eligible batch has a category", uncategorised.isEmpty(),
                    uncategorised.isEmpty() ? null
                            : uncategorised.stream().map(BatchEntity::getDisplayName)
                                    .collect(Collectors.joining(", ")) + " uncategorised"));
        }

        boolean canLock = rules.stream().allMatch(Rule::passed)
                && (draw.getStatus() == DrawStatus.DRAFT || draw.getStatus() == DrawStatus.READY_FOR_DRAW);

        return new ValidationReport(rules, eligible.size(), colours.size(),
                Math.min(eligible.size(), colours.size()),
                Math.max(0, colours.size() - eligible.size()), canLock);
    }

    /** Always states the real count, and says explicitly when enforcement has been configured off. */
    private String badgeDetail(long missing) {
        if (missing == 0) {
            return "all present";
        }
        return requireBadgeArtwork
                ? missing + " without a badge — required for an official lock"
                : missing + " without a badge — enforcement disabled for development";
    }

    private static boolean isHex(String value) {
        return value != null && value.matches("#[0-9a-fA-F]{6}");
    }
}
