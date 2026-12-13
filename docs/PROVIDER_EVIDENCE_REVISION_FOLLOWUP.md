# Provider evidence replacement and qualification management

Status: follow-up design, **not implemented by the v2 initial-enrollment change**. Existing management contracts remain unchanged. This document must not be used as an API specification for new endpoints.

## Existing qualification capabilities

All routes require the provider's token and an owned assignment:

| Method | Existing path | Behavior |
|---|---|---|
| GET | `/api/v1/providers/me/services/{assignmentId}/skills` | Current selections/statuses |
| PUT | `/api/v1/providers/me/services/{assignmentId}/skills` | Full replacement; can reset skill verification |
| GET/POST | `/api/v1/providers/me/services/{assignmentId}/certificates` | List/add certificate records |
| GET/POST | `/api/v1/providers/me/services/{assignmentId}/education` | List/add education records |

No provider certificate/education update, delete, renewal, evidence-replacement or explicit correction/resubmit endpoint was found. Posting a second record is additive; it does not mean that an older record was superseded, and it does not create a formal renewal/history relationship. Authorized reviewers retain their existing review routes and permissions. V2 enrollment uses additive qualification creation and does not silently change this lifecycle.

## Remaining revision work

Provider-wide documents currently have one row per provider/document type; `addDocument` replaces that row and resets its approval. Existing same-assignment answer editing also replaces the stored value/status, which can immediately change approved customer-visible information. Initial enrollment must not invoke those operations on existing records; v2 rejects those replacements and preserves the effective records.

A complete reviewed replacement lifecycle needs immutable revisions and a separate effective-approved pointer, with the pending revision linked to its submission, owner, prior revision and review decision. Required behavior for that separate implementation:

- Pending edits are visible to their provider and authorized verifiers, not customers or unrelated providers.
- Existing approved values/evidence stay effective for services and ongoing bookings until a replacement is approved.
- Approval promotes a revision atomically after a current-revision check. Rejection leaves the effective revision untouched.
- Revision ownership, reuse scope, applicable document/field schema and independent option assignments are enforced.
- Evidence renewal, correction/resubmission and supersession are explicit operations, not duplicate POST interpretation.
- Deletion must preserve referenced/approved evidence and audit history, with explicit authorization and booking-reference checks.
- Existing booking snapshots and historical evidence need reference retention before any file garbage collection.
- Qualification editing must distinguish metadata correction, replacement proof and renewal, with concurrency and idempotency rules.

Do not invent frontend paths for these operations. Exact schemas/routes require this separate implementation and its approval/history/booking regression tests. The initial-enrollment API is safe by rejecting unsupported replacements; it does not solve the pre-existing management editing issue.
