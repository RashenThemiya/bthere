# Explicit service-option enrollment API

Status: implemented locally, **not deployed to the testing server**. The 2026-12-15 follow-up adds atomic option-specific schedules. The user elected local work only; no deployment was attempted. V015 is required for initial submissions; the current build also includes later authentication/evidence migrations through V018. Inspect the target Flyway history and apply pending migrations before enabling that build. This document is a local implementation contract, not a claim about deployed endpoints.

## Scope and compatibility

Use v2 only for initial enrollment: a new service with selected options, additional options under an existing assignment, or explicitly resumed incomplete legacy options. Information, files and selections stay in the frontend's secure local draft until the user presses Submit application. Read-only schema/reuse calls remain available during setup. Creating a submission session, uploading its evidence and posting its final payload are all part of the Submit action.

The following existing endpoints retain their contracts and independent-save behavior:

- `POST /api/v1/providers/me/service-registrations`
- `POST /api/v1/providers/me/service-registrations/options`
- `POST /api/v1/uploads/documents`
- `GET /api/v1/providers/me/completion`
- Existing registered-service answers, qualifications, schedules and locations APIs.

V1 continues to have its historical completeness-derived `IN_REVIEW` behavior. Do not interpret it as proof of explicit v2 submission. No compatibility flag or legacy status backfill is introduced.

Approved-evidence replacement is a separate [reviewed revision API](PROVIDER_REVIEWED_EVIDENCE_API.md), not part of this initial enrollment. Existing v1 payloads/routes remain; mutation/review of an evidence target that has entered the new revision workflow returns 409 EVIDENCE_REVIEW_REQUIRED, preventing legacy bypass of pending review.

## Authentication and routes

Every v2 route requires `Authorization: Bearer <access-token>` and `SERVICE_PROVIDER`. Provider identity comes from the token; there is no writable provider/user ID. A foreign or nonexistent submission returns the same `404 SUBMISSION_NOT_FOUND`. Administrative roles cannot impersonate a provider through these endpoints.

Base: `/api/v2/providers/me/service-registration-submissions`

| Method | Path relative to base | Purpose | Success |
|---|---|---|---|
| POST | empty | Begin/recover selection session; requires `Idempotency-Key` | 200 Session |
| GET | `/by-key` | Recover a lost begin response; requires `Idempotency-Key` | 200 Session |
| GET | `/{submissionId}` | Read session and immutable success receipt | 200 Session |
| POST | `/{submissionId}/uploads` | Upload private evidence; multipart `file`, parameter `clientFileId` | 200 Upload |
| POST | `/{submissionId}/submit` | Atomically apply and explicitly submit the registration | 200 Receipt |

### Begin

Persist the idempotency key locally **before** sending this request. Use a fresh random UUID for each new application attempt. The key accepts 8–100 ASCII letters/digits, `_`, `-`.

```http
POST /api/v2/providers/me/service-registration-submissions
Idempotency-Key: 8c67f218-e10c-4d23-891a-7afdd43d8b82
Content-Type: application/json
```

```json
{
  "serviceId": 5,
  "optionIds": [12],
  "resumeLegacy": false
}
```

`serviceId` and nonempty unique `optionIds` are required. `resumeLegacy` defaults to false. IDs must refer to active options linked to this service; the option's configuration owner is resolved by the backend. Shared options already registered under another assignment cannot be registered twice.

```json
{
  "submissionId": "cd258b85-8288-44b0-935f-dfc81f030270",
  "state": "OPEN",
  "configurationRevision": "opaque-server-generated-sha256",
  "expiresAt": "2026-12-14T08:00:00Z",
  "receipt": null
}
```

The revision fingerprints service/option schemas, document definitions, applicable configuration and reusable provider data. Treat it as opaque. A change while the user is submitting produces `412 REGISTRATION_CHANGED`; begin a new session after refreshing and reviewing the data. The snapshot is intentionally conservative: unrelated configuration/provider changes can also require a refresh.

