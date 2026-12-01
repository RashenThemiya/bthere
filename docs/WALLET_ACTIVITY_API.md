# Wallet activity API

One server-authoritative list for the wallet's Recent Transactions and View All screens. It covers pending,
completed, failed and refunded top-ups and withdrawals, posted booking earnings, penalties and booking holds. Each
row carries everything a card needs, so the app never makes a detail call per row.

**Status:** implemented and tested locally. **Not deployed.** It is read-only: no balances or payments change.

## 1. Request

```http
GET /api/v1/me/wallets/LKR/activity?status=PENDING&type=WITHDRAWAL&limit=20&cursor=<nextCursor>
Authorization: Bearer <token>
```

Roles: `CUSTOMER`, `SERVICE_PROVIDER`. The owner always comes from the token.

| Query | Default | Values |
|---|---|---|
| `currency` (path) | — | `LKR` only (upper case), like the other wallet endpoints |
| `status` | all | `ALL`, `PENDING`, `COMPLETED`, `FAILED`, `REFUNDED`. Repeat it or comma-separate it. Case-insensitive |
| `type` | all | `ALL`, `EARNING`, `TOPUP`, `WITHDRAWAL`, plus `PENALTY`, `PENALTY_REVERSAL`, `COMPENSATION`, `BOOKING_PAYMENT`, `BOOKING_REFUND`, `BOOKING_HOLD`, `BOOKING_HOLD_RELEASE`, `OTHER`. Repeat it or comma-separate it |
| `limit` | `20` | 1–100 |
| `cursor` | none | `nextCursor` from the previous page; opaque |

App filter mapping: All = no `status`. Pending = `status=PENDING`. Completed = `status=COMPLETED`. Failed =
`status=FAILED`. Refunded = `status=REFUNDED`. Earnings = `type=EARNING`. Top-ups = `type=TOPUP`. Withdrawals =
`type=WITHDRAWAL`.

## 2. Response

```json
{
  "items": [
    {
      "activityId": "intent:74",
      "type": "WITHDRAWAL",
      "status": "PENDING",
      "sourceStatus": "PENDING",
      "direction": "DEBIT",
      "amount": 2500.00,
      "currencyCode": "LKR",
      "createdAt": "2026-12-02T05:10:03Z",
      "updatedAt": "2026-12-02T05:10:03Z",
      "intentId": 74,
      "operationId": null,
      "ledgerOperationIds": [918],
      "jobId": null,
      "walletChanges": [
        { "bucket": "AVAILABLE", "delta": -2500.00 },
        { "bucket": "RESERVED", "delta": 2500.00 }
      ],
      "paymentMethod": {
        "methodId": 90, "type": "BANK_ACCOUNT", "displayLabel": "Commercial Bank of Ceylon •••• 4567",
        "brand": null, "bankName": "Commercial Bank of Ceylon", "maskedAccountNumber": "•••• 4567"
      },
      "booking": null,
      "earnings": null,
      "actions": ["CHECK_STATUS"],
      "statusPath": "/api/v1/me/payment-intents/74"
    },
    {
      "activityId": "operation:902",
      "type": "EARNING",
      "status": "COMPLETED",
      "sourceStatus": "POSTED",
      "direction": "CREDIT",
      "amount": 4500.00,
      "currencyCode": "LKR",
      "createdAt": "2026-12-01T13:42:19Z",
      "updatedAt": "2026-12-01T13:42:19Z",
      "intentId": null,
      "operationId": 902,
      "ledgerOperationIds": [902],
      "jobId": 70,
      "walletChanges": [ { "bucket": "AVAILABLE", "delta": 4500.00 } ],
      "paymentMethod": null,
      "booking": { "jobId": 70, "serviceName": "Caregiver", "optionName": "Hospital Care" },
      "earnings": { "grossAmount": 5000.00, "platformFee": 500.00, "bookingNetEarnings": 4500.00, "netEarnings": 4500.00 },
      "actions": ["VIEW_BOOKING"],
      "statusPath": null
    },
    {
      "activityId": "intent:73",
      "type": "WITHDRAWAL",
      "status": "FAILED",
      "sourceStatus": "FAILED",
      "direction": "DEBIT",
      "amount": 1000.00,
      "currencyCode": "LKR",
      "createdAt": "2026-12-01T06:00:00Z",
      "updatedAt": "2026-12-01T06:04:51Z",
      "intentId": 73,
      "operationId": null,
      "ledgerOperationIds": [880, 884],
      "jobId": null,
      "walletChanges": [],
      "paymentMethod": { "methodId": 90, "type": "BANK_ACCOUNT", "displayLabel": "Commercial Bank of Ceylon •••• 4567",
                         "brand": null, "bankName": "Commercial Bank of Ceylon", "maskedAccountNumber": "•••• 4567" },
      "booking": null,
      "earnings": null,
      "actions": [],
      "statusPath": "/api/v1/me/payment-intents/73"
    }
  ],
  "nextCursor": "w1.MjAyNi0xMi0wMVQxMTozMHwyfDczfExLUnxDT01QTEVURUQsRkFJTEVELFBFTkRJTkcsUkVGVU5ERUR8Qk9PS0lOR19IT0xELEJPT0tJTkdfSE9MRF9SRUxFQVNFLEJPT0tJTkdfUEFZTUVOVCxCT09LSU5HX1JFRlVORCxDT01QRU5TQVRJT04sRUFSTklORyxPVEhFUixQRU5BTFRZLFBFTkFMVFlfUkVWRVJTQUwsVE9QVVAsV0lUSERSQVdBTA",
  "wallet": { "walletId": 12, "currencyCode": "LKR", "available": 1735.00, "reserved": 2500.00, "pending": 0.00,
              "status": "ACTIVE", "fundingMode": "MOCK" },
  "pendingCount": 1,
  "serverTime": "2026-12-02T05:11:00.214Z"
}
```

