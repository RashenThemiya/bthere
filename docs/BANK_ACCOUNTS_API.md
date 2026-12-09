# Payout bank accounts API

Lets customers and providers register one **real** payout bank account. A finance admin verifies it before it can
be used for withdrawals. The full account number is never returned to the app and never written to logs or the
audit log.

**Status:** implemented. A `VERIFIED` account has `usableForWithdrawals: true` on every server: finance pays
withdrawals by bank transfer (see [WITHDRAWALS_API.md](WITHDRAWALS_API.md)), whichever card gateway is selected.

## 1. Flow

1. `GET /api/v1/me/bank-account-form?marketId=1`: form rules and the selectable banks.
2. `GET /api/v1/me/banks/{bankId}/branches?q=colombo`: branch dropdown.
3. Upload proof: `POST /api/v1/uploads/documents` (multipart `file`) with a photo of the **passbook first page** or a
   **bank statement** showing the account holder name and account number (PDF, JPG, PNG or WebP). Keep the returned `key`.
4. `POST /api/v1/me/payment-methods/bank-accounts` with the details and `proofDocumentKey`. The response is `201` with
   status `PENDING_VERIFICATION`.
5. A finance admin compares the proof with the typed details and the user's name, then verifies or rejects it (§6).
   There is no automatic verification.
6. The app refreshes `GET /api/v1/me/payment-methods` (or `GET /payment-methods/{methodId}`) and shows the status.
   - `VERIFIED`: ready. Use it for withdrawals when `usableForWithdrawals` is `true`.
   - `REJECTED`: show `bankAccount.rejectionReason`. Submitting again replaces it in place with the same `methodId`,
     and it goes back to `PENDING_VERIFICATION`.

Never show an account as verified just because it was submitted. Only `status = VERIFIED` means verified.

Rules:

- **One real bank account per user.** To change a pending or verified account, delete it, then add the new one.
- Customers and providers use the same endpoints. Ownership comes from the token. A `methodId` that isn't yours is
  `404`.
- `POST /payment-methods/setup?type=BANK_ACCOUNT` is unchanged. It still creates the synthetic "TEST BANK •••• 0001"
  method for the mock gateway only. Do not use it for the real form.

## 2. Form: `GET /api/v1/me/bank-account-form?marketId=1`

Roles: `CUSTOMER`, `SERVICE_PROVIDER`.

```json
{
  "marketId": 1,
  "countryCode": "LK",
  "currencyCode": "LKR",
  "fields": [
    { "field": "accountHolderName", "required": true, "minLength": 2, "maxLength": 100,
      "pattern": "^[\\p{L}\\p{M}][\\p{L}\\p{M} .'-]*$",
      "note": "Name exactly as on the bank account. Letters, spaces, . ' - only" },
    { "field": "bankId", "required": true, "minLength": null, "maxLength": null, "pattern": null,
      "note": "One of banks[].bankId" },
    { "field": "branchId", "required": false, "minLength": null, "maxLength": null, "pattern": null,
      "note": "Required when the selected bank has branchRequired = true; from GET /banks/{bankId}/branches" },
    { "field": "accountNumber", "required": true, "minLength": null, "maxLength": null, "pattern": "^[0-9 -]+$",
      "note": "Digits only after removing spaces and '-'; length per bank (banks[].accountNumberMinLength..MaxLength)" }
  ],
  "banks": [
    { "bankId": 3, "code": "7056", "name": "Commercial Bank of Ceylon", "branchRequired": true,
      "accountNumberMinLength": 10, "accountNumberMaxLength": 10 },
    { "bankId": 7, "code": "7278", "name": "Sampath Bank", "branchRequired": true,
      "accountNumberMinLength": 12, "accountNumberMaxLength": 12 }
  ]
}
```

- `banks` holds only `ACTIVE` banks of the market's country. A bank that requires a branch but has no branches
  loaded is left out, because the form couldn't be completed.
- Validation rules per market:
  - `accountHolderName`: spaces are trimmed and collapsed; 2–100 characters; letters (any script), spaces, `.`,
    `'` and `-`.
  - `accountNumber`: spaces and `-` are removed; digits only; length between the bank's min and max.
  - `branchId`: required when `branchRequired` is `true`. It must be an `ACTIVE` branch of the selected bank.
  - The market must be `ACTIVE`, and its currency must be supported by wallets (currently LKR only).
