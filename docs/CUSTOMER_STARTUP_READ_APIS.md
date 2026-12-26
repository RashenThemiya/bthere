# Customer startup read APIs

Status: implemented on 2026-12-21 and shipped in commit `fdae442`. **Deployed** to `https://staging-api.bthere.site` and `https://jobhub.pentarixlabs.com` (2026-12-25 deploy, `f9668d6`). All three endpoints are read-only: they take no lock, never expire a request and change nothing. Examples use synthetic values.

All require `Authorization: Bearer <accessToken>` with the `CUSTOMER` role. Without a token: 401. With another role: 403.

| Method and path | Purpose |
|---|---|
| GET `/api/v1/customers/me/booking-requests/active` | Owned requests that need attention or payment recovery |
| GET `/api/v1/customers/me/booking-requests/batch?ids=…` | Read back specific owned request IDs |
| GET `/api/v1/customers/me/home/service-preview?marketId=…` | Home preview: first unique service options |

These endpoints stay unchanged: GET `/booking-requests/{id}`, GET `/booking-requests/{id}/payment-window`, GET `/booking-events` and the services/options catalog endpoints.

## 1. Active booking requests

`GET /api/v1/customers/me/booking-requests/active?limit=50&cursor=<nextCursor>`

| Param | Rule |
|---|---|
| `limit` | 1–100, default 50 |
| `cursor` | Optional; the `nextCursor` from the previous page, used unchanged. Unknown or garbled value → 400 |

**Included statuses:** `MATCHING`, `AWAITING_CUSTOMER_CONFIRMATION`, `PAYMENT_PENDING`, `PAYMENT_RECONCILIATION`, `PAYMENT_REVIEW`.

**Excluded statuses:** confirmed or running bookings (`CONFIRMED`, `IN_PROGRESS`, `AWAITING_COMPLETION_CONFIRMATION`, `NO_SHOW_REVIEW`; use the bookings screens) and terminal states (`COMPLETED`, `CANCELLED`, `UNMATCHED`, `EXPIRED`, `PAYMENT_FAILED`).

**Ordering:** ascending `requestId`, with keyset pagination. The order is stable: a request that changes status keeps its position, and new requests always appear on later pages.

**Status may be out of date:** rows show the stored status. A request whose deadline has passed can still appear here until the background worker moves it on. GET `/booking-requests/{id}` applies due expiry when it is called. Before showing a deadline action (pay, confirm), read the request's detail or payment window.

200:

```json
{
  "items": [
    {
      "requestId": 812, "status": "PAYMENT_PENDING", "selectionMode": "OPEN_REQUEST",
      "offerId": 3301, "providerId": 15, "offerExpiresAt": null, "confirmationExpiresAt": "2026-12-21T09:40:00Z",
      "jobId": 7001, "paymentStatus": "PENDING", "expectedAmount": 2500.00, "currencyCode": "LKR",
      "platformFeePercentage": 10.00, "platformFee": 250.00, "providerEarnings": 2250.00,
      "settlementStatus": null, "settlementOperationId": null, "paymentFundingMode": "GENIE_SANDBOX", "paymentMethod": "CARD",
      "actualStartedAt": null, "actualFinishedAt": null, "completionConfirmedAt": null,
      "marketId": 1, "marketTimezone": "Asia/Colombo",
      "startDatetime": "2026-12-22T10:00:00", "expectedEndDatetime": "2026-12-22T12:00:00",
      "startDatetimeUtc": "2026-12-22T04:30:00Z", "expectedEndDatetimeUtc": "2026-12-22T06:30:00Z",
      "autoCancelAt": null, "autoCancelHold": null, "cancellation": null, "extraAmount": null, "extendsJobId": null
    }
  ],
  "nextCursor": "cjo4MTI",
  "eventCursor": 4410,
  "serverTime": "2026-12-21T09:31:02Z"
}
```

- Each item is exactly the existing **Request View**, the same object GET `/booking-requests/{id}` returns.
- Money fields are JSON numbers in the request currency with 2 decimals. Use them as decimals; don't convert them to float cents.
- `nextCursor: null` means the last page.

### Coordinating with booking events

1. The server reads `eventCursor`, the newest booking-event id for this user, **before** it reads the rows. Every page carries the cursor value read at the time of that request.
2. Keep the `eventCursor` from the **first** page. After the last page, poll GET `/booking-events?after=<that eventCursor>`.
3. An event for a change committed while you were paging has an id greater than the cursor, so it will be in that poll. The event may repeat something the snapshot already shows. Treat events as hints: re-read the affected request with GET `/{id}` (or batch). Processing them twice is safe.
4. Not every server-side transition is guaranteed to emit an event. Re-read requests after an app resume or reconnect, and before any payment action.

### Locally remembered requests missing from the collection

