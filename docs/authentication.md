# Authentication

How the Campus Food Court backend authenticates users. Everything here is implemented in
`com.campusfoodcourt.campus_foodcourt.{auth,security,config}` and covered by the tests named in each section.

## Overview

| Credential | Format | Lifetime | Transport | Stored server-side |
|---|---|---|---|---|
| Access token | JWT, HS256 | 15 minutes, fixed | JSON response body; sent back as `Authorization: Bearer <token>` | No (stateless) |
| Refresh token | Opaque, 256-bit random | 7 days, rolling (renewed on every refresh) | `HttpOnly` cookie only, never in a JSON body | SHA-256 hash only |

Endpoints, under `/api/v1/auth` (current) and, deprecated, `/api/auth` (see "API versions" below):

| Method & path | Auth | CSRF token | Rate limited |
|---|---|---|---|
| `GET /csrf` | none | issues it | no |
| `POST /register` | none | required | yes |
| `POST /login` | none | required | yes |
| `POST /refresh` | refresh cookie | required | yes |
| `POST /logout` | refresh cookie | required | no |
| `POST /api/auth/migrate-session` (legacy prefix only) | legacy refresh cookie | required | yes (refresh budget) |
| `GET /me` | bearer access token | not needed | no |

## API versions: `/api/v1/auth` and the deprecated `/api/auth`

Milestone 3 moved every endpoint of the platform under `/api/v1`. To avoid breaking existing clients, the
authentication endpoints are served under **both** prefixes, by the same controller and the same services. Nothing
in the authentication logic is duplicated.

| | `/api/v1/auth/**` | `/api/auth/**` (legacy) |
|---|---|---|
| Behaviour, validation, errors | identical | identical |
| Security rules, CSRF | identical | identical |
| Rate limiting | **one shared budget** per logical endpoint and client: alternating prefixes does not double it | (same budget) |
| Refresh cookie `Path` | `/api/v1/auth` (`app.auth.cookie.path`) | `/api/auth` (`app.auth.cookie.legacy-path`) |
| Extra response headers | none | `Deprecation`, `Link`, and `Sunset` once a removal date is configured |

**Refresh cookie per version.** A response always sets the refresh cookie for the path of the route that was called,
so the browser sends it back only to that version. The two paths do not overlap, so a browser never sends two refresh
cookies on one request. A token is **never** copied into both cookies: refreshing through one copy rotates the token,
and the stale copy would then be treated as a replay and revoke the whole session family (reuse detection).

**Migrating a session: two steps.** A browser's legacy session is moved to v1 without a new login, and without ever
overwriting a v1 session the browser may already hold. The server decides which session survives at a moment when it
can see both tokens.

*Step 1: `POST /api/auth/migrate-session`.* This endpoint exists only under the legacy prefix, because that is the only
place the browser sends the legacy cookie. It requires a CSRF token, counts against the **refresh** rate-limit budget
(shared with both refresh routes), and carries the deprecation headers with
`Link: </api/v1/auth/refresh>; rel="successor-version"`.

