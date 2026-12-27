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
  "checkedAt": "2026-12-27T10:15:02.114Z" }
```
| Field | Values |
|---|---|
| `flow` | `ADD_CARD`, `BOOKING`, `BOOKING_SAVED_CARD`, `TOPUP`, `TOPUP_SAVED_CARD` |
| `status` | `SUCCEEDED`, `PENDING`, `FAILED`, `CANCELLED`, `EXPIRED`, `UNVERIFIED` (add card only) |
| `target` | `BOOKING` → open booking `bookingRequestId` / `jobId`; `WALLET` → wallet, top-up `intentId`; `SAVED_CARDS` → card list |
| `reconcile` | `RELOAD_SAVED_CARDS` for add card, else null |

The server reads the latest result from Genie before answering, so the answer does not wait for the webhook.
`PENDING`: poll every 3 s for up to 30 s, then show "We're confirming your payment" and rely on the existing booking /
wallet screens and push notifications. Errors: 401 sign in again; 404 as in section 3.

Examples (sanitized):
```json
{ "flow": "TOPUP", "status": "FAILED", "target": "WALLET", "bookingRequestId": null, "jobId": null, "intentId": 93,
  "reconcile": null, "checkedAt": "2026-12-27T10:16:40.001Z" }
{ "flow": "ADD_CARD", "status": "UNVERIFIED", "target": "SAVED_CARDS", "bookingRequestId": null, "jobId": null,
  "intentId": null, "reconcile": "RELOAD_SAVED_CARDS", "checkedAt": "2026-12-27T10:17:05.300Z" }
```

## 5. Add card until card_registration ships
1. Before opening the page, keep the current card ids from `GET /api/v1/me/saved-cards`.
2. After return, reload that list every 3 s for up to 30 s. A new id = card saved. No new id = "Card not added" with retry.
The server cannot yet tell failed from still pending or detect duplicates; see `CARD_REGISTRATION_DESIGN.md`.

## 6. App configuration (per environment)
| | Staging | Production |
|---|---|---|
| Link host | `links-staging.<domain>` | `links.<domain>` |
| Android | `intent-filter android:autoVerify="true"`, scheme https, host = link host, `pathPrefix="/pay/"` | same |
| iOS | Associated Domains `applinks:<link-host>` | same |

Send the backend: Android package name(s) and **SHA-256 of the Play App Signing certificate** (plus upload/debug
certificates for staging), and iOS **Team ID + bundle id**. They are served at
`https://<link-host>/.well-known/assetlinks.json` and `/.well-known/apple-app-site-association`.
