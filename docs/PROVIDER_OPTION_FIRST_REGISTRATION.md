# Provider option-first registration: frontend handoff

This is available only after deployment of the backend change. The provider must
already have a profile and authenticate with a SERVICE_PROVIDER bearer token.

Select a parent category to browse its service options using the existing service
setup/catalog APIs. Select at least one option, then call:

```http
POST /api/v1/providers/me/service-registrations/options
Authorization: Bearer <provider access token>
Content-Type: application/json
```

```json
{"serviceId": 3, "optionIds": [12, 13]}
```

`serviceId` is the parent provider type ID. IDs must be positive; `optionIds`
must be nonempty and contain no duplicates. The selected options must be active
and valid for that parent, and existing selection-count and shared-option rules
apply. Invalid selections return 400; a shared option already registered under
another assignment returns 409. No parent-level experience is requested.

The server creates the parent assignment if needed or reuses the existing one.
The operation adds options to the existing selection; it does not remove earlier
options or intentionally reset their reviews. It returns HTTP 200 with an
`assignment` object and the complete `options` array, for example:

```json
{
  "assignment": {"assignmentId": 14, "providerTypeId": 3, "providerTypeName": "Tourism", "experienceYears": null, "status": "ACTIVE", "providerStatus": "ACTIVE", "adminStatus": "ACTIVE", "verificationStatus": "PENDING", "emergencyOverride": false, "emergencyOverrideReason": null, "emergencyOverrideExpiresAt": null, "requiredDocumentTypeIds": [], "missingDocumentTypeIds": []},
  "options": [{"providerOptionId": 22, "optionId": 12, "code": "GUIDE", "name": "Tour Guide", "providerStatus": "ACTIVE", "adminStatus": "PENDING", "verificationStatus": "PENDING", "reviewedBy": null, "reviewedAt": null, "reviewNote": null, "icon": null}]
}
```

The returned `assignmentId` is still used by existing configuration, requirements,
document and onboarding APIs. An existing assignment's experience and other
settings are not overwritten by this operation. The older assignment-first and
combined registration APIs continue to work; this endpoint does not delete or
migrate existing registrations. Refresh server state after changes because approval
and completion rules remain in effect.

Parent `experienceYears` is optional on legacy service-assignment and combined
registration requests. Omitting it preserves an existing value; a new assignment
stores null. Explicit legacy values must remain between 0 and 100. Do not show
parent experience in the new flow.

For option-specific experience, admins must create a separate numeric provider
requirement field for each option and use `reuseScope: ASSIGNMENT`. Submissions
are keyed by assignment and field ID: a single field shared by multiple options
has one shared answer, not one answer per option. Do not use the same shared
field ID when answers must differ. The app loads each option's schema and saves
each field ID and value using the existing submissions endpoint.

This selection endpoint is the first step only. It does not implement a global
provider schedule, option-level draft submission, or changes to document reuse and
dynamic field behavior. Option-specific schedule APIs are described in
`PROVIDER_OPTION_AVAILABILITY_API.md`; legacy assignment-scoped APIs also remain.
Continue to use the existing configuration APIs for the remaining registration
steps. Do not assume selecting an option means it is approved or immediately bookable.
