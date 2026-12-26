# Customer app: phone sign-in, registration and password reset

Written for the customer app developer. It answers your authentication questions in plain terms: what exists, which
call to make on each screen, and what is still missing. Updated 2026-12-22.

**Short answer: registration with password creation and forgot/reset password are already built and live on
staging. You can start now.** No new backend work is needed for your two priorities. The Provider app uses the same
endpoints and keeps working unchanged.

Base URL for staging: `https://staging-api.bthere.site`. Every path below starts with `/api/v1`.

**What I checked on staging today:**

- `POST /auth/password/phone/reset` with a fake token returns `401 AUTHORIZATION_INVALID_OR_EXPIRED`, so the endpoint
  is deployed.
- `POST /me/password/setup/authorize` without a token returns `401`.
- `GET /legal-documents/current` works, but returns no documents.

I did not send a real OTP, so no SMS was sent.

The full technical contract is in [PROVIDER_PHONE_AUTH_API.md](PROVIDER_PHONE_AUTH_API.md). Despite the name, it
covers Customers too. Its top line still says "not deployed"; that line is out of date.

---

## Status overview

| # | Your requirement | Status |
| --- | --- | --- |
| 1 | Phone + password login | ✅ Ready |
| 1 | Supported countries list API | ⚠️ Partly: no countries API; see §1 |
| 2 | Register: phone → OTP → password → profile | ✅ Ready |
| 2 | Know whether a verified account has a password | ✅ Ready (`GET /me/security` → `hasPassword`) |
| 3 | Forgot password: OTP → verify → new password → sign out everywhere | ✅ Ready |
| 4 | OTP and password rules, limits, separate purposes | ✅ Ready (values in §4) |
| 5 | Tokens, refresh, logout, several devices | ✅ Ready |
| 6 | Terms and Privacy API | ✅ API ready, ⚠️ **no documents published on staging yet** |
| 6 | Record that the user accepted Terms | ❌ Not built |
| 6 | Account deletion | ✅ Ready |
| 6 | Support info (FAQ, contacts, tickets) | ✅ Ready |
| 7 | Swagger / OpenAPI | ⚠️ There is no generated Swagger. The Markdown docs are the contract. |
| 7 | Test OTP without real SMS | ❌ Not built. Every OTP sends a **real SMS** (see §7). |

---

## 1. Phone number format and countries

- Always send the number in **E.164 format**: `+` and country code, no spaces or leading 0. Example: `0771234567`
  becomes `+94771234567`. The server checks it against `^\+[1-9][0-9]{7,14}$`.
- Accepted country codes are a server setting. Today every country code is accepted, but SMS delivery has only
  been arranged for Sri Lanka (Text.lk).
- **There is no "supported countries" API.** `GET /markets`, which needs a token, returns the markets, each with a
  `phoneCode` (Sri Lanka: `+94`). Before sign-in, hard-code **+94 (Sri Lanka)** in the app for now. If you need a
  public countries list, ask and it will be built.

## 2. Registration (new customer)

The same two OTP calls handle **both registration and OTP sign-in**. The server decides which one it is:

- a new phone number creates an account;
- a known phone number signs into that account.

There is no separate "register" call for phones.

