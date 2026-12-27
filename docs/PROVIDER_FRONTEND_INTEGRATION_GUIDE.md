# BThere Provider app: backend integration guide (staging)

App: `com.bthere.provider` · API base: `https://staging-api.bthere.site/api/v1` · Checked: 26 December 2026, read-only. Staging commit `d12dd0e`.

This guide is an index. It confirms what is deployed and points to the existing contract documents for exact
fields and examples. Where this guide and an older document disagree on *deployment status*, this guide wins:
several older status lines still say "not deployed", but that code is in the commit staging runs.

## 0. Status at a glance

| Area | Staging | Tested with a real Provider account on staging? |
|---|---|---|
| Phone OTP registration, password setup, login, recovery, refresh | Deployed | Not on staging (live-tested earlier on jobhub) |
| Same phone for Customer **and** Provider | Deployed 26 Dec 2026 (`d12dd0e`) | No |
| Device registration, heartbeat, unregister | Deployed | Not on staging |
| FCM push (project `bthere-40ee5`) | Deployed, credentials configured | **No real-device delivery confirmed yet** |
| Booking offers, accept/decline, events feed, booking list | Deployed | Not on staging |
| WebSocket `/ws/providers/me/notifications` | Deployed; 401 without a token (checked) | Not with a Provider token |
| Notification inbox | Deployed | Not on staging |
| Terms/Privacy acceptance (`SERVICE_PROVIDER`) | Deployed; documents published (checked) | Not with a Provider token |
| V2 service registration and evidence | Deployed | Not on staging |
| Live tracking, start code, completion | Deployed | Not on staging |
| Wallet, bank accounts, withdrawals | Deployed (Genie **LIVE** on staging) | Not on staging |

"Not on staging" means the route is deployed and covered by backend tests, but nobody has run it end to end on
staging with a Provider login. Please report anything that differs from the contracts.

Deployed commit on staging: `d12dd0e`. Health check `GET /actuator/health` returns 200.

## 1. Environment and authentication

- Contracts: [PROVIDER_PHONE_AUTH_API.md](PROVIDER_PHONE_AUTH_API.md) (Provider flow) and [AUTH_API.md](AUTH_API.md)
  (login, refresh, logout). The "not committed" status line in PROVIDER_PHONE_AUTH_API.md is out of date; it is deployed.
- Flow: `POST /auth/otp/request` `{phoneNumber, accountType:"SERVICE_PROVIDER"}` → `POST /auth/otp/verify` →
  `GET /providers/me/auth-onboarding` and follow `step` (`VERIFY_PHONE` → `SET_PASSWORD` → `COMPLETE_PROFILE` → `READY`).
- Until `step` is `READY`, every Provider route returns **403 `PROVIDER_ONBOARDING_REQUIRED`**. Only auth,
  `/me/*`, `/providers/me/auth-onboarding`, `/providers/me/contacts` and `GET /markets` are open (and, after
  password setup, `GET/PUT /providers/me/profile` and `POST /uploads/images`).
- Market: chosen in the Provider profile (`PUT /providers/me/profile` with `marketId`). List: `GET /markets`.
- OTP request always answers **202** with the same message, whether or not an SMS was sent (this stops people
  checking which numbers are registered). A number already registered as a Customer now gets the Provider OTP;
  after verification the SERVICE_PROVIDER role is added to the same account and onboarding starts. The Customer
  app keeps working during onboarding, and a person is never offered their own booking.

**jobhub vs staging (affects Provider testing):**

| | staging | jobhub |
|---|---|---|
| Payments | Genie **LIVE**, real money | MOCK |
| Database migrations | Flyway, validated schema | Hibernate update |
| Real-time fan-out | Redis (works across server instances) | Single instance, in memory |
| Health endpoint | 200 | 503 (Redis check only; API works) |
| Push credentials | Firebase `bthere-40ee5` | Separate config; do not use for push tests |

