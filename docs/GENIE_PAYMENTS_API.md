# Genie Business card checkout for booking requests

Genie Business (Dialog Pay) is the card gateway for CARD booking requests. It replaces the PayHere form
checkout when an admin selects `GENIE` in payment settings. The PayHere code stays in place, switched off.
The flow, deadlines and states are the same as in [BOOKING_REQUESTS_API.md](BOOKING_REQUESTS_API.md); only
the checkout step differs.

## App flow

1. After the provider accepts, call `POST /api/v1/customers/me/booking-requests/{id}/confirm` with the same
   body as before (`cardMethod` VISA or MASTER, plus contact fields). With Genie selected the server creates
   a Genie transaction and returns:

   ```json
   {
     "actionUrl": "https://transaction.uat.geniebiz.lk/6b17b40d43e724410e7162bf?t=...",
     "fields": {"transactionId": "6b17b40d43e724410e7162bf"},
     "status": "PAYMENT_PENDING",
     "provider": "GENIE",
     "launchMode": "REDIRECT",
     "returnUrl": "https://<backend>/api/v1/payments/genie/return"
   }
   ```

2. `launchMode` decides what the app does:
   - `REDIRECT` (Genie): open `actionUrl` as a normal GET in a web view or in-app browser. Do not post `fields`.
   - `POST_FORM` (PayHere, old): post `fields` to `actionUrl` as before. Older stored checkouts have
     `provider` and `launchMode` null; treat that as `POST_FORM`.
3. The customer pays on Genie's page with a card, QR or wallet. Card details never reach our server or the app.
4. When the web view navigates to a URL that starts with `returnUrl`, close it. That page only says
   "Payment finished"; it does not mean the payment succeeded.
5. Call `POST /api/v1/customers/me/booking-requests/{id}/payment/refresh` (no body). The server reads the
   transaction from Genie and returns the updated request View. `status` CONFIRMED means paid. A failed or
   cancelled payment returns the request to `AWAITING_CUSTOMER_CONFIRMATION` with `paymentStatus` FAILED, so
   the customer can confirm again inside the retry window (EXPIRED if that window has already passed). While it is still PAYMENT_PENDING, poll
   `GET /booking-requests/{id}` or listen for booking events: the Genie webhook usually arrives within seconds.

Calling `/confirm` again while the payment is pending returns the same `actionUrl`. Each new attempt after a
failure creates a new Genie transaction. An unpaid Genie link expires after 15 minutes, matching the move to
PAYMENT_RECONCILIATION.

## Saved cards

Customers can keep cards so they don't type them every time. Card numbers are still typed only on Genie's page;
Genie stores the card and we only ever see the brand, last four digits and expiry. Paths begin
`/api/v1/customers/me` (CUSTOMER role). Saved cards also work for providers at `/api/v1/me/saved-cards`, and pay
wallet top-ups: see [WALLET_TOPUPS_API.md](WALLET_TOPUPS_API.md). While Genie is not the selected gateway, the list is empty.

| Call | Result |
| --- | --- |
| `GET /saved-cards` | `[{"cardId":"6b17...","brand":"VISA","last4":"1019","expiryMonth":"01","expiryYear":"2039"}]` |
| `POST /saved-cards` (no body) | Checkout with `launchMode` REDIRECT: open `actionUrl`, the customer enters a card, close at `returnUrl`, then reload the list. Genie's page shows LKR 1.00 (its minimum) for the card check; whether Genie keeps or reverses it is not yet confirmed. |
| `DELETE /saved-cards/{cardId}` | 204; the card is removed at Genie |
| `POST /booking-requests/{id}/confirm` with `"saveCard": true` | Normal Genie page; the card is saved after a successful payment |
| `POST /booking-requests/{id}/confirm-saved-card` `{"cardId":"6b17..."}` | Pays with a saved card (see below) |

`confirm-saved-card` returns a Checkout:

- `launchMode` **NONE**: Genie charged the card directly. `status` is already `CONFIRMED` when it succeeded. Otherwise
  call `payment/refresh` (step 5 above) to read the outcome.
- `launchMode` **REDIRECT**: the bank wants the customer on the Genie page (for example an OTP). Open `actionUrl`
  exactly as for a normal Genie payment, then call `payment/refresh`.

A card that is not the customer's own returns 404. Calling it again while the payment is pending returns the same
Checkout and never charges twice. If the charge call itself fails, the order stays PAYMENT_PENDING and the real
outcome arrives through the webhook, a refresh, or the normal 15-minute reconciliation.

## How the server decides a booking is paid

- Genie calls `POST /api/v1/payments/genie/webhook` (public) whenever a transaction changes.
- The server ignores the webhook body except `transactionId`. It reads the transaction from Genie with its own
  API key and checks the order (`localId`), amount (in cents) and currency against the booking. The
  `X-Signature` header is checked when present and logged when it does not match.
- Genie states map to the existing notice codes: CONFIRMED → paid; INITIATED, QR_CODE_GENERATED → pending;
  CANCELLED and FAILED → failed; VOIDED → reversed (payment review, same as a chargeback). REFUND_REQUESTED and
  REFUNDED are ignored: a Genie refund is a separate transaction and the original stays CONFIRMED.
- Replayed webhooks do nothing. A Genie event can never settle a PayHere order, and the reverse.
- Money is recorded with funding mode `GENIE` (live) or `GENIE_SANDBOX` (test) and posts to the
  `GENIE_CLEARING` or `GENIE_SANDBOX_CLEARING` ledger account. Live Genie and live PayHere money may share a
  wallet; sandbox money never mixes with live money.
- Customer refunds follow the existing policy: they are credited to the customer's wallet, not sent back to the
  card through Genie.

## Server configuration

```text
BOOKING_GENIE_ENABLED=true
BOOKING_GENIE_SANDBOX=true          # false = live api.geniebiz.lk, needs the live key
BOOKING_GENIE_API_KEY=<App key from Genie dashboard: Developers > Connect>
BOOKING_GENIE_WEBHOOK_URL=https://<backend>/api/v1/payments/genie/webhook
BOOKING_GENIE_REDIRECT_URL=https://<backend>/api/v1/payments/genie/return
```

Then a SUPER_ADMIN sets `PUT /api/v1/admin/settings/payments` to `{"provider":"GENIE"}`. The GET response
shows `configured` (settings complete) and `testMode` (sandbox).

- Dev: add the GitHub secret `GENIE_API_KEY`. The deploy workflow adds the other values, always in sandbox mode.
- Staging: add `BOOKING_GENIE_API_KEY` to the `bthere/staging/application` secret, then run Terraform with
  `enable_genie_payments=true` (and `genie_sandbox=false` only with a live key).
- Never put the API key in the app, in git or in chat.

Saved cards need the `genie_customer` table (Flyway `V007__genie_customer.sql`): one row per user and mode linking
them to their Genie customer. Dev and staging share the Genie sandbox, so their customers are tagged with the server
name in Genie's dashboard (externalId `<host>-U<userId>`).

Not covered yet: wallet top-ups by card and refunds back to the card.
