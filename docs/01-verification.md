# Phase 0 — Public Verification: `RCC-COMMITMENT-V1`

The draw is fair by construction, but "our database says it was fair" is not a claim a
sceptical batch representative has to accept. This document defines a commitment scheme that
lets anyone verify, after the ceremony, that the twenty allocations announced are byte-for-byte
the twenty allocations that existed the instant the draw was locked.

The format is pinned here precisely because an informally-described hash is the thing that
gets disputed later. Any deviation in whitespace, ordering, or timestamp precision produces a
different hash and a failed verification.

---

## 1. Protocol

```
LOCK  ──►  allocate (SecureRandom, once)
           generate 32-byte nonce
           build canonical form
           hash = SHA-256(canonical form)
           store {hash, nonce}; nonce is SECRET
           publish hash  ─────────────────►  projector + audit record

           ... ceremony runs, allocations revealed one by one ...

COMPLETE ► publish verification package {all fields + nonce + hash}
                                       │
                                       ▼
                          anyone rebuilds canonical form,
                          recomputes SHA-256, compares
```

The hash is published **before** any colour is known and is immutable from that moment. If an
allocation were altered afterwards, the recomputed hash at completion would not match the hash
the audience already saw on the projector.

---

## 2. Canonical form

Nine lines. Joined with a single LF (`0x0A`). **No trailing newline.** Encoded UTF-8, though
every byte in a valid document is ASCII.

```
RCC-COMMITMENT-V1
drawId=<string>
eventId=<int64>
lockedAt=<timestamp>
algorithm=<string>
batches=<id-list>
colours=<id-list>
allocations=<pair-list>
nonce=<base64url>
```

Line 1 is the literal magic string `RCC-COMMITMENT-V1`, with no `key=` prefix. Lines 2–9 are
`key=value` with no spaces around `=`, in exactly this order, all nine present, none repeated.

### Field rules

| Field | Rule |
|---|---|
| `drawId` | the public draw id, e.g. `RCC-2026-001`. Non-blank; must not contain LF or `=`. |
| `eventId` | decimal int64, no sign, no padding, no separators. |
| `lockedAt` | UTC only, always `Z`, always exactly 3 fractional-second digits: `yyyy-MM-dd'T'HH:mm:ss.SSS'Z'`. e.g. `2026-08-10T18:00:03.412Z`. |
| `algorithm` | the engine's algorithm version, e.g. `RCC_SECURE_SHUFFLE_V1`. |
| `batches` | every participating batch id, **ascending numeric order**, comma-separated, no spaces. Non-empty, no duplicates. |
| `colours` | every colour id *offered to the draw*, ascending, comma-separated. Includes colours that ended up unused. |
| `allocations` | `batchId:colourId` pairs, comma-separated, sorted **ascending by `batchId`**. Exactly one pair per id in `batches`. |
| `nonce` | 32 bytes from `SecureRandom`, encoded base64url (RFC 4648 §5, URL/filename-safe alphabet) **without padding** → 43 characters. |

Ordering is by numeric id, not by insertion, not by batch year, not by shuffle result. Sorting
is what makes the document reproducible by a third party who holds the same facts in a
different order — and it means the canonical form leaks nothing about the shuffle.

### Worked example

```
RCC-COMMITMENT-V1
drawId=RCC-2026-001
eventId=1
lockedAt=2026-08-10T18:00:03.412Z
algorithm=RCC_SECURE_SHUFFLE_V1
batches=1,2,3
colours=10,20,30,40
allocations=1:30,2:10,3:40
nonce=3Xq7mB1kZ0pR8vN2sT5wY7cA9dF4gH6jK8lM0nP2qR4
```

Note `colours` lists four ids while `allocations` covers three batches: colour `20` was
offered and went unused. That is a valid draw under `INV-5`.

---

## 3. Hash and display

- `commitmentHash` = SHA-256 over the UTF-8 bytes of the canonical form.
- Stored and compared as **64-character lowercase hex**.
- Comparison is constant-time.
- Projector/print display uses uppercase, abbreviated as first 8 + `…` + last 4:

```
Verification
8E91C4A7…73BD
```

The abbreviation is for a camera and a projector at the back of a hall. Verification always
uses the full 64 characters, published in the verification package.

---

## 4. Why the nonce is load-bearing

It is tempting to hash the allocations alone. That would be broken.

Twenty batches against twenty colours gives `20! ≈ 2.43 × 10¹⁸ ≈ 2⁶¹` possible allocations.
The batch ids and colour ids are public before the ceremony. So an adversary who saw only the
published hash could enumerate permutations, hash each one, and recover the entire hidden
allocation table — leaking every result before the first spin. `2⁶¹` SHA-256 evaluations is
expensive but well inside reach of a motivated attacker with a GPU.

A 32-byte secret nonce raises the preimage search to `2²⁵⁶` and makes the commitment
computationally hiding. The nonce stays secret exactly as long as the results do, and is
released as part of the verification package at completion — at which point it can no longer
hide anything, and its only job is to let others reproduce the hash.

Requirements: 32 bytes, `SecureRandom`, fresh per draw, never logged, never returned by any
API before `status = COMPLETED`.

---

## 5. Verification package

Published at `COMPLETED` (and on the results page / printable record):

```json
{
  "canonicalFormVersion": "RCC-COMMITMENT-V1",
  "drawId": "RCC-2026-001",
  "eventId": 1,
  "lockedAt": "2026-08-10T18:00:03.412Z",
  "algorithm": "RCC_SECURE_SHUFFLE_V1",
  "batches": [1, 2, 3],
  "colours": [10, 20, 30, 40],
  "allocations": [
    { "batchId": 1, "colourId": 30 },
    { "batchId": 2, "colourId": 10 },
    { "batchId": 3, "colourId": 40 }
  ],
  "nonce": "3Xq7mB1kZ0pR8vN2sT5wY7cA9dF4gH6jK8lM0nP2qR4",
  "commitmentHash": "…64 hex chars…"
}
```

An independent verifier rebuilds the nine lines from §2, hashes, and compares to
`commitmentHash` — which they can check against the value photographed on the projector at
lock time. `verification/VerificationService` performs the same check server-side and is what
the admin **Verify Draw** button calls.

---

## 6. What the commitment does and does not prove

Proves:
- the allocation table was fixed before any colour was revealed;
- no allocation was added, removed, or altered after lock;
- the recorded batch and colour sets are the ones the draw ran against;
- the declared algorithm version produced it.

Does **not** prove:
- that the randomness was unbiased — that comes from `SecureRandom` plus the engine's
  distribution tests;
- that the pre-lock eligible batch list was itself honest — that is an administrative
  question the committee settles by approving the participant list before lock;
- anything at all if the hash is not published *before* the first reveal. Publishing the hash
  at lock time, in public, is the whole mechanism. A hash first shown at the end proves
  nothing.
