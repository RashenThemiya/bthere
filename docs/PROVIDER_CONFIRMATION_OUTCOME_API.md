# Provider confirmation and payment outcome

This describes the backend source contract. The `outcomeReason` field and provider-side
`PAYMENT_REVIEW_REQUIRED` event require deployment of the code introducing them.
All routes below require a `SERVICE_PROVIDER` bearer token.

## Recover current state

On a fresh device or after restart, page through `GET /api/v1/providers/me/bookings?scope=ALL`.
Accepted bookings appear with `jobId`, `requestId`, job `status`, `requestStatus`,
`paymentStatus` and `paymentDeadlineAt`. Cancelled or expired bookings are in `HISTORY`.
Then the primary assigned provider can read
`GET /api/v1/providers/me/booking-requests/{requestId}/payment-window`:

```json
{
  "requestId": 501,
  "status": "EXPIRED",
  "paymentStatus": "NOT_STARTED",
  "confirmationExpiresAt": "2026-11-08T04:02:00Z",
  "paymentDeadlineLimit": "2026-11-08T04:17:00Z",
  "paymentRetryStartedAt": null,
  "canPay": false,
  "canCancel": false,
  "canExtend": false,
  "outcomeReason": "CONFIRMATION_TIMEOUT"
}
```

`status` is authoritative; `outcomeReason` is `CUSTOMER_CANCELLED`,
`PROVIDER_CANCELLED`, `CONFIRMATION_TIMEOUT`, `SYSTEM_AUTO_CANCELLED`, or null.
Null means no recorded cause, including historical cancellations from before this
change and other cancellation paths; do not infer a cause. A subsequent customer
cancellation of an expired request preserves the timeout reason. Confirmed booking
details may also include the separate cancellation summary. The payment-window read
is restricted to the assigned primary provider, not team members.

There is no customer action specifically named decline-provider. The decline endpoint
belongs to providers declining offers. Customer request cancellation is not a decline.

`confirmationExpiresAt` is the current unpaid confirmation deadline; a failed
payment can open a retry window. `paymentDeadlineLimit` is the extension limit,
and `paymentRetryStartedAt` records the first retry window. An elapsed deadline is
not an expiry while status is `PAYMENT_PENDING` or `PAYMENT_RECONCILIATION`.
Pending is resolved by the gateway callback; after 15 minutes without resolution
the request moves to reconciliation and retains capacity. A verified callback or
administrative review resolves the outcome. Never infer final failure from the clock.

## Events

Use the list's `eventCursor`, then poll `GET /api/v1/providers/me/booking-events?after={eventCursor}`.
Event IDs are ordered and the endpoint returns at most 100; advance the cursor and
continue until caught up. Events are hints: reload the current state after an event
and also on resume, because checkout initiation has no provider event and delivery
can be delayed. `OFFER_CANCELLED` is also used for other reasons and is not itself
proof of customer cancellation or timeout.

Provider events include `OFFER_ACCEPTED`, `OFFER_CANCELLED`, `PAYMENT_FAILED`,
`PAYMENT_DEADLINE_EXTENDED`, `PAYMENT_METHOD_CHANGED`, `BOOKING_CONFIRMED`,
`BOOKING_CANCELLED_BY_CUSTOMER`, `PROVIDER_BOOKING_AUTO_CANCELLED`, and
`PAYMENT_REVIEW_REQUIRED` for the transition to reconciliation. Not every payment
review path emits a provider event. For example, the poll response can include:

```json
[
  {
    "eventId": 1234,
    "userId": 42,
    "requestId": 501,
    "offerId": null,
    "jobId": null,
    "eventType": "PAYMENT_REVIEW_REQUIRED",
    "createdAt": "2026-11-08T04:17:00Z",
    "expiresAt": null,
    "deliveryStatus": "PENDING",
    "deliveryAttempts": 0,
    "nextDeliveryAt": "2026-11-08T04:17:00Z"
  }
]
```

`jobId` can be null on booking events; use `requestId` to reload the payment window.
Delivery metadata and timestamps vary. `expiresAt` is populated for some events,
such as `PAYMENT_FAILED` and `PAYMENT_DEADLINE_EXTENDED`, with the current deadline.
