# Booking offer timing contract (Provider app)

Status: **implemented locally, not deployed.** Additive only: no field was removed, renamed or retyped, and no
response changed shape. Existing clients that ignore unknown fields need no change.

Use these fields for the incoming-offer countdown, delayed-push handling, recovery after restart and service artwork.

## 1. Field meanings (same on every channel)

| Field | Meaning |
|---|---|
| `offeredAt` | When the offer was created: the offer row's own creation time, truncated to whole **milliseconds**. It does not change on push retries, REST re-reads or app restarts. |
| `expiresAt` | The offer deadline. **Authoritative**, unchanged by this work. After this instant accept returns 409. |
| `responseWindowSeconds` | `expiresAt − offeredAt`, **rounded half-up** to whole seconds, never negative. It is the effective window *after* the deadline was capped to the request's matching deadline, so a capped offer reports the shorter value (for example 20 instead of 60). |
| `serverTime` | The server clock when **this payload** was built: per REST response, or per FCM send attempt. It is not the offer time. |
| `serviceTypeId`, `optionId`, `marketId` | Catalog ids for artwork and labels. `marketId` is left out when the request has none. |

Rules for the countdown:

- Count down to `expiresAt`. Use `responseWindowSeconds` only to draw progress (elapsed share = time since `offeredAt` ÷ window).
- Estimate clock offset from `serverTime`. On FCM, `serverTime` is when the payload was built for that send attempt, so it does not include the time the push spent in transit. Prefer a fresh REST `serverTime` when one is available.
- `offeredAt + responseWindowSeconds` can differ from `expiresAt` by up to 0.5 s because of rounding. When they disagree, `expiresAt` is correct.

## 2. Timestamp format

- All timestamps are UTC ISO-8601 with a `Z` suffix (Java `Instant.toString()` / Jackson default).
- **The number of fractional digits varies.** Java leaves out the fraction when it is zero and otherwise prints 3, 6 or 9 digits. Parse with a lenient ISO-8601 parser.
  - `offeredAt`: 0 or 3 digits (millisecond truncation).
  - `expiresAt`: 0, 3 or 6 digits (stored to the microsecond; unchanged from today).
  - `serverTime`: 0 to 9 digits, depending on the platform clock (6 on Linux).
- `responseWindowSeconds` is a JSON number in REST and a string in FCM and WebSocket `data`.

## 3. REST: `GET /api/v1/providers/me/booking-offers`

The response is still a top-level JSON array. Each item gains three fields at the end: `offeredAt`,
`responseWindowSeconds` and `serverTime`. Each item has its own `serverTime`; one response gives every item the same value.
`serviceTypeId`, `optionId` and `marketId` were already returned and are unchanged. REST is the authoritative
recovery source: call it on app start, resume, reconnect and whenever an FCM payload looks stale.

```json
[
  {
    "offerId": 1001,
    "requestId": 501,
    "status": "PENDING",
    "expiresAt": "2026-12-27T08:31:00.482113Z",
    "serviceTypeId": 3,
    "optionId": 12,
    "deliveryMode": "AT_LOCATION",
    "startDatetime": "2026-12-28T09:00:00",
    "expectedEndDatetime": "2026-12-28T13:00:00",
    "requestedPickupTime": null,
    "providerLocationId": null,
    "expectedAmount": 4000.00,
    "currencyCode": "LKR",
    "pickup": null,
    "destination": null,
    "meetingPoint": null,
    "platformFeePercentage": 10.00,
    "platformFee": 400.00,
    "providerEarnings": 3600.00,
    "marketId": 1,
    "marketTimezone": "Asia/Colombo",
    "startDatetimeUtc": "2026-12-28T03:30:00Z",
    "expectedEndDatetimeUtc": "2026-12-28T07:30:00Z",
    "requestedPickupTimeUtc": null,
    "hospitalName": "Sample Hospital",
    "extendsJobId": null,
    "offeredAt": "2026-12-27T08:30:00.479Z",
    "responseWindowSeconds": 60,
    "serverTime": "2026-12-27T08:30:12.904417Z"
  }
]
```

## 4. FCM: `BOOKING_OFFER`

