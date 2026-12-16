# Device registration and Provider presence

Status: deployed and dedicated-account live-tested, 2026-12-16; see PROVIDER_NOTIFICATION_VERIFICATION.md. Device registration is shared by Customer and Provider apps; it is not a declaration of Provider availability.

POST `/api/v1/me/booking-devices`, bearer, returns 200 `{"deviceId":123}`:

```json
{"token":"<FCM-registration-token>","platform":"ANDROID","deviceName":"QA device","installationId":"<persistent-random-installation-id>","app":"PROVIDER","notificationPermission":"GRANTED"}
```

Token: nonblank, max 4096 characters. Platform ANDROID or IOS. Optional deviceName max 100. Optional installationId matches `[A-Za-z0-9_-]{8,100}`; generate once per installation and retain across token rotations. App is PROVIDER or CUSTOMER and must match the authenticated role. Omission is supported for old single-role consumer clients; ambiguous accounts must send app. Optional permission is GRANTED, DENIED, PROVISIONAL or UNKNOWN. Permission metadata does not override OS delivery behavior.

Re-register after sign-in, token rotation and permission changes. The same installation/app keeps its device ID when its token changes or ownership switches. Token claims are unique; old ownership is retired. Concurrent conflicting claims serialize/retry; exhaustion returns 503 DEVICE_REGISTRATION_RETRYABLE. Invalid/ambiguous app returns 400 DEVICE_AUDIENCE_REQUIRED; forbidden audience returns 403 DEVICE_AUDIENCE_FORBIDDEN. At most ten active devices per account are retained. Raw tokens are not returned in responses.

POST `/api/v1/me/booking-devices/{id}/heartbeat`, bearer, no body, 200 `{"deviceId":123}` updates lastActiveAt for an owned active device; unknown/foreign/inactive returns 404. DELETE the same path, bearer, no body, returns 200 empty and makes the owned registration inactive; foreign/missing returns 404. Remove registration before sign-out where possible. Server session-bound logout, logout-all, recovery and security revocation also deactivate associated devices. A late logout from a previous owner does not disable a registration now owned by another user. Legacy sessions without a bound device still require explicit unregister.

## Availability and dispatch

PUT `/api/v1/providers/me/profile/availability` with `{"availabilityStatus":"AVAILABLE"}` uses the existing profile contract. Values: AVAILABLE, UNAVAILABLE, OFFLINE. Closing/backgrounding the app does not automatically change availability. Socket connectivity, FCM registration and heartbeat do not gate dispatch; no new stale-device policy is implemented.

Important existing behavior: the current availability matcher excludes UNAVAILABLE but does not universally exclude OFFLINE/null. Do not infer that OFFLINE guarantees removal from scheduled matching. Existing eligibility also checks active provider/service/option state, approval, market, capacity, schedules and service areas. This notification change preserves those booking rules; a stricter online-only policy requires a separately reviewed booking change.

GPS live tracking is an existing active-booking feature. Device heartbeat is not location tracking and does not change Customer tracking data. Notification transport must not be used as a source of booking or location truth.
