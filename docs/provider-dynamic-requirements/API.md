# Provider dynamic requirements: frontend API contract

How the provider app reads and saves a registration's requirement answers, updates experience and checks edit permission. Examples are in [`fixtures/`](fixtures/). All IDs are examples, and no real provider data is included.

All endpoints need a `SERVICE_PROVIDER` token. A registration the caller doesn't own returns 404.

## 1. Reading answers

`GET /api/v1/providers/me/services/{assignmentId}/submissions`

- **Response headers:** `ETag: "3"`. The quoted number is this registration's submission revision.
- **Body:** a JSON array. The shape is unchanged from before.

| Property | Type | Notes |
|---|---|---|
| `submissionId` | number or null | Null for profile-derived rows. A reused row carries the source registration's id. |
| `assignmentId` | number | The registration you requested. |
| `fieldId`, `fieldCode`, `fieldLabel` | | `fieldCode` and `fieldLabel` are null for a row whose field was deleted. |
| `value` | JSON or null | Null only for profile-derived MISSING, and some INVALID, rows. |
| `verificationStatus` | string | `APPROVED`, `PENDING` or `REJECTED` for manual answers; `PROVIDED`, `MISSING` or `INVALID` for profile-derived ones. |
| `reviewedBy`, `reviewedAt`, `reviewNote` | nullable | Cleared whenever an answer is actually written. |
| `reuseScope` | string | `ASSIGNMENT`, `SERVICE` or `PROVIDER`. |
| `reused` | boolean | True when the value comes from another registration's approved answer. |
| `sourceAssignmentId` | number or null | The registration that owns the row. |
| `valueSource` | string | `MANUAL` or `PROVIDER_PROFILE`. |
| `profileField` | string or null | Set only for profile-derived rows. |
| `readOnly` | boolean | True exactly when `valueSource` is `PROVIDER_PROFILE`. |

- **Order:** active applicable fields come first. Rows for retired fields, or for options that aren't selected, follow after them.
- **Profile-derived fields** (example: [`profile-derived-states.json`](fixtures/profile-derived-states.json)):
  - Always returned, with `submissionId: null` and `readOnly: true`.
  - The status is exactly one of `PROVIDED`, `MISSING` or `INVALID`.
  - Only `PROVIDED` counts as complete. In the completion summary, both `MISSING` and `INVALID` appear as `MISSING`.
  - Never include these fields in PUT. A PUT that contains one is rejected as a whole with 400, and nothing is saved.

## 2. Saving answers

`PUT /api/v1/providers/me/services/{assignmentId}/submissions`

- **Headers:** `If-Match: "3"` is optional. The quoted, unquoted and `W/"3"` forms are all accepted. `*` or no header means no revision check.

```json
{"submissions": [
  {"fieldId": 3,  "value": "Six years in hospital wards."},
  {"fieldId": 48, "value": "WP CAB-0000", "action": "RESUBMIT"},
  {"fieldId": 60, "value": "FA-0000",     "action": "OVERRIDE"},
  {"fieldId": 61, "action": "CLEAR"}
]}
```

- **Fields that can be omitted:** a field missing from `submissions` isn't changed. Send only the answers that changed.
- **Duplicates:** the same `fieldId` twice in one request is 400.
- **Atomic:** the whole request is applied or nothing is. Any 4xx means nothing was saved.
- **Response:** 200 with the full array, the same as GET, and the new `ETag`.

### Actions

`action` is optional and case-insensitive. Leaving it out means `SET`.

| action | `value` | Own row exists, value identical | Own row exists, value different | No own row; approved reused value identical | No own row, otherwise |
|---|---|---|---|---|---|
| `SET` | required | **no-op** | written | **no-op** (keeps using the reused value) | written |
| `RESUBMIT` | required | written **only if** the row is `REJECTED`; otherwise a no-op | written | no-op | written |
| `OVERRIDE` | required | no-op | written | **written**, creating this registration's own row | written |
| `CLEAR` | must be absent or null | own row deleted | own row deleted | no-op | no-op |

