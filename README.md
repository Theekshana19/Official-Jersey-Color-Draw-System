# RCC Legends Cricket League 2026 — Official Jersey Colour Draw

Live draw system that allocates one unique jersey colour to each participating A/L batch of
Rajapaksha Central College, Weeraketiya, and reveals the results as a broadcast-style ceremony
across three surfaces: an admin control centre, team leaders' phones, and a projector.

**Status: Phase 5 complete.** The ceremony runs end to end against a real Spring Boot backend and
Microsoft SQL Server, and every surface is updated by server-pushed events rather than by polling. React
holds no authority over anything: allocations are created by the server inside one transaction, and no
unrevealed colour reaches any browser.

```
React ──REST (commands + snapshots)──▶ Spring Boot ──JPA──▶ MSSQL
  ▲                                        │
  └──── WebSocket (sequenced events) ──────┘
```

Commands and truth travel over REST. The socket only ever says *something changed* — which is why losing it
cannot lose a result.

Running it locally takes three steps — see [`backend/README.md`](backend/README.md) for the database, then:

```bash
cd backend && mvn -DskipTests package && java -jar draw-app/target/rcc-draw-app-0.1.0-SNAPSHOT.jar --spring.profiles.active=local
```

```bash
cd frontend && npm install && cp .env.example .env.local && npm run dev
```

`MockDrawService` still exists for isolated frontend tests and for demos with no backend, behind an explicit
`VITE_DRAW_MODE=mock`. It is never the authority: the default is the real API, so a missing or mistyped
environment variable fails to reach a backend rather than quietly running the ceremony out of browser
storage.

---

## The one rule

> The wheel reveals. It never chooses.

Every colour is allocated once, in a single transaction, the instant the draw is locked — before
anyone spins. The wheel is a presentation of a value that already exists.

That is not a stylistic preference. If the wheel picked colours as teams spun, each team would be
drawing from a different pool, so spin order would decide odds: the first spinner picks from
twenty, the last from one. Allocating all twenty simultaneously means spin order, phone speed, and
whether a leader turned up at all are irrelevant to the result.

---

## What is here

```
docs/
├── 00-domain-model.md      entities, enums, state machine, invariants, validation rules
├── 01-verification.md      RCC-COMMITMENT-V1 — the public verifiability scheme
├── 02-api-contract.md      REST + WebSocket contract the frontend is written against
└── reference/              supplied brand marks and jersey mockups, with notes

backend/                    Proof 1 — pure Java domain core. No Spring, no JPA, no database.
└── src/main/java/com/rcc/draw/
    ├── draw/domain/        DrawRules, DrawStateMachine, allocation/DrawAllocationEngine
    └── verification/       CommitmentService, VerificationService

frontend/                   The application. One React app, three surfaces.
└── src/
    ├── domain/             colour, batch and draw model — mirrors the Java core
    ├── services/
    │   ├── contracts/      DrawService — the seam ApiDrawService will implement
    │   └── mock/           MockDrawService + the in-browser stand-in backend
    ├── features/
    │   ├── wheel/          spin maths, face texture, 3D assembly, alignment self-check
    │   └── reveal/         countdown and the shared reveal stage
    ├── components/         UI primitives and the jersey graphic
    ├── pages/
    │   ├── admin/          dashboard, batches, colours, draw setup, live control
    │   ├── team/           the leader's phone
    │   └── live/           the projector
    └── styles/             tokens plus one sheet per surface
```

## Routes

| Route | Surface |
|---|---|
| `/` | rehearsal entry point — links to everything, including per-batch draw links |
| `/admin`, `/admin/batches`, `/admin/colours`, `/admin/draw`, `/admin/live` | control centre |
| `/draw/:token` | team leader phone |
| `/live` | projector / LED wall |
| `/dev/wheel` | wheel test harness from Phase 1A |

---

## Proof 1 — the allocation engine

```bash
cd backend && mvn test
```

56 tests, all passing. What they establish:

- **Every draw is a bijection.** One colour per batch, one batch per colour, nobody missed —
  self-checked by the engine and independently enforced by unique indexes in MSSQL later.
