# Customer booking lifecycle: backend clarification

Date: 2026-12-22. Source revision: `fdae442` (master).

How sure each finding is:

- **[DOC]**: written in an existing API doc.
- **[SRC]**: confirmed by reading the backend source (file and line given).
- **[TEST]**: covered by an existing unit test.
- **[STAGING]**: seen on staging. **Nothing in this report is [STAGING]** (see Part 1).

Paths below are relative to `src/main/java/com/jobhub/`.

---

## Part 1: Staging verification of the startup read APIs

### 1.1 Deployment status: NOT DEPLOYED

The evidence is the public GitHub Actions API for `RashenThemiya/bthere`.

| Commit | Workflow "Build and deploy staging to ECS" | Date (UTC) |
| --- | --- | --- |
| `fdae442` fix (adds the 3 endpoints) | **failure** at step `mvn -B test`; the AWS, ECR and ECS steps were skipped | 2026-12-21 21:38 |
| `5e5e693` schema drift repair | **failure** | 2026-12-18 |
| `8cf685b` chat presence | **failure** | 2026-12-17 |
| `80abfe4` transactional notifications | **success** (last good deploy) | 2026-12-16 |

The "Build and publish Docker image" workflow for `fdae442` also failed.

**So staging most likely still runs `80abfe4`.** It has neither the three startup endpoints nor the chat presence
and schema repair changes. I could not confirm the running task definition directly, for three reasons:

- AWS CLI has no credentials on this machine (`NoCredentials`), and the AWS MCP server timed out.
- `gh` is not installed. The CI job logs need authentication, so I can't see which test failed in CI.
- `/actuator/info` on `staging-api.bthere.site` needs authentication (401).

**Why it failed:** running the suite locally reproduced the CI failure. Twenty tests in `JobhubApplicationTests` errored because the Spring
context could not start. Two beans added in recent commits were never given mocks in that test:

- `ChatPresenceRepository`, added in `8cf685b`
- `UpdateModeSchemaRepair`, added in `5e5e693`; it needs a `JdbcTemplate`, which the test context does not have

The fix adds both as mocks in the test only. With it, the full suite passes: 1069 run, 0 failures, 2 skipped. The
fix is not committed yet.

### 1.2 Endpoint checks on staging: BLOCKED

- Without a token, all three paths return **401**. That says nothing about deployment, because security rejects any
  unauthenticated `/customers/me/**` request.
- I had no customer token to test with. The synthetic customers 49/50 had their passwords only in an earlier
  session's scratchpad, which no longer exists. Resetting a password through the admin API would change the
  database, which this task does not allow.
- Testing would be pointless anyway until a build that contains the endpoints is deployed.

These items are therefore **not verified**:

- real HTTP codes and responses
- cursor pagination
- `eventCursor` taken before the rows are read
- `notFound` for another customer's IDs
- home preview order and eligibility states
- comparison with `docs/CUSTOMER_STARTUP_READ_APIS.md`

What *is* verified locally:

- **[TEST]** `BookingRequestServiceTest` and `HomePreviewServiceTest` (added in `fdae442`).
- **[SRC]** The routes exist at `controller/customer/CustomerBookingRequestController.java:23,26`. `/active` and
  `/batch` are declared before `/{id}`, so they are not treated as an ID.

To unblock:

1. Fix the failing test and get a green deploy.
2. Create a fresh test customer with the admin API, after approval.
3. Run the checks in §1.2.

---

## Part 2: Booking lifecycle (13 sections)

### 1. Booking creation idempotency and key retention

- **[SRC]** `POST /customers/me/booking-requests` requires an `Idempotency-Key` header of 1–100 characters; otherwise
  400 (`BookingRequestService.java:244`).
- **[SRC]** All creates for one customer run one at a time: the user row is locked with `users.lockById` before the
  key is looked up (`:246`). Two concurrent retries with the same key cannot both insert.
- **[SRC]** The database has the unique constraint `uk_booking_request_key (user_id, idempotency_key)`
  (`entity/job/BookingRequest.java:13`).
- **[SRC]** What a replay returns:
  - Same key, same body: **201 with the original request View**, not a new request. The body fingerprint is the
    SHA-256 of the payload plus any retry, extra or extension markers.
  - Same key, different body: **409** "Idempotency key was used with different inputs".
