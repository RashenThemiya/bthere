# Customer app: booking recovery, duplicates, matching, notifications and payments

Written for the Customer Flutter developer. It answers the 12 sections of your audit request: what the deployed
backend does today, what it guarantees, and what is missing. It replaces the open points in
[CUSTOMER_BOOKING_LIFECYCLE_BACKEND_CLARIFICATION.md](CUSTOMER_BOOKING_LIFECYCLE_BACKEND_CLARIFICATION.md); that
document is still correct where it doesn't conflict with this one. Written 2026-12-25.

Every path starts with `/api/v1`. Customer paths are under `/customers/me` unless shown otherwise.

## How sure each answer is

| Tag | Meaning |
| --- | --- |
| ✅ Staging | Checked on the staging server |
| ✅ Code | I read the deployed source code (and tests where listed); not checked on staging |
| ⚠️ Partial | Works in part, or I couldn't confirm it |
| ❌ Missing | Not supported; needs backend work |

**Deployed code = this source.** Staging runs image `0b2b647` (task definition 24, checked 2026-12-22). That is the
current `master` commit. The only uncommitted changes are docs. So "✅ Code" describes what staging runs.

**No new staging checks were made for this guide, and why:**

- The staging customer (user 5) has no bookings, and creating bookings, customers or payments was not allowed.
- `GET /booking-requests/{id}` and `GET /booking-requests/{id}/payment-window` **can change data** (see §5), so
  they don't count as safe reads.
- Staging uses **LIVE** Genie, so no payment can be tested.
- My AWS session had expired, so I couldn't re-check the deployment today.

Everything below is therefore ✅ Code unless it says ✅ Staging (results from 2026-12-22).

---

## Summary: what blocks commercial release

| # | Problem | Severity |
| --- | --- | --- |
| B1 | The request view (`/active`, `/batch`, `/{id}`) has **no `serviceTypeId`, `optionId`, option name or image**. This causes the "generic service" bug. | 🔴 Blocker (backend change) |
| B2 | `PAYMENT_RECONCILIATION` has **no automatic gateway check**. It stays until a Genie webhook, a customer refresh or an admin acts. The customer can't cancel, and new requests for that option stay blocked. | 🔴 Blocker (backend change) |
| B3 | Staging uses **LIVE Genie**, and there is no test provider set or test OTP mode. Payments can't be tested safely. | 🔴 Blocker for testing (config) |
| B4 | A request in `PAYMENT_REVIEW` (money taken, booking not confirmed) **does not block** a new request for the same option, so the customer could pay twice for one need. | 🟠 Needs a decision, then a small change |
| B5 | Booking push messages **never contain `jobId`**, and have no status or version field. | 🟠 Backend change |
| B6 | The request view has **no `outcomeReason` and no matching deadline** (`expiresAt`). | 🟠 Backend change |
| B7 | The 409 for "already active" has **no `code` and no existing `requestId`**. | 🟠 Backend change |

The full list, ordered by priority, is in §13.

**Good news, confirmed in code and tests:**

- One booking submission can't create two requests.
- Two providers can't both win.
- Wallet funds can't be reserved twice.
- One card payment can't confirm twice.
- Repeating completion can't settle twice.

---

## 1. Booking creation and duplicate prevention

`POST /customers/me/booking-requests` with header `Idempotency-Key`.

| Question | Answer | Tag |
| --- | --- | --- |
| Key scope | Per customer: unique `(user_id, idempotency_key)` (DB constraint `uk_booking_request_key`). The same key space covers create, `/retry` and `/bookings/{jobId}/extensions`. | ✅ Code |
| Key length | 1–100 characters, required; otherwise 400. Use a UUID. | ✅ Code |
| Retention | **Forever.** The key is a column on the request row, and no code deletes it. | ✅ Code |
| Same key + same body after a lost response | Returns **201 with the original request**, in its **current** status. | ✅ Code + test `duplicateCreateReturnsExistingRequestAndChangedPayloadConflicts` |
| …after acceptance, cancel, expiry, payment, completion | Yes, the same request comes back with its current status. Nothing restarts. | ✅ Code |
| Same key + different body | **409** `"Idempotency key was used with different inputs"` (no `code`). The body is compared by SHA-256 of the JSON payload, so field order and values matter. | ✅ Code |
| Same key sent twice at once | Safe. The customer's user row is locked first, so creates run one at a time. The DB unique key is a second guard. | ✅ Code + test `migrationCanBeAppliedTwice…EnforcesIdempotency…` |
| Different keys, same submission (double tap with new UUIDs) | The second one gets **409** "Resolve or cancel the existing active request for this option before creating another", **but only while** the first is `MATCHING`, `AWAITING_CUSTOMER_CONFIRMATION`, `PAYMENT_PENDING` or `PAYMENT_RECONCILIATION` (see §2 for the gaps). | ✅ Code |
| Does a replay re-send offers or notifications? | **No.** A replay returns the saved request before any dispatch code runs. | ✅ Code |
| Look up a request by its key without POSTing | ❌ No such endpoint. Re-sending the same POST with the same key and body is safe and does the same job. | ❌ Missing |
| Key expired, outcome unknown | Keys don't expire. If the app lost the key itself, call `GET /customers/me/booking-requests/active` and look for a request with the same option and time. | ✅ Code |

