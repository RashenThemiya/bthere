# Push event deduplication: mobile handoff

Booking push data contains `eventId`, `requestId` and `type`; `offerId`, `jobId` and `expiresAt` are included when applicable. The event ID is stable on retry. Keep a persistent bounded store of processed event IDs per signed-in account, handle an event only once, and reconcile booking status with the server when opening or resuming the app. Expired offers must not ring or be accepted. Clear the account-specific store on logout and retain IDs at least as long as the server's one-hour delivery window.

Current FCM messages include a notification payload for visible event types. Android and iOS may display these before app code runs, so application-level deduplication cannot guarantee that the user never sees a duplicate. Android tags can replace some displayed notifications but are not a cross-platform exactly-once guarantee. Moving to app-controlled rendering requires separate Android and iOS background-delivery and reliability testing, and a coordinated app release; changing the server payload alone may suppress notifications. Do not promise exactly-once visible delivery.

Test duplicate IDs, restart, logout/login, expired and revoked offers, notification taps, offline recovery, and both platforms' foreground/background/killed states.
