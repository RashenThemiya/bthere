# Provider Requests: hospital name and date filter

Supports the provider app's Requests cards (All / Bookings / Offers tabs):

| Endpoint | Change |
|---|---|
| `GET /api/v1/providers/me/bookings` | New card field `hospitalName`; new query `scheduledDate`; new page field `scheduledDate` |
| `GET /api/v1/providers/me/booking-offers` | New offer field `hospitalName`; new query `scheduledDate` |

Without `scheduledDate`, both endpoints behave exactly as before. Unfiltered cursors are still plain numbers.
Ownership, team access, acceptance, payment and status-transition rules are unchanged.

## 1. `hospitalName`

- Source: the booking's answer to the Caregiver booking field with code `CG_HOSPITAL_NAME`.
  - Bookings: the answer stored with the job (`job_custom_field_answer.field_code`).
  - Offers (no job yet): the matching answer in the customer's booking request.
- Value: the text answer with surrounding whitespace trimmed.
- `null` when the booking has no such answer, the answer is blank or not text, or the service is not Caregiver.
- No other patient answers are added to either list. Full answers remain on
  `GET /providers/me/bookings/{jobId}` only.
- Query cost: one query per bookings page (`job_id IN (...) AND field_code = 'CG_HOSPITAL_NAME'`). Offers make one
  field-definition query for the whole list, and none when no offer has answers. No per-card queries.
- Privacy: before acceptance, offers already expose `pickup`, `destination` and `meetingPoint` (exact address and
  coordinates). A hospital name is a care location and reveals less than those fields, so the offer is treated
  the same way. No patient name, ward, bed, notes or documents are exposed.

## 2. `scheduledDate` semantics

- Format: `YYYY-MM-DD` (ISO calendar date, strict: `2026-02-30`, `2026-2-3` and date-times are rejected).
  Leading/trailing spaces are ignored. An empty value means no filter.
- Meaning: the booking's **market-local** start date, in the booking market's `marketTimezone`. It does not
  depend on the device time zone or the server time zone.
  - Bookings: `startDatetime` (stored market-local). For rides this is the pickup time. For a "now" booking
    accepted after its requested start, it is the start time adjusted at acceptance.
  - Offers: the requested `startDatetime`, or `requestedPickupTime` for a ride.
  - A booking at `2026-12-01T00:00:00` market time matches `2026-12-01`. A booking at `2026-12-01T23:59:59`
    matches `2026-12-01`. A booking at `2026-12-02T00:00:00` does not.
  - Example (Asia/Colombo, +05:30): `startDatetime 2026-12-02T03:00:00`, `startDatetimeUtc 2026-12-01T21:30:00Z`
    matches `scheduledDate=2026-12-02`, not `2026-12-01`.
- Bookings without a start time (legacy rows) never match a date filter.
- To match what the user sees on a card, build the date from the card's `startDatetime` (market-local),
  not from `startDatetimeUtc` converted to the phone's time zone.

## 3. Bookings with `scheduledDate`

```http
GET /api/v1/providers/me/bookings?scope=ALL&scheduledDate=2026-12-01&limit=50
```

- Works with `scope`, `status`, `limit` and `cursor`. The date is part of the database query, so it is applied
  **before** the page limit and the keyset cursor. Each page contains only matching bookings.
- Sort order is unchanged: `jobId` descending.

Response (one item shown):

```json
{
  "scope": "ALL",
  "scheduledDate": "2026-12-01",
  "items": [
    {
      "jobId": 503,
      "requestId": 4401,
      "status": "CONFIRMED",
      "requestStatus": "CONFIRMED",
      "paymentMethod": "CARD",
      "paymentStatus": "PAID",
      "paymentDeadlineAt": null,
      "role": "PRIMARY",
      "serviceTypeId": 3,
      "serviceName": "Caregiver",
      "optionId": 13,
      "optionName": "Hospital Care",
      "hospitalName": "Colombo General Hospital",
      "deliveryMode": "PROVIDER_TO_CUSTOMER",
      "schedulingModel": "TIME_BASED",
      "fulfillmentModel": "ONE_TO_ONE",
      "providerLocationId": null,
      "meetingPointName": "Colombo General Hospital, Colombo 08",
      "latitude": 6.9174,
      "longitude": 79.8680,
      "destinationAddress": null,
      "destinationLatitude": null,
      "destinationLongitude": null,
      "currencyCode": "LKR",
      "expectedAmount": 5000.00,
      "platformFee": 500.00,
      "providerEarnings": 4500.00,
      "marketId": 1,
      "marketTimezone": "Asia/Colombo",
      "startDatetime": "2026-12-01T09:00:00",
      "expectedEndDatetime": "2026-12-01T13:00:00",
      "startDatetimeUtc": "2026-12-01T03:30:00Z",
      "expectedEndDatetimeUtc": "2026-12-01T07:30:00Z",
      "actualStartedAt": null,
      "actualFinishedAt": null,
      "completionConfirmedAt": null
    }
  ],
  "nextCursor": "d1.NDg4fDIwMjYtMTItMDF8QUxMfEFXQUlUSU5HX0NPTVBMRVRJT05fQ09ORklSTUFUSU9OLEFXQUlUSU5HX1BBWU1FTlQsQ0FOQ0VMTEVELENPTVBMRVRFRCxDT05GSVJNRUQsSU5fUFJPR1JFU1MsTk9fU0hPV19SRVZJRVcsUEVORElORw",
  "eventCursor": 812,
  "serverTime": "2026-12-01T04:12:09.531Z"
}
```

