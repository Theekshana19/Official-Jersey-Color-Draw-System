# Senior / Junior category rounds — design and plan

Two category stages: Senior draws first, Junior draws after Senior completes, with the colour pool
resetting so a Senior and a Junior may hold the same colour. Each category is allocated once, by the
same frozen engine, and carries its own commitment.

---

## 1. The decision: a category round **is** a draw

The requirement asked for a `draw_rounds` table under a single draw, with allocations repointed to
`draw_round_id` and uniqueness moved to `UNIQUE(draw_round_id, …)`. After inspecting the schema, this
implementation instead makes **each category round its own row in `draws`**, both rounds belonging to
one event:

```
events (RCC-LEGENDS-2026)
  ├── draws  RCC-2026-001-S   category=SENIOR  round_order=1   → its own commitment, allocations
  └── draws  RCC-2026-001-J   category=JUNIOR  round_order=2   → its own commitment, allocations
```

### Why, in one line

`draws` already *is* a round: it has its own status, commitment hash, nonce, algorithm version,
`locked_at`, `completed_at`, participants, allocations, live event sequence and team tokens.

### Why it is not just a preference

The blocking reason is the commitment format. `RCC-COMMITMENT-V1` is frozen, golden-hash tested, and
independently reproduced with `sha256sum`; its second line is:

```
drawId=RCC-2026-001
```

Two rounds sharing one draw would publish two different commitments whose canonical documents carry
the **same** `drawId` — so a verifier could not tell which round a document belonged to, and the
"Senior was locked before Senior spinning, Junior only after Senior completed" claim in §14 would
rest on nothing checkable. Fixing that means adding a round identifier to the canonical form, which
means a new format version, a new golden hash, and re-verification of a document that is currently
the strongest artefact in the project.

With one draw per round, each commitment names its own round and every existing verification test,
including the external `sha256sum` check, keeps passing untouched.

### What the requirement asked for, and how this satisfies it

| §8 / §17 requirement | How this model meets it |
|---|---|
| Uniqueness boundary must be the category, not the whole draw | `UNIQUE(draw_id, colour_id)` and `UNIQUE(draw_id, batch_id)` already exist, and `draw_id` **is** the round — so they become per-category with no schema change to the allocation table |
| Senior #01 and Junior #01 both allowed | Different `draw_id`, so the unique index permits it by construction |
| Two Seniors cannot share a colour | Same `draw_id`, so the existing unique index refuses it |
| One batch cannot appear twice in a round | `UNIQUE(draw_id, batch_id)` |
| Each category has its own commitment, nonce, algorithm, locked timestamp | Already columns on `draws`, one row per category |
| Each category has its own state machine | The frozen `DrawStateMachine` runs per row — `DRAFT → READY_FOR_DRAW → LOCKED → LIVE → COMPLETED` |
| No fragile conditional logic in one global allocation table | There is none: no allocation query gains a category branch |

It also avoids migrating `draw_allocations`, which is protected by an `INSTEAD OF UPDATE, DELETE`
trigger — a data migration there would mean disabling the immutability guarantee on the one table
whose immutability is the product's central claim.

### The cost, stated honestly

- Event-level views have to aggregate two rows instead of reading one. New endpoints, below.
- The projector and admin need one WebSocket carrying both rounds, so events gain an event-level fan-out
  key alongside the existing per-draw one.
- `V-7 No other draw in progress` becomes category-aware: Senior `LIVE` alongside Junior `DRAFT` is
  now legitimate, and the real rule is the ordering one (Junior cannot lock before Senior completes).

---

## 2. Event-level state, derived not stored

```
SETUP → SENIOR_LIVE → SENIOR_COMPLETED → JUNIOR_LIVE → COMPLETED
```

Derived from the two rows rather than stored in a column, so there is no second source of truth that
can disagree with the rounds themselves. `SENIOR_COMPLETED` is exactly "Senior is COMPLETED and Junior
is not yet LOCKED", which is also the only state in which `START JUNIOR DRAW` is enabled.

---

## 3. Category membership

`batches.draw_category` (`SENIOR` | `JUNIOR`), editable per batch, plus year-range convenience actions
that write the same column. No year rule is compiled into behaviour anywhere: the ranges 1992–2008 and
2009–2025 are seed data and the labels on two buttons.

Immutable once that category's round is locked — enforced server-side by refusing the edit, because the
round's participant rows already snapshot the list the allocation was made against.

---

## 4. Staged plan

| Stage | Contents | State |
|---|---|---|
| 1 | `V12` migration: `batches.draw_category`, `draws.category` + `round_order`, `UNIQUE(event_id, category)`, seed both rounds; `DrawCategory` enum; entity fields | in progress |
| 2 | Category management API (per batch + bulk by year range), category-aware validation counts, immutability once locked | to do |
| 3 | Round orchestration: category-aware `V-7`, Junior lock refused until Senior `COMPLETED`, event-level admin + public queries | to do |
| 4 | Live events carry the category; event-level socket fan-out so one projector connection sees both rounds | to do |
| 5 | Frontend: category column + bulk actions on Batches, two round cards on Dashboard / Official draw, team gating wording, projector Round 1 / Round 2, split results | to do |
| 6 | Fairness test per category (Senior / Junior / both), same engine | to do |
| 7 | Regression suite per §19, including the cross-category persistence proof | to do |

Stage 7's central test is the one that justifies the model: `Senior A → #05` and `Junior B → #05`
persist together, while `Senior A → #05` and `Senior B → #05` is refused by the database.
