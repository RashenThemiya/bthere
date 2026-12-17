# Customer Wallet: integration guide

Single entry point for the Customer App wallet module. It states what exists, how it behaves, and what is still
missing. Full request/response schemas live in the linked documents; this guide does not repeat them.

Checked 2026-12-17 against the code on `master` and the staging server `https://jobhub.pentarixlabs.com`.

| Topic | Detailed contract |
|---|---|
| Wallet, balances, ledger, capabilities | [WALLET_API.md](WALLET_API.md) |
| Top-ups, saved cards | [WALLET_TOPUPS_API.md](WALLET_TOPUPS_API.md) |
| Genie gateway (booking card payments) | [GENIE_PAYMENTS_API.md](GENIE_PAYMENTS_API.md) |
| Transaction list | [WALLET_ACTIVITY_API.md](WALLET_ACTIVITY_API.md) |
| Bank accounts | [BANK_ACCOUNTS_API.md](BANK_ACCOUNTS_API.md) |
| Withdrawals | [WITHDRAWALS_API.md](WITHDRAWALS_API.md) |
| Wallet-paid bookings | [WALLET_BOOKING_REQUESTS_API.md](WALLET_BOOKING_REQUESTS_API.md) |
| Cancellation refunds | [CANCELLATION_REFUND_API.md](CANCELLATION_REFUND_API.md), [REFUND_POLICY_API.md](REFUND_POLICY_API.md) |
| Inbox, WebSocket, push | [NOTIFICATIONS_API.md](NOTIFICATIONS_API.md) |

There is no OpenAPI/Swagger spec or Postman collection (`/v3/api-docs` returns 404). The Markdown files are the
contract.

## 0. Status at a glance

| Feature | Status |
|---|---|
| Wallet, balances, activity list, ledger reconciliation | Implemented; routes present on staging |
| Bank accounts (add, view, delete, admin verification) | Implemented; routes present on staging |
| Withdrawals (request, history, admin pays by bank transfer) | Implemented; routes present on staging. Gateway-independent |
| Top-ups by card | Implemented for **Genie**. **Staging currently runs the `MOCK` gateway**, so real cards are not live there |
| Saved cards (add, list, delete, pay with) | Implemented for Genie only. Empty list on `MOCK` |
| Wallet-paid bookings, holds, settlement | Implemented |
| Cancellation refunds to wallet | Implemented. Refunds never go back to the card or to a bank account directly |
| In-app inbox + WebSocket notifications | Deployed and live-tested 2026-12-16 |
| FCM push | **Disabled** on staging (`BOOKING_PUSH_ENABLED=false`, no Firebase credential). Device registration works |
| Genie live mode in production | **Depends on third party**: needs the live Genie key and an admin switching payment settings to `GENIE` |

"Routes present" means the endpoint answered on staging with an auth/role check, not that a customer flow was
run end to end there today. Run the safe test scenarios in §12 with a customer test account before relying on it.

## 1. Wallet management

All paths start `/api/v1/me`, `Authorization: Bearer <token>`, roles `CUSTOMER` or `SERVICE_PROVIDER`. The owner
is always the token's user; no endpoint accepts a userId or walletId of someone else.

| Call | Purpose |
|---|---|
| `GET /payment-settings` | `capabilities` (which buttons to show), `provider` (`GENIE`, `MOCK`, `DISABLED`…), `testMode` |
| `GET /wallet-capabilities` | Capabilities only |
| `PUT /wallets/LKR` | Opens the wallet (idempotent, no body). Call once before first use |
| `GET /wallets`, `GET /wallets/LKR` | Balance: `available`, `reserved`, `pending`, `status` |
| `GET /wallets/LKR/activity` | Transaction list for the UI (§5); also returns the current `wallet` |
| `GET /wallets/LKR/reconciliation` | Ledger check: `balanced` true/false |

Balances:

- `available`: spendable on bookings and withdrawable (subject to §7).
- `reserved`: held for a wallet booking or a withdrawal in progress.
- `pending`: legacy provider earnings bucket. A customer normally sees 0.
- There is no separate "withdrawable" field. Withdrawable = `available`, unless the wallet is frozen or holds
  money whose funding mode cannot be withdrawn (§7).

Currency and markets: **LKR only** in this release, 2 decimals. Other currencies return 400.

