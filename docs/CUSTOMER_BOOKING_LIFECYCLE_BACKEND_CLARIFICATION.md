# Booking lifecycle: what the customer app should do

Written for the customer app developer. You don't need to know how the backend works inside: each section says
what happens and what the app should do. Updated 2026-12-22.

**How sure each answer is**

| Tag | Meaning |
| --- | --- |
| ✅ Code | I read the backend code, and it does this. |
| 🧪 Test | An automated backend test checks this. |
| 📄 Doc | It's written in an existing API doc, but I didn't re-check the code. |
| ❓ Unknown | Not confirmed yet. Don't rely on it. |
| 🌐 Staging | Checked on the live staging server. **Nothing is checked on staging yet** (see Part 1). |

---

## Part 1: The three new startup APIs on staging

**Short answer: live on staging and tested with a test customer. You can start integrating. Note the 3 differences
listed below.**

- `GET /customers/me/booking-requests/active`
- `GET /customers/me/booking-requests/batch`
- `GET /customers/me/home/service-preview`

**Deployment proof** (AWS ECS, read-only, 2026-12-22):

| Check | Result |
| --- | --- |
| Cluster / service | `bthere-staging-cluster` / `bthere-staging-app` (ap-south-1) |
| Task definition | `bthere-staging-app:24` |
| Running image | `bthere-staging-backend:0b2b6476f8836d41100e26fb2d38721750530eee` |
| Rollout | `COMPLETED`, 1 of 1 tasks running, updated 15:44 (+05:30) |

`0b2b647` contains `fdae442`, which has the three APIs, plus the two commits before it that had been blocked.

**History**

- The deploys of `fdae442` and the two commits before it failed because a backend test broke.
- `0b2b647` fixed that test. The full suite passes locally: 1069 tests, 0 failures, 2 skipped.

### Staging test results (2026-12-22, 🌐 Staging)

Test account: a new synthetic customer, user id 5 (`@carehub.example`), with a test profile. It has **no bookings**.
Only GET calls were made to the three APIs. Staging has no other customers.

**`GET /booking-requests/active`**

| Call | Code | Result |
| --- | --- | --- |
| no params | 200 | `{"items":[],"nextCursor":null,"eventCursor":0,"serverTime":"2026-12-22T10:44:43.038Z"}` |
| `limit=1` | 200 | same shape |
| `limit=0` / `limit=101` | 400 | `"limit must be between 1 and 100"` (problem+json) |
| `cursor=garbage!!` | 400 | `"Invalid cursor"` |
| no token | 401 | |
| admin token | 403 | |

**`GET /booking-requests/batch`**

| Call | Code | Result |
| --- | --- | --- |
| `ids=1,2,999999` | 200 | `{"items":[],"notFound":[1,2,999999],"eventCursor":0,"serverTime":"…"}` |
| `ids=1&ids=2` (repeated) | 200 | `notFound: [1,2]` |
| 51 ids | 400 | `"At most 50 ids per request"` |
| `ids=abc` | 400 | `"For input string: \"abc\""` |
| no `ids` | 400 | ⚠️ plain Spring error, **not** problem+json |

**`GET /home/service-preview`**

| Call | Code | Result |
| --- | --- | --- |
| before the profile was completed | 404 | `"Customer profile has not been completed"` (same as `/services`) |
| `marketId=1` (default, `limit=1`, `limit=10`) | 200 | 1 item: service 1 Caregiver + option 1 Hospital Caregiver, `access.status: ELIGIBLE`, `hasMore: false`, `serverTime` present |
| `limit=11` | 400 | `"limit must be between 1 and 10"` |
| no `marketId` | 400 | ⚠️ plain Spring error, **not** problem+json |
| `marketId=9999` | **404** | `"Active market not found"`. ⚠️ The doc says 400. |

- The `service` and `option` objects in the preview are **exactly the same** as the ones from `/services` and
  `/services/1/options` (compared field by field).
- The staging catalog has only one service with one option, so ordering, the shared-option rule and
  `hasMore: true` could not be seen on staging. They are covered by unit tests only.

**Differences from `docs/CUSTOMER_STARTUP_READ_APIS.md`**