- **No-op:** nothing changes. The status, review metadata and revision stay as they are, and the provider's approval isn't recalculated.
- **What "written" does:**
  - The value is stored.
  - `verificationStatus` becomes `PENDING` if the field needs review, otherwise `APPROVED`.
  - `reviewedBy`, `reviewedAt` and `reviewNote` become null.
  - The revision goes up by 1.
  - Approval is recalculated for all of the provider's registrations.
- **What counts as identical:** exact JSON equality. `1` is not `1.0` or `"1"`, and `["EN","SI"]` is not `["SI","EN"]`.
- **Invalid combinations (400):**
  - An unknown action.
  - `CLEAR` with a value.
  - Anything other than `CLEAR` with a missing or null value.
  - Any action on a profile-derived field.
  - `SET`, `RESUBMIT` or `OVERRIDE` on a retired field, or on a field of an option that isn't selected.
- **What CLEAR can be used on:**
  - **Required fields:** allowed. The field shows as `MISSING` in completion, unless an approved reused source exists, in which case it falls back to that ([`put-clear.json`](fixtures/put-clear.json)).
  - **Retired fields and fields of unselected options:** allowed, so leftover rows can be removed.
  - **Another registration's row:** never deleted by CLEAR.
  - **Uploaded files:** not deleted. A cleared upload answer only stops referencing them.
  - **Hidden conditional fields:** never cleared automatically. Clear them explicitly if you want them gone.

### Value rules (checked on every SET, RESUBMIT and OVERRIDE)

| Type | Value | Required | Optional |
|---|---|---|---|
| TEXT, TEXTAREA, EMAIL, PHONE, DATE, TIME | JSON string, no format checks | must not be blank after trimming | `""` is allowed and stored as an intentional empty value |
| NUMBER | JSON number, no bounds | `0` is valid | |
| BOOLEAN | `true` or `false` | `false` is valid | |
| SELECT | a configured choice string | | |
| MULTI_SELECT | array of configured choice strings, no duplicates | at least one | `[]` is allowed |
| IMAGE/DOCUMENT/FILE_UPLOAD | array, or `{"files": [...]}` of keys or `{"key": ...}` under `providers/{userId}/` | at least `minimumFiles` (1 if not set) | `{"files": []}` is allowed when `minimumFiles` is 0 or unset |

- **Older answers are still counted as complete:** completion and approval rules are unchanged. An answer saved before these rules existed (for example a blank required text) stays complete. Re-saving it unchanged is a no-op, so it isn't rejected.
- **Upload limits:** `maximumFileSizeMb` and `allowedFileTypes` are still not checked here. That's deferred to Phase 08.7.

### Conditions

Conditions affect completion only. A save never checks them. Use [`provider-conditions.json`](fixtures/provider-conditions.json) for the exact runtime rules, and test against the same file the backend uses.

## 3. Concurrency

- **What raises the revision:** only a PUT that writes or deletes at least one row. It is **not** raised by:
  - no-op PUTs
  - admin reviews
  - catalog changes
  - profile changes
  - changes to another registration's reused source
- **If-Match sent and stale:** a PUT that would change something returns **412 `SUBMISSIONS_CHANGED`**, and nothing is saved. Reload with GET, work out the change again, then retry.
- **If-Match sent and stale, but nothing would change:** returns **200**. That makes retries after an uncertain response safe:
  - A changed answer that already landed is now identical, so the retry is a no-op.
  - After a successful `RESUBMIT` the row is `PENDING`, so a repeat is a no-op.
  - After `OVERRIDE` the own row exists, so a repeat is a no-op.
  - After `CLEAR` the row is gone, so a repeat is a no-op.
  - So review metadata is never cleared twice by a retry.
- **No If-Match:** writes are serialized per registration. Two simultaneous first saves of the same field: one succeeds, the other gets **409 `SUBMISSIONS_CONFLICT`**.

## 4. Edit permission