Wallet status: `ACTIVE`; anything else (e.g. `FROZEN` during a payment review) blocks all money movement with 409.
An inactive user account cannot move money. There is no KYC step beyond account registration and bank-account
verification.

## 2. Payment gateway

- **Chosen gateway: Genie Business (Dialog).** Hosted payment page: card numbers are typed only on Genie's page.
  PayHere code exists but is switched off.
- The admin selects the gateway at runtime (`PUT /api/v1/admin/settings/payments`). The app must read
  `GET /me/payment-settings` and never hard-code the gateway.
- **Staging today: `{"provider":"MOCK","testMode":true}`.** Mock is a development gateway ([MOCK_PAYMENTS_API.md](MOCK_PAYMENTS_API.md));
  do not build production UI around mock-only endpoints (`/me/mock-payments/...`, `POST /payment-methods/setup`).

Checkout contract (top-ups, saved cards, booking card payments): the response carries `checkout`:

```json
{"actionUrl": "https://transaction.geniebiz.lk/...", "fields": {"transactionId": "..."},
 "status": "PENDING", "provider": "GENIE", "launchMode": "REDIRECT",
 "returnUrl": "https://<backend>/api/v1/payments/genie/return"}
```

- `REDIRECT`: open `actionUrl` (GET) in a web view / in-app browser. 3-D Secure / OTP happens on Genie's page.
  When navigation reaches a URL starting with `returnUrl`, close it and call the refresh endpoint. Reaching
  `returnUrl` does **not** mean success.
- `NONE`: saved-card charge done server-side; read `status`, refresh if still `PENDING`.
- The Genie page is valid for 15 minutes.
- The server decides the outcome only by reading the transaction back from Genie (webhook, refresh, or a
  5-minute background sweep). The app never marks anything paid.
- Statuses: `PENDING`, `SUCCEEDED`, `FAILED` (failed, cancelled or expired; nothing charged), `REFUNDED`
  (voided at Genie and taken back from the wallet). An "uncertain" outcome stays `PENDING` until Genie answers.
- Payment methods on Genie's page: card, and whatever Genie offers (QR, wallets). Market: Sri Lanka only.

Sandbox vs live: the server's `BOOKING_GENIE_SANDBOX` flag; `testMode` in payment settings tells the app. Sandbox
money and live money are never mixed in one wallet (409 `WALLET_FUNDING_MISMATCH`).

## 3. Card management (Genie only)

| Call | Result |
|---|---|
| `GET /api/v1/me/saved-cards` | `[{"cardId","brand","last4","expiryMonth","expiryYear"}]` |
| `POST /api/v1/me/saved-cards` | Checkout (`REDIRECT`) to add a card on Genie's page. Genie shows LKR 1.00 for the card check |
| `DELETE /api/v1/me/saved-cards/{cardId}` | 204; removed at Genie |
| Top-up with `"saveCard": true` | Card saved after a successful payment |
| Top-up with `"cardId": "..."` | Pay with a saved card |

- Tokenization is Genie's. The server stores only brand, last 4 and expiry. The app must not store PAN, CVV or keys.
- **Not supported:** default card, card nickname, recurring/automatic charges, server-side expiry warnings. An
  expired or declined saved card simply returns `FAILED`; the user removes it and adds another.
- Whether Genie keeps or reverses the LKR 1.00 card check is not yet confirmed.
- `POST /api/v1/me/payment-methods/setup?type=CARD|BANK_ACCOUNT` is a **mock/development** endpoint. Do not use
  it in production UI. Production card management is the saved-cards API above.

## 4. Top-ups

`POST /api/v1/me/wallets/LKR/topups`, header `Idempotency-Key` (new UUID per tap, max 100 chars).

- Body: `{"amount": 2500.00}`, optionally `"saveCard": true` or `"cardId": "..."` (not both).
- Limits: LKR 100 to LKR 100,000 per top-up (settings `wallet.topups.minimum` / `maximum`).
- **No daily/monthly limits and no top-up fee** are implemented.
- Outcome: `POST /me/payment-intents/{intentId}/refresh` after the page closes; `GET /me/payment-intents/{intentId}`
  to read without calling Genie.
- Retry after a network error: same key + same body returns the same intent and page; Genie is not called twice.
  Same key with a different body: 409.