- `404 MARKET_NOT_FOUND`: unknown or inactive market. `400 BANK_ACCOUNT_INVALID` (`errors.marketId`): the market's
  currency isn't supported yet.

## 3. Branches: `GET /api/v1/me/banks/{bankId}/branches?q=colombo`

Returns the `ACTIVE` branches of an `ACTIVE` bank, sorted by name. `q` is optional (max 100 characters). It matches
the name or city (contains) or the branch code (starts with), ignoring case.

```json
[
  { "branchId": 40, "code": "012", "name": "Kollupitiya", "city": "Colombo 03" },
  { "branchId": 41, "code": "024", "name": "Wellawatte", "city": "Colombo 06" }
]
```

A bank that is unknown or not `ACTIVE` returns `404`, code `BANK_NOT_SUPPORTED`.

## 4. Register: `POST /api/v1/me/payment-methods/bank-accounts`

```http
POST /api/v1/me/payment-methods/bank-accounts
Authorization: Bearer <token>
Content-Type: application/json
```

```json
{
  "marketId": 1,
  "accountHolderName": "Madu Perera",
  "bankId": 3,
  "branchId": 40,
  "accountNumber": "8001 234 567",
  "proofDocumentKey": "customers/25/documents/7f3c9a2e-4b1d-4e8a-9c55-1d2e3f4a5b6c.jpg"
}
```

**Bank not listed (any country):** leave out `bankId` and `branchId` and type the bank instead. The form response has
`manualEntryAllowed: true`; show a "My bank is not listed" choice under the bank dropdown, and always when `banks` is
empty.

```json
{
  "marketId": 1,
  "accountHolderName": "Madu Perera",
  "bankName": "Nations Trust Bank",
  "branchName": "Colombo Main",
  "swiftCode": "NTBCLKLX",
  "accountNumber": "100 2003 4567",
  "proofDocumentKey": "customers/25/documents/7f3c9a2e-4b1d-4e8a-9c55-1d2e3f4a5b6c.jpg"
}
```

- `bankName` 2–100 characters (required this way); `branchName` up to 150 and `swiftCode` (8 or 11) are optional.
- `accountNumber`: 4–34 letters or digits after removing spaces and `-` (IBANs allowed). No per-bank length check.
- Sending both `bankId` and `bankName`, or `branchId` with `bankName`, returns `400 BANK_ACCOUNT_INVALID`.
- The response `bankAccount` has `bankId: null`, the typed `bankName` / `branchName`, `swiftCode`, and
  `manualEntry: true`. Finance checks the typed bank against the proof before verifying, like any account.
- Duplicate detection uses the SWIFT bank part when given, else the normalised bank name, with the account number.
- Every `bankAccount` summary now also has `manualEntry` and `swiftCode` (the branch's, else the bank's, for listed banks).

`proofDocumentKey` is required: the `key` from `POST /api/v1/uploads/documents`, uploaded by the same user. A missing,
someone else's or deleted file, or one that is not a PDF or image, returns `400 BANK_ACCOUNT_INVALID` with
`errors.proofDocumentKey`. Resubmitting after a rejection needs a proof again. `bankAccount.proofUploaded` in responses
shows whether a proof is on file; the proof itself is never returned to the app.

`201 Created`:

```json
{
  "methodId": 90,
  "type": "BANK_ACCOUNT",
  "displayLabel": "Commercial Bank of Ceylon •••• 4567",
  "brand": null,
  "status": "PENDING_VERIFICATION",
  "usableForWithdrawals": false,
  "bankAccount": {
    "bankId": 3,
    "bankCode": "7056",
    "bankName": "Commercial Bank of Ceylon",
    "branchId": 40,
    "branchCode": "012",
    "branchName": "Kollupitiya",
    "accountHolderName": "Madu Perera",
    "maskedAccountNumber": "•••• 4567",
    "currencyCode": "LKR",
    "marketId": 1,
    "verificationStatus": "PENDING_VERIFICATION",
    "rejectionReason": null,
    "submittedAt": "2026-12-02T04:15:00Z",
    "reviewedAt": null
  }
}
```

## 5. List, read and delete

`GET /api/v1/me/payment-methods` returns gateway (mock) methods first, then the real bank account. Every item has the
same shape. `bankAccount` is `null` for mock card and mock bank methods.

