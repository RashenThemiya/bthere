# Paymaster API (finance admin)

Pay many withdrawals at once by uploading a Commercial Bank **One-To-Many (Paymaster)** file.
Roles: `SUPER_ADMIN`, `FINANCE_ADMIN`. Base path: `/api/v1/admin/paymaster`.

## Flow

```
PROCESSING ──generate──▶ PAYMASTER_GENERATED ──download + confirm──▶ PAYMENT_PROCESSING ──mark paid──▶ PAID
                               │
                               └──cancel file──▶ PROCESSING
```

1. Finance selects `PROCESSING` withdrawals and calls **preview**. This is read-only and shows every problem.
2. **Generate** repeats the checks. If any withdrawal fails, nothing is saved (400 `PAYMASTER_VALIDATION_FAILED`).
   Otherwise the withdrawals are split into files of at most `paymaster.max-file-amount` (default LKR 10,000,000.00,
   inclusive), each file is stored in the private bucket with its SHA-256, and the withdrawals become `PAYMASTER_GENERATED`.
3. **Download** with `markProcessing=true` (the "uploading to the bank now?" confirm) moves the file and its
   withdrawals to `PAYMENT_PROCESSING`. A plain download changes nothing. Every download is audited and the
   SHA-256 is checked (409 `PAYMASTER_FILE_CHANGED` if the stored file changed).
4. **Mark paid**: the whole file (`/files/{id}/paid`) or one withdrawal (`POST /admin/withdrawals/{id}/paid`).
   A `PAYMASTER_GENERATED` withdrawal cannot be marked paid or rejected (409 `PAYMASTER_FILE_NOT_PROCESSING` /
   `WITHDRAWAL_ALREADY_PROCESSED`).
5. **Cancel** is allowed only while the file is `GENERATED`; its withdrawals go back to `PROCESSING`.

The withdrawal owner always sees `PROCESSING` until it is `PAID` or `REJECTED`.

## Endpoints

| Method | Path | Body / params | Returns |
|---|---|---|---|
| POST | `/preview` | `{"withdrawalIds":[1,2]}` (max 500) | `Preview` |
| POST | `/exports` | same | 201 `ExportView` |
| GET | `/exports?page=0&size=20` | | Page of `ExportView`, newest first |
| GET | `/files/{fileId}` | | `FileDetail` (lines, current withdrawal status) |
| POST | `/files/{fileId}/download?markProcessing=true` | | `text/plain` attachment, header `X-Content-SHA256` |
| POST | `/files/{fileId}/processing` | | `FileView` (mark without downloading) |
| POST | `/files/{fileId}/cancel` | | `FileView` |
| POST | `/files/{fileId}/paid` | `{"bankReference":"PM-123"}` | `{file, paidNow, alreadyPaid}` |

File status: `GENERATED`, `PAYMENT_PROCESSING`, `PAID` (every withdrawal in it paid), `CANCELLED`.

## Checks (problem codes)

| Code | When |
|---|---|
| `NO_WITHDRAWALS` | Nothing selected |
| `WITHDRAWAL_NOT_FOUND` | Unknown id |
| `WITHDRAWAL_NOT_PROCESSING` | Not `PROCESSING` (already in a file, paid or rejected) |
| `TEST_MONEY` | Mock/sandbox money (allowed only when `paymaster.allow-test-money=true`, for staging) |
| `CURRENCY_NOT_LKR` | Not LKR |
| `AMOUNT_INVALID` / `AMOUNT_EXCEEDS_FILE_LIMIT` | Zero, more than 2 decimals, or above the file limit (never split) |
| `BANK_ACCOUNT_MISSING` | No bank account on the withdrawal |
| `BANK_NOT_SRI_LANKA` | Account or bank not in LK |
| `BANK_INACTIVE` / `BRANCH_INACTIVE` | Catalog bank or branch disabled |
| `ACCOUNT_NUMBER_INVALID` | Not digits only, or longer than 10 (intrabank) / 16 (domestic) |
| `ACCOUNT_HOLDER_NAME_INVALID` | Anything but English letters, digits, spaces and `. ' -` (e.g. Sinhala/Tamil letters) |
| `SWIFT_CODE_INVALID` | Domestic with no Sri Lankan SWIFT (branch, then bank, then typed SWIFT) |

**Intrabank** = catalog bank code `COMBANK` (or a typed bank whose SWIFT starts `CCEYLK`); everything else is **domestic**.

## File format

Pipe-separated, windows-1252, CRLF after every line, no BOM, amounts `#,##0.00`, text upper-cased.
The bank accepts only letters, digits and spaces in the beneficiary name, so other characters become a space
(`P.K.L.S. Dayananda` → `P K L S DAYANANDA`).

- Intrabank (6): `account|amount|sender|beneficiary|purposeCode|purposeDescription`
- Domestic (11): `account|amount|SWIFT|sender|beneficiary|holderName|WD{withdrawalId}|purposeCode|purposeDescription|NRM|SHA`

File name: `BTHERE Payout -{ddMMMyy}-{exportId}-{n}.txt`, e.g. `BTHERE Payout -10Dec26-7-1.txt`.

## Settings (environment)

| Variable | Default |
|---|---|
| `PAYMASTER_MAX_FILE_AMOUNT` | `10000000.00` |
| `PAYMASTER_SENDER_DESCRIPTION` | `BTHERE PAYOUT` (max 30) |
| `PAYMASTER_BENEFICIARY_DESCRIPTION` | `BTHERE WITHDRAWAL` (max 30) |
| `PAYMASTER_PURPOSE_CODE` / `PAYMASTER_PURPOSE_DESCRIPTION` | `784001` / salary text: **confirm the payout code with Commercial Bank** |
| `PAYMASTER_INTRABANK_BANK_CODE` / `PAYMASTER_INTRABANK_SWIFT_PREFIX` | `COMBANK` / `CCEYLK` |
| `PAYMASTER_FILE_PREFIX` | `BTHERE Payout` |
| `PAYMASTER_ALLOW_TEST_MONEY` | `false` (set `true` on staging only) |

Invalid settings stop the app at startup.
