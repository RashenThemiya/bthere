# Provider registration and evidence verification

Date: 2026-12-15. Scope: local implementation and verification. **No commit, push, testing-server deployment, AWS migration, live object-storage smoke test or IAM change was performed.** The user selected “Continue local work only” after the staging AWS session was found expired.

## Implemented contracts

- [Explicit enrollment and atomic option schedules](SECURE_SERVICE_OPTION_SUBMISSION_API.md): one submission/session and receipt can include independently scheduled options. Invalid data on one option rolls back the entire application.
- [Reviewed evidence and qualification API](PROVIDER_REVIEWED_EVIDENCE_API.md): immutable revisions/baselines, effective pointers, review/promotion, correction/resubmission, certificate/education editing/renewal and restricted deletion, private tracked uploads, reference retention and policy-controlled account erasure.
- [Original follow-up context](PROVIDER_EVIDENCE_REVISION_FOLLOWUP.md): the initial-enrollment implementation does not provide the replacement lifecycle; the new revision API is separate.

Important integration constraints:

1. Pending/rejected revisions do not replace effective approved data. A successful approval updates the effective row and pointer atomically after effective-data and schema checks.
2. Ongoing primary/team bookings defer approval with EVIDENCE_IN_USE. Booking creation and promotion share the Provider lock. This is a conservative hold, not a new per-booking snapshot implementation.
3. V1 routes/DTOs remain. Unmanaged records retain legacy semantics; v2-managed evidence cannot be mutated/reviewed via v1 (409 EVIDENCE_REVIEW_REQUIRED). Reviewer applications must use the new pending queue.
4. Approved evidence cannot be deleted. Optional, unapproved certificate/education deletion is reviewed and blocked by historical/ongoing booking references.
5. New proof uses the private documents/revisions namespace. Only the owner or SUPER_ADMIN/VERIFICATION_ADMIN may obtain its view URL. Existing legacy namespace permissions remain unchanged.
6. Account erasure is disabled until a retention policy is configured. Historical bookings conservatively hold evidence erasure; unknown proof locations hold erasure until inventoried. Erasure removes payload/notes while retaining original decision state and minimal audit metadata.

## Migration verification

| Migration | Change | Local verification |
|---|---|---|
| V015 | Explicit submission/upload tracking; initial option submission ID | Applied by real Flyway against disposable MySQL |
| V016 | Existing phone authentication extension required by this source build | Applied; historical user onboarding flag remains false |
| V017 | Evidence revision, effective head and tracked upload tables | Applied; uniqueness/schema and lifecycle exercised |
| V018 | Durable evidence deletion queue | Applied; retention/cleanup exercised |

The Flyway test starts from a **minimal synthetic V014-compatible fixture**, applies V015–V018, migrates again with zero pending changes and validates checksums. It does not claim to reproduce the full staging schema or validate existing staging records. Domain integration tests use the real JPA model, real transactions and multiple database connections.

Engine: an isolated **local MySQL 9.5.0** server, bound to 127.0.0.1:33119, with a dedicated data directory under target/mysql-evidence-local. The existing application database and running system MySQL service were not modified. Flyway emits a compatibility warning because that MySQL release is newer than its tested database range. The exact staging RDS engine/version has not been verified in this task; repeat the checks there before release.

## Regression verification

The final isolated `mvn -q test` run completed successfully: **1,021 tests, zero failures, zero errors, one skipped Redis-dependent cross-server test**, across 140 suites. MySQL verification was enabled with the guarded EVIDENCE_TEST_MYSQL_URL pointing only to the disposable local server. This is a clean full-suite result after the final source changes, not a combined count from failing runs.

Relevant suites: 19 initial-submission integration cases; 33 evidence integration cases (including the inherited enrollment regressions); one actual Flyway/MySQL migration case; six registration/evidence controller permission cases; and two private-file access cases. Coverage includes independent schedules, all-option rollback, concurrent submission/review, stable effective reads, rejection/resubmission, certificate renewal, education correction, booking/promotion locking, deletion constraints, original-decision retention after erasure and holds for unknown legacy proof locations.

Earlier development runs exposed and resolved timestamp precision for repeat responses, a MySQL/H2 exception-type assumption in the injected-failure test, and missing test fixture/configuration in the isolated build. The final run includes those corrections. `git diff --check` passed. All 768 source/resource files in the verified manifest match the working tree; the POM also matches. The disposable MySQL instance was shut down after verification; the existing system MySQL service was left untouched.

Verification artifacts:

- `target/evidence-verification/release-verification.log`
- `target/evidence-verification/target/surefire-reports`
- `target/evidence-verification/source-manifest.json`
- `target/evidence-verification/verified-regression-summary.json`

The isolated source copy avoids the IDE and Maven sharing/deleting generated output classes. It contains repository sources and test fixtures, not the workspace .env or live credentials. The source manifest permits comparison with the working tree. Mocked storage tests verify reservations, retry identity, access restrictions, reference preservation and cleanup decisions; they are not live S3 tests.

## Deployment state and required verification

Testing-server deployment is **deferred by user instruction**. A deployed contract/result cannot be supplied from local verification. The existing staging record names https://staging-api.bthere.site; that endpoint and its deployed revision were not checked after the local-only instruction.

Before deploying this version:

1. Inspect the live schema and Flyway history. Reconcile any historical Hibernate/manual schema changes before choosing a baseline or applying pending migrations. Do not rerun the empty-database V001/V002 initializer against an existing database.
2. Apply pending migrations through V018 with an authorized migration principal. The application's normal database login may lack ALTER/CREATE/INDEX/REFERENCES. Existing configuration supports a separate Flyway login. Use schema validation for the deployed application after migration.
3. Build a reviewed source artifact containing these local changes, deploy it and record its image digest/source revision and readiness result. An existing repository image does not include uncommitted source changes.
4. Verify the actual private bucket, encryption/public-access controls and task-role permissions. Local Terraform includes S3 GetObject/PutObject/DeleteObject for the upload bucket and public-access blocking; those declarations do not prove deployed policy. If versioning/backups apply, configure noncurrent-version retention separately: the worker does not purge old object versions or backups.
5. Use synthetic Provider/verifier accounts for live upload, owner/verifier viewing, rejection of Customer/foreign Provider/non-verifier viewing, explicit atomic submission/retry, revision rejection/promotion, booking-hold and cleanup smoke tests. Record actual statuses and object/readback results before giving the frontend a deployed contract.
6. Verify locking/retry behavior on the exact staging MySQL version, including multiple application instances. Select and configure account-data retention before enabling erasure; it is not enabled automatically by deployment.

Database migrations are additive and should not be dropped to roll back an application image. A pre-revision backend lacks the new legacy-write guard; a rollback needs an operational write hold for revision-managed evidence so it cannot bypass the new review lifecycle.
