package com.rcc.jerseydraw.batch;

import com.rcc.draw.draw.domain.ParticipationStatus;
import com.rcc.jerseydraw.draw.application.CategoryRoundService;
import com.rcc.jerseydraw.draw.domain.DrawCategory;
import com.rcc.jerseydraw.event.EventLookup;
import com.rcc.jerseydraw.shared.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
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

import java.util.List;

/**
 * Batch setup. Nothing here can change once a draw is locked — the allocation was made against this
 * exact list, so editing it afterwards would make the published commitment describe a draw that never
 * happened.
 */
@RestController
@RequestMapping("/api/admin/batches")
public class BatchAdminController {

    public record CategoryRequest(@NotNull DrawCategory drawCategory) {
    }

    /** Bounds arrive from the caller. The server holds no year rule of its own. */
    public record CategoryRangeRequest(
            @Min(1950) @Max(2100) int fromYear,
            @Min(1950) @Max(2100) int toYear,
            @NotNull DrawCategory drawCategory) {
    }

    public record CategoryBulkResponse(
            DrawCategory drawCategory, int fromYear, int toYear, int batchesChanged) {
    }

    public record BatchRequest(
            @Min(1950) @Max(2100) int batchYear,
            @NotBlank @Size(max = 80) String displayName,
            @Size(max = 120) String teamLeaderName,
            @Size(max = 400) String badgeUrl) {
    }

    public record BatchResponse(
            Long id,
            int batchYear,
            String displayName,
            String badgeInitials,
            String badgeUrl,
            String teamLeaderName,
            ParticipationStatus eligibilityStatus,
            /** Null until the committee categorises this batch, which validation refuses to lock over. */
            DrawCategory drawCategory,
            boolean active) {

        static BatchResponse of(BatchEntity batch) {
            return new BatchResponse(batch.getId(), batch.getBatchYear(), batch.getDisplayName(),
                    batch.badgeInitials(), batch.getBadgeUrl(), batch.getTeamLeaderName(),
                    batch.getEligibilityStatus(), batch.getDrawCategory(), batch.isActive());
        }
    }

    private final BatchRepository repository;
    private final EventLookup eventLookup;
    private final BatchSetupGuard setupGuard;
    private final CategoryRoundService categoryRoundService;

    public BatchAdminController(BatchRepository repository, EventLookup eventLookup,
                               BatchSetupGuard setupGuard,
                               CategoryRoundService categoryRoundService) {
        this.repository = repository;
        this.eventLookup = eventLookup;
        this.setupGuard = setupGuard;
        this.categoryRoundService = categoryRoundService;
    }

    @GetMapping
    public List<BatchResponse> list(@RequestParam(required = false) String eventCode,
                                    @RequestParam(defaultValue = "false") boolean includeInactive) {
        Long eventId = eventLookup.resolve(eventCode).getId();
        List<BatchEntity> batches = includeInactive
                ? repository.findByEventIdOrderByBatchYearAsc(eventId)
                : repository.findByEventIdAndActiveTrueOrderByBatchYearAsc(eventId);
        return batches.stream().map(BatchResponse::of).toList();
    }

    @PostMapping
    public BatchResponse create(@RequestParam(required = false) String eventCode,
                                @Valid @RequestBody BatchRequest request) {
        Long eventId = eventLookup.resolve(eventCode).getId();
        setupGuard.assertEditable(eventId);

        repository.findByEventIdAndBatchYear(eventId, request.batchYear()).ifPresent(existing -> {
            throw ApiException.conflict("BATCH_EXISTS",
                    "Batch " + request.batchYear() + " already exists for this event.");
        });

        BatchEntity batch = new BatchEntity(eventId, request.batchYear(), request.displayName(),
                request.teamLeaderName());
        if (request.badgeUrl() != null) {
            batch.update(request.batchYear(), request.displayName(), request.teamLeaderName(),
                    request.badgeUrl());
        }
        return BatchResponse.of(repository.save(batch));
    }

    @PutMapping("/{batchId}")
    public BatchResponse update(@PathVariable Long batchId, @Valid @RequestBody BatchRequest request) {
        BatchEntity batch = repository.findById(batchId)
                .orElseThrow(() -> ApiException.notFound("BATCH_NOT_FOUND", "No such batch."));
        setupGuard.assertEditable(batch.getEventId());

        batch.update(request.batchYear(), request.displayName(), request.teamLeaderName(),
                request.badgeUrl());
        return BatchResponse.of(repository.save(batch));
    }

    /**
     * Soft-deactivates a batch so it no longer appears in ceremony / allocation.
     * Allowed whenever setup is editable (no LOCKED/LIVE round).
     */
    @PostMapping("/{batchId}/deactivate")
    public BatchResponse deactivate(@PathVariable Long batchId) {
        BatchEntity batch = repository.findById(batchId)
                .orElseThrow(() -> ApiException.notFound("BATCH_NOT_FOUND", "No such batch."));
        setupGuard.assertEditable(batch.getEventId());
        batch.deactivate();
        return BatchResponse.of(repository.save(batch));
    }