- Recovery after the app was killed: on launch, load activity with `status=PENDING&type=TOPUP` and refresh each.
- Reversal: a top-up voided at Genie after being credited is taken back (`REFUNDED`); if the money was already
  spent, the wallet is frozen for finance review.

## 5. Transactions

Use `GET /api/v1/me/wallets/LKR/activity` for every list screen ([WALLET_ACTIVITY_API.md](WALLET_ACTIVITY_API.md)).

- Filters: `status` (`PENDING`, `COMPLETED`, `FAILED`, `REFUNDED`), `type` (`TOPUP`, `WITHDRAWAL`,
  `BOOKING_PAYMENT`, `BOOKING_REFUND`, `BOOKING_HOLD`, `BOOKING_HOLD_RELEASE`, `COMPENSATION`, …).
- Paging: cursor (`limit` 1–100, `nextCursor`), newest first. Sorting is fixed.
- **Not supported:** free-text search, date-range filter, other sort orders, a per-transaction detail endpoint
  (each row is complete; payment rows also have `GET /me/payment-intents/{id}`), receipts or statements.
- Each row: `direction` (`CREDIT`/`DEBIT`/`NONE`), `amount`, `walletChanges`, `paymentMethod` (masked), `booking`
  (`jobId`, `serviceName`, `optionName`), `intentId`/`operationId` references.
- Fees: customer rows have no separate fee field. Cancellation fees are already netted into `BOOKING_REFUND`;
  see the cancellation response for the breakdown.
- `GET /wallets/LKR/transactions` is the raw ledger (support/audit only; one payment = several entries).

## 6. Bank accounts

Customers and providers use the **same** endpoints ([BANK_ACCOUNTS_API.md](BANK_ACCOUNTS_API.md)); there is no
separate customer API.

1. `GET /api/v1/me/bank-account-form?marketId=1`: fields, validation rules, banks.
2. `GET /api/v1/me/banks/{bankId}/branches?q=`: branches.
3. Upload proof (passbook first page or bank statement): `POST /api/v1/uploads/documents`, keep `key`.
4. `POST /api/v1/me/payment-methods/bank-accounts` with details + `proofDocumentKey` → `PENDING_VERIFICATION`.
5. Finance admin verifies or rejects manually. Status via `GET /api/v1/me/payment-methods`:
   `PENDING_VERIFICATION`, `VERIFIED` (`usableForWithdrawals: true`), `REJECTED` (`bankAccount.rejectionReason`;
   resubmitting reuses the same `methodId`).
6. Remove: `DELETE /api/v1/me/payment-methods/{methodId}` (refused while a withdrawal to it is processing).

- One bank account per user, so it is always the withdrawal account; there is no "set default" and no edit
  (delete and add again).
- Ownership is checked by a human against the proof and the account name. No automatic bank verification.
- The full account number is stored encrypted and never returned; the app gets `•••• 4567`.
- Sri Lanka (LKR) is the only market with a bank form.

## 7. Withdrawals

`POST /api/v1/me/wallets/LKR/withdrawals`, header `Idempotency-Key`, body `{"amount": 2000.00, "methodId": 12}`.

- Eligibility: a `VERIFIED` LKR bank account, wallet `ACTIVE`, amount ≤ `available`.
- Minimum LKR 1,000 (`wallet.withdrawals.minimum`). **No maximum other than the balance, no daily/monthly limit,
  no fee** (net payout = amount). There is no preview/quote endpoint; the app can show the amount as the payout.
- Eligible money: all `available` balance from card top-ups, booking refunds and compensation. There are no
  promotional credits in the system. Money with a non-withdrawable funding mode (legacy or unknown origin) returns
  409 `WALLET_NOT_WITHDRAWABLE`.
- Flow: request → `PROCESSING` (amount moves `available` → `reserved`) → finance pays by bank transfer → `PAID`
  with `bankReference`, or `REJECTED` with `rejectionReason` and the money back in `available`. Bank-file states
  `PAYMASTER_GENERATED` / `PAYMENT_PROCESSING` may appear while finance batches payouts.
- Expected time: 1–2 working days (manual process; not an SLA enforced by the server).
- **No user cancellation** of a withdrawal.
- History: `GET /api/v1/me/withdrawals?page=0&size=20`, `GET /api/v1/me/withdrawals/{withdrawalId}`.
- Duplicate protection: the amount is reserved at request time; same key + same body returns the same
  withdrawal; same key + different body is 409.