Use staging for the Provider release. Do not top up, pay or withdraw on staging unless real money is intended.

## 2. Firebase and push notifications

- **Firebase project `bthere-40ee5` is correct.** It is the project the staging backend sends from. Your
  google-services.json with both Android clients is fine. Never put a service-account key in the app.
- Contracts: [PROVIDER_PUSH_NOTIFICATION_CONTRACT.md](PROVIDER_PUSH_NOTIFICATION_CONTRACT.md),
  [PROVIDER_BOOKING_ALERT_CONTRACT.md](PROVIDER_BOOKING_ALERT_CONTRACT.md),
  [PROVIDER_BOOKING_PUSH_EXAMPLES.json](PROVIDER_BOOKING_PUSH_EXAMPLES.json) (exact payloads),
  [PUSH_DEDUPLICATION_APP_HANDOFF.md](PUSH_DEDUPLICATION_APP_HANDOFF.md).
  The PROVIDER_PUSH_NOTIFICATION_CONTRACT.md line "deployed with push explicitly disabled" is out of date: push is enabled on staging.
- Devices: [PROVIDER_DEVICE_PRESENCE_API.md](PROVIDER_DEVICE_PRESENCE_API.md).
  `POST /me/booking-devices` with `"app":"PROVIDER"` and a persistent `installationId`; heartbeat
  `POST /me/booking-devices/{id}/heartbeat`; unregister `DELETE /me/booking-devices/{id}` before logout.
  Re-register after login, token refresh and permission change. Switching accounts on one installation keeps the
  device ID and moves ownership. Logout and logout-all deactivate session-bound devices. Max 10 active devices.

**Message shapes (from the code):**

| Kind | FCM shape | Android | TTL / collapse |
|---|---|---|---|
| `BOOKING_OFFER` (ringing) | **Data-only.** The app draws the full-screen ringing alert itself | priority HIGH | TTL = time left until `expiresAt`; collapse `booking-{requestId}` |
| Other booking and chat events | `notification` + `data` | HIGH, channel **`booking_updates`**, tag = collapse key | TTL until `expiresAt`, else 300 s; `booking-{requestId}` or `chat-{requestId}` |
| Silent booking updates (`OFFER_CANCELLED`, `OFFER_EXPIRED`, `OFFER_ACCEPTED`, `OFFER_DECLINED`, ...) | Data-only | HIGH | as above |
| General notices (services, documents, wallet, withdrawals, security, support) | `notification` + `data` | NORMAL, channel **`general_updates`** | 3600 s; collapse `notice-{notificationId}` |

Create the channels `booking_updates`, `general_updates` and your own ringing channel in the app.

Booking `data` keys: `eventId`, `requestId`, `type`, `serverTime`, and when present `offerId`, `jobId`,
`expiresAt`, `notificationId`, `title`, `body`. Deduplicate on `eventId` (booking) or `notificationId` (general).
`BOOKING_OFFER` also carries `offeredAt`, `responseWindowSeconds`, `serviceTypeId`, `optionId`, `marketId`
(**local only, not deployed**; see [BOOKING_OFFER_TIMING_CONTRACT.md](BOOKING_OFFER_TIMING_CONTRACT.md)).

General `data` keys: `notificationId`, `type`, `category`, `serverTime`, `referenceType`, `referenceId`, plus
navigation fields when relevant: `assignmentId`, `optionIds`, `documentId`, `revisionId`, `certificateId`,
`educationId`, `transactionId`, `ticketId`, `withdrawalId`, `status`, `requirementId`, `requirementCode`.

