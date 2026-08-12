package com.rcc.jerseydraw.draw.api;

import com.rcc.draw.draw.domain.AttendanceStatus;
import com.rcc.jerseydraw.draw.application.DrawLifecycleService;
import com.rcc.jerseydraw.draw.application.DrawQueryService;
import com.rcc.jerseydraw.draw.application.DrawRevealService;
import com.rcc.jerseydraw.draw.domain.RevealMethod;
import com.rcc.jerseydraw.draw.persistence.DrawEntity;
import com.rcc.jerseydraw.draw.persistence.DrawRepository;
import com.rcc.jerseydraw.security.TeamSessionEntity;
import com.rcc.jerseydraw.security.TeamTokenService;
import com.rcc.jerseydraw.shared.ApiException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The team leader's surface.
 *
 * Every method here takes a token and nothing else identifying. That is the point: the token names its
 * own (draw, batch) pair, so there is no parameter a caller could change to act on someone else's
 * batch. Cross-team access is not rejected by a check — it is unrepresentable.
 *
 * This is a deliberate deviation from docs/02-api-contract.md §5, which described a single
 * {@code POST /api/draws/{drawId}/reveals} taking a {@code batchId} in the body and authorised by
 * either a team token or an admin credential. That shape requires the server to verify that the token
 * owns the batch it was handed, and a missing check there would be a total authorisation bypass. The
 * deviation is recorded in the Phase 3 report; the team endpoints move under {@code /api/team/{token}}
 * and the admin fallback lives on the admin controller, where it belongs.
 */
@RestController
@RequestMapping("/api/team/{token}")
public class TeamDrawController {

    private final TeamTokenService tokenService;
    private final DrawQueryService queryService;
    private final DrawRevealService revealService;
    private final DrawLifecycleService lifecycleService;
    private final DrawRepository drawRepository;

    public TeamDrawController(TeamTokenService tokenService,
                              DrawQueryService queryService,
                              DrawRevealService revealService,
                              DrawLifecycleService lifecycleService,
                              DrawRepository drawRepository) {
        this.tokenService = tokenService;
        this.queryService = queryService;
        this.revealService = revealService;
        this.lifecycleService = lifecycleService;
        this.drawRepository = drawRepository;
    }

    /**
     * The single call the team screen needs.
     *
     * Its shape is what makes reconnection safe: a client that has lost all its local state learns
     * everything from one response, including whether it has already revealed and what it got.
     */
    @GetMapping("/state")
    public DrawQueryService.TeamState state(@PathVariable String token) {
        Resolved resolved = resolve(token);
        return queryService.teamState(resolved.draw(), resolved.batchId());
    }

    @PostMapping("/ready")
    public DrawQueryService.TeamState markReady(@PathVariable String token) {
        Resolved resolved = resolve(token);
        lifecycleService.setAttendance(resolved.draw().getDrawCode(), resolved.batchId(),
                AttendanceStatus.READY, "team:" + resolved.batchId());
        return queryService.teamState(resolved.draw(), resolved.batchId());
    }

    /**
     * Releases this team's own result. Idempotent — a double-tapped SPIN, a retried request or a reload
     * mid-spin all return the same colour, the same timestamp and the same method, and none of them is
     * an error.
     *
     * {@code firstReveal: false} is the client's signal to replay the animation rather than announce a
     * new result.
     */
    @PostMapping("/reveal")
    public DrawRevealService.RevealedResult reveal(@PathVariable String token) {
        Resolved resolved = resolve(token);
        return revealService.release(resolved.draw().getId(), resolved.batchId(),
                RevealMethod.LIVE_SPIN, true);
    }

    /** Publishes this team's result to the projector, once the animation has finished. */
    @PostMapping("/reveal/complete")
    public DrawQueryService.TeamState completeReveal(@PathVariable String token) {
        Resolved resolved = resolve(token);
        revealService.publish(resolved.draw().getId(), resolved.batchId());
        return queryService.teamState(resolved.draw(), resolved.batchId());
    }

    private record Resolved(DrawEntity draw, Long batchId) {
    }

    private Resolved resolve(String token) {
        TeamSessionEntity session = tokenService.resolve(token);
        DrawEntity draw = drawRepository.findById(session.getDrawId())
                .orElseThrow(() -> ApiException.notFound("DRAW_NOT_FOUND", "No such draw."));
        return new Resolved(draw, session.getBatchId());
    }
}
