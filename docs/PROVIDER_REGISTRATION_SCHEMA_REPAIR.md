# Original-host registration schema repair

Follow-up: authenticated Provider HTTP testing subsequently succeeded with explicitly authorized synthetic accounts. See [live verification results](PROVIDER_LIVE_REGISTRATION_VERIFICATION.md). This supersedes the earlier lack of Provider HTTP verification described below; Flyway and aggregate-health limitations remain.

Executed on 2026-12-16, starting 09:42:25 UTC (15:12:25 Asia/Colombo), for https://jobhub.pentarixlabs.com with the user's explicit repair authorization.

## Cause and live change

The application JAR contained V015–V018 resources, but Flyway defaulted to disabled. The database had no `flyway_schema_history`. Hibernate update had created mapped tables/columns, including the initial submission ID, authentication extensions and evidence head/revision entities, but not JDBC-only tracking tables. Actual begin and by-key request stacks failed reading the missing registration table.

Read the live schema before repair. Existing evidence head/revision tables had zero rows; existing authentication columns and throttle table were present. All existing tables used InnoDB. The application's database principal had schema privileges. This is a self-hosted MySQL 8.4.13 container, not the separate AWS staging RDS database.

Created from the **running JAR's** SQL definitions:

- `provider_registration_submission`
- `provider_registration_upload`
- `provider_evidence_upload`
- `provider_evidence_gc`

Added missing `ix_verification_authorization`, `ix_evidence_target` and `ix_evidence_review` indexes, and set the existing `provider_evidence_head.version` default to 0 to match its migration definition. New-table primary keys, retry/object uniqueness, expiry indexes and the registration upload foreign key were included.

No existing account, booking, role, profile or evidence payload was edited. No image deployment or application restart was required. Running application image ID remains `sha256:395470c90fdf5f4e2d2cdf7f5ede1c30349e8c5e7ff1d3cb144a92b3d8b42b1d`.

## Backup and audit

Before DDL, completed a single-transaction dump of the `jobhub` database, including triggers/routines/events, into a gzip backup. Verified successful dump exit, gzip readability through EOF and the dump-completion marker. Backup folder permissions are 0700; backup and audit files are 0600. No backup contents or credentials were copied into this repository.

Server-side paths:

```text
/home/ec2-user/jobhub-backups/registration-repair-20261216T094225Z/jobhub-before.sql.gz
/home/ec2-user/jobhub-backups/registration-repair-20261216T094225Z/audit.json
```

The audit records the backup checksum, source migration-resource hashes and each completed DDL action. MySQL DDL is not a transactional rollback unit. These changes were additive; do not drop new tables as an application rollback once real sessions/uploads exist. The backup is protected on the same server, not an independently verified off-host disaster-recovery copy.

## Verification and limits

A real MySQL transaction inserted one synthetic diagnostic session and verified owned session read, same-key/begin-hash lookup and by-key lookup (each matched one row). It then rolled back; zero diagnostic rows remained. No real user ID was impersonated and no file or submission receipt was created. Registration cleanup and evidence upload/GC reads succeeded. Confirmed required indexes and unchanged aggregate counts of 30 users and 41 bookings at verification time. These counts are a limited sanity check, not a complete data-integrity proof.

Immediately following repair, the bounded Docker log read contained no missing-table errors or registration-controller exception mentions. The hourly cleanup cycle was not awaited. Readiness remained HTTP 200 UP; aggregate health remained HTTP 503 DOWN. The separate aggregate health failure is unresolved and must not be represented as a healthy full deployment.

**No authenticated Provider HTTP success is claimed.** Provider credentials/failing payload were not available to this agent. Frontend should retry the preserved draft with its original Idempotency-Key, attempt by-key recovery and then confirm session creation before uploading/submitting. Previously observed failures occurred in lookup before insert. Any new error needs its timestamp/request ID and corresponding fresh server stack.

## Flyway status

This was an explicit, audited **schema reconciliation**, not a Flyway migrate run. Flyway remains disabled and no history rows or artificial baseline were created. Do not report V015–V018 as applied by Flyway on this host. Existing mapped datetime/bit column representations were retained; not every historical migration was audited for exact equivalence.

Future migration governance requires a separate reconciliation of the legacy schema against all historical migrations before selecting a truthful baseline. Simply enabling Flyway now can replay conflicting historical DDL. The immediate missing-table defect is repaired; an authenticated Provider retry, aggregate-health diagnosis, private-storage smoke tests and migration-history reconciliation remain outstanding.
