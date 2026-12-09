# Provider completion summary (option level)

`GET /api/v1/providers/me/completion` (role SERVICE_PROVIDER, the caller's own data only).

One request returns every service registration (assignment) of the signed-in provider. Each one lists its
registered options with their setup state and what is still outstanding. Use it for Home, Services, Registered
Services, Category Details, Service Option Overview, Application Status and registration continuation.

- Read it when a screen opens and after a successful save. Nothing is cached or stored: every read reflects current
  answers, documents, qualifications, schedules, areas, reviews and catalog changes. There is no polling, ETag or push.
- There is no filtered variant: the response is always the complete provider snapshot.

## Backward compatibility

All existing fields keep their names, types and meaning:

| Field | Meaning (unchanged) |
| --- | --- |
| `profileCompleted`, `marketSelected`, `serviceSelected`, `allActiveServicesApproved`, `completionPercentage`, `nextStep` | As before |
| `services[].documentsCompleted` … `customRequirementsCompleted` | True only once the item is approved where approval is required (expiry against the server date). Same rules as approval refresh |
| `services[].optionsCompleted` | At least the minimum number of options is APPROVED by an admin |
| `services[].verificationStatus`, `effectiveStatus` | The assignment's verification and status |

Approval refresh, option review, booking eligibility, registration and editing endpoints are unchanged.

## Added fields

### On each `services[]` entry

| Field | Type | Notes |
| --- | --- | --- |
| `setupState` | string, never null | Worst state of `commonOutstanding` plus every option's `outstanding` |
| `commonOutstanding` | array, never null | Requirements of the whole assignment (scope COMMON). Not repeated inside options |
| `options` | array, never null | Every option registered under this assignment, ordered by `providerOptionId`. Empty when none is selected |

### On each `options[]` entry

| Field | Type | Notes |
| --- | --- | --- |
| `providerOptionId` | long, never null | The registration's own id |
| `optionId` | long, never null | Catalog option |
| `assignmentId` | long, never null | Holding assignment; always the enclosing `services[].assignmentId` |
| `registeredUnderAssignmentId` | long or null | Set (equal to `assignmentId`) only when the option is shared, that is linked to more than one service. Null otherwise |
| `configurationServiceTypeId` | long or null | Service whose settings and fields configure the option. Null only if the catalog option no longer exists |
| `linkedServiceTypeIds` | long[] | Every service the option is offered under (empty if the catalog option is gone) |
| `setupState` | string, never null | Worst state of this option's `outstanding` plus the assignment's `commonOutstanding` |
| `verificationStatus`, `adminStatus`, `providerStatus` | string | The option's own statuses, unchanged and independent of setup |
| `outstanding` | array | Requirements that apply only through this option (scope OPTION) |
| `actions` | string[] | Advisory next steps (below) |

A shared option appears exactly once, under the assignment that holds it, never under the other services it is
browsable from. Selecting it again elsewhere still returns 409 with the holding assignment, as before.

### Outstanding item

```json
{"category":"DOCUMENTS","scope":"OPTION","state":"SUBMITTED","documentTypeIds":[4],"documentIds":[804]}
```

One item per category and state; identity lists are present only for their category:

| category | Lists | Resolves to |
| --- | --- | --- |
| `FIELDS` | `fieldIds`, `submissionIds` (own submission ids, for SUBMITTED / REJECTED) | Dynamic field editor |
| `DOCUMENTS` | `documentTypeIds`, `documentIds` (the provider's latest record of the type, if any) | Document editor |
| `SKILLS` | `skillIds` | Skills editor |
| `CERTIFICATES`, `EDUCATION` | `recordIds` (certificate or education ids; empty when MISSING) | Qualification editor |
| `AVAILABILITY` | none | COMMON: parent schedule; OPTION: that option's schedule |
| `SERVICE_AREAS` | `deliveryModes` | Service areas of that option and mode |
| `OPTION_SELECTION` | `minimumSelections`, `selectedCount` (COMMON only) | Option picker |

`state`:

| state | Meaning |
| --- | --- |
| `MISSING` | Nothing submitted (or a profile value is absent or invalid) |
| `EXPIRED` | Latest document or every certificate has expired (market date) |
| `REJECTED` | Submitted and rejected by an admin |
| `SUBMITTED` | Submitted and waiting for admin approval |

No values, storage keys, URLs or review notes are included. Fetch the item itself for those.

## Calculation

The same requirement rules as approval refresh, with "submitted, waiting for review", "rejected" and "expired" kept
apart from "missing":

- **Fields:** active PROVIDER_REQUIREMENT fields: the service's common fields, then each selected option's fields
  (the configuring service's fields that apply to it, and fields linked to the option). Conditions are evaluated as
  before; a field whose condition is not met, or whose condition JSON is invalid, is not required. Profile-backed
  fields use the profile. An approved answer from another registration counts where the field's `reuseScope` allows
  it. A field that does not require approval is satisfied by any submission. `false`, `0` and `[]` are answers.
- **Documents:** provider-wide records. Required types are the mandatory common rows plus the mandatory rows of the
  selected options. Approval is needed if any applicable row requires it. A type required by a common row is a COMMON
  item; a type required only by options appears in each option that requires it. Optional rows never appear.
- **Skills:** mandatory skills of the service, assignment-wide.
- **Certificates / education:** only when the service setting is REQUIRED. One valid record is enough (approved if
  approval is required). Certificates expire; education does not.
- **Availability:** not required when the service has availability off, or the parent has any-day or weekly slots.
  Otherwise each option needs its own saved schedule (OPTION item); with no options it is a COMMON item. Unavailable
  dates are never required.
- **Service areas:** each active, location-enabled option needs at least one area for each delivery mode except
  ONLINE. Radius and capacity rules are checked when areas are saved, not here.
- **Option selection:** when the service requires options and fewer than the minimum are *selected* (default 1).
  Option approval is not a setup item; it is `verificationStatus`.

### Setup state

1. Any applicable item MISSING or EXPIRED → `INCOMPLETE`.
2. Otherwise any REJECTED → `NEEDS_CORRECTION`.
3. Otherwise any SUBMITTED → `IN_REVIEW`.
4. Otherwise → `COMPLETE`.

All items are kept even when another one decides the state. "Everything required has been submitted" is exactly
`setupState != INCOMPLETE`.

`COMPLETE` is about setup only. It does not mean the option is approved, active or bookable:

| Combination | Possible? | Example |
| --- | --- | --- |
| COMPLETE + option PENDING | Yes | Setup done, admin has not reviewed the option |
| INCOMPLETE + option APPROVED | Yes | A new required field was added, or evidence expired after approval |
| IN_REVIEW + option APPROVED | Yes | An approved provider re-uploaded a document |
| COMPLETE + assignment PENDING | Yes | Options not yet approved (`optionsCompleted` false) |

## Actions

Advisory only: they grant nothing, and every save keeps its own checks.

| Action | Meaning |
| --- | --- |
| `CONTINUE_SETUP` | Open the setup flow at the outstanding items |
| `CORRECT` | Open the rejected items |
| `VIEW_STATUS` | Show review status |
| `EDIT` | Allow editing the registration |
| `MANAGE` | Approved option: manage schedule, areas and details |

| Situation | actions |
| --- | --- |
| INCOMPLETE, option not approved | `CONTINUE_SETUP` |
| INCOMPLETE, option approved | `CONTINUE_SETUP`, `MANAGE` |
| NEEDS_CORRECTION | `CORRECT` (+ `MANAGE` if approved) |
| IN_REVIEW | `VIEW_STATUS` (+ `EDIT` if not approved, `MANAGE` if approved) |
| COMPLETE, option not approved (pending or rejected) | `VIEW_STATUS`, `EDIT` |
| COMPLETE, option approved | `MANAGE` |
| Assignment `status` or `adminStatus` not ACTIVE, or option `adminStatus` SUSPENDED / INACTIVE | `VIEW_STATUS` only |

"Approved" means option `verificationStatus` APPROVED and `adminStatus` APPROVED (or legacy ACTIVE).

## Example

```json
{
  "assignmentId": 42, "serviceTypeId": 2, "serviceName": "Ride",
  "documentsCompleted": true, "skillsCompleted": true, "certificatesCompleted": true, "educationCompleted": true,
  "availabilityCompleted": true, "serviceAreasCompleted": false, "optionsCompleted": true,
  "customRequirementsCompleted": false, "verificationStatus": "PENDING", "effectiveStatus": "ACTIVE",
  "setupState": "INCOMPLETE",
  "commonOutstanding": [],
  "options": [
    {"providerOptionId": 61, "optionId": 3, "assignmentId": 42, "registeredUnderAssignmentId": null,
     "configurationServiceTypeId": 2, "linkedServiceTypeIds": [2], "setupState": "COMPLETE",
     "verificationStatus": "APPROVED", "adminStatus": "APPROVED", "providerStatus": "ACTIVE",
     "outstanding": [], "actions": ["MANAGE"]},
    {"providerOptionId": 62, "optionId": 5, "assignmentId": 42, "registeredUnderAssignmentId": null,
     "configurationServiceTypeId": 2, "linkedServiceTypeIds": [2], "setupState": "INCOMPLETE",
     "verificationStatus": "PENDING", "adminStatus": "PENDING", "providerStatus": "ACTIVE",
     "outstanding": [
       {"category": "SERVICE_AREAS", "scope": "OPTION", "state": "MISSING", "deliveryModes": ["PROVIDER_TO_CUSTOMER"]},
       {"category": "FIELDS", "scope": "OPTION", "state": "MISSING", "fieldIds": [21], "submissionIds": []}],
     "actions": ["CONTINUE_SETUP"]}
  ]
}
```

Full responses for every tested scenario are produced by `ProviderCompletionSummaryTest`; run it with
`-Dcompletion.fixtures.dir=<folder>` to write them as JSON files.

## Cost

About 20 queries per request whatever the number of services and options (the previous read grew with both:
27 for one service and option, 109 for 3 services with 6 options, 397 for 6 services with 30 options).

## Known limitations

- The original `*Completed` flags check expiry against the server date (as approval refresh does); the setup layer
  uses the provider's market date. They can differ for a few hours around midnight.
- Approval is still recalculated only when something changes, so an assignment can stay APPROVED after evidence
  expires until the next change. The setup layer shows the expiry immediately.
- If a selected catalog option no longer exists, its requirements are skipped instead of failing the whole request
  with 400 as before (options are normally made INACTIVE, not deleted).