New `data` keys, all strings: `offeredAt`, `responseWindowSeconds`, `serviceTypeId`, `optionId`, `marketId`.
`expiresAt` and `serverTime` were already sent and keep their meaning (`serverTime` = this attempt's build time).

Unchanged: `eventId`, `requestId`, `offerId`, `type`, `notificationId`, `title`, `body`; Android data-only,
priority HIGH, TTL = seconds left until `expiresAt` at send time, collapse key `booking-{requestId}`; iOS
time-sensitive alert with `booking_ring.caf`, `apns-expiration` and `thread-id`.

- On a retry, `offeredAt`, `expiresAt` and `responseWindowSeconds` are identical to the first attempt. Only `serverTime` and the TTL change.
- `serviceTypeId`, `optionId` and `marketId` are copied from the inbox row written with the event. If that row is missing they are left out and the push still rings. Fetch them from REST in that case.

```json
{
  "message": {
    "token": "<device-token>",
    "data": {
      "eventId": "88001",
      "requestId": "501",
      "type": "BOOKING_OFFER",
      "serverTime": "2026-12-27T08:30:00.516221Z",
      "notificationId": "7301",
      "offerId": "1001",
      "expiresAt": "2026-12-27T08:31:00.482113Z",
      "offeredAt": "2026-12-27T08:30:00.479Z",
      "responseWindowSeconds": "60",
      "serviceTypeId": "3",
      "optionId": "12",
      "marketId": "1",
      "title": "New booking request",
      "body": "Open the app to accept before the offer expires."
    },
    "android": { "priority": "HIGH", "ttl": "59s", "collapse_key": "booking-501" },
    "apns": {
      "headers": { "apns-expiration": "1798360259", "apns-push-type": "alert", "apns-priority": "10" },
      "payload": { "aps": { "content-available": 1, "alert": { "title": "New booking request", "body": "Open the app to accept before the offer expires." },
                            "sound": "booking_ring.caf", "interruption-level": "time-sensitive", "thread-id": "booking-501" } }
    }
  }
}
```

## 5. WebSocket and inbox: `NotificationView.data`

For `BOOKING_OFFER` rows, `data` now holds `offeredAt`, `expiresAt`, `responseWindowSeconds`, `serviceTypeId`,
`optionId` and `marketId` (if any), all strings. The values are fixed when the offer is created, and the same
`data` also comes back from the notifications REST inbox. Other booking notification types keep an empty `data`.
WebSocket messages have no `serverTime`. Use REST for clock sync.

```json
{
  "type": "NOTIFICATION",
  "notification": {
    "notificationId": 7301, "type": "BOOKING_OFFER", "title": "New booking request",
    "message": "A customer requested your service. Accept before the offer expires.",
    "requestId": 501, "jobId": null, "read": false, "readAt": null, "createdAt": "2026-12-27T08:30:00.481Z",
    "eventId": 88001, "offerId": 1001, "referenceType": "BOOKING_REQUEST", "referenceId": 501, "category": "BOOKING",
    "data": { "offeredAt": "2026-12-27T08:30:00.479Z", "expiresAt": "2026-12-27T08:31:00.482113Z",
              "responseWindowSeconds": "60", "serviceTypeId": "3", "optionId": "12", "marketId": "1" }
  },
  "unreadCount": 3
}
```

## 6. Booking events: `GET /providers/me/booking-events`

For `BOOKING_OFFER` events created after this change, `createdAt` **equals** `offeredAt` exactly, because dispatch now
stamps the event with the offer's creation instant. Before this change, `createdAt` was read from the clock a few
milliseconds after the offer was inserted, so it was close to the offer time but not equal to it. No new field and no schema migration were
needed. For the other event types, `createdAt` is still the time the event was written.

## 7. Sensitive data

The new fields are ids and timestamps only. No customer name, phone, address, note or amount was added to FCM or
WebSocket payloads. The FCM builder copies only the three numeric catalog ids from the inbox row and drops any other
key.

## 8. What did not change

Offer deadlines, matching timeout, offer timeout, the 120 s extension ring, group size, candidate order, accept and decline rules,
payments and wallet. The Customer app's payloads are unchanged.

## 9. Implementation notes for backend reviewers

- `offeredAt` is read from `booking_offer.created_at`, which is stored in server-local time like every `CreatedEntity`, and converted
  with the JVM zone. The notification inbox's `createdAt` uses the same convention. The JVM zone must stay the same between
  writing and reading (today: container default).
- Offers that are already live during the deploy report REST `offeredAt` from their row, while their older event `createdAt` is a few ms
  later. This affects only offers live during the rollout, for at most one offer window.
