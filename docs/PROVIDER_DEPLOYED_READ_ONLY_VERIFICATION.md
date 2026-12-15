# Provider frontend deployed compatibility verification

Target: https://jobhub.pentarixlabs.com. Checked on 2026-12-16 Asia/Colombo (response timestamps: 2026-12-15 20:33:58–20:34:20 GMT).

**Result: authenticated deployed compatibility remains unverified. Do not use this report as evidence to activate the production wizard or reviewed evidence UI.** No existing authorized test Provider bearer session, submission ID/recovery key, evidence target IDs or revision IDs was identified in the available configuration. The probes below were unauthenticated GETs, not successful authenticated verification. No test records were created, credentials used for sign-in, sessions refreshed, files uploaded, evidence changed, migrations run or deployments performed.

## Live HTTP observations

| GET path | HTTP | Actual response body |
|---|---|---|
| `/actuator/health` | 503 | `{"status":"DOWN","groups":["liveness","readiness"]}` |
| `/actuator/health/liveness` | 200 | `{"status":"UP"}` |
| `/actuator/health/readiness` | 200 | `{"status":"UP"}` |
| `/actuator/info` | 401 | Unauthorized JSON below |
| `/v3/api-docs` | 401 | Unauthorized JSON below |
| `/api/v2/providers/me/service-registration-submissions/by-key` | 401 | Unauthorized JSON below |
| `/api/v2/providers/me/evidence/DOCUMENT/1` | 401 | Unauthorized JSON below |

`DOCUMENT/1` was solely an unauthenticated security-boundary probe. ID 1 is **not** a discovered or confirmed test evidence record. The by-key probe had neither bearer nor recovery-key header. Neither result validates route existence, ownership checks, endpoint contracts or deployed V2 support: authentication can reject a request before controller routing.

The aggregate health request and group requests were sequential, not an atomic health snapshot. Aggregate health returned DOWN while later group checks returned UP. No health-component details were exposed; the cause and persistence of the aggregate failure are unknown. Group UP responses do not establish database, storage or V2 lifecycle compatibility.

All first five probes returned `Content-Type: application/json` and:

```http
Cache-Control: no-cache, no-store, max-age=0, must-revalidate
```

No ETag was returned on those five responses. Their Date headers and exact error bodies were:

| Path | Date |
|---|---|
| `/actuator/health` | `Tue, 15 Dec 2026 20:33:58 GMT` |
| `/actuator/info` | `Tue, 15 Dec 2026 20:33:59 GMT` |
| `/v3/api-docs` | `Tue, 15 Dec 2026 20:34:00 GMT` |
| `/api/v2/providers/me/service-registration-submissions/by-key` | `Tue, 15 Dec 2026 20:34:01 GMT` |
| `/api/v2/providers/me/evidence/DOCUMENT/1` | `Tue, 15 Dec 2026 20:34:02 GMT` |

```json
{"timestamp":"2026-12-15T20:33:59.457+00:00","status":401,"error":"Unauthorized","path":"/actuator/info"}
```

```json
{"timestamp":"2026-12-15T20:34:00.281+00:00","status":401,"error":"Unauthorized","path":"/v3/api-docs"}
```

```json
{"timestamp":"2026-12-15T20:34:01.081+00:00","status":401,"error":"Unauthorized","path":"/api/v2/providers/me/service-registration-submissions/by-key"}
```

```json
{"timestamp":"2026-12-15T20:34:02.037+00:00","status":401,"error":"Unauthorized","path":"/api/v2/providers/me/evidence/DOCUMENT/1"}
```

These responses contain no account data or credentials. No successful history response or quoted live ETag was obtained. The two group health Date headers were `Tue, 15 Dec 2026 20:34:19 GMT` and `Tue, 15 Dec 2026 20:34:20 GMT`, respectively.

## Requested authenticated verification

