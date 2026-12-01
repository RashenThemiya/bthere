# Provider booking recovery API

Lets the provider app rebuild its booking list from the server after a new device, a new login,
a reinstall or cleared app data, without any locally remembered job IDs.

| Item | Endpoint | State |
|---|---|---|
| Booking list (active + history) | `GET /api/v1/providers/me/bookings` | New: implemented, not deployed yet |
| Booking detail | `GET /api/v1/providers/me/bookings/{jobId}` | Existing; new fields `requestId`, `serviceName`, `optionName`; active team members can now read it |
| Booking events feed | `GET /api/v1/providers/me/booking-events?after={eventId}` | Existing, unchanged |
| Availability only | `PUT /api/v1/providers/me/profile/availability` | New: implemented, not deployed yet |

All endpoints need `Authorization: Bearer <access token>` with role `SERVICE_PROVIDER`. The provider is
taken from the token; no `providerId` or `userId` is accepted from the client. The list and detail
reads never create, accept, pay for or change a booking.

## 1. Booking list

`GET /api/v1/providers/me/bookings?scope=ACTIVE&status=CONFIRMED&limit=50&cursor=502`

| Query | Default | Meaning |
|---|---|---|
| `scope` | `ACTIVE` | `ACTIVE`, `HISTORY` or `ALL` (case-insensitive) |
| `status` | all of the scope | Optional job-status filter inside the scope. Repeat it or comma-separate it: `status=CONFIRMED&status=IN_PROGRESS` or `status=CONFIRMED,IN_PROGRESS`. A status outside the scope is a 400. |
| `limit` | `50` | 1 to 100 |
| `cursor` | none | `nextCursor` from the previous page. Opaque: send it back unchanged. |
| `scheduledDate` | none | Optional `YYYY-MM-DD`. Only bookings whose **market-local** start date is this date. Applied in the query, before `limit`/`cursor`. See [PROVIDER_REQUESTS_DATE_FILTER_API.md](PROVIDER_REQUESTS_DATE_FILTER_API.md). |

### Scopes (job `status`)

| Scope | Statuses |
|---|---|
| `ACTIVE` | `AWAITING_PAYMENT` (accepted, customer has not paid yet), `CONFIRMED`, `IN_PROGRESS`, `AWAITING_COMPLETION_CONFIRMATION`, `NO_SHOW_REVIEW` |
| `HISTORY` | `COMPLETED`, `CANCELLED` (includes accepted bookings that expired unpaid) |
| `ALL` | Both of the above plus `PENDING` (legacy direct bookings made without booking-requests) |

Offers that were never accepted, and offers this provider declined, are not bookings and do not appear;
use `GET /providers/me/booking-offers` for live offers.

### Which bookings are included

- Bookings where this provider is the assigned (primary) provider: `role = PRIMARY`.
- Team bookings (`ONE_CUSTOMER_MANY_PROVIDERS`) where this provider has an active team assignment:
  `role = TEAM_MEMBER`.
- A team member whose assignment is `REMOVED`, `DECLINED` or `CANCELLED` loses access completely. The
  booking disappears from every scope, including history, and the detail endpoint returns 404.
  This is the same rule chat already uses.

A provider whose account is `SUSPENDED` can still read their bookings, so existing work can be finished.

### Sorting and paging

Results are sorted by `jobId` descending (newest booking first). Paging is keyset-based: `nextCursor`
continues strictly after the last item, so new bookings never shift or repeat later pages. `nextCursor`
is `null` on the last page. Sort the Home cards by `startDatetimeUtc` on the device. Active sets are small,
so load every `ACTIVE` page before rendering a full replacement.

### Response

