# Phase 0 — Domain Model, Rules & State Machine

RCC Legends Cricket League 2026 — Official Jersey Colour Draw System.

This document is the source of truth for the domain. Java (`backend/`) and TypeScript
(`frontend/`) both mirror what is defined here. When they disagree, this document wins.

---

## 1. The one rule everything else protects

> The wheel reveals. It never chooses.

The official allocation is produced **exactly once**, inside a single database transaction,
at the moment the draw is locked. Every later action — spinning, revealing, replaying,
projecting — is presentation of a value that already exists and cannot change.

---

## 2. Entities

### Event
The tournament itself. One row for RCC Legends 2026.

| Field | Notes |
|---|---|
| `id` | PK |
| `name` | "RCC Legends Cricket League 2026" |
| `season` | 2026 |
| `createdAt` / `updatedAt` | |

### Batch
An A/L batch participating in the tournament.

| Field | Notes |
|---|---|
| `id` | PK |
| `eventId` | FK → Event |
| `batchYear` | e.g. 2016 |
| `displayName` | "2016 A/L" |
| `badgeImagePath` | nullable before validation, required to reach `READY_FOR_DRAW` |
| `participationStatus` | `ELIGIBLE` / `WITHDRAWN` / `DISQUALIFIED` |
| `teamLeaderName` | nullable |
| `active` | soft-delete flag |

`participationStatus` is an **administrative** fact decided before lock. It is not attendance.

### JerseyColour
An official colour slot.

| Field | Notes |
|---|---|
| `id` | PK |
| `eventId` | FK → Event |
| `colourNumber` | 1–N, unique per event |
| `name` | "Purple" |
| `primaryHex` / `secondaryHex` / `accentHex` | `#RRGGBB` |
| `active` | only active colours enter a draw |

### JerseyDesign
Front/back artwork for a colour. Separate row so artwork can be replaced without touching
the colour identity that a draw was locked against.

| Field | Notes |
|---|---|
| `id` | PK |
| `colourId` | FK → JerseyColour, unique |
| `frontImagePath` / `backImagePath` | |

### DrawEvent
One official draw attempt. Append-only: a cancelled draw is never overwritten, a new one is
created with the next sequence number.

| Field | Notes |
|---|---|
| `id` | PK |
| `eventId` | FK → Event |
| `publicDrawId` | `RCC-2026-001`, unique, human-facing |
| `status` | see §4 |
| `algorithmVersion` | set at lock, e.g. `RCC_SECURE_SHUFFLE_V1` |
| `createdAt` / `lockedAt` / `ceremonyOpenedAt` / `completedAt` / `cancelledAt` | |
| `cancellationReason` | required iff `status = CANCELLED` |

### DrawParticipant
A **snapshot** of a batch as it existed at lock time. Created during the lock transaction.

| Field | Notes |
|---|---|
| `id` | PK |
| `drawId` | FK → DrawEvent |
| `batchId` | FK → Batch |
| `snapshotDisplayName` | frozen copy |
| `snapshotBadgeImagePath` | frozen copy |
| `attendanceStatus` | `READY` / `NOT_READY` / `ABSENT` — mutable during the ceremony |

Snapshotting is what makes "participating batch information is frozen after lock" true even
though the `Batch` table itself stays editable for future events.

### DrawAllocation
The secret result. Immutable from the instant it is written.

| Field | Notes |
|---|---|
| `id` | PK |
| `drawId` | FK → DrawEvent |
| `batchId` | FK → Batch |
| `colourId` | FK → JerseyColour |
| `revealed` | bit, default 0 |
| `revealedAt` | nullable |
| `revealMethod` | `LIVE_SPIN` / `ADMIN_ON_BEHALF` / `AUTO_REVEAL`, nullable until revealed |

Enforced by unique indexes on `(drawId, batchId)` and `(drawId, colourId)` — see §5.

### DrawCommitment
The published verification record. One row per draw, written inside the lock transaction.

| Field | Notes |
|---|---|
| `drawId` | PK, FK → DrawEvent |
| `commitmentHash` | 64-char lowercase hex SHA-256 |
| `nonce` | 32 bytes, base64url — **secret until publication** |
| `canonicalFormVersion` | `RCC-COMMITMENT-V1` |
| `publishedAt` | nullable; set when the nonce is released at completion |

