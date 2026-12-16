# Live Provider registration and evidence verification

Date: 2026-12-16, Asia/Colombo. Target: **https://jobhub.pentarixlabs.com**. These are authenticated live HTTP results after the [schema repair](PROVIDER_REGISTRATION_SCHEMA_REPAIR.md), not results from the separate staging environment.

**The reported session-create 500 is resolved for the tested workflow.** Admin-created synthetic Provider credentials were used for normal login; no JWT was forged and no existing user's password or roles were changed. The complete initial service-registration path succeeded, including real private object uploads, final atomic multi-option submission and receipt recovery.

The user explicitly authorized creating test accounts and running these mutation tests. Earlier read-only verification limitations are historical. This is not a claim that every production feature or every review operation has been exhaustively tested.

## Authentication and fixture scope

SUPER_ADMIN login succeeded. `POST /api/v1/admin/users` supports `SERVICE_PROVIDER` and `CUSTOMER`; it returned 201 for the dedicated test Provider and two authorization fixtures. This corrects the earlier assumption that a Provider test identity could not be provisioned through the admin API. The main test user was 45, Provider 25; authorization fixtures were users 46 and 47. No real phone number, identity document or qualification was used. Test evidence was a small synthetic PNG with explicit QA metadata; document/qualification names said not to approve it.

This tests **admin-provisioned Provider authentication and service enrollment**, not SMS delivery, OTP registration, initial-password setup or new-account phone onboarding. Test Providers remained OFFLINE. All three synthetic accounts were SUSPENDED at completion, revoking their tracked sessions. A subsequent request using the main Provider's bearer returned 401. The current test admin session was logged out (204); other admin sessions were not revoked. Test records and referenced proof remain for audit; no retention protections were bypassed to delete them. Local test secrets are Windows-DPAPI encrypted under ignored `target/`, not included in these reports.

## Initial registration results

Base: `/api/v2/providers/me/service-registration-submissions`.

| Operation | Actual result |
|---|---|
| Provider password login | 200, role SERVICE_PROVIDER |
| Initial Provider profile PUT | 200, OFFLINE |
| POST base, service 1/options 1 and 2 | 200 OPEN session |
| Same Idempotency-Key and same selection | 200, same submissionId |
| GET `/by-key` before submit | 200, same session |
| Same key with a different selection | 409 `IDEMPOTENCY_CONFLICT` |
| Five synthetic registration uploads | 200 each, image/png, 256 bytes each |
| Retry same clientFileId/content | 200, same uploadId and key |
| Submit missing a required issued date | 400 `REGISTRATION_INVALID`, document-specific error |
| Submit missing option 2's required document type 5 | 400 `REGISTRATION_NOT_READY`, `option[2].DOCUMENTS.documentTypes[5]: MISSING` |
| Read service assignments/documents after failed transaction | Both 200 with empty lists; no partial registration persisted |
| Valid final POST `/{submissionId}/submit` | 200 SUBMITTED, setupComplete true, verificationStatus PENDING |
| Repeat identical final submit | 200, identical receipt |
| GET session and GET `/by-key` after commit | 200, receipt matches original |
| Change payload after committed submit | 409 `IDEMPOTENCY_CONFLICT` |

Actual sanitized receipt projection:

```json
{
  "submissionId": "dd5419f8-1f2e-4231-bcc8-6b647cd1981b",
  "submissionState": "SUBMITTED",
  "assignmentId": 49,
  "optionIds": [1, 2],
  "providerOptionIds": [106, 107],
  "setupComplete": true,
  "verificationStatus": "PENDING"
}
```

This is a projection of the actual response; `submittedAt` and `completion` are omitted here. The JSON artifact includes the captured timestamp and response metadata. HTTP create success is **200**, not 201.

## Independent option schedules

The single successful final request used `optionSchedules` for both options, with common `registration.availability: null` and `unavailableDates: []`. Authenticated GET `/api/v1/providers/me/services/49/options/{optionId}/availability` returned 200 with:

| Option | Day | Start | End |
|---|---|---|---|
| 1 | MONDAY | 09:00:00 | 12:00:00 |
| 2 | TUESDAY | 14:00:00 | 17:00:00 |

Both schedules therefore persisted independently in one atomic application submission. The missing-requirement test above exercised rollback before the valid commit. Live simultaneous first-commit concurrency was not exercised.

## Qualification enrollment

A second application used service 4/option 7 with its actual required skills/answers, an optional certificate and optional education record. Existing provider-wide documents were reused by omission, with no replacement. A missing-skills attempt returned 400 `REGISTRATION_NOT_READY`; the corrected application returned 200 SUBMITTED/PENDING. Receipt: submission `3eabf07f-d280-44a8-a5c9-adfac45edd39`, assignment 51, option 7. Certificate 4, education 2 and reviewed answer 75 were created through the application, not inserted directly into the database.