Provider general types: `SERVICE_APPLICATION_SUBMITTED`, `SERVICE_REVIEW_UPDATED`, `DOCUMENT_REVIEW_UPDATED`,
`EVIDENCE_REVIEW_UPDATED`, `CERTIFICATE_REVIEW_UPDATED`, `EDUCATION_REVIEW_UPDATED`, `SKILL_REVIEW_UPDATED`,
`BANK_ACCOUNT_REVIEW_UPDATED`, `WALLET_UPDATED`, `WITHDRAWAL_REQUESTED`, `WITHDRAWAL_PAID`, `WITHDRAWAL_REJECTED`,
`PENALTY_UPDATED`, `ACCOUNT_RESTRICTION_UPDATED`, `SECURITY_UPDATED`, `SUPPORT_TICKET_UPDATED`.

Delivery: foreground, the app shows its own banner (FCM does not show `notification` messages in the foreground).
Background and terminated: the system shows `notification` messages; data-only offers wake the background handler.
Push is a hint only. Always read the server state (section 3) before acting.

Inbox: [PROVIDER_NOTIFICATION_API.md](PROVIDER_NOTIFICATION_API.md). `GET /providers/me/notifications`,
`GET .../unread-count`, `GET .../{id}`, `POST .../{id}/read`, `POST .../read-all`, `DELETE .../{id}`.
Preferences: `/me/notification-preferences`.

## 3. Incoming booking requests (critical)

Contracts: [BOOKING_REQUESTS_API.md](BOOKING_REQUESTS_API.md), [GROUPED_BOOKING_OFFERS_API.md](GROUPED_BOOKING_OFFERS_API.md),
[PROVIDER_BOOKING_RECOVERY_API.md](PROVIDER_BOOKING_RECOVERY_API.md) (its "not deployed yet" labels are out of date),
[PROVIDER_REQUESTS_DATE_FILTER_API.md](PROVIDER_REQUESTS_DATE_FILTER_API.md), [UNPAID_BOOKING_WINDOW_API.md](UNPAID_BOOKING_WINDOW_API.md).

- The push carries `offerId`, `requestId` and `expiresAt` (authoritative, UTC). Compare it with `serverTime`, not the phone clock.
- Countdown timing fields (`offeredAt`, `responseWindowSeconds`, per-item `serverTime`) on REST, FCM and WebSocket:
  [BOOKING_OFFER_TIMING_CONTRACT.md](BOOKING_OFFER_TIMING_CONTRACT.md) (**local only, not deployed**).
- **Recovery (use on app start, resume and reconnect):** `GET /providers/me/booking-offers` (optional
  `scheduledDate=YYYY-MM-DD`) lists live offers. An unanswered, unexpired offer stays here, so the Requests tab
  can always show it. Then `GET /providers/me/booking-events?after={lastEventId}` replays missed events; store the
  highest `eventId` you processed as the cursor (start with `0`).
- Accept `POST /providers/me/booking-offers/{offerId}/accept`; decline `.../decline`.
  If another provider accepted first, you get **409** "Already accepted by another provider". An expired or cancelled
  offer gives **409**. Unpaid penalties give **409 `PENALTY_PAYMENT_HOLD`**; a suspended account gives 409; a foreign
  or unknown offer gives 404. On any 409, refresh `booking-offers` and close the ringing screen.
- Withdrawal events: `OFFER_CANCELLED`, `OFFER_EXPIRED` and `OFFER_ACCEPTED` (taken by someone else) arrive as data
  messages and in the events feed. Stop ringing when you get one.
- Offers go out in rounds (one or a few providers at a time, set per service option), each with its own deadline,
  not to everyone at once. Direct requests target one provider through the same offer flow.
- Accepted bookings: `GET /providers/me/bookings?scope=ACTIVE` (`AWAITING_PAYMENT` until the customer pays).
- **Presence:** dispatch does **not** depend on WebSocket, FCM or heartbeat. It uses availability
  (`PUT /providers/me/profile/availability`, `AVAILABLE` / `UNAVAILABLE` / `OFFLINE`), approval, schedule, service
  area and capacity. Only `UNAVAILABLE` reliably stops new offers; `OFFLINE` alone does not.

## 4. WebSocket