No match:

```json
{ "scope": "ALL", "scheduledDate": "2026-12-25", "items": [], "nextCursor": null,
  "eventCursor": 812, "serverTime": "2026-12-01T04:12:09.531Z" }
```

### Cursor behavior

| Request | Cursor returned / accepted |
|---|---|
| No `scheduledDate` | Plain number, unchanged (`"502"`). |
| With `scheduledDate` | Opaque string starting with `d1.`. It is bound to the `scheduledDate`, `scope` and `status` set of the first page. |

- For the next page, send the cursor back unchanged **with the same `scheduledDate`, `scope` and `status`**.
  `limit` may change between pages. `scope` case and `status` order do not matter.
- Treat every cursor as opaque. Do not parse or build it.
- Changing the date or a filter means starting again without `cursor`.

## 4. Offers with `scheduledDate`

```http
GET /api/v1/providers/me/booking-offers?scheduledDate=2026-12-01
```

The response is still a plain array without paging. Only live offers whose market-local requested start (or
pickup time for a ride) falls on the date are returned. With no match the response is `[]`.

```json
[
  {
    "offerId": 9001,
    "requestId": 4410,
    "status": "PENDING",
    "expiresAt": "2026-12-01T04:13:09Z",
    "serviceTypeId": 3,
    "optionId": 13,
    "deliveryMode": "PROVIDER_TO_CUSTOMER",
    "startDatetime": "2026-12-01T18:00:00",
    "expectedEndDatetime": "2026-12-01T22:00:00",
    "requestedPickupTime": null,
    "providerLocationId": null,
    "expectedAmount": 5000.00,
    "currencyCode": "LKR",
    "pickup": null,
    "destination": null,
    "meetingPoint": { "name": "Main entrance", "addressLine1": "Regent Street", "addressLine2": null,
                      "city": "Colombo 08", "district": "Colombo", "province": "Western", "postalCode": null,
                      "country": "Sri Lanka", "latitude": 6.9174, "longitude": 79.8680, "instructions": null },
    "platformFeePercentage": 10.00,
    "platformFee": 500.00,
    "providerEarnings": 4500.00,
    "marketId": 1,
    "marketTimezone": "Asia/Colombo",
    "startDatetimeUtc": "2026-12-01T12:30:00Z",
    "expectedEndDatetimeUtc": "2026-12-01T16:30:00Z",
    "requestedPickupTimeUtc": null,
    "hospitalName": "Colombo General Hospital"
  }
]
```

For Requests → All on a date, call both endpoints with the same `scheduledDate`:
`/booking-offers?scheduledDate=D` and `/bookings?scope=ALL&scheduledDate=D` (follow `nextCursor`).

## 5. Errors (ProblemDetail JSON with `status`, `title`, `detail`, `code`)

| Status | `code` | `detail` | When |
|---|---|---|---|
| 400 | `INVALID_SCHEDULED_DATE` | `scheduledDate must be a valid date in YYYY-MM-DD format` | Either endpoint, bad date |
| 400 | `CURSOR_FILTER_MISMATCH` | `cursor was issued for different scheduledDate, scope or status filters; send the same filters as the first page or restart paging without a cursor` | Filtered cursor sent with a different date/scope/status |
| 400 | `CURSOR_FILTER_MISMATCH` | `cursor was issued for a scheduledDate-filtered list; send the same scheduledDate, scope and status, or restart paging without a cursor` | Filtered cursor sent without `scheduledDate` |
| 400 | `CURSOR_FILTER_MISMATCH` | `cursor was issued for a list without scheduledDate; restart paging without a cursor` | Plain numeric cursor sent with `scheduledDate` |
| 400 | — | `Invalid cursor` | Malformed cursor |

All existing errors (unknown `scope`, `status` outside scope, `limit` not 1–100, 401/403/404) are unchanged.
On a `CURSOR_FILTER_MISMATCH`, drop the cursor and reload page one with the current filters.