```json
[
  { "methodId": 12, "type": "CARD", "displayLabel": "TEST CARD •••• 4242", "brand": "VISA",
    "status": "VERIFIED_MOCK", "usableForWithdrawals": false, "bankAccount": null },
  { "methodId": 90, "type": "BANK_ACCOUNT", "displayLabel": "Commercial Bank of Ceylon •••• 4567", "brand": null,
    "status": "VERIFIED", "usableForWithdrawals": true,
    "bankAccount": { "bankId": 3, "bankCode": "7056", "bankName": "Commercial Bank of Ceylon", "branchId": 40,
      "branchCode": "012", "branchName": "Kollupitiya", "accountHolderName": "Madu Perera",
      "maskedAccountNumber": "•••• 4567", "currencyCode": "LKR", "marketId": 1, "verificationStatus": "VERIFIED",
      "rejectionReason": null, "submittedAt": "2026-12-02T04:15:00Z", "reviewedAt": "2026-12-02T06:40:12Z" } }
]
```

A rejected account (excerpt):

```json
{ "methodId": 90, "status": "REJECTED", "usableForWithdrawals": false,
  "bankAccount": { "verificationStatus": "REJECTED", "rejectionReason": "Name does not match the bank book",
                   "maskedAccountNumber": "•••• 4567" } }
```

- `GET /api/v1/me/payment-methods/{methodId}` returns one item in the same shape.
- `DELETE /api/v1/me/payment-methods/{methodId}` returns `204` and works for real bank accounts, with the same
  ownership rule. It fails with `409 PAYMENT_METHOD_IN_USE` while a withdrawal to the account is pending.
- `usableForWithdrawals` is `true` only when `status = VERIFIED` and withdrawals are enabled on the server.
- Withdrawals (`POST /me/wallets/LKR/withdrawals` with `methodId`) accept the real account only when it is `VERIFIED`
  and its currency matches.

## 6. Finance review (admin)

Roles: `SUPER_ADMIN`, `FINANCE_ADMIN`. All actions are audited.

Before verifying, open the proof (`proof.url`, valid 10 minutes) and check that:
- the name on the passbook or statement matches `accountHolderName` and the user's profile (and NIC for providers);
- the account number and bank on the proof match the typed ones (`accountNumber`, bank, branch);
- `otherRegistrations` is empty, or you know why the same account is registered twice.

| Method | Path | Notes |
|---|---|---|
| GET | `/api/v1/admin/bank-accounts?status=PENDING_VERIFICATION&page=0&size=20` | Queue, oldest first. `status`: `PENDING_VERIFICATION` (default), `VERIFIED` or `REJECTED`. Masked. |
| GET | `/api/v1/admin/bank-accounts/{methodId}` | Adds the full `accountNumber` and `otherRegistrations` (other methods with the same bank and number, any user, any status). Every read is audited (`BANK_ACCOUNT_VIEWED`). |
| POST | `/api/v1/admin/bank-accounts/{methodId}/verify` | `PENDING_VERIFICATION` to `VERIFIED` |
| POST | `/api/v1/admin/bank-accounts/{methodId}/reject` | Body `{"reason": "Name does not match the bank book"}` (3–500 characters). Works from `PENDING_VERIFICATION` or `VERIFIED`. The user sees the reason. |

Admin detail example:

```json
{
  "methodId": 90,
  "userId": 25,
  "status": "PENDING_VERIFICATION",
  "bankAccount": { "bankCode": "7056", "bankName": "Commercial Bank of Ceylon", "branchCode": "012",
                   "branchName": "Kollupitiya", "accountHolderName": "Madu Perera",
                   "maskedAccountNumber": "•••• 4567", "verificationStatus": "PENDING_VERIFICATION" },
  "accountNumber": "8001234567",
  "otherRegistrations": [],
  "proof": {"contentType": "image/jpeg", "url": "https://<private-storage>/...", "expiresAt": "2026-12-08T10:10:00Z"}
}
```

How to verify: compare the holder name, bank, branch and number with a document the user provides through support,
such as a bank-book page or statement, and check the user's profile. Reject with a clear reason the user can act on.
No automatic test deposit exists yet, because there is no payout provider.

## 7. Bank and branch catalog (admin)