**App rule:** create one UUID per booking attempt and store it **with the full request body** before sending. On
timeout or app restart, send the same body with the same key.

## 2. Multiple active booking requests

| Question | Answer | Tag |
| --- | --- | --- |
| Several active requests at once? | **Yes**, if they are for **different options**. | ✅ Code |
| Two active requests for the same option? | **No**, while one is in `MATCHING`, `AWAITING_CUSTOMER_CONFIRMATION`, `PAYMENT_PENDING` or `PAYMENT_RECONCILIATION`. Other statuses don't block. | ✅ Code |
| Different location, date, time, duration or provider? | **Don't matter.** The check uses only customer + `optionId`. | ✅ Code |
| Same option through a different parent service? | Still blocked: the check uses `optionId` only, not `serviceTypeId`. | ✅ Code |
| Open vs Direct | Same rule for both. | ✅ Code |
| Across devices and simultaneous taps | Enforced. Creates lock the customer's row, so the check and the insert happen together. | ✅ Code |
| Returns the existing request ID? | ❌ **No.** It's a 409 with only a text `detail`; no `code`, no ID. Find it with `/active` (filter by option). | ❌ Missing (B7) |
| `PAYMENT_REVIEW` blocks a new request? | ❌ **No.** This is still true and **not intentional**. `PAYMENT_REVIEW` means money arrived but the booking couldn't be confirmed (late or duplicate payment). Allowing a new request can make the customer pay twice. The fix is one word in the status list, after the business agrees. | ❌ Missing (B4) |
| Extensions | An extension of a booking uses the same option, so it gets the same 409 if the customer has another open request for that option. | ✅ Code |

## 3. Provider matching and request expiry

**Settings are per service option** (admin "booking request policy"). Defaults if the admin didn't change them:

| Setting | Default | Meaning |
| --- | --- | --- |
| `matchingTimeoutSeconds` | 600 (10 min) | Total time to find a provider; becomes the request's `expiresAt` |
| `offerTimeoutSeconds` | 60 | How long each round of providers has to answer |
| `offerGroupSize` | 20 | Open requests: providers rung at the same time per round. Direct: always 1 |
| `confirmationTimeoutSeconds` | 120 | Time to pay after a provider accepts |
| `maximumRadiusKm` | 50 | Search radius limit |

⚠️ I couldn't read the staging values; the admin can see them at
`GET /admin/service-options/{optionId}/booking-request-policy`.

**How matching works** (✅ Code)

1. At creation, the server searches once and saves up to **100 candidate providers** in order.
2. It rings the first group (Open: up to 20; Direct: the one chosen provider).
3. When a round ends because everyone declined or the 60 s passed, it rings the next group.
4. **Each provider is offered once per request.**
5. The list is **not** refreshed, the radius is **not** widened, and nothing retries automatically.
6. When the list runs out, or `matchingTimeoutSeconds` passes → status **`UNMATCHED`**, push `BOOKING_UNMATCHED`.
7. The first provider to accept wins. The others' offers are cancelled.

| Question | Answer | Tag |
| --- | --- | --- |
| Matching deadline in the response | ❌ **No.** The request's `expiresAt` is not in the view. `offerExpiresAt` is only the **current round's** end. | ❌ Missing (B6) |
| Direct provider declines | `UNMATCHED` straight away (only one candidate). | ✅ Code |
| Direct provider doesn't answer | `UNMATCHED` when the offer ends. | ✅ Code |
| Direct becomes Open automatically | **No.** | ✅ Code |
| Is `UNMATCHED` always the end of failed matching? | **Yes.** | ✅ Code |
| Is `EXPIRED` only for payment? | **Yes**, `outcomeReason: CONFIRMATION_TIMEOUT`. It is also used when a card payment fails **after** the pay deadline has passed. | ✅ Code |
| Declined vs no answer vs no providers | ❌ Can't be told apart. `UNMATCHED` has no `outcomeReason`. | ❌ Missing |
| Retry `UNMATCHED` | **Open requests only:** `POST /booking-requests/{id}/retry` (header `Idempotency-Key`, optional body `{"extraAmount":…}`). It creates a **new request ID**, reuses the original details and skips providers who declined. **Direct** requests can't be retried; create a new request. | ✅ Code |
| Reuse booking details | The server reuses them for `/retry`. For a new request, the app must send the details again (it should keep them locally). | ✅ Code |

