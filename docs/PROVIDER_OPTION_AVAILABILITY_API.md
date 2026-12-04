# Provider option availability

Requires a `SERVICE_PROVIDER` bearer token and an existing selected option under
the provider's assignment. Times are market-local; booking intervals must be fully
covered. Customer search and booking validation apply the selected option's schedule.

`GET /api/v1/providers/me/services/{assignmentId}/options/{optionId}/availability`

`PUT /api/v1/providers/me/services/{assignmentId}/options/{optionId}/availability`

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

PUT replaces weekly slots for that option and returns the effective schedule with
`availabilityId` on each slot. Times require start before end. Use one or more
slots when `availableAnyDay` is false; `availableAnyTime: true` makes selected
days full-day. To allow all days and times, set both booleans true and send an
empty `weeklySlots` array. Duplicate slots are rejected. Days use MONDAY through
SUNDAY. A cross-midnight interval must be split between days.

`GET /api/v1/providers/me/services/{assignmentId}/options/{optionId}/unavailable-dates`

`POST /api/v1/providers/me/services/{assignmentId}/options/{optionId}/unavailable-dates`

```json
{"date":"2030-01-12","reason":"Unavailable"}
```

POST returns 201 and `{"unavailableDateId":123,"date":"2030-01-12","reason":"Unavailable"}`.
Duplicate dates and past dates are rejected; reason is optional and up to 500 characters.
Delete with `DELETE .../unavailable-dates/{unavailableDateId}` (204). Dates block
the entire local day for this option.

Until an option's schedule is saved, reads and matching use the existing parent
assignment schedule and unavailable dates. The first option schedule save copies
parent unavailable dates, then detaches this option's schedule from future parent
edits. Refresh the option's unavailable-date list after saving: copied dates get
new IDs. Save a schedule before deleting inherited dates. Adding a date to an
inherited schedule first copies that schedule and its dates; the inherited schedule
must already be valid. Parent-level endpoints remain available for legacy clients
and continue to affect options that have not been detached.

No existing schedule or approval records are deleted by migration. Schema changes
add nullable `schedule_any_day`, `schedule_any_time` to `provider_service_option`
and the `provider_option_availability` table. Existing null flags select parent
fallback. Deploy schema changes before application code if automatic Hibernate
schema update is disabled. Do not drop the parent schedule data during rollout or
rollback. Existing approved options keep their recorded approval; completion still
requires a schedule where the parent service has availability enabled.

Option schedules do not bypass provider-level booking conflicts. An overlapping
ONE_AT_A_TIME booking blocks other service options across parent services.
