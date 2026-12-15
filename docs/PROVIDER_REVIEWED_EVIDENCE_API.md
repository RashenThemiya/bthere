# Reviewed Provider evidence revisions

Status: local implementation dated 2026-12-15. **Not deployed or verified against testing-server storage.** The user elected local work only after the staging AWS session was found expired. This is a separate lifecycle from initial v2 enrollment. Apply V017 and V018, in addition to the pending earlier migrations, before enabling this build.

## Effective information and compatibility

Documents, dynamic answers, certificates and education retain stable legacy IDs. Existing effective rows remain the read source for customer discovery, booking and tracking. A submitted replacement creates an immutable revision and, on first use, an immutable baseline. It does not change the effective row, its approval or Provider availability. Rejection changes only revision decision metadata. Approval validates the current effective hash and schema, updates the effective row and its revision pointer in one database transaction, then refreshes approvals. The revision includes `baseRevisionId`; a correction/resubmission can additionally reference its rejected `priorRevisionId`.

Existing v1 routes and request/response DTOs remain. Records that have not entered this workflow retain legacy behavior. **Once a target has revision history, legacy mutation/review of that target is blocked with 409 `EVIDENCE_REVIEW_REQUIRED`.** Approved-document deletion also retains its pre-existing 409 protection. This is an intentional protection against older clients bypassing review. Unchanged dynamic-answer no-ops remain supported. Additive initial qualification creation and unrelated v1 management are unaffected. Do not use a duplicate certificate/education POST to express replacement or renewal.

This change does not silently migrate every legacy write into a revision. Frontends must use these endpoints for reviewed replacements. Initial-enrollment endpoints continue to reject replacements of existing evidence.

## Booking and file protection

Approval is deferred with 409 `EVIDENCE_IN_USE` while the Provider has any ongoing primary/team booking. This deliberately covers all services for that Provider, rather than guessing which shared field a booking uses. Booking creation and promotion share the Provider row lock; review uses READ COMMITTED so it sees bookings committed while waiting for that lock. Customer live tracking retains existing effective data throughout the active booking. There is no new booking evidence snapshot API: approval may be retried after bookings finish. Historical revisions retain the earlier evidence and files.

Approved evidence cannot be deleted through this API. Deletion is limited to optional, unapproved certificate/education records with no historical or ongoing Provider booking references. Required qualifications, documents and answers cannot use DELETE. Removing a qualification is reviewed; it remains effective until deletion approval, and its baseline/history survives removal. These conservative restrictions avoid breaking approved services and references.

## Authentication and endpoints

All bodies use JSON except uploads. Every endpoint requires a bearer token. Provider identity is taken from that token. Provider routes require `SERVICE_PROVIDER`; reviewer routes require `SUPER_ADMIN` or `VERIFICATION_ADMIN`. Owners cannot review their own revisions. Customers, unrelated Providers and other admin roles cannot read pending revisions through these routes. Authorized reviewers can access pending data for verification.

Kinds are exact uppercase `DOCUMENT`, `ANSWER`, `CERTIFICATE`, `EDUCATION`. IDs are respectively existing documentId, dynamic-answer submissionId, certificateId and educationId. IDs are not document-type IDs or field IDs.

| Method | Endpoint | Success |
|---|---|---|
| GET | `/api/v2/providers/me/evidence/{kind}/{targetId}` | 200 History, with ETag |
| POST | `/api/v2/providers/me/evidence/{kind}/{targetId}/revisions` | 200 Revision |
| GET | `/api/v2/providers/me/evidence/revisions/{revisionId}` | 200 owned Revision |
| POST | `/api/v2/providers/me/evidence/uploads?clientFileId={stableId}` | 200 upload result |
| GET | `/api/v2/admin/provider-evidence-revisions?state=PENDING&page=0&size=20` | 200 Spring Page of revisions |
| GET | `/api/v2/admin/provider-evidence-revisions/{revisionId}` | 200 Revision |
| POST | `/api/v2/admin/provider-evidence-revisions/{revisionId}/review` | 200 Revision |

The review queue accepts PENDING, APPROVED or REJECTED, sorted by submittedAt; maximum page size is 100. Baseline snapshots are available in owner history, not the pending queue. Foreign and nonexistent owner resources return the same 404 `EVIDENCE_NOT_FOUND`.

## Read current evidence before editing

GET the target history. Before its first revision, `effectiveRevisionId` is null and `revisions` is empty. `effective` is the existing entity snapshot, using server-owned IDs/statuses and original stored key/value fields. It is not the replacement request DTO. For a document:

```json
{
  "effectiveRevisionId":null,
  "effectiveHash":"<opaque-sha256>",
  "effective":{
    "documentId":11,"serviceProviderId":42,"documentTypeId":3,
    "documentName":"Professional registration","documentNumber":"EXAMPLE-001",
    "documentUrl":"providers/25/documents/<old-uuid>.pdf",
    "issuedDate":"2025-01-01","expiryDate":"2027-01-01",
    "verificationStatus":"APPROVED","verifiedBy":7,"verifiedAt":"2025-01-02T10:00:00",
    "rejectionReason":null,"partsJson":null,"partsDefinitionJson":null,
    "createdAt":"2025-01-01T10:00:00","updatedAt":"2025-01-02T10:00:00"
  },
  "revisions":[]
}
```

The response ETag is the quoted effectiveHash. Send it unchanged as `If-Match` when submitting. Reload after 412; do not replace the hash in an old request without reviewing the new effective data. A legacy/operator write invalidates the hash; history returns no effectiveRevisionId if its stored pointer no longer matches the actual effective row. A later revision establishes a fresh baseline.

## Upload replacement proof

Upload only when the user explicitly submits a change. Use multipart field `file` and a stable, locally persisted clientFileId, 8–100 ASCII letters/digits/underscores/hyphens. New proof must come from this tracked endpoint, rather than an unrelated registration session or an untracked v1 upload. An unchanged file already referenced by the target can be reused.

Allowed: PDF, JPEG, PNG, WebP; nonempty, at most 10 MB, with matching basic signature. Signature validation is not malware scanning. Maximum outstanding RESERVED/READY uploads is 100 per Provider. Uncommitted uploads expire after 24 hours.

200:

```json
{"key":"providers/25/documents/revisions/<upload-uuid>/<upload-uuid>.pdf","url":null,"contentType":"application/pdf","size":245760}
```

The key is private, in the dedicated documents/revisions namespace. Use the existing authenticated GET `/api/v1/uploads/view-url?key=...` to view it. For this namespace, access is limited to the owner or SUPER_ADMIN/VERIFICATION_ADMIN; unrelated admin roles cannot obtain a URL. Existing legacy file-access rules retain their scope for other namespaces. No document, qualification, answer or review record is created by uploading. The object is reserved durably before the storage write. Retrying the same clientFileId/MIME/bytes returns the same key; different content returns 409 `UPLOAD_RETRY_CONFLICT`. Storage failure leaves a retryable reservation. Expired/deleted reservations return 410 `UPLOAD_EXPIRED`; use a new clientFileId.

## Submit one immutable revision

POST the target's `/revisions` endpoint with bearer, `If-Match: "<effectiveHash>"`, `Idempotency-Key: <random-UUID>` and:

```json
{
  "operation":"REPLACE",
  "payload":{
    "documentTypeId":3,"documentName":"Professional registration",
    "documentNumber":"EXAMPLE-002",
    "documentKey":"providers/25/documents/revisions/<upload-uuid>/<upload-uuid>.pdf",
    "issuedDate":"2026-01-01","expiryDate":"2028-01-01","parts":null
  },
  "priorRevisionId":null
}
```

The payload is a **full replacement** of editable fields, not a partial patch. Include optional values you intend to preserve. Unknown fields are rejected. Existing domain validation is reused: ownership, active/applicable schemas, type/choice rules, document part requirements, dates, file ownership and private-storage existence. Assignment restrictions remain enforced. New submissions/uploads require an active Provider; a deleted account cannot be promoted.

| Operation | Meaning |
|---|---|
| CORRECT | Correct metadata/value while retaining the same evidence-file set |
| REPLACE | Submit replacement values/proof for review |
| RENEW | Document/certificate needs a later expiry; education needs a later completion date; not supported for dynamic answers |
| RESUBMIT | Explicit correction after rejection; priorRevisionId is required and must be a rejected revision of the same owned target |
| DELETE | Empty object payload, only optional unapproved certificate/education with no booking references |

CORRECT/REPLACE/RENEW may also link a rejected prior revision. A pending target cannot receive a second competing revision. To correct a pending submission, it must first receive a final decision; submitted payloads cannot be edited in place.

Other payloads:

```json
{"operation":"REPLACE","payload":{"value":"New reviewed text"},"priorRevisionId":null}
```

ANSWER payload contains only `value`, typed by the existing field schema. Profile-backed fields remain edited through their profile contracts. Shared/reused fields retain their existing scope; this endpoint does not transfer ownership or override another assignment's source record.