**Status changes**

```
MATCHING ──accept──▶ AWAITING_CUSTOMER_CONFIRMATION ──pay──▶ (PAYMENT_PENDING ─▶) CONFIRMED ─▶ IN_PROGRESS
   │                      │            │                         │   └─15 min─▶ PAYMENT_RECONCILIATION
   │                      │            └─deadline─▶ EXPIRED      └─fail, time left─▶ back to AWAITING…
   ├─no one / timeout─▶ UNMATCHED ──retry (Open)─▶ new request
   └─cancel─▶ CANCELLED (also from AWAITING…, UNMATCHED, EXPIRED)
IN_PROGRESS ─▶ AWAITING_COMPLETION_CONFIRMATION ─▶ COMPLETED
Late, duplicate or bad payment ─▶ PAYMENT_REVIEW (admin)  ·  admin "resolve unpaid" ─▶ PAYMENT_FAILED
```

**What the customer may do in each status**

| Status | Allowed actions |
| --- | --- |
| `MATCHING` | cancel |
| `AWAITING_CUSTOMER_CONFIRMATION` | pay, change payment method (until a card checkout starts), cancel |
| `PAYMENT_PENDING` | reopen the same checkout, refresh |
| `PAYMENT_RECONCILIATION` | refresh only |
| `UNMATCHED` | retry (Open), cancel |
| `EXPIRED` | cancel (just to close it) |

The view has **no "allowed actions" field**. ❌ The app works these out from `status` and `paymentStatus`.

## 4. Data available for restoring a request

**Endpoints that return the request view** (`View`): `GET /booking-requests/active`, `GET /booking-requests/batch`
and `GET /booking-requests/{id}`. Create, retry, cancel, confirm-wallet and refresh return it too.

**Fields in the view**

| Field you asked about | In the view? |
| --- | --- |
| `requestId`, `status`, `selectionMode`, `marketId` | ✅ always |
| `serviceTypeId`, `optionId` | ❌ **not returned** (stored on the server, not exposed) |
| Service name, option name, option image | ❌ not returned |
| `providerId` | ⚠️ only while an offer is pending or accepted. It is **null** after payment, cancel or expiry. |
| Provider public info (name, photo, rating) | ❌ not in the view. Use the booking detail once `jobId` exists. |
| Booking location, preferences, filters | ❌ not returned |
| `startDatetime` / `expectedEndDatetime` (market time) and `*Utc`, `marketTimezone` | ✅ always |
| Duration | Work it out from start and end |
| `outcomeReason` | ❌ not in the view; only in `GET /payment-window` |
| Matching deadline | ❌ (see §3) |
| `offerExpiresAt` | ✅ while an offer round is running |
| `confirmationExpiresAt` (pay deadline) | ✅ after acceptance |
| `expectedAmount`, `currencyCode`, fee fields, `extraAmount` | ✅ once a quote exists |
| `paymentStatus`, `paymentMethod`, `paymentFundingMode` | ✅ |
| `jobId` | ✅ once a provider accepts |
| `cancellation` (who cancelled, refund) | ✅ after cancellation |
| `autoCancelAt`, `autoCancelHold`, `extendsJobId` | ✅ where they apply |

**A workaround you can use today:** `GET /customers/me/booking-requests?page=0&size=20` (the profile "View all"
list) returns, for each request, `requestId`, `jobId`, `status`, `serviceTypeId`, `serviceName`, `optionId`,
`optionName`, times and amount. Join it by `requestId` to get names. For the image, look the option up in the
catalog (`/services/{id}/options`).

**Example: request view, `AWAITING_CUSTOMER_CONFIRMATION`** (sanitized; field names as in the code)

```json
{
  "requestId": 812, "status": "AWAITING_CUSTOMER_CONFIRMATION", "selectionMode": "OPEN_REQUEST",
  "offerId": 4410, "providerId": 37, "offerExpiresAt": "2026-12-25T08:01:00Z",
  "confirmationExpiresAt": "2026-12-25T08:03:00Z", "jobId": 905,
  "paymentStatus": "NOT_STARTED", "expectedAmount": 4500.00, "currencyCode": "LKR",
  "platformFeePercentage": 10.00, "platformFee": 450.00, "providerEarnings": 4050.00,
  "settlementStatus": null, "settlementOperationId": null, "paymentFundingMode": null, "paymentMethod": "CARD",
  "actualStartedAt": null, "actualFinishedAt": null, "completionConfirmedAt": null,
  "marketId": 1, "marketTimezone": "Asia/Colombo",
  "startDatetime": "2026-12-26T09:00:00", "expectedEndDatetime": "2026-12-26T17:00:00",
  "startDatetimeUtc": "2026-12-26T03:30:00Z", "expectedEndDatetimeUtc": "2026-12-26T11:30:00Z",
  "autoCancelAt": null, "autoCancelHold": null, "cancellation": null, "extraAmount": null, "extendsJobId": null
}
```