Beginning creates only submission metadata, not an assignment, selected option, provider document, answer, qualification, schedule, location or review-queue record.

### Upload

```http
POST /api/v2/providers/me/service-registration-submissions/cd258b85-8288-44b0-935f-dfc81f030270/uploads?clientFileId=identity_front_001
Content-Type: multipart/form-data
```

Multipart field `file` contains the bytes. `clientFileId` follows the same 8–100 character token rules as the begin key. Persist one stable ID per selected local file. The ID is scoped to this session.

```json
{
  "uploadId": "7b21e1d0-e13d-460d-94a2-22add59be4ca",
  "key": "providers/42/documents/registration/cd258b85-8288-44b0-935f-dfc81f030270/7b21e1d0-e13d-460d-94a2-22add59be4ca.pdf",
  "contentType": "application/pdf",
  "size": 245760,
  "expiresAt": "2026-12-14T08:00:00Z"
}
```

The server generates object keys. Allowed MIME types are PDF, JPEG, PNG and WebP; declared MIME and basic file signature must agree. Configured document-part and dynamic-field type/count/size limits are checked at submission as well. Basic signature validation is not antivirus scanning. No existing application malware-scanning pipeline was found; this change does not claim to add one.

Retry the same `clientFileId` with identical MIME and bytes to recover the same upload/key. Different bytes/MIME return `409 UPLOAD_RETRY_CONFLICT`. Temporary file references from another session, even owned by the same provider, are rejected by final submit. References from another provider are also rejected.

Uploads remain private in the existing private-document bucket. The existing authenticated `GET /api/v1/uploads/view-url?key=...` issues an authorized view URL; it does not make files public. Uploading alone does not create provider evidence records, change approval or enter review queues.

### Final request

The session ID is the final-submit idempotency scope; a second `Idempotency-Key` header is not used here. Send the exact saved revision and a `registration` object using the existing bulk DTO. Every listed top-level collection/object is required except `availability`; use `[]` for genuinely inapplicable or implicitly reused collections.

New-service example, assuming option 12 is online, location/availability are disabled and there are no mandatory documents, skills, qualifications or dynamic answers:

```json
{
  "configurationRevision": "opaque-server-generated-sha256",
  "registration": {
    "service": {"providerTypeId": 5, "experienceYears": 4},
    "options": {"optionIds": [12]},
    "languages": {"languages": ["SINHALA", "ENGLISH"]},
    "skills": {"skillIds": []},
    "documents": [],
    "certificates": [],
    "education": [],
    "availability": null,
    "unavailableDates": [],
    "serviceAreas": [],
    "requirements": {"submissions": []}
  }
}
```

Additional-option example: begin with `serviceId: 5`, `optionIds: [18]`, then send the same envelope with `options.optionIds: [18]`, `experienceYears: null`, and `languages.languages: []`. The backend finds and reuses the existing assignment. Omitted existing information is reused, not cleared. Only requested options are enrolled; historical sibling options, including inactive ones, remain registered. Do not include old options simply to preserve them.

| Registration field | Rules |
|---|---|
| `service.providerTypeId` | Must equal session serviceId |
| `service.experienceYears` | Optional, 0–100; for an existing assignment omit/null or send unchanged value |
| `options.optionIds` | Must exactly match the session's unique selection |
| `languages.languages` | SINHALA/ENGLISH/TAMIL; on an existing assignment empty reuses old values, otherwise send the unchanged set |
| `skills.skillIds` | Configured skills, at most 100; additive only, preserving existing review metadata |
| `documents` | New applicable document categories only; omit existing categories to reuse their current records |
| `certificates`, `education` | New additive qualification records; existing records are not edited/deleted |
| `availability` | Optional common input when top-level optionSchedules is omitted/empty; parent/sibling schedules are untouched |
| `unavailableDates` | Applied only to requested options; existing inherited dates follow the existing option-schedule semantics |
| `serviceAreas` | Only requested option IDs, unique option/delivery-mode group; configured physical delivery modes require locations |
| `requirements.submissions` | Applicable typed answers, action omitted or SET; initial enrollment cannot CLEAR/OVERRIDE an existing answer |

