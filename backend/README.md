# Backend — Spring Boot + SQL Server

Two Maven modules, and the split is load-bearing:

| Module | What it is |
|---|---|
| `draw-core` | The frozen Phase 0 domain: allocation engine, draw rules, state machine, commitment format. Depends on nothing but the JDK. |
| `draw-app` | Spring Boot: persistence, REST API, security, and the transactional lock that wraps the core. |

`draw-core` has no Spring and no JPA on its classpath, and the module boundary is what guarantees that.
The fairness logic cannot acquire a dependency on a framework, a database or a clock without someone
editing a POM.

---

## Local setup

One-time, as a SQL Server sysadmin:

```bash
sqlcmd -S localhost -U sa -P <password> -i backend/db/setup-local.sql
```

That creates `RccLegendsDraw` (development) and `RccLegendsDrawTest` (wiped and re-migrated on every
test run). Nothing else on the server is touched.

Then copy the config template and fill it in — the real file is gitignored and no password is committed
anywhere in this repository:

```bash
cp draw-app/src/main/resources/application-local.properties.example \
   draw-app/src/main/resources/application-local.properties
```

Run:

```bash
mvn -B -DskipTests package && java -jar draw-app/target/rcc-draw-app-0.1.0-SNAPSHOT.jar --spring.profiles.active=local
```

Tests need the same credentials in the environment:

```bash
RCC_DB_USER=<login> RCC_DB_PASSWORD=<password> mvn test
```

A note on privileges: connecting as `sa` is fine on a development machine but should not carry into
production. There, give the application its own login with rights on its own database only. It never
needs to create schema — Flyway owns that, and Hibernate runs with `ddl-auto=validate`.

---

## Schema

Flyway owns the schema. Hibernate never creates or alters anything: `ddl-auto=validate` means a drift
between an entity and a migration fails at startup rather than silently altering a table during a
ceremony.

| Migration | Contents |
|---|---|
| `V1__create_events.sql` | `events` |
| `V2__create_batches.sql` | `batches` — eligibility only; `READY`/`ABSENT` are rejected by a check constraint |
| `V3__create_jersey_colours.sql` | `jersey_colours`, unique slot number per event, hex format constraints |
| `V4__create_draws.sql` | `draws`, including `commitment_hash`, the secret `commitment_nonce`, and `version` |
| `V5__create_draw_participants.sql` | `draw_participants` — attendance, reveal progress, frozen snapshot |
| `V6__create_draw_allocations.sql` | `draw_allocations` + `seq_draw_allocations` |
| `V7__create_team_sessions.sql` | `team_sessions`, token hashes only |
| `V8__create_audit_events.sql` | `audit_events` + `seq_audit_events` |
| `V9__add_draw_integrity_constraints.sql` | the unique indexes, immutability triggers and draw check constraints |

Development seed data lives in a **separate Flyway location**, `classpath:db/seed`
(`V100__seed_development_data.sql`), which only the `local` and `test` profiles add. Production gets
`classpath:db/migration` alone, so seed data cannot reach a real database by forgetting a flag.

### Two schema decisions worth knowing

**Timestamps are `DATETIME2(3)`, not the `DATETIME2(7)` default.** The published commitment hashes
`locked_at` at millisecond precision. If the column kept microseconds, a value re-read after a restart
would serialise differently from the one that was hashed, and the draw would quietly become
unverifiable — nothing would fail at lock time. Java truncates to milliseconds and the column stores
three digits; both halves are needed. `CommitmentPersistenceTest` guards this.

**`draw_allocations` and `audit_events` use sequences, not `IDENTITY`.** SQL Server forbids the `OUTPUT`
clause on a table with enabled triggers, and `OUTPUT` is how the JDBC driver reads an `IDENTITY` value
back. Since the immutability triggers on those two tables are the guarantee and the key-generation
strategy is an implementation detail, the triggers won.

---

## Endpoints

Admin routes require the administrator credential (HTTP Basic). Team routes are authorised by the token
in the path. Public routes are open and read-only.