| Method | Path | Body |
|---|---|---|
| GET | `/api/v1/admin/banks?countryCode=LK` | All banks, including `DISABLED`, with `activeBranches` |
| POST | `/api/v1/admin/banks` | `{"countryCode":"LK","code":"7056","name":"Commercial Bank of Ceylon","status":"ACTIVE","branchRequired":true,"accountNumberMinLength":10,"accountNumberMaxLength":10,"displayOrder":30}`. `status` defaults to `DISABLED`; lengths default to 6–20 (allowed range 4–34). |
| PUT | `/api/v1/admin/banks/{bankId}` | Same fields; only those sent are changed. `countryCode` and `code` cannot change. |
| GET | `/api/v1/admin/banks/{bankId}/branches` | All branches |
| POST | `/api/v1/admin/banks/{bankId}/branches` | `{"code":"012","name":"Kollupitiya","city":"Colombo 03","swiftCode":"CCEYLKLX"}`. Starts `ACTIVE`. `swiftCode` optional |
| PUT | `/api/v1/admin/banks/{bankId}/branches/{branchId}` | `name`, `city`, `status`, `swiftCode` (`""` clears it). `code` cannot change. |
| POST | `/api/v1/admin/banks/import?countryCode=LK` | Whole bank sheet: `Content-Type: text/csv`, header required (below) |
| POST | `/api/v1/admin/banks/{bankId}/branches/import` | `Content-Type: text/csv`, rows `code,name[,city]`, optional header |

CSV import:

```csv
code,name,city
012,Kollupitiya,Colombo 03
024,"Wellawatte, Galle Road",Colombo 06
```

- The import adds and updates branches by `code` and re-activates them. Branches that aren't in the file are left
  as they are.
- Any bad row rejects the whole file with `400 BRANCH_IMPORT_INVALID`, and `errors` names each bad line, e.g.
  `{"line 3": "Duplicate code 012 in this file"}`.
- At most 5000 rows per file.
- Result: `{"created": 140, "updated": 3, "unchanged": 0}`.

Branch views include `swiftCode` (SWIFT/BIC, 8 or 11 letters or digits, stored upper case; `null` when none).

Whole bank sheet import (banks and branches, any country):

```csv
country,bankName,bankCode,bankActive,branchName,branchCode,swiftCode,branchActive
LK,Commercial Bank of Ceylon,7056,TRUE,Kollupitiya,012,CCEYLKLX,TRUE
LK,Commercial Bank of Ceylon,7056,TRUE,Galle Fort,101,,FALSE
IN,State Bank of India,SBIN,TRUE,Mumbai Main,SBIN0000300,SBININBB104,TRUE
DE,Deutsche Bank,DEUT,TRUE,,,DEUTDEFF,
```

- The header row is required; column order is free. Only `bankName`, `bankCode` and `bankActive` are required
  columns. `country` (or `countryCode`) is the 2-letter country of the
  bank on each row; when the column is missing or a cell is empty, the `countryCode` parameter is used (default `LK`).
  `city` is an optional extra column. Header names ignore
  case, spaces and underscores.
- A row with empty `branchName` and `branchCode` lists a bank **without branches** (most of Europe, the US); its
  `swiftCode` is the bank's SWIFT. A new bank listed only this way gets `branchRequired = false`, so users pick just
  the bank. A new bank with branch rows gets `branchRequired = true`. Existing banks keep their setting.
- Bank and branch codes: 1–20 letters or digits (e.g. LK `7056`/`012`, India IFSC `SBIN0000300`, UK sort code).
- Empty `branchActive` means `TRUE`.
- `bankActive` / `branchActive`: `TRUE`/`FALSE`, `YES`/`NO`, `1`/`0` or `ACTIVE`/`DISABLED`.
- Banks are matched by `country` + `bankCode` and branches by `country` + `bankCode` + `branchCode`. New ones are created
  (new banks get account-number lengths 6–20), changed ones are updated, and anything not in the file is left as it is.
- Every row of one bank must repeat the same `bankName` and `bankActive`.
- Any bad row rejects the whole file with `400 BANK_IMPORT_INVALID`; a missing column is reported under `header`.
- Result: `{"banksCreated":1,"banksUpdated":0,"banksUnchanged":19,"branchesCreated":140,"branchesUpdated":0,"branchesUnchanged":0}`.

**Seeded data:** on first start, 20 Sri Lankan banks (CBSL/LankaClear codes such as `7010` Bank of Ceylon and
`7056` Commercial Bank) are created as `DISABLED`, with no branches. Users see no banks until finance completes these
steps for each bank:

1. Confirm the code and name against the current LankaClear list.
2. Import its branches.
3. Set the account-number lengths.
4. Set `status` to `ACTIVE`.

To turn the seed off, set `app.bootstrap.lk-banks.enabled=false`.

## 8. Errors

All errors are ProblemDetail JSON. Field errors add an `errors` map; the submitted account number is never echoed.

```json
{
  "type": "about:blank",
  "title": "Invalid request value",
  "status": 400,
  "detail": "Check the highlighted bank account fields",
  "instance": "/api/v1/me/payment-methods/bank-accounts",
  "code": "BANK_ACCOUNT_INVALID",
  "errors": {
    "branchId": "Select a branch",
    "accountNumber": "Account number must be 10-10 digits for Commercial Bank of Ceylon"
  }
}
```

| Status | `code` | When |
|---|---|---|
| 400 | `BANK_ACCOUNT_INVALID` | Missing or invalid `marketId`, `accountHolderName`, `branchId` or `accountNumber`; see `errors` |
| 400 | `BANK_NOT_SUPPORTED` | `bankId` is unknown, `DISABLED` or from another country (`errors.bankId`) |
| 404 | `BANK_NOT_SUPPORTED` | Branch list for a bank that is unknown or not `ACTIVE` |
| 404 | `MARKET_NOT_FOUND` | Form for an unknown or inactive market |
| 409 | `BANK_ACCOUNT_ALREADY_EXISTS` | You already have a pending or verified account. Delete it first |
| 409 | `BANK_ACCOUNT_DUPLICATE` | The same bank and account number is pending or verified for another user. The message says to contact support and reveals nothing else |
| 404 | `PAYMENT_METHOD_NOT_FOUND` | `GET`/`DELETE` of a method that isn't yours or doesn't exist |
| 409 | `PAYMENT_METHOD_IN_USE` | Delete (or admin reject) while a withdrawal to it is pending |
| 409 | `BANK_ACCOUNT_NOT_VERIFIED` | Withdrawal to a pending or rejected account |
| 409 | `BANK_ACCOUNT_CURRENCY_MISMATCH` | Withdrawal currency differs from the account's currency |
| 409 | — | `Inactive account` (user not `ACTIVE`) |
| 503 | — | Withdrawal while the payment gateway is disabled |

Verification failure is not an HTTP error. The account becomes `REJECTED` with `rejectionReason`.

Admin-only errors:

| Status | `code` | When |
|---|---|---|
| 409 | `BANK_ACCOUNT_NOT_PENDING` | Verify when not pending; reject when already rejected |
| 409 | `BANK_ACCOUNT_DUPLICATE` | Verify while the same account is already verified for another user |
| 409 | `BANK_ACCOUNT_PROOF_MISSING` | Verify an account added before proof was required: reject it so the user adds it again with proof |
| 400 | `BANK_ACCOUNT_INVALID` | Reject reason not 3–500 characters (`errors.reason`) |
| 404 | `BANK_ACCOUNT_NOT_FOUND` | Unknown method, or not a real bank account |
| 400 | `BANK_CATALOG_INVALID` | Bad bank or branch fields (`errors`) |
| 409 | `BANK_CODE_EXISTS` / `BRANCH_CODE_EXISTS` | Duplicate bank code in a country, or branch code in a bank |
| 400 | `BRANCH_IMPORT_INVALID` | CSV rows invalid; nothing imported |

## 9. Data protection

- The account number is stored AES-256-GCM encrypted, bound to the owning user id. Only the last 4 digits are kept
  in plain text, for display.
- Duplicates are found with a keyed HMAC fingerprint of country, bank code and number, never by decrypting.
- Key: `BANK_ACCOUNT_ENCRYPTION_KEY` (32-byte base64). When it isn't set, the key is derived from
  `BOOKING_VERIFICATION_KEY`. Set it once before the first registration. Changing it later makes stored numbers
  unreadable.
- Audit entries record the bank code, branch and last 4 digits only. The admin detail read is the only place the
  full number leaves the server.

## 10. Card linking (not in this change)

Real card linking needs a gateway-hosted, tokenized flow (for PayHere, its tokenization or pre-approval API with our
merchant credentials). The app must never send a PAN or CVV to our API. `POST /payment-methods/setup?type=CARD` stays
mock-only. That is separate work, which starts once the merchant account and gateway credentials are available.
