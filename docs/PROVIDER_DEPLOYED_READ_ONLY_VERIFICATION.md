# Provider frontend deployed compatibility verification

## Authenticated live verification now completed — 2026-12-16

After explicit authorization to create test accounts, the actual host passed Provider session create, real private uploads, atomic final submission with independent schedules, retry and recovery checks. All four evidence history kinds, revision reads, correction/rejection, selected renewal/replacement/resubmission/deletion-request paths and foreign-account denials were exercised. See the [consolidated live verification](PROVIDER_LIVE_REGISTRATION_VERIFICATION.md) and [sanitized captured response projections](PROVIDER_LIVE_REGISTRATION_TEST_RESULTS.json). Earlier missing-test-account/read-only limitations below describe prior checks. All synthetic accounts were suspended after testing. Flyway history and aggregate-health limitations remain.

## Repair update — 2026-12-16

The user subsequently authorized live repair. Missing registration/evidence tracking tables and indexes have now been created after a verified database dump, using definitions extracted from the running JAR. See [schema repair, backup and verification](PROVIDER_REGISTRATION_SCHEMA_REPAIR.md). This later operation supersedes the earlier read-only scope for that repair only. Real MySQL transactional smoke checks passed and left no diagnostic rows. Authenticated Provider HTTP success is still unverified; aggregate health remains 503 while readiness is 200. Flyway remains disabled with no migration history; this was audited manual schema reconciliation, not a claim that Flyway migrated this host through V018.

## Original-host incident investigation — confirmed 2026-12-16

After the user switched AWS accounts, read-only EC2 and SSH access to the actual `jobhub.pentarixlabs.com` host succeeded. Earlier access-blocked conclusions describe the former account and no longer apply. No migration, deployment, account-role change or application-data mutation was performed during this inspection.

**Confirmed deployment/schema mismatch:** the running application queries registration/evidence tables that do not exist. Docker logs report `Table 'jobhub.provider_registration_submission' doesn't exist` and `Table 'jobhub.provider_evidence_upload' doesn't exist`.

- Actual request stack at `2026-12-16T08:16:31.098Z`: `RegistrationSubmissionController.begin` → `RegistrationSubmissionService.begin` → `RegistrationSubmissionStore.existing`.
- Recovery request stack at `2026-12-16T08:26:12.854Z`: controller `byKey` → service `byKey` → store `idForKey`.
- Scheduled registration cleanup also fails querying `provider_registration_submission`; evidence cleanup fails querying `provider_evidence_upload`. In the bounded log sample (1,537 lines, up to 16 hours), missing-table messages occurred 15 and 13 times respectively. These are log occurrences, not unique failed request counts.
- Running container `jobhub` started at `2026-12-15T21:13:35.082913313Z`; image ID `sha256:395470c90fdf5f4e2d2cdf7f5ede1c30349e8c5e7ff1d3cb144a92b3d8b42b1d`. OCI source-revision labels are absent; repository tag is `latest`, so exact deployed commit provenance is not established from those identifiers.
- Read the actual running JAR's packaged configuration: `spring.flyway.enabled=${FLYWAY_ENABLED:false}` and `spring.jpa.hibernate.ddl-auto=${JPA_DDL_AUTO:update}`. No explicit Flyway/DDL override was present in the inspected container environment. The running JAR contains V015–V018 SQL resources. Including migration files in the image does not execute them when Flyway is disabled. Hibernate update does not create the JDBC-only registration tracking tables.
- For the observed begin stack, `existing` executes before session insertion. That failing attempt therefore does not reach `store.create`; this is not a general claim about all earlier attempts. By-key recovery cannot work while its backing table is absent.

**Required remediation, not yet performed:** inspect the actual database schema and Flyway history, reconcile historical/manual schema changes and select the correct baseline before enabling migration execution. Apply required pending migrations through V018 with an authorized migration principal, then use schema validation. Do not blindly run initializers or merely enable Flyway against an uninspected legacy schema. Verify owned session creation, same-key retry and recovery afterwards using an authorized Provider test identity. No successful post-fix result or live Provider reproduction is claimed in this report.

## Separate AWS staging investigation — 2026-12-16

This section concerns **https://staging-api.bthere.site**, not jobhub.pentarixlabs.com. AWS login was restored with user approval. No deployment, schema change or application-data mutation was performed in this investigation.

- ECS running task: service `bthere-staging-app`, task definition revision 22, task `56bc1222ea754fce9bb30bfc61a6cf74`.
- Running container image tag: `2e4e8ca809f768d99f7d1debd3087a052de1fd53`; reported image digest: `sha256:7c7125d1c559c4e0e5301fe1c77eda824b6f1f24a4dfa3baef2bf3f42cd58c00`.
- Current task's `/ecs/bthere-staging` log stream records schema version 016, migration to 017 and 018, then `Successfully applied 2 migrations to schema ... now at version v018` at 2026-12-15T21:16:49.192Z. This establishes staging migration execution, not migration execution on the original target host.
- Deployed task configuration has `FLYWAY_ENABLED=true`, `JPA_DDL_AUTO=validate` and public base URL `https://staging-api.bthere.site`. ECS Exec is disabled; it was not enabled for investigation.
- Staging aggregate health and readiness both returned HTTP 200 with `status: UP`.
- Read the current task's log stream through its end (49 events, pagination followed). No registration-submission exception or SQL error was present in those events. Separate two-day searches for `RegistrationSubmission` and `provider_registration_submission` returned no matching events. This does not prove the operation succeeds: no authorized test Provider request was reproduced.
- Reran the isolated local `RegistrationSubmissionIntegrationTest` suite against its H2 fixture. This is local regression verification, not a staging HTTP or MySQL reproduction. See its Surefire XML for exact counts.

The supplied admin credentials authenticate as SUPER_ADMIN on the original host, not as SERVICE_PROVIDER. No Provider role was added, no token forged and no other account impersonated. A Provider test identity and failing selection/payload are still needed for a live authenticated reproduction. No root cause or deployed fix is claimed. The original host's AWS EC2/log reads in eu-north-1 remain blocked by an organization service control policy.

Target: https://jobhub.pentarixlabs.com. Checked on 2026-12-16 Asia/Colombo (response timestamps: 2026-12-15 20:33:58–20:34:20 GMT).

## Recheck after commit — 2026-12-16

Local commit `2e4e8ca809f768d99f7d1debd3087a052de1fd53` now includes the reviewed evidence controller, V017/V018 migrations and the submission DTO's `optionSchedules`. The working tree was clean before this report update. The uncommitted-source observation below describes the earlier check and is superseded by this commit confirmation. A local commit does not establish push, deployment or migration execution.

Live GET recheck (2026-12-15 21:12:16–21:12:22 GMT): aggregate health still returned 503 `{"status":"DOWN","groups":["liveness","readiness"]}`; readiness returned 200 `{"status":"UP"}`. `/actuator/info` and registration `/by-key` returned 401 Unauthorized without authentication. None of these four responses contained an ETag. No authorized test Provider session or known owned deployed test records became available, so authenticated compatibility, running revision, Flyway through V018 and deployed independent-schedule support remain unverified. No remote mutations were performed.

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