- **The shuffle is uniform.** All 24 permutations of a 4-colour draw occur at statistically equal
  rates; across 100,000 twenty-batch draws every batch receives every colour about 1/20 of the
  time; the first and last batch in the list have identical distributions. Seeded, so the
  chi-square statistics are fixed values and the tests cannot flake.
- **The uniformity test has teeth.** It is run against a deliberately biased shuffle — the classic
  `nextInt(size)` instead of `nextInt(i+1)` bug — and correctly rejects it. A fairness test that
  cannot fail proves nothing.
- **Surplus colours are legal.** 19 batches against 20 colours locks fine with one colour unused.
  Requiring exact equality would let a single withdrawal on the afternoon of the ceremony block the
  entire event.
- **Attendance cannot affect allocation**, because attendance is not an argument to the engine.
- **Row order cannot affect a draw** — inputs are canonicalised before shuffling.
- **The state machine has no way back.** There is no reshuffle, regenerate, swap or reset action
  anywhere in `DrawAction`. Not hidden behind a permission — absent, so no sequence of calls
  produces one.

### Public verifiability

At lock time the system publishes a SHA-256 commitment over a byte-exact canonical document
covering the draw id, event, lock timestamp, algorithm version, the batch and colour sets, all
allocations, and a secret 32-byte nonce. The hash goes on the projector immediately, before any
colour is known. At completion the nonce is released so anyone can recompute it.

The canonical format is pinned to the character in [`01-verification.md`](docs/01-verification.md),
and the golden test hashes a worked example against **GNU coreutils `sha256sum`** rather than
against this codebase — so the format is validated by an outside implementation, not by itself.

The nonce is load-bearing rather than ceremonial: twenty batches give only `20! ≈ 2⁶¹` possible
allocations, and the batch and colour ids are public, so a hash over the allocations alone could be
brute-forced to leak every result before the first spin.

---

## Proof 2 — the 3D wheel

```bash
cd frontend
npm install
npm test          # 17 tests: landing accuracy and spin timing
npm run dev       # then open the printed Network URL on a real phone
```

The prototype's "backend result" is a dropdown. Choosing a colour stands in for the server
returning an allocation fixed at lock time; the wheel's only job is to animate to it. Nothing on
the page is randomised.

**Landing is exact.** `targetRotation` computes the final angle up front — `k` full turns plus
`targetIndex × segmentSize` — and a fixed-duration eased tween travels to it. Verified for all 20
segments from arbitrary starting rotations, with alignment error under `1e-9°`; measured in the
browser at `2×10⁻¹³°`.

Physics deliberately does not decide where it stops. A spring or inertia model overshoots and
settles a degree or two off-centre, which on an 18°-per-segment wheel reads as the pointer landing
between two colours. The mechanical "tick" is a separately applied damped oscillation that returns
to exactly zero, so it can never move the resting angle.

**The face is generated, not traced.** The wheel is drawn programmatically to a canvas from the
colour data and used as a texture on an extruded disc with a metal rim, gold bezel and studs. One
texture and a handful of draw calls instead of twenty wedge meshes plus twenty text meshes — the
difference matters on a phone. `dpr` is capped at 1.5, there are no shadow maps, and the
environment map is baked once from in-scene light shapes rather than fetched from a CDN.

**The face and the maths are checked against each other.** The obvious verification is circular:
asking `segmentUnderPointer` whether the wheel landed on colour 07 only confirms the maths agrees
with itself. If the face were drawn a segment out, or mirrored, every spin would still report a
perfect landing while the audience watched the pointer sit over the wrong colour. So
`verifyFaceAlignment` walks the whole chain — segment → landing rotation → disc-local point →
CircleGeometry UV → `flipY` → the pixel actually painted — and reads back the colour. It verifies
both Three.js conventions rather than assuming them, reports **20/20**, and scores **0/20** against
any off-by-one, so it is known to be capable of failing.

---

---

## Phase 2 — the ceremony

Three surfaces, one application, one service seam. `MockDrawService` plays Spring Boot, MSSQL and
the WebSocket at once: `localStorage` is the database and `BroadcastChannel` is the live feed, so
the admin locking the draw in one tab lights up the team and projector tabs untouched.

### What the mock enforces, and what it cannot

