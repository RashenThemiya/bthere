# Doctor channeling: CareHub setup and implementation plan

Status: proposed product configuration and implementation plan, not a claim that channeling is already implemented or deployed. Examples are illustrative and require business approval. Review local laws, professional verification and payment agreements before launch.

## 1. First release

Patients book an in-person session with a named doctor at a clinic, pay for one patient and receive a queue number and estimated time. A session belongs to one doctor and one location and may contain many patient bookings. The doctor sees one patient at a time. An approved clinic manages its doctors and sessions. Doctors do not need accounts in the first release; a shared doctor directory prevents each clinic from creating its own independent profile. Each clinic?doctor relationship requires CareHub verification and a doctor agreement letter. Online consultations, medical records, prescriptions, insurance and cash are out of scope.

## 2. Existing option configuration

| Setting | Recommendation | Notes |
|---|---|---|
| Service / option | Doctor Channeling / In-person Consultation | Start with one option; specialties are searchable doctor attributes. |
| Scheduling | `TIME_BASED` | Session date and start in the market timezone. |
| Delivery | `CUSTOMER_TO_PROVIDER` | Approved fixed clinic location. |
| Selection | `DIRECT_REQUEST` | Patient chooses a doctor. The existing request still requires a provider offer and acceptance; automatic session booking needs development. |
| Fulfillment | `MANY_CUSTOMERS_ONE_PROVIDER` | This is an existing accepted value, but does not itself implement numbered sessions or sequential consultations. |
| Booking mode and capacity | Verify with implementation tests; do not assume `MANY_AT_A_TIME` alone is safe | Session capacity must be enforced separately. Avoid changing capacity on a live service to simulate a queue. |
| Required providers | 1 | One doctor per session. |
| Pricing | `FIXED`, admin-owned for pilot | Each patient pays a fixed fare; per-doctor or per-session rates require checking current rate scope or new work. |
| Payments | CARD and WALLET, after end-to-end verification | Existing option defaults list more methods than the booking-request payment flow supports; explicitly restrict supported methods. |
| Live GPS | `NONE` | A fixed clinic does not require trip tracking. |
| Notice | Example 120 minutes | Existing option notice applies to booking start; session-specific closing rules need work. |

Existing generic registration, option availability, pricing, booking, payment, notification, rating and refund components are candidates for reuse. Configuration alone does not produce the session workflow described here. Current docs state that several components are implemented locally and deployment is unverified.

## 3. Clinic registration and shared doctor directory

The clinic registers as a provider, supplies its organization and contact details, fixed location and supporting documents, selects Doctor Channeling, and waits for CareHub approval. The exact legal and verification fields and how a clinic account maps to an existing provider account need confirmation. Only authorized clinic staff may manage doctors, sessions and payouts.

### Adding a doctor

1. The clinic searches the shared directory for an existing doctor by name or professional registration details.
2. If found, the clinic selects that profile and uploads a doctor agreement letter specific to that clinic. There is no doctor-account invitation or doctor login in the first version.
3. If not found, the clinic submits a new doctor profile, credentials and the clinic-specific agreement letter for review.
4. CareHub checks for duplicates using professional registration number **and issuing authority**, verifies credentials, and verifies the doctor?s consent to the relationship. A matching number is a review signal, not proof; names alone cannot establish identity.
5. Admin approves the doctor profile and the clinic?doctor relationship separately. Only an approved relationship can publish sessions. Other clinics may see the approved doctor in the shared directory and submit their own agreement letter for CareHub verification.

The agreement should identify both parties, state the doctor agrees to be listed and provide sessions at that clinic, and include a date and signature. CareHub can contact the doctor through independently verified details to confirm consent; define an operational verification process. If a relationship is rejected or withdrawn, preserve the audit history and prevent new sessions, with an operational process for existing bookings. Admin needs a reviewed duplicate-merge process that preserves relationships and booking history.

### Fields and ownership