- **[SRC]** Retention: **keys are kept forever.** No job deletes them, so a key is never reused by the server. The
  app must create a new UUID for each new booking attempt and reuse it only to retry that same attempt.
- **[SRC]** A second active request for the same option returns 409 "Resolve or cancel the existing active request…".
  The statuses checked are MATCHING, AWAITING_CUSTOMER_CONFIRMATION, PAYMENT_PENDING and PAYMENT_RECONCILIATION
  (`:254`).
  - **Gap:** `PAYMENT_REVIEW` is not in that list, so a customer can open a new request while an older one is in
    payment review.
- `/retry` and `/bookings/{jobId}/extensions` use the same mechanism. For extensions, a replay must also match
  `extendsJobId` (`:156`).

### 2. Duplicate submission of cancellation, completion and rating

| Action | Repeated after success | Concurrent duplicate | Source |
| --- | --- | --- | --- |
| Booking-request cancel `POST /booking-requests/{id}/cancel` | 200, same CANCELLED View | Serialized by a row lock on the request (`lockById`). The second call sees CANCELLED and returns it. | `BookingRequestService.java:850-857`, `:1151` |
| Paid booking cancel `POST /bookings/{jobId}/cancel` | 200, the **stored** cancellation receipt (no second refund) | Serialized by `lockByJobId`. Unique `uk_job_cancellation_job (job_id)` is a second guard. | `BookingCancellationService.java:75-90`, `entity/job/JobCancellation.java:10` |
| Completion `POST /bookings/{jobId}/confirm-completion` | 200 `{"successful":true,"status":"COMPLETED"}` | Serialized by a lock on the request and the job. Settlement is called again on replay, see note. | `BookingRequestService.java:1028-1047` |
| Rating `POST /bookings/{jobId}/ratings` | **409** "You have already rated this provider for this booking". **Not a replay.** | The check is not under a lock. Two at once: the loser hits `uk_rating_job_provider` and gets **409 "Record conflict"**. | `service/customer/RatingService.java:64`, `entity/job/Rating.java:13` |

Notes:

- When completion is replayed, `settleRequest` runs again (`:1033`). The wallet settlement must therefore be
  idempotent itself. I did not trace `settleRequestWalletBooking` or `settleCardBooking` in this pass.
  **Action:** confirm, or add a test.
- The rating replay is **not** idempotent in the way the other three are. After a lost response the client gets 409.
  It must then read `GET /bookings/{jobId}/ratings` to recover the rating.

### 3. Genie staging configuration

- **[SRC]** Genie is off unless both are set: `BOOKING_GENIE_ENABLED=true` and `GENIE` selected in admin payment
  settings. The default is a sandbox at `api.uat.geniebiz.lk`; see `application.properties:84-89`.
- **[SRC]** In Terraform, `enable_genie_payments` defaults to **false** (`infrastructure/variables.tf:70`). When it is
  true, Terraform injects `BOOKING_GENIE_API_KEY` from the app secret (`infrastructure/compute.tf:160-172`).
- Not verifiable here: whether the live staging task definition has Genie on, and whether the secret holds the key.
  Staging task definitions are changed with the admin CLI rather than Terraform, and there is no AWS access now.
- **Readiness: unknown.** Check this first once AWS access is back.

### 4. Hosted checkout and saved-card payment attempts **[DOC]** `docs/GENIE_PAYMENTS_API.md`

**Hosted checkout**

1. `POST /confirm` returns a Checkout with `launchMode` REDIRECT.
2. Calling `/confirm` again while the payment is PAYMENT_PENDING returns the **same** `actionUrl`.
3. Each new attempt after a failure creates a new Genie transaction.
4. An unpaid link expires after 15 minutes. The request then moves to PAYMENT_RECONCILIATION.

**Saved card**

- `confirm-saved-card` returns `launchMode` NONE when the card was charged directly, or REDIRECT when the bank
  needs OTP.
- Calling it again while pending returns the same Checkout and never charges twice.
- If the charge call itself fails, the request stays PAYMENT_PENDING until the webhook, a refresh or reconciliation
  settles it.

**What decides "paid" [SRC]**

- Only the server's own read of Genie (`genieNotification`, `BookingRequestService.java:875`) decides.
- The return page does not mean the payment succeeded.

### 5. LKR 1 card verification and reversal