**How other statuses differ**

| Status | Differences from the example |
| --- | --- |
| `MATCHING` (Open) | `jobId`, `confirmationExpiresAt` are null. `offerId`/`providerId` show only the **first** pending offer of the round. `expectedAmount` is that provider's quote. |
| `MATCHING` (Direct) | Same, with `selectionMode: "DIRECT_REQUEST"` and the chosen provider |
| `PAYMENT_PENDING` | `paymentStatus: "PENDING"`, `paymentFundingMode: "GENIE"` |
| `PAYMENT_RECONCILIATION` | Same as `PAYMENT_PENDING`, but the status differs |
| `PAYMENT_REVIEW` | `paymentStatus: "REFUND_REVIEW"`; offer fields null |
| `UNMATCHED` | Offer fields null; `jobId` null |
| `EXPIRED` | Offer fields null; `jobId` set (the reserved job is cancelled) |
| `CANCELLED` | Offer fields null; `cancellation` is filled in if it was a paid booking |
| `CONFIRMED` | `paymentStatus: "PAID"` (card) or `"RESERVED"` (wallet); `providerId` is **null**, so read the provider from the booking (`jobId`) |

`/active` wraps the views as `{"items":[View…],"nextCursor":null,"eventCursor":0,"serverTime":"…"}`. `/batch`
returns `{"items":[…],"notFound":[ids],"eventCursor":…,"serverTime":"…"}` (✅ Staging, empty results only).

**Catalog changes and markets** (✅ Code)

- The request keeps only **IDs** from booking time (inside its saved payload), not names or images.
- Names in the "View all" list come from the **current** catalog. A renamed option shows its new name. A deleted
  one shows `null`.
- The request view never reads the catalog, so a disabled or removed option **doesn't** stop a request from being
  read, paid or cancelled.
- Requests belong to the customer, not to the selected market. **Changing the market doesn't hide them.**

## 5. Restarting the app and recovery

| Question | Answer | Tag |
| --- | --- | --- |
| Source of truth for all active requests | `GET /booking-requests/active` (statuses `MATCHING`, `AWAITING_CUSTOMER_CONFIRMATION`, `PAYMENT_PENDING`, `PAYMENT_RECONCILIATION`, `PAYMENT_REVIEW`) | ✅ Code |
| Source of truth for one request | `GET /booking-requests/{id}`. It also applies any pending timeouts first (see below). | ✅ Code |
| A new request shows up straight away? | **Yes.** There is one database with no delayed copies. | ✅ Code |
| Can a request disappear for a while? | **No.** It leaves `/active` only when its status changes to a non-active one. | ✅ Code |
| Missing vs temporary failure | A **404 or `notFound` entry is final**: the ID doesn't exist or isn't this customer's (both look the same). Network errors, 5xx and 401 are temporary, so retry. | ✅ Code |
| Paging while statuses change | Paging goes by `requestId` ascending, with no snapshot. A request that becomes active after you passed its spot shows up next time. Use `eventCursor` to catch up. | ✅ Code |
| Another device, same account | Yes. Everything is per customer. | ✅ Code |

**Note: some GETs can change data.** `GET /booking-requests/{id}` and `GET /payment-window` first apply any
timeout that is due. That can move a request to `UNMATCHED` or `EXPIRED`, or ring the next group of providers.
This is expected and safe, but these calls aren't purely read-only. `/active` and `/batch` are read-only; a
background job applies timeouts every 5 s anyway.

**Events feed:** `GET /customers/me/booking-events?after=<eventId>` returns up to 100 events, oldest first.

- Events are saved in the same transaction as the change they describe. No code deletes them.
- Each item looks like this:

  ```json
  {"eventId":1203,"userId":5,"requestId":812,"offerId":null,"jobId":null,"eventType":"PROVIDER_ACCEPTED",
   "createdAt":"…","expiresAt":"…","deliveryStatus":"DELIVERED","deliveryAttempts":1,"nextDeliveryAt":"…"}
  ```

- ⚠️ `jobId` is always null on booking events (B5). Use `requestId`.

**Full recovery steps** (use after a missed push, a reconnect or an app restart)