| Field | Owner / input | Required | Review and visibility |
|---|---|---|---|
| Clinic legal name, contact and address | Clinic account and fixed location | Yes | CareHub approves clinic; only appropriate business details are public. |
| Doctor name | Shared doctor profile, submitted by clinic | Yes | Admin reviews; public after approval. |
| Registration number and issuing authority | Shared profile, text / controlled authority | Yes | Verify against appropriate official register; use for duplicate review. |
| Registration evidence and expiry where applicable | Shared profile, document / date | Yes where applicable | Restricted to authorized reviewers; track expiry. |
| Specialty | Shared profile, admin-managed controlled choice or multi-choice | Yes | Approve each claimed specialty against evidence. Searchable publicly. |
| Qualifications | Shared profile, details and evidence | Yes | Review evidence; show only approved summary. |
| Languages and experience | Shared profile | Languages recommended; experience optional | Verify where needed; publish approved information. |
| Doctor agreement letter | Per clinic?doctor relationship, document | Yes | Restricted; verify consent separately for every clinic. |

Example specialty choices: Ophthalmology (eye), Dermatology (skin), Cardiology (heart), Paediatrics (children) and General Medicine. CareHub administrators manage the choices. A clinic selecting an existing doctor does not independently alter approved specialties; corrections go through review. Existing provider dynamic requirements may help collect details and reviewed uploads, but a shared searchable doctor directory, relationship-specific documents and specialty search are not established as supported and require design and implementation. Do not assume provider-scoped fields can model a shared doctor profile.

Avoid collecting patient symptoms, diagnoses, medical records or identity documents as default booking fields. Add sensitive fields only after defining necessity, legal basis, access and retention. Availability is a weekly template, not a session or queue.

## 4. Session setup — new capability

Authorized staff create each dated session with doctor, clinic, local start time and timezone, capacity, estimated minutes per patient, booking opening/closing times, fixed fee reference, and live queue enabled/disabled. Example only: start 17:00, 20 patients, 10 minutes, queue enabled. Set an expected end for display and validate overlaps; estimates do not guarantee service by that time. Specify breaks and exceptional dates when supported. Publish only when doctor, location, pricing and policy are valid. Snapshot booking terms; record changes and notify affected patients. Do not silently reduce capacity below active reservations.

Recommended statuses: DRAFT, PUBLISHED, IN_PROGRESS, PAUSED, COMPLETED and CANCELLED. Ensure only authorized staff can update a session and keep an audit record. Start, pause, resume and close actions need safeguards against duplicate or conflicting requests.

## 5. Booking and patient fields

Patient searches by doctor or specialty, or opens a map showing approved clinic locations. A clinic marker can show its address, verified doctors and specialties, published session periods, prices and available places. The patient selects a doctor, clinic and session; sees capacity, approximate times, full fee, refund destination, cancellation terms and live-queue availability. Confirm what existing map features support; directory and session filters need implementation. Collect patient name, a contact number, and whether booking is for self or another person; collect other patient information only when necessary. One booking covers one patient in v1. Confirm contact information without exposing private data to other patients.

Reserve capacity atomically while payment is pending, with a short configurable expiry; release on failed/expired payment. Allocate a unique session number once payment is verified and the booking is confirmed. Lock session capacity / enforce database uniqueness so simultaneous requests cannot oversell or duplicate numbers. Confirmation, payment callbacks and retries must be idempotent. Do not use a pending number as a confirmed ticket. If cancellations leave numbers unused, do not renumber or reuse them in v1; availability comes from active reservations, not highest issued number. Limit sales using both capacity and the booking-close rule. If payment succeeds after a hold expires, do not silently oversell: reconcile and refund or offer a new place.

## 6. Number and time estimates

Initial estimate = session start + (queue number − 1) × estimated minutes per patient. Display the estimate as approximate, not a guaranteed appointment. When live queue is enabled, staff call a number, mark skipped and recall a skipped patient; cancelled bookings do not count as waiting. Compute the updated wait using actual eligible waiting patients ahead, not just subtraction of numbers, and show the timestamp and whether the session is paused or delayed. If progress is stale or unavailable, display the initial estimate with a clear stale label instead of an authoritative live wait. When disabled, retain the initial estimate and do not require updates. Patient screens must not reveal other patients’ names or medical details.

## 7. Prices, platform charges and settlement

