# Help & Support / Privacy & Security API

| | |
|---|---|
| Built | 2026-12-03 |
| Deployed | **No.** Not on `https://jobhub.pentarixlabs.com` yet. These endpoints return `404` there until the next deploy. |
| Content | FAQs, support contacts and legal documents are **empty** until an admin adds them ([§6](#6-admin-endpoints-for-the-back-office)). Until then, the app gets empty lists, not errors. |
| Apps | Both the provider app and the customer app use the same endpoints. |

Every `/api/v1/me/...` endpoint:

- needs `Authorization: Bearer <access token>`;
- needs the `CUSTOMER` or `SERVICE_PROVIDER` role (any other role gets `403`);
- **takes the owner from the token.** No endpoint accepts a user id. Another user's ticket or session returns `404`.

Passwords, OTPs, refresh tokens and full IP addresses never appear in responses. Passwords are never logged.

All errors are RFC 9457 problem details with a machine-readable `code`. Field errors also have an `errors` map
(field → message):

```json
{"status": 400, "title": "Invalid request value", "detail": "Current password is incorrect",
 "code": "CURRENT_PASSWORD_INCORRECT", "errors": {"currentPassword": "Current password is incorrect"}}
```

Bean-validation failures have `"code": "VALIDATION_FAILED"`. A `429` also has `retryAfterSeconds` and the
`Retry-After` header. Branch on `code`, not on `detail`.

| Section | Endpoints |
|---|---|
| [1. Help & Support content](#1-help--support-content) | `GET /api/v1/me/help` |
| [2. Support requests](#2-support-requests) | `POST/GET /api/v1/me/support/tickets`, `GET /api/v1/me/support/tickets/{id}`, `POST .../{id}/messages`, `POST .../{id}/close` |
| [3. Privacy Policy and Terms](#3-privacy-policy-and-terms) | `GET /api/v1/legal-documents/current` (public) |
| [4. Account security](#4-account-security) | `GET /api/v1/me/security`, `POST /api/v1/me/password`, `GET /api/v1/me/sessions`, `DELETE /api/v1/me/sessions/{id}`, `POST /api/v1/me/sessions/revoke-others` |
| [5. Account deletion](#5-account-deletion) | `GET/POST/DELETE /api/v1/me/account-deletion` |
| Phone / email change | Unchanged, see [PROVIDER_PERSONAL_INFO_API.md](PROVIDER_PERSONAL_INFO_API.md) §1 |
| [7. Not supported yet](#7-not-supported-yet) | – |

---

## 1. Help & Support content

`GET /api/v1/me/help?marketId=1&lang=si`

| Query | Default | Notes |
|---|---|---|
| `marketId` | Provider: the provider's active market. Customer: none, so only content for all markets. | Unknown id → `404 MARKET_NOT_FOUND`. |
| `lang` | The market's locale language, otherwise `en` | `si`, `ta`, `en`; `si-LK` is accepted. Invalid → `400 INVALID_LANGUAGE`. |
| `audience` | `SERVICE_PROVIDER` if the user has that role, otherwise `CUSTOMER` | Only needed by an account with both roles. A role the user doesn't have → `400 AUDIENCE_NOT_ALLOWED`. |

`200`:

```json
{
  "marketId": 1,
  "audience": "SERVICE_PROVIDER",
  "language": "en",
  "requestedLanguage": "si",
  "faqs": [
    {"faqId": 12, "category": "Payouts", "question": "When are earnings paid?", "answer": "Earnings are ..."}
  ],
  "contacts": [
    {"channel": "PHONE", "label": "Provider hotline", "value": "+94112345678", "availabilityText": "Mon–Fri 8:00–18:00"},
    {"channel": "EMAIL", "label": "Email support", "value": "support@example.com", "availabilityText": null}
  ],
  "supportCategories": [
    {"code": "BOOKING", "label": "Bookings"}, {"code": "PAYMENT", "label": "Payments and refunds"},
    {"code": "PAYOUT", "label": "Earnings and withdrawals"}, {"code": "ACCOUNT", "label": "Account and profile"},
    {"code": "TECHNICAL", "label": "App problem"}, {"code": "SAFETY", "label": "Safety concern"},
    {"code": "FEEDBACK", "label": "Feedback"}, {"code": "OTHER", "label": "Something else"}
  ]
}
```

- **FAQs:** content for this market plus content for all markets, aimed at this audience or at everyone, sorted
  by the admin's order. If the requested language has no FAQs, English is returned: `language` is `en` while
  `requestedLanguage` keeps what was asked for.
- **Contacts:** channels for this market or all markets, in the requested language or with no language set.
  `channel` is one of `PHONE`, `EMAIL`, `WHATSAPP` or `WEBSITE`; `value` is the number, address or URL.
- **Categories:** `supportCategories` is fixed by the server. Use these `code`s when creating a support request.
  The labels are English; translate them in the app by `code`.

---

## 2. Support requests

### 2.1 Create

`POST /api/v1/me/support/tickets`. Optional header `Idempotency-Key` (≤ 100 characters).

```json
{"category": "PAYOUT", "subject": "Withdrawal not received", "message": "I withdrew LKR 5,000 on 1 Dec ...", "bookingId": 7012}
```

| Field | Rules |
|---|---|
| `category` | Required. One of the `supportCategories` codes (case-insensitive). Unknown → `400 INVALID_SUPPORT_CATEGORY`. |
| `subject` | Required, 3–150 characters, trimmed |
| `message` | Required, at most 4000 characters, trimmed |
| `bookingId` | Optional; the booking id the app already uses. See the ownership rule below. |

**Booking ownership.** If a `bookingId` is sent, the server checks it:

- A customer must be the booking's customer.
- A provider must be the booking's primary provider, or an active team member on it (a removed, declined or
  cancelled assignment doesn't count).
- Otherwise the request fails with `400 BOOKING_NOT_ACCESSIBLE` (`errors.bookingId`). A booking that doesn't
  exist gets the same answer, so a user can't probe other people's booking ids.

`201` returns the full ticket (§2.3) with `status: "OPEN"` and the first message.

**Duplicates.** Send a fresh `Idempotency-Key` per new request and reuse it when retrying after a timeout. A retry
with the same key returns the original ticket instead of creating a second one. Reusing a key with a different
category, subject or booking → `409 IDEMPOTENCY_KEY_REUSED`.

**Limit.** 5 new requests per account per hour; the 6th gets `429 SUPPORT_TICKET_RATE_LIMITED`.

### 2.2 List

`GET /api/v1/me/support/tickets?status=OPEN,AWAITING_USER&limit=20&cursor=...`

| Query | Rules |
|---|---|
| `status` | Optional. Comma-separated or repeated; any of `OPEN`, `IN_PROGRESS`, `AWAITING_USER`, `RESOLVED`, `CLOSED`. Default: all. Unknown → `400 INVALID_STATUS`. |
| `limit` | 1–50, default 20. Out of range → `400 INVALID_LIMIT`. |
| `cursor` | The `nextCursor` from the previous page, sent with the **same** `status` filter. Another filter → `400 CURSOR_FILTER_MISMATCH`; a damaged cursor → `400 INVALID_CURSOR`. Restart from the first page in both cases. |

Order: newest request first (by creation). A request that gets a new reply does **not** move between pages, so
paging never skips or repeats an item.

```json
{
  "items": [
    {"ticketId": 42, "reference": "SR-000042", "category": "PAYOUT", "subject": "Withdrawal not received",
     "status": "AWAITING_USER", "bookingId": 7012, "createdAt": "2026-12-03T04:30:00Z",
     "lastMessageAt": "2026-12-03T06:10:00Z", "lastMessageBy": "SUPPORT", "unreadReplies": 1}
  ],
  "nextCursor": "s1.NDJ8QVdBSVRJTkdfVVNFUixPUEVO",
  "hasMore": true
}
```

`reference` is the human-readable id to show the user. `unreadReplies` counts support replies the user hasn't
opened yet; use it for a badge.

### 2.3 Detail and replies

`GET /api/v1/me/support/tickets/{ticketId}` → `200`. Opening the detail sets `unreadReplies` back to 0.

```json
{
  "ticketId": 42, "reference": "SR-000042", "audience": "SERVICE_PROVIDER", "marketId": 1,
  "category": "PAYOUT", "subject": "Withdrawal not received", "status": "AWAITING_USER", "bookingId": 7012,
  "createdAt": "2026-12-03T04:30:00Z", "lastMessageAt": "2026-12-03T06:10:00Z",
  "resolvedAt": null, "closedAt": null, "canReply": true,
  "messages": [
    {"messageId": 90, "authorType": "USER", "body": "I withdrew LKR 5,000 on 1 Dec ...", "createdAt": "2026-12-03T04:30:00Z"},
    {"messageId": 95, "authorType": "SUPPORT", "body": "Please confirm the last 4 digits of the account.", "createdAt": "2026-12-03T06:10:00Z"}
  ]
}
```

- `authorType` is `USER` or `SUPPORT`. Support replies never reveal which agent wrote them.
- Messages are sorted oldest first, all in one response; they are not paginated.
- Another user's ticket, or an unknown id, returns `404 TICKET_NOT_FOUND`.

**Reply:** `POST /api/v1/me/support/tickets/{ticketId}/messages` with `{"message": "..."}` (1–4000 characters).
It returns `200` and the updated ticket. A reply to an `AWAITING_USER` or `RESOLVED` request sets it back to
`OPEN`. A reply to a `CLOSED` request → `409 TICKET_CLOSED`; ask the user to create a new request.

**Close:** `POST /api/v1/me/support/tickets/{ticketId}/close` → `200` and the ticket with `status: "CLOSED"`.
Closing an already closed request also returns `200`.

### 2.4 Status meanings

| Status | Meaning | `canReply` |
|---|---|---|
| `OPEN` | New, or the user has replied | yes |
| `IN_PROGRESS` | Support is working on it | yes |
| `AWAITING_USER` | Support replied and needs the user's answer | yes |
| `RESOLVED` | Support marked it solved; a user reply reopens it | yes |
| `CLOSED` | Finished; no more replies | no |

There is **no push or inbox notification** for support replies yet. Refresh the list when the screen opens or
on pull-to-refresh, and use `unreadReplies` for the badge.

---

## 3. Privacy Policy and Terms

`GET /api/v1/legal-documents/current?audience=SERVICE_PROVIDER&marketId=1&lang=en`. This endpoint is **public**:
no token is needed, so the app can show it before sign-in too.

| Query | Default | Notes |
|---|---|---|
| `type` | both | `PRIVACY_POLICY` or `TERMS_OF_SERVICE`. Invalid → `400 INVALID_TYPE`. |
| `audience` | `ALL` | The provider app sends `SERVICE_PROVIDER`; the customer app sends `CUSTOMER`. Invalid → `400 INVALID_AUDIENCE`. |
| `marketId` | none (global documents only) | Unknown → `404 MARKET_NOT_FOUND` |
| `lang` | `en` | Falls back to English when the language has no version |

`200`:

```json
{
  "documents": [
    {"documentId": 3, "type": "PRIVACY_POLICY", "audience": "ALL", "marketId": null, "language": "en",
     "version": "2026-11", "title": "CareHub Privacy Policy", "url": "https://example.com/privacy",
     "content": "Full text or null", "effectiveDate": "2026-11-15", "publishedAt": "2026-11-10T05:00:00Z"},
    {"documentId": 5, "type": "TERMS_OF_SERVICE", "audience": "SERVICE_PROVIDER", "marketId": 1, "language": "en",
     "version": "3.0", "title": "Provider Terms", "url": null, "content": "Full text ...",
     "effectiveDate": "2026-12-01", "publishedAt": "2026-11-28T05:00:00Z"}
  ]
}
```

- **Which version you get:** one document per type, the version in effect today in the market's time zone (UTC
  when there is no market).
- **Preference order:** the requested language first, then a market-specific version, then an audience-specific
  version, then the latest `effectiveDate`.
- **Content:** each version has a `url`, `content` (plain text or Markdown, as the admin entered it), or both.
  Show `content` in the app when present; otherwise open `url`.
- **Missing type:** a type with no published version in effect is left out, so `documents` may be empty.
- **Versions:** a published version never changes. A newer version is a new `documentId` and `version`.
  Versions scheduled for the future are not returned.

---

## 4. Account security

### 4.1 Overview

`GET /api/v1/me/security` → `200`

```json
{
  "userId": 31, "username": "nimal-4567", "email": "nimal@example.com", "emailVerified": true,
  "phoneNumber": "+94771234567", "phoneVerified": true, "hasPassword": true,
  "loginMethods": ["PASSWORD", "PHONE_OTP", "GOOGLE"],
  "passwordChangedAt": "2026-12-03T05:00:00Z", "lastLoginAt": "2026-12-03T04:00:00Z",
  "activeSessions": 2, "accountDeletionStatus": "NONE"
}
```

- `PASSWORD`: the account has a password (sign in with username or email).
- `PHONE_OTP`: the account has a phone number for SMS sign-in.
- `GOOGLE`: a Google account is linked.
- `passwordChangedAt` is `null` if the password was never changed through §4.2.
- `accountDeletionStatus` is `NONE`, `PENDING` or `CANCELLED` (see §5).

Change or verify the phone or email with the existing verified flow
([PROVIDER_PERSONAL_INFO_API.md](PROVIDER_PERSONAL_INFO_API.md) §1; customers use
`/api/v1/customers/me/contacts/...`). There is no second endpoint for it.

### 4.2 Change password

`POST /api/v1/me/password`

```json
{"currentPassword": "••••••••", "newPassword": "••••••••••", "signOutOtherSessions": true}
```

`200`:

```json
{"passwordChangedAt": "2026-12-03T05:00:00Z", "otherSessionsRevoked": 1}
```

- `newPassword`: 10–72 characters, and different from the current one.
- `signOutOtherSessions` defaults to `true`. Every other device is signed out immediately (§4.4), and the device
  making the call stays signed in with its current tokens.
- Only for accounts with a password (`hasPassword: true`). Hide the option when `hasPassword` is `false`.

| Status | `code` | `errors` key | When |
|---|---|---|---|
| `400` | `VALIDATION_FAILED` | `currentPassword`, `newPassword` | Missing, or new password not 10–72 characters |
| `400` | `CURRENT_PASSWORD_REQUIRED` | `currentPassword` | Empty current password |
| `400` | `CURRENT_PASSWORD_INCORRECT` | `currentPassword` | Wrong current password (counted, see below) |
| `400` | `PASSWORD_UNCHANGED` | `newPassword` | New password equals the current one |
| `409` | `PASSWORD_NOT_SET` | – | Phone-OTP or Google account without a password |
| `429` | `REAUTH_RATE_LIMITED` | – | 5 wrong current passwords in 15 minutes. The count is shared with account deletion. Use `retryAfterSeconds`. |

### 4.3 Sessions

`GET /api/v1/me/sessions` → `200`

```json
{
  "sessions": [
    {"sessionId": 210, "current": true, "deviceName": null, "platform": null,
     "userAgent": "okhttp/4.12.0", "ipAddress": "203.0.113.x",
     "signedInAt": "2026-12-01T03:00:00Z", "lastActiveAt": "2026-12-03T04:55:00Z", "expiresAt": "2026-12-31T03:00:00Z"},
    {"sessionId": 198, "current": false, "deviceName": null, "platform": null,
     "userAgent": "Mozilla/5.0 ...", "ipAddress": "198.51.100.x",
     "signedInAt": "2026-11-20T09:00:00Z", "lastActiveAt": "2026-11-29T10:00:00Z", "expiresAt": "2026-12-29T10:00:00Z"}
  ],
  "currentSessionKnown": true
}
```

- **What's listed:** active sessions (signed in, not signed out, not expired). The current one comes first,
  then the most recently active.
- **Fields:** `ipAddress` is masked. `lastActiveAt` is the last sign-in or token refresh, so it is accurate to
  within the 15-minute access-token lifetime. `deviceName` and `platform` are usually `null` today: sessions
  aren't linked to push devices yet. Show `userAgent` as a fallback.

**Sign out one device:** `DELETE /api/v1/me/sessions/{sessionId}` → `204`.

**Sign out all other devices:** `POST /api/v1/me/sessions/revoke-others` → `200 {"revoked": 2}`.

| Status | `code` | When |
|---|---|---|
| `404` | `SESSION_NOT_FOUND` | Unknown, already ended, expired, or another user's session |
| `409` | `CANNOT_REVOKE_CURRENT_SESSION` | The id is this device's session. Use `POST /api/v1/auth/logout` to sign out here. |
| `409` | `CURRENT_SESSION_UNKNOWN` | The access token is from before this release (see §4.4). Call `/auth/refresh`, then retry. |

### 4.4 What changed in tokens

- **Session id in the token.** Access tokens now carry the session id. When a session is signed out (`DELETE`
  above, `revoke-others`, a password change, `/auth/logout`, `/auth/logout-all` or account deletion), its access
  token stops working **immediately**: the next request gets `401`. Before, it stayed valid for up to 15 minutes.
  Treat that `401` as "signed out on this device".
- **Older tokens.** Access tokens issued before this release have no session id. They keep working until they
  expire (at most 15 minutes), but they can't use the session endpoints (`CURRENT_SESSION_UNKNOWN`). The next
  `/auth/refresh` returns a token that can.
- **Refresh tokens** are unchanged.

---

## 5. Account deletion

### 5.1 Flow

1. `GET /api/v1/me/account-deletion` shows whether deletion is possible now, and what blocks it.
2. `POST /api/v1/me/account-deletion` requests deletion. Status becomes `PENDING` with `scheduledFor` =
   now + **7 days**.
3. During those 7 days the account keeps working, and the user can cancel with `DELETE /api/v1/me/account-deletion`.
   - A **provider** is set to `UNAVAILABLE` at once and can't change availability (`409 ACCOUNT_DELETION_PENDING`
     from `PUT /providers/me/profile/availability`), so they get no new bookings.
   - After cancelling, the provider sets availability back themselves. It is not restored automatically.
4. After `scheduledFor`, the server completes the deletion automatically within about an hour, but only if
   nothing blocks it at that moment. If something does, the request stays `PENDING` and is checked again every
   hour until it can complete or the user cancels.
5. When the deletion completes, every session is signed out, sign-in stops working, and the account can't be
   restored.

### 5.2 Status

`GET /api/v1/me/account-deletion` → `200`

```json
{
  "status": "PENDING", "requestId": 4, "requestedAt": "2026-12-03T05:00:00Z",
  "scheduledFor": "2026-12-10T05:00:00Z", "cancelledAt": null,
  "waitingPeriodDays": 7, "canRequest": false, "blockers": []
}
```

- `status`:
  - `NONE`: never requested.
  - `PENDING`: waiting.
  - `CANCELLED`: the last request was cancelled, and a new one can be made.
- `blockers` is always checked live.
- `canRequest` is `true` only when the status is not `PENDING` and `blockers` is empty.
- If a `PENDING` request has `scheduledFor` in the past and `blockers` is not empty, the deletion is waiting for
  those blockers. Show them to the user.

| Blocker `code` | Clears when |
|---|---|
| `ACTIVE_BOOKINGS` | Every booking where the user is the customer, primary provider or active team member is completed, cancelled, rejected or expired |
| `OPEN_BOOKING_REQUESTS` | The user's open booking requests are finished |
| `WALLET_BALANCE` | No real-money wallet holds an available, pending or reserved balance (test wallets with mock funds are ignored) |
| `PENDING_PAYMENTS` | No top-up or withdrawal is still pending |
| `OPEN_NO_SHOW_CLAIMS` | No no-show complaint involving the user is awaiting a decision |
| `OUTSTANDING_PENALTIES` | The provider has no unpaid penalty |

Each blocker looks like `{"code": "ACTIVE_BOOKINGS", "count": 2, "message": "Finish or cancel your active bookings"}`.

### 5.3 Request

`POST /api/v1/me/account-deletion`

```json
{"reason": "I no longer need the app", "currentPassword": "••••••••"}
```

- `reason`: optional, at most 500 characters. It is deleted when the deletion completes.
- `currentPassword`: **required** for accounts with a password (`hasPassword`). Phone-OTP and Google accounts
  don't send it, so the app should ask them for an explicit confirmation.

`201` returns the status body (§5.2) with `status: "PENDING"`.

| Status | `code` | When |
|---|---|---|
| `400` | `CURRENT_PASSWORD_REQUIRED` / `CURRENT_PASSWORD_INCORRECT` | Password accounts; `errors.currentPassword` is included |
| `409` | `ACCOUNT_DELETION_ALREADY_REQUESTED` | A request is already `PENDING` |
| `409` | `ACCOUNT_DELETION_BLOCKED` | Something blocks deletion; the body has `"blockers": [...]` as in §5.2 |
| `429` | `REAUTH_RATE_LIMITED` | Too many wrong passwords (shared with §4.2) |

### 5.4 Cancel

`DELETE /api/v1/me/account-deletion` → `200` with `status: "CANCELLED"`. If nothing is pending →
`409 ACCOUNT_DELETION_NOT_PENDING`.

### 5.5 What deletion removes and keeps

**Removed or anonymised:**

- the account's username (replaced), email, phone number and password;
- all sign-in links (Google, phone), every session, push devices and pending verification codes;
- customer and provider profile names (set to "Deleted User"), NIC or passport number, date of birth, gender,
  photo, bio and the customer address;
- the provider's personal address;
- saved payment methods and the encrypted bank account details.

**Kept for legal, financial and safety retention** (no longer linked to a name, email or phone):

- bookings and their addresses;
- payments, wallet ledger and withdrawal history;
- ratings, chat messages, support requests, no-show complaints and penalties;
- care recipient (patient) records attached to bookings;
- uploaded verification documents, which the back office handles separately.

---

## 6. Admin endpoints for the back office

These are not for the mobile apps, but the content in §1 and §3 comes from them.

**Support desk** (`SUPER_ADMIN`, `ADMIN`, `SUPPORT_ADMIN`), base `/api/v1/admin/support`:

- `GET /tickets?status=&audience=&marketId=&userId=&page=&size=`: list support requests.
- `GET /tickets/{id}`: a request with all its messages.
- `POST /tickets/{id}/replies` with `{"message": "...", "status": "AWAITING_USER|IN_PROGRESS|RESOLVED"}`. The
  status defaults to `AWAITING_USER`. A reply to a closed request → `409 TICKET_CLOSED`.
- `PUT /tickets/{id}/status` with `{"status": "..."}`.
- FAQs: `GET/POST /faqs`, `PUT/DELETE /faqs/{id}`. Fields: `marketId` (null = all markets), `language`,
  `audience` (`ALL`, `CUSTOMER` or `SERVICE_PROVIDER`), `category`, `question`, `answer`, `sortOrder`, `status`
  (`ACTIVE` or `HIDDEN`).
- Contacts: `GET/POST /contacts`, `PUT/DELETE /contacts/{id}`. Fields: `marketId`, `language` (empty = every
  language), `audience`, `channel`, `label`, `value`, `availabilityText`, `sortOrder`, `status`.

**Legal documents** (`SUPER_ADMIN`, `ADMIN`), base `/api/v1/admin/legal-documents`:

- `GET /` and `GET /{id}`: list or read versions.
- `POST /`: creates a `DRAFT`. Fields: `type`, `audience`, `marketId`, `language`, `version`, `title`,
  `url` (`https://` only) and/or `content`, `effectiveDate`.
- `PUT /{id}`: edits a draft. A published version → `409 LEGAL_DOCUMENT_NOT_EDITABLE`.
- `POST /{id}/publish`: the version can no longer be edited, and it takes effect on `effectiveDate`.
- `POST /{id}/archive`: withdraws the version.
- Other errors: `LEGAL_CONTENT_REQUIRED`, `LEGAL_DOCUMENT_VERSION_EXISTS`, `LEGAL_DOCUMENT_NOT_DRAFT`.

---

## 7. Not supported yet

Keep these disabled in the app:

- Attachments on support requests.
- Push, inbox or email notification when support replies (the app has to poll; see §2.4).
- Live chat with support.
- Setting a first password on a phone-OTP or Google account, and "forgot password" reset.
- Two-factor authentication.
- Recording that a user accepted a specific Terms or Privacy version, and announcing versions that take effect
  in the future.
- Device names on sessions (sessions aren't linked to push devices yet).
- Data export ("download my data").
- Restoring an account after deletion has completed.
- Self-service deletion of admin accounts.