1. `GET /booking-requests/active` and page until `nextCursor` is null. Save the `eventCursor` from the first page.
2. For request IDs the app had saved that are no longer in the list, call `GET /booking-requests/batch?ids=…` to
   see their final status.
3. From then on, follow `GET /booking-events?after=<eventCursor>` and re-read each `requestId` that appears.

## 6. Notifications

Every booking event creates an inbox row and a push to the customer's devices.

**Push data fields:** `eventId`, `requestId`, `type`, `serverTime`, `notificationId`, `offerId` (if any) and
`expiresAt` (if any). Visible types also carry `title` and `body`.

- ❌ No `jobId` (B5).
- ❌ No status or version field.

**Example**

```json
{"data":{"eventId":"1203","requestId":"812","type":"PROVIDER_ACCEPTED","serverTime":"2026-12-25T08:01:02Z",
 "notificationId":"77","offerId":"4410","expiresAt":"2026-12-25T08:03:00Z",
 "title":"Provider found","body":"Confirm and pay to secure your booking."}}
```

| Event | Customer `type` | Extra info |
| --- | --- | --- |
| Provider accepted | `PROVIDER_ACCEPTED` | `expiresAt` = pay deadline |
| Direct provider declined, or nobody accepted | `BOOKING_UNMATCHED` (no separate "declined" event) | |
| Payment needed | covered by `PROVIDER_ACCEPTED` | |
| Pay deadline extended by the provider | `PAYMENT_DEADLINE_EXTENDED` | `expiresAt` = new deadline |
| Payment failed (retry window opened) | `PAYMENT_FAILED` | `expiresAt` = new deadline |
| Pay deadline passed | `BOOKING_EXPIRED` | |
| Payment taking long (reconciliation) | `PAYMENT_REVIEW_REQUIRED` | |
| Payment went to review, or a duplicate payment | `BOOKING_PAYMENT_REVIEW`, `DUPLICATE_PAYMENT_REVIEW` | |
| Admin marked unpaid | `BOOKING_PAYMENT_FAILED` | |
| Cancelled (customer, provider or system) | `BOOKING_CANCELLED`, `BOOKING_AUTO_CANCELLED` | |
| Confirmed (paid) | `BOOKING_CONFIRMED` | |
| Started, completion asked, completed | `BOOKING_STARTED`, `COMPLETION_REQUESTED`, `BOOKING_COMPLETED` | |

**Delivery rules** (✅ Code)

- Sent to up to **10 active customer-app devices**.
- Retried up to **8 times**, waiting at most 60 s between tries.
- **Dropped after 1 hour.** Events with an `expiresAt` are dropped at that time.
- Duplicates are possible on retries.
- Pushes go out in event order, but phones may receive them out of order.
- **Nothing depends only on polling:** every state change above writes an event.
- Timeout events (`UNMATCHED`, `EXPIRED`, reconciliation) are written by the background job within about 5 s of
  the deadline.

**App rule:** treat a push as a hint. Re-read `GET /booking-requests/{requestId}` before showing a state or
enabling pay or cancel. Matches your plan.

## 7. Actions at the same moment

Every one of these actions first takes a database **write lock on the booking request row**. So they run one after
another, never half-applied (✅ Code). The entity also has an `@Version` column.

| At the same moment | Who wins | What the loser gets |
| --- | --- | --- |
| Provider accepts vs customer cancels | Whoever locks first. If cancel was first, the accept gets **409** "Offer is no longer available". If accept was first, the cancel still works (unpaid) and cancels the reserved job. | 409 / 200 |
| Accept vs matching timeout | The accept checks the deadline under the lock. After the deadline it gets 409 "Offer is no longer available". | 409 |
| Two providers accept the same Open request | **Only one** is assigned. The other gets **409** "Already accepted by another provider". | ✅ test `twoConcurrentProvidersCreateExactlyOneReservationAndRevokeTheLoser` |
| Customer cancels vs pays | If pay was first, cancel gets **409** "Payment or confirmed booking requires reconciliation/refund…". If cancel was first, pay gets **409** "Customer confirmation expired or provider has not accepted". | 409 |
| Deadline passes vs pay | Pay checks the deadline under the lock. **A checkout already started before the deadline is still honoured** if the money arrives later. | 409 |
| Provider extends vs deadline passes | Extending needs an open, unexpired window; otherwise **409**. | 409 |
| Cancel twice from two devices | **Idempotent:** the second call returns 200 with the same `CANCELLED` request. | ✅ Code |
| Provider accepts after a successful cancel | **No**, it gets 409. | ✅ Code |

The 409s above have **no `code`**; only `detail` text. After any 409, re-read the request.

