# Terms and Privacy acceptance API

For the customer app and the provider app. Both apps use the same endpoints. Examples use made-up values.

| | |
|---|---|
| Built | 2026-12-26 |
| Documents | Privacy Policy `2026-12-25` and Terms and Conditions `2026-12-26`, the same text as https://bthere.online/privacy-policy and https://bthere.online/terms-and-conditions |

## Flow

1. **Before sign-in** (sign-up screen): show the documents from the public `GET /api/v1/legal-documents/current?audience=CUSTOMER` (provider app: `SERVICE_PROVIDER`). No token needed. Open `url` in a web view, or render `content` (Markdown: `## ` headings, blank line between paragraphs).
2. **Right after sign-up or sign-in:** call `GET /api/v1/me/legal-acceptances`. If `allAccepted` is `false`, show the documents with `accepted: false` and an "I agree" button. Block the rest of the app until they are accepted.
3. On "I agree": `POST /api/v1/me/legal-acceptances` with those `documentId`s.
4. **On every app start or resume:** call the GET again. When the company publishes a new version, `allAccepted` becomes `false` again and the user must accept the new version.

Don't record acceptance before the user has a token. The tick box on the sign-up screen is only UI. The acceptance is stored by the POST after sign-up.

## GET `/api/v1/me/legal-acceptances`

Needs `Authorization: Bearer <token>`, role `CUSTOMER` or `SERVICE_PROVIDER`.

| Query | Default | Notes |
|---|---|---|
| `audience` | `SERVICE_PROVIDER` if the account has that role, otherwise `CUSTOMER` | Only needed by an account with both roles. A role the user doesn't have → `400 AUDIENCE_NOT_ALLOWED` |
| `marketId` | none (global documents) | Unknown → `404 MARKET_NOT_FOUND` |
| `lang` | `en` | Falls back to English |

`200`:

```json
{
  "audience": "CUSTOMER",
  "marketId": null,
  "allAccepted": false,
  "documents": [
    {
      "document": {
        "documentId": 1, "type": "PRIVACY_POLICY", "audience": "ALL", "marketId": null, "language": "en",
        "version": "2026-12-25", "title": "Bthere Privacy Policy", "url": "https://bthere.online/privacy-policy",
        "content": "## About this Policy\n\n...", "effectiveDate": "2026-12-25", "publishedAt": "2026-12-26T06:00:00Z"
      },
      "accepted": true,
      "acceptedAt": "2026-12-26T06:10:00Z"
    },
    {
      "document": { "documentId": 2, "type": "TERMS_OF_SERVICE", "version": "2026-12-26", "title": "Bthere Terms and Conditions",
                    "url": "https://bthere.online/terms-and-conditions", "...": "same fields as above" },
      "accepted": false,
      "acceptedAt": null
    }
  ]
}
```

- `documents` is the versions in effect now, the same as the public endpoint.
- `accepted` is about **that exact version**. Accepting an older version doesn't count.
- If nothing is published, `documents` is empty and `allAccepted` is `true`. Don't block the user then.

## POST `/api/v1/me/legal-acceptances`

```json
{ "documentIds": [1, 2] }
```

| Field | Rule |
|---|---|
| `documentIds` | Required, 1–10 IDs taken from the GET. Duplicates are ignored |
| `audience`, `marketId`, `lang` | Optional. Send the same values you sent to the GET |

`200`: the same body as the GET, after saving.

- **Safe to repeat.** A version that is already accepted keeps its first `acceptedAt`. Nothing is duplicated.
- The server stores the user, document, type, version, app, time, IP address and user agent, as proof of acceptance.

## Errors

`application/problem+json` with a `code`:

| HTTP | `code` | When |
|---|---|---|
| 400 | `VALIDATION_FAILED` | `documentIds` empty, more than 10, or not positive |
| 400 | `AUDIENCE_NOT_ALLOWED` | `audience` is a role the account doesn't have |
| 401 / 403 | | No token / not a customer or provider |
| 404 | `MARKET_NOT_FOUND` | Unknown `marketId` |
| 409 | `LEGAL_DOCUMENT_NOT_CURRENT` | An ID is not a version in effect for this app (old, archived, or for the other app). Nothing is saved. Reload the GET and show the new text |

## Publishing a new version (admin)

Use the existing admin endpoints (`/api/v1/admin/legal-documents`): create a DRAFT with a new `version`, then publish it. Once its `effectiveDate` arrives, every user sees `allAccepted: false` until they accept it. Published versions can't be edited, so each acceptance always points to the exact text the user saw.