1. An unknown or inactive `marketId` returns **404 "Active market not found"**, not 400. The app should handle both.
2. A missing `ids` or a missing `marketId` returns a plain Spring error body (`timestamp`, `status`, `error`,
   `path`), not `application/problem+json`. The app should check the HTTP status, not the body shape.
3. `ids=abc` returns a raw Java message as `detail`. Show your own text, not `detail`.

**Not tested on staging** (needs bookings or a richer catalog, which this task did not create):

- paging over several pages
- `eventCursor` above 0
- an event arriving while paging
- `items` holding real requests
- another customer's real request IDs in `notFound` (only IDs that don't exist were tested)
- ordering, the shared option, `hasMore: true`
- `NEEDS_DETAILS`, `PENDING_REVIEW`, `REJECTED`, `RESTRICTED`

---

## Part 2: Rules that apply everywhere

1. **"Lost response" never means "half done".** Every save on the server either completes fully or does not
   happen at all (✅ Code). If the app times out, the server either did the whole thing or nothing.
2. **Reads are always up to date.** Once a save has finished, any GET from any phone sees it (✅ Code: there is
   one database and no delayed copies).
3. **So after a timeout:** retry the same call once. If you're still unsure, read the "check" endpoint listed for
   that action below.
4. **Push and WebSocket messages are hints, not the truth.** When one arrives, re-read the booking.
5. **Errors** come as JSON (`application/problem+json`):
   - `status`: the HTTP status
   - `detail`: a readable message
   - `code`: present on some errors; listed below where it matters

---

## Part 3: Each action, step by step

### 3.1 Creating a booking request

`POST /customers/me/booking-requests` with header `Idempotency-Key: <uuid>`

- **The key is required.** Use 1–100 characters; a UUID is best. Without it you get **400**.
- **Make one new UUID per booking attempt.** Keep it until you get a real answer.
- **Timeout?** Send the **same body with the same key** again. You get **201 with the same request**; no second
  booking is created (✅ Code).
- **Same key, different body:** **409** "Idempotency key was used with different inputs". Never reuse a key for a
  different booking.
- The server keeps keys forever, so an old key will never create a new booking.
- **409 "Resolve or cancel the existing active request…"** means the customer already has an open request for this
  service option. Show that request instead.
- Two taps at the same moment are safe; the server handles them one at a time.

### 3.2 Cancelling a request that isn't paid yet

`POST /customers/me/booking-requests/{id}/cancel`

- Allowed while the status is `MATCHING`, `AWAITING_CUSTOMER_CONFIRMATION`, `UNMATCHED` or `EXPIRED`.
- **Calling it again** returns **200 with the same CANCELLED request** (✅ Code). Retrying is always safe.
- Statuses `PAYMENT_PENDING`, `PAYMENT_RECONCILIATION`, `PAYMENT_REVIEW` and later return **409**. The customer
  can't cancel here; a paid booking uses 3.3 instead.
- **Check endpoint:** `GET /booking-requests/{id}`
- ⚠️ **Important:** `GET /booking-requests/{id}/payment-window` still returns `canCancel: true` **after** the request
  is CANCELLED. **Hide the Cancel button when `status` is `CANCELLED`, whatever `canCancel` says.**
- If the provider accepted and the customer paid on another phone at the same moment, cancel returns 409. Re-read
  the request: it is now a paid booking.

### 3.3 Cancelling a paid booking

1. `GET /customers/me/bookings/{jobId}/cancellation-preview` shows the refund amount.
2. `POST /customers/me/bookings/{jobId}/cancel` with body
   `{"reason":"...","note":"...","expectedRefundAmount": <refundAmount from preview>}`

**Replies**

| Reply | Meaning | What the app does |
| --- | --- | --- |
| 200 + receipt | Cancelled | Show the receipt |
| 200 + receipt (on a retry) | It was already cancelled. You get the **same receipt** and **no second refund** (✅ Code). | Show the receipt |
| 409 "The refund amount changed to X" | Time moved into a different refund tier | Show the new amount and ask again |
| 409 `code: CANCELLATION_CLOSED_AFTER_START` | Time-based booking (like a caregiver) whose start time has passed | Remove the Cancel option. If the provider doesn't start, the server cancels with a full refund. |
| 409 `code: EXTENSION_NOT_CANCELLABLE` | This is an extension | Remove the Cancel option |
| 409 "Only a paid booking that has not started can be cancelled" | Not CONFIRMED and paid | Re-read the booking |
| 409 "No refund policy is configured…" | Setup problem | Tell the customer to contact support |