| Requested evidence | Verification result / limitation |
|---|---|
| Deployed source revision or image digest | Not established. `/actuator/info` returned 401. No running-image inspection or deployment record was available. Local HEAD is not deployment evidence. |
| Applied Flyway V015–V018 | Not established. No authorized deployed database migration-history read was available. Local SQL files and disposable-MySQL results do not prove remote application. |
| Session GET `.../service-registration-submissions/{submissionId}` | Not performed: no authorized Provider session and known owned deployed submission ID. |
| Recovery GET `.../service-registration-submissions/by-key` | Unauthenticated 401 only. Successful verification needs that Provider's existing Idempotency-Key header and bearer. |
| DOCUMENT history | Unauthenticated probe only; no discovered owned target or authenticated body. |
| ANSWER history | Not performed: no authorized session or existing dynamic-answer submission ID. |
| CERTIFICATE history | Not performed: no authorized session or existing certificate ID. |
| EDUCATION history | Not performed: no authorized session or existing education ID. |
| Revision GET `.../evidence/revisions/{revisionId}` | Not performed: no authorized session or known owned deployed revision. |
| Effective data, effectiveRevisionId, effectiveHash, history and pending/rejected representation | No authenticated live bodies obtained; cannot confirm deployed behavior or furnish real successful JSON examples. |
| Quoted ETag | Not observed on live history; no hash or ETag fabricated. |
| Independent optionSchedules in deployed atomic submission | Not established by read-only probes. Requires verified deployed artifact provenance containing this change, or equivalent existing deployment evidence. A session GET alone does not prove acceptance or atomicity of that POST field. |
| Deployed contract differences | Undetermined without authenticated results and artifact/migration evidence. No equivalence claim is made. |
| Private storage and cross-account authorization | No target-specific deployed verification results identified. No private URLs were generated or fetched, and no foreign account access was attempted. Unauthenticated 401s do not prove owner/verifier isolation. |

## Local contract reference, not deployed confirmation

The checked working tree still contains uncommitted independent-schedule changes and untracked reviewed-evidence implementation/migrations. Its documentation explicitly describes local verification, not testing-server deployment. The Docker publishing workflow builds checked-out commits; an ordinary build of the current committed revision cannot include these uncommitted files. This does not rule out a separate manual deployment, which was not observed.

The following remain the supplied **local** contracts, pending deployed confirmation:

- Session readback: GET `/api/v2/providers/me/service-registration-submissions/{submissionId}`; recovery: GET the same base plus `/by-key` with `Idempotency-Key`.
- History: GET `/api/v2/providers/me/evidence/{DOCUMENT|ANSWER|CERTIFICATE|EDUCATION}/{targetId}`; owned revision: GET `/api/v2/providers/me/evidence/revisions/{revisionId}`.
- History shape: `effectiveRevisionId`, `effectiveHash`, `effective`, `revisions`. Local controller emits the effective hash as a quoted ETag. Before revision history exists, the pointer is null and revisions is empty. No placeholder success response here is presented as a live result.
- Pending/rejected revisions preserve effective approved values. Approval promotes atomically after current-data/schema checks; ongoing bookings defer promotion. Revision states include BASELINE, PENDING, APPROVED, REJECTED and ERASED; retainedState preserves the original decision after erasure.
- Local operations are CORRECT, REPLACE, RENEW, RESUBMIT and restricted DELETE, subject to target-specific rules. This read-only check did not execute or independently verify mutation semantics.
- Local submission DTO includes independent `optionSchedules` in one atomic application; existing common-schedule input remains supported. Local migrations are V015 registration submission, V016 phone/password setup, V017 evidence revisions and V018 evidence retention queue.

Exact local payloads and restrictions: [initial submission contract](SECURE_SERVICE_OPTION_SUBMISSION_API.md), [reviewed evidence contract](PROVIDER_REVIEWED_EVIDENCE_API.md). Prior [local regression and migration verification](PROVIDER_REGISTRATION_VERIFICATION.md) reports disposable-database and mocked-storage checks, not evidence for this domain.

## Remaining inputs for a conclusive read-only report

Provide an existing authorized test Provider session through an approved secure local configuration, plus known owned submission ID/recovery key and available evidence/revision IDs; do not paste tokens or credentials into chat. If some record kinds do not exist, record those gaps rather than creating them for this exercise. Deployment provenance and a read-only Flyway history extract from the actual target are separately needed to confirm revision and migrations. Existing storage verification must identify this domain/environment and its deployed artifact; otherwise it remains unavailable.

With those inputs, retrieve only existing owned resources, preserve actual quoted ETags, and redact effective payload values, review notes, personal identifiers and file locations while retaining structural metadata. Mutation semantics can be confirmed from existing deployment/test evidence; this read-only request does not authorize exercising them.
