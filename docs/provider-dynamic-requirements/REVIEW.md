# Provider dynamic requirements: final review

Status: implemented and tested locally. **Not committed, pushed or deployed.** The contract is in [API.md](API.md), and the examples are in [fixtures/](fixtures/).

## 1. Effect on existing bookings

I traced every code path that reads a registration's `verificationStatus`, `status`, `adminStatus` or `providerStatus`:

| Path | Reads registration status? | Effect when the registration returns to PENDING |
|---|---|---|
| Customer availability and search (`CustomerAvailabilityService`, `CustomerDiscoveryService`) | yes | The provider is no longer offered for **new** bookings. This is intended. |
| New booking and offer acceptance (`CustomerBookingService.prepare` → `requireApprovedProvider`) | yes | New bookings and acceptance are refused. See section 2. |
| Provider and customer booking lists and details, chat, contact (`ProviderBookingListService`, `BookingProviderService`, `Chat*`) | no | None. |
| Journey start, arrival, live location, start code, completion (`LiveTrackingService`, `BookingRequestService`) | no (status) | None. |
| Cancellation, refunds, no-show, extensions (`BookingCancellationService`, `NoShowClaimService`, `BookingExtensionService`) | no | None. |
| Payment, wallet, payouts, withdrawals (`service/finance`) | no | None. |

**Result:**
- Changing service information never cancels, hides or blocks an existing booking, whether it's accepted, upcoming, ongoing or paid.
- It doesn't block payment, cancellation or payout either.
- Separately, the provider's *account* status (`SUSPENDED`, penalty hold) has its own checks. That's unrelated to this work and unchanged.