A user who has no wallet in this currency yet gets:

```json
{ "items": [], "nextCursor": null, "wallet": null, "pendingCount": 0, "serverTime": "..." }
```

### Item fields

| Field | Meaning |
|---|---|
| `activityId` | Stable key for de-duplicating and diffing: `intent:{intentId}` or `operation:{operationId}`. It never changes for the same event |
| `type` | See §3 |
| `status` | Authoritative: `PENDING`, `COMPLETED`, `FAILED` or `REFUNDED` |
| `sourceStatus` | Raw backend status (intent `PENDING`/`SUCCEEDED`/`FAILED`/`REFUNDED`, or operation `POSTED`), for support and debugging only |
| `direction` | How the money moved for **this** wallet: `CREDIT`, `DEBIT` or `NONE` (a move between your own buckets) |
| `amount` | Exact decimal, always positive, 2 decimals for LKR. For a payment, it is the requested amount; for a ledger item, it is the net amount on this wallet |
| `createdAt` / `updatedAt` | UTC instants. `updatedAt` changes when a payment's status changes. Ledger items never change |
| `intentId` | Set for top-ups and withdrawals; use it with `GET /api/v1/me/payment-intents/{intentId}` |
| `operationId` | Set for ledger items (earnings, penalties, holds) |
| `ledgerOperationIds` | Every ledger operation behind this row. For a payment, these are its reserve/success/release/refund postings |
| `jobId` | Related booking, if any |
| `walletChanges` | Net change per bucket (`AVAILABLE`, `RESERVED`, `PENDING`) on this wallet; zero changes are left out |
| `paymentMethod` | Masked method of a top-up or withdrawal. Never contains a full account number. If the method was later deleted, only `methodId` is set |
| `booking` | `serviceName` and `optionName` for items with a `jobId` |
| `earnings` | `EARNING` only. `netEarnings` is what this wallet received. `grossAmount`, `platformFee` and `bookingNetEarnings` are the whole booking's figures (for team bookings and cancellation shares they differ from `netEarnings`) |
| `actions` | `CHECK_STATUS` (pending payment: poll `statusPath`) and `VIEW_BOOKING` (has `jobId`) |
| `statusPath` | Status endpoint for payment rows |

## 3. Types and status rules

| `type` | Source | Possible `status` | Direction |
|---|---|---|---|
| `TOPUP` | Payment intent | `PENDING`, `COMPLETED`, `FAILED`, `REFUNDED` | `CREDIT` |
| `WITHDRAWAL` | Payment intent | `PENDING`, `COMPLETED`, `FAILED` | `DEBIT` |
| `EARNING` | Booking settlement (card or wallet), or your share of a cancellation charge | `COMPLETED` | `CREDIT` |
| `PENALTY` | Cancellation penalty taken from your wallet | `COMPLETED` | `DEBIT` |
| `PENALTY_REVERSAL` | Waived penalty returned to you | `COMPLETED` | `CREDIT` |
| `COMPENSATION` | Customer side of a provider penalty | `COMPLETED` | `CREDIT` |
| `BOOKING_PAYMENT` | Customer: wallet booking settled from reserved funds | `COMPLETED` | `DEBIT` |
| `BOOKING_REFUND` | Customer: cancellation refund | `COMPLETED` | Card booking: `CREDIT`. Wallet booking: `NONE` for a full refund, `DEBIT` (the cancellation fee) for a partial one |
| `BOOKING_HOLD` / `BOOKING_HOLD_RELEASE` | Customer: funds held for or released from a wallet booking | `COMPLETED` | `NONE` |
| `OTHER` | Any future ledger type not listed above | `COMPLETED` | any |

A provider's wallet normally shows `EARNING`, `TOPUP`, `WITHDRAWAL`, `PENALTY` and `PENALTY_REVERSAL`. Card booking
payments that never touch a wallet are not listed.