### Admin — `/api/admin`

```
GET    /batches                                            ?eventCode=
POST   /batches
PUT    /batches/{batchId}
GET    /colours                                            ?eventCode=
POST   /colours
PUT    /colours/{colourId}

POST   /draws                                              create a draw
GET    /draws/{drawCode}                                   overview — counts only, never a colour
GET    /draws/{drawCode}/validation                        the V-* rule report
POST   /draws/{drawCode}/ready
POST   /draws/{drawCode}/draft
POST   /draws/{drawCode}/lock                              the official randomisation, idempotent
POST   /draws/{drawCode}/open-ceremony
POST   /draws/{drawCode}/complete
POST   /draws/{drawCode}/cancel                            { reason }
PUT    /draws/{drawCode}/participants/{batchId}/attendance  { attendanceStatus }
PUT    /draws/{drawCode}/participants/{batchId}/eligibility { eligibilityStatus }  frozen after lock
POST   /draws/{drawCode}/participants/{batchId}/reveal      reveal on behalf
POST   /draws/{drawCode}/participants/{batchId}/issue-token returns the plaintext token once
GET    /draws/{drawCode}/audit
```

There is no route that returns an allocation, and no reshuffle, regenerate, swap or reset. Those are not
permission-gated — they do not exist as routes, service methods or domain actions.

### Team — `/api/team/{token}`

```
GET    /state              everything a reconnecting phone needs, in one response
POST   /ready
POST   /reveal             idempotent; releases this team's existing allocation
POST   /reveal/complete    publishes it to the projector
```

Every route takes a token and nothing else identifying. Cross-team access is not rejected by a check —
there is no parameter that could name another batch.

### Public — `/api/public/draws/{drawCode}`

```
GET    /live               revealed results only; sealed entries carry a name and nothing else
GET    /verification       409 until COMPLETED, then the full package including the nonce
```

---

## Transaction and locking strategy

**The lock.** `DrawLockService.lockOfficialDraw` runs in one `@Transactional` unit that either produces a
complete draw or leaves no trace. It reads the draw row under a pessimistic write lock
(`WITH (UPDLOCK, ROWLOCK, HOLDLOCK)` on SQL Server) *before* anything else, so two simultaneous lock
requests serialise: the first allocates and commits, the second waits, re-reads a draw that is already
`LOCKED`, and returns that existing result rather than shuffling again. `DrawEntity` also carries a JPA
`@Version`, and the two unique indexes on `draw_allocations` remain as a backstop if that reasoning is
ever wrong.

There is deliberately no partial-success path. A state where twelve of twenty batches had colours would
be unrecoverable, because the fair next step would be to re-run the allocation — which is precisely what
must never happen.

**Reveal.** `DrawRevealService.release` takes a pessimistic lock on the participant row, so a
double-tapped SPIN or a retried request arriving on two threads cannot both write a first reveal. The
first call fixes `revealed_at` and the method permanently; later calls return the same facts and are
never an error.

**Immutability at three levels.** `DrawAllocationRepository` extends `Repository`, not `JpaRepository`,
so `delete`, `deleteById` and `deleteAll` are never handed to the application. `DrawAllocationEntity` has
no mutators. And an `INSTEAD OF UPDATE, DELETE` trigger rejects the attempt even from a SQL console.

---

## Redaction boundaries

`DrawQueryService` is the single place that decides what each surface may see, and it has no method that
returns an unrevealed colour to anybody:

| Surface | Sees |
|---|---|
| Admin | counts, statuses, the commitment hash. **No colours, not even sealed ones. No nonce.** |
| Projector | revealed results only. Sealed entries carry `batchId` and `displayName` and nothing else. |
| Team | its own colour, and only once that batch has started revealing. Plus all 20 wheel colours, which are public by design. |
| Verification | the nonce, published only at `COMPLETED` |

The nonce is withheld until completion because 20! is only about 2^61: with the hash public since lock
time, releasing the nonce early would let anyone brute-force every unrevealed allocation.
