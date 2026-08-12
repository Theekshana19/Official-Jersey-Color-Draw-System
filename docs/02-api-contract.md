# Phase 0 — API Contract (REST + WebSocket)

The contract the frontend's `DrawService` interface is written against, so `MockDrawService`
can be swapped for `ApiDrawService` without touching a component. Built in Phase 3–5;
frozen here in Phase 0.

Base path `/api`. JSON, UTF-8. Timestamps ISO-8601 UTC with millisecond precision and `Z`.

---

## 1. Authentication

| Caller | Mechanism |
|---|---|
| Admin | session cookie after login; all `/api/admin/**` requires it |
| Team leader | opaque bearer token from the batch's QR link, `/draw/{token}` |
| Public projector | no auth; read-only, aggregate and revealed data only |

Team tokens are ≥32 bytes of `SecureRandom`, base64url, opaque, non-sequential, and stored
only as a hash. A token identifies one batch in one draw.

---

## 2. Shared types

```ts
type ParticipationStatus = 'ELIGIBLE' | 'WITHDRAWN' | 'DISQUALIFIED';
type AttendanceStatus    = 'READY' | 'NOT_READY' | 'ABSENT';
type DrawStatus = 'DRAFT' | 'READY_FOR_DRAW' | 'LOCKED' | 'LIVE' | 'COMPLETED' | 'CANCELLED';
type RevealMethod = 'LIVE_SPIN' | 'ADMIN_ON_BEHALF' | 'AUTO_REVEAL';

interface JerseyColourDto {
  id: number;
  colourNumber: number;      // 1..N, drives the wheel segment index
  name: string;
  primaryHex: string;
  secondaryHex: string;
  accentHex: string;
  frontImageUrl: string | null;
  backImageUrl: string | null;
}

interface BatchDto {
  id: number;
  batchYear: number;
  displayName: string;
  badgeImageUrl: string | null;
  participationStatus: ParticipationStatus;
  teamLeaderName: string | null;
}
```

---

## 3. Admin — setup

```
GET    /api/admin/batches
POST   /api/admin/batches
PUT    /api/admin/batches/{id}
POST   /api/admin/batches/{id}/badge          multipart
GET    /api/admin/colours
POST   /api/admin/colours
PUT    /api/admin/colours/{id}
POST   /api/admin/colours/{id}/design         multipart, front + back
```

Mutations are rejected with `409 DRAW_IN_PROGRESS` when a draw for the event is `LOCKED` or
`LIVE`. Because participants are snapshotted at lock (`DrawParticipant`), edits after a
completed draw cannot retroactively change history.

---

## 4. Admin — draw lifecycle

### `GET /api/admin/draws/{drawId}/validation`

```json
{
  "eligibleBatchCount": 20,
  "activeColourCount": 20,
  "allocatableCount": 20,
  "unusedColourCount": 0,
  "rules": [
    { "id": "V-1", "label": "At least one eligible batch",        "passed": true },
    { "id": "V-2", "label": "Eligible batches ≤ active colours",  "passed": true },
    { "id": "V-3", "label": "Every eligible batch has a badge",   "passed": true },
    { "id": "V-4", "label": "Colour numbers unique",              "passed": true },
    { "id": "V-5", "label": "Colour hex values valid",            "passed": true },
    { "id": "V-6", "label": "Every colour has jersey artwork",    "passed": true },
    { "id": "V-7", "label": "No other draw in progress",          "passed": true }
  ],
  "canLock": true
}
```

`unusedColourCount > 0` is a normal, lockable state and must be shown plainly in the
confirmation dialog rather than treated as an error.

### `POST /api/admin/draws/{drawId}/lock`

The official randomisation moment. Single transaction: re-check `V-*`, snapshot participants,
run `DrawAllocationEngine`, persist allocations, build and store the commitment, set
`status = LOCKED`, write audit records.