## 4. One row per payment (no duplicates)

- **A top-up or withdrawal is exactly one row** (`intent:{id}`), whatever happens to it. Its ledger postings (keys
  `GATEWAY:{intentId}:…`) are attached in `ledgerOperationIds` and `walletChanges`, never listed as separate rows.
  - Pending withdrawal: `AVAILABLE −X, RESERVED +X` (status `PENDING`).
  - Successful withdrawal: `AVAILABLE −X` (`COMPLETED`).
  - Failed withdrawal: the reserve and release cancel out, so `walletChanges` is `[]` and status is `FAILED`.
  - Refunded top-up: `AVAILABLE +X` then `−X`, so `walletChanges` is `[]` and status is `REFUNDED`. It stays the
    same row.
- **Every other ledger operation that touched this wallet is one row** (`operation:{id}`). Its amount is the net of
  its entries on this wallet. A bucket transfer inside your own wallet (e.g. a booking hold) shows `direction: NONE`
  with the moved buckets in `walletChanges`.
- **Reversals are separate rows with their own type**, such as `PENALTY_REVERSAL` for a waived penalty. They never
  edit the original row.
- Settlements still waiting for finance approval have no ledger postings and are not listed until they post.

### Wallet `pending` balance and `PENDING` status are different things

- `wallet.pending` is a **balance bucket**: earnings from legacy wallet-paid bookings, held until a release policy
  makes them available. Money there is already yours. It is unrelated to payment status.
- `status: PENDING` is a **payment** (top-up or withdrawal) that the payment provider has not finished. A pending
  withdrawal shows its money in `wallet.reserved`, not `wallet.pending`.
- `pendingCount` is the number of `PENDING` top-ups and withdrawals, whatever filter you sent.

## 5. Pagination

- Order: `createdAt` descending, newest first. When two rows share the same `createdAt`, payment rows come before
  ledger rows, then higher ids come first. The order is total and stable.
- A row's position never changes: status changes update `updatedAt`, not `createdAt`. New activity only appears
  at the top, so following `nextCursor` never repeats or skips a row.
- Filters are applied in the database before the limit and the cursor, so every page is full until the last one.
- `nextCursor` is `null` on the last page.
- A cursor is bound to its currency, `status` set and `type` set. Send the same filters with it, or start again
  without it. Filter order and letter case don't matter.

## 6. Refresh and reconciliation flow

1. **Open the wallet or pull to refresh:** call the first page without a cursor. Replace the visible rows, merging
   by `activityId`. Use `wallet` for the balance header and `pendingCount` for a badge.
2. **New device:** the same call is enough. All pending and failed payments come from the server; nothing local is
   needed. For the Pending tab, use `status=PENDING`.
3. **While a payment is pending:** poll `statusPath` (`GET /api/v1/me/payment-intents/{intentId}`) every few
   seconds while that screen is open, or refetch the first page. When it reaches a final status, refetch the first
   page so `walletChanges` and `wallet` are current.
4. **View All:** follow `nextCursor` with the same filters. When the user changes a filter, drop the cursor.
5. **Sanity check (optional):** `GET /api/v1/me/wallets/LKR/reconciliation` confirms that the balance matches the
   ledger. If it reports `balanced: false`, show balances from `wallet` and contact support; don't compute balances
   from the list.

Don't sum `amount` values to build a balance: the list is filtered and paged. `wallet` is the authoritative
balance.

## 7. Errors (ProblemDetail JSON)

| Status | `code` | `detail` | When |
|---|---|---|---|
| 400 | `INVALID_ACTIVITY_FILTER` | `status must be ALL or one of PENDING, COMPLETED, FAILED, REFUNDED` (or the `type` equivalent) | Unknown filter value |
| 400 | `CURSOR_FILTER_MISMATCH` | `cursor was issued for a different currency, status or type filter; send the same filters or restart without a cursor` | Cursor used with other filters |
| 400 | — | `Invalid cursor` | Malformed cursor |
| 400 | — | `limit must be between 1 and 100` | Bad limit |
| 400 | — | `Only LKR is supported for payments and wallets in this release` | Other currency |
| 401 / 403 | — | — | Missing token, or not `CUSTOMER`/`SERVICE_PROVIDER` |

```json
{ "type": "about:blank", "title": "Invalid request value", "status": 400,
  "detail": "cursor was issued for a different currency, status or type filter; send the same filters or restart without a cursor",
  "instance": "/api/v1/me/wallets/LKR/activity", "code": "CURSOR_FILTER_MISMATCH" }
```

## 8. Relation to existing endpoints

- `GET /me/wallets/{currency}/transactions` (raw ledger entries, one row per bucket entry) is unchanged. It is for
  audit and support. Don't use it for the app's transaction list, because one payment produces several entries there.
- `GET /me/payment-intents/{id}` is unchanged and is the per-payment status check.