```json
{
  "scope": "ACTIVE",
  "scheduledDate": null,
  "items": [
    {
      "jobId": 503,
      "requestId": 4401,
      "status": "AWAITING_PAYMENT",
      "requestStatus": "AWAITING_CUSTOMER_CONFIRMATION",
      "paymentMethod": "CARD",
      "paymentStatus": "PENDING",
      "paymentDeadlineAt": "2026-12-01T05:00:00Z",
      "role": "PRIMARY",
      "serviceTypeId": 3,
      "serviceName": "Caregiver",
      "optionId": 12,
      "optionName": "Home care",
      "hospitalName": null,
      "deliveryMode": "PROVIDER_TO_CUSTOMER",
      "schedulingModel": "TIME_BASED",
      "fulfillmentModel": "ONE_TO_ONE",
      "providerLocationId": null,
      "meetingPointName": "No. 12, Galle Road, Colombo 03",
      "latitude": 6.9022,
      "longitude": 79.8530,
      "destinationAddress": null,
      "destinationLatitude": null,
      "destinationLongitude": null,
      "currencyCode": "LKR",
      "expectedAmount": 5000.00,
      "platformFee": 500.00,
      "providerEarnings": 4500.00,
      "marketId": 1,
      "marketTimezone": "Asia/Colombo",
      "startDatetime": "2026-12-02T09:00:00",
      "expectedEndDatetime": "2026-12-02T13:00:00",
      "startDatetimeUtc": "2026-12-02T03:30:00Z",
      "expectedEndDatetimeUtc": "2026-12-02T07:30:00Z",
      "actualStartedAt": null,
      "actualFinishedAt": null,
      "completionConfirmedAt": null
    }
  ],
  "nextCursor": null,
  "eventCursor": 812,
  "serverTime": "2026-12-01T04:12:09.531Z"
}
```

Field notes:

- `jobId` and `requestId` map a booking to its booking request. Payment-window, cancel and deadline
  endpoints take the `requestId`; booking, chat, tracking and START endpoints take the `jobId`.
  `requestId` is `null` only for legacy direct bookings.
- `status` is the job status. `requestStatus` is the booking-request status (for example `PAYMENT_PENDING`
  or `PAYMENT_RECONCILIATION` while a card payment is in flight).
- `paymentDeadlineAt` (UTC) is set only while `status = AWAITING_PAYMENT`.
- `serviceName` is the main service. `optionName` is the service option. Each comes from its own record
  and is never substituted for the other. Either is `null` only if that record no longer exists.
- `providerEarnings` is the booking's net after the platform fee, in `currencyCode`. For team bookings
  it is the whole booking's net. Each member's share is decided when the booking is settled.
- `startDatetime` and `expectedEndDatetime` are market-local times in `marketTimezone`. The `*Utc` fields and
  `actual*` / `completionConfirmedAt` are UTC instants.
- `hospitalName` is the booking's `CG_HOSPITAL_NAME` answer (trimmed), or `null` when the booking has no such
  non-blank text answer. All hospital names of a page are read in one query.
- `scheduledDate` echoes the date filter, or is `null` when the list is not date-filtered.
- `eventCursor` is the newest booking-event id for this user, read before the list was built (see §3).
- Each card carries everything Home needs, so a refresh is one list call, not one detail call per booking.

### Errors (ProblemDetail JSON: `status`, `detail`)

| Status | When |
|---|---|
| 400 | Unknown `scope`; a `status` outside the scope; `limit` not 1–100; malformed `cursor` |
| 400 `code: INVALID_SCHEDULED_DATE` | `scheduledDate` is not a real `YYYY-MM-DD` date |
| 400 `code: CURSOR_FILTER_MISMATCH` | `cursor` was issued for different `scheduledDate`/`scope`/`status` filters |
| 401 | Missing/expired token, or the user account is `INACTIVE`/`SUSPENDED` |
| 403 | Token is not a `SERVICE_PROVIDER` |
| 404 | `Service provider profile has not been completed` |

## 2. Booking detail additions

`GET /api/v1/providers/me/bookings/{jobId}` is unchanged except:

- Three fields are appended: `requestId`, `serviceName` and `optionName`, with the same meaning as on the
  list card. They are also present in the customer booking responses that share this shape. Every
  existing field is unchanged.
- Read access now matches the list: the primary provider or an active team member. Others, including
  removed, declined or cancelled members, get `404 Booking not found`. START, completion, payment and
  cancellation actions keep their existing assigned-provider checks.

```json
{
  "jobId": 503,
  "serviceTypeId": 3,
  "optionId": 12,
  "...": "all existing fields unchanged",
  "marketId": 1,
  "marketTimezone": "Asia/Colombo",
  "startDatetimeUtc": "2026-12-02T03:30:00Z",
  "expectedEndDatetimeUtc": "2026-12-02T07:30:00Z",
  "autoCancelAt": null,
  "autoCancelHold": null,
  "cancellation": null,
  "requestId": 4401,
  "serviceName": "Caregiver",
  "optionName": "Home care"
}
```

## 3. Sync flow with the booking-events feed

`GET /api/v1/providers/me/booking-events?after={eventId}` (existing) returns up to 100 events with
`eventId > after`, oldest first. Events carry `requestId` (and sometimes `jobId`) and `eventType`; map
them to a card with the card's `requestId`.

### Fresh device / first load