Multiple selected options can now have independent schedules and unavailable dates **within one atomic application submission**. Do not split an application into separate submissions to express different schedules. Add optional `optionSchedules` beside `configurationRevision` and `registration`; it is a v2-only extension and does not change the v1 bulk DTO.

```json
{
  "configurationRevision":"opaque-server-generated-sha256",
  "registration":{
    "service":{"providerTypeId":5,"experienceYears":4},
    "options":{"optionIds":[12,18]},
    "languages":{"languages":["SINHALA"]},"skills":{"skillIds":[]},
    "documents":[],"certificates":[],"education":[],"availability":null,
    "unavailableDates":[],"serviceAreas":[],"requirements":{"submissions":[]}
  },
  "optionSchedules":[
    {
      "optionId":12,
      "availability":{"availableAnyDay":false,"availableAnyTime":false,"weeklySlots":[
        {"dayOfWeek":"MONDAY","startTime":"09:00:00","endTime":"12:00:00"}
      ]},
      "unavailableDates":[]
    },
    {
      "optionId":18,
      "availability":{"availableAnyDay":false,"availableAnyTime":false,"weeklySlots":[
        {"dayOfWeek":"FRIDAY","startTime":"14:00:00","endTime":"18:00:00"}
      ]},
      "unavailableDates":[{"date":"2027-01-01","reason":"Unavailable"}]
    }
  ]
}
```

This example assumes availability is enabled and no location, qualification, document or answer requirements apply. Use actual schema/configuration and begin the session with both option IDs. If optionSchedules is nonempty, it must contain exactly one entry for every selected option, with no duplicate/foreign IDs; every entry requires availability and an unavailableDates list. Common registration.availability must then be null and common unavailableDates empty. Omission/empty optionSchedules retains the earlier common-input behavior. Mixed/invalid coverage returns 400 REGISTRATION_INVALID with optionSchedules errors.

Maximum: 100 optionSchedules, each with up to 100 weekly slots and 366 unavailable dates. Existing schedule validation applies: availableAnyDay requires availableAnyTime and no weekly slots; otherwise select at least one weekly slot; timed slots need start before end. Invalid schedule/date/required data on any option rolls back the entire assignment, all selected options, schedules, locations and submission receipt. Success is one unchanged Receipt containing all option IDs. Retry the entire saved payload against the same submissionId; changed schedules on an already committed submission return IDEMPOTENCY_CONFLICT. Parent and historical sibling schedules remain untouched.

Dynamic answer formats:

```json
{
  "submissions": [
    {"fieldId": 31, "value": "Example text"},
    {"fieldId": 32, "value": 5},
    {"fieldId": 33, "value": true},
    {"fieldId": 34, "value": "CONFIGURED_SELECT_VALUE"},
    {"fieldId": 35, "value": ["CONFIGURED_CHOICE_A", "CONFIGURED_CHOICE_B"]},
    {"fieldId": 36, "value": {"files": ["<key returned by this session upload>"]}}
  ]
}
```

Use actual field schema IDs/types/choices. Upload fields also accept an array of key strings, or file objects containing `key`. Required/conditional fields, profile-backed fields, configured choices and configured file counts are evaluated using the existing domain rules. Profile-backed answers are read from the provider profile; do not submit duplicate answers for them. Optional client defaults do not satisfy a required answer until supplied or resolved from eligible existing data.

Single-file document:

```json
{
  "documentTypeId": 3,
  "documentName": "Professional registration",
  "documentNumber": "EXAMPLE-001",
  "documentKey": "<key returned by this session upload>",
  "issuedDate": "2025-01-01",
  "expiryDate": "2028-01-01"
}
```