| Screen | Call | Notes |
| --- | --- | --- |
| Enter phone | `POST /auth/otp/request` `{"phoneNumber":"+94771234567","accountType":"CUSTOMER"}` | Always **202** `{"message":"...","expiresIn":300}`, even for numbers that can't sign in, so nobody can probe which numbers exist |
| Enter OTP | `POST /auth/otp/verify` `{"phoneNumber":"+94771234567","otp":"123456","accountType":"CUSTOMER"}` | **200** returns `accessToken`, `refreshToken`, `expiresIn` (900) and `user`. The customer is now signed in. |
| Check password | `GET /me/security` (Bearer) | `hasPassword: false` means show "Create password"; `true` means skip it (see "Number already registered" below) |
| Create password, step 1 | `POST /me/password/setup/authorize` (Bearer, **no body**) | **200** `{"authorizationToken":"...","expiresIn":300}`. Call it **right after** the OTP, within 5 minutes. |
| Create password, step 2 | `POST /me/password/setup` (Bearer) `{"authorizationToken":"...","newPassword":"..."}` | **200** `{"passwordChangedAt":"...","otherSessionsRevoked":0}`. The customer stays signed in. |
| Profile | `PUT /customers/me/profile` | See [CUSTOMER_PROFILE_OVERVIEW_API.md](CUSTOMER_PROFILE_OVERVIEW_API.md). `firstName`, `lastName`, `addressLine1`, `city` and `country` are required. |

**Things to know**

- **"Confirm password"** is checked in the app only. The server receives one `newPassword`.
- **If the 5 minutes pass** before the password is created, `setup/authorize` returns
  `403 RECENT_PHONE_OTP_REQUIRED`. Send a new OTP and verify it, then try again.
- **If the app closes halfway:** next time, the customer signs in with OTP. Read `GET /me/security`: if
  `hasPassword` is false, do the password steps; then check the profile (`GET /customers/me/profile`, which returns
  404 when there is none yet).
- **Number already registered:** the OTP simply signs into the existing account. If it already has a password,
  show "This number is already registered" and go to the home screen or the login screen. `setup` returns
  `409 PASSWORD_ALREADY_SET` if you try to set a password again.
- A Provider's number used in the customer app is not turned into a different account.

## 3. Forgot password

| Screen | Call | Notes |
| --- | --- | --- |
| Enter phone | `POST /auth/password/phone/request` `{"phoneNumber":"+94771234567"}` | Always **202** `{"destination":"+94771234567","expiresIn":300,"resendAfterSeconds":60}` |
| Enter OTP | `POST /auth/password/phone/verify` `{"phoneNumber":"...","otp":"123456"}` | **200** `{"authorizationToken":"...","expiresIn":300}` |
| New password | `POST /auth/password/phone/reset` `{"authorizationToken":"...","newPassword":"..."}` (no Bearer) | **200** `{"passwordChangedAt":"...","sessionsRevoked":2}` |
| Done | Go to the login screen | Reset does **not** sign in. **All devices are signed out.** |

**Things to know**

- Only accounts that already have a password can reset. Others get the same 202, but no SMS.
- The registration OTP and the reset OTP are **separate**: a code from one flow doesn't work in the other.
- If the reset response is lost, try logging in with the new password. If that fails, start the reset again.

## 4. OTP and password rules (current server settings)

| Rule | Value |
| --- | --- |
| OTP | 6 digits, valid **5 minutes** |
| Resend wait | **60 s**. Requesting earlier returns `429 OTP_RESEND_TOO_SOON` with `retryAfterSeconds`. |
| Wrong tries per code | 5; after that the code is dead, so request a new one |
| OTP requests | 5 per phone per hour; 30 per IP per hour, then `429 AUTH_RATE_LIMITED` |
| OTP verify tries | 20 per phone and 100 per IP per 15 min |
| Login tries | 20 per account and 100 per IP per 15 min, then `429 AUTH_RATE_LIMITED` |
| Setup or reset token | single use, valid 5 minutes |
| Password | **10–72 characters** (at most 72 bytes; emoji count as several). No other rules: uppercase and digits aren't required. Spaces at the ends are kept. |

There is no account lockout beyond these limits: when a window ends, the customer can try again. On `429`, show a
countdown using `retryAfterSeconds` or the `Retry-After` header.

## 5. Sign-in and sessions

- **Login:** `POST /auth/login` `{"identifier":"+94771234567","password":"..."}` returns 200 with the same tokens.
  Any failure (wrong password, unknown number, no password yet) returns the same
  **`401 INVALID_CREDENTIALS`**, so the app can't tell which one it was.
