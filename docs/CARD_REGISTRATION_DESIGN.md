# Card registration tracking

Status: **approved and implemented** (migration `V023__card_registration.sql`, entity `CardRegistration`,
`CardRegistrationService`, `CardRegistrationSweepWorker`). Not deployed.

Change from the reviewed proposal: an extra column `known_card_ids` (TEXT) holds the user's Genie token ids at start,
because Genie's transaction does not say which token it created. It holds token ids only, no card details.

## Problem
`POST /api/v1/me/saved-cards` starts a Genie add-card page (LKR 1.00 verification, `localId = CARD-<uuid>`), but the server
keeps no record of it. So there is no registration id, no status, no protection against starting the page twice, no
duplicate-card check, and the webhook ignores `CARD-` transactions. The app can only reload the saved-card list and guess.

## Table `card_registration` (Flyway V023, MySQL)

| Column | Type | Notes |
|---|---|---|
| `registration_id` | BIGINT PK auto | Returned to the app |
| `user_id` | BIGINT NOT NULL | Owner; every read filters on it |
| `local_id` | VARCHAR(64) NOT NULL UNIQUE | `CARD-<uuid>` sent to Genie |
| `genie_transaction_id` | VARCHAR(64) NULL UNIQUE | Set when Genie creates the page |
| `funding_mode` | VARCHAR(20) NOT NULL | `GENIE` / `GENIE_SANDBOX`, frozen at start |
| `idempotency_key` | VARCHAR(100) NULL | From the `Idempotency-Key` header |
| `status` | VARCHAR(20) NOT NULL | `PENDING`, `SUCCEEDED`, `DUPLICATE`, `FAILED`, `CANCELLED`, `EXPIRED` |
| `card_id` | VARCHAR(64) NULL | Genie token id of the saved (or existing duplicate) card |
| `known_card_ids` | TEXT NULL | Genie token ids before this attempt (comma separated) |
| `checkout_url` | VARCHAR(512) NULL | So a repeat request can return the same open page |
| `expires_at` | TIMESTAMP(6) NOT NULL | Created + 15 minutes (Genie checkout lifetime) |
| `completed_at` | TIMESTAMP(6) NULL | |
| `created_at`, `updated_at`, `version` | | Optimistic locking |

Indexes: `UNIQUE (user_id, idempotency_key)`, `INDEX (user_id, status)`, `INDEX (status, expires_at)` for the sweep.
No card number, expiry, brand or last-4 is stored here; those stay at Genie and are read live.

## API (additive; existing fields unchanged)
- `POST /api/v1/me/saved-cards` — optional `Idempotency-Key` header. The response keeps `actionUrl`, `fields`, `status`,
  `provider`, `launchMode`, `returnUrl` and adds `registrationId`, `expiresAt`.
- `GET /api/v1/me/saved-cards/registrations/{registrationId}` — owner only (404 otherwise):
  `{registrationId, status, cardId, expiresAt, completedAt}`. While `PENDING` it reads the transaction from Genie first.
- The payment return status endpoint answers `ADD_CARD` returns with the same status instead of `UNVERIFIED`.

## Duplicate registration protection and idempotency
1. Same user + same `Idempotency-Key` → same registration (and the same open page while `PENDING`); no new LKR 1 transaction.
2. One open registration per user: a new request while one is `PENDING` and not expired returns that one.
3. Row lock on the user (as top-ups do) so two parallel taps cannot create two pages.

## Duplicate card detection
On success, compare the new token with the user's other Genie tokens on brand + last 4 + expiry month/year.
If one matches: remove the new token at Genie, set status `DUPLICATE` and `card_id` to the existing card. If the removal
fails, keep `SUCCEEDED` and log it (no data loss; the customer sees two identical cards and can delete one).

## Webhook and sweep
- Webhook: a `CARD-` transaction is looked up by `genie_transaction_id`, re-read from Genie (body never trusted) and settled.
  Unknown ids are acknowledged as today (shared sandbox).
- Sweep (every minute): `PENDING` past `expires_at` → re-read from Genie once, then `EXPIRED` if still not confirmed.

## Not included
- No reversal of the LKR 1.00 (still waiting for Genie's answer on whether it is voided automatically).
- No change to bookings, top-ups, wallet or saved-card charges.

## Outcome rule
A card is saved when a token appears that was not in `known_card_ids` (whatever Genie's state, since Genie may void the
LKR 1.00 after storing the card). Otherwise CONFIRMED → SUCCEEDED (no cardId), FAILED → FAILED, CANCELLED/VOIDED →
CANCELLED, still open after `expires_at` → EXPIRED. The sweep runs every 60 s (`cards.registrations.sweep-ms`).

## Tests
Entity round trip on H2, idempotency (same key, different key; parallel taps are serialised by the user row lock), single open registration, webhook settle,
duplicate removal (and removal failure), sweep expiry, owner-only 404, all with Genie mocked.
