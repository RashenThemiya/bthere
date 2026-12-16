# Provider notification API

Status: deployed and live-tested on https://jobhub.pentarixlabs.com, 2026-12-16. See PROVIDER_NOTIFICATION_VERIFICATION.md for provenance and limits. Push is disabled.

Bearer authentication is required. Provider inbox routes require SERVICE_PROVIDER. Customers use the same contract under `/api/v1/customers/me/notifications`; their inbox is separate, including for dual-role users.

| Method | Provider path | Result |
|---|---|---|
| GET | `/api/v1/providers/me/notifications` | 200 Spring Page of notification objects |
| GET | `/api/v1/providers/me/notifications/unread-count` | 200 `{"unreadCount":2}` |
| GET | `/api/v1/providers/me/notifications/{notificationId}` | 200 owned notification |
| POST | `/api/v1/providers/me/notifications/{notificationId}/read` | 200 notification; repeated calls preserve readAt |
| POST | `/api/v1/providers/me/notifications/read-all` | 200 `{"updated":2,"unreadCount":0}` |
| DELETE | `/api/v1/providers/me/notifications/{notificationId}` | 204 empty; ownership enforced |

List query: `unreadOnly=false`, `page=0`, `size=20`, optional `category` and exact `type`. Page is clamped to zero minimum; size to 1?50. Order is notification ID descending. Categories: BOOKING, SERVICE, VERIFICATION, FINANCE, ACCOUNT, SUPPORT, CHAT, GENERAL. An invalid category returns 400 INVALID_NOTIFICATION_CATEGORY. Missing/foreign notifications return 404 NOTIFICATION_NOT_FOUND. Security 401/403 responses follow existing security handling. These GETs do not mark records read. Read/delete requests have no body. Deleting an inbox row does not delete its underlying business record.

Synthetic notification object (IDs and timestamps are examples, not deployed evidence):

```json
{"notificationId":100,"type":"SERVICE_APPLICATION_SUBMITTED","title":"Application submitted","message":"Your service application was submitted. Open the app for its status.","requestId":null,"jobId":null,"read":false,"readAt":null,"createdAt":"2026-12-16T12:00:00Z","eventId":null,"offerId":null,"referenceType":"SERVICE_ASSIGNMENT","referenceId":49,"category":"SERVICE","data":{"assignmentId":"49","optionIds":"[1,2]"}}
```

`data` is a string-to-string map: optionIds is serialized JSON text, not an array. Reference IDs are nullable; route only when the necessary identifiers are present, then fetch the current authenticated resource. An old notification is historical information, not authority to perform an action. The original nine notification fields remain; new metadata is additive.

## Live synchronization

Connect `wss://<host>/ws/providers/me/notifications` with `Authorization: Bearer <accessToken>`. Customer path is `/ws/customers/me/notifications`. Prefer the header; query access_token is legacy compatibility and can leak through URL logs. On connect: `{"type":"UNREAD_COUNT","unreadCount":2}`. New committed row: `{"type":"NOTIFICATION","notification":<object>,"unreadCount":3}`. Reads/deletes broadcast UNREAD_COUNT. Send `{"type":"PING"}` for `{"type":"PONG"}`. The server also sends protocol pings every 25 seconds.

Limits: five sockets per user/inbox per application instance; inbound frames max 1024 bytes and 60 messages/minute; token expiry closes with 4401. Reconnect after refreshing authentication. There is no durable socket replay or ordering guarantee. Reconcile REST on startup, reconnect and app foreground; deduplicate by notificationId. A bounded executor can discard older queued socket frames under load. Multi-instance deployments must configure the existing Redis broadcaster; local broadcast only covers one instance.

## Events and preferences

Persistent inbox creation happens in the business transaction. Push/socket delivery follows commit and cannot undo the business action. General events cover explicit service submission, service/document/answer/skill/certificate/education review, reviewed revisions, bank review, wallet changes, withdrawal states, penalties, account restrictions/security and support changes. Chat uses the existing coalesced booking event stream when available; legacy job-only chats use general notices. Existing visible booking events remain in the inbox; silent booking lifecycle events do not become user-facing rows.

Review state is read from the referenced resource; generic notices intentionally omit review notes, banking amounts, evidence values and chat content. This change does not invent missing correction-request, rescheduling, campaign or MFA operations. Such future domain operations require explicit hooks before notifications can be claimed for them.

GET/PUT `/api/v1/me/notification-preferences`, bearer, 200:

```json
{"transactionalPush":true,"marketingPush":false}
```

Both booleans are required on PUT. Defaults are true/false. Turning transactionalPush off suppresses general push except mandatory ACCOUNT security/restriction notices; it does not remove inbox rows or stop existing booking offer delivery. Marketing preference is stored; no campaign sender is introduced. Sound/vibration and OS permission are controlled on the device.

Retention defaults to 90 days (NOTIFICATION_RETENTION_DAYS, minimum 30 when enabled; nonpositive disables). Cleanup runs hourly in bounded batches. Minimal deduplication receipts survive dismissal and are retained at least 180 days. Account deletion removes inbox, preference and deduplication records; referenced business evidence follows its separate retention policy.

