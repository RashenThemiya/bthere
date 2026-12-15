# Provider evidence replacement and qualification management

Status: the separate reviewed lifecycle is now implemented locally in the 2026-12-15 follow-up, **not deployed**. It was not implemented by the initial-enrollment change. Use [PROVIDER_REVIEWED_EVIDENCE_API.md](PROVIDER_REVIEWED_EVIDENCE_API.md) for exact implemented endpoints, payloads, protections and limitations; this document records the original gap and compatibility context.

## Existing qualification capabilities

All routes require the provider's token and an owned assignment:

| Method | Existing path | Behavior |
|---|---|---|
| GET | `/api/v1/providers/me/services/{assignmentId}/skills` | Current selections/statuses |
| PUT | `/api/v1/providers/me/services/{assignmentId}/skills` | Full replacement; can reset skill verification |
| GET/POST | `/api/v1/providers/me/services/{assignmentId}/certificates` | List/add certificate records |
| GET/POST | `/api/v1/providers/me/services/{assignmentId}/education` | List/add education records |

V1 has no certificate/education update, delete, renewal, evidence-replacement or explicit correction/resubmit endpoint. Posting a second v1 record remains additive; it does not mean that an older record was superseded or renewed. The new v2 revision API supplies explicit CORRECT, REPLACE, RENEW, RESUBMIT and restricted reviewed DELETE operations. Authorized reviewer roles remain SUPER_ADMIN/VERIFICATION_ADMIN. V2 enrollment still uses additive qualification creation and does not silently invoke revision management.

## Legacy behavior and the separate implementation

Provider-wide documents currently have one row per provider/document type; `addDocument` replaces that row and resets its approval. Existing same-assignment answer editing also replaces the stored value/status, which can immediately change approved customer-visible information. Initial enrollment must not invoke those operations on existing records; v2 rejects those replacements and preserves the effective records.

The separate implementation adds immutable revisions/baselines and an effective pointer. Pending changes link to their owner, target, effective base, optional rejected parent and review decision. The original requirements were:

- Pending edits are visible to their provider and authorized verifiers, not customers or unrelated providers.
- Existing approved values/evidence stay effective for services and ongoing bookings until a replacement is approved.
- Approval promotes a revision atomically after a current-revision check. Rejection leaves the effective revision untouched.
- Revision ownership, reuse scope, applicable document/field schema and independent option assignments are enforced.
- Evidence renewal, correction/resubmission and supersession are explicit operations, not duplicate POST interpretation.
- Deletion must preserve referenced/approved evidence and audit history, with explicit authorization and booking-reference checks.
- Existing booking snapshots and historical evidence need reference retention before any file garbage collection.
- Qualification editing must distinguish metadata correction, replacement proof and renewal, with concurrency and idempotency rules.

Use only the paths in the implemented revision API contract. Once revision-managed, a target cannot be overwritten or reviewed through a legacy endpoint (409 EVIDENCE_REVIEW_REQUIRED). Unmanaged legacy records keep their historical behavior for compatibility; the new API does not silently reinterpret all old saves. Ongoing bookings defer promotion, approved evidence cannot be deleted, and any historical booking conservatively holds deleted-account evidence erasure. Retention policy enforcement is disabled until configured. The initial-enrollment API remains safe by rejecting replacements and is not a substitute for this separate lifecycle.