```json
{
  "operation":"RENEW",
  "payload":{
    "name":"Professional certificate","issuingOrganization":"Example institute",
    "certificateNumber":"EXAMPLE-CERT-002","issuedDate":"2026-01-01","expiryDate":"2030-01-01",
    "documentKey":"providers/25/documents/revisions/<upload-uuid>/<upload-uuid>.pdf"
  },
  "priorRevisionId":null
}
```

Certificate name/organization max 200, number max 150; name/organization/documentKey required. Date order is validated. A CORRECT operation must include the unchanged documentKey.

```json
{
  "operation":"CORRECT",
  "payload":{
    "qualificationName":"Corrected qualification","instituteName":"Example university",
    "fieldOfStudy":"Example field","startDate":"2018-01-01","completionDate":"2022-01-01",
    "result":"Pass","documentKey":null
  },
  "priorRevisionId":null
}
```

Education qualification/institute required, max 200 each; fieldOfStudy max 200, result max 100, documentKey optional. Date order is validated. Existing configured DISABLED/REQUIRED/OPTIONAL policies still apply.

DELETE example:

```json
{"operation":"DELETE","payload":{},"priorRevisionId":null}
```

200 Revision response (same shape for submit, get and review):

```json
{
  "revisionId":"<revision-uuid>","userId":25,"providerId":42,"kind":"DOCUMENT","targetId":11,"operation":"REPLACE",
  "priorRevisionId":null,"baseRevisionId":"<baseline-or-effective-revision-uuid>",
  "payload":{
    "documentTypeId":3,"documentName":"Professional registration","documentNumber":"EXAMPLE-002",
    "documentKey":"providers/25/documents/revisions/<upload-uuid>/<upload-uuid>.pdf",
    "issuedDate":"2026-01-01","expiryDate":"2028-01-01","parts":null
  },
  "state":"PENDING","retainedState":null,"submittedAt":"2026-12-15T12:00:00.123456Z",
  "reviewedBy":null,"reviewedAt":null,"reviewNote":null
}
```

The idempotency key is scoped to the account. Persist the complete request, If-Match and key before sending. Same key/request returns the same revision, including normalized microsecond timestamps. Changing any request component with that key returns 409 `IDEMPOTENCY_CONFLICT`. If a response is lost, repeat exactly; GET revision/history also provides readback. The revision itself is the explicit change submission; there is no auto-submit based on completeness.

userId/providerId are server-owned identity fields so reviewers can identify the submitting account; clients cannot choose them. BASELINE history entries use the captured effective entity snapshot as payload, rather than the editable request DTO. Request/response object logging is redacted for change payloads, history and revision objects.

## Review

POST the review endpoint:

```json
{"status":"APPROVED","note":null}
```

or:

```json
{"status":"REJECTED","note":"Please upload legible replacement proof"}
```

Note maximum 1000 characters; rejection requires a nonblank note. Success returns the Revision with state APPROVED/REJECTED, reviewer ID and reviewedAt. Same reviewer/decision/note retry returns the same result. Conflicting final decisions return 409 `REVISION_ALREADY_REVIEWED`. A failed stale-schema, stale-effective-data or booking-hold approval leaves the revision PENDING and effective data untouched. After a stale-data failure, reject it with a reason and submit a fresh reviewed correction; after a booking hold, the same approval can be retried when bookings finish.

## Errors

Application errors use ProblemDetail with status/detail/code; HTTP validation errors retain field errors. Missing required headers/body fields return 400; missing bearer/role permission follows existing 401/403 security handling.

| HTTP | Code | Meaning |
|---|---|---|
| 400 | INVALID_IDEMPOTENCY_KEY / INVALID_UPLOAD_KEY | Invalid retry identifier |
| 400 | INVALID_EVIDENCE_PAYLOAD / INVALID_EVIDENCE_DATES | Invalid typed payload/date policy |
| 400 | INVALID_OPERATION / INVALID_RENEWAL / REPLACEMENT_REQUIRED | Operation does not match the change |
| 400 | PRIOR_REVISION_REQUIRED | Resubmission must identify its rejected parent |
| 400 | INVALID_REVIEW_STATE / REJECTION_REASON_REQUIRED | Invalid decision/queue state or missing rejection note |
| 400/409 | EVIDENCE_SCHEMA_CHANGED | Document/qualification configuration no longer permits the change |
| 400 | EVIDENCE_UPLOAD_REQUIRED / INVALID_EVIDENCE_FILE | New proof missing from tracked uploads or invalid file |
| 403 | SELF_REVIEW_FORBIDDEN | Owner cannot review own evidence |
| 404 | EVIDENCE_NOT_FOUND | Missing/foreign target or revision |
| 409 | EVIDENCE_PENDING | Target already has a pending change |
| 409 | INVALID_PRIOR_REVISION | Parent is not a rejected revision of this target |
| 409 | EVIDENCE_REVIEW_REQUIRED | Legacy write/review attempted on a v2-managed target |
| 409 | IDEMPOTENCY_CONFLICT / UPLOAD_RETRY_CONFLICT | Retry identifiers reused for different content |
| 409 | EVIDENCE_IN_USE / EVIDENCE_DELETE_PROTECTED | Booking or evidence retention protection |
| 409 | REVISION_ALREADY_REVIEWED / PROVIDER_NOT_ACTIVE | Conflicting decision or inactive/deleted Provider |
| 410 | UPLOAD_EXPIRED | Temporary upload expired/deleted |
| 412 | EVIDENCE_CHANGED | Effective row or schema differs from captured revision |
| 429 | EVIDENCE_UPLOAD_LIMIT | Too many outstanding uploads |
| 503 | EVIDENCE_RETRYABLE / EVIDENCE_UPLOAD_RETRYABLE | Concurrent update or storage outage; read back and retry |