## Supported type catalog

This is the source catalog for this local version. Visibility depends on recipient audience and whether the corresponding business transition actually occurs.

- Provider booking/chat inbox: `CHAT_MESSAGE_FROM_CUSTOMER`, `CHAT_MESSAGE_FROM_PROVIDER`, `BOOKING_OFFER`, `OFFER_EXPIRED`, `PAYMENT_METHOD_CHANGED`, `PAYMENT_FAILED`, `BOOKING_CONFIRMED`, `BOOKING_COMPLETED`, `BOOKING_CANCELLED_BY_CUSTOMER`, `PROVIDER_BOOKING_AUTO_CANCELLED`, `NO_SHOW_CUSTOMER_RESPONDED`, `NO_SHOW_CLAIM_APPROVED`, `NO_SHOW_CLAIM_REJECTED`.
- Customer booking/chat inbox: `CHAT_MESSAGE_FROM_PROVIDER`, `PROVIDER_ACCEPTED`, `BOOKING_CONFIRMED`, `PROVIDER_EN_ROUTE`, `PROVIDER_ARRIVED`, `BOOKING_STARTED`, `COMPLETION_REQUESTED`, `BOOKING_COMPLETED`, `BOOKING_CODE_REPLACED`, `PAYMENT_FAILED`, `PAYMENT_DEADLINE_EXTENDED`, `PAYMENT_REVIEW_REQUIRED`, `DUPLICATE_PAYMENT_REVIEW`, `BOOKING_PAYMENT_REVIEW`, `BOOKING_PAYMENT_FAILED`, `BOOKING_CANCELLED`, `BOOKING_AUTO_CANCELLED`, `BOOKING_UNMATCHED`, `BOOKING_EXPIRED`, `NO_SHOW_REPORTED`, `NO_SHOW_RESOLVED`.
- General inbox: `SERVICE_APPLICATION_SUBMITTED`, `SERVICE_REVIEW_UPDATED`, `DOCUMENT_REVIEW_UPDATED`, `EVIDENCE_REVIEW_UPDATED`, `CERTIFICATE_REVIEW_UPDATED`, `EDUCATION_REVIEW_UPDATED`, `SKILL_REVIEW_UPDATED`, `BANK_ACCOUNT_REVIEW_UPDATED`, `WALLET_UPDATED`, `PENALTY_UPDATED`, `WITHDRAWAL_REQUESTED`, `WITHDRAWAL_PAID`, `WITHDRAWAL_REJECTED`, `ACCOUNT_RESTRICTION_UPDATED`, `SUPPORT_TICKET_UPDATED`, `SECURITY_UPDATED`, `CHAT_MESSAGE_FROM_CUSTOMER`, `CHAT_MESSAGE_FROM_PROVIDER`, `QA_TEST`.

General eventId is null; notificationId is its inbox identity. Booking eventId is separate and stable across delivery attempts. No universal priority/expiry fields are added to the inbox DTO; booking expiry is in the booking push/event API, not inferred from createdAt. General push language is currently fixed English; no server locale negotiation or translation-key contract is implemented. Clients can localize recognized types and use generic fallback for unknown types.

Category examples below are metadata fragments applied to the complete notification object above, not evidence of deployed records:

```json
[
 {"category":"BOOKING","type":"BOOKING_OFFER","eventId":20,"requestId":30,"offerId":40},
 {"category":"SERVICE","type":"SERVICE_REVIEW_UPDATED","referenceType":"SERVICE_ASSIGNMENT","referenceId":49},
 {"category":"VERIFICATION","type":"EVIDENCE_REVIEW_UPDATED","data":{"revisionId":"100","status":"REJECTED"}},
 {"category":"FINANCE","type":"WALLET_UPDATED","data":{"transactionId":"200"}},
 {"category":"ACCOUNT","type":"SECURITY_UPDATED","referenceType":"USER","referenceId":25},
 {"category":"SUPPORT","type":"SUPPORT_TICKET_UPDATED","data":{"ticketId":"300","status":"OPEN"}},
 {"category":"CHAT","type":"CHAT_MESSAGE_FROM_CUSTOMER","requestId":30},
 {"category":"GENERAL","type":"QA_TEST","data":{}}
]
```

Typical ownership error uses application/problem+json:

```json
{"type":"about:blank","title":"Not Found","status":404,"detail":"Notification not found","code":"NOTIFICATION_NOT_FOUND"}
```

Problem titles/instance decoration follow the shared exception handler; clients should use HTTP status and code. List responses use the existing Spring Page shape: content (array of the object above), totalElements, totalPages, number, size, numberOfElements, first, last, empty, pageable and sort metadata. Do not depend on framework-specific nested sort decoration for navigation.

The deployed Nginx /ws/ route was repaired and live native-client handshakes/events passed. Global CORS still restricts browser Origin headers; native mobile clients can omit Origin. Do not send an arbitrary Origin or relax server security in the frontend.
