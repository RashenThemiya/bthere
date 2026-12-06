# Extending a booking

Implemented locally on 2026-12-07; not deployed. Needs migration V004 (Flyway).

A customer can extend a paid, time-booked booking (for example Hospital Caregiver) by whole hours, any time before its
end. The extension is a **new linked booking** that starts at the current end. It is **priced like a new booking**:
the first hour costs Rs 1,500, so +2 h costs Rs 1,650, not the continued tiered price. It has its own payment.

```
Booking 70  (14:00–18:00, IN_PROGRESS)
   │  customer: "Extend +2 h"
   ▼
Extension request (extendsJobId 70) ── rings the same caregiver only, for 2 minutes
   ├─ accepts ─► customer pays (5 min, card or wallet) ─► booking 71 (18:00–20:00, CONFIRMED)
   │                at 18:00 booking 71 starts by itself (no start code); booking 70 is finished
   └─ declines / no answer / busy at 18:00 ─► request UNMATCHED
                   app asks: "Your caregiver can't stay. Find another caregiver from 18:00, Rs 1,650?"
                   ─► retry searches every caregiver (normal ring time, add-extra allowed)
```

## 1. Extend

`POST /api/v1/customers/me/bookings/{jobId}/extensions` (CUSTOMER), header `Idempotency-Key`.

```json
{"hours": 2, "paymentMethod": "CARD"}
```

- `hours`: 1–24, from the booking's current end.
- `paymentMethod`: optional, `CARD` or `WALLET`; defaults to the booking's own. Wallet must cover the price.
- Hospital, patient and other booking answers are copied from the booking.

`201` returns the normal booking-request view (`GET /booking-requests/{id}`) with `extendsJobId: 70`. From here it is
the normal booking-request flow: poll the request or use booking events, then pay with
`POST /booking-requests/{id}/confirm` / `confirm-wallet` / `confirm-mock-card` within the payment window.

| 409 `code` | When |
|---|---|
| `BOOKING_NOT_EXTENDABLE` | Booking is not paid and `CONFIRMED`/`IN_PROGRESS`, has reached its end time, is not time-booked, or was not found by searching. |
| `EXTENSION_IN_PROGRESS` | An extension of this booking is still being arranged (ringing or awaiting payment). |
| `ALREADY_EXTENDED` | This booking already has a paid extension: extend that one (its `jobId` is in the message) to add more time. |

Replaying the same `Idempotency-Key` returns the same request.

## 2. Same caregiver first

The first round rings only the booking's caregiver, for **2 minutes** (`booking.extension.same-provider-ring-seconds`),
even while they are working. They are skipped (the request ends `UNMATCHED` straight away) when they are not
available then, for example another booking from 18:00 or outside their weekly hours.

Provider offers (`GET /providers/me/booking-offers`) have `extendsJobId`. Show "Extend your current booking
+2 h · Rs 1,485 for you" instead of a new-booking ring. Accept and decline are the normal offer endpoints.

## 3. Nobody from the same caregiver: search others

When the request is `UNMATCHED`, ask the customer whether to look for another caregiver. If yes:
`POST /api/v1/customers/me/booking-requests/{requestId}/retry` (optionally with `extraAmount`, see
[add extra](BOOKING_REQUESTS_API.md#add-extra-when-searching-again)). This searches every caregiver with the normal
ring time; the new request keeps `extendsJobId`. A different caregiver gets a normal booking with a **start code**
(handover at 18:00). If the earlier booking was cancelled meanwhile, retry returns 409 `BOOKING_NOT_EXTENDABLE`.

## 4. What happens next (server, every minute)

| Situation | Result |
|---|---|
| Paid extension with the **same** caregiver reaches its start, and the caregiver had started the earlier booking | Extension becomes `IN_PROGRESS` with no start code (`BOOKING_STARTED` to the customer, `EXTENSION_STARTED` to the caregiver). An earlier booking still `IN_PROGRESS` moves to `AWAITING_COMPLETION_CONFIRMATION` (`COMPLETION_REQUESTED`). The caregiver finishes only the last part. |
| Same caregiver, but the earlier booking was never started | Extension cancelled, **full refund**, no penalty (`PARENT_BOOKING_NOT_STARTED`). |
| Earlier booking cancelled or under no-show review | Paid extension cancelled with a **full refund** and no penalty (`PARENT_BOOKING_CANCELLED`); an unpaid extension request is stopped. |
| Different caregiver | Normal booking: start code, auto-cancel and no-show rules. |

When the customer confirms completion of an extension, an earlier part that is still waiting for confirmation is
confirmed too, so one tap settles both. Each part is paid out separately.

## 5. Cancelling

A **paid extension cannot be cancelled by the customer**: preview and cancel return 409
`EXTENSION_NOT_CANCELLABLE`. Before payment the request can be cancelled as usual
(`POST /booking-requests/{id}/cancel`). The caregiver may still cancel under the normal provider rules (customer
refunded in full, caregiver penalty).

## 6. Listing

`GET /api/v1/customers/me/bookings/{jobId}/extensions` returns every extension request of the booking, oldest first
(including declined and cancelled ones). Show the booking as "14:00–20:00 (extended)" when one is `CONFIRMED` or later.