EVIDENCE_RETRYABLE includes Retry-After: 1 and retryAfterSeconds: 1. Existing document/field/registration restriction errors may retain their existing codes or uncoded 400/409 details. Basic file-signature validation reuses REGISTRATION_INVALID. Storage HEAD/configuration failures do not imply a revision was committed; use idempotent recovery.

## Retention, deletion and cleanup

V017 adds revision/head/upload tables; it does not rewrite legacy evidence. V018 adds a durable object-deletion queue. New proof becomes COMMITTED when its revision is submitted. Every pending, rejected, baseline and approved revision counts as a file reference. Initial-enrollment cleanup now also checks revision before/payload snapshots. Expired RESERVED/READY evidence objects are collected only after ownership, state and global effective/revision reference checks; failures remain retryable.

Active-account revision history is retained; this version does not arbitrarily expire audit evidence. Deleted-account erasure is separately **disabled by default**, because this task does not establish the organization's legal retention policy. Configure `evidence.retention.enabled=true` and `evidence.retention.deleted-account-days` only after selecting that policy. The technical default is 365 days, minimum one day; it is not a legal recommendation. Cleanup intervals: evidence.cleanup-ms defaults hourly; evidence.retention.cleanup-ms defaults daily.

When enabled, after the account is DELETED for the configured interval and **no historical primary/team or linked Customer booking exists**, the worker inventories keys durably, removes effective evidence/qualifications/answers, erases revision payload/baseline content and notes, clears registration receipt JSON and pointers, and retains minimal IDs/hashes/timestamps/decision tombstones. This policy-driven erasure is the explicit exception to immutable content retention. Bookings/financial records and the deleted-account tombstone are not removed.

Erased revisions have state ERASED and preserve the original BASELINE/PENDING/APPROVED/REJECTED state in retainedState, together with reviewer/time metadata; normal revisions have retainedState null. Repeated erasure does not overwrite that original decision. Private payloads and free-text review notes are removed.

Referenced files stay private and retained. Unreferenced queued objects are deleted idempotently; corresponding upload records are removed only after successful deletion. An object referenced elsewhere is held, rather than deleted. Accounts with any retained booking are conservatively held until those booking references have been retired under a separate retention policy. This release does not add a booking-retention policy or claim that account deletion always erases legally retained history. Unsupported legacy key shapes remain queued for review instead of being deleted by an unsafe broad key matcher.

Unknown/foreign/absolute legacy proof locations block content erasure before references are removed; they require an inventory review. Relative owned keys outside the deletion matcher's supported shape remain in the durable queue. Before enabling a cloud retention policy, verify bucket versioning and noncurrent-version/backup retention: DeleteObject removes the current object or creates a delete marker, and this implementation does not purge previous S3 versions or backups. Those storage policies are not verified by local tests.

## Deployment and validation

No testing-server deployment, AWS migration, cloud storage write or IAM change was performed in this follow-up. The existing local Terraform task-role definition includes S3 GetObject/PutObject/DeleteObject and the upload bucket has public-access blocking; that is source configuration, not proof of deployed permissions. Staging AWS credentials were expired and the user requested local work only.

The final full regression run passed 1,021 tests with zero failures/errors and one Redis-dependent skip, including real local MySQL lifecycle/concurrency and Flyway checks. See [the verification record](PROVIDER_REGISTRATION_VERIFICATION.md) for exact scope, migrations, tested source/artifacts and remaining release prerequisites. Mocked storage tests are not live S3 smoke tests.
