# Payment return to the BThere app — mobile contract

Covers the four Genie hosted pages: **add card**, **booking payment**, **wallet top-up**, and **saved-card payment that
needs bank authentication** (booking or top-up). Older app versions keep working unchanged.

## Golden rule
Coming back from the browser **never** means the payment worked. Always ask the server (section 4) and show what it says.

## 1. Opening the Genie page
Every checkout response is unchanged:
```json
{ "actionUrl": "https://transaction.geniebiz.lk/…", "fields": {"transactionId": "…"}, "status": "PAYMENT_PENDING",
  "provider": "GENIE", "launchMode": "REDIRECT", "returnUrl": "https://<api-host>/api/v1/payments/genie/return" }
```
Endpoints that return it: `POST /api/v1/me/saved-cards`, booking `confirm` / `confirm-saved-card`, wallet top-up start.
For a saved-card charge, `launchMode` is `REDIRECT` only when the bank needs authentication; `NONE` means no page to open.

- Android: open `actionUrl` in **Custom Tabs**. iOS: **`ASWebAuthenticationSession`** (or SFSafariViewController).
- `returnUrl` is now a **prefix**: the real return URL is `returnUrl?r=<token>`. If you watch navigation, match with `startsWith`.
- When the browser closes for any reason (return, cancel, swipe away), go to section 4 or the flow's existing refresh.

## 2. Return page and app links
Genie sends the browser to `https://<api-host>/api/v1/payments/genie/return?r=<token>`. That page:
- shows BThere branding and a **Return to BThere** button, and after 1 second tries to open the app;
- the button opens `https://<link-host>/pay/<flow>?r=<token>` (verified App Link / Universal Link);
- a second **Open the app** button uses `<scheme>://pay/<flow>?r=<token>` when a custom scheme is configured.

`<flow>`: `add-card`, `booking`, `booking-saved-card`, `topup`, `topup-saved-card`.

The token is opaque (encrypted, about 70 characters, `[A-Za-z0-9_-]`). Do not parse it. It contains no card id, payment
token, order id or personal data and expires after 24 hours.

## 3. Handling the deep link
Register `https://<link-host>/pay/*` (and optionally `<scheme>://pay/*`). On open:
1. Read `r` from the query. Ignore the path for decisions; use it only to pick a loading screen.
2. If not signed in, sign in first, then continue.
3. Call section 4. On 404 (other account, expired, tampered), show the normal screen for that flow, e.g. booking list.

## 4. Status endpoint
`GET /api/v1/payments/returns/{token}` — bearer token, roles CUSTOMER or SERVICE_PROVIDER. `Cache-Control: no-store`.

```json
{ "flow": "BOOKING_SAVED_CARD", "status": "SUCCEEDED", "target": "BOOKING",
  "bookingRequestId": 812, "jobId": 4410, "intentId": null, "reconcile": null,
  "checkedAt": "2026-12-27T10:15:02.114Z", "registrationId": null, "cardId": null }
```
| Field | Values |
|---|---|
| `flow` | `ADD_CARD`, `BOOKING`, `BOOKING_SAVED_CARD`, `TOPUP`, `TOPUP_SAVED_CARD` |
| `status` | `SUCCEEDED`, `PENDING`, `FAILED`, `CANCELLED`, `EXPIRED`, `UNVERIFIED` (add card only) |
| `target` | `BOOKING` → open booking `bookingRequestId` / `jobId`; `WALLET` → wallet, top-up `intentId`; `SAVED_CARDS` → card list |
| `reconcile` | `CARD_ALREADY_SAVED`, `RELOAD_SAVED_CARDS` (old pages only), else null |
| `registrationId`, `cardId` | Add card only, else null |

The server reads the latest result from Genie before answering, so the answer does not wait for the webhook.
`PENDING`: poll every 3 s for up to 30 s, then show "We're confirming your payment" and rely on the existing booking /
wallet screens and push notifications. Errors: 401 sign in again; 404 as in section 3.

Examples (sanitized):
```json
{ "flow": "TOPUP", "status": "FAILED", "target": "WALLET", "bookingRequestId": null, "jobId": null, "intentId": 93,
  "reconcile": null, "checkedAt": "2026-12-27T10:16:40.001Z" }
{ "flow": "ADD_CARD", "status": "SUCCEEDED", "target": "SAVED_CARDS", "bookingRequestId": null, "jobId": null,
  "intentId": null, "reconcile": null, "checkedAt": "2026-12-27T10:17:05.300Z", "registrationId": 41, "cardId": "tok_…" }
```