- **Access token:** **15 minutes** (`expiresIn: 900`).
- **Refresh token:** **30 days**. `POST /auth/refresh` returns a new pair, and the old refresh token stops working.
  If refresh fails, send the customer to login.
- **Logout:** `POST /auth/logout` signs out this device. `POST /auth/logout-all` signs out all devices.
- **Several devices:** allowed, with no limit. `GET /me/sessions` lists them, `DELETE /me/sessions/{id}` signs out
  one, and `POST /me/sessions/revoke-others` signs out the rest.
- Details: [AUTH_API.md](AUTH_API.md) and [HELP_PRIVACY_SECURITY_API.md](HELP_PRIVACY_SECURITY_API.md) §4.

## 6. Legal, support and account deletion

- **Terms and Privacy:** `GET /legal-documents/current?audience=CUSTOMER&marketId=1&lang=en`. It is public, so no
  token is needed. Show `content` if present, otherwise open `url`.
  - ⚠️ **Staging has no published documents yet; it returns `{"documents":[]}`.** The back office must publish them
    first.
- **Recording that the customer accepted the Terms:** ❌ **not built.** Today the app can only show the documents.
  If acceptance must be stored (with version and time), it needs new backend work.
- **Support:** `GET /help` returns FAQ and contacts. `POST /support/tickets` and `GET /support/tickets` handle
  requests. See [HELP_PRIVACY_SECURITY_API.md](HELP_PRIVACY_SECURITY_API.md) §1–2.
- **Account deletion:**
  - `GET /me/account-deletion` shows whether deletion is allowed and what blocks it.
  - `POST /me/account-deletion` requests it. Deletion happens after **7 days**, during which the customer can
    cancel with `DELETE /me/account-deletion`.
  - Bookings or money still in progress block it.
  - Details: [HELP_PRIVACY_SECURITY_API.md](HELP_PRIVACY_SECURITY_API.md) §5.
  - The "Not supported yet" list in that doc still says forgot password is missing. That line is out of date.

## 7. Testing on staging (important)

- ⚠️ **There is no test mode for OTP.** Every OTP request sends a **real SMS** through Text.lk and uses credit.
  Test with your own real phone numbers only.
- Keep the rate limits in mind: at most 5 OTPs per number per hour.
- If a safe test mode is needed (for example a fixed code for certain test numbers on staging only), it requires
  new backend work. Ask for it.

## 8. Error codes

Errors come as JSON. Check `code` where one is listed.

| HTTP | `code` | App action |
| --- | --- | --- |
| 400 | `VALIDATION_FAILED` | Show the field message from `errors` |
| 400 | `PHONE_NOT_SUPPORTED` | Bad number format or country |
| 401 | `INVALID_CREDENTIALS` | "Wrong phone number or password" |
| 401 | `OTP_INVALID_OR_EXPIRED` | "Wrong or expired code" |
| 401 | `AUTHORIZATION_INVALID_OR_EXPIRED` | The 5 minutes passed or the token was already used. Start the step again. |
| 403 | `RECENT_PHONE_OTP_REQUIRED` | Verify a new OTP before creating the password |
| 409 | `PASSWORD_ALREADY_SET` | The password already exists; go to home or login |
| 429 | `OTP_RESEND_TOO_SOON` / `AUTH_RATE_LIMITED` | Wait `retryAfterSeconds` |

A missing or expired token returns 401 and a wrong role returns 403, sometimes without a `code`.

## 9. Not built yet (needs backend work if you want it)

| Item | Note |
| --- | --- |
| Public "supported countries" API | Use +94 for now |
| Test OTP mode for staging | Every OTP is a real SMS today |
| Recording Terms/Privacy acceptance | Display only today |
| Swagger / OpenAPI | Markdown docs only |
| Published Terms/Privacy on staging | Back-office content task, not code |

Email login and Google login stay in the backend because the Provider app and admin use them. The customer app
simply doesn't show them.