- **[DOC]** When a card is saved, Genie's page shows LKR 1.00, Genie's minimum.
- Whether Genie keeps or reverses that LKR 1 is **not confirmed**. The doc says so explicitly.
- The backend does not create or reverse it. Treat it as an open question for Genie.

### 6. Provider decline, timeout and expiry reasons

**[SRC] Offer statuses:** `PENDING`, `ACCEPTED`, `DECLINED`, `EXPIRED`, `CANCELLED`.

**[SRC] Customer event types:** `OFFER_ACCEPTED`, `OFFER_DECLINED`, `OFFER_EXPIRED` (provider-side),
`BOOKING_UNMATCHED`, `BOOKING_EXPIRED`, `BOOKING_CANCELLED`, `BOOKING_AUTO_CANCELLED`.

**[SRC] `outcomeReason` values written:**

| `outcomeReason` | When |
| --- | --- |
| `CUSTOMER_CANCELLED` | the customer cancelled |
| `PROVIDER_CANCELLED` | the provider cancelled an unpaid accepted request |
| `CONFIRMATION_TIMEOUT` | the customer did not pay in time; set automatically on EXPIRED |
| `SYSTEM_AUTO_CANCELLED` | the booking was cancelled automatically |
| `PARENT_BOOKING_CANCELLED` | an extension whose booking was cancelled |

**How each outcome shows up**

- **No provider accepted before `expiresAt`:** status `UNMATCHED` (`:1088`). No `outcomeReason` is set.
- **A provider declined:** it does **not** end the request. Dispatch moves on to the next providers.
- **Gap:** there is no reason value that tells "nobody answered" apart from "everyone declined". Both end as
  `UNMATCHED`.

### 7. Payment deadline extensions and server time

- **[SRC]** A provider may extend the payment deadline only in these conditions (`:796-809`):
  - the request is unpaid and its window has not expired
  - the new deadline is after the current one
  - it is no later than `paymentDeadlineLimit`
  - it is before the service start
- **[SRC]** Sending the current deadline again returns the View unchanged. The customer gets a
  `PAYMENT_DEADLINE_EXTENDED` event whose expiry is the new deadline.
- **[SRC]** After the first payment failure, the retry window is max(current deadline, now + 30 min), capped at
  service start, and it opens only once (`:816-829`). The setting is `booking.payment.retry-window-minutes`, default
  30. The provider extension limit is `booking.payment.provider-extension-minutes`, default 300.
- **Server time:**
  - `serverTime` is returned **only** by the new `/active`, `/batch`, home preview and wallet activity responses,
    and by push data.
  - The request View and `/payment-window` **do not** return it.
  - The app should work out its clock offset from the `serverTime` it has and treat `confirmationExpiresAt` (UTC)
    as the authority.
- **[SRC] Warning:** `GET /payment-window` is `@Transactional` and calls `tick()` (`:777-779`). That GET can move
  an overdue request to `EXPIRED` or `UNMATCHED`. It is still the correct authoritative read.

### 8. Customer cancellation eligibility and the TIME_BASED policy

**[SRC] Rules in `BookingCancellationService.java:225-256`**

- Paid cancellation needs:
  - request status and job status both `CONFIRMED`
  - payment `CARD`+`PAID` or `WALLET`+`RESERVED`
- Otherwise 409 "Only a paid booking that has not started can be cancelled".
- These are refused:

| Case | Result | `code` |
| --- | --- | --- |
| An extension | 409 | `EXTENSION_NOT_CANCELLABLE` |
| TIME_BASED, at or after the booked start (on when `booking.cancellation.customer-blocked-after-start=true`, the default) | 409 | `CANCELLATION_CLOSED_AFTER_START` |
| No refund policy | 409 "contact support" | |
| `expectedRefundAmount` sent and different from the current quote | 409 "The refund amount changed to X" | |

- Call `GET /bookings/{jobId}/cancellation-preview` first and send its `refundAmount` back as
  `expectedRefundAmount`.

**[SRC] Unpaid requests**

- Use `POST /booking-requests/{id}/cancel`.
- It is allowed only in MATCHING, AWAITING_CUSTOMER_CONFIRMATION, UNMATCHED and EXPIRED.
- PAYMENT_PENDING, RECONCILIATION, REVIEW and later return 409.

### 9. Provider profile changes and active bookings

