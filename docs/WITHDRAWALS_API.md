# Withdrawals API

Customers (refunds) and providers (earnings) can move money from their wallet to their own bank account. Neither
card gateway (Genie, PayHere) can send money to a bank account, so a finance admin pays each withdrawal by bank
transfer from the company account and then records the outcome.

## Flow

```text
User requests LKR 2,000      wallet: available -2,000, reserved +2,000        status PROCESSING
Admin transfers the money    POST /admin/withdrawals/{id}/paid  {bankReference} status PAID      reserved -2,000
  or admin rejects           POST /admin/withdrawals/{id}/reject {reason}       status REJECTED  available +2,000
```

The user gets an inbox notification when it is paid or rejected (`WITHDRAWAL_PAID`, `WITHDRAWAL_REJECTED`,
`referenceType` `WITHDRAWAL`, `referenceId` = withdrawal id). No push notification is sent for these yet.

## Rules

- The amount is at least the minimum (LKR 1,000, setting `wallet.withdrawals.minimum`) and at most the wallet's
  **available** balance. Money held for a booking or for another withdrawal cannot be withdrawn.
- The bank account must be the user's own, `VERIFIED` by finance, and in LKR (see [BANK_ACCOUNTS_API.md](BANK_ACCOUNTS_API.md)).
- A provider with an unpaid cancellation penalty is first charged from the wallet; if anything is still owed, the
  request is refused.
- The amount is held as soon as the request is made, so the same money can never be withdrawn twice.
- A bank account cannot be removed or rejected while a withdrawal to it is PROCESSING, and the account cannot be
  deleted while a withdrawal is PROCESSING.
- A withdrawal is paid or rejected only once. Marking it paid again with the same reference returns the same result.

## App (customer and provider)

Paths start `/api/v1/me`. Roles CUSTOMER or SERVICE_PROVIDER.

### Request a withdrawal

```http
POST /api/v1/me/wallets/LKR/withdrawals
Idempotency-Key: 6f1c2e3a-...        (new value per tap on Withdraw; reuse it only to retry the same request)

{"amount": 2000.00, "methodId": 12}
```

`methodId` is a bank account from `GET /api/v1/me/payment-methods` with `usableForWithdrawals: true`.

Response (unchanged shape):

```json
{"intentId": 81, "purpose": "WITHDRAWAL", "currencyCode": "LKR", "amount": 2000.0000, "jobId": null,
 "methodId": 12, "status": "PENDING"}
```

`intentId` is the withdrawal id. Reload the wallet: `available` is lower and `reserved` includes the amount.

| Error | When |
| --- | --- |
| 400 `WITHDRAWAL_BELOW_MINIMUM` | Amount below the minimum (`errors.amount` has the text) |
| 400 | No `methodId`, bad amount, missing `Idempotency-Key` |
| 404 `PAYMENT_METHOD_NOT_FOUND` | Not the user's bank account |
| 409 `BANK_ACCOUNT_NOT_VERIFIED` / `BANK_ACCOUNT_CURRENCY_MISMATCH` | Account not verified yet, rejected, or not LKR |
| 409 insufficient funds | Amount is more than the available balance |
| 409 | Unpaid cancellation penalty; same `Idempotency-Key` used for a different amount or account; wallet frozen |
| 409 `WALLET_NOT_WITHDRAWABLE` | The wallet's money cannot be withdrawn yet (contact support) |

### Withdrawal history and status

```http
GET /api/v1/me/withdrawals?page=0&size=20     newest first
GET /api/v1/me/withdrawals/{withdrawalId}
```

```json
{
  "withdrawalId": 81,
  "status": "PAID",
  "amount": 2000.00,
  "currencyCode": "LKR",
  "methodId": 12,
  "bankAccountLabel": "Bank of Ceylon •••• 4567",
  "bankAccount": {"bankName": "Bank of Ceylon", "branchName": "Kandy", "maskedAccountNumber": "•••• 4567", "...": "..."},
  "bankReference": "CEFT 88123",
  "rejectionReason": null,
  "requestedAt": "2026-12-08T09:15:00Z",
  "processedAt": "2026-12-08T11:02:00Z"
}
```

