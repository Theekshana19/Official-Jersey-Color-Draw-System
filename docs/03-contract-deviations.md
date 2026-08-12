# Phase 3 — Contract Deviations and Open Risks

Recorded rather than quietly absorbed, because docs/02-api-contract.md is the frontend's contract and the
Phase 2 UI is frozen. Each item below is either a resolved mismatch or something the next phase has to
decide.

---

## 1. Resolved: locking from `DRAFT`

**The mismatch.** The frozen Phase 0 state machine permits `LOCK` only from `READY_FOR_DRAW`. The frozen
Phase 2 admin screen offers a single "Lock & start official draw" button from a draw that is still
`DRAFT`, and never calls a separate mark-ready step.

**Why both are right.** `READY_FOR_DRAW` means exactly "validation passes", which the lock has just
established inside its own transaction. A `DRAFT` draw with passing validation is one legal transition
away from being lockable.

**Resolution.** `DrawLockService` walks both transitions inside the one transaction, each still checked by
the frozen core state machine, so no illegal sequence becomes reachable. Neither the core nor the UI
changed.

---

## 2. Deviation: the reveal endpoint shape

**The contract said** `POST /api/draws/{drawId}/reveals` with `{ batchId, method }` in the body,
authorised by either a team token or an admin credential.

**Implemented instead:**

```
POST /api/team/{token}/reveal              team reveals itself
POST /api/team/{token}/reveal/complete
POST /api/admin/draws/{drawCode}/participants/{batchId}/reveal    admin on behalf
```

**Why.** The contract's shape requires the server to verify that the supplied token owns the supplied
`batchId`. That check is a single `if`, and if it were ever dropped or written wrongly the result is a
total authorisation bypass — any team could reveal any other team's colour. The team endpoints now take a
token and nothing else identifying, so cross-team access is not rejected by a check, it is
unrepresentable. The admin fallback moves to the admin controller where the credential already lives.

**Frontend impact.** `DrawService.reveal(drawId, batchId, method)` and `completeReveal(batchId)` become
token-based when `ApiDrawService` is written. The method argument disappears from the team path: a team
reveal is always `LIVE_SPIN`, and the admin path chooses `ADMIN_ON_BEHALF` or `AUTO_REVEAL` from the
team's attendance rather than trusting the caller.

---

## 3. Resolved in Phase 4: `tokenForBatch` could not stay synchronous

`DrawService.tokenForBatch(batchId: number): string` was synchronous, which was only possible because the
mock held every token in browser storage. A real token is issued by the server, returned exactly once, and
stored only as a hash.

**Replaced by** `issueTeamAccess(batchId): Promise<TeamAccessLink>`, backed by
`POST /api/admin/draws/{drawCode}/participants/{batchId}/issue-token`.

Consequences, all implemented:

- "Copy link" became **Generate access link** — an action that mints a link rather than a getter. The link
  is shown once, in a panel that says so, and re-issuing invalidates the previous one. That is the recovery
  path when a phone is lost, and the panel says that too.
- Only one issued token is held in component state at a time, and it is cleared on "Done — hide link".
  Keeping twenty secrets in memory all evening buys nothing when they are handed out one at a time.
- The rehearsal landing page no longer lists ready-made links. In API mode it points at the control centre;
  in mock mode it issues on click.

## 3a. Resolved in Phase 4: reveal is keyed by token, not batch id

The contract's `reveal(batchId, method)` and `completeReveal(batchId)` could not be implemented against a
token-authorised endpoint without the client asserting which batch it was. Replaced by:

| Was | Now |
|---|---|
| `reveal(batchId, method)` | `revealForToken(token)` |
| `completeReveal(batchId)` | `completeRevealForToken(token)` |
| — | `revealOnBehalf(batchId)` (admin) |

The team methods take a token and nothing else identifying, so no request a team can make is capable of
naming another batch. The method recorded (`LIVE_SPIN`, `ADMIN_ON_BEHALF`, `AUTO_REVEAL`) is decided by the
server from attendance rather than supplied by the caller, so the client cannot mislabel what happened.

Also added: `readonly mode: 'api' | 'mock'` so the UI can hide rehearsal-only affordances, and
`getVerificationPackage()` returning `null` until the draw completes.

---

## 4. Naming differences kept deliberately

| Brief said | Implemented | Why |
|---|---|---|
| Draw status `READY` | `READY_FOR_DRAW` | The frozen core enum and the frozen frontend type both use `READY_FOR_DRAW`. |
| `reveal_method = ADMIN_REVEAL` | `ADMIN_ON_BEHALF` | The frozen frontend `RevealMethod` type uses `ADMIN_ON_BEHALF`. |
| `events.year` | `events.event_year` | `year` is a T-SQL function name; avoiding it keeps every query and mapping unquoted. |

---

## 5. Resolved in Phase 4: V-3, "every eligible batch has a badge"

Now a real rule, governed by `rcc.validation.require-badge-artwork`:

- **Default `true`.** A missing badge on any eligible batch fails V-3 and the lock is refused with
  `VALIDATION_FAILED`. That is what an official deployment gets.
- **`false` in the `local` and `test` profiles**, because the artwork does not exist yet and a hard rule
  would mean the ceremony could not be rehearsed at all.