**Defect, reported only and not fixed (it's in the booking flow):**
- Customer live tracking (`LiveTrackingService` line 246 → `ProviderSearchFields.attributes`) shows a provider's customer-visible attributes only when they're `APPROVED`. One example is a vehicle plate.
- If a provider changes such an answer during an ongoing booking, the new value is `PENDING` and the old value has been overwritten. The attribute **disappears from the customer's tracking screen** until an admin approves it.
- On staging this would affect vehicle type, plate, model and colour, which are review-required except colour.
- Possible fixes, for a separate decision:
  - Save the provider's public attributes on the booking when it's confirmed.
  - Or refuse changes to customer-visible fields while the provider has an active booking.

## 2. Accepting an offer that was already sent

- **Already re-checked.** `BookingRequestService.accept` → `CustomerBookingService.reserveRequestBooking` → `prepare` → `requireApprovedProvider`.
- **What the check requires:**
  - A linked registration with `status`, `providerStatus` and `adminStatus` all `ACTIVE` and `verificationStatus` `APPROVED`.
  - And `ProviderServiceOption.canAcceptBookings()`: option `providerStatus` ACTIVE, `verificationStatus` APPROVED, `adminStatus` APPROVED or ACTIVE.
- **Result:** an offer sent before the registration became unapproved, paused or restricted **cannot be accepted**. No booking is created, and the transaction rolls back.
- **Remaining gaps (none of them a safety problem):**
  1. The refusal is a **400** with detail "Provider N is not active for this shared service option" and no `code`, not a 409.
  2. The offer stays `PENDING` until it expires normally. The request's expiry and re-dispatch handling are unchanged, so in sequential dispatch the next provider is reached only when this offer times out (60 s).
- **Smallest correction (proposal only, not implemented):**
  - In `accept`, catch the eligibility failure.
  - Mark only that offer `DECLINED`.
  - Hand off to the existing decline path, so dispatch moves on straight away.
  - Return 409 with code `PROVIDER_NOT_ELIGIBLE`.
  - No change to expiry, other offers or the request lifecycle.

## 3. Permission matrix as implemented

| Registration state | Answers (common) | Answers (option) | Languages, skills, certificates, education, experience, parent schedule, legacy areas | Option schedule and areas | Unavailable dates |
|---|---|---|---|---|---|
| PENDING, REJECTED or APPROVED verification, admin ACTIVE | ✓ | ✓ unless the option is restricted | ✓ | ✓ unless the option is restricted | ✓ |
| Provider-paused (`providerStatus` INACTIVE) | ✓, stays paused | ✓ | ✓ | ✓ | ✓ |
| Admin INACTIVE | 403 `REGISTRATION_RESTRICTED` | 403 | 403 | 403 | ✓ |
| Unknown status value | 403 `REGISTRATION_STATUS_UNKNOWN` | 403 | 403 | 403 | ✓ |
| Option admin SUSPENDED or INACTIVE | ✓ | 403 `OPTION_RESTRICTED` for any field affecting that option | ✓ | 403 for that option | ✓ |

How specific cases are decided:
- **Common fields that apply to several options:** a field with no `optionIds`, owned by the registration's service, is checked against the registration only.
- **A field shared by an allowed option and a restricted option:** 403. The frontend rule in API.md section 4 (check every listed option) matches this exactly.
- **Canonical shared registrations:** a shared option is registered once, under one registration (`registeredUnderAssignmentId`). Edits are checked against that registration and that option. *Limitation:* the provider's **other** linked registration (for example the Caregiver one, for Care Ride) is not consulted.
- **Overriding a reused value:** treated as an ordinary write to this registration. The source registration's status is irrelevant, because its row isn't touched.

**editPolicy matches enforcement:** both are produced by `RegistrationEditGuard`. The only extra knowledge the frontend needs is the multi-option rule above, which is in the schema's `optionIds`.

**Paused stays paused:** checked for every edit path:
- submissions
- languages
- skills, certificates, education
- options
- schedules and areas
- experience PATCH
- re-POST of the registration (this one is new behaviour)

The only path that still activates a registration is the **bulk** `PUT /providers/me/service-types`. That's a selection operation, it was left as it is, and the documentation says not to use it for edits.

**A known oddity:** on a restricted registration, even a PUT of identical values returns 403, because the permission check runs before the no-op check.

## 4. Concurrency limitations

- **The ETag covers this registration's own answer rows only.** It doesn't change when:
  - an admin reviews an answer
  - the catalog changes
  - the provider's profile changes
  - another registration's reused source changes

  A client can therefore hold a stale view of statuses and reused values without getting a 412. A write still can't overwrite another client's write, because the revision protects those.
- **A delayed retry of `RESUBMIT`:** if it arrives after an admin has already rejected the answer again, it would resubmit again unless `If-Match` is sent. With `If-Match` it gets 412.
- **Without `If-Match`:** the last write wins. The no-op and changed-value decisions are made before the row lock is taken.
- **Checked on MySQL 8.0:** a second session's compare-and-update waited for the first session's commit, then updated 0 rows, which becomes a 412.

## 5. Migration (V014)

- **Configuration:** staging runs with `FLYWAY_ENABLED=true` and `JPA_DDL_AUTO=validate` (`infrastructure/compute.tf`), so V014 is applied at startup. Production has no workflow in this repo, so its configuration is unknown.
- **Test on MySQL 8.0** (throwaway container, populated tables, then V014):
  - Took 0.3 s.
  - Every existing assignment got `submission_revision = 0`.
  - Every existing column of the assignment table and the whole submissions table were byte-identical before and after. This included activity, verification and review metadata.
  - New rows default to 0.
  - The compare-and-update returned 1 row, then 0 rows on the stale revision.
- **Deployment:**
  - `ALTER TABLE … ADD COLUMN … DEFAULT 0` is an online, instant change on MySQL 8.0.12 and later.
  - The entity maps the column as read-only from JPA, so `validate` passes once V014 has run.
  - Deploy order: V014 is applied at application start, in the same release.
  - Rollback needs no data change, because the older application ignores the column.

## 6. Changed files

- **New:** `RegistrationEditGuard`, `UpdateProviderExperienceRequest`, `V014__submission_revision.sql`
- **Main changes:** `ServiceCustomFieldService` (the save path, condition validation, shared-code check)
- **Permission checks added to:** `ProviderAvailabilityService`, `ProviderOptionAvailabilityService`, `ProviderQualificationService`, `ServiceOptionService`
- **Other changes:**
  - `ProviderTypeService` (PATCH, no re-POST reactivation) and `ProviderTypeController`
  - `ProviderCustomSubmissionController` (ETag, If-Match)
  - `ProviderCustomSubmissionRequest` (action)
  - `ProviderOnboardingResponse` and `ProviderCompletionCalculator` (editPolicy)
  - `ServiceProviderTypeAssignment` and its repository (revision)
  - `SecurityConfig` (CORS: If-Match allowed, ETag exposed)
- **Tests:**
  - `ProviderSubmissionEditingTest` (20): no-ops, actions, clearing, 412, 409, value rules, permissions
  - `ProviderConditionFixturesTest` (4): runs the shared fixture file
  - `RegistrationEditGuardTest` (3)
  - `ProviderTypeExperienceTest` (+3)
  - `ProviderCustomSubmissionControllerTest` (1)
  - Two existing tests adjusted for the new mocks and condition validation

## 7. Test results

`mvn test`: **922 tests, 0 failures, 0 errors, 1 skipped.** The skip is `NotificationRedisFanoutIntegrationTest`, which skips itself (`assumeTrue`) when no Redis server is reachable locally. It's unrelated to this work.

## 8. Before staging and production

1. Confirm the commit staging actually runs. This machine has no AWS or GitHub CLI, so I couldn't check.
2. On staging after deploy:
   - Check the Flyway history shows V014 and the app started with `validate`.
   - GET submissions returns an `ETag`, and the CORS-exposed header is readable from the web origin.
   - A stale `If-Match` returns 412.
   - An admin-inactive registration returns 403.
   - A paused registration stays paused after edits.
3. Confirm how production is deployed and migrated.
4. Before tightening completion rules: run the empty-required-answer audit (query in the earlier proposal).
5. Decisions still open:
   - The live-tracking attribute defect (section 1).
   - The offer-acceptance improvement (section 2).
   - Whether admin reviews should raise the revision (section 4).
