package com.rcc.jerseydraw.committeetest;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * COMMITTEE_TEST_ONLY — see this package's README for how to remove it.
 *
 * One route: run the production allocation engine and hand back the result without storing it.
 *
 * <h2>Why it sits on its own path</h2>
 *
 * {@code /api/admin/fairness-test/...} rather than another verb under {@code /api/admin/draws/{code}}. A
 * temporary feature should be removable by deleting a directory and a route, not by editing the controller
 * that governs the official ceremony — and a reviewer reading the official controller should not have to
 * work out which of its endpoints are real.
 *
 * It requires the administrator credential like every other admin route: this is not secret, but it reads
 * the batch and colour lists, and unauthenticated strangers have no business running anything.
 *
 * <h2>What it is not</h2>
 *
 * It is not a draw. It writes nothing, mints no commitment, broadcasts no event and returns
 * {@code official: false}. It is also not a way to see the official allocation — it produces a brand new
 * random mapping each time and never reads {@code draw_allocations}, so a run during a live ceremony tells
 * the caller nothing whatsoever about what any batch is actually going to get.
 */
@RestController
@RequestMapping("/api/admin/fairness-test")
public class FairnessTestController {

    private final FairnessTestService fairnessTestService;

    public FairnessTestController(FairnessTestService fairnessTestService) {
        this.fairnessTestService = fairnessTestService;
    }

    /**
     * POST, not GET, because it consumes entropy and returns something different every time — a response
     * no cache or proxy should ever be free to replay.
     */
    @PostMapping("/draws/{drawCode}")
    public FairnessTestResult run(@PathVariable String drawCode) {
        return fairnessTestService.run(drawCode);
    }
}