| status | Show |
| --- | --- |
| `PROCESSING` | "Processing: we'll send it to your bank within 1-2 working days." |
| `PAID` | "Sent to your bank" with `bankReference` and `processedAt` |
| `REJECTED` | "Not sent" with `rejectionReason`; "The money is back in your wallet." |

Withdrawals also appear in wallet activity (`GET /me/wallets/LKR/activity`, type `WITHDRAWAL`) as PENDING,
COMPLETED or FAILED.

## Finance admin

Paths start `/api/v1/admin/withdrawals`. Roles SUPER_ADMIN or FINANCE_ADMIN. Every action is in the audit log.

| Call | Result |
| --- | --- |
| `GET ?status=PROCESSING&page=0&size=20` | The payout queue, oldest first. Also `PAYMASTER_GENERATED` and `PAYMENT_PROCESSING` (in a Paymaster bank file, see [PAYMASTER_API.md](PAYMASTER_API.md); rows carry `paymasterFileId`). `status` PAID or REJECTED lists history, newest first |
| `GET /{id}` | One withdrawal with the **full account number** and the user's wallet balance. Audited |
| `POST /{id}/paid` `{"bankReference": "CEFT 88123"}` | Marks it paid after the transfer. Reference: 1-100 letters, digits, spaces or `. _ / # : -` |
| `POST /{id}/reject` `{"reason": "Account name does not match"}` | Rejects it (5-500 characters); the money goes back to the wallet |

List row:

```json
{
  "withdrawalId": 81, "userId": 25, "accountType": "PROVIDER", "name": "Nimali Perera",
  "phoneNumber": "0771234567", "email": "nimali@example.com", "status": "PROCESSING",
  "amount": 2000.00, "currencyCode": "LKR", "fundingMode": "GENIE", "testMoney": false,
  "methodId": 12, "bankAccountLabel": "Bank of Ceylon •••• 4567", "bankAccount": {"...": "..."},
  "bankReference": null, "rejectionReason": null, "processedByUserId": null,
  "requestedAt": "2026-12-08T09:15:00Z", "processedAt": null
}
```

Detail: `{"withdrawal": <row>, "accountNumber": "0012345674567", "walletAvailable": 3000.0000,
"walletReserved": 2000.0000, "walletStatus": "ACTIVE"}`.

**`testMoney: true`** means the money came from the mock gateway or a sandbox card (dev and test servers). Do not
send a real transfer: mark it paid with a reference such as `TEST` or reject it.

Errors: 404 not found; 409 `WITHDRAWAL_ALREADY_PROCESSED` (already paid or rejected); 400 `INVALID_BANK_REFERENCE` or
`INVALID_REASON`; 409 "Wallet is not active" when the wallet was frozen for a payment review: resolve that first.

Suggested admin screen: Payouts tab with the PROCESSING queue (name, customer or provider, amount, bank, requested
time); a detail panel showing the account holder, bank, branch and full account number with a Copy button; then
"Mark paid" (asks for the bank reference) and "Reject" (asks for a reason).

## Ledger

Ledger operations use keys `GATEWAY:{withdrawalId}:WITHDRAW_RESERVE | WITHDRAW_SUCCESS | WITHDRAW_RELEASE`. A paid
withdrawal moves the money from the wallet's RESERVED bucket to the system account `BANK_PAYOUTS` (live money),
`SANDBOX_PAYOUTS` or `MOCK_PAYOUTS`. The withdrawal row (`wallet_withdrawal`, Flyway `V008`) shares its id with
the `gateway_intent` row (provider `MANUAL_PAYOUT`).

Old mock withdrawals (made before this change, provider `MOCK`) can still be finished with
`POST /me/mock-payments/{id}/events` on dev. New withdrawals always go through the admin queue, on every server.
