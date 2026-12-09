# bmatch.gateway

REST API of BubbleMatch: registration, login, profiles, public player statistics. The JWT is
signed here with a shared secret and verified by `bmatch-gameserver`; the same secret must be
configured in both services. Service discovery was removed, addresses come from the environment.

## API

Errors use `ApiResponse {message, statusCode}`; a successful login answers `{message: <access token>,
statusCode: 200}` and sets the cookies described below.

| Method and path | Access | What it does |
|---|---|---|
| `POST /api/user/create` | everyone | registers `{username 3–50 [A-Za-z0-9_.-], password 6–72, email}`; 409 on duplicates |
| `POST /api/user/login` | everyone | `{email, password}` → access token + cookies; 429 when rate-limited |
| `POST /api/user/refresh` | refresh cookie | rotates the refresh token and issues a new access token |
| `POST /api/user/logout` | everyone | revokes the refresh token and clears the cookies |
| `POST /api/user/password/forgot` | everyone | mails a 30-minute reset link (always 202) |
| `POST /api/user/password/reset` | reset token | sets a new password and revokes every session |
| `GET /api/user/email/confirm?token=` | confirm token | marks the address verified |
| `GET /api/user/profile` | cookie/header | own profile (404 when signed out) |
| `PUT /api/user/profile` | signed in | username, name, birthday, up to 5 links, preset background |
| `PUT /api/user/password` | signed in | `{currentPassword, newPassword}`; revokes other sessions |
| `GET /api/user/public/{id}` | everyone | public profile |
| `GET /api/user/public/{id}/stats` | everyone | average analytics of rated games |
| `GET /api/user/public/{id}/replays` | everyone | recent saved games of a player |
| `GET /api/user/replay/{uuid}` | participant | full replay (board and event log) |
| `GET /api/user/export` | signed in | JSON copy of the profile, analytics and own replay events |
| `DELETE /api/user` | signed in + password | anonymises the account and own replays; sessions are revoked |
| `GET /api/user/leaderboard?limit=` | everyone | top players by MMR (max 100) |
| `/actuator/health` | management port 9102 | health check |
| `GET /api/admin/games` | administrator | UUIDs of running games |
| `POST /api/admin/users/{id}/mmr` | administrator | reset MMR `{mmr 0–10000}` |
| `POST /api/admin/users/{id}/ban` | administrator | `{banned}` toggles the account lock |

## Sessions

* The access JWT (`token`) is an **HttpOnly, SameSite=Lax** cookie, `Secure` in production, valid
  for 15 minutes (`ACCESS_TOKEN_MINUTES`). Page scripts cannot read it.
* The opaque refresh token (`refresh_token`) is also HttpOnly, scoped to `/api/user`, valid for
  7 days (`REFRESH_TOKEN_DAYS`) and only its SHA-256 is stored in Redis. It rotates on every refresh.
* Browser calls must send credentials (`fetch(..., {credentials: 'include'})`); non-browser clients
  may keep sending `Authorization: Bearer <token>`.
* `users.token_version` is bumped on a password change. Access tokens with an older version are
  rejected and all refresh tokens of the user are revoked; the current device gets a fresh session.
* Login and registration are limited per client IP (10/min and 5/10 min, Redis counters);
  password reset requests 5/10 min.
* Reset and confirmation tokens are single-use, stored as hashes in Redis and expire after
  30 minutes (confirmation: 1 day).
* Until SMTP is configured (`SPRING_MAIL_HOST`), mail is only logged, so new accounts cannot confirm
  their address. They can still play, but their games are **not rated** (`emailVerified` is false in
  the replay) until the confirmation link is used. Existing accounts migrated by V2 are verified.

## Security configuration

* `/api/admin/**` requires the ADMINISTRATOR authority; `/api/user/**` needs a signed-in player.
* `/api/user/create`, `/api/user/login`, `/api/user/refresh`, `/api/user/logout` and the public profile
  endpoints are open. Actuator (health, metrics, Prometheus) is served on `MANAGEMENT_PORT` (9102),
  which Compose and ingress do not publish.
* With `IS_PROD=true` the service refuses to start while `JWT_TOKEN` or `DB_PASSWORD` still have
  their development defaults.
* CORS origins: `bmatch.cors.origins` (comma-separated) or the environment-specific defaults;
  credentials are allowed.

## Environment variables

Database: `DB_HOST` (localhost), `DB_PORT` (5432), `DB_USERNAME` (bmatch), `DB_PASSWORD`
(newpassword), `DB_SCHEME` (bmatch).

Redis: `REDIS_HOST` (localhost), `REDIS_PORT` (6379).

Auth: `JWT_TOKEN` (development default in `application.properties`), `ACCESS_TOKEN_MINUTES` (15),
`REFRESH_TOKEN_DAYS` (7).

Other: `IS_PROD` (false; production origins and Caffeine cache), `BMATCH_CORS_ORIGINS`,
`FRONTEND_URL` (link base in mails), `MAIL_FROM`, `BOOTSTRAP_ADMIN_EMAIL` (promotes one existing
**verified** account to administrator at startup, otherwise logs a warning); SMTP through Boot's
`SPRING_MAIL_*` variables. Without `SPRING_MAIL_HOST` mails are logged instead of sent.

## Database

Flyway owns the schema; `src/main/resources/db/migration/V1__init.sql` is the single source. It
creates `users` and the read-only `game_analytics` projection (`bmatch-analytics` writes it).
Existing databases created by the old `spring.sql.init` scripts are baselined at version 0, so V1
runs on them unchanged. Add changes as new `V2__…` migrations, never edit an applied one.

## Development

```shell
./gradlew bootRun          # needs PostgreSQL and Redis
./gradlew test             # JUnit 5, WebTestClient, Mockito; no external services
./gradlew build -x test    # what the Dockerfile runs
./gradlew jib              # image via Jib
```

TLS is not enabled by default; see the SSL variables and `server.ssl.*` block in
`application.properties`. A self-signed keystore can be generated with
`keytool -genkeypair -keystore keystore.jks -keyalg RSA -alias bmatch.gateway`.