**A request missing from the collection only means its current status is not in the included list.** It doesn't mean the request failed or was cancelled, and it doesn't give permission to retry a payment or create a new request.

For every locally remembered ID that the collection doesn't contain, read it back (batch or GET `/{id}`), then act on the returned `status` and `paymentStatus`. If it's in `notFound` (deleted, not yours, or never existed), stop tracking it and don't retry anything.

## 2. Batch readback

`GET /api/v1/customers/me/booking-requests/batch?ids=812,815,99`. Repeating the parameter also works: `ids=812&ids=815`.

- 1–50 distinct positive IDs. Duplicates are ignored, and the response keeps the order you sent.
- This works for **any** status, terminal ones included.
- Unknown IDs and IDs owned by another user both go into `notFound`. They aren't reported separately, so ownership is never revealed.

200:

```json
{
  "items": [ { "requestId": 812, "status": "PAYMENT_PENDING", "…": "same Request View fields as above" },
             { "requestId": 815, "status": "COMPLETED", "…": "…" } ],
  "notFound": [99],
  "eventCursor": 4410,
  "serverTime": "2026-12-21T09:31:03Z"
}
```

Batch is read-only. Unlike GET `/{id}`, it doesn't apply due expiry.

## 3. Home service preview

`GET /api/v1/customers/me/home/service-preview?marketId=1&limit=3`

| Param | Rule |
|---|---|
| `marketId` | Required; must be an active market (existing errors from the services endpoint) |
| `limit` | 1–10, default 3 |

**Selection rules:**
- The server walks the catalog in the same order as GET `/services?marketId=` (only services with an active offering in that market), and within each service in the same order as GET `/services/{id}/options`.
- It takes the first `limit` **unique** `optionId`s.
- **Shared options:** an option listed under several services is shown once, with the **first service in that order** as its parent. That parent is deterministic and is a valid `serviceTypeId` for the existing booking-context and search calls.
- **Ineligible options are not filtered out.** They keep their `access` status: `NEEDS_DETAILS`, `PENDING_REVIEW`, `REJECTED` or `RESTRICTED`. The access values are the same as on the options endpoint.
- `hasMore: true` means at least one more unique option exists, so show "View all" (it goes to the existing services screen).

200:

```json
{
  "marketId": 1,
  "items": [
    {
      "service": { "id": 3, "name": "Hospital Caregiver", "description": "…", "iconUrl": "https://…/icon.png", "status": "ACTIVE", "icon": { "…": "existing service media" } },
      "option":  { "optionId": 12, "name": "Day shift (8h)", "…": "existing ServiceOptionResponse fields, artwork URLs and display order" },
      "access":  { "status": "ELIGIBLE", "action": "CONTINUE", "eligibility": { "eligible": true, "reasons": [] } }
    },
    {
      "service": { "id": 3, "name": "Hospital Caregiver", "…": "…" },
      "option":  { "optionId": 14, "name": "Night shift (12h)", "…": "…" },
      "access":  { "status": "PENDING_REVIEW", "action": "WAIT_FOR_REVIEW", "eligibility": { "eligible": false, "reasons": [ { "code": "PENDING", "…": "…" } ] } }
    }
  ],
  "hasMore": true,
  "serverTime": "2026-12-21T09:31:04Z"
}
```

`service`, `option` and `access` use the existing DTOs unchanged (`ProviderTypeResponse`, `ServiceOptionResponse`, `Access`).

**Caching:** responses are private to the user and sent with no cache headers. Cache them in memory per (user, market). Refresh on:
- app foreground
- market change
- a document upload, or a document review notification
- the profile change that affects eligibility (date of birth)

Don't share the cache across users.

## Errors

`application/problem+json`, existing handlers:

| HTTP | When |
|---|---|
| 400 | Bad `limit`, bad `cursor`, empty, too many or non-positive `ids`, missing or non-numeric `marketId`; inactive market (existing message) |
| 401 / 403 | Missing token / not a Customer |
| 404 | Customer profile not found (preview, existing behavior) |

```json
{"type":"about:blank","title":"Invalid request value","status":400,"detail":"limit must be between 1 and 100","instance":"/api/v1/customers/me/booking-requests/active"}
```

## Validation

Unit tests:
- Active paging, and the event cursor being read before the rows.
- No locks and no saves.
- Bad cursor and bad limit.
- Batch: owned rows, `notFound` for unknown or foreign IDs, duplicate IDs, the 50-ID limit.
- Preview: catalog order, first parent for a shared option, an ineligible option kept, `hasMore`, limit bounds.

Result: `BookingRequestServiceTest` 82/82, `HomePreviewServiceTest` 3/3, `CustomerDiscoveryServiceTest` 15/15. Nothing has been tested on staging; that needs a deploy first.
