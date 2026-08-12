package com.rcc.jerseydraw.draw.api;

import com.rcc.draw.draw.domain.AttendanceStatus;
import com.rcc.draw.draw.domain.ParticipationStatus;
import com.rcc.jerseydraw.audit.AuditService;
import com.rcc.jerseydraw.batch.BatchEntity;
import com.rcc.jerseydraw.batch.BatchRepository;
import com.rcc.jerseydraw.draw.application.DrawLifecycleService;
import com.rcc.jerseydraw.draw.application.DrawLockService;
import com.rcc.jerseydraw.draw.application.DrawQueryService;
import com.rcc.jerseydraw.draw.application.DrawRevealService;
import com.rcc.jerseydraw.draw.application.DrawValidationService;
import com.rcc.jerseydraw.draw.domain.RevealMethod;
import com.rcc.jerseydraw.draw.persistence.DrawEntity;
import com.rcc.jerseydraw.event.EventRepository;
import com.rcc.jerseydraw.live.DrawEventBroadcaster;
import com.rcc.jerseydraw.live.DrawEventPublisher;
import com.rcc.jerseydraw.live.DrawEventRepository;
import com.rcc.jerseydraw.live.DrawEventType;
import com.rcc.jerseydraw.live.DrawLiveEvent;
import com.rcc.jerseydraw.security.TeamTokenService;
import com.rcc.jerseydraw.shared.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * The committee's control surface. Every operation that can change the state of a draw lives here and
 * requires the administrator credential.
 *
 * Two things are worth noticing about what is missing. There is no endpoint that returns an allocation
 * — {@link DrawQueryService#adminOverview} cannot produce one, so an administrator cannot look up a
 * sealed result through this API at all. And there is no reshuffle, regenerate, swap or reset: those
 * are not disabled or permission-gated, they simply do not exist as routes, service methods or domain
 * actions.
 */
@RestController
@RequestMapping("/api/admin/draws")
public class AdminDrawController {

    public record CreateDrawRequest(
            @NotBlank String eventCode,
            @NotBlank @Size(max = 40) String drawCode) {
    }

    public record AttendanceRequest(@NotNull AttendanceStatus attendanceStatus) {
    }

    public record EligibilityRequest(@NotNull ParticipationStatus eligibilityStatus) {
    }

    public record CancelRequest(@NotBlank @Size(max = 500) String reason) {
    }

    public record IssuedTokenResponse(Long batchId, String token, String drawPath) {
    }

    public record AuditEntryResponse(
            Long id, String eventType, String actorType, String actorId,
            String entityType, Long entityId, String payloadJson, Instant createdAt) {
    }

    private final DrawLifecycleService lifecycleService;
    private final DrawLockService lockService;
    private final DrawQueryService queryService;
    private final DrawRevealService revealService;
    private final DrawValidationService validationService;
    private final TeamTokenService tokenService;
    private final EventRepository eventRepository;
    private final AuditService auditService;
    private final DrawEventRepository liveEventRepository;
    private final DrawEventBroadcaster broadcaster;
    private final DrawEventPublisher eventPublisher;
    private final BatchRepository batchRepository;

    public AdminDrawController(DrawLifecycleService lifecycleService,
                              DrawLockService lockService,
                              DrawQueryService queryService,
                              DrawRevealService revealService,
                              DrawValidationService validationService,
                              TeamTokenService tokenService,
                              EventRepository eventRepository,
                              AuditService auditService,
                              DrawEventRepository liveEventRepository,
                              DrawEventBroadcaster broadcaster,
                              DrawEventPublisher eventPublisher,
                              BatchRepository batchRepository) {
        this.lifecycleService = lifecycleService;
        this.lockService = lockService;
        this.queryService = queryService;
        this.revealService = revealService;
        this.validationService = validationService;
        this.tokenService = tokenService;
        this.eventRepository = eventRepository;
        this.auditService = auditService;
        this.liveEventRepository = liveEventRepository;
        this.broadcaster = broadcaster;
        this.eventPublisher = eventPublisher;
        this.batchRepository = batchRepository;
    }

    @PostMapping
    public DrawQueryService.AdminOverview create(@Valid @RequestBody CreateDrawRequest request,
                                                 Principal principal) {
        Long eventId = eventRepository.findByEventCode(request.eventCode())
                .orElseThrow(() -> ApiException.notFound("EVENT_NOT_FOUND",
                        "No event " + request.eventCode() + "."))
                .getId();
        DrawEntity draw = lifecycleService.createDraw(eventId, request.drawCode(), actor(principal));
        return queryService.adminOverview(draw);
    }

    @GetMapping("/{drawCode}")
    public DrawQueryService.AdminOverview overview(@PathVariable String drawCode) {
        return queryService.adminOverview(lifecycleService.requireDraw(drawCode));
    }

    @GetMapping("/{drawCode}/validation")
    public DrawValidationService.ValidationReport validation(@PathVariable String drawCode) {
        return validationService.validate(lifecycleService.requireDraw(drawCode));
    }

    @PostMapping("/{drawCode}/ready")
    public DrawQueryService.AdminOverview markReady(@PathVariable String drawCode, Principal principal) {
        lifecycleService.markReadyForDraw(drawCode, actor(principal));
        return overview(drawCode);
    }

    @PostMapping("/{drawCode}/draft")
    public DrawQueryService.AdminOverview returnToDraft(@PathVariable String drawCode, Principal principal) {
        lifecycleService.returnToDraft(drawCode, actor(principal));
        return overview(drawCode);
    }

    /**
     * The official randomisation moment.
     *
     * Idempotent: a retry, a double-clicked button or a second administrator pressing it at the same
     * moment all return the original result. The response carries counts and the commitment, never a
     * colour.
     */
    @PostMapping("/{drawCode}/lock")
    public DrawLockService.LockOutcome lock(@PathVariable String drawCode, Principal principal) {
        return lockService.lockOfficialDraw(drawCode, actor(principal));
    }

    @PostMapping("/{drawCode}/open-ceremony")
    public DrawQueryService.AdminOverview openCeremony(@PathVariable String drawCode, Principal principal) {
        lifecycleService.openCeremony(drawCode, actor(principal));
        return overview(drawCode);
    }

    @PostMapping("/{drawCode}/complete")
    public DrawQueryService.AdminOverview complete(@PathVariable String drawCode, Principal principal) {
        lifecycleService.completeDraw(drawCode, actor(principal));
        return overview(drawCode);
    }

    @PostMapping("/{drawCode}/cancel")
    public DrawQueryService.AdminOverview cancel(@PathVariable String drawCode,
                                                 @Valid @RequestBody CancelRequest request,
                                                 Principal principal) {
        lifecycleService.cancelDraw(drawCode, request.reason(), actor(principal));
        return overview(drawCode);
    }

    @PutMapping("/{drawCode}/participants/{batchId}/attendance")
    public DrawQueryService.AdminOverview setAttendance(@PathVariable String drawCode,
                                                        @PathVariable Long batchId,
                                                        @Valid @RequestBody AttendanceRequest request,
                                                        Principal principal) {
        lifecycleService.setAttendance(drawCode, batchId, request.attendanceStatus(), actor(principal));
        return overview(drawCode);
    }

    @PutMapping("/{drawCode}/participants/{batchId}/eligibility")
    public DrawQueryService.AdminOverview setEligibility(@PathVariable String drawCode,
                                                         @PathVariable Long batchId,
                                                         @Valid @RequestBody EligibilityRequest request,
                                                         Principal principal) {
        lifecycleService.setEligibility(drawCode, batchId, request.eligibilityStatus(), actor(principal));
        return overview(drawCode);
    }

    /**
     * Releases a batch's allocated colour for the host ceremony console (or a failed phone).
     *
     * Same two-phase shape as the team endpoints: this call moves the batch to {@code REVEALING} and
     * returns the colour so the wheel can land on it. Publishing to the projector happens only on
     * {@link #completeRevealOnBehalf}, after the spin animation finishes — otherwise the shared live
     * screen would spoil the result before the wheel stops.
     *
     * The method recorded depends on attendance: present but stuck → {@code ADMIN_ON_BEHALF}, never
     * arrived → {@code AUTO_REVEAL}. Never invents a colour; never overwrites {@code LIVE_SPIN}.
     */
    @PostMapping("/{drawCode}/participants/{batchId}/reveal")
    public DrawRevealService.RevealedResult revealOnBehalf(@PathVariable String drawCode,
                                                           @PathVariable Long batchId,
                                                           Principal principal) {
        DrawEntity draw = lifecycleService.requireDraw(drawCode);
        DrawQueryService.AdminOverview overview = queryService.adminOverview(draw);
        RevealMethod method = overview.participants().stream()
                .filter(participant -> participant.batchId().equals(batchId))
                .findFirst()
                .map(participant -> participant.attendanceStatus() == AttendanceStatus.READY
                        ? RevealMethod.ADMIN_ON_BEHALF
                        : RevealMethod.AUTO_REVEAL)
                .orElseThrow(() -> ApiException.notFound("NOT_A_PARTICIPANT",
                        "This batch is not a participant in this draw."));

        return revealService.release(draw.getId(), batchId, method, false);
    }

    /**
     * Publishes a released result to the projector once the ceremony spin animation has finished.
     */
    @PostMapping("/{drawCode}/participants/{batchId}/reveal/complete")
    public DrawQueryService.AdminOverview completeRevealOnBehalf(@PathVariable String drawCode,
                                                                  @PathVariable Long batchId,
                                                                  Principal principal) {
        DrawEntity draw = lifecycleService.requireDraw(drawCode);
        revealService.publish(draw.getId(), batchId);
        return queryService.adminOverview(draw);
    }

    /**
     * Issues, or re-issues, a team's access token.
     *
     * The plaintext is in this response and nowhere else — only its hash is stored. Re-issuing
     * invalidates any link printed earlier, which is the recovery path when a phone is lost or a link
     * leaks.
     *
     * Transactional so {@link DrawEventPublisher}'s {@code MANDATORY} propagation can record
     * {@code TEAM_LINK_ISSUED} in the same commit as the token hash.
     */
    @PostMapping("/{drawCode}/participants/{batchId}/issue-token")
    @Transactional
    public IssuedTokenResponse issueToken(@PathVariable String drawCode,
                                          @PathVariable Long batchId,
                                          Principal principal) {
        DrawEntity draw = lifecycleService.requireDraw(drawCode);
        BatchEntity batch = batchRepository.findById(batchId)
                .orElseThrow(() -> ApiException.notFound("BATCH_NOT_FOUND", "No such batch."));
        TeamTokenService.IssuedToken issued = tokenService.issue(draw.getId(), batchId);
        eventPublisher.publish(draw.getId(), draw.getDrawCode(), DrawEventType.TEAM_LINK_ISSUED,
                new DrawLiveEvent.TeamLinkIssuedPayload(
                        batch.getId(), batch.getDisplayName(), batch.badgeInitials()));
        return new IssuedTokenResponse(batchId, issued.token(), "/draw/" + issued.token());
    }

    /**
     * The live event log, for diagnosis.
     *
     * Admin-only and not part of any client's state reconstruction: clients resync from the REST snapshot,
     * never by replaying history. This exists so that "what did the server broadcast, in what order, and
     * when" is answerable after the ceremony.
     */
    @GetMapping("/{drawCode}/events")
    public List<LiveEventResponse> events(@PathVariable String drawCode,
                                          @RequestParam(defaultValue = "0") long since) {
        DrawEntity draw = lifecycleService.requireDraw(drawCode);
        return liveEventRepository
                .findByDrawIdAndSequenceNumberGreaterThanOrderBySequenceNumberAsc(draw.getId(), since)
                .stream()
                .map(event -> new LiveEventResponse(event.getSequenceNumber(), event.getEventId(),
                        event.getEventType().name(), event.getPayloadJson(), event.getOccurredAt()))
                .toList();
    }

    public record LiveEventResponse(
            long sequenceNumber, String eventId, String eventType,
            String payloadJson, Instant occurredAt) {
    }

    /** How many live clients are currently attached, so the operator can see the room is connected. */
    @GetMapping("/{drawCode}/live-clients")
    public Map<String, Object> liveClients(@PathVariable String drawCode) {
        return Map.of("drawCode", drawCode, "connected", broadcaster.connectionCount(drawCode));
    }

    @GetMapping("/{drawCode}/audit")
    public List<AuditEntryResponse> audit(@PathVariable String drawCode) {
        DrawEntity draw = lifecycleService.requireDraw(drawCode);
        return auditService.forDraw(draw.getId()).stream()
                .map(entry -> new AuditEntryResponse(entry.getId(), entry.getEventType(),
                        entry.getActorType(), entry.getActorId(), entry.getEntityType(),
                        entry.getEntityId(), entry.getPayloadJson(), entry.getCreatedAt()))
                .toList();
    }

    private static String actor(Principal principal) {
        return principal == null ? "unknown" : principal.getName();
    }
}
