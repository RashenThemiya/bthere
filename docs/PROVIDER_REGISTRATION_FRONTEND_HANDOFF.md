# Provider registration: frontend integration handoff

## Deployment status

The changes below are implemented and tested locally but **have not been deployed**.
Do not integrate against the hosted server until the backend deployment and schema
update are confirmed. Use a provider bearer token on protected endpoints. The provider
must already have a profile.

## 1. Select service options

The parent service is a category for browsing. Do not ask the provider to complete
a separate parent registration form or enter parent-level experience. First load the
existing catalog and onboarding schema:

```http
GET /api/v1/provider-types
GET /api/v1/provider-types/{serviceId}/setup
GET /api/v1/provider-types/{serviceId}/onboarding-schema
```

Then select at least one option:

```http
POST /api/v1/providers/me/service-registrations/options
Authorization: Bearer <provider-token>
Content-Type: application/json
```

```json
{"serviceId": 3, "optionIds": [12, 13]}
```

HTTP 200 returns an `assignment` and the complete selected `options` array. Example
(fields not shown here are also returned):

```json
{
  "assignment": {"assignmentId": 14, "providerTypeId": 3, "experienceYears": null, "verificationStatus": "PENDING"},
  "options": [
    {"providerOptionId": 22, "optionId": 12, "name": "Tour Guide", "verificationStatus": "PENDING"},
    {"providerOptionId": 23, "optionId": 13, "name": "Photography", "verificationStatus": "PENDING"}
  ]
}
```

Store/use the returned `assignmentId` for existing configuration APIs. Use
`optionId` in the option-specific paths below; it differs from `providerOptionId`.
The backend creates or reuses the parent assignment. Selection **adds** to the
existing options; omitted options are not removed. Selection does not imply
approval or bookability. Existing selection-count and shared-option rules apply.

`serviceId` and option IDs must be positive; the list must be nonempty and contain
no duplicates. Invalid or inactive selections return 400; an option already
registered through another assignment may return 409. A missing provider profile
or inaccessible resource can return 404. Handle validation error details from the
response rather than assuming all errors have the same fields.

## 2. Experience and dynamic fields

Do not show a parent-level experience input in the new flow. The legacy parent
`experienceYears` field is now optional. When supplied it is validated from 0 to
100; omitting it on an existing assignment preserves the stored value.

For option-specific experience, render the provider requirement fields configured
for each option in the onboarding schema. Use the field's ID to submit the answer:

```http
PUT /api/v1/providers/me/services/{assignmentId}/submissions
Content-Type: application/json
```

```json
{"submissions": [{"fieldId": 101, "value": 5}, {"fieldId": 102, "value": 3}]}
```

Read answers with `GET` on the same path. In the example, 101 and 102 must be
**different field definitions** configured by the admin for the two options. A
single field shared across options has one answer per assignment, not a separate
answer per option. Configure separate numeric fields with `reuseScope: ASSIGNMENT`
when answers should differ. Validate and render based on the returned schema;
do not hard-code the illustrative IDs or assume experience is always required.

## 3. Weekly availability per option

For each selected option, read and replace its weekly schedule:

```http
GET /api/v1/providers/me/services/{assignmentId}/options/{optionId}/availability
PUT /api/v1/providers/me/services/{assignmentId}/options/{optionId}/availability
```

Example PUT body:

```json
{
  "availableAnyDay": false,
  "availableAnyTime": false,
  "weeklySlots": [
    {"dayOfWeek": "MONDAY", "startTime": "09:00", "endTime": "17:00"},
    {"dayOfWeek": "SATURDAY", "startTime": "08:00", "endTime": "12:00"}
  ]
}
```

The response returns the effective schedule in the same shape, with an
`availabilityId` on each slot. PUT replaces the option's weekly slots. Times are
market-local, using 24-hour `HH:mm` values. The full requested booking interval
must be covered; split a period crossing midnight into slots on the two days.

- `dayOfWeek`: `MONDAY` through `SUNDAY`.
- Start must be before end. Duplicate slots are rejected.
- Set both booleans to `true` with an empty `weeklySlots` array for all days, all times.
- For selected full days, set `availableAnyDay` to `false`, `availableAnyTime`
  to `true`, and include a slot for each selected day (times may be null).
- `availableAnyDay: true` with `availableAnyTime: false` is rejected; use daily slots.
- Availability must be enabled for the parent service. Selecting an option alone
  does not guarantee it is approved or complete.

## 4. Unavailable dates per option

```http
GET    /api/v1/providers/me/services/{assignmentId}/options/{optionId}/unavailable-dates
POST   /api/v1/providers/me/services/{assignmentId}/options/{optionId}/unavailable-dates
DELETE /api/v1/providers/me/services/{assignmentId}/options/{optionId}/unavailable-dates/{unavailableDateId}
```

Example POST body and 201 response:

```json
{"date": "2030-01-12", "reason": "Unavailable"}
```

```json
{"unavailableDateId": 123, "date": "2030-01-12", "reason": "Unavailable"}
```

Dates block the full day for this option. Past dates and duplicate dates are
rejected; `reason` is optional, maximum 500 characters. DELETE returns 204.

## 5. Existing providers and rollout

Until an option's own schedule is saved, its reads and booking checks use the
existing parent schedule and unavailable dates. On first option schedule save,
parent unavailable dates are copied to that option; future parent edits no longer
change that option. **Reload unavailable dates after the first save** because copied
records receive new IDs. To delete an inherited date, first save the option
schedule, reload the dates, then delete the new option-specific ID. Adding a date
to an inherited schedule first copies it; its inherited schedule must be valid.

Existing assignment-scoped endpoints remain available for legacy clients. Existing
experience values, registrations and approval records are retained. Option-specific
times can affect customer search results and booking availability. Overlapping
`ONE_AT_A_TIME` bookings block other options across parent services; `MANY_AT_A_TIME`
uses the existing applicable capacity rules.

This handoff covers selection, experience and availability. Document/qualification
reuse and the full review-and-submit flow continue to use existing APIs; the new
selection call is not a complete implementation of all registration steps.

Backend deployment requires nullable schedule columns and the new option availability
table. If automatic schema update is disabled, apply the corresponding database
schema changes before deploying. Confirm the deployed contract before mobile release.