## Reviewed evidence results

GET `/api/v2/providers/me/evidence/{kind}/{targetId}` returned 200 for every kind. Before the first revision, effectiveRevisionId was null and revisions was empty. Submission of a revision established a baseline and a pending revision; rejecting it preserved the baseline pointer and effective hash. Actual quoted ETags:

| Kind | Actual test target ID | ETag |
|---|---|---|
| DOCUMENT | 52 | `"e7d928181c1cae8306ca70efe1b3e0cdb32a647fbd46d33a7e0bacb166f2c59e"` |
| ANSWER | 75 | `"4dfc6fcdfd7200b678e7cfa773e742af30e82e5be156cde5dc7755319d5793a7"` |
| CERTIFICATE | 4 | `"45593d841e5c34d85e655844477b9243a92df941f67d970a23f99cf4350704a2"` |
| EDUCATION | 2 | `"f57400e0b33d5ea329aaecd56e3f48fa5ddb06e9b1e4325fd8726d81fe2c6eab"` |

The [sanitized JSON results](PROVIDER_LIVE_REGISTRATION_TEST_RESULTS.json) include response Content-Type/Date/ETag headers, effectiveRevisionId, effectiveHash and the actual revision metadata. Evidence values, notes, file references and signed URLs are omitted. All tested effective baselines were unapproved/PENDING; this is not live proof of replacement preservation for previously approved production evidence.

Verified operations:

- CORRECT submission/readback/rejection for DOCUMENT, ANSWER, CERTIFICATE and EDUCATION: all 200. Pending and rejected states preserved each effective hash.
- Repeating the document correction with the same key returned the same revisionId.
- GET `/api/v2/providers/me/evidence/revisions/{revisionId}` returned 200 for owned corrections in all four kinds.
- Stale If-Match on ANSWER/CERTIFICATE/EDUCATION returned 412 `EVIDENCE_CHANGED`.
- Document RESUBMIT referencing a rejected revision returned 200; a subsequent rejection retained effective data.
- Document REPLACE using a new tracked revision upload returned 200; rejection retained effective data.
- Certificate and education RENEW requests returned 200; rejection retained the original expiry/completion date through an unchanged effective hash.
- Optional unapproved certificate/education DELETE **requests** returned 200 and were rejected through review. Existing records remained effective. This does not claim successful deletion approval.
- V1 document replacement against revision-managed evidence returned 409 `EVIDENCE_REVIEW_REQUIRED`.

All synthetic revisions were rejected at completion. No fake identity or qualification was approved. Approval/promotion and active-booking holds were not exercised live.

## Private storage and authorization

Both registration and revision upload namespaces were exercised with real object storage. Owner GET `/api/v1/uploads/view-url` returned 200; following the signed URL returned 200 with bytes equal to the uploaded synthetic image. The same object URL without its signature returned 403 in both namespaces. No private key or signed URL appears in this report.

| Actor / request | Result |
|---|---|
| Foreign Provider GET session/by-key | 404 `SUBMISSION_NOT_FOUND` |
| Foreign Provider GET evidence history/revision | 404 `EVIDENCE_NOT_FOUND` |
| Customer GET Provider session/by-key/history/revision | 403 |
| Foreign Provider or Customer GET private view URL, either namespace | **400**, detail `You cannot access this file`; no signed URL returned |

Frontend must handle the deployed private-file denial as 400; assuming every ownership denial is 403 would be incorrect. The observed statuses otherwise match the exercised contracts. No broad certification of every contract field or service catalog is implied.

## Release limitations

The missing-table problem was repaired manually after a verified database dump. **Flyway is still disabled and this host has no Flyway migration history.** Do not state that Flyway applied migrations through V018 here. Existing running-image identifiers and remediation details are in the schema repair report; exact source-commit provenance remains unverified for this legacy `latest` image.

Aggregate health had returned 503 DOWN while readiness returned 200 UP. Server logs also showed Redis connection refusal at localhost:6379; Redis/aggregate health was not changed as part of registration testing. The post-test bounded Docker log read showed no registration/SQL missing-table exceptions.

Unverified live: SMS/OTP flows, approval/promotion, protection during real active bookings, multi-instance concurrency, expiry and cleanup, retention/erasure, public discovery and actual booking/payment flows. The existing local regression results support those features only to their documented extent. Frontend can now reproduce the tested registration path against this host; broader production readiness is not established by these checks.
