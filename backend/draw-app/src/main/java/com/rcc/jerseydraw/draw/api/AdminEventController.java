package com.rcc.jerseydraw.draw.api;

import com.rcc.jerseydraw.draw.application.DrawLifecycleService;
import com.rcc.jerseydraw.draw.application.EventOverviewService;
import com.rcc.jerseydraw.event.EventEntity;
import com.rcc.jerseydraw.event.EventLookup;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;

/**
 * The ceremony, one round short of the whole story: both category rounds in one read.
 *
 * Exists so the control centre never has to reconstruct ceremony ordering from two separate draw responses.
 * It returns the derived {@code eventStatus} and the {@code canLock…} / {@code canOpen…} flags, which means
 * the ordering rule is written once, in the backend, and the screen renders what the server already decided.
 *
 * The flags are for rendering only. Every operation they describe re-checks the same rule inside its own
 * transaction, so a stale screen or a hand-written POST cannot lock Junior early — see
 * {@code CategoryRoundService.assertLockOrder}.
 *
 * Nothing here can leak a sealed result: the response has no per-batch colour field at all. The commitment
 * hash is included because publishing it is the point; the nonce is not read.
 */
@RestController
@RequestMapping("/api/admin/events")
public class AdminEventController {

    private final EventOverviewService overviewService;
    private final DrawLifecycleService lifecycleService;
    private final EventLookup eventLookup;

    public AdminEventController(EventOverviewService overviewService,
                                DrawLifecycleService lifecycleService,
                                EventLookup eventLookup) {
        this.overviewService = overviewService;
        this.lifecycleService = lifecycleService;
        this.eventLookup = eventLookup;
    }

    /**
     * @param eventCode optional; the single configured event is used when omitted, matching the other admin
     *                  endpoints so the frontend has one event-resolution rule rather than two
     */
    @GetMapping("/overview")
    public EventOverviewService.EventOverview overview(@RequestParam(required = false) String eventCode) {
        return overviewService.overview(eventLookup.resolve(eventCode));
    }

    /**
     * After both Senior and Junior complete: create a fresh DRAFT pair (new draw codes, new participants).
     * Prior commitments stay archived under the previous series — the live admin/projector surfaces switch
     * to the new DRAFT rounds immediately.
     */
    @PostMapping("/start-new")
    public DrawLifecycleService.NewCeremony startNew(@RequestParam(required = false) String eventCode,
                                                     Principal principal) {
        EventEntity event = eventLookup.resolve(eventCode);
        String actor = principal == null ? "admin" : principal.getName();
        return lifecycleService.startNewCeremony(event.getId(), actor);
    }
}