**After a timeout:** call `GET /customers/me/bookings/{jobId}/cancellation`.

- If it returns a receipt, the booking is cancelled. Booking history will also say CANCELLED.
- If it returns 404, nothing happened. History will still say CONFIRMED.

You **can't** get a 404 receipt alongside a CANCELLED history, or a receipt alongside a CONFIRMED history: both are
saved together (✅ Code).

**If the provider cancelled first**, the customer's cancel returns the **provider's** receipt, with
`cancelledBy: PROVIDER`. Show it as "the provider cancelled", not "you cancelled".

### 3.4 Confirming completion

`POST /customers/me/bookings/{jobId}/confirm-completion`

- Works only when the provider has asked for completion, that is when the status is
  `AWAITING_COMPLETION_CONFIRMATION`. Otherwise **409**.
- **Calling it again** returns **200 `{"successful":true,"status":"COMPLETED"}`** (✅ Code). Safe to retry.
- After it succeeds, history can never show `AWAITING_COMPLETION_CONFIRMATION` again (✅ Code).
- **Check endpoint:** `GET /booking-requests/{id}` or booking history.
- ❓ Backend still to check: a repeated confirm runs the payment settlement step again. It should be harmless, but
  I haven't confirmed it yet.

### 3.5 Rating a provider

`POST /customers/me/bookings/{jobId}/ratings`, which returns **201** on success.

- ⚠️ **This one behaves differently.** Rating twice returns **409** "You have already rated this provider for this
  booking", not the saved rating.
- If two taps land at the same moment, one returns 201 and the other 409 "Record conflict".
- **After a timeout:** retry once. **A 409 means it was probably saved.** Confirm with
  `GET /customers/me/bookings/{jobId}/ratings` and look for `rated: true`.
- The GET shows the rating straight away; there is no delay (✅ Code).
- Only `COMPLETED` bookings can be rated; anything else returns 409.

### 3.6 Paying

**Card (Genie)** 📄 Doc: `docs/GENIE_PAYMENTS_API.md`

1. `POST /booking-requests/{id}/confirm` returns `actionUrl`. Open it in a web view.
2. When the web view reaches `returnUrl`, close it. **This does not mean the payment worked.**
3. `POST /booking-requests/{id}/payment/refresh` reads the result:
   - `CONFIRMED`: paid.
   - `AWAITING_CUSTOMER_CONFIRMATION` with `paymentStatus: FAILED`: the customer can try again.
4. Calling `/confirm` again while the payment is pending returns the **same** link, so there's no double charge.

**Saved card:** `POST /booking-requests/{id}/confirm-saved-card` returns one of:

- `launchMode: NONE`: already charged; check `status`.
- `launchMode: REDIRECT`: open `actionUrl` (bank OTP), then call refresh.

**Other rules**

- An unpaid Genie link expires after **15 minutes**.
- After the **first failed payment**, the customer gets **30 minutes** to try again. The provider can extend the
  deadline, up to 5 hours past the original deadline and never past the booking start.
- ❓ **Saving a card** shows a **LKR 1.00** charge on Genie's page. We don't yet know whether Genie gives it back.
- ⚠️ **Staging uses LIVE Genie, not the sandbox** (checked in AWS): `BOOKING_GENIE_ENABLED=true`, `BOOKING_GENIE_SANDBOX=false`, and the API key is set. **A card payment on staging charges a real card with real money.** Don't test card payments on staging until the backend team says so.

### 3.7 Deadlines and the clock

- Use `confirmationExpiresAt` from the request (UTC) as the payment deadline.
- `serverTime` is returned by the new startup APIs, home preview and push data. Use it to work out how far the
  phone clock is off.
- The normal request view and `/payment-window` **don't** return `serverTime` yet.
- `GET /payment-window` is the most accurate check. Note that opening it can also move an overdue request to
  `EXPIRED` or `UNMATCHED` on the spot. That is expected.

---

## Part 4: Status values

**Request `status`**, shown in the request view:

| Status | Meaning for the customer |
| --- | --- |
| `MATCHING` | Looking for a provider |
| `AWAITING_CUSTOMER_CONFIRMATION` | A provider accepted; the customer must pay before the deadline |
| `PAYMENT_PENDING` | Payment started; waiting for the result |
| `PAYMENT_RECONCILIATION` | The result is taking long; the server is checking |
| `PAYMENT_REVIEW` | Payment needs a manual check |
| `CONFIRMED` | Paid and booked |
| `IN_PROGRESS` | Service started |
| `AWAITING_COMPLETION_CONFIRMATION` | The provider says it's finished; the customer should confirm |
| `NO_SHOW_REVIEW` | A no-show claim is being reviewed |
| `COMPLETED` | Done |
| `CANCELLED` | Cancelled (see `outcomeReason`) |
| `UNMATCHED` | No provider accepted in time |
| `EXPIRED` | The customer didn't pay in time |
| `PAYMENT_FAILED` | Payment failed for good |

**`outcomeReason`**, which explains how a request ended:

| Value | Meaning |
| --- | --- |
| `CUSTOMER_CANCELLED` | The customer cancelled |
| `PROVIDER_CANCELLED` | The provider cancelled |
| `CONFIRMATION_TIMEOUT` | The customer didn't pay in time |
| `SYSTEM_AUTO_CANCELLED` | Cancelled automatically, for example because the provider never started |
| `PARENT_BOOKING_CANCELLED` | An extension whose main booking was cancelled |

- When a provider declines, the request doesn't end; the server just tries the next provider.
- If nobody accepts, the status becomes `UNMATCHED`. The app **can't** tell "everyone said no" apart from "nobody
  answered".

**Booking history** (`GET /customers/me/bookings`) shows the booking's own status. It is saved together with the
request status, so the two always match after any action.

---

## Part 5: Missed notifications

1. Store the highest `eventId` you've handled.
2. On app open or reconnect, call `GET /customers/me/booking-events?after=<eventId>`. It returns up to 100 events,
   oldest first. Repeat until it returns an empty list.
3. For each event, re-read the booking it refers to. Handling the same event twice is fine.
4. Events are saved together with the change they describe and aren't deleted, so none can be missed (✅ Code).

---

## Part 6: Other questions you asked

- **Provider changes their profile during a booking:** the booking keeps the same provider. Nothing cancels or
  changes an existing booking.
- **Provider replacement:** **not supported.** If the provider cancels, the booking ends with a refund; it doesn't
  get a new provider. There is one provider per request.
- **Tracking:** starts once the booking is CONFIRMED. See `docs/LIVE_TRACKING_API.md`.
- **Refunds:** paid cancellations put the refund into the customer's wallet or ledger. An automatic refund back to
  the card through Genie is **not built yet**.

---

## Part 7: Not done yet

| Item | Status |
| --- | --- |
| Startup APIs live on staging | ✅ Deployed (`0b2b647`, task definition 24) |
| Staging tests of the 3 APIs | ✅ Done with a customer that has no bookings; 3 small differences (Part 1) |
| Genie on staging | ⚠️ ON and in **live** mode, not the sandbox |
| LKR 1 card check refunded? | ❓ Ask Genie |
| `serverTime` on request view and payment-window | Not built |
| "All declined" vs "no answer" reason | Not built |
| Automatic refund to card | Not built |
| Provider replacement | Not built |
| An open request in `PAYMENT_REVIEW` doesn't block a new request for the same option | Backend gap |

---

## Appendix: Code references (for backend devs)

Paths are under `src/main/java/com/jobhub/`.

| Topic | Code |
| --- | --- |
| Booking request create and idempotency | `service/customer/BookingRequestService.java:242-325`; unique key `uk_booking_request_key` in `entity/job/BookingRequest.java:13` |
| Unpaid cancel | `BookingRequestService.java:850-857` |
| `canCancel` on CANCELLED | `BookingRequestService.java:783` |
| Payment window, which also expires overdue requests | `BookingRequestService.java:777-785` |
| Completion | `BookingRequestService.java:1028-1047` |
| Events feed | `BookingRequestService.java:1080`, `:1146` |
| Paid cancel | `service/customer/BookingCancellationService.java:75-90`, `:225-282`; unique key `uk_job_cancellation_job` |
| Rating | `service/customer/RatingService.java:51-79`; unique key `uk_rating_job_provider` |
| Genie config | `application.properties:84-89`; `infrastructure/compute.tf:160-172`; `variables.tf:70` |
