# Wallet top-ups (Genie)

Customers and providers can add money to their LKR wallet by card through Genie Business, on Genie's payment page or
with a saved card. Card numbers are typed only on Genie's page; the app and this server never see them. The wallet
is credited only after this server reads the payment back from Genie (webhook, refresh, or the expiry sweep).

Top-ups work while an admin has selected `GENIE` in payment settings and Genie is configured on the server. On the
mock gateway the same endpoint still takes a mock `methodId` (dev only).

## 1. Show or hide the button

`GET /api/v1/me/payment-settings` with Genie:

```json
{
  "capabilities": {"walletLedger": true, "bookingReservations": true, "cardCheckout": true, "topups": true,
                   "withdrawals": true, "cardLinking": true, "bankLinking": false},
  "provider": "GENIE",
  "testMode": false
}
```

- `topups` true: show **Top up**.
- `cardLinking` true: show saved cards (add / remove / pay with).
- `withdrawals` true: show **Withdraw** (see [WITHDRAWALS_API.md](WITHDRAWALS_API.md)).
- `bankLinking` is about gateway bank linking, not payout bank accounts; do not use it to hide the bank account screen.

## 2. Start a top-up

```http
POST /api/v1/me/wallets/LKR/topups
Idempotency-Key: 3b1f...        (new UUID per tap on "Top up"; reuse it only to retry the same request)

{"amount": 2500.00}                                  new card on Genie's page
{"amount": 2500.00, "saveCard": true}                new card, kept after a successful payment
{"amount": 2500.00, "cardId": "6b17..."}             saved card from GET /me/saved-cards
```

Amount: LKR 100 to LKR 100,000 (settings `wallet.topups.minimum` / `maximum`), up to 2 decimals.

Response:

```json
{
  "intentId": 81, "purpose": "TOPUP", "currencyCode": "LKR", "amount": 2500.0000,
  "jobId": null, "methodId": null, "status": "PENDING", "provider": "GENIE",
  "checkout": {
    "actionUrl": "https://transaction.geniebiz.lk/6b17...?t=...",
    "fields": {"transactionId": "6b17..."},
    "status": "PENDING", "provider": "GENIE",
    "launchMode": "REDIRECT",
    "returnUrl": "https://<backend>/api/v1/payments/genie/return"
  }
}
```

`checkout.launchMode`:

- `REDIRECT`: open `actionUrl` (plain GET) in a web view or in-app browser. When the web view navigates to a URL that
  starts with `returnUrl`, close it, then refresh (step 3). Reaching `returnUrl` does not mean the payment succeeded.
- `NONE` (saved card): Genie charged the card directly; nothing to open. `status` is usually already `SUCCEEDED`
  or `FAILED`; if it is still `PENDING`, refresh (step 3).
- A saved card can also return `REDIRECT` when the bank wants an OTP: open it as above.

The Genie page is valid for 15 minutes.

## 3. Read the outcome

```http
POST /api/v1/me/payment-intents/{intentId}/refresh      reads Genie now; use after the page closes
GET  /api/v1/me/payment-intents/{intentId}              current state (no call to Genie)
```

Both return the same shape as step 2. `checkout` is present only while the page can still be paid.

| status | Show |
| --- | --- |
| `PENDING` | "Waiting for payment". Refresh again in a few seconds; the webhook usually arrives quickly |
| `SUCCEEDED` | "LKR 2,500.00 added". Reload `GET /me/wallets/LKR` |
| `FAILED` | "Payment not completed". Nothing was charged; start a new top-up with a new Idempotency-Key |
| `REFUNDED` | The payment was reversed at Genie and the amount was taken back from the wallet |

An unpaid page becomes `FAILED` about 5 minutes after it expires (a background job checks Genie every 5 minutes).
If Genie still confirms a payment after that, the wallet is credited and the status becomes `SUCCEEDED`.

Top-ups also appear in wallet activity (`GET /me/wallets/LKR/activity`, type `TOPUP`) with the `CHECK_STATUS`
action while pending.

## 4. Retries and recovery

- Network error on step 2: send the **same Idempotency-Key and the same body** again. You get the same intent and the
  same page; Genie is not called twice. The same key with a different amount, card or `saveCard` returns 409.
- App killed while the page was open: on the next launch, list wallet activity, and for any `TOPUP` still `PENDING`
  call refresh.
- Never credit the wallet in the app from the web view result; always use the server's status.

## 5. Saved cards (customers and providers)

Paths begin `/api/v1/me/saved-cards` (CUSTOMER or SERVICE_PROVIDER). The old customer path
`/api/v1/customers/me/saved-cards` still works.

| Call | Result |
| --- | --- |
| `GET /api/v1/me/saved-cards` | `[{"cardId":"6b17...","brand":"VISA","last4":"1019","expiryMonth":"01","expiryYear":"2039"}]`; empty while Genie is not selected |
| `POST /api/v1/me/saved-cards` (no body) | Checkout with `launchMode` REDIRECT to enter a card. Close at `returnUrl`, then reload the list. Genie shows LKR 1.00 for the card check |
| `DELETE /api/v1/me/saved-cards/{cardId}` | 204; removed at Genie |

## Errors

| Error | When |
| --- | --- |
| 400 `TOPUP_AMOUNT_OUT_OF_RANGE` | Below LKR 100 or above LKR 100,000 (`errors.amount` has the text) |
| 400 | Missing `Idempotency-Key`, bad amount, `cardId` together with `saveCard`, or `methodId` sent with Genie |
| 404 | `cardId` is not one of the user's saved cards; intent not found or not the user's |
| 409 `WALLET_NOT_ACTIVE` | Wallet frozen for a payment review |
| 409 `WALLET_FUNDING_MISMATCH` | The wallet holds test (sandbox) money and the server takes real cards |
| 409 | Same `Idempotency-Key` used for a different request; inactive account |
| 503 | Genie not selected or not configured, or Genie could not be reached; nothing was charged |

## Ledger and finance

- A successful top-up posts `GATEWAY:{intentId}:TOPUP`: `GENIE_CLEARING` (or `GENIE_SANDBOX_CLEARING`) pays the wallet's
  AVAILABLE bucket. Topped-up money is spendable on WALLET bookings and can be withdrawn like other wallet money.
- A top-up voided at Genie after it was credited posts `TOPUP_REFUND` when the money is still available; otherwise the
  wallet is frozen for finance review (audit `CARD_TOPUP_REVERSAL_REVIEW`).
- A payment confirmed at Genie that the wallet cannot take (frozen wallet) stays PENDING with audit
  `WALLET_TOPUP_CREDIT_BLOCKED`; it is retried every 5 minutes and credited once the wallet is active again.
- Intent columns `external_id` (Genie transaction), `checkout_url`, `funding_mode`, `expires_at`: Flyway `V010`.