```json
// 200
{
  "drawId": "RCC-2026-001",
  "status": "LOCKED",
  "lockedAt": "2026-08-10T18:00:03.412Z",
  "algorithm": "RCC_SECURE_SHUFFLE_V1",
  "allocatedCount": 20,
  "unusedColourCount": 0,
  "commitmentHash": "…64 hex…",
  "commitmentDisplay": "8E91C4A7…73BD"
}
```

Idempotent by `Idempotency-Key` header: a retried lock returns the original result rather
than allocating twice. Errors: `409 VALIDATION_FAILED`, `409 ALREADY_LOCKED`.

**The response contains no colours.** Not for admins either (`INV-8`).

```
POST /api/admin/draws/{drawId}/open-ceremony    LOCKED → LIVE
POST /api/admin/draws/{drawId}/cancel           { reason }  → CANCELLED
```

There is no endpoint to reshuffle, regenerate, swap, reassign, or delete an allocation. Not
disabled — absent.

### `GET /api/admin/draws/{drawId}/state`

```json
{
  "drawId": "RCC-2026-001",
  "status": "LIVE",
  "allocatedCount": 20,
  "revealedCount": 8,
  "pendingCount": 12,
  "commitmentHash": "…",
  "readiness": { "ready": 17, "notReady": 2, "absent": 1 },
  "participants": [
    { "batchId": 12, "displayName": "2016 A/L", "attendanceStatus": "READY", "revealed": false }
  ]
}
```

Per-participant entries carry `revealed` but **never `colourId` while `revealed` is false**.

### `PUT /api/admin/draws/{drawId}/participants/{batchId}/attendance`

`{ "attendanceStatus": "READY" }` — the late-leader path. Unlocks that team's reveal. Creates
nothing; their allocation has existed since lock.

### `POST /api/admin/draws/{drawId}/participants/{batchId}/transfer-device`

Supersedes the active `TeamSession` (`INV-10`) when a leader's phone dies. Teams can also
self-recover by rescanning their physical QR, which proves possession; this endpoint is the
admin backstop so the admin is not a bottleneck.

---

## 5. Reveal

One endpoint, three callers, idempotent (`INV-7`).

### `POST /api/draws/{drawId}/reveals`

Team token → `LIVE_SPIN` for its own batch. Admin → `ADMIN_ON_BEHALF` or `AUTO_REVEAL` for any
batch.

```json
// request
{ "batchId": 12, "method": "LIVE_SPIN" }
```

```json
// 200 — first call
{
  "batchId": 12,
  "displayName": "2016 A/L",
  "colour": {
    "id": 7, "colourNumber": 7, "name": "Purple",
    "primaryHex": "#6A1B9A", "secondaryHex": "#111111", "accentHex": "#FFFFFF",
    "frontImageUrl": "/media/jersey/07-front.png",
    "backImageUrl":  "/media/jersey/07-back.png"
  },
  "firstReveal": true,
  "revealedAt": "2026-08-10T18:12:44.108Z",
  "method": "LIVE_SPIN"
}
```

A second call — reconnect, refresh, replay — returns the **same body** with
`"firstReveal": false`, the original `revealedAt`, and the original `method`. Not `409`. Not
`410`. The frontend renders `firstReveal: false` as **REPLAY REVEAL**: the full wheel and
jersey animation run again against an unchanged result.

`colourNumber` is what the wheel animates to. The client computes the landing angle from it.
The client never chooses it.

Errors: `403` wrong batch for token, `409 DRAW_NOT_LIVE`, `409 TEAM_NOT_READY` (attendance is
`NOT_READY`/`ABSENT` and caller is not admin).

---

## 6. Team leader

### `GET /api/team/{token}/state`

The single call the team screen polls/subscribes to. Its shape is what makes reconnection
safe: a client that has lost all local state learns everything from one response.

```json
{
  "batch": { "id": 12, "displayName": "2016 A/L", "badgeImageUrl": "/media/badge/2016.png" },
  "drawId": "RCC-2026-001",
  "drawStatus": "LIVE",
  "attendanceStatus": "READY",
  "canReveal": true,
  "revealed": false,
  "colour": null,
  "sessionConflict": false,
  "wheelColours": [ /* JerseyColourDto[], all colours in colourNumber order */ ]
}
```

