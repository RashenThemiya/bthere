# Staging database preparation

> **Deployment update, 2026-12-05:** The Sunlit Servers staging environment has now been provisioned and the V001/V002 initialization described below completed successfully on its new, empty RDS database. The one-off migration task verified the restricted `bthere_app` user and its temporary access was removed. See [the deployment status](STAGING_DEPLOYMENT_STATUS.md) for the current state; statements below that the instance or initialization do not yet exist are historical preparation notes.

This is a preparation record, not permission to apply the current infrastructure or initialize an existing database. The RDS instance and ECS service have not been created yet. Keep reviewing costs and the full Terraform plan before provisioning.

## Versioned staging candidates

`schema/V001__staging_empty_schema.sql` is a schema-only baseline generated from a disposable MySQL 8.4.7 database using staging image `local-88d1e0e91dceaf3ac7e7c368`. `schema/V002__staging_integrity_constraints.sql` adds the ten documented constraints that were absent. Both are staging candidates for a **new empty database** and require review before use. The older `schema/mysql-staging-candidate.sql` is the original unconstrained draft and must not be used as a migration.

The two versioned scripts were applied in order to disposable MySQL 8.4.7; versions 001 and 002 were recorded, invalid child references and invalid wallet amounts were rejected, valid references and clearing entries were accepted, and both reruns were rejected. The image then started with Hibernate `validate`, readiness returned UP and a disposable super-admin login succeeded. Google login returned 503 as expected while disabled. `schema/test_integrity_disposable.sql` contains the destructive-test fixtures and must only be used on a disposable test database. These tests do not prove production readiness or cover all payment, deletion, worker, failure and concurrency flows.

The image `local-c1aa4c3c4e9e2a9d24539f21`, including the public service-icon proxy, also started successfully against V001 and V002 in a fresh disposable MySQL database: readiness UP, admin login 200, invalid icon path 404, and disabled Google sign-in 503. It was uploaded to the staging ECR repository, and its Linux manifest's basic scan completed without reported findings. Basic scanning does not establish the absence of application dependency vulnerabilities.

The later image `local-rdsca-c1aa4c3c4e9e2a9d` adds the official Mumbai RDS CA bundle to the standard Java trust store and is published in ECR. Its Linux manifest's basic scan reported no findings. A derived test image with a disposable local test CA started successfully using JDBC `sslMode=VERIFY_IDENTITY` and the restricted database user. This tests Java certificate verification in the local fixture, not a live connection to AWS RDS.

A name comparison with `docs/*.sql` found 15 documented constraint names absent from the generated dump. Five corresponding definitions were found under generated names: the unique keys on `booking_request.job_id` and `wallet_operation.operation_key`, and foreign keys from `job_rate_condition.rate_id`, `service_option_map_marker_condition.marker_rule_id`, and `service_type_option.option_id`. V002 adds the remaining eight foreign keys and two wallet checks with the documented restrictive delete/update behavior. Source review found booking children are created with their request, marker collections are managed by Hibernate, and wallet service logic requires positive operation amounts and nonnegative wallet balances. Existing flows and integrations still need end-to-end tests against the final constraints. MySQL CHECK constraints allow UNKNOWN: as in the existing SQL, null `amount` and null wallet balances are not rejected, and the new foreign keys do not make nullable columns NOT NULL. Review these and other schema differences before production.

The baseline already includes `booking_request.auto_cancel_retry_at` and `booking_dispatch_event.delivered_device_ids`; applying the corresponding one-time ALTER scripts again would fail. Do not blindly run historical SQL files, apply these scripts to an existing database, or copy real user data into staging without an approved process. V001 checks for an empty selected database, and V002 checks V001 history and empty affected tables, but neither is a complete safety check. MySQL DDL implicitly commits; a failure may leave partially applied changes, and retries require inspection. These files maintain only a basic version table; no migration runner or checksum enforcement is integrated yet. Review and verify `schema/SHA256SUMS` before initialization, and retain the approved files and checksums with the deployment record.

## Application secret

The existing Secrets Manager secret is currently an empty container without a usable secret version. Once the private RDS endpoint and a restricted application database user exist, create its JSON value securely with these exact keys:

- `DB_URL`: `jdbc:mysql://<actual-private-rds-endpoint>:3306/jobhub?sslMode=VERIFY_IDENTITY&serverTimezone=UTC`; verify the exact endpoint and certificate validation in the actual runtime.
- `DB_USERNAME` and `DB_PASSWORD`: the restricted application database credentials, not the RDS master account. The migration candidate creates `bthere_app` and requires a cryptographically random password of 32–128 ASCII letters and digits; inject the same password into the migration task and the application secret.
- `JWT_SECRET` and `OTP_HASH_SECRET`: independent high-entropy secrets of at least 32 UTF-8 bytes.
- `BOOKING_VERIFICATION_KEY`: an independently generated base64 encoding of 32 random bytes. It also derives chat and bank-account encryption keys unless separate keys are configured; retain it securely and plan migrations before rotation.
- `SUPER_ADMIN_PASSWORD`: a unique strong initial password. The current application requires it at every startup while super-admin bootstrap is enabled; choose and manage its credentials before starting the task. Review the default admin username and email as well.
- `BOOKING_PUSH_SERVICE_ACCOUNT_JSON` (optional, for push notifications): the whole Firebase service-account JSON key as one string. Add it before setting `enable_push_notifications = true` in Terraform; without that flag the key is not injected and push stays off.

Never commit these values, put them in Terraform state, paste them into chat, or place them in logs. Do not populate the application secret with dummy database values just to make it appear complete. The ECS execution role needs access to the secret, and running tasks must be replaced to pick up changes.

## Private initialization design to implement and test

Use a dedicated, one-off ECS Fargate task in the existing VPC to run the reviewed migrations against the private RDS endpoint. A standalone ECS task can run a process once and stop ([AWS documentation](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/standalone-tasks.html)). The task definition and its network/IAM wiring are not yet implemented or deployed. They must use a narrowly scoped security group and execution role, a pinned migration image containing the exact reviewed SQL and checksums, and temporary access to the RDS-managed master secret. Do not grant the application task access to that master secret. Revoke the migration task's master-secret access after initialization.

The local candidate in `schema/Dockerfile.migration` and `schema/run-staging-initialization.sh` validates the staging hostname, CA, checksums and empty database; applies V001 and V002; creates a separate `bthere_app` user with SELECT/INSERT/UPDATE/DELETE and REQUIRE SSL; and refuses a rerun. It takes the master password and application password from environment variables intended for ECS secret injection and never prints them. MySQL DDL commits implicitly: a partial failure requires inspection and a recovery decision, not an automatic retry.

Do not use the earlier ECR image `migration-eabc7e078dc780ac`: its basic scan reported 24 critical and 166 high findings in the base image. A patched build must pass an updated image scan and the migration tests before use. The tag is retained only as an identified, unsafe artifact; it is not referenced by the application deployment.

The experimental slim image `migration-1eba639987bb371a` uses MySQL client 8.4.7 and its basic ECR scan reports four high findings in Debian `util-linux` with no fixed version reported by ECR; do not use it as a deployment artifact. ECR's OS-package scan does not reliably identify vulnerabilities in the MySQL client binary copied from another image, so a low finding count is not proof that the client is current or safe.