| Request | Outcome |
|---|---|
| Valid legacy cookie | **200.** The legacy token is rotated by the normal refresh code (`AuthService.refresh`): validated under the owner's row lock, account status checked, marked `ROTATED`, successor issued in the **same family**, access token minted in the same transaction (15-minute policy unchanged). The successor is set as the **pending cookie** `refresh_token_pending` (`Path=/api/v1/auth`). The v1 `refresh_token` cookie is **never** written here, so an existing v1 session cannot be overwritten. The legacy cookie is deleted with its original path and attributes. The body is the normal authentication response (access token only; never a refresh token). |
| Missing, unknown, expired or revoked legacy token; account `DEACTIVATED` | **401**, legacy cookie deleted, nothing issued. |
| Valid legacy token, account `SUSPENDED` | **401** with the same body, but **no `Set-Cookie` at all**: the legacy cookie is kept, no pending cookie is issued, and the token is neither rotated nor revoked. After reactivation the same legacy session can be migrated (see [Account status](#account-status)). |
| An already rotated legacy token (replay) | **401 with reuse detection**: the whole family is revoked (`REUSE_DETECTED`), including the pending successor of an earlier migration. |
| No CSRF token | **403**, nothing rotated. |

*Step 2: `POST /api/v1/auth/refresh`.* The pending cookie has the v1 path, so every v1 refresh and logout receives
**both** v1-path cookies. `AuthService.refresh(primary, pending)` applies these precedence rules:

| Cookies received | Outcome |
|---|---|
| Usable `refresh_token` (+ `refresh_token_pending`) | **The primary wins.** It is rotated as usual and its new cookie is set. A pending token from a **different family** is discarded with refresh rules (`RefreshTokenService.discardSession`): if it is still active, its family is revoked (`LOGOUT`); if it was already rotated (a replay), its family is revoked as `REUSE_DETECTED` and a theft warning is logged; if it is unknown or already revoked, nothing happens. A pending token of the primary's **own** family is a stale copy and is only dropped, never used to revoke the session just refreshed. The pending cookie is deleted. **Exception, next row.** |
| Usable `refresh_token` + valid `refresh_token_pending` (different family) of a `SUSPENDED` account | **The primary is refreshed, the pending session is kept.** The primary is rotated and its new cookie is set exactly as above. The pending session is **not** discarded: the token is neither rotated nor revoked, its family stays active, and the response sets **no** `refresh_token_pending` cookie, so the browser keeps it with its original value and attributes. "Valid" means not revoked and not expired; the owner's status is read under the owner's row lock. Once the owner is `ACTIVE` again, the next refresh with both cookies applies the row above (the pending session is discarded). An expired, revoked, replayed or unknown pending token is handled by the row above whatever its owner's status (a replay still triggers `REUSE_DETECTED`). |
| Valid `refresh_token` of a `SUSPENDED` account (+ `refresh_token_pending`) | **401, nothing changes.** The primary is still the browser's session, only blocked, so it keeps precedence: the pending token is neither promoted nor discarded, no token is rotated or revoked, and **no cookie is deleted**. After reactivation the next refresh is decided by the first row (the primary wins). |
| Unusable or missing `refresh_token` + `refresh_token_pending` | **The pending session is promoted.** It is rotated by the normal refresh rules, the successor becomes the v1 `refresh_token` cookie, and the pending cookie is deleted. A pending token never replaces a usable primary. If the pending session's account is `SUSPENDED`, the answer is a 401 that deletes **no** cookie and changes no token, so it can be promoted after reactivation. |
| Neither cookie usable | **401.** Both v1-path cookies are deleted (`refresh_token` and `refresh_token_pending`). The same rules as any refresh apply: expired, revoked, replayed (reuse detection) or account `DEACTIVATED`. |

Legacy routes never read the pending cookie, so a pending session can never be promoted into a legacy cookie.

**Pending cookie lifecycle.**
- **Created:** only by step 1, with the same `HttpOnly`, `Secure`, `SameSite` and `Max-Age` policy as the refresh cookie.
- **Deleted:** by every successful v1 refresh that receives it (whether promoted or discarded) except one where it
  belongs to a `SUSPENDED` account and was kept beside the refreshed primary, by every rejected v1 refresh except one
  refused only because an account is `SUSPENDED`, and by every logout of either version.
- **Lifetime when unused:** it lives no longer than its token (7 days of inactivity).

The earlier `auth_v1_session` marker cookie, which tried to infer from a legacy-path request whether a v1 session
existed, has been removed. It was never released.

**Recommended client flow.** On startup a v1 client calls `POST /api/v1/auth/refresh`. That call either succeeds, or
returns 401 having already resolved and deleted any pending cookie (unless the account is suspended, in which case
the cookies are kept and migration would be refused as well). Only after a 401 does the client call
`POST /api/auth/migrate-session`, once, followed by `POST /api/v1/auth/refresh` to adopt the pending session. A 401 from
either step means the user must log in.

**Clients must serialise every authentication operation.** Login, register, refresh, migration and logout, under both
API prefixes, must run one at a time per browser: start the next one only after the previous response has arrived
and its `Set-Cookie` headers have been applied. In particular, never send a logout while a migration (or a refresh)
is still in flight; wait for it to finish, then log out. Two concurrent calls with the same refresh token trigger
reuse detection and end that session, and a migration that overlaps a logout can bring the session back (see
"Concurrent logout and migration" below).

**Logout.**
- **v1:** `POST /api/v1/auth/logout` revokes the family of **every** refresh cookie it receives: the primary and the
  pending one. If both belong to the same family, the second revocation simply finds nothing left to revoke.
- **Legacy:** `POST /api/auth/logout` revokes the family of the legacy cookie.
- **Cookies deleted by both:** `Max-Age=0` headers for their own primary cookie (first), the other version's primary
  cookie, and the pending cookie.
- **Not revoked:** a cookie a route never receives is deleted without being revoked, because its token is never sent
  there. That is the legacy cookie for a v1 logout, and the v1 and pending cookies for a legacy logout.

**Remaining limitations.** Each case below leaves a session valid on the server, until its rolling inactivity expiry,
that the logout or migration did not end. In all but one of them the browser has no copy of it; the exception is the
concurrent logout and migration, where the browser can keep a copy and resume the session:
- **Approved "logout clears both" policy:** a logout through one version while the browser also holds the other
  version's cookie. This includes a legacy logout while a pending cookie exists. No browser copy remains.
- **Concurrent logout and migration:** a v1 logout running at the same time as a migration
  (`SessionMigrationConcurrencyTest.v1LogoutRacingAMigrationCannotRevokeTheNewPendingSession`). The logout cannot see a
  pending cookie that does not exist yet, so it cannot revoke the migrated session. What the browser keeps depends on
  which response it applies last:
  - **Migration response first, then the logout response:** the logout deletes the new pending cookie. The migrated
    session stays valid on the server, but the browser has no copy.
  - **Logout response first, then the migration response:** the migration's `Set-Cookie` creates the pending cookie
    **after** the logout cleared the cookies. The browser therefore holds a valid `refresh_token_pending` after the
    user logged out, and the next `POST /api/v1/auth/refresh` promotes it: **the session resumes, the user is signed in
    again.** On a shared computer the next person to open the application gets the previous user's session.

  The server cannot tell these orders apart, so this is prevented on the client: authentication operations must be
  serialised (see "Clients must serialise every authentication operation" above), and a logout must wait until any
  migration has completed.
- **Migrating twice without a v1 refresh in between:** the second pending cookie replaces the first. A legacy-path
  request cannot see the pending cookie. No browser copy of the first pending session remains.

All of these require a client that deviates from the flow above. (A refresh rejected for a suspended account used to
delete the cookie while the family stayed active; that gap is closed, see [Account status](#account-status).)

The migration-specific races that **are** closed are covered by `SessionMigrationConcurrencyTest`:
- two migrations at once;
- migration and v1 refresh;
- legacy logout and migration, in both orders;
- two promotions at once.

In every one of these, either the family is fully revoked or exactly one session survives.

**Deprecation headers** (`LegacyAuthApiDeprecationFilter`, first in the security chain, so they are also present on
401, 403 and 429 responses):

```
Deprecation: @1795910400                                   (RFC 9745: deprecated since 2026-11-29T00:00:00Z)
Link: </api/v1/auth/login>; rel="successor-version"
Sunset: <HTTP-date>                                        (RFC 8594: only once app.auth.legacy-api.sunset-at is set)
```

`app.auth.legacy-api.deprecated-at` sets the deprecation date. `app.auth.legacy-api.sunset-at` is deliberately unset
until a removal date has been decided, so clients are never told a date nobody committed to. The legacy routes are not
removed in Milestone 3. The existing authentication tests keep exercising them unchanged; `AuthApiVersioningTest`
covers the v1 routes and the differences listed above.

## Access tokens (JWT)

### Generation

`JwtUtils.generateToken(email, tokenVersion)` builds a compact JWS with JJWT 0.12.x:

| Part | Name | Value |
|---|---|---|
| Header | `alg` | `HS256`, always |
| Claim | `iss` | `campus-foodcourt` (`app.jwt.issuer`) |
| Claim | `sub` | the user's email, lower-cased (the stable login identifier) |
| Claim | `token_type` | `access` |
| Claim | `token_version` | the user's `users.token_version` at issue time (see "Account status") |
| Claim | `iat` | issue time |
| Claim | `exp` | `iat` + 15 minutes (`app.jwt.expiration-ms`, default `900000`) |

Roles are not put into the token. On every request the user is loaded from the database by `sub`, so a
deleted user or a changed role takes effect immediately, not after the token expires. (Vendor approval and the admin
bootstrap rely on this: see `docs/vendor-onboarding.md` and `docs/admin-bootstrap.md`.) The loaded principal,
`AccountUserDetails`, also carries the user's database id, which feature code uses to resolve the caller's own
resources.

### Validation

`JwtUtils.verify(token)` is the only way the application reads a token (`extractVerifiedEmail` is a
shortcut for it). It uses one pre-built JJWT parser that:

1. accepts **only HS256**. The parser's algorithm registry is reduced to HS256, so a token signed with
   the same key using HS384 or HS512 is refused. JWTs with `alg: none` and encrypted JWTs (JWE) are
   also refused.
2. verifies the HMAC signature with the configured key.
3. rejects the token if the current time is after `exp`. No clock-skew allowance is configured, because
   tokens are issued and checked by the same process.
4. requires `iss` = `campus-foodcourt` and `token_type` = `access`. A missing claim is rejected the same
   way as a wrong value.
5. additionally requires `exp`, a non-blank `sub` and a non-negative integer `token_version` to be present.

`JwtAuthenticationFilter` then loads the user and also requires the account to be `ACTIVE` and the token's
`token_version` to equal the user's current one. If any check fails, `JwtAuthenticationFilter` leaves the request unauthenticated. Protected endpoints then
answer `401` with `WWW-Authenticate: Bearer`. The reason is logged at DEBUG level only.

Tests: `JwtUtilsTest` (unit: valid token, wrong key, tampered payload, expiry, missing `exp`, wrong or
missing issuer, wrong or missing type, missing subject, malformed input, HS384/HS512 with the same key,
`alg: none`, a relabelled header) and `JwtAccessTokenTest` (the same cases end to end through HTTP).

### Configuration

All JWT settings come from `JwtProperties` (`app.jwt.*`), the single source of truth. `JwtUtils` has no
defaults of its own, and the application refuses to start if the secret is invalid.

| Property | Env var | Default | Rule |
|---|---|---|---|
| `app.jwt.secret` | `JWT_SECRET` | none, required | Base64; at least 32 bytes after decoding |
| `app.jwt.expiration-ms` | `JWT_ACCESS_TOKEN_TTL_MS` | `900000` (15 min) | positive |
| `app.jwt.issuer` | (`APP_JWT_ISSUER`) | `campus-foodcourt` | not blank |

The signing key is built with `Keys.hmacShaKeyFor(decoded secret)`. The algorithm is always stated
explicitly (`Jwts.SIG.HS256`) and is never inferred from the key length. This matters because a 48-byte
key would otherwise default to HS384.

### Why HS256

- **One party signs and verifies.** The backend is a single modular monolith that both issues and checks
  access tokens. No third party needs to verify them, so the main advantage of asymmetric signing
  (RS256/ES256: anyone can verify with a public key) does not apply here.
- **Simple and fast.** HMAC-SHA-256 with a key of at least 256 bits is a strong, standard choice (RFC 7518),
  cheap enough to run on every request, and there is only one secret to manage.
- **Easy to change later.** If tokens must one day be verified by another service, switch to an asymmetric
  algorithm and publish the public key. Because the parser accepts exactly one algorithm, that becomes an
  explicit, reviewed change, never a silent downgrade.

The key must stay secret: anyone who holds it can mint tokens. Generate it randomly (see `.env.example`).
Rotating it logs every user out of their access token, but refresh tokens keep working.

## Refresh tokens and rotation

- At login or registration a new token **family** (a UUID) is created, and a refresh token is issued. It
  is 32 bytes from `SecureRandom`, Base64url-encoded. Only its SHA-256 hash is stored, in `refresh_tokens`.
- The raw token travels **only** in the `refresh_token` cookie: `HttpOnly; Secure; SameSite=Strict;
  Path=/api/v1/auth` (or `Path=/api/auth` when issued by a legacy route), with `Max-Age` equal to the token's
  remaining lifetime. It is never placed in a JSON
  body, and the DTO fields are annotated `@JsonIgnore`.
- **`POST /refresh`** locks the token row (`SELECT … FOR UPDATE`), then:
  - if the token is valid, it is marked `ROTATED` and a successor is issued in the same family, valid for
    another full 7 days from now (a rolling inactivity expiry). There is **no absolute session lifetime**.
    A new access token is issued in the same transaction; if signing fails, the rotation is rolled back.
  - if the token was already `ROTATED` (a replay, for example a stolen copy), **reuse is detected**: every
    active token in the family is revoked with `REUSE_DETECTED` and a warning is logged.
  - if the token is expired, unknown or revoked for any other reason (`LOGOUT`, `ACCOUNT_DEACTIVATED`), the
    answer is `401` and the cookie is cleared, without a theft alert.
  - if the token is valid but its account is `SUSPENDED`, the answer is the same `401`, but the cookie is **kept**
    and the token is left untouched (see [Account status](#account-status)). The token checks above come first, so
    an expired, revoked or replayed token of a suspended account is handled exactly as above.
- **`POST /logout`** revokes every active token in the presented token's family (`LOGOUT`) and clears the
  cookie. Access tokens that were already issued remain valid until they expire (at most 15 minutes).

Tests: `RefreshTokenLifecycleTest`, `SessionLifetimeTest`, `RevocationReasonTest`,
`RefreshTokenConcurrencyTest`, `RefreshCookieTransportTest`, `RealServerCookieHeaderTest`,
`AuthFailureSafetyTest`.

### CSRF

The cookie-based endpoints (register, login, refresh, logout, and the legacy-only migrate-session) require a
double-submit CSRF token under both API
prefixes. The SPA calls `GET /api/v1/auth/csrf` (or the legacy `/api/auth/csrf`; the token is the same, because the
cookie is `Path=/`), receives the token in the body and in the readable, host-only
`__Host-XSRF-TOKEN` cookie, and echoes it in the `X-XSRF-TOKEN` header. Bearer-authenticated endpoints do
not need it, because browsers never attach `Authorization` headers automatically. Tests: `CsrfProtectionTest`.

## Account status

Every user has an `account_status` (V7 migration): `ACTIVE`, `SUSPENDED` or `DEACTIVATED`. It is `NOT NULL`,
defaults to `ACTIVE` (existing users were migrated as `ACTIVE`) and is restricted by the check constraint
`ck_users_account_status`. Registration always creates an `ACTIVE` user with `ROLE_USER`; clients cannot
choose either value. Only `ACTIVE` accounts can authenticate:

- **Login:** an inactive account gets the same `401 Invalid credentials` as a wrong password, after the same
  BCrypt check, and receives no tokens.
- **Access tokens:** the user is loaded from the database on every request, so an access token stops working
  as soon as the account becomes inactive, without waiting for it to expire. The response is the same `401` as
  for any invalid token.
- **Refresh:** the status is checked after the token row is locked and before anything is written, so an
  inactive account gets no successor. The response is the same `401` status and body as for an invalid token.
  What happens to the browser's cookie depends on the status:
  - **`SUSPENDED`: the session and the cookie are both kept.** Suspension blocks authentication, but it does
    not end unexpired sessions. The refusal is a `SuspendedAccountRefreshException` (a subtype of
    `InvalidRefreshTokenException`), which `GlobalExceptionHandler` answers with **no `Set-Cookie` header**: the
    primary (`refresh_token`), pending (`refresh_token_pending`) and legacy cookies keep their values and
    attributes, nothing is rotated or revoked, and no token is issued. This applies to v1 refresh, legacy refresh,
    pending-session promotion and `POST /api/auth/migrate-session`. Once the account is `ACTIVE` again, the
    **same** cookie refreshes (or is promoted, or migrated) normally, as long as the token has not expired
    (7-day rolling inactivity window; time spent suspended counts towards it).
  - **`DEACTIVATED`: the cookie is cleared**, as for any invalid token. Deactivation has already revoked every
    session, and reactivation does not restore them: the user must log in again.
  - Only a *valid* token gets the suspension treatment. An unknown, expired, revoked or replayed token is
    rejected by the token checks first and its cookie is cleared (and a replay still revokes the family with
    `REUSE_DETECTED`), whatever the account status. A token that expires *while* its account is suspended is
    from then on an expired token like any other.
- **Suspended sessions on v1 refresh, side by side.** A v1 refresh can carry a primary and a pending session, so
  three cases are distinguished:

  | Session | Outcome |
  |---|---|
  | A `SUSPENDED` account's valid session refused during **its own** refresh (primary, pending promotion, legacy, migration) | **Preserved:** 401, nothing rotated or revoked, no cookie deleted. |
  | A `SUSPENDED` account's valid **pending** session sent beside a usable `ACTIVE` primary of another family | **Preserved while the primary refreshes:** 200 for the primary, which is rotated normally; the pending token is not rotated or revoked and its cookie is not touched. After reactivation it is discarded like any losing pending session. |
  | An `ACTIVE` account's pending session sent beside a usable primary of another family | **Discarded normally:** family revoked (`LOGOUT`), pending cookie deleted. |

  See the step 2 precedence table under "API versions".
- **Logout** works regardless of status, so an inactive user can still end their sessions.

Statuses are changed only through `AccountStatusService.changeStatus` (internal; no HTTP endpoint yet):

| Change to | Sessions (refresh-token families) | After returning to `ACTIVE` |
|---|---|---|
| `SUSPENDED` | Kept. Refresh is refused (401), but the tokens are not revoked and the browser's refresh cookies are not deleted. A suspended pending session beside an active primary is kept too (not discarded). | Unexpired sessions resume with the same cookie. |
| `DEACTIVATED` | Every active token of the user, in every family (all devices), is revoked with `ACCOUNT_DEACTIVATED` (V8 migration) by one bulk `UPDATE`, and `token_version` is incremented (V9), in the same transaction as the status change. This happens only on an actual transition to `DEACTIVATED`; repeating a deactivation changes nothing (no version increment, no revocation, existing revocation reasons kept). | Nothing is restored, neither refresh nor access tokens; the user must log in again. |
| `ACTIVE` | Unchanged. | Not applicable. |

**Concurrency.** The status change is an `UPDATE users …`, which row-locks the user (`FOR NO KEY UPDATE`
level). For deactivation it is conditional (`… and account_status <> 'DEACTIVATED'`) and is followed, only if it
matched, by the version increment and the bulk token revocation; a concurrent second deactivation waits for the
row lock, re-checks the condition against the committed row and does nothing. Login, refresh and logout share-lock the same row
(`SELECT … FOR SHARE`) before touching any token, and the two lock modes conflict, so they cannot interleave with a
status change: either they finish first (and deactivation then revokes the token they created) or they run
afterwards and see the new status. Session operations do not block each other. Every path locks the user row
before token rows, so these locks cannot deadlock. Status checks and writes use database queries, never
persistence-context state. The interleavings are tested deterministically in `AccountStatusConcurrencyTest`.

**Access tokens after deactivation.** Access tokens are stateless, so revoking refresh tokens alone would not
stop one issued before a deactivation from working again after a quick reactivation. Each user therefore has a
`token_version` (V9 migration, `BIGINT NOT NULL DEFAULT 0`). Every access token carries the version current at
issue time (read under the same user-row share lock as the status check), and the filter accepts a token only
while it equals `users.token_version`. Deactivation increments the version in its transaction, so every earlier
access token is invalid for good, including one issued by a login or refresh that finished just before the
deactivation. Suspension does not change the version, so unexpired tokens resume after reactivation. A counter
is used instead of a "valid after" timestamp because equality of integers has no clock-precision or
equal-timestamp edge cases (JWT `iat` has only one-second precision). Tokens without `token_version` (issued
before V9) are refused; clients then refresh. Tests: `AccessTokenInvalidationTest`,
`AccessTokenVersionBoundaryTest`.

Tests: `AccountStatusEnforcementTest`, `AccountStatusTransitionTest`, `AccountStatusConcurrencyTest`,
`AccountStatusMigrationTest`.

## Authentication rate limiting

### What is limited

Each protected endpoint has its own counter per client address. The v1 and legacy paths of an endpoint share **one**
counter, so a client cannot double its budget by alternating between `/api/v1/auth/login` and `/api/auth/login`:

| Endpoint (both prefixes) | Default limit | Env vars |
|---|---|---|
| `POST /api/v1/auth/login`, `POST /api/auth/login` | 20 requests / 1 minute | `AUTH_RATE_LIMIT_LOGIN_MAX_REQUESTS`, `AUTH_RATE_LIMIT_LOGIN_WINDOW` |
| `POST /api/v1/auth/register`, `POST /api/auth/register` | 20 requests / 10 minutes | `AUTH_RATE_LIMIT_REGISTER_MAX_REQUESTS`, `AUTH_RATE_LIMIT_REGISTER_WINDOW` |
| `POST /api/v1/auth/refresh`, `POST /api/auth/refresh`, `POST /api/auth/migrate-session` | 60 requests / 1 minute | `AUTH_RATE_LIMIT_REFRESH_MAX_REQUESTS`, `AUTH_RATE_LIMIT_REFRESH_WINDOW` |

Windows are ISO-8601 durations (`PT1M`, `PT10M`).

The defaults are meant to be lenient for real users and still useful against scripted abuse:

- **Login:** 20 per minute is far more than a person typing passwords, and it caps one address at about
  1,200 password guesses an hour. Each guess also costs a BCrypt hash at strength 12.
- **Register:** 20 per 10 minutes allows a group signing up together from one network, but stops bulk
  account creation from one address.
- **Refresh:** an SPA refreshes about once per 15 minutes per tab. 60 per minute leaves a large margin for
  many tabs or many users behind one address. Refresh tokens are 256-bit random values, so this limit
  protects the database, not the token secrecy.

**Every attempt counts:** successful, failed, and those rejected for a missing CSRF token. The limiter runs
in the security filter chain before CSRF validation. A throttled request never reaches BCrypt, refresh
rotation or the database.

### Response

Over the limit, the endpoint answers:

```
HTTP/1.1 429 Too Many Requests
Retry-After: 42
Cache-Control: no-store
Content-Type: application/problem+json

{"type":"about:blank","title":"Too Many Requests","status":429,"detail":"Too many requests. Try again later."}
```

`Retry-After` is the number of whole seconds (rounded up, at least 1) until the client's window ends.

### Algorithm

The limiter is a **fixed window per client** (`FixedWindowRateLimiter`). A client's window starts with its
first request. Up to `max-requests` requests are allowed, then everything is rejected until the window
ends, when the count starts again from zero. Rejected requests do not extend the window.

- **Concurrency.** Checking and incrementing a client's count is one atomic `ConcurrentHashMap.compute`, so
  parallel requests cannot exceed the limit. This is tested with 64 threads.
- **Memory bound.** Each endpoint tracks at most `max-tracked-clients` (default 20,000, about 200 bytes each,
  so a few MB in total). The cap is enforced exactly. Expired windows are removed once per window period
  and whenever the table is full. If the table is still full of active windows, a **new** client receives
  `429` (fail closed) and a throttled warning is logged. Clients already tracked are unaffected.
- **Client identity.** The key is the TCP peer address, `HttpServletRequest#getRemoteAddr()`. IPv6
  addresses are grouped by their `/64` prefix (`AUTH_RATE_LIMIT_IPV6_PREFIX_LENGTH`), because one
  subscriber normally controls a whole `/64` and could otherwise rotate addresses freely. No DNS lookups
  are ever made.

Tests: `FixedWindowRateLimiterTest` (limit, `Retry-After`, reset, cleanup, cap, concurrency),
`ClientAddressesTest`, `AuthRateLimitIntegrationTest` (through the real filter chain, including a real
Tomcat request with spoofed `X-Forwarded-For`), and `AuthRateLimitPropertiesTest` (pins the defaults above).

### Proxy headers are not trusted

`X-Forwarded-For`, `X-Real-IP` and `Forwarded` are **ignored**, because any client can send them.
`server.forward-headers-strategy=none` is set explicitly, so Spring Boot also does not start honouring them
automatically on a detected cloud platform.

If the application is later deployed behind a reverse proxy or load balancer, every request would appear to
come from the proxy and all users would share one budget. In that case, configure the proxy as trusted at
the server level instead of reading headers in application code. Use
`server.forward-headers-strategy=native` together with
`server.tomcat.remoteip.internal-proxies=<regex matching only your proxy addresses>`, and make sure the
proxy overwrites (not appends to) `X-Forwarded-For`.

### Limitations of in-memory rate limiting

- **Counters reset on restart.** A restart or redeploy gives every client a fresh budget.
- **Not shared between instances.** Each JVM counts on its own. With N instances behind a load balancer, a
  client effectively gets up to N times the limit. This is acceptable for the current single-instance
  deployment. A horizontally scaled deployment needs a shared store, such as Redis or the database.
- **Shared addresses share a budget.** Users behind one NAT, proxy or campus gateway address (or on one
  IPv6 `/64`) are counted together. If many students reach the app through a single public address, raise
  the limits or configure trusted proxies as described above.
- **Fixed-window edges.** A client can send up to 2× the limit in a short burst that straddles the end of
  one window and the start of the next. This is a deliberate trade-off for simplicity.
- **Per address, not per account.** A distributed attack against one account from many addresses is not
  stopped by this limiter. Per-account throttling or lockout is not implemented yet.
- **Fail closed when the table is full.** Under a very large distributed attack, new clients may be refused
  until windows expire. Existing clients keep working.