- `drawStatus` before `LIVE` → waiting screen; `colour` is `null` and absent from the payload.
- `revealed: true` → `colour` is populated and the screen offers **REPLAY REVEAL**.
- `sessionConflict: true` → another device holds this batch (`INV-10`).
- `wheelColours` is the full colour set so the wheel can be built before the reveal. Shipping
  every colour leaks nothing: the wheel face shows all twenty to everyone by design.

```
POST /api/team/{token}/ready       → attendanceStatus = READY
POST /api/team/{token}/heartbeat   → keeps the session active
```

---

## 7. Public projector

```
GET /api/public/draws/{drawId}/live
```

```json
{
  "eventName": "RCC Legends Cricket League 2026",
  "drawId": "RCC-2026-001",
  "status": "LIVE",
  "commitmentDisplay": "8E91C4A7…73BD",
  "lockedAt": "2026-08-10T18:00:03.412Z",
  "totalCount": 20,
  "revealedCount": 8,
  "readiness": { "ready": 17, "notReady": 2, "absent": 1 },
  "revealed": [
    { "batchId": 12, "displayName": "2016 A/L", "badgeImageUrl": "…",
      "colour": { "colourNumber": 7, "name": "Purple", "primaryHex": "#6A1B9A" },
      "revealedAt": "2026-08-10T18:12:44.108Z", "method": "LIVE_SPIN" }
  ]
}
```

Contains revealed entries only. The projector is a public surface; an unrevealed colour must
not be one deliberate `curl` away.

```
GET /api/public/draws/{drawId}/verification
```

`404` until `COMPLETED`, then the full verification package from
[`01-verification.md`](01-verification.md) §5 including the nonce.

---

## 8. WebSocket

STOMP over SockJS at `/ws`. Read-only broadcast; all state changes go through REST so they
stay transactional and auditable.

| Topic | Payload |
|---|---|
| `/topic/draw/{drawId}/state` | status changes, `revealedCount`, `commitmentDisplay` on lock |
| `/topic/draw/{drawId}/reveals` | one message per first reveal: batch, badge, colour, method |
| `/topic/draw/{drawId}/readiness` | attendance changes |
| `/user/queue/team` | per-session: `sessionConflict`, attendance unlock |

Replays do **not** broadcast to `/reveals` — the projector's results wall must not re-animate a
card because a leader watched their jersey again.

Every client treats WebSocket as an accelerator, never as the source of truth: on connect and
on reconnect it re-fetches the REST state above. A dropped socket must degrade to polling, not
to a stalled ceremony.

---

## 9. Errors

```json
{ "code": "TEAM_NOT_READY", "message": "…", "timestamp": "…", "drawId": "RCC-2026-001" }
```

`code` is a stable machine-readable enum; `message` is for humans and may change.

---

## 10. Frontend service seam

```ts
export interface DrawService {
  getTeamState(token: string): Promise<TeamState>;
  markReady(token: string): Promise<void>;
  reveal(drawId: string, batchId: number, method: RevealMethod): Promise<RevealResult>;
  getAdminDrawState(drawId: string): Promise<AdminDrawState>;
  getValidation(drawId: string): Promise<ValidationReport>;
  lockDraw(drawId: string, idempotencyKey: string): Promise<LockResult>;
  openCeremony(drawId: string): Promise<void>;
  setAttendance(drawId: string, batchId: number, s: AttendanceStatus): Promise<void>;
  getPublicLive(drawId: string): Promise<PublicLiveState>;
  getVerification(drawId: string): Promise<VerificationPackage>;
}
```

`MockDrawService` implements this over in-memory data for Phase 2, including a fake shuffle at
lock time, so the ceremony can be rehearsed end-to-end before a backend exists. The mock's
shuffle is **presentation scaffolding only** — the authoritative engine is
`DrawAllocationEngine` in Java, and `ApiDrawService` replaces the mock before any real draw.