## 5. Add card (registrations)
`POST /api/v1/me/saved-cards` — optional header `Idempotency-Key` (8–100 of `A-Z a-z 0-9 _ . : -`). Response = the usual
Checkout fields **plus** `registrationId` and `expiresAt`:
```json
{ "actionUrl": "https://transaction.geniebiz.lk/…", "fields": {"transactionId": "…"}, "status": "PENDING",
  "provider": "GENIE", "launchMode": "REDIRECT", "returnUrl": "https://<api-host>/api/v1/payments/genie/return",
  "registrationId": 41, "expiresAt": "2026-12-27T10:15:00Z" }
```
- Same key, or any call while a page is still open, returns **the same page** (no second LKR 1.00 verification).
- A repeated key for a finished registration returns `launchMode: "NONE"`, `actionUrl: null`, `status` = its outcome.

`GET /api/v1/me/saved-cards/registrations/{registrationId}` (owner only, 404 otherwise):
```json
{ "registrationId": 41, "status": "SUCCEEDED", "cardId": "tok_…", "expiresAt": "2026-12-27T10:15:00Z",
  "completedAt": "2026-12-27T10:03:12.551Z" }
```
`status`: `PENDING`, `SUCCEEDED`, `DUPLICATE` (card was already saved; `cardId` is the existing card, the new copy was
removed), `FAILED`, `CANCELLED`, `EXPIRED`. Poll every 3 s while `PENDING`, then reload `GET /api/v1/me/saved-cards`.

For the return status endpoint, add-card answers carry `registrationId` and `cardId`; `DUPLICATE` is reported as
`status: "SUCCEEDED"` with `reconcile: "CARD_ALREADY_SAVED"` ("This card is already saved"). Only pages started by an
old server version still answer `UNVERIFIED` + `RELOAD_SAVED_CARDS`.

## 6. App configuration (per environment)
| | Staging | Production |
|---|---|---|
| Link host | `links-staging.<domain>` | `links.<domain>` |
| Android | `intent-filter android:autoVerify="true"`, scheme https, host = link host, `pathPrefix="/pay/"` | same |
| iOS | Associated Domains `applinks:<link-host>` | same |

Send the backend: Android package name(s) and **SHA-256 of the Play App Signing certificate** (plus upload/debug
certificates for staging), and iOS **Team ID + bundle id**. They are served at
`https://<link-host>/.well-known/assetlinks.json` and `/.well-known/apple-app-site-association`.

## 7. Bank accounts (customers and providers, one each)
- Add: `POST /api/v1/me/payment-methods/bank-accounts` (unchanged), starts `PENDING_VERIFICATION`.
- **Edit (new):** `PUT /api/v1/me/payment-methods/bank-accounts/{methodId}`, same body as add. Allowed only while
  `PENDING_VERIFICATION`; any field including the account number; same `methodId`. Verified or rejected → 409
  `BANK_ACCOUNT_NOT_EDITABLE`; unknown or another user's id → 404 `PAYMENT_METHOD_NOT_FOUND`.
- **Proof on edit:** `proofDocumentKey` omitted, `null` or blank → the proof already on file is kept. A new key →
  validated exactly as on add (own `customers|providers/{userId}/documents/…`, PDF/JPG/PNG/WebP, present in storage)
  and replaces it. No stored proof and none sent → 400 `BANK_ACCOUNT_INVALID` with `errors.proofDocumentKey`.
  There is **no** rule forcing a new proof when the bank or account number changes: the admin reviewer compares the
  proof with the new details and rejects a mismatch. The app may still ask for a new photo when the number changes.
  Add (`POST`) still always requires `proofDocumentKey`.
- **Proof preview (owner only):** `GET /api/v1/me/payment-methods/bank-accounts/{methodId}/proof` →
  `{ "contentType": "image/jpeg", "url": "<short-lived signed link>", "expiresAt": "…" }` (`Cache-Control: no-store`).
  Not your bank account, or no proof on file → 404 `BANK_ACCOUNT_PROOF_NOT_FOUND`. Fetch a fresh link each time; do not store it.
- **Same number, another user:** blocked (409 `BANK_ACCOUNT_DUPLICATE`) only once the other user's account is VERIFIED.
  While it is pending both can register; verifying one rejects the others with reason
  "This bank account was verified for another user. Contact support if it belongs to you".
- Already have one (pending or verified): 409 `BANK_ACCOUNT_ALREADY_EXISTS`.
- Admin support search: `GET /api/v1/admin/bank-accounts/search?marketId=&bankId=&accountNumber=` (or `swiftCode` /
  `bankName` for a bank that is not listed); audited.
