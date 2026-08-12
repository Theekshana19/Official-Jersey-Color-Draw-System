package com.rcc.jerseydraw.draw.api;

import com.rcc.jerseydraw.draw.application.DrawLifecycleService;
import com.rcc.jerseydraw.draw.application.DrawQueryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The projector's surface: unauthenticated, read-only, and carrying revealed results only.
 *
 * It is open on purpose — the display runs on whatever machine is wired to the projector, and putting a
 * credential on that machine at a public event protects nothing. Which means the redaction has to be
 * real: {@link DrawQueryService#publicLive} builds sealed entries with a display name and no colour, so
 * there is nothing here for a curious guest with the venue wifi and a browser to find.
 */
@RestController
@RequestMapping("/api/public/draws")
public class PublicDrawController {

    private final DrawLifecycleService lifecycleService;
    private final DrawQueryService queryService;

    public PublicDrawController(DrawLifecycleService lifecycleService, DrawQueryService queryService) {
        this.lifecycleService = lifecycleService;
        this.queryService = queryService;
    }

    @GetMapping("/{drawCode}/live")
    public DrawQueryService.PublicLiveState live(@PathVariable String drawCode) {
        return queryService.publicLive(lifecycleService.requireDraw(drawCode));
    }

    /**
     * The verification package, published when the draw completes.
     *
     * Refuses before then, because it contains the nonce — and the nonce is the only thing standing
     * between the hash that has been on the projector since the lock and a brute-force recovery of every
     * unrevealed allocation.
     *
     * The response includes the exact canonical bytes that were hashed, so a third party can recompute
     * SHA-256 themselves rather than taking the {@code verified} flag on trust.
     */
    @GetMapping("/{drawCode}/verification")
    public DrawQueryService.VerificationPackage verification(@PathVariable String drawCode) {
        return queryService.verificationPackage(lifecycleService.requireDraw(drawCode));
    }
}