- URL: `wss://staging-api.bthere.site/ws/providers/me/notifications`
- Auth: `Authorization: Bearer <access>` header, or `?access_token=<access>` if the client cannot set headers.
  401 without a valid token (checked), 403 for a non-Provider token.
- The server only pushes. The app may send `{"type":"PING"}` and gets `{"type":"PONG"}`. The connection closes when the access token expires: refresh it and reconnect.
- The socket carries inbox notifications. Events and payloads: [NOTIFICATIONS_API.md](NOTIFICATIONS_API.md).
  Chat: [CHAT_API.md](CHAT_API.md), [CHAT_DELIVERY_ATTACHMENTS.md](CHAT_DELIVERY_ATTACHMENTS.md).
- There is no socket cursor. After reconnecting, run the section 3 recovery calls and refresh the inbox.
- Redis-backed delivery is **enabled on staging**, so it works across server instances.

## 5. Terms and Privacy

[LEGAL_ACCEPTANCE_API.md](LEGAL_ACCEPTANCE_API.md). `GET /me/legal-acceptances?audience=SERVICE_PROVIDER` and
`POST /me/legal-acceptances` work for `SERVICE_PROVIDER`. Staging has the published Privacy Policy and Terms
(audience ALL), so they apply to Providers too. A new version makes `allAccepted` false again; block the app until
the user accepts. Public reading: `GET /legal-documents/current?audience=SERVICE_PROVIDER`.
There is **no separate Provider agreement** published today.

## 6. Provider services and documents

- [PROVIDER_SERVICE_REGISTRATION_API.md](PROVIDER_SERVICE_REGISTRATION_API.md), [PROVIDER_OPTION_FIRST_REGISTRATION.md](PROVIDER_OPTION_FIRST_REGISTRATION.md),
  [PROVIDER_REGISTRATION_FRONTEND_HANDOFF.md](PROVIDER_REGISTRATION_FRONTEND_HANDOFF.md), [provider-dynamic-requirements/](provider-dynamic-requirements/).
- V2 submissions: `/api/v2/providers/me/service-registration-submissions` (create, `by-key` lookup, uploads,
  submit). Use the idempotency key to resume an interrupted submission via `GET .../by-key`.
- Editing reviewed information (SET / RESUBMIT / OVERRIDE / CLEAR, revisions, ETags, reviewer locking):
  [PROVIDER_REVIEWED_EVIDENCE_API.md](PROVIDER_REVIEWED_EVIDENCE_API.md) and
  [PROVIDER_EVIDENCE_REVISION_FOLLOWUP.md](PROVIDER_EVIDENCE_REVISION_FOLLOWUP.md), routes `/api/v2/providers/me/evidence/...`.
  Their "not deployed" lines are out of date.
- Approval: [PROVIDER_APPROVAL_API.md](PROVIDER_APPROVAL_API.md). Completion checklist: [PROVIDER_COMPLETION_SUMMARY_API.md](PROVIDER_COMPLETION_SUMMARY_API.md).
- Uploads: **10 MiB per file (10,485,760 bytes)** for documents and images; multipart request max 11 MB.
  Files are checked by content signature, not just extension; formats per requirement are in the schema.
- Availability, unavailable dates, service areas, languages, skills, certificates and education are under
  `/providers/me/services/{assignmentId}/...`. See [PROVIDER_OPTION_AVAILABILITY_API.md](PROVIDER_OPTION_AVAILABILITY_API.md).
- Changing review-required information creates a **revision** for review; the approved version stays in effect
  until approval. By design, existing bookings and live tracking are not changed by a pending revision (not yet tested end to end on staging).

## 7. Booking lifecycle and tracking

- [CUSTOMER_BOOKING_LIFECYCLE_BACKEND_CLARIFICATION.md](CUSTOMER_BOOKING_LIFECYCLE_BACKEND_CLARIFICATION.md) (shared lifecycle),
  [PROVIDER_CONFIRMATION_OUTCOME_API.md](PROVIDER_CONFIRMATION_OUTCOME_API.md), [UNPAID_BOOKING_WINDOW_API.md](UNPAID_BOOKING_WINDOW_API.md)
  (`GET/PUT /providers/me/booking-requests/{id}/payment-window|payment-deadline`).