Multipart document (configured codes, counts, MIME types and date modes are authoritative):

```json
{
  "documentTypeId": 4,
  "parts": [
    {"code": "FRONT", "documentKeys": ["<front upload key>"]},
    {"code": "BACK", "documentKeys": ["<back upload key>"]}
  ],
  "issuedDate": "2025-01-01",
  "expiryDate": "2028-01-01"
}
```

Do not combine `documentKey` with multipart `parts`. Each configured required part must be supplied. A file cannot satisfy multiple parts. Provided expired documents/certificates are rejected; evidence approval is a separate step.

Certificate fields: required `name`, `issuingOrganization`, `documentKey`; optional `certificateNumber`, `issuedDate`, `expiryDate`. Education fields: required `qualificationName`, `instituteName`; optional `fieldOfStudy`, `startDate`, `completionDate`, `result`, `documentKey`. Date range validation and section REQUIRED/OPTIONAL/DISABLED configuration come from existing qualification services.

Schedule example:

```json
{
  "availableAnyDay": false,
  "availableAnyTime": false,
  "weeklySlots": [
    {"dayOfWeek": "MONDAY", "startTime": "09:00:00", "endTime": "17:00:00"}
  ]
}
```

`availableAnyDay: true` requires `availableAnyTime: true` and no weekly slots. Otherwise provide weekly slots; timed slots need start before end. Unavailable dates use `{"date":"2027-01-01","reason":"Unavailable"}` and cannot be in the past.

Location example:

```json
{
  "optionId": 18,
  "deliveryMode": "CUSTOMER_TO_PROVIDER",
  "locations": [{
    "locationName": "Example Clinic", "country": "Sri Lanka",
    "province": "Western", "district": "Colombo", "city": "Colombo",
    "latitude": 6.9271, "longitude": 79.8612,
    "radiusKm": null, "capacity": null
  }]
}
```

Latitude −90–90, longitude −180–180; supplied radius 0.1–500 km; supplied capacity ≥1. Delivery-mode configuration decides required/allowed location behavior. Location names must be unique within their group. Existing location validation is reused.

### Receipt and the three independent concepts

An illustrative complete success receipt for an existing service with one newly selected option and no outstanding evidence requirements:

```json
{
  "submissionId": "cd258b85-8288-44b0-935f-dfc81f030270",
  "submissionState": "SUBMITTED",
  "submittedAt": "2026-12-13T08:03:00Z",
  "assignmentId": 14,
  "optionIds": [18],
  "providerOptionIds": [27],
  "setupComplete": true,
  "verificationStatus": "PENDING",
  "completion": {
    "profileCompleted": true,
    "marketSelected": true,
    "serviceSelected": true,
    "allActiveServicesApproved": false,
    "completionPercentage": 75,
    "nextStep": "COMPLETE_SERVICE_REQUIREMENTS",
    "services": [{
      "assignmentId": 14,
      "serviceTypeId": 5,
      "serviceName": "Example service",
      "documentsCompleted": true,
      "skillsCompleted": true,
      "certificatesCompleted": true,
      "educationCompleted": true,
      "availabilityCompleted": true,
      "serviceAreasCompleted": true,
      "optionsCompleted": false,
      "customRequirementsCompleted": true,
      "verificationStatus": "PENDING",
      "effectiveStatus": "ACTIVE",
      "setupState": "COMPLETE",
      "commonOutstanding": [],
      "options": [{
        "providerOptionId": 27,
        "optionId": 18,
        "assignmentId": 14,
        "registeredUnderAssignmentId": null,
        "configurationServiceTypeId": 5,
        "linkedServiceTypeIds": [5],
        "setupState": "COMPLETE",
        "verificationStatus": "PENDING",
        "adminStatus": "PENDING",
        "providerStatus": "ACTIVE",
        "outstanding": [],
        "actions": ["VIEW_STATUS", "EDIT"],
        "editPolicy": {"canEditCommon": true, "canEditOptionFields": true, "reason": null}
      }],
      "editPolicy": {"canEditCommon": true, "canEditOptionFields": true, "reason": null}
    }]
  }
}
```