`MockDrawService` is the redaction boundary. Nothing crosses it carrying an unrevealed colour — not
to a team, not to the projector, **not to the admin**. Verified in the browser: with all twenty
cards sealed, the projector's rendered markup contains none of the twenty colour names and none of
the twenty hex values.

What the mock cannot do is hide the allocation table from devtools, because in Phase 2 that table
lives in the browser's own storage. That is not a bug to patch — it is precisely why the allocation
moves to Spring Boot in Phase 3. The boundary being enforced above `MockDrawService` is the one that
becomes a real network boundary then, with no change to the UI.

### Reveal, recovery and the fallback path

Reveal is split in two, because the result and the presentation have different lifetimes:

- `reveal()` fixes the outcome permanently and moves the batch to `REVEALING`, which is what lets
  the projector mirror a spin in flight. It is idempotent — calling it again returns the same
  colour, timestamp and method, and is never an error.
- `completeReveal()` moves it to `REVEALED`, which is what publishes to the results wall. The wall
  therefore updates when the animation finishes, not when the phone first learned the answer.

So a leader whose phone dies mid-spin reloads and is offered **View reveal again** rather than being
locked out. Replay animates the colour already on their team state and never calls `reveal()` at
all. Verified end to end in the browser: 2016 A/L spun, was refreshed, recovered Lime Green /
Colour 10 with the original timestamp, replayed, and the allocation was byte-identical afterwards.

Admins get **Reveal on behalf** for phone or network failure, recorded as `ADMIN_ON_BEHALF` for a
team that is present and `AUTO_REVEAL` for one that never arrived. Both release a colour allocated at
lock time. Neither can generate one, and neither can overwrite a method already recorded.

---

---

## Phase 4 — the real integration

`ApiDrawService` implements the frontend's `DrawService` contract against the Phase 3 endpoints, and it is
the only place in the frontend that knows HTTP exists. No component calls `fetch`; the path is always
component → `DrawService` → `ApiDrawService` → `HttpClient`.

**Live updates were polling in this phase.** One shared 2-second interval in `ApiDrawService.subscribe`
notified every mounted view. Phase 5 replaced the body of that one method with a WebSocket and nothing else
moved, because no component knows which it is subscribed to.

**Team tokens are server-issued secrets.** The admin generates a link on demand; the plaintext appears once,
in a panel that says so, and only its SHA-256 hash is stored. Re-issuing invalidates the previous link, which
is the recovery path when a phone is lost.

**Errors never imply a new result.** Every failure is classified (`OFFLINE`, `TIMEOUT`, `INVALID_TOKEN`,
`CONFLICT`, `SERVER`) and a team sees wording built on the premise that the allocation already exists and is
safe — "Connection interrupted. Your official result is safe — reconnect to continue." A dropped poll leaves
the last known state on screen with a reconnecting badge rather than blanking a projector mid-ceremony.

**Pending states are deterministic.** Lock, spin, complete, admin reveal and cancel all disable while in
flight and say what they are doing. `useDrawAction` also holds an in-flight ref, so a second click cannot
slip through before React re-renders the disabled button.

### End-to-end, against real MSSQL

Walked in the browser with the network panel open:

| Step | Result |
|---|---|
| Admin signs in, dashboard reads MSSQL | 20 batches, 20 colours, 17 ready / 2 not ready / 1 absent |
| Lock & start | 20 allocations, commitment `E47F4A6E…2692` |
| Admin browser after lock | zero `colourId`, zero colour names in the DOM, zero nonce |
| Every admin response re-fetched and scanned | no allocation in any of them |
| 2016 A/L spins | server returned Lime Green; wheel landed on slot 10 |
| MSSQL cross-check | `2016 A/L → slot 10 Lime Green, REVEALED, LIVE_SPIN` |
| Refresh mid-ceremony | same colour, same timestamp, "Already revealed ✓", replay offered |
| Replay | re-animated; **zero** calls to the allocation endpoint |
| Second team | different unique colour (Royal Blue) |
| Cross-team | a token only ever resolves to its own batch; invalid token → 403 |
| Admin reveal on behalf | released the existing allocation for the remainder |
| Complete → verification | `verified: true`, and `sha256sum` over the published canonical bytes reproduced the hash independently |
| Restart Spring Boot | verification package byte-identical, zero re-migrations, state `COMPLETED` 20/20 |
| Five concurrent reveal POSTs | one distinct result, exactly one `firstReveal: true` |
| Backend killed mid-session, then restarted | same colour and timestamp afterwards |