**Interrupted cancel:** send the same cancel again (safe), or read `GET /booking-requests/{id}`. For paid bookings,
use `GET /customers/me/bookings/{jobId}/cancellation`, as in the earlier doc §3.3.

## 8. Payment deadlines

| Question | Answer | Tag |
| --- | --- | --- |
| Deadline field | `confirmationExpiresAt` (UTC, ISO-8601) on the view and on `/payment-window` | ✅ Code |
| Server clock | `serverTime` on `/active`, `/batch`, home preview and push data. ❌ Not on `/{id}` or `/payment-window`. | ⚠️ |
| First window | `confirmationTimeoutSeconds` after acceptance (default 120 s) | ✅ Code |
| After a failed payment | Once only: `max(deadline, now + 30 min)`, never past the service start | ✅ Code + test `repeatedCardFailuresDoNotResetRetryWindow…` |
| Provider extension | Up to `paymentDeadlineLimit` (= first deadline + 5 h), before the start | ✅ Code |
| How to spot an extension | `PAYMENT_DEADLINE_EXTENDED` push, or a later `confirmationExpiresAt`. `/payment-window` also gives `paymentDeadlineLimit` and `paymentRetryStartedAt`. | ✅ Code |
| Do view and payment-window agree? | Yes. They read the same row, in the same transaction, with the same timeout check. They can only differ if read at different moments; then trust the newer read. | ✅ Code |
| Does reopening a screen change the deadline? | **No.** Only a failure, a provider extension or the payment result change it. | ✅ Code |
| Payment blocked after expiry, even at the same moment | **Yes**, checked under the row lock. | ✅ Code |

## 9. Payment safety and double charges

**Wallet** (`POST /booking-requests/{id}/confirm-wallet`)

- Reserving uses a unique ledger key `BOOKING:{jobId}:RESERVE`, under the row lock, so it can't reserve twice.
- Reserving and confirming happen in one transaction.
- Repeating it after success returns the confirmed request (✅ Code + test
  `concurrentConfirmationAndCompletionPostOnce…`).
- **Lost response:** call it again, or read `GET /booking-requests/{id}`: `CONFIRMED` with `paymentStatus: RESERVED`
  means it worked.
- If the balance is too low: **409** `code: INSUFFICIENT_WALLET_FUNDS`, with `requiredAmount`, `availableAmount`
  and `shortfall`. The first such failure opens the 30-minute retry window.

**Hosted Genie checkout** (`POST /booking-requests/{id}/confirm`)

- Calls happen one at a time (row lock).
- While `PAYMENT_PENDING`, calling it again **returns the saved checkout**: no new Genie transaction and no new
  charge. Asking for a different card method returns 409.
- A new order (`BR-<uuid>`) is created only from `AWAITING_CUSTOMER_CONFIRMATION`, so only after a failed attempt.
- An unpaid Genie link expires after 15 minutes. The request then moves to `PAYMENT_RECONCILIATION` (see B2).
- ⚠️ **Edge case, not verified:** Genie is called inside the database transaction. If the save fails after Genie
  has created the transaction, our order ID is lost. A later payment for it would hit "Payment order not found" and
  need a manual check. This is rare (it needs a database failure at commit).
- **After the app is killed during checkout:** read the request. If `PAYMENT_PENDING` or `PAYMENT_RECONCILIATION`,
  call `POST /payment/refresh`. Reopening `/confirm` gives the same link.

**Saved card** (`POST /booking-requests/{id}/confirm-saved-card`)

- One charge per order. Repeating while `PAYMENT_PENDING` returns the saved result; no new charge.
- If the charge result isn't known yet, the order is kept, and the webhook, refresh or admin settle it.
- **Changing method:** only before any card order exists. ⚠️ After a failed **card** attempt, the customer **can't
  switch to wallet**. Only a failed wallet attempt can switch to card.

**Between devices and payment methods**

- Each request has **one** payment method, saved on the request.
- `confirm-wallet` refuses CARD requests and `confirm` refuses WALLET requests.
- Changing the method is refused once a card order exists.
- Card payment messages from Genie can't fund a wallet request.

So two devices, or wallet plus card, **can't both succeed**. All of this is enforced with DB row locks and unique
keys:

- request `payment_order_id` is unique;
- payment notices are unique per `(paymentId, statusCode)`;
- wallet operation keys are unique.

Test: `concurrentDuplicatePaymentCallbacksConfirmOnlyOnce`.

**If money arrives twice anyway** (for example, the customer paid an old link): the second payment is recorded and
goes to `PAYMENT_REVIEW` or `DUPLICATE_PAYMENT_REVIEW` for a manual refund. ❌ There is **no automatic refund to
the card**.