- **No OTP, PIN or step-up authentication** is implemented for withdrawals.

## 8. Bookings, refunds and money flow

- Payment choice per booking: `CARD` (Genie, does not touch the wallet) or `WALLET`.
- Wallet booking: on confirmation the price is reserved (`BOOKING_HOLD`, `available` → `reserved`). On completion
  it is settled (`BOOKING_PAYMENT`). If the booking is cancelled, rejected or expired, the hold is released
  (`BOOKING_HOLD_RELEASE`).
- Cancellation refunds: preview with the cancellation preview endpoint, then cancel with
  `expectedRefundAmount` ([CANCELLATION_REFUND_API.md](CANCELLATION_REFUND_API.md)). Full or partial according
  to the refund policy saved at confirmation. **Refunds always go to the wallet, immediately**, for card and
  wallet bookings alike (`refundDestination: "WALLET"`). No refund to the card or bank directly; the customer
  can withdraw it.
- Provider cancels: 100% refund plus any `COMPENSATION` credit.
- Records: booking (`jobId`) ↔ payment intent (`intentId`, card or top-up) ↔ ledger operation (`operationId`) ↔
  activity row (`activityId`). Withdrawals share their id with their intent.

## 9. Security and integrity

- Bearer JWT; role `CUSTOMER`. Every resource is scoped to the token's user (other users' ids return 404).
- `Idempotency-Key` is required on top-ups and withdrawals. Booking creation POST is not idempotent: never
  retry it blindly after a timeout; reload bookings instead.
- Concurrency: row locks, unique operation keys and optimistic versions; a double tap cannot double-charge or
  double-withdraw.
- Balances are server-authoritative. Never compute a balance from the list.
- Recovery: all pending state lives on the server; after reinstall or app kill, load activity and refresh pending
  intents.
- Sensitive data: no PAN, CVV, gateway keys or full account numbers in the app, logs or analytics.
- **Not implemented:** KYC/AML checks, transaction monitoring, per-user rate limits on money endpoints.

## 10. Notifications

In-app inbox + WebSocket (deployed). FCM push uses the same types once enabled ([NOTIFICATIONS_API.md](NOTIFICATIONS_API.md)).

| Type | When | Context |
|---|---|---|
| `WALLET_UPDATED` | Any ledger posting on the wallet (top-up credited, refund, hold, settlement, compensation) | `transactionId` (ledger operation id) |
| `WITHDRAWAL_REQUESTED` | Withdrawal created | `withdrawalId` |
| `WITHDRAWAL_PAID` / `WITHDRAWAL_REJECTED` | Finance decision | withdrawal reference |
| `BANK_ACCOUNT_REVIEW_UPDATED` | Bank account verified or rejected | `status` |
| `BOOKING_CANCELLED` | Booking cancelled (refund is in the wallet) | booking reference |

Category for all wallet notices: `FINANCE`. There is no separate "top-up failed" notice: a failed top-up is shown
from the payment status. Deep link: open the wallet, or the withdrawal / booking named in the context.

## 11. Remaining backend work before release

Required:

1. **Genie live**: live key in the production secret, payment settings switched to `GENIE`, one real low-value
   top-up, saved-card add/remove and refund-to-wallet test.
2. **FCM push**: Firebase credential and `BOOKING_PUSH_ENABLED=true`, then real-device delivery test.
3. Confirm whether Genie keeps or reverses the LKR 1.00 card check.

Product decisions (not implemented; say if the app needs them):

- Withdrawal OTP/PIN, daily/monthly limits, fees, user cancellation.
- Default card, transaction search/date filter, receipts/statements, a single-transaction detail endpoint.
- OpenAPI spec or Postman collection.

## 12. Safe test scenarios (staging, `MOCK`)

- Open wallet (`PUT /wallets/LKR`), read activity: empty list.
- Top-up on mock: see [MOCK_PAYMENTS_API.md](MOCK_PAYMENTS_API.md) for the mock `methodId` flow.
- Add a bank account with a test proof; ask finance/admin to verify it; request a LKR 1,000 withdrawal; admin
  marks it paid with reference `TEST` (staging rows show `testMoney: true`; never send a real transfer).
- Cancel a wallet-paid test booking and check `BOOKING_REFUND` in activity.

Never insert balances directly into a database, and never use real cards on a server where `testMode` is true.
