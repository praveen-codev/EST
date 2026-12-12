# Security design and threat model

## Principles

1. **No server-side sessions.** Access tokens are short-lived RS256 JWTs validated statelessly. The
   only server state about a login is a *refresh-token family*: SHA-256 hashes of the current and
   previous refresh token, rotation count, expiry and revocation timestamps. Nothing recoverable.
2. **Google tokens never reach the browser.** Sign-in exchanges a Google *ID token* for our own
   tokens; calendar access uses an *authorization-code + PKCE* flow completed server-side. Google
   refresh tokens are AES-256-GCM encrypted at rest (`EST_CRYPTO_KEY`) and decrypted only inside
   `GoogleCalendarProvider`. No read endpoint ever serialises them (`HardeningTest`).
3. **Three layers never mix.** Calendar sync writes evidence; the engine writes proposals; only a
   member's decision writes the authoritative record. A field with `provenance=manual` is never
   overwritten by sync or re-analysis.
4. **Org scoping everywhere.** Every repository query is bound to the caller's `org` claim; a
   foreign id is a 404, never a 403 that would confirm existence.

## Track separation

- Production and Calendar Sandbox hold only their own encrypted Google grants, in different Neon
  databases with different Google clients and token encryption keys. Calendar Sandbox must not
  receive production evidence or use production credentials.
- `Codev-EST-sandbox` accepts real Google sign-in but disables calendar linking and direct sync.
  Replication copies tokenless identity metadata, selected calendar evidence, and untouched
  proposal baselines; it never copies EST refresh tokens, Google tokens, sessions, or feedback.
- `Codev-EST-archive` has no web/API runtime and accepts only versioned archive-job writes.
- Sandbox replication is off by default because retained event fields and attendees can still
  identify people and reveal meeting details. Do not enable it without explicit data-owner approval.

## Controls (where they live)

| Threat (STRIDE) | Control | Code |
|---|---|---|
| Spoofed Google identity | Signature via Google JWKS, `aud` = our client id, `iss`, expiry, `email_verified`; domain allow-list; new accounts start `PENDING` until an admin approves | `auth/GoogleIdTokenVerifierImpl`, `auth/AuthService` |
| Stolen access token | 15-minute TTL, RS256, held in SPA memory only (never localStorage) | `auth/TokenService`, `web/lib/api/client.ts` |
| Stolen / replayed refresh token | httpOnly, `SameSite=Strict`, `Secure` (outside local), path-scoped cookie; rotation on every use; **reuse of a rotated token revokes the whole family**; 14-day family expiry; hourly purge | `auth/TokenService`, `auth/AuthCookies`, `auth/TokenHousekeeping` |
| CSRF on cookie endpoints | Double-submit: `X-CSRF` header must equal the `est_csrf` cookie (constant-time compare); bearer endpoints are CSRF-immune | `auth/AuthCookies.csrfOk` |
| Authorization-code interception | PKCE S256; hashed, single-use state bound to an active member and the initiating browser's HttpOnly SameSite=Lax callback cookie; 10-minute expiry | `calendar/IdentityService`, `api/CalendarIdentityController` |
| Credential theft at rest | AES-256-GCM with a random 96-bit IV per value; key only from the environment; `qa`/`prod` refuse to start without `EST_JWT_*` / `EST_CRYPTO_KEY` | `app/crypto/TokenCrypto`, `app/security/JwtKeyConfig` |
| Brute force / abuse | Token buckets on `/auth/*`, `/calendar/sync`, link endpoints, `/dev/*` (429 + `Retry-After`) | `app/security/RateLimitFilter` |
| Clickjacking / injection | `X-Frame-Options: DENY`, `CSP default-src 'none'`, `Referrer-Policy: no-referrer`, `nosniff`, HSTS (https), Permissions-Policy | `app/security/SecurityConfig` |
| Privilege escalation | `ROLE_ADMIN` from the token's `role` claim; admins cannot demote/suspend themselves; role or status change revokes all of the member's refresh families | `api/AdminController`, `api/CatalogController` |
| Calendar data reaching an LLM | Deterministic, in-process suggestion engine has no network, external model, or process-launch dependencies; do not grant workloads model credentials or network access to model providers. Preview redaction is not an LLM security boundary. | `ai/SuggestionEngine`, `app/ArchitectureTest`, deployment egress policy |
| Repudiation | Append-only `audit_events` for sign-in, member changes, identity link/unlink, candidate confirmation, suggestion decisions — never containing credentials | `audit/AuditRepository` |
| Lost evidence on unlink | Unlink attempts Google revocation, clears the local credential/cursor and disables the identity; imported events remain | `calendar/IdentityService.unlink` |
| Dev conveniences in production | `/api/v1/dev/**`, mock Google and persona sign-in exist only when `est.dev.endpoints-enabled=true` (local profile); Swagger UI off in `qa`/`prod` | `app/dev`, `application-*.yaml` |
| Supply chain | Pinned versions (`gradle/libs.versions.toml`, `pnpm-lock.yaml`); `pnpm audit --prod` clean; tooling-only packages are devDependencies | repo |

## Operational notes

- **Key rotation**: generate a new pair with `infra/scripts/gen-keys.sh`; deploy the new public key
  alongside the old one for one access-token TTL (15 min) before retiring the old private key.
  Rotating `EST_CRYPTO_KEY` requires re-encrypting `member_identities.refresh_token_enc`
  (one-off task; until then users re-link their calendars).
- **Multiple API nodes**: the rate-limit buckets are per process. Put a shared store
  (Redis/Bucket4j-distributed) behind the limiter before scaling horizontally.
- **Logs**: `qa`/`prod` emit ECS-structured JSON; the application never logs token values, ID
  tokens or `refresh_token_enc`.
- **Google scopes**: `calendar.events.readonly` is sensitive. Use a separate test client and named
  test users for External Testing. Revoke previously granted broader permissions and re-link
  after upgrading. See `google-cloud.md`.
- **Egress**: Restrict the API/worker to PostgreSQL and the specific Google OAuth, verification
  and Calendar endpoints they need; do not allow all of `*.googleapis.com`. Keep request bodies,
  OAuth callback queries and meeting data out of logging, telemetry, automation transcripts,
  exports to agents and verification screenshots. Use synthetic events for acceptance tests.