Two real defects were found and fixed during this run: the projector replayed the last reveal when opened
mid-ceremony (it adopted an empty list before the first response arrived), and unmapped URLs returned 500
instead of 404 because the catch-all handler swallowed them.

---

## Phase 5 — the real-time ceremony

Plain WebSocket at `/ws/draw/{drawCode}`, JSON frames, no STOMP and no SockJS. The traffic is one broadcast
topic per draw, so a subscription protocol and a message broker would be machinery for a problem this does
not have — and it would put two libraries into a bundle that team leaders download over venue wifi.

**Events announce, REST answers.** Every event carries `sequenceNumber`, `eventType`, `occurredAt` and a
hand-written payload; on receiving one, a client re-reads the authoritative REST snapshot. That is why no
payload carries counts, and why a lost, duplicated or late frame cannot corrupt a screen — the worst case is
a screen that redraws from the database a moment later.

**Sequence numbers make loss detectable.** They are a counter on the draw row, incremented in the same
transaction that writes the event, so they survive a restart and cannot be duplicated by two commands
committing at once. A client applies `last + 1`, ignores anything it has already seen, and on a gap
re-reads the snapshot and rebases instead of guessing.

**Nothing arrives before it is true.** Events are persisted inside the command's transaction and broadcast
from `afterCommit`, so a rolled-back command is silent. A commitment or a colour is never announced for a
transaction that did not happen.

**One public stream, no private channels.** Admin, projector and twenty phones subscribe to the same topic,
and every payload is redacted to what the audience may see — `TEAM_REVEAL_STARTED` has no colour field at
all, so there is nothing to populate by accident. A team's own colour arrives only in the REST response to
its own authenticated reveal. There is deliberately no per-team topic: a channel named after a predictable
batch id is not authorisation. `IDENTIFY` carries a team token so the admin can see who is genuinely
connected, and an unrecognised token is met with silence rather than an error, so the socket cannot be used
to probe for valid tokens. The socket accepts no frame that changes a draw.

**The projector queues, it does not race.** Twenty simultaneous reveals produce twenty spotlights presented
one at a time, deduplicated by batch, while the wall count updates immediately. Presentation order is a
display concern; it has no influence on any result.

**Reconnection is bounded and self-correcting.** 500 ms doubling to 10 s with jitter, a 20-second ping, a
REST resync on every connect, and a 20-second safety-net poll for the case a socket is silently black-holed
rather than closed. A dropped socket shows a badge; it never disables a button, because the reveal is a REST
call.

### The event-day rehearsal, walked in the browser

Twenty teams, a projector, a phone, one real MSSQL database, and the backend killed halfway through:

| Step | Result |
|---|---|
| Twenty teams marked ready over the API | projector went 0/20 → 20/20 ready with no reload |
| Lock & start | commitment `6701D295…BE0C` on the projector within a moment; all twenty sealed |
| Admin overview after lock | zero colour names, zero `colourId`, zero nonce |
| Five teams reveal at the same instant | five distinct colours; projector queued five spotlights, one at a time |
| A leader spins in the browser | 1995 A/L landed on slot 18, Silver; projector announced it after the wheel stopped, not before |
| **Spring Boot killed mid-ceremony** | both surfaces showed *Reconnecting…*, kept the last result and the current spotlight on screen, and blanked nothing |
| Spring Boot restarted | both reconnected on their own; same colour, same timestamp; 12/20 intact |
| Remaining eight reveal at once after the restart | all delivered; no gap, no duplicate sequence number |
| Complete | 20/20, colours 1–20 each used exactly once |
| Verification | `verified: true`, and `sha256sum` over the published canonical bytes reproduced `6701d295…be0c` — the same commitment issued before the restart |
| Projector opened late, after completion | showed the finished wall and replayed no spotlights |

Three real defects were found and fixed during this phase, all of them concurrency:

1. **A lock-upgrade deadlock under simultaneous reveals.** Publishing a sequenced event increments a counter
   on the draw row, so reading that row without a write lock first meant two teams each held a shared lock
   while waiting for the other. Both `release` and `publish` now take the draw's write lock before the
   participant row, in that order.
