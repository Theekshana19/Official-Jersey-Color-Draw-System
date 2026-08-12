# COMMITTEE_TEST_ONLY — the fairness test

Temporary feature. Everything in this package exists so the committee can watch the **production
allocation engine** shuffle twenty colours, as many times as they like, before the official ceremony —
without touching the official draw.

## Remove before the event

Delete, in this order:

1. `backend/draw-app/src/main/java/com/rcc/jerseydraw/committeetest/` — this whole directory
   (controller, service, DTOs, this file).
2. `backend/draw-app/src/test/java/com/rcc/jerseydraw/FairnessTestSafetyTest.java`
3. `frontend/src/pages/admin/AdminFairnessTest.tsx` and `AdminFairnessTest.test.tsx`
4. The `fairness-test` route in `frontend/src/app/AppRouter.tsx`
5. The committee-test card in `frontend/src/pages/admin/AdminDashboard.tsx` (search
   `COMMITTEE_TEST_ONLY`)
6. `runFairnessTest` from `frontend/src/services/contracts/DrawService.ts`,
   `ApiDrawService.ts`, `MockDrawService.ts` and `ApiDrawService.test.ts`
7. The `.fairness*` block in `frontend/src/styles/*.css` (search `COMMITTEE_TEST_ONLY`)

`grep -rn COMMITTEE_TEST_ONLY` from the repository root finds every one of them.

## Do NOT remove or change

`draw-core`'s `DrawAllocationEngine`, `DrawRules`, or anything else under `draw-core`. This feature
**calls** the frozen engine; it does not own it, extend it, or configure it. The engine stays exactly
where it is, behind official LOCK & START. The point of the exercise is that the committee verifies the
same code that runs the real draw — so if the engine were removed or altered along with this feature,
the exercise would have proved nothing.

## What makes it safe

`FairnessTestService` injects the allocation engine, two read-only repositories and nothing else. It has
no access to `DrawAllocationRepository`, `DrawParticipantRepository`, `AuditService`,
`CommitmentService` or `DrawEventPublisher` — so there is no code path from here that could write an
allocation, alter a draw, mint a commitment or broadcast an event, whatever a future edit did to the
method bodies. `FairnessTestSafetyTest` snapshots every ceremony table before and after repeated runs
and asserts they are byte-identical, including after a real lock.
