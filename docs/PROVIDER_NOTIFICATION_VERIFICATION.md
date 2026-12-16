# Provider notification verification

Verified 2026-12-16 against **https://jobhub.pentarixlabs.com**. General inbox, WebSocket, preferences and device changes are deployed and live-tested. **Firebase push delivery remains explicitly disabled; real-device delivery is not verified.** No commit or push was performed.

## Deployed artifact and schema

| Item | Verified value |
|---|---|
| Runtime image ID | sha256:c8a668e26df0620a74ef9f8060e46945f9744534767e680a1cd57b6eae19e735 |
| Base Git commit | 2e4e8ca809f768d99f7d1debd3087a052de1fd53 plus uncommitted working-tree changes |
| Source manifest SHA-256 | cff99c450b0989a5920cb243bc633c8290a00fcfc49629d83dc87ba6698e1552 |
| JAR SHA-256 | bfbf0a9762a565945d51f7a1854ba1f84287532d29e7cec50178a1e77ec2cca8 |
| Database | Live MySQL 8.4.13 |
| JPA startup | ddl-auto=validate, successful |
| Public health/readiness | Both HTTP 200, UP |
| Push | BOOKING_PUSH_ENABLED=false; no Firebase credential configured |
| WebSocket broadcast | local, one application container |

The actual host runs self-hosted Docker on EC2 in eu-north-1. This is not the unrelated staging-api.bthere.site ECS deployment. A verified artifact was built from the isolated regression source, transferred with SHA-256 verification and layered onto the previous trusted runtime image. The old container/image and protected runtime configuration were retained for rollback. Other application containers were not replaced.

V019 was reconciled with **18 audited statements** after verifying a protected complete database backup. It adds notification offer/context/navigation metadata, notice-key uniqueness, durable deduplication receipts, a foreign-key-cascading general push outbox, extended device tokens and unique token/installation claims. Older duplicate token claims are retired before unique indexes. V015?V018 were not dropped or rerun by this notification change.

The live legacy database has **no Flyway history table**. This was an explicit audited schema reconciliation, not a claim that Flyway recorded V019. No baseline or fabricated Flyway history was created. Both new device unique indexes and the outbox ON DELETE CASCADE constraint were checked after deployment. Additive tables/columns should not be dropped for an image rollback; review old-client device semantics before rollback.

Server-private audit locations (contents are not frontend artifacts):

- Database backup/audit: `/home/ec2-user/jobhub-backups/notification-release-20261216T163239Z/`.
- Runtime deployment audit: `/home/ec2-user/notification-release/20261216T164624Z/deployment.json`.
- Original Nginx configuration backup: `/home/ec2-user/notification-release/jobhub-nginx-before-20261216T165143Z.conf`.

## Regression verification

The clean full `mvn -q test` run passed **1,054 tests, zero failures, zero errors, one skipped Redis-dependent cross-server test, across 143 suites**. The subsequent package build passed. The source manifest has **785 entries including the POM**, all matching the working tree at build time.

Coverage includes transactional notification/outbox rollback, committed inbox retention despite push failure, per-device retry identity, invalid-token retirement, dismissal deduplication, filtering/ownership/read semantics, stable installation rotation/account switching, session binding, concurrent token claims and explicit registration submission/retry integration. Existing booking, authentication, reviewed-evidence and unrelated regression suites passed.

The first broad run had 26 test-setup errors from missing isolated-copy SQL fixtures and missing mocks in an intentionally database-free HTTP suite. These were corrected; reports were cleared before the clean final run above. Counts are not combined from failed runs.

Real-database integration used a guarded disposable **local MySQL 9.5** at 127.0.0.1:33119. Flyway applied V015?V019 to a synthetic minimal V014-compatible fixture and validated repeat migration/checksums. This does not reproduce every historical live row or certify concurrency on exact live MySQL 8.4. Live serial ownership/rotation tests on 8.4 passed; a full multi-instance 8.4 concurrency rehearsal remains outside this evidence. The disposable local database was shut down after verification; the existing system database was not modified.

Local artifacts: `target/notification-verification/source-manifest.json`, `regression-summary.json`, `artifact.json`, `target/surefire-reports`, `live-results.json` and `runtime-results.json`.

## Live compatibility evidence

**49 recorded checks passed** using dedicated synthetic Provider/foreign-Provider/Customer accounts only. This count includes authentication and cleanup checks. [Sanitized response bodies and statuses](PROVIDER_NOTIFICATION_LIVE_RESULTS.json) contain no access/refresh tokens, credentials, private URLs, financial details or document contents.