1. `GET /bookings?scope=ACTIVE`, following `nextCursor` until it is `null`.
2. Save the first page's `eventCursor`. Do **not** start the feed from `after=0`: events are never deleted,
   so `after=0` replays the provider's whole history 100 at a time.
3. Load history lazily, only when the user opens it: `GET /bookings?scope=HISTORY`, then page with `cursor`.

### Refresh

- Poll `booking-events?after=<saved>` (repeat while 100 come back) and store the last `eventId` you saw.
- If any event arrived, the app returned to the foreground, a push arrived, or 60 s passed while
  Home is visible, re-run step 1 and **replace** the local active set with the result.
  Fetch a detail only for the booking the user opens.
- Reading the event cursor before the list means a change can show up in both the list and a later event,
  but never in neither. Handling the same booking twice is harmless.

### Reconciliation

The `ACTIVE` snapshot is authoritative. Replace the active set instead of merging it:

- Completed or cancelled bookings leave `ACTIVE` and appear in `HISTORY`. Move any cached card for them
  to history, or drop it until history is loaded.
- If a team member is removed, the booking disappears from every scope. Delete the local copy. A detail
  call for it returns 404, which the app should treat the same way.
- A booking found in neither scope while the app still holds it has been removed. Delete it.

### Event delivery and retention

- Events are kept indefinitely; there is no cleanup job. `expiresAt` on an offer event is the offer's
  deadline, not a retention limit.
- Events are addressed to the primary provider (offer, payment, confirmation, completion and
  `BOOKING_CANCELLED_BY_CUSTOMER`). Team members do not receive booking events, so for them the periodic
  `ACTIVE` refresh is the only signal.
- Treat events as "something changed" signals and the list or detail as the state.

## 4. Availability only

`PUT /api/v1/providers/me/profile/availability`

```json
{ "availabilityStatus": "UNAVAILABLE" }
```

`200 OK`:

```json
{ "serviceProviderId": 14, "availabilityStatus": "UNAVAILABLE", "status": "ACTIVE" }
```

- Only `availabilityStatus` changes. No other profile field is sent or modified.
- `status` is the provider account status (`ACTIVE` or `SUSPENDED`).
- A `SUSPENDED` provider may set `UNAVAILABLE` or `OFFLINE`, but `AVAILABLE` returns
  `409 Your provider account is suspended; contact support`. Any other non-active status returns
  `409 Your provider account is not active`.
- Errors: 400 for a value other than `AVAILABLE`/`UNAVAILABLE`/`OFFLINE`; 401/403 as above;
  404 when the profile has not been completed.
- Fix shipped with this change: saving the full profile (`PUT /providers/me/profile`) no longer resets a
  `SUSPENDED` provider to `ACTIVE`. Only the admin reactivate endpoint lifts a suspension.

## 5. Verifying fresh-device recovery

1. **Reinstall recovery.** A provider has one `AWAITING_PAYMENT`, one `CONFIRMED` and one `COMPLETED` booking.
   Clear app data and log in. `scope=ACTIVE` returns the first two with `requestId`, `optionName`,
   `serviceName`, `providerEarnings` and the UTC times. `scope=HISTORY` returns the completed one.
2. **No replay.** On the same fresh login, poll `booking-events?after=<eventCursor>`: it returns `[]`
   until something new happens.
3. **Live change.** The customer pays the unpaid booking. A `BOOKING_CONFIRMED` event arrives, and the next
   `ACTIVE` refresh shows it as `CONFIRMED` with `paymentDeadlineAt = null`.
4. **Cancellation.** The customer cancels a `CONFIRMED` booking. A `BOOKING_CANCELLED_BY_CUSTOMER` event
   arrives, the booking leaves `ACTIVE` and appears in `HISTORY` as `CANCELLED`.
5. **Team member.** On a team booking, member B sees it with `role = TEAM_MEMBER` and can open the detail.
   Set B's assignment to `REMOVED`: B's list no longer contains it and the detail returns 404.
6. **Isolation.** Provider A cannot see provider B's bookings in the list, and `GET /bookings/{B's jobId}`
   returns 404.
7. **Paging.** With `limit=1`, follow `nextCursor` to the end. Every booking appears exactly once and the
   last page has `nextCursor = null`.
8. **Read-only.** Calling the list repeatedly changes no booking, payment or offer status.
9. **Availability.** `PUT .../availability {"availabilityStatus":"OFFLINE"}` leaves name, bio and market
   unchanged. For a suspended provider, `AVAILABLE` returns 409 and `OFFLINE` returns 200 with `status = SUSPENDED`.