The candidate `migration-92fce227e8b04614` uses the official MySQL `8.4.13.1` image digest and Debian 12 Bookworm, which is in [LTS through June 2028](https://www.debian.org/News/2026/20260712). It passed local initialization, TLS rejection, and rerun tests, but ECR basic scan reported **three high, six medium and four low** OS-package findings, including `CVE-2026-53615`, `CVE-2026-53613` (util-linux) and `CVE-2026-84243` (glibc); ECR reported no fixed version for the high findings. Do not use this candidate without resolving or explicitly assessing those findings.

The current replacement `migration-bd0f49862a6f39b5` uses Alpine's MariaDB client and its connector plugin for MySQL `caching_sha2_password`; it does not copy a MySQL binary from another image. It passed local initialization, rerun prevention and rejection of a wrong CA, wrong hostname and a server without TLS. Its Linux x86 manifest (`sha256:0ad2481cc1c1dbe9f73672a1714e9a474b98a4c3c15f1c0b2126317c548973db`) completed ECR basic scanning with no reported findings. A basic scan is not a complete security assessment; review client and dependency advisories when rebuilding. Real-RDS testing remains outstanding.

On disposable local MySQL 8.4.7, the candidate applied both migrations, rejected a wrong CA and a rerun, and denied the application user DDL privileges. The application also became ready using that restricted account with JDBC `VERIFY_IDENTITY` and a disposable test CA. The real RDS-managed master credentials, the actual AWS network, task permissions and RDS server certificate have not been tested. Test those on a disposable RDS instance before relying on this procedure, and verify application operations and exact grants. Populate the existing application secret only after confirming the private endpoint and testing the application user.

Both the migration client and application must verify the RDS server certificate and hostname. The migration image includes the official Mumbai RDS CA bundle; the application Dockerfile adds its root certificates to the Java trust store. Configure JDBC `sslMode=VERIFY_IDENTITY` and test against the actual instance; encryption without identity verification is not equivalent. AWS describes [MySQL certificate verification](https://docs.aws.amazon.com/AmazonRDS/latest/UserGuide/ssl-certificate-rotation-mysql.html) and [RDS CA bundles](https://docs.aws.amazon.com/AmazonRDS/latest/UserGuide/UsingWithRDS.SSL.html). Update and retest the pinned bundle before the relevant AWS CA expires or changes.

## Remaining sequence

1. Review and complete the schema and application permissions. The bootstrap's apply role still lacks permission to create the application infrastructure. Establish a secure, private-network method for database initialization; the existing Terraform does not provide one.
2. Review a real plan and costs. After approval, provision the infrastructure with autoscaling off and the initial ECS desired count at zero. Confirm the RDS endpoint and database availability.
3. Initialize a **new empty** staging database using the reviewed migration; create and test a least-privilege database user and securely populate the application secret. Verify the configured super-admin identity and sender email.
4. Start one ECS task deliberately, inspect its logs and readiness, and test registration, authentication and key application flows. SES is still in sandbox until AWS grants production access.
5. Enable autoscaling only after testing concurrent workers, payment operations and notification delivery. `desired_count` is ignored by Terraform after creation; enabling/disabling autoscaling is not a reliable stop switch for an existing service.

## Schema changes after the baseline (Flyway)

Changes after V001 + V002 are versioned SQL files in `src/main/resources/db/migration` (`V003__extra_pay.sql`
onwards), applied by Flyway when the application starts with `FLYWAY_ENABLED=true` (Terraform
`enable_schema_migrations`). On the first run Flyway records the existing schema as version 2 in
`flyway_schema_history` and then applies V003 and later. Flyway runs before Hibernate `validate`, so a task only
becomes ready once its migrations are in place. MySQL DDL commits implicitly: a failed migration can leave a partial
change that needs inspection before a retry.

Checked on 2026-12-07 against disposable MySQL 8.4: V001 + V002, then Flyway (baseline 2, V003 applied), then
Hibernate `validate` of all 105 entities passed. Flyway 11.7 warns that MySQL 8.4 is newer than it has tested.

One-time setup, in this order:

1. With the RDS master credential (the same private one-off task approach as the initialization), allow the
   application user to change the schema:

   ```sql
   GRANT ALTER, CREATE, INDEX, REFERENCES, DROP ON `jobhub`.* TO 'bthere_app'@'%';
   ```

   Use the real database name and user host from the initialization. A separate migration login is also supported
   (`SPRING_FLYWAY_USER` / `SPRING_FLYWAY_PASSWORD` from the secret) if the application user should stay DML-only.
   **Done on 2026-12-07** with a one-off Fargate task (migration image `migration-bd0f49862a6f39b5`, the app's
   security group, a temporary execution role allowed to read only the RDS master secret). The role and task
   definition were deleted afterwards. `SHOW GRANTS` confirmed SELECT, INSERT, UPDATE, DELETE, CREATE, DROP,
   REFERENCES, INDEX, ALTER on `jobhub`.*.
2. Set `enable_schema_migrations = true` (the Terraform workflow sets `TF_VAR_enable_schema_migrations`) and apply
   Terraform. On 2026-12-07 `FLYWAY_ENABLED=true` was added directly to task definition `bthere-staging-app:8`
   ahead of the deploy, which copies the current task definition; the workflow setting keeps Terraform in step. Without step 1, new tasks fail
   at startup and ECS keeps the previous task running.
3. Deploy the image that contains the migrations. Check the logs for `Successfully applied` and the readiness
   endpoint.

Never edit an applied migration: add a new version. Local databases keep `JPA_DDL_AUTO=update` and leave Flyway off.