The `completion.services` array includes every current service, with common/per-option outstanding review items and edit policies. This example assumes there is only one service and no approved sibling. `completionPercentage` and `nextStep` retain legacy approval-sensitive meanings and must not drive a second submission. For an approved existing parent, its verification can instead remain APPROVED while the receipt's requested-option verification is PENDING.

- `setupComplete` means applicable information for the requested options was present/valid at successful submit. Pending evidence is allowed; missing, rejected and expired mandatory requirements are not.
- `submissionState: SUBMITTED` means the explicit final operation committed. Merely completing a draft or uploading a file cannot produce this state.
- `verificationStatus` describes requested options' verification at commit, not the existing parent assignment's approval. It normally remains PENDING until authorized verification. No new booking-ready flag is invented.

Receipt/readback is an immutable commit snapshot; later admin reviews do not rewrite it. Read the existing completion endpoint for current verification/management state. An approved parent can coexist with a pending new option; the new option remains ineligible for bookings.

## Shared records and approved services

Reuse is implicit and ownership-checked through the authenticated provider and existing domain queries. Omit existing documents, qualifications and reusable answers; no arbitrary foreign document/record ID or committed raw file key can be attached as new evidence in v2. Required shared records may satisfy requirements according to existing approval, expiry, type and reuse-scope rules.

New documents are permitted only for previously absent, applicable document categories. An existing category returns `409 SHARED_DOCUMENT_REPLACEMENT_REQUIRES_REVIEW`. Existing assignment answers can be repeated unchanged, but cannot be replaced through enrollment; writes affecting common or sibling-option fields are rejected. Existing skills are preserved and only missing configured selections are added. Qualifications are additive. Existing approved identity verification is preserved when a new document category is added.

V2 option rows carry `initial_submission_id`. Parent approval calculations exclude pending/rejected v2 additions when an approved sibling exists, while legacy option rows retain their previous behavior. New-option review cannot approve v2 evidence prematurely: `409 REGISTRATION_EVIDENCE_PENDING` instructs the verifier to review required evidence first. Provider/admin restrictions continue to apply. Booking acceptance still requires the selected option's actual approval and active statuses; existing booking records are never updated by submission.

**Not implemented here:** a general revision-and-promotion mechanism for replacing approved provider-wide documents or common/customer-visible answers. Such replacements are rejected by this enrollment API, rather than replacing effective approved records. Existing independent management APIs retain their existing behavior, including their pre-existing approved-answer editing limitations. See the separate follow-up document. This is a remaining part of the broader requested lifecycle, not a claimed completed feature.

## Idempotency, retries and recovery

Begin keys are scoped to authenticated user + this operation. The same key and selection (option IDs normalized to a set) returns the original session, including after submission. Different service/selection/resume mode with that key returns `409 IDEMPOTENCY_CONFLICT`.

Final submission is serialized on its persisted session row, then on the provider row. Successful payloads are fingerprinted by canonical JSON object-key ordering. Array order remains significant; preserve the original final JSON for network retries. Repeating a committed identical payload returns the stored receipt, even after the upload session expires or configuration later changes. A different committed payload returns `409 IDEMPOTENCY_CONFLICT`. Validation failures do not bind a successful receipt or create registration records; an OPEN session can accept a corrected payload while its revision and uploads remain valid.

Upload retry identity is independent: session + clientFileId + SHA-256 bytes + MIME. Retrying after a lost upload response returns the same upload record.

Recovery sequence:

1. Save begin key, session ID, revision, client file IDs, upload results and final JSON in secure local storage.
2. If begin response is lost, GET `/by-key` with its original header, or repeat begin.
3. If final response is lost, GET `/{submissionId}`. SUBMITTED + receipt proves this exact operation committed; reconcile canonical assignment/provider-option IDs from it.
4. If OPEN, retry the same final payload. GET can wait behind an in-progress transaction; a timeout does not prove failure.
5. If validation fails, show structured errors and retain the local draft. Registration changes were rolled back. READY uploads remain reusable in this session until expiry.
6. If EXPIRED, retain local data, begin with a new key and re-upload evidence to that new session. Never attach the old session's raw keys.
7. For `412`, refresh schemas/shared data, review again and start a new session. Do not silently overwrite a changed registration.
8. For transient `503` or an ambiguous transport/500 error, read back and retry the same operation. Do not blindly create a new key after an unknown outcome.

Session states are OPEN, SUBMITTED (terminal success), EXPIRED (terminal unused session). There is no asynchronous approval promise or background pending registration commit. A validation error is an unsuccessful attempt within an OPEN session. Contention retries run at most three transactions; persistent contention returns `503 REGISTRATION_RETRYABLE`.

Successful receipts/idempotency records are retained without an automatic purge in this implementation; expiry applies to unused uploads, not receipts. No short TTL silently permits a duplicate old submission. An account-data retention/deletion policy must account for these tables before production rollout.

## Transaction and storage boundary

Final registration uses the application's JPA transaction manager and shared datasource at SERIALIZABLE isolation. Domain services join that transaction. Canonical assignment/option rows, answers, evidence metadata, schedules, locations, upload COMMITTED states, payload fingerprint and receipt commit together. Missing requirements are evaluated after staging all changes and before commit; any error rolls back the full database registration. Intermediate approval recomputations are uncommitted and no registration notifications are emitted by these reused services.

Object storage is **not** rolled back by the database. Before upload, a RESERVED metadata row and server-generated key are durably committed. The object is written while the session is locked, then metadata becomes READY. A crash or storage/DB failure leaves a known reservation; retry uses the same bytes/key or cleanup reconciles it. Successful final submit marks only actually referenced READY uploads COMMITTED; unused extras remain eligible for cleanup after session expiry.

Cleanup runs hourly by default and serializes on the same session row. It checks existing document/part, certificate, education and dynamic-answer references, never deletes a COMMITTED upload, and retries failed storage deletions on a later pass. A delete that succeeds before its DB state update rolls back is harmless to retry. No bucket-wide lifecycle rule is installed; do not add a blanket prefix-expiration rule because committed objects intentionally retain their keys.

Private objects remain at their existing keys after commit. Metadata claiming, not an object copy/rename, promotes them. Committed evidence is not expired by this worker. Existing legacy object paths are outside the cleanup namespace.

## Limits

| Setting | Default | Meaning |
|---|---|---|
| `registration.session-hours` | 24 | Upload/session lifetime |
| `registration.max-upload-bytes` | 10485760 | Per-file v2 upload bytes |
| `registration.max-session-files` | 100 | Files/reservations per session |
| `registration.max-session-bytes` | 104857600 | Total reserved bytes per session |
| `registration.max-open-sessions` | 10 | Unexpired OPEN sessions per provider |
| `registration.cleanup-ms` | 3600000 | Cleanup delay |

The existing servlet multipart file/request settings still apply (default 10 MB each); multipart overhead can make the effective file ceiling lower. The storage service's existing 100 MiB ceiling also remains. Dynamic/part schema limits can be lower. No image recompression is performed by this private-document flow.

Final collection ceilings: 100 selected options, documents, certificates, education records or weekly slots; 300 service-area groups; 100 locations/group; 500 answer entries; 366 unavailable dates. Configured stricter limits and existing DTO constraints also apply (including 100 skills). The request is synchronous.

## Errors

Spring ProblemDetail is used. Bean validation paths include the outer `registration.` prefix. Domain validations use section/option/field paths where available; existing authorization/not-found errors retain their domain code. Validation can report the first invalid section rather than every possible error in the request.