Existing fixed-rate pricing sets a total fare, and platform commission is deducted from it; it is not an extra customer charge. Commission resolution is rate, option, service, then 0%. Example only: total LKR 2,000, commission 10% = LKR 200, provider earnings LKR 1,800. These are proposed examples, not actual CareHub fees. Existing documentation does not establish a separate clinic share, separate patient booking charge, per-doctor rate, or payment processor fee accounting for this scenario. Do not promise those until designed and tested. The intended first-release recipient is the clinic: after a qualifying completed appointment, credit its available CareHub wallet balance and let the clinic pay the doctor separately under their agreement. Show the clinic share as pending before settlement; decide the precise release condition and dispute/refund rules. Confirm that clinic accounts can own wallets and receive settlement while a separate doctor is associated with the session; this may require new work. Agree payout and withdrawal procedures before launch. Snapshot fare, currency, commission and policy when confirmed; display the total and agreed breakdown before payment. Verify processor costs, tax and payout rules with finance and the payment provider.

## 8. Cancellation, refund and no-show policy

Proposed pilot terms for business and legal approval, not configured defaults: patient cancels at least 24 hours before session start: 100% refund; less than 24 hours before start: 50%; after session start or patient no-show: review under disclosed clinic policy. Doctor/clinic cancellation or service failure: 100% refund. Explain exactly which fees are refundable and any retained amount before payment. Set a service-specific versioned policy and snapshot it per booking; use cancellation preview before confirming cancellation. Example percentages are product decisions, not a statement of legal entitlement.

Current paid-booking cancellation documentation says refunds for card and wallet bookings go to the customer’s **CareHub wallet**, not automatically to the original card. Tell patients before paying; original-card refund requires separate verified support. The current time-based flow blocks customer cancellation after booked start by default. Provider cancellation gives 100% wallet refund. Session-wide cancellation, rescheduling consent, patient no-show and disputes need dedicated design and testing; do not equate a late patient with proven no-show. Avoid applying the generic provider no-show workflow to clinic queues without review.

**Launch blocker:** the generic auto-cancel can refund a paid time-based booking after its booked start and apply a default 50% provider no-show penalty. A normal long queue or delay could trigger it incorrectly. Build and test session-aware rules before using the existing flow; do not disable this global protection for other services. Define doctor absence, delays, session cancellation and patient notification separately. Also adapt start-code and completion requirements for clinic check-in; don't assume a doctor can complete every patient booking with the current generic flow unchanged.

## 9. Operations, privacy and notifications

Send booking/payment confirmation, number and estimate; notify changes, delay, cancellation and refunds. A queue update should not expose patient names to the public. Support needs an authorized view of sessions, payment state, cancellation/refund and audit history, with limited patient data. Restrict registration documents and patient details to authorized roles, log access and changes, configure retention and deletion rules, and protect data in transit and at rest. Provide an accessible support contact and handle incorrect charges, doctor absence and queue disputes.

## 10. Build and verification order

1. Confirm clinic onboarding, professional and agreement-letter verification, duplicate handling, consent, commercial terms, clinic wallet ownership, prices, refund destination and policy.
2. Configure a test market, service, option, approved test doctor, fixed clinic and fixed rate. Verify supported settings and payment configuration in a non-production environment.
3. Implement the shared doctor directory, duplicate review, clinic?doctor agreement review and permissions; then implement session records, capacity holds, unique number allocation and payment reconciliation.
4. Implement session-aware booking, cancellation, delay, no-show and completion; prevent generic auto-cancel and penalties from incorrectly affecting channeling.
5. Implement optional queue controls, estimates, notifications and patient privacy controls.
6. Test simultaneous last-place bookings, duplicate payment callbacks, hold expiry and late payment, cancellation without renumbering, queue skip/recall, pause/delay, session cancellation, refund amounts and wallet destination, staff authorization, timezone/DST, and provider absence. Reconcile payment and payout totals.
7. Pilot with a small number of verified doctors only after these checks and deployment verification.

Reference: [provider option availability](PROVIDER_OPTION_AVAILABILITY_API.md), [booking requests](BOOKING_REQUESTS_API.md), [pricing](PRICING_API.md), [platform fees](PLATFORM_FEES_API.md), [refund policy](REFUND_POLICY_API.md), [cancellation and refund](CANCELLATION_REFUND_API.md), [auto-cancel](BOOKING_AUTO_CANCEL.md), [provider requirements](provider-dynamic-requirements/API.md), and [customer requirements](CUSTOMER_REQUIREMENTS_API.md).