See [`01-verification.md`](01-verification.md) for the byte-exact format.

### TeamSession
Tracks which device currently holds a batch's draw screen.

| Field | Notes |
|---|---|
| `id` | PK |
| `drawId` / `batchId` | |
| `accessTokenHash` | the token itself is never stored in plaintext |
| `deviceFingerprint` | |
| `active` | at most one active session per `(drawId, batchId)` |
| `connectedAt` / `lastSeenAt` / `supersededAt` | |

### RevealEvent
Append-only log of reveal activity, including replays. Distinct from `DrawAllocation`:
the allocation records *what* was revealed once; this records *every presentation of it*.

| Field | Notes |
|---|---|
| `id` | PK |
| `drawId` / `batchId` | |
| `kind` | `FIRST_REVEAL` / `REPLAY` |
| `method` | as above |
| `actor` | team session id or admin user id |
| `occurredAt` | |

### AuditLog
Append-only. Types listed in the master spec §30, plus `DRAW_LOCKED`,
`COMMITMENT_PUBLISHED`, `DEVICE_TRANSFERRED`.

---

## 3. Enums

```
ParticipationStatus : ELIGIBLE | WITHDRAWN | DISQUALIFIED     (decided before lock)
AttendanceStatus    : READY | NOT_READY | ABSENT              (changes during ceremony)
DrawStatus          : DRAFT | READY_FOR_DRAW | LOCKED | LIVE | COMPLETED | CANCELLED
RevealMethod        : LIVE_SPIN | ADMIN_ON_BEHALF | AUTO_REVEAL
RevealKind          : FIRST_REVEAL | REPLAY
```

**`ParticipationStatus` and `AttendanceStatus` are never merged, never derived from each
other, and never stored in the same column.** Participation decides who is in the
allocation. Attendance decides only who may drive their own reveal right now.

---

## 4. Draw state machine

```
                    validation passes
        ┌──────────────────────────────────────┐
        │                                      ▼
   ┌─────────┐                        ┌─────────────────┐
   │  DRAFT  │◄───────────────────────│ READY_FOR_DRAW  │
   └────┬────┘   validation breaks    └────────┬────────┘
        │                                      │ LOCK
        │                                      ▼
        │                              ┌──────────────┐
        │                              │    LOCKED    │  allocations exist,
        │                              └──────┬───────┘  commitment published
        │                                     │ OPEN_CEREMONY
        │                                     ▼
        │                              ┌──────────────┐
        │                              │     LIVE     │  reveals accepted
        │                              └──────┬───────┘
        │                                     │ all allocations revealed
        │                                     ▼
        │                              ┌──────────────┐
        │                              │  COMPLETED   │  terminal
        │                              └──────────────┘
        │
        └──────────────► CANCELLED (terminal, reason required) ◄── from any non-terminal
```

Transition guards:

| Transition | Guard |
|---|---|
| `DRAFT → READY_FOR_DRAW` | all validation rules in §6 pass |
| `READY_FOR_DRAW → DRAFT` | any validation rule stops passing |
| `READY_FOR_DRAW → LOCKED` | guards re-checked inside the transaction; generates allocations + commitment |
| `LOCKED → LIVE` | explicit admin action, so the projector can display the commitment hash before any reveal |
| `LIVE → COMPLETED` | `revealedCount == allocationCount` |
| `* → CANCELLED` | non-terminal source, non-blank reason |

`COMPLETED` and `CANCELLED` are terminal. There is no transition out of `LOCKED` or later
that regenerates, reshuffles, swaps, or deletes an allocation. Those operations do not exist
in the API surface at all — not disabled in the UI, absent from the server.

---

## 5. Invariants

Referenced by id from tests and migrations.

- **INV-1 — One colour per batch.** `UNIQUE (drawId, batchId)` on `DrawAllocation`.
- **INV-2 — One batch per colour.** `UNIQUE (drawId, colourId)` on `DrawAllocation`.
- **INV-3 — Total allocation.** Every locked participant has exactly one allocation.
- **INV-4 — Participation, not attendance, decides inclusion.** Every participant with
  `participationStatus = ELIGIBLE` at lock receives an allocation regardless of
  `attendanceStatus`. `ABSENT` and `NOT_READY` batches are allocated.
- **INV-5 — Capacity.** `eligibleBatchCount <= activeColourCount`. Surplus colours are
  simply unused; the shortfall case is a hard validation failure.