```json
{
  "type": "about:blank",
  "title": "Invalid request value",
  "status": 400,
  "detail": "Complete all applicable requirements before submitting",
  "code": "REGISTRATION_NOT_READY",
  "errors": {
    "option[18].FIELDS.fields[31]": "MISSING",
    "option[18].SERVICE_AREAS": "MISSING"
  }
}
```

```json
{
  "type": "about:blank",
  "title": "Conflict",
  "status": 409,
  "detail": "Submission already committed with another payload",
  "code": "IDEMPOTENCY_CONFLICT"
}
```

| HTTP | Codes / behavior |
|---|---|
| 400 | VALIDATION_FAILED, REGISTRATION_INVALID, REGISTRATION_NOT_READY, SERVICE_UNAVAILABLE, OPTION_UNAVAILABLE, FIELD_NOT_FOUND, UPLOAD_NOT_IN_SESSION; inherited domain validation errors |
| 401 | Missing/invalid authentication, existing security error format |
| 403 | Wrong role, PROVIDER_RESTRICTED, existing registration/option restrictions |
| 404 | SUBMISSION_NOT_FOUND; inherited missing resources |
| 409 | IDEMPOTENCY_CONFLICT, UPLOAD_RETRY_CONFLICT, OPTION_ALREADY_REGISTERED, OPTION_ALREADY_SUBMITTED, SUBMISSION_CLOSED, SHARED_DOCUMENT_REPLACEMENT_REQUIRES_REVIEW |
| 410 | SUBMISSION_EXPIRED |
| 412 | REGISTRATION_CHANGED |
| 413 | FILE_TOO_LARGE (v2 or servlet multipart limit) |
| 429 | SUBMISSION_SESSION_LIMIT |
| 503 | REGISTRATION_RETRYABLE, UPLOAD_RETRYABLE; read back before retrying ambiguous requests |

## Legacy resume

Existing registrations are not automatically migrated, re-enrolled or marked explicitly submitted. For an owned, unapproved legacy option, begin with `resumeLegacy: true`. This reuses its parent/option identities, preserves siblings and accepts missing information through the same atomic operation. An option already carrying a successful explicit receipt cannot be submitted again through a fresh session. Approved options cannot use this path. Existing approved/shared evidence is reused by omission.

Resume is additive: conflicting existing answers, replacement documents or changed parent languages/experience require their management/revision lifecycle; rejected existing evidence must be corrected through supported management operations before resuming. Resuming is not authorization to edit approved data.

## Migration, verification and deployment

`V015__registration_submission.sql` adds nullable `provider_service_option.initial_submission_id` and two tables: `provider_registration_submission`, `provider_registration_upload`. No existing rows or statuses are rewritten. Database tables and object storage require normal backups. Apply through the existing Flyway deployment procedure; the JDBC session tables are not generated by Hibernate's entity schema update.

Verified on 2026-12-15: the final full Maven run passed **1,021 tests, zero failures/errors, one Redis-dependent skip**. Initial-submission integration now has 19 passing cases, including atomic independent schedules and full rollback when one option is invalid. Real MySQL 9.5 transactions/concurrency and actual Flyway V015–V018 application/repeat validation were exercised locally; the broader regression suite also includes H2 cases. Private storage is mocked in these tests, not a live S3 smoke test. `git diff --check` passed.

The MySQL migration fixture is synthetic and does not reproduce staging's complete schema or certify its exact RDS version. See [the verification record](PROVIDER_REGISTRATION_VERIFICATION.md) for the tested source manifest, artifacts, detailed results and remaining checks.

Deployment: **not deployed by this task**. The user selected local work only. No live database migration, storage or IAM changes were performed. Testing-server schema reconciliation/migration, actual private bucket and cleanup permissions, live object-store smoke tests and verification on the exact staging MySQL/app deployment remain release checks. Frontend integration must wait for a deployed/testing-server contract confirmation.