| Area | Live result |
|---|---|
| Provider and Customer inbox/count | 200 |
| Notification detail | 200; foreign owner 404 NOTIFICATION_NOT_FOUND |
| Category/type filtering | 200; invalid category 400 INVALID_NOTIFICATION_CATEGORY |
| Customer access to Provider inbox | 403 |
| Native bearer WebSocket | Successful 101 handshake; UNREAD_COUNT, PONG and committed NOTIFICATION received |
| Individual/repeated read | 200; stable readAt across repeat |
| Read all | 200 |
| Dismiss | 204; subsequent detail 404 |
| Same-key QA source retry | 200, one inbox row; dismissal receipt prevents recreation |
| Preferences GET/PUT/restore | 200 |
| Device registration/rotation | 200; stable device ID |
| Installation account switching | 200; previous-owner logout does not disable new owner |
| Foreign heartbeat / inactive heartbeat | 404 |
| Wrong device audience | 403 DEVICE_AUDIENCE_FORBIDDEN |
| Owned heartbeat/unregister | 200 |
| Customer registration and logout | 200 / 204; session-device cleanup |
| Non-admin test sending | 403 |
| Non-allowlisted test recipient | 403 TEST_RECIPIENT_NOT_ALLOWED |

The QA test sender is SUPER_ADMIN-only and deployment-allowlisted to the three dedicated test accounts. It does not create booking offers. The tested QA notice was dismissed; all three accounts were re-suspended, their sessions logged out, and a post-run database check confirmed **zero active QA devices**.

An initial browser-style Origin header was rejected by existing global CORS policy (403). Native mobile tests omit Origin; web clients must use an allowed origin. The next attempt exposed missing Nginx Upgrade forwarding (400). A narrowly scoped `/ws/` location with Upgrade/Connection headers, forwarded authorization and 75-second timeouts was added only to jobhub.conf, backed up, validated with nginx -t and reloaded. The final complete rerun passed. Other domain/proxy routes were preserved. The unused Redis health contributor was disabled for the explicitly local broadcast configuration; aggregate health now reports UP. This is not evidence of working Redis multi-instance fanout.

## Firebase and remaining release dependencies

- Firebase project bthere-40ee5 was reachable with the existing local credential. Provider Android package com.bthere.provider was registered; the public [google-services.json](firebase/provider/android/google-services.json) was retrieved.
- FCM HTTP v1 validation-only reached token validation and returned 400 INVALID_ARGUMENT for a synthetic token. This is **not a successful send** or device receipt. Direct Service Usage inspection was denied, so an explicit enabled-state flag was not verified.
- Google service-account key listing and replacement-key creation returned **403 PERMISSION_DENIED**. No replacement key was created and the old key was not revoked. The old exposed credential was not installed on the server. Secure secret-store deployment and old-key revocation require an authorized Google administrator/replacement credential.
- The actual iOS bundle ID, APNs key/Team ID/Key ID and an authorized real-device token have not been supplied. No iOS app/plist/APNs completion or real-device background/ringtone/terminated-state delivery is claimed.
- Actual Customer Firebase client configuration is unavailable. Shared backend recipient isolation is implemented, but shared Customer/Provider Firebase project compatibility is not yet proven.

General inbox/WebSocket frontend integration may proceed against the deployed contracts. **Push activation must wait** for safe credential rotation/configuration and real authorized Android/iOS verification. No test sent a push to a real user/device, created a fake offer, changed Customer live tracking or modified financial/approved-evidence data.

## Frontend contracts

- [Notification inbox and WebSocket](PROVIDER_NOTIFICATION_API.md)
- [General push and Firebase](PROVIDER_PUSH_NOTIFICATION_CONTRACT.md)
- [Booking alerts](PROVIDER_BOOKING_ALERT_CONTRACT.md)
- [Device registration and presence](PROVIDER_DEVICE_PRESENCE_API.md)
- [Synthetic booking FCM examples](PROVIDER_BOOKING_PUSH_EXAMPLES.json)

Known integration limits: no new reschedule/correction-request/campaign/MFA operations; fixed English server text; preferences are account-level, not per-category/device; no socket replay guarantee. Existing OFFLINE scheduled-matching behavior is preserved and documented. Push/heartbeat do not define dispatch eligibility. Inbox endpoints do not introduce ETags/If-Match; quoted evidence-revision ETags belong to the separate evidence contract.