**Enforced on the server.** These return 403 with a `code`:
- submissions PUT
- `PUT …/languages`, `PUT …/skills`
- `POST …/certificates`, `POST …/education`
- `PUT …/options`
- schedules, option schedules, service areas
- experience PATCH

| `code` | When |
|---|---|
| `REGISTRATION_RESTRICTED` | The registration's `adminStatus` is `INACTIVE`. |
| `REGISTRATION_STATUS_UNKNOWN` | The registration's `status`, `adminStatus` or `providerStatus` isn't `ACTIVE`, `INACTIVE` or null. |
| `OPTION_RESTRICTED` | An affected option's `adminStatus` is `SUSPENDED` or `INACTIVE`. |
| `OPTION_STATUS_UNKNOWN` | An affected option's `adminStatus` isn't null, `PENDING`, `APPROVED`, `REJECTED`, `ACTIVE`, `SUSPENDED` or `INACTIVE`. |

- **Paused registrations:** a registration the provider paused (`providerStatus: INACTIVE`) stays editable. No edit changes `providerStatus`, `adminStatus` or `status`.
- **Always allowed:** unavailable dates (add and delete), so a provider can always block out time.
- **Verification status doesn't matter:** `PENDING`, `REJECTED` and `APPROVED` registrations are all editable.
- **Restricted options in `PUT …/options`:** an option that is restricted can't be removed from the selection.

### `editPolicy` in `GET /api/v1/providers/me/completion`

It's on every `services[]` item and every `services[].options[]` item. It's never null. ([`completion-edit-policy.json`](fixtures/completion-edit-policy.json))

```json
"editPolicy": {"canEditCommon": true, "canEditOptionFields": false, "reason": "OPTION_RESTRICTED"}
```

- **Fields:** `canEditCommon` and `canEditOptionFields` are booleans. `reason` is one of the four codes above, or null when both flags are true.
- **Service level:** both flags are equal, and they reflect only the registration.
- **Option level:**
  - `canEditCommon` reflects the registration.
  - `canEditOptionFields` also requires that option to be unrestricted.
- **How to decide whether a field is editable:**
  - A field in `commonFields` needs `services[].editPolicy.canEditCommon`.
  - A field in `options[].fields` needs `canEditOptionFields` on **every selected option listed in its `optionIds`**. A field shared by an unrestricted option and a restricted one is rejected.
  - Languages, skills, certificates, education, experience and the parent schedule need `canEditCommon`.
  - An option's schedule and service areas need that option's `canEditOptionFields`.
- **`actions` is still advisory and unchanged.** Don't use it to decide whether a change is allowed.

## 5. Experience

`PATCH /api/v1/providers/me/service-types/{assignmentId}` with body `{"experienceYears": 6}`. The value must be between 0 and 100 and is required.

- **Changes only:** `experienceYears`. It never creates a registration, never changes any status, and doesn't recalculate approval.
- **Returns:** the updated registration, in the same shape as `GET /api/v1/providers/me/service-types`.
- **Restricted registrations:** an unchanged value is a 200 no-op. A real change is a 403.
- **Re-posting `POST /api/v1/providers/me/service-types`** for an existing registration no longer reactivates it. Use `PATCH …/{assignmentId}/status` to reactivate.
- **Don't use `PUT /api/v1/providers/me/service-types` (bulk selection) for edits.** It sets every listed registration active and every unlisted one inactive.

## 6. Error body

All errors are RFC 9457 problem details:

```json
{"type":"about:blank","title":"Precondition Failed","status":412,
 "detail":"The answers changed since they were read; reload them and retry",
 "instance":"/api/v1/providers/me/services/14/submissions","code":"SUBMISSIONS_CHANGED"}
```

- **What to branch on:** `status` and `code`. `detail` is for display only.
- **Missing code:** 400s from the submissions endpoint have no `code`, except bean validation, which uses `VALIDATION_FAILED` plus `errors`.
- **Full list:** [`errors.json`](fixtures/errors.json).
