# Multi-tenancy design

Date: 2026-11-28 · Branch: `feature/multi-tenancy`

## Why

Today the backoffice serves exactly one coach: one seeded admin user, and every query returns every row. The go-to-market plan onboards pilot coaches from late December 2026, so each coaching business must see only its own data. Production already holds the first coach's real data, which must survive the change untouched.

## Decisions already made

- **Tenant = a coaching business**, not a person. Data belongs to the tenant; users log in to a tenant. Every tenant has one user for now; assistants and second coaches are possible later without migrating data again.
- **Shared database, `tenant_id` on every tenant-owned row** (the standard "pool" model).
- **Two levels of protection:** filtering in the app (Hibernate `@TenantId` plus a check on by-id loads) and Postgres row-level security as a safety net.
- **Production safety is a hard rule:** back up first, rehearse, change the schema additively only, keep rollback to the previous image possible.

## Approaches considered

| Approach | Verdict |
|---|---|
| A. Hand-written `tenantId` filter in every repository method | Rejected: one forgotten filter leaks data |
| B. Hibernate `@TenantId` automatic filter | Chosen for the app level, but it does not filter `findById` (known Hibernate behaviour), so a by-id check is added |
| C. Postgres row-level security (RLS) | Chosen as the safety net, shipped in a separate phase because it needs a new database role in production |
| Schema or database per tenant | Rejected: too heavy for ~50 tenants on one small server |

## Goals

1. Every tenant-owned record belongs to exactly one tenant, and a logged-in user can never read, change or delete another tenant's records through any endpoint.
2. Existing production data becomes tenant #1 with zero loss, and the existing coach notices nothing.
3. A platform admin (the developer or Ofir) can create a new tenant with its first user.
4. Automated tests prove isolation for every endpoint.

## Non-goals (this branch)

- Moving business details (name, ID number, address, agreement text, logo) off the hard-coded frontend agreement. That is the separate "remove one-coach assumptions" backlog item.
- Self-serve sign-up, invites, roles inside a tenant, "log in as a coach", and a platform admin UI.
- Frontend changes. The API shape stays the same.

## Anti-goals

- Any migration step that drops or rewrites existing data.
- A "default to tenant #1" fallback that silently gives a new coach's data to the first coach.

## Design

### Data model (migration `V12__add_tenants.sql`, one transaction)

- New table `tenants (id uuid pk, name varchar not null, created_at timestamptz not null)`.
- Insert tenant #1 with the fixed id `00000000-0000-0000-0000-000000000001`, named after the existing user's `business_name`, falling back to the user's `name`, then to `'Tenant 1'`.
- Add `tenant_id uuid not null default <tenant #1> references tenants(id)` plus an index to: `users`, `customers`, `progress_measurements`, `photos`, `documents`, `payments`, `meetings`, `timeline_events`, `todos`, `expenses`, `signature_requests`. Postgres fills existing rows from the constant default, so every current row lands in tenant #1 in the same statement.
- Add `users.platform_admin boolean not null default false`, set to `true` for the existing user.
- The default exists **only** so the previous app image can still insert rows if we roll back. A later "contract" migration (phase 3) drops the defaults once the new version is verified in production. The new code never relies on them, because Hibernate always writes `tenant_id` explicitly.

### Application level

- Every tenant-owned entity gets a `tenantId` field annotated with `@TenantId`. Hibernate then adds `tenant_id = :current` to every query and sets it on every insert.
- `CurrentTenantIdentifierResolver` reads the tenant from the authenticated `UserPrincipal`, which now carries `tenantId`. The JWT does not change: the filter already loads the user from the database on each request, so tokens that already exist keep working.
- **By-id loads:** Hibernate does not apply `@TenantId` to `findById`/`find()`. A Hibernate post-load listener rejects any loaded tenant-owned entity whose `tenantId` differs from the current tenant, and the rejection surfaces as 404. This covers every by-id load and lazy association in one place, with no per-service code.
- **Code paths with no logged-in user** set the tenant explicitly, in a small, audited "system" scope:
  - Public signing (`/api/v1/public/**`): look up the signature request by token hash (unique, not guessable) with tenant filtering bypassed, then run the rest of the request as that request's tenant.
  - `MeetingBackfillRunner`: loop over tenants and run the existing logic per tenant.
  - `AdminSeeder`: on an empty `users` table, create the admin user in tenant #1 as platform admin.
  - Login, refresh and user lookup by email: `users` is looked up by email across tenants (email stays globally unique), because the tenant isn't known before login. So `AppUser` has a plain `tenantId` column, **not** `@TenantId`. It is the source of the tenant, not something filtered by it.
