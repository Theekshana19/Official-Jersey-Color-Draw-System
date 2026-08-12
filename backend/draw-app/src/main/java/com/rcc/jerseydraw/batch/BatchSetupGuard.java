package com.rcc.jerseydraw.batch;

import com.rcc.draw.draw.domain.DrawStatus;
import com.rcc.jerseydraw.draw.domain.DrawCategory;
import com.rcc.jerseydraw.draw.persistence.DrawRepository;
import com.rcc.jerseydraw.shared.ApiException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Refuses setup edits while a draw for the event holds allocations.
 *
 * Enforced on the server rather than by hiding buttons. Once a draw is LOCKED, LIVE or COMPLETED, its
 * allocation was made against a specific set of batches and colours and its commitment hash covers
 * exactly those ids — so a later edit would leave the published verification describing a draw that
 * never took place.
 *
 * Attendance is not covered by this guard. That is the point of keeping it on a different table: a late
 * leader can still be marked ready during a live ceremony, because doing so changes nothing an
 * allocation depends on.
 */
@Service
public class BatchSetupGuard {

    /**
     * Setup is frozen while a ceremony round is mid-flight (LOCKED / LIVE).
     *
     * COMPLETED and CANCELLED do not freeze: those rounds are history, and the committee must be able to
     * edit the roster and start a new pair of DRAFT rounds afterwards. The published commitment still
     * names the batch ids as they were at lock time — renaming a batch later does not rewrite it.
     */
    private static final List<DrawStatus> FROZEN =
            List.of(DrawStatus.LOCKED, DrawStatus.LIVE);

    private final DrawRepository drawRepository;

    public BatchSetupGuard(DrawRepository drawRepository) {
        this.drawRepository = drawRepository;
    }

    @Transactional(readOnly = true)
    public void assertEditable(Long eventId) {
        if (drawRepository.existsByEventIdAndStatusIn(eventId, FROZEN)) {
            throw ApiException.conflict("DRAW_IN_PROGRESS",
                    "Setup is frozen: a draw for this event has already been locked.");
        }
    }

    /**
     * The same freeze, asked about one category round.
     *
     * Needed because {@link #assertEditable} is event-wide, and with two rounds that is too coarse: once
     * Senior locks, Junior setup must stay open until Junior itself locks. Colour and batch *identity*
     * edits keep using the event-wide rule — a colour renamed after Senior locked would change what a
     * Senior leader is shown for an allocation already made — while category membership uses this one.
     */
    @Transactional(readOnly = true)
    public void assertCategoryEditable(Long eventId, DrawCategory category) {
        // Only the open (non-terminal) round freezes setup — completed prior series must not block edits.
        drawRepository.findOpenByEventIdAndCategory(eventId, category)
                .filter(round -> FROZEN.contains(round.getStatus()))
                .ifPresent(round -> {
                    throw ApiException.conflict("CATEGORY_LOCKED",
                            "The " + category + " round is " + round.getStatus()
                                    + ", so its setup is frozen.");
                });
    }
}