- Not traced in depth.
- **[SRC]** Ratings refresh the provider's aggregate (`RatingService.refreshProvider`).
- **[SRC]** Suspension from cancellations sets the provider to `SUSPENDED`, which stops new offers.
- I found no code that changes or cancels **existing confirmed** bookings when a provider's profile or approval
  changes. The booking keeps `assignedServiceProviderId`.
- **Unconfirmed:** whether name and photo in the booking views are read live or stored. They appear to be read live
  from the provider row.

### 10. Tracking, reassignment and team identity

- **[SRC]** There is **no provider reassignment** for a confirmed booking. `reassign` appears only in registration
  and no-show code.
- When the provider cancels, the booking ends with a refund. It does not get a replacement provider.
- Tracking starts at confirmation (`tracking.onConfirmed`). See `docs/LIVE_TRACKING_API.md`.
- Bookings with several providers exist for ratings (`providerIds(job)`), but booking requests support **one
  provider per request** (`:266`).

### 11. Notifications and recovering missed events

- **[SRC]** Every state change writes a `BookingDispatchEvent` in the **same transaction** (`event()`, `:1146`).
- **[SRC]** `GET /booking-events?after=N` returns the next 100 events in ascending `eventId` (`:1080`). I found no
  job that deletes booking dispatch events, so `after` stays valid.
- Push (FCM) and WebSocket are hints only. The recovery path:
  1. Read `/booking-events` from the last `eventId` you stored.
  2. Then read `GET /booking-requests/{id}`, or `/batch`.
- See `docs/NOTIFICATIONS_API.md`.

### 12. Booking request status vs. job status

| Request `status` | Job `jobStatus` | Notes |
| --- | --- | --- |
| MATCHING | (no job) | |
| AWAITING_CUSTOMER_CONFIRMATION | created when the offer is accepted | unpaid |
| PAYMENT_PENDING / PAYMENT_RECONCILIATION / PAYMENT_REVIEW | the job's payment states | |
| CONFIRMED | CONFIRMED | set together in `confirmService` (`:840`) |
| IN_PROGRESS, AWAITING_COMPLETION_CONFIRMATION | same | |
| COMPLETED | COMPLETED | set together (`:1038`) |
| CANCELLED | CANCELLED | set together in `stop()` (`:1143`) |
| UNMATCHED, EXPIRED, PAYMENT_FAILED | job is CANCELLED, or there is no job | |

The customer booking history, `GET /customers/me/bookings`, shows `jobStatus`. The request View shows the request
status. Both are written in the same transaction.

### 13. Settlement, compensation and refund reconciliation

- **[SRC]** On completion, `settleRequestWalletBooking` or `settleCardBooking` runs in the completion transaction.
- **[SRC]** On paid cancellation, the refund is calculated by `wallets.refundCancelledRequestBooking`, and the
  cancellation row stores the amounts and the `walletOperationId` (`BookingCancellationService.java:262-282`), all in
  one transaction.
- **[SRC]** Card refunds are ledger operations recorded against `refundDestination`. A Genie refund is a separate
  Genie transaction that the webhook ignores, per **[DOC]**.
- There is no automatic gateway refund call or reconciliation job for card refunds in this flow. **Treat it as
  missing functionality.**
- Penalties and compensation work as follows:
  - A provider cancellation creates a `ProviderPenalty` (OUTSTANDING) and tries to collect it from the provider's
    wallet.
  - At the policy limit the provider is suspended, and a payment hold is applied.
  - Full detail: `docs/CANCELLATION_REFUND_API.md` and `docs/REFUND_POLICY_API.md`.

---

## Part 3: Recovering from an interrupted operation

Common facts **[SRC]**:

- Each write runs in one `@Transactional` method.
- The response is built inside that transaction and sent after it commits.
- MySQL has no read replica and no read-routing in the configuration, so every GET after the commit sees the
  committed row. Read-after-write holds across devices.
- "Response lost" therefore always means the write **committed** or it **did not happen at all**. There is no
  half-written state.

### A. Paid booking cancellation

