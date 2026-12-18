# Notifications: API reference

In-app notification inbox for the customer app and the provider app. Every booking event that
already sends a visible push (booking confirmed, provider on the way, new booking request…) now
also creates an inbox row, so the app can show a notification list with an unread badge.
Inbox and WebSocket deployed on staging (live-tested 2026-12-16); FCM push disabled there.
Non-booking notices (finance, account, support…) use the same inbox: see [Finance notices](#finance-notices).

- Base URL: `https://jobhub.pentarixlabs.com`
- Send `Authorization: Bearer <token>` on every call.
- Errors are ProblemDetail: `{"title","status","detail"}`.
- Schema: [NOTIFICATIONS_SCHEMA.sql](NOTIFICATIONS_SCHEMA.sql) (Hibernate `ddl-auto=update` applies it).

## Summary

| # | Method | Path | Role |
|---|---|---|---|
| 1 | GET | `/api/v1/customers/me/notifications?unreadOnly=&page=&size=` | CUSTOMER |
| 2 | GET | `/api/v1/customers/me/notifications/unread-count` | CUSTOMER |
| 3 | POST | `/api/v1/customers/me/notifications/{notificationId}/read` | CUSTOMER |
| 4 | POST | `/api/v1/customers/me/notifications/read-all` | CUSTOMER |
| 5 | DELETE | `/api/v1/customers/me/notifications/{notificationId}` | CUSTOMER |
| 6 | GET | `/api/v1/providers/me/notifications?unreadOnly=&page=&size=` | SERVICE_PROVIDER |
| 7 | GET | `/api/v1/providers/me/notifications/unread-count` | SERVICE_PROVIDER |
| 8 | POST | `/api/v1/providers/me/notifications/{notificationId}/read` | SERVICE_PROVIDER |
| 9 | POST | `/api/v1/providers/me/notifications/read-all` | SERVICE_PROVIDER |
| 10 | DELETE | `/api/v1/providers/me/notifications/{notificationId}` | SERVICE_PROVIDER |

Customer and provider endpoints behave the same; each only sees its own inbox. A user who is
both a customer and a provider has two separate inboxes.

## Rules

- Rows are created by the server only, in the same transaction as the booking event (and its
  push). There is no endpoint to create one.
- One row per event. Newest first.
- The customer inbox gets events for bookings they own; the provider inbox gets events sent to
  them as the provider. The same event type can have different wording per side
  (for example `BOOKING_CONFIRMED`).
- Not in the inbox: silent data events (`OFFER_CANCELLED`, `OFFER_ACCEPTED`…), events the user
  caused themselves (a provider's own `COMPLETION_REQUESTED`), and chat messages (chat has its own
  unread counts in the chat API).
- `size` is 1–50 (default 20). Values outside are clamped.

## Notification object

```json
{
  "notificationId": 42,
  "type": "BOOKING_CONFIRMED",
  "title": "Booking confirmed",
  "message": "Your booking is confirmed. Open the app for the details.",
  "requestId": 118,
  "jobId": 305,
  "read": false,
  "readAt": null,
  "createdAt": "2026-11-29T18:20:11Z",
  "eventId": 9001,
  "offerId": null,
  "referenceType": "BOOKING_REQUEST",
  "referenceId": 118,
  "category": "BOOKING",
  "data": {}
}
```

- `type`: the event type. Route on it together with `requestId` / `jobId` (booking) or
  `referenceType` / `referenceId` (everything else).
- `jobId`: null until the booking request has a job (for example `BOOKING_OFFER`).
- `readAt`, `createdAt`: UTC.
- `referenceType` / `referenceId`: the record the notice is about (see [Finance notices](#finance-notices)).
- `category`: `BOOKING`, `SERVICE`, `VERIFICATION`, `FINANCE`, `ACCOUNT`, `SUPPORT`, `CHAT` or `GENERAL`.
- `data`: context map, **string keys and string values only** (ids are strings). Never `null`; may be
  `{}`. Treat every key as optional. The field is named `data`, not `context`.

## 1 / 6. List notifications
`GET /api/v1/customers/me/notifications?unreadOnly=false&page=0&size=20&category=FINANCE&type=WALLET_UPDATED`

Spring page: `{"content":[Notification…],"totalElements","totalPages","number","size",…}`.
`unreadOnly=true` returns only unread rows. `category` and `type` are optional filters; an unknown
category returns 400 `INVALID_NOTIFICATION_CATEGORY`.

## 2 / 7. Unread count
`GET /api/v1/customers/me/notifications/unread-count`

```json
{ "unreadCount": 3 }
```

Use it for the bell badge. Refresh it when a push arrives and after reading.

## 3 / 8. Mark one as read
`POST /api/v1/customers/me/notifications/{notificationId}/read` — no body.

Returns the updated Notification. Calling it again is harmless; `readAt` keeps the first read time.
404 `NOTIFICATION_NOT_FOUND` when the id is not in this user's inbox.

## 4 / 9. Mark all as read
`POST /api/v1/customers/me/notifications/read-all` — no body.

```json
{ "updated": 3, "unreadCount": 0 }
```

## 5 / 10. Delete one
`DELETE /api/v1/customers/me/notifications/{notificationId}` → `204 No Content`.
404 `NOTIFICATION_NOT_FOUND` when the id is not in this user's inbox.

## Event types

### Customer inbox

| type | title |
|---|---|
| `PROVIDER_ACCEPTED` | Provider found |
| `BOOKING_CONFIRMED` | Booking confirmed |
| `PROVIDER_EN_ROUTE` | Provider on the way |
| `PROVIDER_ARRIVED` | Provider has arrived |
| `BOOKING_STARTED` | Service started |
| `COMPLETION_REQUESTED` | Confirm completion |
| `BOOKING_COMPLETED` | Booking completed |
| `BOOKING_CODE_REPLACED` | New start code |
| `PAYMENT_FAILED` | Payment failed |
| `PAYMENT_DEADLINE_EXTENDED` | More time to pay |
| `PAYMENT_REVIEW_REQUIRED`, `DUPLICATE_PAYMENT_REVIEW`, `BOOKING_PAYMENT_REVIEW` | Payment under review |
| `BOOKING_PAYMENT_FAILED` | Booking cancelled (payment not completed) |
| `BOOKING_CANCELLED` | Booking cancelled |
| `BOOKING_AUTO_CANCELLED` | Booking cancelled (provider did not start, refunded) |
| `BOOKING_UNMATCHED` | No provider available |
| `BOOKING_EXPIRED` | Booking expired |
| `NO_SHOW_REPORTED` | Provider could not reach you |
| `NO_SHOW_RESOLVED` | No-show report resolved |

### Provider inbox

| type | title |
|---|---|
| `BOOKING_OFFER` | New booking request |
| `OFFER_EXPIRED` | Booking request expired |
| `PAYMENT_METHOD_CHANGED` | Payment method changed |
| `PAYMENT_FAILED` | Customer payment failed |
| `BOOKING_CONFIRMED` | Booking confirmed |
| `BOOKING_COMPLETED` | Booking completed |
| `BOOKING_CANCELLED_BY_CUSTOMER` | Booking cancelled by customer |
| `PROVIDER_BOOKING_AUTO_CANCELLED` | Booking cancelled automatically |
| `NO_SHOW_CUSTOMER_RESPONDED` | Customer responded |
| `NO_SHOW_CLAIM_APPROVED` | No-show report approved |
| `NO_SHOW_CLAIM_REJECTED` | No-show report rejected |

## Finance notices

Category `FINANCE`. Same Notification object; `requestId`, `jobId`, `eventId` and `offerId` are `null`.
Examples below are sanitized (placeholder ids and amounts).

| type | title | referenceType | referenceId | data | Open |
|---|---|---|---|---|---|
| `WALLET_UPDATED` | Wallet updated | `WALLET_OPERATION` | ledger operation id | `{"transactionId":"<same id>"}` | Wallet / activity (refresh) |
| `WITHDRAWAL_REQUESTED` | Withdrawal requested | `WITHDRAWAL` | withdrawalId | `{"withdrawalId":"<same id>"}` | Withdrawal |
| `WITHDRAWAL_PAID` | Withdrawal sent | `WITHDRAWAL` | withdrawalId | `{}` | Withdrawal |
| `WITHDRAWAL_REJECTED` | Withdrawal not sent | `WITHDRAWAL` | withdrawalId | `{}` | Withdrawal |
| `BANK_ACCOUNT_REVIEW_UPDATED` | Bank account review updated | `PAYMENT_INSTRUMENT` | bank `methodId` | `{"status":"VERIFIED"\|"REJECTED"}` | Bank account |

`WALLET_UPDATED` is sent for every posting on the wallet (top-up credited, refund, hold, release,
settlement, compensation). `transactionId` is the ledger operation id, not an activity row id: refresh
`GET /api/v1/me/wallets/LKR` and the activity list; there is no detail screen for it.

For `WITHDRAWAL_PAID` / `WITHDRAWAL_REJECTED`, take the id from `referenceId` (`data` is empty) and
load `GET /api/v1/me/withdrawals/{referenceId}`. Their `message` contains the amount and the bank
reference or the rejection reason. For a rejected bank account, read the reason from
`GET /api/v1/me/payment-methods`. Unknown type or referenceType: open the Wallet.

```json
{ "notificationId": 901, "type": "WALLET_UPDATED", "category": "FINANCE",
  "title": "Wallet updated", "message": "Your wallet activity was updated. Open the app for details.",
  "referenceType": "WALLET_OPERATION", "referenceId": 5512, "data": { "transactionId": "5512" },
  "requestId": null, "jobId": null, "eventId": null, "offerId": null,
  "read": false, "readAt": null, "createdAt": "2026-12-18T09:15:02Z" }
```

```json
{ "notificationId": 902, "type": "WITHDRAWAL_REQUESTED", "category": "FINANCE",
  "title": "Withdrawal requested", "message": "Your withdrawal request was received. Open the app for its status.",
  "referenceType": "WITHDRAWAL", "referenceId": 7731, "data": { "withdrawalId": "7731" },
  "requestId": null, "jobId": null, "eventId": null, "offerId": null,
  "read": false, "readAt": null, "createdAt": "2026-12-18T09:20:40Z" }
```

```json
{ "notificationId": 903, "type": "WITHDRAWAL_PAID", "category": "FINANCE",
  "title": "Withdrawal sent",
  "message": "We sent LKR 2,000.00 to your bank account. Reference: TEST. It can take 1-2 working days to appear.",
  "referenceType": "WITHDRAWAL", "referenceId": 7731, "data": {},
  "requestId": null, "jobId": null, "eventId": null, "offerId": null,
  "read": false, "readAt": null, "createdAt": "2026-12-19T05:02:11Z" }
```

```json
{ "notificationId": 904, "type": "BANK_ACCOUNT_REVIEW_UPDATED", "category": "FINANCE",
  "title": "Bank account review updated",
  "message": "Your bank account verification was updated. Open the app for details.",
  "referenceType": "PAYMENT_INSTRUMENT", "referenceId": 12, "data": { "status": "VERIFIED" },
  "requestId": null, "jobId": null, "eventId": null, "offerId": null,
  "read": false, "readAt": null, "createdAt": "2026-12-17T11:47:30Z" }
```

A user with both roles gets one row in each inbox. The same objects arrive over the WebSocket inside
`{"type":"NOTIFICATION","unreadCount":N,"notification":{…}}`.

## Live updates (WebSocket)

While the app is open, keep one WebSocket open to receive new notifications and badge changes
instantly. When the app is closed, FCM push still does the job.

| Inbox | URL | Role |
|---|---|---|
| Customer | `wss://jobhub.pentarixlabs.com/ws/customers/me/notifications` | CUSTOMER |
| Provider | `wss://jobhub.pentarixlabs.com/ws/providers/me/notifications` | SERVICE_PROVIDER |

**Auth** — the same access token as the REST API:
- Preferred: header `Authorization: Bearer <token>` on the connect request (Flutter `IOWebSocketChannel.connect(url, headers: …)`, React Native `new WebSocket(url, null, {headers})`, OkHttp).
- Only if the client cannot set headers (browser): `?access_token=<token>`. Accepted on `/ws/` paths only.
- No / invalid token → handshake fails with HTTP 401. Wrong role → 403.

**Server → app messages** (JSON text frames):

```json
{ "type": "UNREAD_COUNT", "unreadCount": 2 }
```
Sent right after connecting, and whenever rows are read or deleted (also from another device).

```json
{ "type": "NOTIFICATION", "unreadCount": 3,
  "notification": { "notificationId": 42, "type": "BOOKING_CONFIRMED", "title": "Booking confirmed",
                    "message": "…", "requestId": 118, "jobId": 305, "read": false,
                    "readAt": null, "createdAt": "2026-11-29T18:20:11Z",
                    "eventId": 9001, "offerId": null, "referenceType": "BOOKING_REQUEST",
                    "referenceId": 118, "category": "BOOKING", "data": {} } }
```
A new inbox row (same Notification object as the REST API, all fields). Insert it at the top of the list.

```json
{ "type": "PONG" }
```
Reply to an app-sent `{"type":"PING"}` (optional; the server already pings every 25 s).

**Closing and reconnecting**
- Close code `4401` = access token expired. Refresh the token (`/api/v1/auth/refresh`) and reconnect.
- Any other close or network drop: reconnect with backoff (1 s, 2 s, 4 s … max 30 s).
- After every (re)connect, the first `UNREAD_COUNT` resyncs the badge; reload the list if it is showing,
  because notifications created while disconnected are not replayed over the socket.
- Close the socket when the app goes to the background; push covers that time.
- Up to 5 sockets per user per inbox; opening a 6th closes the oldest.
- Messages are sent only after the database commit, so a notification on the socket is always in the REST list.

## Server setup: one server or many (backend)

Nothing changes for the app. Which mode the servers use is a setting:

| `NOTIFICATIONS_WS_BROADCAST` | Use when | How it works |
|---|---|---|
| `local` (default) | One jobhub server | Each server sends to the sockets connected to it. No Redis needed. |
| `redis` | Two or more servers behind a load balancer | Every server publishes each message to a Redis channel; every server subscribes and sends to its own sockets, so a phone gets the message whichever server it is connected to. |

Switching to `redis`:
1. Start Redis: `docker compose --profile scale up -d` (or use a managed Redis).
2. In every server's `.env`: `NOTIFICATIONS_WS_BROADCAST=redis`, `REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD`
   (all servers must use the same Redis and the same `NOTIFICATIONS_WS_REDIS_CHANNEL`).
3. The load balancer must pass WebSocket upgrades on `/ws/` (nginx: `proxy_http_version 1.1`,
   `Upgrade` / `Connection "upgrade"` headers, `proxy_read_timeout 120s`). Sticky sessions are not needed.

If Redis goes down, the API keeps working: servers still start, deliver to their own sockets, and re-subscribe
automatically when Redis is back (checked: first message after a Redis restart arrived in under a second).
Messages published while Redis is down are not replayed, but every notification is in the database and the app
reloads the list on reconnect.

## App flow

1. On app start / login: open the WebSocket; its first message is the badge count.
2. Open the bell: `GET …/notifications`; load more with `page`. Prepend `NOTIFICATION` messages as they arrive.
3. Tap a row: `POST …/{id}/read`, then open the booking by `requestId` / `jobId`. The socket sends the new `UNREAD_COUNT`.
4. Without a socket (backgrounded, offline): FCM push shows the alert; on resume, reconnect and reload.