- **Storage keys:** new uploads use `tenants/{tenantId}/customers/{customerId}/...`. Existing keys stay valid because each key is stored on its own row, and every row is already tenant-filtered. No files move.

### Creating a tenant

`POST /api/v1/platform/tenants` with `{ tenantName, userName, email, password }`, allowed only for users with `platform_admin = true`. It creates the tenant and its first user in one transaction. It is called with curl for the first 10 to 20 coaches. A UI comes later.

### Database level (phase 2, separate PR)

- A new non-owner role `backoffice_app` for the running app. Flyway keeps the owner role. RLS is enabled with `FORCE ROW LEVEL SECURITY` on every tenant-owned table, with the policy `tenant_id = current_setting('app.tenant_id', true)::uuid`.
- The app sets `app.tenant_id` with `set_config(..., true)` (transaction-local, safe with the connection pool) at the start of every transaction, and sets a bypass setting only inside the audited system scope.
- This needs production infra changes: a new database password in SSM, `fetch-env.sh` and the compose file. That's why it ships separately, after phase 1 is stable.

### Isolation tests

- Integration tests against a local Postgres test database (`backoffice_test`, the same setup as dev and no Docker needed), with real Flyway migrations.
- Fixture: two tenants, each with a user, a customer and one row of every type.
- For every endpoint, tenant A's token: listing returns only A's rows, and get, update or delete of B's ids returns 404 and leaves B's rows unchanged. Creating a row stamps A's tenant.
- Migration test: seed data shaped like the pre-V12 schema, run V12, and assert that row counts are unchanged and that every row has tenant #1.

## Production rollout (phase 1)

1. **Back up:** run `pg_dump` on the instance and copy it to the S3 bucket. Confirm the dump restores into a scratch database on the instance.
2. **Rehearse:** restore the dump into a scratch database on the instance (production data never leaves AWS), run the new image against it, and compare row counts per table before and after. Log in and click through as the coach.
3. **Deploy** in a quiet hour through the normal CI pipeline. Flyway runs V12 on boot. If any statement fails, Postgres rolls the whole migration back and the app doesn't start, so redeploy the previous image.
4. **Verify:** row counts match step 2, the coach logs in and sees everything, and new uploads work.
5. **Rollback:** before a second tenant exists, the previous image runs against the new schema unchanged, because the extra columns are ignored and the defaults keep inserts working. After a second tenant exists, rolling back would show all tenants to everyone, so it is no longer allowed.

## Phases

1. **This branch:** schema (expand), app-level isolation, tenant creation endpoint, isolation tests, rollout runbook.
2. Postgres RLS with a dedicated app role (infra plus migration).
3. Contract: drop the `tenant_id` defaults, after phase 1 has run cleanly in production and before the second tenant is created. **Not backward-compatible:** once this migration commits, the pre-tenancy application can no longer run, and rollback is only to the phase 1 release. It ships as its own release behind its own verified backup and restore gate (see "Points of no return" in `docs/runbooks/2026-11-multi-tenancy-rollout.md`).

## Left to the builder

- Exact Hibernate wiring (resolver bean, listener registration, and how bypass is expressed for the system scope). Verify against the Hibernate 6.5 that Spring Boot 3.3.5 ships, and prove it with the tests above.
- Test framework details (Spring Boot test slice versus full context, fixture helpers).
- Exact `pg_dump`/restore commands in the runbook.
