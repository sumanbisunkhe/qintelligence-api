# Email/password JWT authentication

Workspace endpoints require an authenticated JWT. Spring Security's resource-server support verifies HS256 signatures, issuer and expiration. Passwords are stored as BCrypt hashes (cost 12); there are no built-in default passwords.

## Setup

Set these values in the backend environment or root `.env` file (loaded automatically for local launches; environment variables take precedence):

- `JWT_SECRET`: base64 of at least 32 cryptographically random bytes. Keep it stable between restarts; rotating it invalidates existing JWTs.
- `AUTH_BOOTSTRAP_EMAIL`: initial administrator email.
- `AUTH_BOOTSTRAP_PASSWORD`: initial password, 12–72 characters and at most 72 UTF-8 bytes.
- `AUTH_SECURE_COOKIE=true` for deployments over HTTPS. Local HTTP development uses false.
- `SCANNER_UPLOAD_TOKEN`: separate random scanner credential, matching the scanner agent's environment setting.

Bootstrap creates the administrator only if its email does not already exist. It does not overwrite a password on restart. Remove `AUTH_BOOTSTRAP_PASSWORD` from the environment after the first successful startup. Local `.env` files and `.auth-initial-credentials` are ignored by Git.

Accounts are administrator-created; there is no public registration endpoint.

## API

`POST /api/v1/auth/login`:

```json
{"email":"admin@example.com","password":"your password"}
```

Returns `accessToken`, `tokenType: Bearer`, `expiresIn` (86400 seconds by default), and user email/roles. Send `Authorization: Bearer <accessToken>` for API requests. Invalid credentials use one generic message. Ten failed logins per client address block further attempts for 15 minutes; this in-memory limit is per server instance.

`GET /api/v1/session` returns the authenticated email and roles.

`POST /api/v1/auth/users` requires `ROLE_ADMIN` or `ROLE_SUPERVISOR`:

```json
{"email":"operator@example.com","password":"a strong new password","roles":["ROLE_OPERATOR"]}
```

Allowed roles: `ROLE_ADMIN`, `ROLE_OPERATOR`, `ROLE_REVIEWER`, `ROLE_SUPERVISOR`, `ROLE_APPROVER`. New-account responses never include password hashes.

`POST /api/v1/auth/logout` clears the browser media cookie. The browser deletes its access token. An already copied JWT remains valid until its 24-hour expiry; Account updates and disabling or deleting users invalidate their tokens; logout clears the browser session. Refresh tokens are not implemented.

## Browser and scanner behavior

The UI signs in by email/password and keeps its access token in tab session storage. It returns to the sign-in screen at expiry or an API 401. A separate HttpOnly, SameSite=Strict cookie carries the same JWT for GET-only page images, PDFs and SSE. Cookie authentication cannot authorize POST/PATCH/PUT/DELETE; those require a bearer header, preventing cookie-only cross-site mutations. Set Secure cookies and serve the application over HTTPS in production.

Scanner uploads use `Authorization: Bearer <SCANNER_UPLOAD_TOKEN>` at `/api/v1/scanner/documents`. This credential can access only scanner upload and health endpoints, not workspace documents, claims or user management. It preserves physical-button scanning independently of a browser login.

Existing tokenized external share downloads remain available at `/api/v1/shared/{token}`. Other workspace APIs require authentication; the supervisor check specifically protects account creation. Existing document-role rules should be reviewed separately before deploying to users with different operational permissions.

Implementation reference: [Spring Security JWT resource servers](https://docs.spring.io/spring-security/reference/servlet/oauth2/resource-server/jwt.html).

## User management

Administrators (`ROLE_ADMIN` or `ROLE_SUPERVISOR`) can open **Users** in the sidebar to create, search, edit, disable and delete accounts. Each enabled account signs in through the existing email/password login. Passwords and hashes are never returned by user CRUD endpoints.

- `GET /api/v1/users?q=email&page=0`: search/paginated listing, 50 users per page.
- `GET /api/v1/users/{id}`: read a user.
- `POST /api/v1/users`: create using `email`, `password`, `roles`.
- `PUT /api/v1/users/{id}`: update using `email`, optional `password`, `roles`, `enabled`. Empty or omitted password preserves the current hash.
- `DELETE /api/v1/users/{id}`: delete the account.

Updates increment a token version. JWTs are checked against their user ID and version, enabled status and email on every request. Updating, disabling or deleting a user immediately prevents existing JWTs from authorizing new requests. An administrator editing their own account must sign in again. Deletion, disablement or demotion of the last enabled administrator is rejected.

## Master categories

Administrators (`ROLE_ADMIN` or `ROLE_SUPERVISOR`) can open Master settings beside the navbar avatar. The avatar account menu contains the signed-in email and Sign out.

Category management uses `GET/POST /api/v1/categories` and `GET/PUT/DELETE /api/v1/categories/{id}`. Lists accept a zero-based `page` parameter and return up to 50 records. Create and update accept `name`, `description`, and `isActive`; responses include `id`, `name`, `description`, `isActive`, `createdAt`, and `updatedAt`. IDs and timestamps are server-generated, creation timestamps stay fixed, and updates refresh `updatedAt`. Names are required (150 characters maximum), descriptions allow up to 2000 characters, and names must be unique ignoring case. The category table is added automatically at backend startup.

`ROLE_ADMIN` grants access to capture, claim management, review, archiving, sharing, users, and master settings. Supervisor access is preserved. Assign Admin through the Users form. At least one enabled Admin or Supervisor must remain.

### Startup role accounts

On startup, missing accounts are created for `operator@gmail.com`, `reviewer@gmail.com`, `supervisor@gmail.com`, `approver@gmail.com`, and `admin@gmail.com`. Each receives only its corresponding role and the initial password `password1234567`. Existing accounts are preserved, including their passwords, assigned roles, and enabled status. Emails are normalized to lowercase. Change these shared initial passwords before exposing the application publicly.
