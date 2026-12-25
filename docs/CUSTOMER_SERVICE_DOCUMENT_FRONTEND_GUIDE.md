# Customer app: service eligibility and document submission

Written for the Customer Flutter developer. It says exactly which endpoints to call, what they return, and where the
backend has gaps. Written 2026-12-25; updated the same day with the backend fixes for D1–D6.

> **Two versions are described here.**
> - **Deployed** (staging, `0b2b647`): the behaviour in the main sections.
> - **🆕 Local, not deployed**: fixes for D1, D2, D3, D4, D5 and D6, built and tested locally but **not committed or
>   deployed**. Each 🆕 box says what changes. Until it is deployed, the app must handle both. Start with
>   [§0](#0--whats-new-local-not-deployed).

Every path starts with `/api/v1`. All customer endpoints need a customer Bearer token, and a customer profile must
exist first; without one you get `404 "Complete the customer profile first"`.

## How sure each answer is

| Tag | Meaning |
| --- | --- |
| ✅ Staging | Checked on staging |
| ✅ Code | Read in the deployed source and/or its automated tests; not checked on staging |
| ⚠️ Partial | Works in part, or couldn't be confirmed |
| ❌ Missing | Not supported; needs backend work |

The deployed code is commit `0b2b647`, the current `master` (checked on 2026-12-22). **Nothing in this guide was
checked on staging.** No uploads were allowed, review would change data, and staging has no customer with
documents. So everything is ✅ Code unless marked otherwise.

---

## 0. 🆕 What's new (local, not deployed)

| # | Fix | Status | What the app gets |
| --- | --- | --- | --- |
| D1 | Identical resubmission is a no-op | ✅ Built + tests, ❌ not deployed | A retry no longer restarts review or bumps `answerVersion` |
| D4 | Optional `expectedAnswerVersion` / `expectedDefinitionVersion` | ✅ Built + tests, ❌ not deployed | A stale edit gets a structured 409 instead of overwriting |
| D6 | Customer uploads checked by their actual content | ✅ Built + tests, ❌ not deployed | Mislabelled or damaged files rejected with a `code` |
| D3 | One upload limit: 10 MiB per file, 11 MB per request | ✅ Built + tests, ❌ not deployed | `upload.maximumFileSizeBytes`; a full 10 MiB file now fits |
| D2 | Document notifications (inbox + FCM) | ✅ Built + tests, ❌ not deployed | 5 event types (§12) |
| D5 | Upload tracking + cleanup worker | ✅ Built + tests; **cleanup OFF** by default | Nothing deleted until separately approved |
| D7 | Retention policy | 📄 Proposal only (§13) | Needs approval; nothing deleted |
| D8 | HEIC, history, withdraw, remove | 📄 Assessed (§16) | Deferred |

**Files changed:**
- `CustomerRequirementsService`, `CustomerRequirementsApi.Entry`;
- `S3PrivateDocumentService` and the new `FileSignatures`;
- the new `CustomerDocumentNotices`, `CustomerDocumentLifecycle`, `CustomerDocumentWorker`,
  `CustomerDocumentUpload` (+ repository);
- `GeneralNoticeCatalog`, `GeneralNoticeWriter` and `BookingPushGateway` (context fields), `GlobalExceptionHandler`
  (structured 409);
- `ProfileOverviewApi.UploadRules`, `CustomerRepository.lockById`, and `application.properties`.

**Database:** one additive migration, `V021__customer_document_upload.sql` (new table only). No existing table
changes, no data changes, nothing deleted.

**Tests:** full suite **1091 run, 0 failures, 2 skipped** (was 1069). 22 new tests:
- `CustomerRequirementsServiceTest`: 10 (idempotency, versions, lock, notices);
- `FileSignaturesTest`: 7;
- `CustomerDocumentLifecycleTest`: 5.

**Provider workflows:** unchanged. Content checks apply only to customer uploads. Provider upload behaviour and
provider tests are untouched.

### 🆕 Frontend changes needed once this is deployed

1. Send `expectedAnswerVersion` with every PUT entry: the `answerVersion` you last read, or `0` if nothing was
   submitted. Optionally also send `expectedDefinitionVersion`.
2. Handle **409 `SUBMISSION_VERSION_CONFLICT`** and **409 `REQUIREMENT_DEFINITION_CHANGED`**: re-read
   `GET /documents/{requirementId}`, show the latest state, and let the customer decide.
3. After a lost response, **send the same PUT again**. It's now safe: an identical retry returns the stored answer
   unchanged.
4. Use `upload.maximumFileSizeBytes`. Handle the upload codes `FILE_TOO_LARGE` (413), `UNSUPPORTED_FILE_TYPE`,
   `INVALID_FILE_CONTENT` and `FILE_CONTENT_MISMATCH` (400).
5. Set the `Content-Type` of each file part to the file's real type.
6. Handle the 5 `CUSTOMER_DOCUMENT_*` notification types (§12), open the document screen, and re-read.
7. Uploads not submitted within 7 days **may** be removed later, once cleanup is approved. Don't keep unsubmitted
   keys longer than that.

---

## Summary: release blockers and main findings

| # | Finding | Severity |
| --- | --- | --- |
| D1 | 🆕 *Fixed locally.* **Sending the same submission again restarts review.** `PUT /requirement-submissions` has no idempotency check: an identical retry sets the status back to `PENDING` and clears an approval. | 🔴 Blocker (small backend change) |
| D2 | 🆕 *Fixed locally (document events).* **No notifications** for approval, rejection, expiry or eligibility changes. The app must poll. | 🔴 Blocker for a good user experience (backend change) |
| D3 | 🆕 *Fixed locally.* **The real upload limit is 10 MiB per request**, multipart overhead included. The "100 MB" in code and docs never applies. | 🟠 Fix the docs; the app must enforce it |
| D4 | 🆕 *Fixed locally.* **No two-device conflict check.** The last submission wins; there's no `expectedAnswerVersion`. | 🟠 Backend change |
| D5 | 🆕 *Tracking built; cleanup off until approved.* **Uploaded but unsubmitted files are never deleted** (no S3 cleanup rule for customer files). | 🟠 Privacy and cost |
| D6 | 🆕 *Content check fixed locally; virus scan proposed.* **No virus scan, and file type is checked only from the uploader's `Content-Type`**, not the file bytes. | 🟠 Security |
| D7 | **No retention period**: submissions and files stay after account deletion, with no end date. | 🟠 Legal / Play policy |
| D8 | No HEIC support, no way to withdraw a submission, no version history. | 🟡 |

**What already works:**
- Eligibility is checked again by the server at every search and booking.
- Files are private and owner-checked.
- One approved document covers every service that needs it.
- Changing one file sends dependent approvals back for review.

---

## 1. Service eligibility and access

### Endpoints

| Use | Endpoint | Returns |
| --- | --- | --- |
| Catalog cards (each has `access`) | `GET /customers/me/services`, `GET /customers/me/services/{serviceTypeId}/options`, `GET /customers/me/home/service-preview` | `{service or option, access}` |
| **Authoritative check for one option** | `GET /customers/me/eligibility?serviceTypeId=1&optionId=1` | `Eligibility` |
| Everything the option needs, with status | `GET /customers/me/requirements?serviceTypeId=1&optionId=1` | `FormItem[]` (§2) |

`optionId` requires `serviceTypeId`. An unknown or inactive service or option returns **404**.

**`GET /eligibility`**

```json
{"eligible": false,
 "reasons": [
   {"code": "MISSING", "requirementCode": "CG_NIC_COPY", "message": "NIC copy: MISSING"},
   {"code": "PENDING", "requirementCode": "CG_MEDICAL_LETTER", "message": "Medical letter: PENDING"}]}
```

**`access` on catalog cards**

```json
{"status": "NEEDS_DETAILS", "action": "COMPLETE_REQUIREMENTS",
 "eligibility": {"eligible": false, "reasons": [ ... same as above ... ]}}
```

### Access statuses

Each `status` is worked out from `reasons`, using the first rule that matches (✅ Code,
`CustomerDiscoveryService.access`):

| `status` | `action` | When | What the app does |
| --- | --- | --- | --- |
| `ELIGIBLE` | `CONTINUE` | No reasons | Continue to booking |
| `RESTRICTED` | `VIEW_REQUIREMENTS` | Any reason is `MINIMUM_AGE` | Show "not available for your age". Documents can't fix this. |
| `PENDING_REVIEW` | `WAIT_FOR_REVIEW` | **All** reasons are `PENDING` | "Under review"; disable booking |
| `REJECTED` | `COMPLETE_REQUIREMENTS` | Any reason is `REJECTED` | Show the reasons and open the editor |
| `NEEDS_DETAILS` | `COMPLETE_REQUIREMENTS` | Everything else (`MISSING`, `EXPIRED`, date-of-birth problems) | Open the editor |

**Reason codes:**
- Document or field problems: `MISSING`, `PENDING`, `REJECTED`, `EXPIRED`.
- Age-rule problems: `DATE_OF_BIRTH_UNVERIFIED`, `INVALID_DATE_OF_BIRTH`, `MINIMUM_AGE`.

The first group can be fixed by submitting; `MINIMUM_AGE` can't.

**Missing documents vs. other limits:** look at the reason codes. `MISSING`, `EXPIRED` or `REJECTED` together with
a `requirementCode` means a document or field is needed. `MINIMUM_AGE` is a hard limit.

**The server checks eligibility on its own** at provider search (`POST /provider-search`), direct bookings, and
booking-request creation. Failure returns **403** with the same `eligibility` object (✅ Code + test
`bookingGuardReturnsStructuredFailure`, `CustomerBookingEligibilityTest`).

**After submitting or being approved,** `GET /eligibility` is the source of truth. It's calculated live on every
call, with no cache.

## 2. Document requirements for an option

### Endpoints

| Use | Endpoint | Covers |
| --- | --- | --- |
| Everything for one option (documents **and** non-file fields like date of birth) | `GET /customers/me/requirements?serviceTypeId=&optionId=` | `FormItem[]` |
| **Editor setup for one document** (includes upload rules) | `GET /customers/me/documents/{requirementId}` | `Document` |
| Profile "My documents" | `GET /customers/me/documents` | `Document[]` (§11) |

**This solves the "scoped requirement without enough metadata" problem.** Build the list from `/requirements`.
Before opening the editor for a file requirement, call `GET /documents/{requirementId}`: it gives `upload` rules
the editor can trust. For non-file fields (DATE, TEXT, SELECT…) `/requirements` is enough.

**A new option-specific requirement:** both `/requirements` (for that option) and `/documents` list it straight away
as `MISSING`, as long as its target service or option is active (✅ Code + test
`profileListsEveryActiveDocumentOnce…`). If your app's account list didn't show it, the app was probably reading an
older or cached list.

**`FormItem`** (from `/requirements`)

```json
{"requirement": {
   "requirementId": 12, "definitionVersion": 2, "status": "ACTIVE",
   "definition": {"code": "CG_NIC_COPY", "label": "NIC copy", "description": "Both sides, clearly readable",
     "fieldType": "DOCUMENT_UPLOAD", "required": true, "verificationMode": "DOCUMENT_REVIEW", "blocksBooking": true,
     "targets": [{"scope": "OPTION", "serviceTypeId": 1, "optionId": 1}], "evidenceCodes": [], "choices": [],
     "minimumFiles": 1, "maximumFiles": 2, "maximumFileSizeMb": 5, "allowedFileTypes": ["PDF","JPG","PNG"],
     "displayOrder": 10}},
 "submission": null, "status": "MISSING", "statusReason": "NOT_SUBMITTED", "actionRequired": true}
```

**`Document`** (from `/documents/{requirementId}`)

```json
{"requirementId": 12, "code": "CG_NIC_COPY", "name": "NIC copy", "fieldType": "DOCUMENT_UPLOAD",
 "required": true, "blocksBooking": true,
 "services": [{"scope": "OPTION", "serviceTypeId": 1, "serviceName": "Caregiver", "optionId": 1, "optionName": "Hospital Caregiver"}],
 "status": "MISSING", "submissionId": null, "reviewedAt": null, "expiresOn": null, "rejectionReason": null,
 "description": "Both sides, clearly readable", "verificationMode": "DOCUMENT_REVIEW",
 "statusReason": "NOT_SUBMITTED", "actionRequired": true,
 "upload": {"minimumFiles": 1, "maximumFiles": 2, "maximumFileSizeMb": 5,
            "allowedFileTypes": ["PDF","JPG","PNG"], "allowedContentTypes": ["application/pdf","image/jpeg","image/png"],
            "uploadEndpoint": "/api/v1/uploads/documents"},
 "fileKeys": [], "definitionVersion": 2, "submittedDefinitionVersion": null, "answerVersion": null}
```

**What each part means**

| Topic | Answer |
| --- | --- |
| ID | `requirementId` (number) and `code` (permanent text ID). Both stay the same across edits. |
| Text | `label`/`name` and `description`. There's no separate "instructions" field. |
| Required or optional | `required`. `blocksBooking: true` means it affects eligibility. A field that is required but doesn't block booking is collected without gating. |
| Field types | `TEXT, TEXTAREA, NUMBER, BOOLEAN, DATE, TIME, PHONE, EMAIL, SELECT, MULTI_SELECT, IMAGE_UPLOAD, DOCUMENT_UPLOAD, FILE_UPLOAD` |
| Review | `verificationMode`: `NONE` (accepted straight away), `ADMIN_REVIEW`, `DOCUMENT_REVIEW` |
| File types | `PDF, JPG, PNG, WEBP`. `IMAGE_UPLOAD` never allows PDF. An empty list means all four are allowed. |
| File count | `minimumFiles` / `maximumFiles`; both default to 1 when null |
| Size | `upload.maximumFileSizeMb` is already capped by the server limit. Use it, but see §3. |
| Expiry date | Optional `expiresOn` sent with the submission. Nothing says whether a requirement *needs* one. ❌ |
| Document number, issue date | ❌ No fields for these. Admins add them as separate TEXT or DATE requirements if needed. |
| Conditions | ⚠️ Only one kind: `evidenceCodes`. A requirement can depend on other uploads, and `/requirements` adds them to the list automatically. There's no "show if answer = X". |
| Market | ❌ Requirements apply to every market. Targets are `GLOBAL`, `SERVICE` or `OPTION`. |
| Never submitted | `status: MISSING`, `statusReason: NOT_SUBMITTED`, `submission: null` |

## 3. Uploading files

`POST /uploads/documents`, `multipart/form-data`, **one file per request**, field name **`file`**, Bearer token.
There are no other fields or special headers. The server picks the key.

**`200`**

```json
{"key": "customers/5/documents/3f2a…-…-….pdf", "url": "s3://<bucket>/customers/5/documents/3f2a….pdf",
 "contentType": "application/pdf", "size": 482113}
```

Keep `key`. Ignore `url`: it's an internal storage address, not a link you can open.

**Limits actually enforced** (this settles the 100 MB / 10 MB / 10 MiB conflict)

| Layer | Limit | Result when exceeded |
| --- | --- | --- |
| Spring multipart (`UPLOAD_MAX_FILE_SIZE` / `UPLOAD_MAX_REQUEST_SIZE`, default `10MB`; staging sets neither) | **10 MiB = 10,485,760 bytes**, for the file *and* the whole request | **413** `code: FILE_TOO_LARGE` |
| Upload service check | 100 MB | Never reached, because the 10 MiB limit applies first |
| Requirement `maximumFileSizeMb` | Set by the admin (null = 100) | Checked at **submission**: 400 "File type or size is not allowed: CODE" |
| Load balancer (AWS ALB) | No body-size limit | n/a |

**App rule:** keep each file **≤ min(`upload.maximumFileSizeMb` MiB, 9.5 MiB)**. That leaves room for the
multipart overhead.

> 🆕 **Upload policy after the local fix (D3, D6)**
>
> | Item | Value |
> | --- | --- |
> | Largest file | **10,485,760 bytes (10 MiB)** |
> | Largest multipart request | **11 MB (11,534,336 bytes)**, so a full 10 MiB file fits |
> | Per requirement | `upload.maximumFileSizeBytes` (new field) = min(10 MiB, requirement limit) |
> | Accepted | PDF (`application/pdf`, `.pdf`), JPEG (`image/jpeg`, `.jpg`), PNG (`image/png`, `.png`), WebP (`image/webp`, `.webp`) |
> | Content check (customer uploads) | The bytes must be that format: a PDF ends with `%%EOF`; JPEG, PNG and WebP must have valid headers. Images over **50 megapixels** are refused. The declared `Content-Type` must match the content. |
> | Not accepted | HEIC/HEIF, GIF, anything else |
> | Errors | `413 FILE_TOO_LARGE`, `400 UNSUPPORTED_FILE_TYPE`, `400 INVALID_FILE_CONTENT`, `400 FILE_CONTENT_MISMATCH`, all problem+json with `code` |
> | Virus scan | ❌ Not built. Proposal in §13. |

| Topic | Answer |
| --- | --- |
| Types | `application/pdf`, `image/jpeg`, `image/png`, `image/webp`. **Send the correct `Content-Type` on the file part.** The server trusts it. |
| HEIC | ❌ Not accepted. Convert to JPEG on the phone. |
| Files per request | 1. The per-requirement count is checked at submission. |
| Image size and compression | No server rules. Suggestion: about 2000 px on the long side, JPEG quality 80–85. |
| Server checks | Not empty, size, declared content type. ⚠️ No check of the file bytes, no virus scan (D6). |
| Errors | `400` "Document file is required" / "Only PDF, JPG, PNG and WebP files are allowed" (problem+json, no `code`); `413 FILE_TOO_LARGE`; `401` |

## 4. Private storage

| Question | Answer |
| --- | --- |
| Which endpoint for customer evidence? | **Only `POST /uploads/documents`**, for every file type, including `IMAGE_UPLOAD`. Keys look like `customers/{userId}/documents/{uuid}.ext`. |
| `POST /uploads/images`? | **Never use it for documents.** For a customer it stores under a *provider* image path, and submission rejects that key ("File must be a private document owned by this customer"). This settles the conflicting guidance in older docs. |
| Public uploads for documents? | Never needed |
| Profile photo vs. evidence | Different endpoints and folders. Profile photos use the profile photo flow; evidence always lives under `customers/{id}/documents/`. |
| Ownership | At submission, the server only accepts keys under **this customer's** folder, and checks the file exists and its real size and type (✅ test `privateFileOwnershipAndActualMetadataAreChecked`). |
| Can someone else see the files? | Other customers and providers: **no**. Admin roles: **yes** (for review). |
| Preview or download | `GET /uploads/view-url?key=<key>` returns `{"key","url","expiresAt"}`, a **10-minute** signed S3 link. Only the owner or an admin gets one; others get 400 "You cannot access this file". |
| Revoking a link | Not possible: a link works until it expires. |
| Caching | Don't cache the URL past `expiresAt`. Don't store downloaded files in shared or public phone storage. |
| Storage | Private bucket, all public access blocked, AES-256 encryption at rest, HTTPS in transit (✅ Code, Terraform). |
| Virus scan | ❌ None |

## 5. Submitting

`PUT /customers/me/requirement-submissions`. Send one or more requirements, at most 100 per call.

```json
{"submissions": [
  {"requirementId": 12, "value": {"files": [{"key": "customers/5/documents/3f2a….pdf"},
                                            {"key": "customers/5/documents/91bc….jpg"}]},
   "expiresOn": "2029-06-30"},
  {"requirementId": 14, "value": "1990-04-12"}]}
```

- **File fields:** `value` = `{"files":[{"key":"…"}]}`. The count must be within min/max, keys can't repeat, and
  each key must be yours.
- **Other fields:** a plain JSON value. Text up to 4000 characters, `DATE` as `YYYY-MM-DD`, `TIME`, a number, true or
  false, a choice from `choices`, or an array for `MULTI_SELECT`.
- `expiresOn` is optional, and can't be in the past.

**`200`**: one `Submission` per item:

```json
[{"submissionId": 77, "customerId": 3, "requirementId": 12, "code": "CG_NIC_COPY",
  "value": {"files": [{"key": "customers/5/documents/3f2a….pdf"}]},
  "status": "PENDING", "storedStatus": "PENDING", "expiresOn": "2029-06-30",
  "reviewedBy": null, "reviewedAt": null, "rejectionReason": null, "answerVersion": 1, "definitionVersion": 2}]
```

| Question | Answer |
| --- | --- |
| Submit one requirement at a time? | **Yes.** Partial completion is fine; each requirement stands alone. |
| All-or-nothing? | Yes. The whole batch is checked before anything is saved (✅ test `validatesWholeBatchBeforeSavingAnything`). |
| Separate "final submit" call? | **No.** Each PUT is final. |
| Approval | `verificationMode: NONE` → `PROVIDED` (accepted at once). Otherwise → `PENDING` until an admin reviews. |
| 🆕 Retry with the same answer | **No-op** if the stored answer has the same `value` (compared as JSON), `expiresOn` and current `definitionVersion`, and its status is `PENDING`, `APPROVED` or `PROVIDED`. The stored submission comes back unchanged: same `answerVersion`, same status, approval kept. |
| 🆕 Deliberate resubmission | Anything different, **or** the same value for a `REJECTED`, `EXPIRED` or outdated (`DEFINITION_CHANGED`) answer. It saves a new `answerVersion` and restarts review. |
| 🆕 Version check | Optional per entry: `expectedAnswerVersion` (0 = "nothing submitted yet") and `expectedDefinitionVersion`. A mismatch fails the **whole batch** with 409 before anything is saved. Omit them to keep the old behaviour; existing clients work unchanged. |
| Eligibility updated? | Yes, straight away. `/eligibility` is calculated live. |
| Customer vs. provider | This is **customer-only** (`customer_requirement*` tables). Provider registration documents are separate and are not used here. |

## 6. Statuses

| `status` | Meaning | Counts for eligibility? | Can the customer change it? | Action needed? |
| --- | --- | --- | --- | --- |
| `MISSING` | Never submitted, **or** the admin changed the requirement (`statusReason: DEFINITION_CHANGED`) | ❌ | Submit | ✅ `actionRequired: true` |
| `PENDING` | Waiting for review (`IN_REVIEW`), or a document it depends on changed (`SUPPORTING_EVIDENCE_CHANGED`) | ❌ | Yes, but resubmitting restarts review | No, wait |
| `PROVIDED` | Accepted without review | ✅ | Yes; stays `PROVIDED` | No |
| `APPROVED` | Admin approved it | ✅ | Yes, but a resubmit **replaces** it and goes back to `PENDING` | No |
| `REJECTED` | Admin rejected it; see `rejectionReason` | ❌ | Submit again | ✅ |
| `EXPIRED` | `expiresOn` is before today (Sri Lanka time) | ❌ | Submit a renewal | ✅ |

`statusReason` values: `NOT_SUBMITTED`, `DEFINITION_CHANGED`, `EXPIRED`, `REJECTED`, `IN_REVIEW`,
`SUPPORTING_EVIDENCE_CHANGED`, or null. `storedStatus` is the saved value; `status` is the effective value (it
includes expiry and dependency checks). Use `status`.

**Status changes**

```
(none) ──submit──▶ PENDING ──approve──▶ APPROVED ──expiresOn passes──▶ EXPIRED ──submit──▶ PENDING
                     │  └──reject──▶ REJECTED ──submit──▶ PENDING
      (mode NONE) ─▶ PROVIDED
Any status ──admin edits the requirement──▶ MISSING (DEFINITION_CHANGED)
APPROVED ──a dependency is resubmitted or rejected──▶ PENDING (SUPPORTING_EVIDENCE_CHANGED)
```

- **The old approved version doesn't stay valid during a replacement review.** There is one submission per
  requirement, and resubmitting overwrites it. ❌
- There is no "revoked" status. An admin can only reject.

## 7. Rejection, replacement and resubmission

| Question | Answer |
| --- | --- |
| Where's the rejection reason? | `rejectionReason` on the `Submission` and on `Document` |
| Replace one file | Send the full `files` list again, keeping the good keys and swapping in the new one. **Old keys can be reused**, so there's no need to upload them again. |
| Renew early | Yes, submit at any time. But see the warning below. |
| Withdraw or edit a pending submission | You can edit it by submitting again. ❌ You can't withdraw it. |
| Restarts review? | Deployed: **yes, always**, even an identical resubmission (D1). 🆕 Local: only a real change, or resubmitting a rejected, expired or outdated answer. |
| Earlier versions | Overwritten. Only the latest `value` and `answerVersion` are kept. ❌ No history. |
| Limit on resubmissions | None |

⚠️ **Renewing early drops a valid approval until the new one is reviewed,** and the customer loses eligibility in
the meantime. Warn the customer before they renew an `APPROVED` document.

## 8. Shared requirements and reuse

| Question | Answer |
| --- | --- |
| One approval for several options? | **Yes.** A requirement is defined once and can target many services or options. The customer has **one** submission per requirement, used by all of them (✅ test `configuresOneReusableDefinitionForSeveralServiceTargets`). |
| How to spot a shared one | Same `requirementId`/`code`. `Document.services` lists every target. |
| Submit again for the second option? | **No.** It already shows `APPROVED` there. Reuse is automatic. |
| Across markets | Requirements apply in every market |
| Replacing a shared document | Affects every linked option at once (back to `PENDING`), plus anything that depends on it |
| Admin edits a requirement | `definitionVersion` goes up. Every customer's answer becomes `MISSING` (`DEFINITION_CHANGED`) and must be resubmitted. Previously approved customers lose eligibility until they resubmit and are reviewed again. |
| Admin turns a requirement off | It disappears from lists and stops blocking anything |

## 9. Interruptions and duplicate submissions

| Scenario | What happens | What the app does |
| --- | --- | --- |
| Upload worked, response lost | The file exists, but you don't know its key. ❌ No "list my uploads" endpoint. | Upload again. The first file becomes an orphan (D5). |
| Upload worked, submit failed | Keys stay valid for ever | Reuse the same keys and send the PUT again |
| Submit worked, response lost | Saved | Read `GET /documents/{requirementId}` (or `/requirements`). If `fileKeys` and `answerVersion` match what you sent, it worked. **Don't send the PUT again blindly**: it restarts review. |
| Customer taps submit twice | Both are saved. `answerVersion` goes up twice; the status stays `PENDING`. | Disable the button while sending |
| App closed during upload | Nothing is saved, or an orphan is left | Start that upload again |
| App closed after upload, before submit | Orphan files | Keep the keys on the phone and submit them later. They don't expire. |
| Session expired during submit | 401 means nothing was saved | Refresh the token and resend the same PUT once |
| Edited on two devices | Last write wins. Two exactly simultaneous writes: one gets 409 "The record changed…" (`@Version`). | Read before editing (D4) |
| Requirement changed while submitting | The submission is saved with the **new** `definitionVersion` (the server reads the current one). Stale clients aren't rejected. | Re-read the requirement after a long session |

| Topic | Answer |
| --- | --- |
| Idempotency key | ❌ None for uploads or submissions. 🆕 Local: none needed; submissions are idempotent by content (§5). |
| Version / ETag | `answerVersion` and `definitionVersion` come back in responses, but ❌ the PUT doesn't accept an expected version. 🆕 Local: `expectedAnswerVersion` / `expectedDefinitionVersion`. |
| Source of truth after a write | `GET /customers/me/documents/{requirementId}`, `GET /requirements`, `GET /eligibility` |
| Identical PUT again | ⚠️ Deployed: **restarts review** (D1). 🆕 Local: returns the stored answer unchanged. |
| Safe to retry | Uploads (they only create orphans). A PUT after a 401, 5xx with nothing saved, or a network failure **after** reading back shows nothing changed. |
| Unsafe to retry | A PUT whose outcome is unknown, before reading back |
| Orphan cleanup | ❌ None for customer files. 🆕 Local: every new customer upload is tracked (`UPLOADED` → `SUBMITTED`). A worker can remove uploads still `UPLOADED` after **7 days** (`CUSTOMER_UPLOAD_RETENTION_HOURS`=168). It is **off** (`CUSTOMER_UPLOAD_CLEANUP_ENABLED=false`) until approved. When on, it locks each row, re-checks it, keeps any key still named by an answer, never touches files uploaded before tracking began, and keeps a `DELETED` row as the audit trail. A submission locks its upload rows first, so cleanup can't race it. |
| Delete or unlink | ❌ No endpoint to delete a file or remove a submission |

> 🆕 **Recovery rules after the local fix (D1, D4)**
>
> | Situation | Do this |
> | --- | --- |
> | PUT timed out or the response was lost | Send the **same** PUT again (same values, same `expectedAnswerVersion`). Either it was saved and comes back unchanged, or it's saved now. |
> | Customer tapped twice | The second call is a no-op. Still, disable the button while sending. |
> | Two devices | The one with the older `expectedAnswerVersion` gets `409 SUBMISSION_VERSION_CONFLICT`. Body: `requirementId`, `currentAnswerVersion`, `currentDefinitionVersion`, `currentStatus`. Re-read and show it. |
> | Admin changed the requirement while editing | `409 REQUIREMENT_DEFINITION_CHANGED` (if you sent `expectedDefinitionVersion`). Re-read the requirement and rebuild the form. |
>
> ```json
> {"type":"about:blank","title":"Resource conflict","status":409,
>  "detail":"This document was changed elsewhere; reload it before submitting",
>  "code":"SUBMISSION_VERSION_CONFLICT","requirementId":12,"currentAnswerVersion":4,
>  "currentDefinitionVersion":2,"currentStatus":"PENDING"}
> ```

## 10. Updating eligibility and returning to booking

1. After a PUT returns 200, call `GET /eligibility?serviceTypeId=&optionId=`. It's calculated live and in sync.
2. Refresh the option list or Home preview if they're on screen. They use the same live check, so nothing on the
   server is cached.
3. Clear any **eligibility cached in the app** after every submit, and when the app comes back to the foreground.
4. While `PENDING_REVIEW`: ❌ no push for approval. Poll `/eligibility` when the screen opens or the app returns
   to the foreground. Don't poll more often than every 30–60 s on a visible "waiting" screen.
5. **Booking drafts:** keep the draft. The server checks eligibility again at search and at creation, and a 403
   means it no longer holds.
6. **Eligibility lost after booking** (an expiry or admin change after the request was created): existing requests
   and bookings are **not** affected. Eligibility is checked only at search and creation (✅ Code).

## 11. Profile "My documents"

| Need | Supported? |
| --- | --- |
| List every document requirement, including never-submitted ones | ✅ `GET /customers/me/documents`: one item per upload requirement that targets an active service or option, plus any you've already submitted |
| Detail and editor setup | ✅ `GET /customers/me/documents/{requirementId}`. 404 if the requirement isn't active. |
| Status, reason, rejection reason, expiry | ✅ `status`, `statusReason`, `rejectionReason`, `expiresOn` |
| View the files | ✅ `fileKeys`, each passed to `GET /uploads/view-url` |
| Replace or renew | ✅ via PUT (§5, §7) |
| Linked services and sharing | ✅ `services[]` (with names). Several entries means it's shared. |
| Pending actions | ✅ `actionRequired: true` |
| Remove or unlink | ❌ |
| Non-file fields (date of birth etc.) | Not in `/documents`. Use `/requirements`. |

The list is the same in every market. Its items have the same shape as the `Document` example in §2.

## 12. Notifications

❌ **There is no notification for any document or eligibility event**: submitted, approved, rejected, more
information needed, expiring soon, expired, revoked, eligibility granted, eligibility restricted. Admin review
sends nothing to the customer.

**Until this is built, the app must poll** `GET /documents` and `GET /eligibility` (§10).

> 🆕 **Local fix (D2): document notifications**
>
> | `type` | When | `status` in data |
> | --- | --- | --- |
> | `CUSTOMER_DOCUMENT_APPROVED` | Admin approves | `APPROVED` |
> | `CUSTOMER_DOCUMENT_REJECTED` | Admin rejects | `REJECTED` |
> | `CUSTOMER_DOCUMENT_ACTION_REQUIRED` | Admin changes a requirement the customer already answered | `MISSING` |
> | `CUSTOMER_DOCUMENT_EXPIRING_SOON` | An approved or provided answer expires within 7 days (`CUSTOMER_DOCUMENT_EXPIRY_WARNING_DAYS`) | current status |
> | `CUSTOMER_DOCUMENT_EXPIRED` | It expired (announced once, within 30 days of expiry) | `EXPIRED` |
>
> **FCM data** (the same path as other general notifications; `category` is `VERIFICATION`):
>
> ```json
> {"data":{"notificationId":"881","type":"CUSTOMER_DOCUMENT_REJECTED","serverTime":"2026-12-25T09:00:00Z",
>   "category":"VERIFICATION","referenceType":"CUSTOMER_REQUIREMENT","referenceId":"12",
>   "requirementId":"12","requirementCode":"CG_NIC_COPY","status":"REJECTED","answerVersion":"3",
>   "definitionVersion":"2","scope":"TARGETED","serviceTypeIds":"1","optionIds":"1,4"},
>  "notification":{"title":"Document needs attention","body":"A document you submitted was reviewed. Open the app to see what to do next."}}
> ```
>
> **Inbox:** the same item appears in the customer notification list (audience `CUSTOMER`), with the same
> `referenceType`/`referenceId` and context fields.
>
> - **Privacy:** push text is generic. It never contains the rejection reason, file keys, signed URLs or document
>   values. Read the reason with `GET /documents/{requirementId}`.
> - **No duplicates:** one notice per document decision, even if the document serves several services
>   (`serviceTypeIds` and `optionIds` list them all; `scope: GLOBAL` means every service). Each notice has a
>   one-time key (submission + version + decision), so retries and repeated scans never send it twice.
> - **Delivery:** saved in the same transaction as the review, then pushed by the existing worker (retries, stops
>   after 1 h). Order between devices isn't guaranteed.
> - **Navigation:** open "My documents" → `requirementId`, then re-read `GET /documents/{requirementId}` and
>   `GET /eligibility`.
> - **Not built:** separate "eligibility granted / restricted" events. Eligibility is worked out live from the
>   documents, so the app should re-read `/eligibility` after any `CUSTOMER_DOCUMENT_*` event. A per-option event
>   would need a stored eligibility snapshot to compare against. "Document submitted" isn't sent either, because the
>   customer sees the result straight away.

## 13. Privacy, security and retention

| Topic | Today |
| --- | --- |
| Access | Owner and admin roles only (§4) |
| Storage | Private, encrypted S3 bucket |
| Temporary or orphan files | ❌ Kept for ever (D5) |
| Replaced or rejected files | The submission points to the new keys. **Old files stay in S3**, and nothing deletes them. |
| Retention period | ❌ None defined (D7) |
| Account deletion | Profile data is anonymised. Submissions and their files are **kept** (back-office process; see `HELP_PRIVACY_SECURITY_API.md` §5.5). |
| Logs | File contents and keys aren't logged by these services. Submission values (for example date of birth) are stored in the database, not in logs. ⚠️ Not fully audited. |
| Admin access | Admins can open any file. Reviews record `reviewedBy` and `reviewedAt`. ❌ There's no log of who **viewed** a file. |
| Sharing | 10-minute signed links. ❌ Links can't be revoked or watermarked. |
| Consent | ❌ No consent record. The app should show a notice explaining why each document is collected, and link to the Privacy Policy. |

**Release risks:** D5, D6, D7, no file-view audit log and no consent record. These matter most for NIC and medical
documents.

### 📄 Proposed retention policy (D7). Needs approval; nothing is active

These durations are **suggestions to confirm with legal advice**. Sri Lankan retention duties weren't assumed.

| Data | Proposed rule |
| --- | --- |
| Uploads never submitted | Delete after **7 days** (D5 worker, once approved) |
| Current answer (any status) | Keep while the account is active |
| Replaced files (no longer named by any answer) | Delete **30 days** after replacement (needs replaced-key tracking; not built) |
| Rejected evidence | Same as replaced, once the customer resubmits; otherwise keep while the account is active |
| Expired evidence | Keep until replaced, then the replaced rule applies |
| Shared documents | One answer serves all services, so the rules apply once per document |
| Account deleted | Delete document files and answers **90 days** after deletion completes, unless an open dispute, no-show claim, chargeback or legal hold involves the customer. Keep only an audit row (requirement code, status, dates; no values or files). |
| Legal hold | Admin flag that pauses deletion. Not built. |

To activate this, the backend team would need to: add replaced-key tracking; build an account-deletion document
job (off by default) and a legal-hold flag; get the durations approved; and update the Privacy Policy and the Play
"delete account" page.

### 📄 Proposed virus scanning (D6). Not provisioned

Recommended: **Amazon GuardDuty Malware Protection for S3** on the uploads bucket. It is managed, needs no servers,
and tags each object as clean or infected.

- **Rough cost:** about USD 0.60 per GB scanned plus a small per-object fee. At about 2 MB per file and 10,000 files
  a month (about 20 GB), that's roughly **USD 12–25 a month**. Check current AWS pricing before approving.
- **Wiring once approved:** new customer uploads are held as "pending scan". Submission and `view-url` refuse files
  not marked clean. An infected file is quarantined and the customer is told to upload again.

## 14. Errors

| Case | HTTP | Body | What the app does |
| --- | --- | --- | --- |
| Missing required documents at booking or search | 403 | `{"detail":…,"eligibility":{eligible:false,reasons:[…]}}` | Open the editor for the listed codes |
| Wrong file type (upload) | 400 | "Only PDF, JPG, PNG and WebP files are allowed" (🆕 `code: UNSUPPORTED_FILE_TYPE`) | Convert or pick another file |
| 🆕 Damaged or fake content | 400 | `code: INVALID_FILE_CONTENT` | Pick another file |
| 🆕 Declared type ≠ content | 400 | `code: FILE_CONTENT_MISMATCH` | Send the correct `Content-Type` |
| File too large (upload) | 413 | `code: FILE_TOO_LARGE` | Compress |
| 🆕 Stale edit | 409 | `code: SUBMISSION_VERSION_CONFLICT` + current versions | Re-read, then let the customer decide |
| 🆕 Requirement changed while editing | 409 | `code: REQUIREMENT_DEFINITION_CHANGED` + current versions | Re-read the requirement |
| Wrong type or too large for this requirement (submit) | 400 | "File type or size is not allowed: CODE" | Show that requirement's limits |
| Too few or too many files | 400 | "Invalid files array: CODE" | Fix the count |
| Bad, foreign or wrong-folder key | 400 | "File must be a private document owned by this customer" | Upload again with `/uploads/documents` |
| Key doesn't exist | 400 | "Uploaded file does not exist" | Upload again |
| Same key twice | 400 | "Duplicate file key" | |
| Expiry date in the past | 400 | "Evidence expiry date cannot be in the past" | |
| Bad value | 400 | "Value is required: CODE", "Invalid value type: CODE", "Invalid date/time: CODE", "Invalid selection"… | Show it on the field |
| Same requirement twice in one batch | 400 | "Duplicate requirement ID" | |
| Requirement not active or doesn't exist | 404 | "Active customer requirement not found" | Reload requirements |
| Requirement changed | n/a | Not rejected. `status` becomes `MISSING` / `DEFINITION_CHANGED` | Resubmit |
| Already submitted or review pending | n/a | Not rejected; resubmitting restarts review | Confirm with the customer first |
| Two writes at the same moment | 409 | "The record changed; reload it before retrying" | Read again |
| Not allowed to view the file | 400 | "You cannot access this file" | |
| No profile | 404 | "Complete the customer profile first" | Profile setup |
| Bad service or option | 404 | "Active service not found" / "Active option not found for service" | |
| Signed out or wrong role | 401 / 403 | | Refresh token or sign in |
| Too many requests | n/a | ❌ No rate limit on these endpoints | |
| Server error | 5xx | | Retry, then read back |

Body validation errors return `400` with `code: VALIDATION_FAILED` and `errors`. All other 400s have **no
`code`**, only `detail` text. ❌

## 15. Deployment and safe testing

| Item | Status |
| --- | --- |
| All endpoints above on staging (`0b2b647`) | ✅ Code |
| Checked on staging | ❌ No (no uploads or reviews were allowed) |
| Automated tests | ✅ `CustomerRequirementsServiceTest` (20 tests, listed in the appendix), `ProfileOverviewServiceTest`, `CustomerBookingEligibilityTest`, `CustomerDiscoveryServiceTest` |
| What `jobhub.pentarixlabs.com` runs | ⚠️ Not checked for this guide. Compare its deployed commit with `0b2b647` before relying on it. |

**To test safely:**
1. The admin creates a test requirement (`POST /admin/customer-requirements`) targeting a **test option only**,
   with `verificationMode: DOCUMENT_REVIEW`, `blocksBooking: true` and small limits.
2. Use a dedicated test customer.
3. Use **made-up files**: a blank PDF and a plain-colour JPEG, never real ID cards.
4. Review them in the admin queue: `GET /admin/customer-submissions?status=PENDING`, then
   `PATCH /admin/customer-submissions/{id}/review` with `{"status":"APPROVED"|"REJECTED","rejectionReason":…,"answerVersion":…}`.
5. Afterwards, turn the test requirement off with `PATCH /admin/customer-requirements/{id}/status` `{"status":"INACTIVE"}`.

## 16. Backend gaps by priority

🆕 Status after the local work: D1, D3, D4 and D6 (content check) are **done locally**. D2 is **done** for document
events. D5 tracking is **done**, with cleanup off pending approval. D7 and the virus scan are **proposals**. Nothing
is deployed. Remaining release blockers: **deploying these changes**, approving and turning on D5 cleanup,
approving D7 retention, and the virus-scan decision.

**D8 feasibility**

| Item | Assessment |
| --- | --- |
| HEIC/HEIF | Converting on the server needs a native library (libheif) in the container, which is hard to do safely. **Recommended: convert to JPEG on the phone** (iOS does this when the app asks for JPEG). Defer the server side. |
| Submission history | Medium: a new `customer_requirement_submission_history` table, written on each real resubmission, plus a read endpoint. Fits after D7, because history affects retention. |
| Withdraw a pending submission | Small: `DELETE /customers/me/requirement-submissions/{requirementId}` while `PENDING`, setting it back to `MISSING`. Needs a product decision on approvals that depend on it. |
| Customer removes a document | Small if it means "set back to MISSING and keep the file for retention"; larger if files must be deleted at once (ties into D7). |

| P | Change | Why | Size |
| --- | --- | --- | --- |
| P0 | Make an identical PUT a no-op (same value and expiry → return the existing submission, keep the status) (D1) | Retries wipe approvals | Small |
| P0 | Document notifications and events: approved, rejected, expiring, expired, eligibility changed (D2) | Customers aren't told | Medium |
| P1 | Accept `expectedAnswerVersion` in the PUT and return 409 on mismatch (D4) | Two-device overwrites | Small |
| P1 | Customer orphan-file cleanup (S3 lifecycle rule or tracked uploads) (D5) | Privacy | Medium |
| P1 | Check the file's real type from its bytes; add a virus scan (D6) | Security | Medium |
| P1 | Retention policy, and deleting customer documents after account deletion (D7) | Legal, Play policy | Medium |
| P1 | Fix the "100 MB" docs and code; return the 10 MiB limit in `upload` rules (D3) | Conflicting info | Tiny |
| P2 | Keep an approved version valid while its replacement is reviewed | Renewals cost eligibility | Medium |
| P2 | Withdraw a pending submission; delete or unlink a file | Customer control | Small |
| P2 | Machine-readable `code` on 400s | No parsing `detail` text | Small |
| P2 | HEIC support (convert on the server) | iPhone photos | Small |
| P3 | Version history, file-view audit log, consent record, document number and issue-date metadata, market-specific requirements | Compliance and features | Medium |

## Appendix: code evidence

| Topic | Code (`src/main/java/com/jobhub/`) |
| --- | --- |
| Requirements, submission, eligibility, statuses | `service/customer/CustomerRequirementsService.java` |
| Access mapping | `service/customer/CustomerDiscoveryService.java` `access()` |
| Enforcement at booking and search | `CustomerBookingService.validateRequestFields`, `CustomerBookingService` create, `CustomerDiscoveryService.search` |
| Endpoints | `controller/customer/CustomerRequirementsController.java`, `CustomerProfileOverviewController.java` (`/documents`), `controller/upload/FileUploadController.java` |
| Upload, ownership, signed links | `service/upload/S3PrivateDocumentService.java` |
| Multipart limit | `src/main/resources/application.properties` (`spring.servlet.multipart.*`) |
| Bucket security | `infrastructure/data.tf` |
| DTOs | `dto/customer/CustomerRequirementsApi.java`, `dto/customer/ProfileOverviewApi.java` |

**Tests:** `CustomerRequirementsServiceTest`:
`combinesGlobalServiceAndOptionFormsWithoutDuplicates`, `collectOnlyFieldsNeverBlockBooking`,
`blockingRequirementsNeedCurrentUnexpiredAnswers`, `optionDocumentAlsoRequiredByRuleBlocksUntilApprovedAndIsReportedOnce`,
`noneReviewSubmissionIsProvidedAndUntouchedAnswersRemain`, `validatesWholeBatchBeforeSavingAnything`,
`privateFileOwnershipAndActualMetadataAreChecked`, `customerCannotReviewOrForgeApprovalThroughSubmission`,
`reviewedDetailRequiresCurrentApprovedEvidenceAndStaleReviewIsRejected`,
`replacingEvidenceInvalidatesRelatedApprovalsAndReturnsThemToQueue`, `exactBirthdayPassesButOneDayYoungerFails`,
`stricterOptionRuleAppliesAndVerifiedAgeCannotUseUnreviewedDob`, `bookingGuardReturnsStructuredFailure`,
`globallyCollectedNicCanBlockOnlyOneOption`, `configuresOneReusableDefinitionForSeveralServiceTargets`,
`profileListsEveryActiveDocumentOnceWithoutChoosingAServiceAndExplainsResubmission`, and others.