**Completion and settlement** (resolves the earlier ❓): confirming completion again **does not pay the provider
twice**. Settlement uses the unique ledger key `BOOKING:{jobId}:SETTLE`, and a repeat returns the existing record
(✅ Code + tests `concurrentSettlementCreditsOnce…`, `…CompletionSettlesSyntheticFundsOnce`).

## 10. `POST /booking-requests/{id}/payment/refresh`

| Question | Answer |
| --- | --- |
| Safe to repeat or auto-retry after a token refresh? | **Yes.** |
| Creates a checkout, charge, wallet deduction, request or dispatch? | **No.** It only *reads* the transaction from Genie with our API key. |
| What it can finish | Card paid → `CONFIRMED` (and starts tracking). Failed or cancelled → back to `AWAITING_CUSTOMER_CONFIRMATION` with a retry window, or `EXPIRED` if no time is left. Chargeback → frozen for review. Late or duplicate success → `PAYMENT_REVIEW`. |
| When it does nothing | Status isn't `PAYMENT_PENDING` or `PAYMENT_RECONCILIATION`, the payment isn't Genie, or there's no transaction yet. It returns the view either way. |
| Rate limits | None in the code. Suggestion: call it once when the app returns from the web view, then every 5–10 s for up to 2 minutes, then only when the customer asks. |
| Gateway timeout or Genie error | The request stays as it was. Retry later. Never start a new payment while the status is `PAYMENT_PENDING` or `PAYMENT_RECONCILIATION`. |

Every check is under the row lock and uses the unique notice, so a webhook and a refresh arriving together apply
the result only once (✅ Code + test above).

**After an interruption, payment is confirmed only when** the request (via `/{id}` or refresh) shows `CONFIRMED`
with `paymentStatus` `PAID` or `RESERVED`. The web view reaching `returnUrl` doesn't prove anything.

## 11. Error codes

All errors use `application/problem+json`. **Most booking 409s have no `code`**, only `detail`. The fixed codes
that exist are marked.

| Case | HTTP | `code` / `detail` | App action |
| --- | --- | --- | --- |
| Missing or bad `Idempotency-Key` | 400 | "Idempotency-Key of 1–100 characters is required" | Fix the client |
| Same key, different body | 409 | "Idempotency key was used with different inputs" | Make a new key only if this really is a new booking |
| Expired key | n/a | Keys never expire | |
| Already have an active request for the option | 409 | "Resolve or cancel the existing active request…" | Find it with `/active` |
| Already accepted (provider side) | 409 | "Already accepted by another provider" | |
| Request cancelled, expired or unmatched (on pay) | 409 | "Customer confirmation expired or provider has not accepted" | Re-read |
| Cancel not allowed (paid or pending) | 409 | "Payment or confirmed booking requires reconciliation/refund…" | Re-read; use paid cancel |
| Retry not allowed | 409 | "Only an unmatched OPEN_REQUEST without a booking can be retried" | |
| Start time passed | 409 | "Booking start time has passed" | |
| Card checkout already open with another method | 409 | "Checkout already started with another card method" | Reuse the open checkout |
| Wrong pay endpoint for the method | 409 | "Use confirm-wallet for a WALLET request", "This request does not use WALLET" | |
| Can't change method | 409 | "Payment method cannot be changed after a card checkout starts…" | |
| Not enough wallet balance | 409 | **`INSUFFICIENT_WALLET_FUNDS`** + amounts | Top up or switch to card |
| Booking requests off for the option | 409 | "Booking requests are not enabled for this option" | |
| Gateway not set up | 503 | "…not configured" / unavailable | Try later |
| Record changed at the same moment | 409 | "The record changed; reload it before retrying" | Re-read |
| DB uniqueness conflict | 409 | "Record conflict" | Re-read |
| Not yours, or doesn't exist | 404 | "Booking request not found" | Treat as gone |
| Paid cancel codes | 409 | **`CANCELLATION_CLOSED_AFTER_START`**, **`EXTENSION_NOT_CANCELLABLE`** | See earlier doc §3.3 |
| Extension codes | 409 | **`BOOKING_NOT_EXTENDABLE`**, **`EXTENSION_IN_PROGRESS`**, **`ALREADY_EXTENDED`** | |
| Field validation | 400 | **`VALIDATION_FAILED`** + `errors` | |
| Not signed in, or wrong role | 401 / 403 | | Refresh token or sign in |
| Server error | 5xx | | Retry with backoff; read before repeating |

Some 400s (a missing query parameter) come as plain Spring error bodies, not problem+json. Check the HTTP status
first.

## 12. Staging and testing

