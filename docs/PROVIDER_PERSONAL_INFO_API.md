# Provider Personal Information: phone number and personal address

| | |
|---|---|
| Built | 2026-12-03 |
| Deployed | **No.** Not on `https://jobhub.pentarixlabs.com` yet. These endpoints return `404` there until the next deploy. |
| Auth | `Authorization: Bearer <access token>`, role `SERVICE_PROVIDER`. Other roles get `403`. |
| Errors | RFC 9457 problem details with a machine-readable `code`, plus an `errors` map (field → message) for field errors. See [§3](#3-error-body). |

`PUT /api/v1/providers/me/profile` is unchanged. It does **not** take a phone number or an address, and these flows
do not use it.

| Purpose | Method and path |
|---|---|
| Read current phone / email | `GET /api/v1/providers/me/contacts` |
| Phone change, step 1: send code | `POST /api/v1/providers/me/contacts/phone/otp` |
| Phone change, step 2: verify and save | `POST /api/v1/providers/me/contacts/phone/verify` |
| Email change (same flow, for later) | `POST /api/v1/providers/me/contacts/email/otp`, `.../email/verify` |
| Read personal address | `GET /api/v1/providers/me/personal-address` |
| Save personal address (full replacement) | `PUT /api/v1/providers/me/personal-address` |
| Clear personal address | `DELETE /api/v1/providers/me/personal-address` |

---

## 1. Phone number

The phone number is a sign-in identifier on the **user account**, not a profile field. It changes only through
this two-step flow. Step 1 sends a 6-digit SMS code to the **new** number. Step 2 checks the code and only then
saves the number. Nothing on the account changes until step 2 succeeds, so an unverified number is never saved.

Do **not** use `/api/v1/auth/otp/request` or `/api/v1/auth/otp/verify` for this. Those endpoints are for sign-in
and registration only, and their codes are not accepted here. Codes from this flow are not accepted there either.

### 1.1 Read current contacts

`GET /api/v1/providers/me/contacts` → `200`

```json
{"email": "nimal@example.com", "emailVerified": true, "phoneNumber": "+94771234567", "phoneVerified": true}
```

`phoneNumber` is `null` for a provider who registered with email or Google and never added a number. `email` is
`null` for a phone-only account. Use this call to fill the Personal Information screen and to refresh it after
a change.

### 1.2 Step 1: send code

`POST /api/v1/providers/me/contacts/phone/otp`

```json
{"phoneNumber": "+94771234567"}
```

`200 OK`:

```json
{"destination": "+94771234567", "expiresIn": 300, "resendAfterSeconds": 60}
```

- `expiresIn`: how many seconds the code stays valid.
- `resendAfterSeconds`: how long to wait before enabling "Resend".
- To resend, call step 1 again with the same number. Only the **latest** code for that number works.

### 1.3 Step 2: verify and save

`POST /api/v1/providers/me/contacts/phone/verify`

```json
{"phoneNumber": "+94771234567", "otp": "123456", "currentPassword": "••••••••"}
```

`currentPassword`:

- **Required** when the account signs in with a password.
- Ignored for phone-OTP-only and Google accounts; send `null` or omit it.
- If the app doesn't know the account type, show the password field and handle `CURRENT_PASSWORD_REQUIRED`.

`200 OK` returns the updated contacts, in the same shape as §1.1:

```json
{"email": "nimal@example.com", "emailVerified": true, "phoneNumber": "+94771234567", "phoneVerified": true}
```

Use this response to update the screen. `GET /api/v1/providers/me/contacts` returns the same data later.

### 1.4 Rules

| Rule | Value |
|---|---|
| Number format | E.164: `+`, country code, then the number, 8–15 digits in total (`^\+[1-9][0-9]{7,14}$`). Example: `+94771234567`. Convert local input such as `0771234567` in the app before sending. |
| Code | 6 digits, sent by SMS through the same gateway as sign-in codes |
| Code lifetime | 300 seconds |
| Resend cooldown | 60 seconds, counted both per account and per destination number |
| Hourly cap | 5 phone codes per account in any rolling hour (configurable on the server) |
| Wrong attempts | 5 per code. A wrong `currentPassword` also uses an attempt. The 5th failure closes the code, so the user must request a new one. |
| Number already used | Checked at both steps. A number registered to another account is refused with `409 PHONE_ALREADY_REGISTERED`. |
| Same number, already verified | `400 PHONE_ALREADY_VERIFIED`; there is nothing to change. |
| Same number, not verified yet | Allowed. The same two steps verify the current number. |
| No phone yet (email/Google provider) | Use the same two steps to add a number. No other endpoint is needed. |

### 1.5 Effect on sign-in and sessions

- **Phone-OTP sign-in** uses the new number immediately. The old number no longer signs in to this account, and it
  becomes free for another account to register.
- **Password sign-in** uses username or email, so it is not affected.
- **Existing sessions stay valid** on every device, including the current one. Access and refresh tokens do not
  contain the phone number, so the user doesn't need to sign in again and the app doesn't need to refresh tokens.
- To sign out other devices after a change, call `POST /api/v1/auth/logout-all` (existing endpoint). Nothing
  does this automatically.
- Provider profile, approvals, bookings, wallet and bank accounts are not changed.

### 1.6 Errors for this flow

| Status | `code` | `errors` key | When / what to do |
|---|---|---|---|
| `400` | `VALIDATION_FAILED` | `phoneNumber`, `otp` | Missing or wrongly formatted number, or OTP not six digits. Show `errors[field]`. |
| `400` | `PHONE_ALREADY_VERIFIED` | – | Step 1 with the account's current, already verified number. |
| `400` | `OTP_INVALID` | `otp` | Wrong code; attempts remain. Let the user retry. |
| `400` | `OTP_EXPIRED` | `otp` | Code expired or already used, or there is no pending code for this number. Offer "Send new code". |
| `400` | `OTP_ATTEMPTS_EXCEEDED` | `otp` | Too many wrong attempts; this code is closed. Offer "Send new code". |
| `400` | `CURRENT_PASSWORD_REQUIRED` | `currentPassword` | Password account sent no password. Show the field. |
| `400` | `CURRENT_PASSWORD_INCORRECT` | `currentPassword` | Wrong password. This used up one code attempt. |
| `409` | `PHONE_ALREADY_REGISTERED` | – | The number belongs to another account. Show "This number is already in use". |
| `429` | `OTP_RESEND_TOO_SOON` | – | Step 1 again within 60 seconds. Use `retryAfterSeconds` (also sent in the `Retry-After` header). |
| `429` | `OTP_HOURLY_LIMIT` | – | 5 codes in the last hour. Use `retryAfterSeconds`. |
| `401` | – | – | Access token missing or expired. Refresh the token as usual. |
| `403` | – | – | The account doesn't have the `SERVICE_PROVIDER` role. |
| `404` | – | – | The user account no longer exists. |

A wrong code returns `400`, **not** `401`, so don't treat it as a sign-out.

---

## 2. Personal address

This is the provider's own home address, shown under Personal Information. It is stored separately from
everything else, and saving or clearing it **never** changes:

- service areas or service locations (`/providers/me/service-areas` and similar),
- coverage or booking matching,
- the provider's market (`marketId` on the profile),
- verification, approval or availability.

Only the provider can read or change it through these endpoints.

### 2.1 Read

`GET /api/v1/providers/me/personal-address` → `200`

```json
{
  "address": {
    "addressLine1": "12 Lake Road",
    "addressLine2": "Apartment 4B",
    "city": "Colombo",
    "district": "Colombo",
    "province": "Western",
    "postalCode": "00500",
    "countryCode": "LK",
    "latitude": 6.927100,
    "longitude": 79.861200,
    "updatedAt": "2026-12-03T04:30:00Z"
  }
}
```

If no address has been saved, or it was cleared, the response is `200` with `{"address": null}`, not `404`.

### 2.2 Save (full replacement)

`PUT /api/v1/providers/me/personal-address`

```json
{
  "addressLine1": "12 Lake Road",
  "addressLine2": "Apartment 4B",
  "city": "Colombo",
  "district": "Colombo",
  "province": "Western",
  "postalCode": "00500",
  "countryCode": "LK",
  "latitude": 6.9271,
  "longitude": 79.8612
}
```

`200 OK` returns the same body as §2.1.

`PUT` **replaces the whole address**: any optional field you omit or send as `null` is saved as `null`. Always
send every field the form shows. There is no `PATCH`. The first `PUT` creates the address.

| Field | Required | Rules |
|---|---|---|
| `addressLine1` | yes | Not blank, at most 255 characters, trimmed |
| `addressLine2` | no | At most 255 characters; blank is saved as `null` |
| `city` | yes | Not blank, at most 100 characters |
| `district` | no | At most 100 characters |
| `province` | no | At most 100 characters |
| `postalCode` | no | 3–20 letters, digits, spaces or hyphens; saved upper case |
| `countryCode` | no | ISO 3166-1 alpha-2 (for example `LK`); saved upper case. Not checked against the market. |
| `latitude` | with `longitude` | −90 to 90; stored to 6 decimals |
| `longitude` | with `latitude` | −180 to 180; stored to 6 decimals |

Send `latitude` and `longitude` together (for example from a map pin) or leave both out. Sending only one is
rejected with `COORDINATES_INCOMPLETE`.

### 2.3 Clear

`DELETE /api/v1/providers/me/personal-address` → `204 No Content`.

Clearing is allowed. It is idempotent, so clearing an address that isn't set also returns `204`. Afterwards,
`GET` returns `{"address": null}`.

### 2.4 Errors for the address

| Status | `code` | `errors` key | When |
|---|---|---|---|
| `400` | `VALIDATION_FAILED` | `addressLine1`, `city`, `postalCode`, `countryCode`, `latitude`, `longitude`, … | A field breaks the rules in §2.2. Show `errors[field]`. |
| `400` | `COORDINATES_INCOMPLETE` | `latitude` or `longitude` | Only one coordinate was sent. |
| `404` | `PROVIDER_PROFILE_NOT_FOUND` | – | The provider hasn't completed `PUT /providers/me/profile` yet. |
| `409` | – | – | Two saves raced while the address was being created for the first time. Reload and retry. |
| `401` / `403` | – | – | Same as §1.6. |

---

## 3. Error body

```json
{
  "type": "about:blank",
  "title": "Invalid request value",
  "status": 400,
  "detail": "Verification code is invalid or expired",
  "instance": "/api/v1/providers/me/contacts/phone/verify",
  "code": "OTP_INVALID",
  "errors": {"otp": "Verification code is invalid or expired"}
}
```

Bean-validation failures have `"title": "Validation failed"`, `"code": "VALIDATION_FAILED"` and one message per
field in `errors`. A `429` also has `retryAfterSeconds`. Branch on `code`, not on `detail`; the wording of
`detail` may change.

The same codes now also come back from the customer contact-change endpoints
(`/api/v1/customers/me/contacts/...`), because both use the same service. The `detail` texts there are
unchanged, except that expired codes and exhausted codes now each have their own message.