- **INV-6 — Immutability.** After `LOCKED`, `(drawId, batchId, colourId)` triples are
  never updated or deleted. Only `revealed`, `revealedAt`, `revealMethod` may change, and
  each of those exactly once, from null.
- **INV-7 — Reveal idempotency.** Revealing an already-revealed allocation returns the
  original colour, the original `revealedAt`, and the original `revealMethod`. It is never
  an error. See §7.
- **INV-8 — Secrecy.** No API response exposes an unrevealed allocation's colour to anyone,
  including admins. Aggregate counts only.
- **INV-9 — Commitment integrity.** The published verification package recomputes to the
  hash stored at lock time.
- **INV-10 — Single active device.** At most one `active` `TeamSession` per
  `(drawId, batchId)`.
- **INV-11 — Append-only draws.** A `publicDrawId` is never reused; cancelling produces a
  new draw rather than resetting the old one.

---

## 6. Pre-lock validation rules

All must pass to reach `READY_FOR_DRAW`, and are re-checked inside the lock transaction.

| Rule | Check |
|---|---|
| `V-1` | at least one `ELIGIBLE` batch |
| `V-2` | `eligibleBatchCount <= activeColourCount` (INV-5) |
| `V-3` | every eligible batch has a badge image |
| `V-4` | every active colour has a unique `colourNumber` |
| `V-5` | every active colour has valid primary/secondary/accent hex values |
| `V-6` | every active colour has a `JerseyDesign` with front and back artwork |
| `V-7` | no other draw for this event is currently in `LOCKED` or `LIVE` |

`V-2` deliberately allows surplus colours. A batch withdrawing on the afternoon of the
ceremony must not be able to block the lock: 19 eligible batches against 20 active colours
is a valid draw with one unused colour, and the confirmation dialog states which count it is
allocating.

---

## 7. Reveal semantics

Reveal is split into two concepts that are often wrongly conflated:

| | Permanence | Repeatable |
|---|---|---|
| **Reveal result** — the allocated colour and its first-reveal timestamp | permanent, write-once | no |
| **Reveal presentation** — wheel spin, countdown, jersey animation | disposable | yes, unlimited |

Consequences:

- A leader whose phone drops mid-spin reconnects and is offered **REPLAY REVEAL**. They are
  never told "you already spun" and locked out of their own result.
- `POST` of a reveal is idempotent (INV-7). The first call sets `revealed`, `revealedAt`,
  `revealMethod` and returns `firstReveal: true`. Every later call returns the same payload
  with `firstReveal: false`. It never returns a conflict status.
- "One spin" means **no re-roll**, not "one animation". The thing being protected is the
  value, not the video.
- Replays are recorded as `RevealEvent(kind = REPLAY)` so the audit trail shows presentation
  history without implying the result changed.

Reveal methods:

- `LIVE_SPIN` — the team's own device drove it.
- `ADMIN_ON_BEHALF` — admin drove it for a team whose device or network failed; animation
  runs on the projector. Used as the primary fallback path.
- `AUTO_REVEAL` — admin released a never-present team's allocation at the end of the
  ceremony.

All three return an allocation that already existed. None of them generate a colour.

---

## 8. Development-time colour set

Twenty temporary colours, replaceable by admin. Note `09 Sky Blue`, `10 Lime Green`,
`19 Coral` — the design reference image mislabels two segments as `19` and omits `09`/`10`.
This list is authoritative; the wheel is generated from data, not traced from the image.

```
01 Royal Blue      06 Navy Blue    11 Teal         16 Violet
02 Red             07 Purple       12 Pink         17 Black
03 Emerald Green   08 Maroon       13 Gold         18 Silver
04 Yellow          09 Sky Blue     14 Turquoise    19 Coral
05 Orange          10 Lime Green   15 Burgundy     20 White
```

---

## 9. What lives where

| Concern | Owner |
|---|---|
| Official randomisation | Java domain core, `DrawAllocationEngine` |
| Allocation immutability | MSSQL constraints + application transaction |
| Commitment hash | Java `verification` module |
| Reveal idempotency | Java application service, single transaction |
| Landing angle for a known target | React, presentation only |
| Spin duration, easing, tick | React, presentation only |
| Which colour a batch gets | **Java only. Never React.** |