- Journey: `POST /providers/me/bookings/{jobId}/start-journey` → location `POST /providers/me/location` →
  `.../arrived` → `.../start` (customer's start code) → `.../complete` (customer confirms).
  [LIVE_TRACKING_API.md](LIVE_TRACKING_API.md), [LIVE_TRACKING_FRONTEND_GUIDE.md](LIVE_TRACKING_FRONTEND_GUIDE.md).
- Cancel: `GET .../cancellation-preview` then `POST .../cancel`; penalties are in `/providers/me/penalties`.
  No-show: `.../no-show-claim`. Extensions: [BOOKING_EXTENSION_API.md](BOOKING_EXTENSION_API.md). Auto-cancel: [BOOKING_AUTO_CANCEL.md](BOOKING_AUTO_CANCEL.md).
- Ratings: `GET /providers/me/ratings`, `/providers/me/reviews`. Earnings arrive in the wallet (section 8).

## 8. Wallet, payouts and Genie

- **Wallet routes are shared with the Customer app** (`/me/...`, roles CUSTOMER or SERVICE_PROVIDER): `GET /me/wallets`,
  `/me/wallets/{currency}/activity|transactions|reconciliation`, `GET /me/wallet-capabilities`, `GET /me/payment-settings`,
  bank accounts `/me/payment-methods/bank-accounts`, `/me/banks`, withdrawals `POST /me/wallets/{currency}/withdrawals`,
  `GET /me/withdrawals`. Contracts: [WALLET_API.md](WALLET_API.md), [WALLET_ACTIVITY_API.md](WALLET_ACTIVITY_API.md),
  [WITHDRAWALS_API.md](WITHDRAWALS_API.md), [WALLET_TOPUPS_API.md](WALLET_TOPUPS_API.md).
- The response depends on the token, but there is no separate Provider payment contract. Use `capabilities`
  from the server to decide what to show (for example top-up to pay penalties); do not hard-code it.
- Genie top-up: [GENIE_PAYMENTS_API.md](GENIE_PAYMENTS_API.md). Open the checkout URL in an in-app WebView, which also covers the bank's
  3DS pages. Treat reaching `https://staging-api.bthere.site/api/v1/payments/genie/return` as "finished", close
  the WebView, then call `POST /me/payment-intents/{id}/refresh` and trust only that result. The webhook confirms
  payments on the server even if the app closes.
- Payouts are paid manually by finance (Paymaster export). A withdrawal moves `REQUESTED` → `PAID` or `REJECTED`, with a push for each.
- **Staging is LIVE Genie: every top-up is real money.**

## 9. Release preparation

- Firebase: the `com.bthere.provider` client in `bthere-40ee5` is correct. Add the **Play app-signing SHA-1** and
  the upload-key SHA-1 to that Firebase Android app after the first Play upload.
- Google Maps/Places: restrict the Android key to package `com.bthere.provider` + the same SHA-1 values
  (Maps SDK for Android, Places API). The backend does not hold this key.
- Play Console Provider app, earlier AAB uploads, upload keystore: **not known to the backend team.** The
  Customer app was set up first; the account owner will confirm whether a Provider app entry or keystore exists.
  If none exists, create a new upload keystore, keep it safe with its passwords, and use Google Play App Signing.

## Known gaps

1. Same phone for Customer and Provider: deployed, not yet tested on staging with a real phone.
2. No real-device FCM delivery confirmed on staging yet. Please register one test Provider device and tell us; we will check delivery.
3. No end-to-end Provider run on staging yet (needs a test Provider account, an approved service and a test booking).
4. Several older docs have stale "not deployed" status lines; this guide is the current status.