    @PostMapping("/{batchId}/reactivate")
    public BatchResponse reactivate(@PathVariable Long batchId) {
        BatchEntity batch = repository.findById(batchId)
                .orElseThrow(() -> ApiException.notFound("BATCH_NOT_FOUND", "No such batch."));
        setupGuard.assertEditable(batch.getEventId());
        batch.reactivate();
        return BatchResponse.of(repository.save(batch));
    }

    /**
     * Ensures every year from {@code fromYear} to {@code toYear} exists as an active batch.
     * Existing years are left alone; new ones get "{year} A/L" and optional category by midpoint rule
     * only when {@code seniorThroughYear} is provided (convenience — not a permanent server rule).
     */
    public record EnsureYearsRequest(
            @Min(1950) @Max(2100) int fromYear,
            @Min(1950) @Max(2100) int toYear,
            /** Inclusive upper bound for Senior when auto-categorising new rows; null = leave uncategorised. */
            Integer seniorThroughYear) {
    }

    public record EnsureYearsResponse(int created, int alreadyPresent) {
    }

    @PostMapping("/ensure-years")
    @Transactional
    public EnsureYearsResponse ensureYears(@RequestParam(required = false) String eventCode,
                                           @Valid @RequestBody EnsureYearsRequest request) {
        Long eventId = eventLookup.resolve(eventCode).getId();
        setupGuard.assertEditable(eventId);
        if (request.fromYear() > request.toYear()) {
            throw ApiException.badRequest("INVALID_RANGE", "fromYear must not be after toYear.");
        }

        int created = 0;
        int present = 0;
        for (int year = request.fromYear(); year <= request.toYear(); year++) {
            var existing = repository.findByEventIdAndBatchYear(eventId, year);
            if (existing.isPresent()) {
                present++;
                BatchEntity batch = existing.get();
                if (!batch.isActive()) {
                    batch.reactivate();
                    repository.save(batch);
                }
                continue;
            }
            BatchEntity batch = new BatchEntity(eventId, year, year + " A/L", null);
            if (request.seniorThroughYear() != null) {
                batch.changeDrawCategory(year <= request.seniorThroughYear()
                        ? DrawCategory.SENIOR
                        : DrawCategory.JUNIOR);
            }
            repository.save(batch);
            created++;
        }
        return new EnsureYearsResponse(created, present);
    }

    // ------------------------------------------------------------------ category membership

    /**
     * Moves one batch between the Senior and Junior rounds.
     *
     * Separate from {@link #update} on purpose. Editing a batch's name is frozen the moment any round is
     * locked, but category membership has a finer rule: after Senior locks, a Junior batch can still be
     * moved, because nothing committed depends on it yet. Sharing an endpoint would mean sharing the
     * coarser guard and losing that.
     *
     * Refused with 409 {@code CATEGORY_LOCKED} once the round on either side of the move holds
     * allocations. See {@link CategoryRoundService#assertCategoryChangeAllowed}.
     */
    @PutMapping("/{batchId}/category")
    public BatchResponse setCategory(@PathVariable Long batchId,
                                     @Valid @RequestBody CategoryRequest request) {
        BatchEntity batch = repository.findById(batchId)
                .orElseThrow(() -> ApiException.notFound("BATCH_NOT_FOUND", "No such batch."));

        categoryRoundService.assertCategoryChangeAllowed(batch, request.drawCategory());
        batch.changeDrawCategory(request.drawCategory());
        return BatchResponse.of(repository.save(batch));
    }

    /**
     * Applies a category to every batch in a year range.
     *
     * Convenience only. The committee's current split — 1992-2008 Senior, 2009-2025 Junior — reaches the
     * system through two buttons that call this with those bounds, and the bounds arrive in the request
     * rather than living in the server. Nothing here, or anywhere else in the backend, decides a category
     * from a year on its own: what is stored per batch is the whole truth.
     *
     * Every batch in the range goes through the same freeze check as a single edit, and the whole request
     * is one transaction — so a range that includes one frozen batch changes nothing at all rather than
     * applying half of what was asked.
     */
    @PostMapping("/categories")
    @Transactional
    public CategoryBulkResponse setCategoryRange(@RequestParam(required = false) String eventCode,
                                                @Valid @RequestBody CategoryRangeRequest request) {
        Long eventId = eventLookup.resolve(eventCode).getId();
        if (request.fromYear() > request.toYear()) {
            throw ApiException.badRequest("INVALID_RANGE",
                    "fromYear must not be after toYear.");
        }

        List<BatchEntity> inRange = repository.findByEventIdAndActiveTrueOrderByBatchYearAsc(eventId).stream()
                .filter(batch -> batch.getBatchYear() >= request.fromYear()
                        && batch.getBatchYear() <= request.toYear())
                .toList();

        for (BatchEntity batch : inRange) {
            categoryRoundService.assertCategoryChangeAllowed(batch, request.drawCategory());
        }
        inRange.forEach(batch -> batch.changeDrawCategory(request.drawCategory()));
        repository.saveAll(inRange);

        return new CategoryBulkResponse(request.drawCategory(), request.fromYear(), request.toYear(),
                inRange.size());
    }
}