2. **A second deadlock from the event payloads themselves.** Counting participants to fill in `counts`
   scanned every participant row while holding the draw's write lock. Counts came out of the payloads: an
   event says what happened, the snapshot says what is.
3. **Phones dropped on connect.** The `HELLO` greeting was written to the raw Tomcat session instead of the
   write-serialising wrapper every broadcast uses, so a greeting racing a broadcast failed with the endpoint
   in state `TEXT_PARTIAL_WRITING` — and the error handling then closed a socket that had just connected.
   Three of twenty phones lost it in the load test. With the greeting routed through the registry, the same
   test runs in 0.5 s instead of 9 s, with zero failed sends.

---

## Verified in this environment

| Check | Result |
|---|---|
| `mvn test` | 133/133 passing (56 core + 77 app) |
| `npm test` | 77/77 passing |
| `tsc --noEmit` | clean |
| `vite build` | succeeds — 91 kB gzip entry, Three.js split into a lazy 255 kB chunk |
| Mock in a production build | absent: no chunk emitted and no `MockDrawService` string anywhere in `dist/`. `VITE_DRAW_MODE=mock` still builds it, for demos |
| Twenty sessions, twenty simultaneous reveals | twenty unique preallocated colours in 0.5–1.5 s, no duplicate sequence number, no dropped client |
| Commitment format | Java, TypeScript and `sha256sum` all produce the same golden hash |
| Face alignment self-check | 20/20; scores 0/20 against any off-by-one, so it can fail |
| Landing accuracy in-browser | requested 07, landed 07, off centre `2.04e-13°` |
| WebGL | ANGLE / Intel UHD, 62 fps, dpr capped to 1.25, adaptive 1024² texture |

The whole definition of done was walked in the browser: prepare → lock (real published commitment
`68111001…5453`) → open ceremony → 2016 enters, spins, lands, reveals Lime Green → projector wall
updates → refresh recovers the same result → replay → admin releases the absent 2017 A/L as
`AUTO_REVEAL`. Completion of all twenty and the `COMPLETED` transition are covered by
`MockDrawService.test.ts`, which asserts the same sequence rather than relying on clicks.

**Not yet verified: a real mid-range Android.** That is the open question this phase exists to
answer, and it needs a physical device. Run `npm run dev`, open the Network URL on the oldest phone
you can find among the team leaders, spin it several times, and watch the *lowest* frame rate
reading. Above roughly 30 fps there, the 3D direction is safe to build on.

---

## Known items for later phases

- **Not yet tested on a real mid-range Android.** Still the open question from Phase 1A, and it
  needs a physical device. Open the dev server's Network URL on the oldest phone among the team
  leaders, spin a few times, and watch the *lowest* frame rate on `/dev/wheel`. Above roughly 30 fps
  there, the 3D direction is safe.
- **Backgrounded tabs.** `requestAnimationFrame` stops when a tab is hidden, so a spin pauses if a
  leader switches apps mid-reveal. It self-heals on return — elapsed time exceeds the duration, so
  the wheel snaps to its target — but they miss the animation. Covered by design rather than code:
  the result is permanent, so they replay it.
- **Brand marks** need re-exporting as SVG or transparent PNG — currently JPEGs on white, which will
  look wrong on the near-black mastheads. See [`docs/reference/README.md`](docs/reference/README.md).
- **Colour table re-keying.** The real Draco jersey numbering differs from the placeholder set. Every
  slot field is editable in `/admin/colours`, including both artwork URLs, so this is a data change.
  Until artwork exists, jerseys are drawn from each slot's own primary, secondary and accent values.
- **Deferred from Phase 2 on purpose:** authentication, audit history UI, PDF/PNG/poster export,
  draw cancellation UI, and per-batch device-conflict handling.

---

## Where the boundaries sit

| Concern | Owner |
|---|---|
| Which colour a batch gets | Java domain core. Never the frontend. |
| Allocation immutability | MSSQL unique indexes + the lock transaction |
| Commitment hash and nonce | Java `verification` module |
| Reveal idempotency | Java application service, one transaction |
| Landing angle, easing, tick | React. Presentation only. |

`Math.random()` does not appear anywhere in the frontend wheel code and must never be added to it.