| Question | Answer |
| --- | --- |
| Can the receipt GET return 404 while history shows CONFIRMED? | **No [SRC].** `request.status`, `job.jobStatus` and the `job_cancellation` row are written in one transaction (`cancelByCustomer` → `cancelConfirmed` → `stop` → `settle`). Either `GET /bookings/{jobId}/cancellation` returns the receipt and history shows CANCELLED, or the receipt is 404 and history shows CONFIRMED because nothing happened. |
| Atomic | Yes, one transaction including the wallet refund operation. |
| Unique constraint | `uk_job_cancellation_job (job_id)` |
| Repeated POST | **200, the stored receipt**, found before any check runs (`:78-79`). No second refund. |
| Recovery endpoint | `GET /customers/me/bookings/{jobId}/cancellation` |
| Safe retry | Always safe to repeat the POST with the same body. |
| Concurrent and cross-device | Serialized by `lockByJobId`. The loser gets the winner's receipt. If the provider cancelled first, the customer's POST returns the **provider's** receipt, `cancelledBy` PROVIDER. Show it rather than treating it as success. |

### B. Completion confirmation

| Question | Answer |
| --- | --- |
| Can history still return AWAITING_COMPLETION_CONFIRMATION after the commit? | **No [SRC].** Request and job are set to COMPLETED together with settlement (`:1038-1039`). |
| Repeated POST | **200 `{"successful":true,"status":"COMPLETED"}`**. `settleRequest` runs again; it must be idempotent, which is unverified here (§2). |
| Recovery endpoint | `GET /booking-requests/{id}` or history |
| Safe retry | Yes |
| Concurrent | Request and job are locked, so the second caller takes the replay branch. |

### C. Rating submission

| Question | Answer |
| --- | --- |
| Can the ratings GET temporarily return no rating after the commit? | **No [SRC].** `saveAndFlush` runs inside the committed transaction, and `GET /bookings/{jobId}/ratings` reads from the primary. |
| Repeated POST | **409** "You have already rated this provider for this booking". **Not a replay.** |
| Concurrent | One returns 201; the other returns 409, either the message above or "Record conflict" from the unique constraint. |
| Recovery endpoint | `GET /customers/me/bookings/{jobId}/ratings`, where `rated: true` and `rating` are set |
| Safe retry | Retrying is safe because no duplicate is possible. **Treat a 409 on retry as "probably succeeded" and confirm with the GET.** |
| Moderation | A rating an admin hides is still returned to its author in this GET. |

### D. Booking request cancellation

| Question | Answer |
| --- | --- |
| Can the request view remain cancellable after the commit? | **Status: no**, it is CANCELLED right after the commit. **However, `GET /payment-window` returns `canCancel: true` for status CANCELLED [SRC]** (`:783`, the list includes "CANCELLED"). This is deliberate: a repeated cancel is a harmless 200. The app must hide the Cancel button when `status == CANCELLED`, not only when `canCancel` is false. |
| Repeated POST | **200, the same CANCELLED View** (`:852`) |
| Atomic | Yes. Status, offers set to CANCELLED, job set to CANCELLED and events are written in one transaction. |
| Recovery endpoint | `GET /booking-requests/{id}` or `/batch` |
| Safe retry | Yes |
| Concurrent | Row lock. If the provider accepted and the customer **paid** in between, the cancel returns 409 and the booking must go through paid cancellation (A). |

---

## Recommended frontend handling (summary)

1. **New booking:** create a UUID `Idempotency-Key` for each attempt and keep it until a terminal response arrives.
   Reuse it only with the identical body.
2. **Lost response on any write:** retry the same call once. If the result is ambiguous, read the recovery
   endpoint. For ratings, a 409 means "check the GET".
3. **Hide Cancel when `status` is CANCELLED,** whatever `canCancel` says.
4. **Before paying or cancelling:** read `/payment-window` or the preview. Send `expectedRefundAmount`. Treat
   `CANCELLATION_CLOSED_AFTER_START` and `EXTENSION_NOT_CANCELLABLE` as final.
5. **Events:** store the last `eventId`, catch up with `/booking-events?after=`, and re-read the affected request.

## Open items and missing functionality

- **Staging deploy is broken by a failing test.** The three startup endpoints are not live.
- No staging verification has been done.
- Genie enablement on the live staging task is unknown.
- LKR 1 verification: whether Genie keeps or reverses it is unknown.
- Completion settlement on replay: idempotency is not confirmed.
- `PAYMENT_REVIEW` does not block a new request for the same option.
- There is no reason that tells "everyone declined" apart from "no answer".
- There is no automatic gateway refund for card cancellations.
- There is no provider reassignment.
- The request View and `/payment-window` return no `serverTime`.