The validation report always states the true count and says which mode it is in — "20 without a badge —
required for an official lock" versus "— enforcement disabled for development". The rule is never silently
treated as satisfied.

`BadgeValidationTest` runs with enforcement **on** and proves the lock is refused, that supplying badges
lets it through, that one missing badge is enough to refuse, and that a withdrawn batch without a badge does
not block the draw.

Before the real event: supply the badge artwork and leave the default alone.

---

## 6. Added in Phase 5: the live event stream, which the contract did not describe

`docs/02-api-contract.md` specifies REST only. Phase 5 adds a second surface that no contract entry covers,
so it is written down here rather than left to be discovered in the code.

**Endpoint.** `GET ws://<api host>/ws/draw/{drawCode}`, upgraded to a WebSocket. Plain JSON frames; no STOMP,
no SockJS fallback. Allowed origins are the same list the REST CORS policy uses, because a WebSocket handshake
is not subject to CORS in the browser and would otherwise be open to any page.

**Frames the server sends.** One greeting, then events:

```
{ "drawCode": "...", "currentSequence": 42, "serverTime": "...", "note": "..." }   // on connect
{ "eventId": "...", "drawCode": "...", "eventType": "TEAM_REVEALED",
  "sequenceNumber": 43, "occurredAt": "...", "payload": { ... } }                  // thereafter
```

`eventType` is one of `DRAW_STATE_CHANGED`, `DRAW_LOCKED`, `CEREMONY_OPENED`, `TEAM_ATTENDANCE_CHANGED`,
`TEAM_CONNECTED`, `TEAM_REVEAL_STARTED`, `TEAM_REVEALED`, `DRAW_COMPLETED`, `DRAW_CANCELLED`.

**Frames the server accepts.** Exactly two — `{"type":"PING"}`, answered with a `PONG`, and
`{"type":"IDENTIFY","token":"..."}`, which attributes the connection to a batch so the admin can see who is
genuinely connected. Everything else is discarded in silence, including an unrecognised token, so the socket
cannot be used to probe for valid ones. No frame changes a draw.

**No payload carries counts, and none carries an unrevealed colour.** A consumer that receives an event
re-reads the REST snapshot; the event says only what happened. `TEAM_REVEAL_STARTED` has no colour field to
populate. `TEAM_REVEALED` is the single payload with a colour, and only the one just shown publicly.

**Sequence numbers.** A counter on the draw row, incremented in the same transaction that writes the event
row, so it is monotonic per draw, gap-free, free of duplicates under concurrent commands, and unchanged by a
restart. Clients apply `last + 1`, ignore anything already seen, and on a gap re-read the snapshot and rebase.

**Delivery is best-effort, deliberately.** A failed send closes the socket instead of being retried, because
the client's reconnect path already re-reads a snapshot and rebases. There is no server-side replay: a client
that reconnects is caught up by REST, not by a backlog of events.

---

## 7. Open risks

**Single administrator credential.** One username and password from configuration, HTTP Basic, no
per-user accounts and no audit attribution beyond that name. Adequate for one committee running one
ceremony; not adequate the moment two people need distinguishable audit trails. Deferred deliberately.

**~~Polling, not WebSockets.~~ Resolved in Phase 5.** `ApiDrawService.subscribe` is now driven by the event
stream above, and no component changed, because none of them know which transport they are subscribed to. One
timer remains on purpose: a 20-second snapshot read, for the case where a socket is black-holed by a network
that neither closes it nor delivers on it.

**~~The mock is still in the production bundle.~~ Resolved in Phase 5.** The mock branch is behind a
build-time constant read straight from `import.meta.env`, so the bundler eliminates the branch and the dynamic
import with it. An API-mode build emits no mock chunk and contains no `MockDrawService` string anywhere in
`dist/`. `VITE_DRAW_MODE=mock` still builds it in, for demos with no backend.

**One socket per surface, no fan-out limit.** Twenty phones, a projector and an admin screen were tested
together — sends serialised per session, a slow client dropped rather than allowed to queue past 512 kB, and
reconnection resyncs it. What has *not* been tested is a venue network that keeps a socket open while
delivering nothing; the 20-second safety-net read is the mitigation, and its worst case is a screen that is
twenty seconds stale rather than one that is wrong.

**Token delivery.** Tokens are opaque, high-entropy and hashed at rest, but they travel in the URL path.
That is fine over HTTPS but means a token can appear in a reverse-proxy access log. If the venue setup
puts anything in front of the app, either turn off path logging or move the token to an `Authorization`
header. Still outstanding, and now with a second place to check: a team's socket sends its token in an
`IDENTIFY` frame, which is inside the encrypted stream rather than in a URL, but a proxy that logs upgrade
requests should still be reviewed.

**No rate limiting.** A team token can be probed indefinitely. The search space makes guessing
impractical, but a limit on failed token resolutions is cheap and worth adding before the event.

**`sa` in local development.** Convenient on one laptop, wrong for production. The application never needs
schema rights; give it its own login there.

**Clock.** `locked_at` comes from the application server's clock, not the database's. If the machine's
clock were wrong the commitment would still verify — it commits to whatever time it recorded — but the
audit trail would mislead. Worth confirming NTP is on before the event.
