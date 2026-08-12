package com.rcc.jerseydraw.draw.api;

import com.rcc.draw.draw.domain.DrawStatus;
import com.rcc.jerseydraw.draw.application.DrawQueryService;
import com.rcc.jerseydraw.draw.application.EventOverviewService;
import com.rcc.jerseydraw.draw.domain.DrawCategory;
import com.rcc.jerseydraw.draw.persistence.DrawEntity;
import com.rcc.jerseydraw.draw.persistence.DrawRepository;
import com.rcc.jerseydraw.event.EventEntity;
import com.rcc.jerseydraw.event.EventLookup;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * The ceremony as the projector shows it: both rounds, in order, in one read.
 *
 * <h2>Why this exists</h2>
 *
 * The projector must follow Senior and then Junior without the operator refreshing or switching URL. It
 * subscribes once to {@code /ws/event/{eventCode}}, and on every event re-reads this endpoint — one request
 * that already contains whichever round is live, the one that finished, and the one still to come.
 *
 * <h2>Redaction</h2>
 *
 * This is a public, unauthenticated endpoint on a venue network, so it is the most exposed surface in the
 * system. It reuses {@link DrawQueryService#publicLive} per round rather than assembling its own view,
 * which means the rule that a sealed allocation never leaves the server is enforced in one place for both
 * this and the per-round endpoint. Revealed entries carry colours; everything else carries a display name
 * and nothing more. No nonce is read.
 */
@RestController
@RequestMapping("/api/public/events")
public class PublicEventController {

    /**
     * One round on the projector.
     *
     * @param label       "ROUND 01" / "ROUND 02", so the display does not have to invent numbering
     * @param live        the same payload the per-round public endpoint returns, including revealed results
     * @param waitingFor  the round this one is waiting on, or null
     */
    public record PublicRound(
            DrawCategory category,
            String drawCode,
            int roundOrder,
            String label,
            DrawStatus status,
            DrawQueryService.PublicLiveState live,
            DrawCategory waitingFor) {
    }

    public record PublicCeremony(
            String eventCode,
            String eventName,
            EventOverviewService.EventStatus eventStatus,
            DrawCategory activeCategory,
            int totalRevealed,
            int totalAllocated,
            Instant serverTime,
            List<PublicRound> rounds) {
    }

    private final EventLookup eventLookup;
    private final DrawRepository drawRepository;
    private final DrawQueryService queryService;
    private final EventOverviewService overviewService;

    public PublicEventController(EventLookup eventLookup,
                                 DrawRepository drawRepository,
                                 DrawQueryService queryService,
                                 EventOverviewService overviewService) {
        this.eventLookup = eventLookup;
        this.drawRepository = drawRepository;
        this.queryService = queryService;
        this.overviewService = overviewService;
    }

    @GetMapping("/{eventCode}/live")
    @Transactional(readOnly = true)
    public PublicCeremony live(@PathVariable String eventCode) {
        EventEntity event = eventLookup.resolve(eventCode);
        List<DrawEntity> rounds =
                drawRepository.findByEventIdAndCategoryIsNotNullOrderByRoundOrderAsc(event.getId());
        Integer series = drawRepository.maxCeremonySeries(event.getId());
        if (series != null && series > 0) {
            List<DrawEntity> current = drawRepository
                    .findByEventIdAndCeremonySeriesAndCategoryIsNotNullOrderByRoundOrderAsc(
                            event.getId(), series);
            if (!current.isEmpty()) {
                rounds = current;
            }
        }

        List<PublicRound> views = new ArrayList<>();
        int revealed = 0;
        int allocated = 0;
        DrawCategory active = null;

        for (DrawEntity round : rounds) {
            DrawQueryService.PublicLiveState live = queryService.publicLive(round);
            revealed += live.counts().revealed();
            allocated += live.counts().allocated();
            if (round.getStatus() == DrawStatus.LIVE || round.getStatus() == DrawStatus.LOCKED) {
                active = round.getCategory();
            }

            int order = round.getRoundOrder() == null
                    ? round.getCategory().roundOrder()
                    : round.getRoundOrder();
            DrawCategory waitingFor = round.getStatus().hasAllocations()
                    ? null
                    : blockedBy(rounds, round);

            views.add(new PublicRound(round.getCategory(), round.getDrawCode(), order,
                    "ROUND " + String.format("%02d", order), round.getStatus(), live, waitingFor));
        }

        // Once every round is finished there is no active category, and the display switches to the final wall.
        return new PublicCeremony(
                event.getEventCode(),
                event.getName(),
                overviewService.overview(event).eventStatus(),
                active,
                revealed,
                allocated,
                Instant.now(),
                views);
    }

    /** The earlier round this one waits on, if it has not completed yet. */
    private DrawCategory blockedBy(List<DrawEntity> rounds, DrawEntity round) {
        DrawCategory previous = round.getCategory().mustFollow();
        if (previous == null) {
            return null;
        }
        return rounds.stream()
                .filter(candidate -> candidate.getCategory() == previous)
                .filter(candidate -> candidate.getStatus() != DrawStatus.COMPLETED)
                .map(DrawEntity::getCategory)
                .findFirst()
                .orElse(null);
    }
}
