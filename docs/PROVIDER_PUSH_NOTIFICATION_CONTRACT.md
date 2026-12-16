# Provider push notification contract

Status: implementation deployed with push explicitly disabled, 2026-12-16. Real device delivery and credential rotation are not verified. See the verification report before enabling production delivery.

The existing HTTP v1 Firebase gateway is shared by general and booking notifications. No second Firebase Admin SDK or competing device registry is introduced. Server credentials are private and must never enter a mobile bundle or this repository. Configure BOOKING_PUSH_SERVICE_ACCOUNT_FILE (preferred mounted private file) or existing JSON configuration; BOOKING_PUSH_ENABLED can explicitly disable all delivery. Missing credentials also disable delivery.

General messages include a generic notification title/body plus string data: notificationId, type, category, serverTime, optional referenceType/referenceId and safe context identifiers. No evidence content, review notes, bank details, chat text, signed links, access tokens or passwords are included. Android channel: general_updates, normal priority, TTL 3600 seconds, collapse/tag scoped to the notification ID. APNs: alert push type, priority 10 and one-hour expiry. The client must create its Android channels and route identifiers to authenticated readback. No deep-link URL is supplied or trusted.

The general outbox is written atomically with the inbox. Worker interval five seconds; batches up to 100; at most eight attempts; exponential retry capped at 60 seconds; outbox expires after one hour. Device IDs already accepted by FCM are retained across retries. Missing devices are retried within that budget. Read, expired or preference-disabled notices stop delivery. FCM UNREGISTERED retires the token. Other provider failures are retried and ultimately marked failed; a 200 from FCM proves acceptance, not display. Crash/retry can duplicate delivery; deduplicate on notificationId/eventId. No exactly-once device-delivery guarantee is made.

General delivery targets the matching app audience. Legacy audience-less tokens are only reused when the account has an unambiguous public consumer role. One account may receive a notification on several active devices. General push can be disabled without losing the inbox. Marketing storage/preferences exist, but campaign delivery does not.

Foreground: reconcile/update the inbox and show an appropriate in-app alert. Background: notification payload display follows OS rules. Data-only high-priority booking alerts have different handling; see booking contract. Force-stop, disabled permission, battery restrictions, APNs availability and network connectivity can prevent or delay delivery. Never promise a guaranteed ring. Official behavior: [Android receipt](https://firebase.google.com/docs/cloud-messaging/android/receive-messages), [message priority](https://firebase.google.com/docs/cloud-messaging/android-message-priority).

## Mobile configuration

Firebase project: bthere-40ee5. Registered Android package: com.bthere.provider. App ID: 1:1035509798995:android:ad75691e0595e378108ea6. Public client configuration is [google-services.json](firebase/provider/android/google-services.json); place it in the Android app module. This is client configuration, not an Admin service-account credential.

The actual iOS bundle ID and APNs key/Team ID/Key ID have not been provided; no iOS app/plist or APNs completion is claimed. Google key-management permission was denied, so replacement-key creation and old-key revocation remain incomplete. The discovered old private key is not a completed rotation and must not be presented as a new production credential. A Google administrator must issue/provide the replacement securely; deploy it, verify authorized real devices, then revoke the old key. Never share private keys or device tokens in chat.

## Synthetic FCM HTTP v1 example

```json
{"message":{"token":"<device-token>","data":{"notificationId":"100","type":"SERVICE_APPLICATION_SUBMITTED","category":"SERVICE","serverTime":"2026-12-16T12:00:00Z","referenceType":"SERVICE_ASSIGNMENT","referenceId":"49","assignmentId":"49","optionIds":"[1,2]"},"notification":{"title":"Application submitted","body":"Your service application was submitted. Open the app for its status."},"android":{"priority":"NORMAL","ttl":"3600s","collapse_key":"notice-100","notification":{"channel_id":"general_updates","sound":"default","tag":"notice-100"}},"apns":{"headers":{"apns-push-type":"alert","apns-priority":"10","apns-expiration":"1797426000"},"payload":{"aps":{"sound":"default"}}}}}
```

The epoch expiry is illustrative; the server computes it from send time. All general sends have an inbox row. Silent booking lifecycle sends may have no inbox row. Android general/default sounds follow the channel settings chosen by the mobile app/user; this backend has no per-category sound/vibration settings. iOS likewise follows permission and OS settings. Never include the placeholder device token in diagnostic reports.

Customer project compatibility is not confirmed: Firebase app listings were empty before this Provider Android registration, and no Customer mobile config was supplied. The backend supports both audiences through one configured gateway/project. Customer tokens must belong to that same configured Firebase project to work; app/ownership filtering isolates recipients, but it cannot convert tokens from another project. Obtain and compare the actual Customer client configuration before claiming a shared deployed project.

The gateway currently prefers the JSON setting when both JSON and file settings are populated; configure only one. The private file should be mounted read-only with restrictive permissions, or inject the replacement through the deployment secret store. A secure-store design is not proof that a secret has actually been created/configured on the current EC2 host.