| Item | Status |
| --- | --- |
| Code described here deployed on staging | ✅ `0b2b647`, task definition 24 (checked 2026-12-22) |
| Checked on staging | Only the empty-result reads in the earlier doc, Part 1 |
| Tested by automated tests (same-moment actions, lost responses, single settlement) | ✅ Tests named above. The full suite passed at `0b2b647`: 1069 tests, 0 failures. |
| Same-moment and lost-response tests on staging | ❌ Not done |
| Genie mode on staging | ⚠️ **LIVE**: `BOOKING_GENIE_SANDBOX=false`. Card payments charge real cards. |
| Safe wallet, saved-card or hosted-checkout testing | ❌ Not available. Wallet could be tested if a test wallet were funded through the admin. Card testing needs the Genie sandbox. |
| Requests go to real providers? | Staging providers are test accounts made by the team (see the caregiver test accounts). There is no "test only" provider flag. |
| Test customer and provider accounts | Exist (staging customer 5; provider test accounts). Ask the backend team for logins. |

**To test safely, the backend team needs to:**

1. switch staging to the Genie sandbox, or turn card off for a test option;
2. fund a test customer wallet through the admin;
3. set a short `matchingTimeoutSeconds` on a test option;
4. agree on which provider accounts accept offers.

## 13. Backend defects and improvements, by priority

| P | Item | Why | Size |
| --- | --- | --- | --- |
| P0 | Add `serviceTypeId`, `optionId`, service and option name and icon to the request view (B1) | Recovery shows the wrong service | Small |
| P0 | Background reconciliation of `PAYMENT_RECONCILIATION` with Genie, and a final rule for when no transaction exists (B2) | Requests can stay stuck; the option stays blocked; the customer can't cancel | Medium |
| P0 | Staging payment test mode: Genie sandbox, or turn card off (B3) | No safe payment testing | Config |
| P1 | Add `PAYMENT_REVIEW` to the statuses that block a new request, after business approval (B4) | Risk of paying twice for one need | Tiny |
| P1 | Put `jobId` on booking events and push; add `status` (B5) | Push routing after acceptance | Small |
| P1 | Add `outcomeReason`, matching `expiresAt` and `serverTime` to the view and payment-window (B6) | Correct countdowns and final screens | Small |
| P1 | Give the duplicate-active 409 a `code` (e.g. `ACTIVE_REQUEST_EXISTS`) and `existingRequestId` (B7) | Smooth recovery | Small |
| P1 | Fixed `code` values for booking 409s (expired, not accepted, already accepted, pay window expired…) | App doesn't have to parse text | Small |
| P2 | Store the Genie order before calling Genie (outbox), so a failed save can't lose a transaction | Rare lost-payment risk | Medium |
| P2 | `canCancel` must be false when `CANCELLED` | Known wrong flag | Tiny |
| P2 | `UNMATCHED` reason (all declined / no answer / no candidates) | Better wording for the customer | Small |
| P2 | Allow switching card to wallet after a failed card attempt, once the order is final | Customer stuck on card | Small |
| P2 | Look up a request by idempotency key | Nice to have; resending the POST already works | Small |
| P3 | Automatic refund to the card; Genie LKR 1 card check | Money goes back to the wallet today | Medium |
| P3 | problem+json for missing-parameter 400s | Consistency | Tiny |

## Appendix: code evidence

Paths under `src/main/java/com/jobhub/`.

| Topic | Code |
| --- | --- |
| Create, idempotency, active-option check | `service/customer/BookingRequestService.java` `createRound` (`uk_booking_request_key` in `entity/job/BookingRequest.java`) |
| Matching and dispatch | `BookingRequestService` `dispatch`, `tick`; defaults in `entity/job/BookingRequestPolicy.java`; worker `config/BookingRequestExpiryWorker.java` (5 s) |
| Accept and decline | `BookingRequestService` `accept`, `decline` |
| Request view fields | `dto/job/BookingRequestsApi.java` `View` |
| Active, batch, events | `BookingRequestService` `active`, `batch`, `events`; `controller/customer/CustomerBookingRequestController.java` |
| Card, saved card, refresh, webhook | `BookingRequestService` `confirm`, `confirmSavedCard`, `refreshPayment`, `applyNotice` |
| Wallet reserve and settle keys | `service/finance/WalletService.java` `reserve`, `settleRequestBooking` |
| Push payload and delivery | `service/customer/BookingPushGateway.java`, `BookingPushDelivery.java` |
| Error mapping | `exception/GlobalExceptionHandler.java` |
| Tests | `BookingRequestServiceTest`, `BookingRequestPersistenceTest`, `GroupedOfferConcurrencyTest`, `WalletRequestPersistenceTest`, `CardSettlementPersistenceTest` |
