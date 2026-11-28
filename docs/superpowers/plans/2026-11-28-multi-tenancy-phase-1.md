# Multi-tenancy Phase 1 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Every tenant-owned row belongs to one tenant (a coaching business), every API call sees only its own tenant's rows, and existing production data becomes tenant #1 with zero loss.

**Architecture:** A shared database with a `tenant_id` column on every tenant-owned table. Hibernate `@TenantId` filters every query and stamps every insert. A Hibernate post-load listener closes the gap that `@TenantId` leaves on by-id loads. A request interceptor rejects `/customers/{customerId}/**` when the customer isn't the caller's. Paths with no logged-in user (public signing, startup jobs) run inside an explicit `TenantContext` scope.

**Tech Stack:** Spring Boot 3.3.5, Java 17, Hibernate 6.5.3 (`@TenantId`, `CurrentTenantIdentifierResolver<UUID>` with `isRoot`), Flyway, Postgres 16, JUnit 5 + MockMvc against a local `backoffice_test` database.

**Spec:** `docs/superpowers/specs/2026-11-28-multi-tenancy-design.md`

## Global Constraints

- Tenant #1 id: `00000000-0000-0000-0000-000000000001`. Every existing row is assigned to it.
- "No tenant" sentinel: `00000000-0000-0000-0000-000000000000` (matches no row). Root (bypass) sentinel: `ffffffff-ffff-ffff-ffff-ffffffffffff`.
- Migrations are additive only: no `drop`, no `update` of existing business columns. Never edit V1 to V11.
- `tenant_id` columns keep `default '00000000-0000-0000-0000-000000000001'` in phase 1 (rollback safety). The application must never rely on that default.
- `AppUser` gets a plain `tenantId` column, not `@TenantId`. Email stays globally unique.
- Cross-tenant access returns **404**, the same as a missing id, never 403. That avoids leaking that the id exists.
- No frontend changes. The API request and response shapes stay unchanged, except for the new `/api/v1/platform/tenants`.
- Tests run with `ADMIN_EMAIL=dev@local.test ADMIN_PASSWORD=devLocalPass123 ./mvnw test` from `backend/`.

## Review Focus

1. **Mismatched nested ids** (A's customer id plus B's payment id in the same URL) must return 404 and leave B's row unchanged. Covered in Task 6.
2. **Public signing completion** must write its rows (`signature_requests` update, timeline, document) in the **signer's** tenant, not the "no tenant" sentinel. Covered in Task 4.
3. **A fresh empty database** (new dev machine or test DB) must boot: V12 creates tenant #1, and `AdminSeeder` attaches the admin to it as platform admin, so login works. Covered in Task 1 and Task 4.
4. **The `afterCommit` work in `MeetingService`** (scheduling the next meeting) runs after the transaction ends. The next meeting must still be stamped with the caller's tenant. Covered in Task 6.
5. **Code that runs with no tenant scope at all** must see zero rows and fail to insert, never fall back to tenant #1. Covered in Task 2.

---

### Task 1: Migration V12 and test database setup

**Files:**
- Create: `backend/src/main/resources/db/migration/V12__add_tenants.sql`
- Create: `backend/src/test/resources/application-test.yml`
- Create: `backend/src/test/java/com/backoffice/backend/migration/V12MigrationTest.java`

**Interfaces:**
- Produces: table `tenants(id uuid pk, name varchar(255) not null, created_at timestamptz not null default now())`. A `tenant_id uuid not null default '…0001' references tenants(id)` column plus the index `idx_<table>_tenant_id` on `users, customers, progress_measurements, photos, documents, payments, meetings, timeline_events, todos, expenses, signature_requests`. The column `users.platform_admin boolean not null default false`.
- Produces: the Spring profile `test` that points at `jdbc:postgresql://localhost:5432/backoffice_test` (same user and password defaults as dev), with `app.admin.seed-email/seed-password` set to test values.

- [ ] **Step 1: Create the test database.** Run `createdb backoffice_test`. Expected: no output, and `psql -l | grep backoffice_test` lists it.
- [ ] **Step 2: Write the failing test `V12MigrationTest`.** This is a plain JUnit test with no Spring context. It uses the Flyway API on schema `v12_check` in `backoffice_test` with `cleanDisabled(false)`, so it only ever cleans that schema.
  - `existingRowsMoveToTenantOne`: clean, migrate to `target("11")`, insert via JDBC one user (`business_name = 'Doreen Coaching'`), one customer, and one row in each child table (measurement, photo, document, payment, meeting, timeline event, todo, expense, signature request). Record `count(*)` per table, then migrate to latest. Assert:
    - every table's count is unchanged
    - `select count(*) from <t> where tenant_id <> '00000000-0000-0000-0000-000000000001'` is 0 for each table
    - `select name from tenants` returns exactly `['Doreen Coaching']`
    - `users.platform_admin` is `true`
  - `emptyDatabaseGetsTenantOneNamedFallback`: clean, migrate to latest, assert `tenants` has one row with id `…0001` and name `'Tenant 1'`.
- [ ] **Step 3: Run it to verify it fails.** Run: `./mvnw test -Dtest=V12MigrationTest`. Expected: FAIL (no relation `tenants`).
- [ ] **Step 4: Write `V12__add_tenants.sql`.** Create `tenants`, then insert tenant #1 with `name = coalesce((select coalesce(business_name, name) from users order by created_at limit 1), 'Tenant 1')`. For each of the 11 tables: add the column with the default, then add the FK and the index. Add `users.platform_admin`, then `update users set platform_admin = true` (this only flips the new column).
- [ ] **Step 5: Run it to verify it passes.** Run: `./mvnw test -Dtest=V12MigrationTest`. Expected: PASS (2 tests).
- [ ] **Step 6: Commit.** `git add` the three files, then `git commit -m "Add tenants table and tenant_id on every tenant-owned table (V12)"`.

### Task 2: Tenant model, resolver and query filtering

**Files:**
- Create: `backend/src/main/java/com/backoffice/backend/domain/entity/Tenant.java`, `domain/entity/TenantOwned.java`, `domain/repository/TenantRepository.java`
- Create: `backend/src/main/java/com/backoffice/backend/tenancy/TenantContext.java`, `tenancy/TenantIdentifierResolver.java`, `tenancy/TenancyHibernateConfig.java`
- Modify: `domain/entity/AppUser.java`, `security/UserPrincipal.java`, and these 10 entities: `Customer`, `ProgressMeasurement`, `Photo`, `CustomerDocument`, `Payment`, `Meeting`, `TimelineEvent`, `Todo`, `Expense`, `SignatureRequest`
- Modify: `backend/src/test/java/com/backoffice/backend/BackendApplicationTests.java` (add `@ActiveProfiles("test")`, so it stops migrating the dev DB)
- Test: `backend/src/test/java/com/backoffice/backend/tenancy/TenantFilteringTest.java`

**Interfaces:**
- Produces:
  - `Tenant { UUID id; String name; Instant createdAt; static final UUID FIRST_TENANT_ID; }`
  - `interface TenantOwned { UUID getTenantId(); }`
  - `TenantRepository extends JpaRepository<Tenant, UUID>`
- Produces: on each of the 10 entities, `@TenantId @Column(name = "tenant_id", nullable = false, updatable = false) private UUID tenantId;` and `implements TenantOwned`.
- Produces: on `AppUser`, `UUID tenantId` (plain `@Column`, not null) and `boolean platformAdmin`.
- Produces: on `UserPrincipal`, `UUID getTenantId()`. Authorities add `ROLE_PLATFORM_ADMIN` when `platformAdmin` is true.
- Produces: `TenantContext` (a static, ThreadLocal-backed utility):
  - `static final UUID NO_TENANT`, `static final UUID ROOT`
  - `static UUID current()`: the explicit scope if one is set, else the `UserPrincipal` tenant from `SecurityContextHolder`, else `NO_TENANT`
  - `static UUID requireTenant()`: throws `IllegalStateException` if `current()` is `NO_TENANT` or `ROOT`
  - `static <T> T callAs(UUID tenantId, Supplier<T> work)` and `static void runAs(UUID tenantId, Runnable work)`: restore the previous value in `finally`, so scopes nest
  - `static <T> T callAsRoot(Supplier<T> work)`
- Produces: `TenantIdentifierResolver implements CurrentTenantIdentifierResolver<UUID>`, with `resolveCurrentTenantIdentifier()` returning `TenantContext.current()`, `validateExistingCurrentSessions()` returning `false`, and `isRoot(id)` returning `ROOT.equals(id)`. It is registered by `TenancyHibernateConfig` as a `HibernatePropertiesCustomizer` that sets `AvailableSettings.MULTI_TENANT_IDENTIFIER_RESOLVER`.

- [ ] **Step 1: Write the failing test `TenantFilteringTest`.** It uses `@SpringBootTest @ActiveProfiles("test")` and repositories directly. Create two tenants via `TenantRepository` with random names.
  - `queriesSeeOnlyCurrentTenant`: save customer `cA` inside `runAs(A)` and `cB` inside `runAs(B)`. Inside `runAs(A)`, `customerRepository.findAll()` ids equal `[cA.id]`, and `findByStatus(active)` also contains only A's.
  - `insertStampsCurrentTenant`: save inside `runAs(A)`, then read the row's `tenant_id` via `JdbcTemplate` and it equals A.
  - `noScopeSeesNothingAndCannotInsert`: outside any scope, `customerRepository.findAll()` is empty, and saving a customer throws (an FK or constraint violation on `NO_TENANT`).
  - `rootSeesAllTenants`: `callAsRoot(() -> customerRepository.findAll())` contains both `cA` and `cB`.
- [ ] **Step 2: Run it to verify it fails.** Run: `./mvnw test -Dtest=TenantFilteringTest`. Expected: compilation failure (no `TenantContext`).
- [ ] **Step 3: Implement the files listed above.** Fix whatever compiles against the old constructors: `UserPrincipal` reads `user.getTenantId()` and `user.isPlatformAdmin()`. Update the existing unit tests that build `AppUser` or `UserPrincipal`, so they set a tenant id.
- [ ] **Step 4: Run it to verify it passes.** Run: `./mvnw test`. Expected: all tests PASS, including the 26 existing ones and `contextLoads`.
- [ ] **Step 5: Commit.** `git commit -m "Filter every tenant-owned entity by the caller's tenant via @TenantId"`

### Task 3: Guard on by-id loads

**Files:**
- Create: `backend/src/main/java/com/backoffice/backend/tenancy/TenantLoadGuard.java`
- Modify: `tenancy/TenancyHibernateConfig.java` (register the listener)
- Test: `backend/src/test/java/com/backoffice/backend/tenancy/TenantLoadGuardTest.java`

**Interfaces:**
- Produces: `TenantLoadGuard implements PostLoadEventListener`. For a loaded `TenantOwned` entity, when `TenantContext.current()` is not `ROOT` and differs from `entity.getTenantId()`, it throws `NotFoundException("Not found")`. It is registered on `EventType.POST_LOAD` via `EventListenerRegistry`, obtained from `entityManagerFactory.unwrap(SessionFactoryImplementor.class)` in a `@PostConstruct`, or an equivalent Spring bean.

- [ ] **Step 1: Write the failing test `TenantLoadGuardTest`.** It uses the same setup as Task 2.
  - `findByIdOfOtherTenantThrowsNotFound`: `cB` saved under B. Inside `runAs(A)`, `customerRepository.findById(cB.id)` throws `NotFoundException`.
  - `findByIdOfOwnTenantWorks`: inside `runAs(B)`, `findById(cB.id)` is present.
  - `deleteByIdOfOtherTenantLeavesRow`: inside `runAs(A)`, `deleteById(cB.id)` throws. Inside `runAs(B)`, `findById(cB.id)` is still present.
  - `rootCanLoadAnyById`: `callAsRoot(() -> findById(cB.id))` is present.
- [ ] **Step 2: Run it to verify it fails.** Run: `./mvnw test -Dtest=TenantLoadGuardTest`. Expected: FAIL on `findByIdOfOtherTenantThrowsNotFound` (the row is returned). This proves the Hibernate gap.
- [ ] **Step 3: Implement `TenantLoadGuard` and register it.**
- [ ] **Step 4: Run it to verify it passes.** Run: `./mvnw test`. Expected: all PASS.
- [ ] **Step 5: Commit.** `git commit -m "Reject by-id loads of another tenant's rows"`

### Task 4: Paths with no logged-in user (seeder, startup backfill, public signing)

**Files:**
- Modify: `config/AdminSeeder.java`, `config/MeetingBackfillRunner.java`, `web/PublicSigningController.java`
- Create: `backend/src/main/java/com/backoffice/backend/service/SigningTenantLookup.java`
- Modify test: `backend/src/test/java/com/backoffice/backend/config/MeetingBackfillRunnerTest.java`
- Test: `backend/src/test/java/com/backoffice/backend/web/PublicSigningTenancyTest.java`

**Interfaces:**
- Consumes: `TenantContext.runAs/callAs/callAsRoot`, `TenantRepository`, and `Tenant.FIRST_TENANT_ID` from Task 2.
- Produces: `SigningTenantLookup.tenantForToken(String token): UUID`. It is **not** `@Transactional`. It runs `signatureRequestRepository.findByTokenHash(hash)` inside `callAsRoot` and throws the same `NotFoundException` that `SignatureRequestService.requirePending` throws today for an unknown token. Reuse the existing hashing: move `hash(String)` to a package-visible static helper, or expose it from `SignatureRequestService`.
- `PublicSigningController`: each of its 3 handlers becomes `TenantContext.callAs(signingTenantLookup.tenantForToken(token), () -> service.<method>(token))`. The lookup has to happen **outside** the service's transaction, because the Hibernate session's tenant is fixed when the transaction opens.
- `AdminSeeder`: the new user gets `tenantId = Tenant.FIRST_TENANT_ID` and `platformAdmin = true`.
- `MeetingBackfillRunner`: for each `tenantRepository.findAll()`, `runAs(tenant.getId(), <existing loop>)`.

- [ ] **Step 1: Update `MeetingBackfillRunnerTest`.** Mock `TenantRepository` to return one tenant, then assert the existing behaviour still holds. Add `runsOncePerTenant`: with two tenants, `customerRepository.findByStatus(active)` is called twice.
- [ ] **Step 2: Write the failing test `PublicSigningTenancyTest`.** It uses `@SpringBootTest @AutoConfigureMockMvc @ActiveProfiles("test")`, with tenant A plus a user and a token minted via `JwtService.generateAccessToken`.
  - `publicViewWorksWithoutLogin`: create a signature request as A via `POST /api/v1/agreements/signature-requests` and read the returned token. Then `GET /api/v1/public/sign/{token}` with no auth returns 200.
  - `unknownTokenIs404`: `GET /api/v1/public/sign/nonexistent` returns 404.
  - `completeWritesInSignersTenant`: call `POST /api/v1/public/sign/{token}/complete`. If it needs an uploaded file, set the row's storage key directly via `JdbcTemplate` first. Then every row it created or changed has `tenant_id = A`, checked via `JdbcTemplate`.
  - `otherTenantDoesNotSeeIt`: tenant B's `GET /api/v1/agreements/unlinked` doesn't contain the request.
- [ ] **Step 3: Run the tests to verify they fail.** Run: `./mvnw test -Dtest='PublicSigningTenancyTest,MeetingBackfillRunnerTest'`. Expected: FAIL. The public view returns 404, because the request runs with no tenant.
- [ ] **Step 4: Implement the interfaces above.**
- [ ] **Step 5: Verify the tests pass and a fresh database boots.** Run `./mvnw test`, expecting all PASS. Then run `dropdb backoffice_test && createdb backoffice_test && ./mvnw test`, expecting all PASS. This proves a fresh database plus the seeder works (Review Focus 3).
- [ ] **Step 6: Commit.** `git commit -m "Run seeder, meeting backfill and public signing in an explicit tenant scope"`

### Task 5: Parent-customer check and tenant-scoped storage keys

**Files:**
- Create: `backend/src/main/java/com/backoffice/backend/tenancy/CustomerOwnershipInterceptor.java`, `config/WebMvcConfig.java`
- Modify: `service/StorageService.java`, `service/PhotoService.java`, `service/DocumentService.java`, `service/ExpenseService.java`
- Test: `backend/src/test/java/com/backoffice/backend/service/StorageServiceKeyTest.java`, plus cases in Task 6's suite

**Interfaces:**
- Produces: `CustomerOwnershipInterceptor implements HandlerInterceptor`, registered for `/api/v1/customers/*/**`. It reads the `customerId` URI template variable, and if `!customerRepository.existsById(id)` it throws `NotFoundException("Customer not found: " + id)`. `existsById` is a query, so `@TenantId` filters it.
- Produces: in `StorageService`:
  - `buildKey(UUID customerId, String category, String fileName)` returns `"tenants/%s/customers/%s/%s/%s-%s"`, using `TenantContext.requireTenant()`
  - `buildKey(String category, String fileName)` returns `"tenants/%s/%s/%s-%s"`
  - new `void requireOwnedCustomerKey(String key, UUID customerId)` and `void requireOwnedTenantKey(String key)`, which throw `ApiException(HttpStatus.BAD_REQUEST, "Invalid storage key")` unless the key starts with the matching prefix
- `PhotoService.confirm`, `DocumentService.confirm` and `ExpenseService` (when `receiptStorageKey != null`) call the matching check before saving.

- [ ] **Step 1: Write the failing test `StorageServiceKeyTest`.** It is a unit test and uses `TenantContext.runAs(A, …)`.
  - `customerKeyIsTenantPrefixed`: the key starts with `"tenants/" + A + "/customers/" + c + "/photos/"`.
  - `businessKeyIsTenantPrefixed`: the key starts with `"tenants/" + A + "/expenses/receipts/"`.
  - `foreignTenantKeyRejected`: `requireOwnedCustomerKey("tenants/" + B + "/customers/" + c + "/photos/x", c)` throws `ApiException` with status 400.
  - `legacyKeyRejectedOnConfirm`: `requireOwnedCustomerKey("customers/" + c + "/photos/x", c)` throws. New confirms always come from a fresh upload URL, so existing stored legacy keys are unaffected.
- [ ] **Step 2: Run it to verify it fails.** Run: `./mvnw test -Dtest=StorageServiceKeyTest`. Expected: FAIL.
- [ ] **Step 3: Implement the interfaces above.**
- [ ] **Step 4: Run it to verify it passes.** Run: `./mvnw test`. Expected: all PASS.
- [ ] **Step 5: Commit.** `git commit -m "Check parent customer ownership and tenant-prefix storage keys"`

### Task 6: HTTP isolation suite (every endpoint)

**Files:**
- Create: `backend/src/test/java/com/backoffice/backend/tenancy/TwoTenantFixture.java`, `tenancy/TenantIsolationApiTest.java`

**Interfaces:**
- Produces: `TwoTenantFixture` (a Spring `@Component` in the test sources). `create()` returns a record containing, for each of tenants A and B: `tenantId`, `bearerToken`, `customerId`, `paymentId`, `meetingId`, `measurementId`, `photoId`, `documentId`, `expenseId`, `todoId`, and `unlinkedSignatureRequestId` (`customer_id` null, status `signed`). All rows are created through repositories inside `runAs`, with random emails and names, so no cleanup is needed.

- [ ] **Step 1: Write `TenantIsolationApiTest`.** Every case uses A's token against B's data. It uses `@SpringBootTest @AutoConfigureMockMvc @ActiveProfiles("test")`.
  - **Lists contain only A's ids:** `GET /customers`, `/payments`, `/meetings`, `/expenses`, `/todos`, `/agreements/unlinked`, and `/dashboard` (each list inside it).
  - **B's customer returns 404:** `GET`, `PATCH` and `DELETE /customers/{B.customer}`, plus `GET /customers/{B.customer}/{payments|meetings|measurements|photos|documents|timeline}`, and `POST /customers/{B.customer}/payments` with a valid body.
  - **Mixed ids return 404 (Review Focus 1):** `PATCH /customers/{A.customer}/payments/{B.payment}`, `PATCH .../meetings/{B.meeting}`, `PATCH .../measurements/{B.measurement}`, `DELETE .../measurements/{B.measurement}`, `DELETE .../photos/{B.photo}`, `DELETE .../documents/{B.document}`.
  - **B's top-level rows return 404:** `PATCH` and `DELETE /expenses/{B.expense}`, `DELETE /todos/{B.todo}`, `POST /agreements/unlinked/{B.sig}/attach` (body with A's customer), `DELETE /agreements/unlinked/{B.sig}`, and `POST /agreements/unlinked/{A.sig}/attach` with B's customer.
  - **B's rows are unchanged afterwards:** inside `runAs(B)`, every B id still loads, and B's payment amount, B's customer name and B's meeting date equal their fixture values.
  - **Creates are stamped with A (Review Focus 4):** `POST /customers` as A, then the new row's `tenant_id` is A. `POST /customers/{A.customer}/meetings` with a completed meeting, then every meeting row for that customer (including the one scheduled in `afterCommit`) has `tenant_id = A`.
  - **Signing as A returns 200:** `POST /agreements/signature-requests` as A.
- [ ] **Step 2: Run it.** Run: `./mvnw test -Dtest=TenantIsolationApiTest`. Expected: all PASS. If any case fails, that's a real leak: fix it in the owning code (resolver, guard, interceptor), not in the test.
- [ ] **Step 3: Commit.** `git commit -m "Add cross-tenant isolation tests for every endpoint"`

### Task 7: Create a tenant (platform admin)

**Files:**
- Create: `backend/src/main/java/com/backoffice/backend/web/PlatformController.java`, `service/TenantService.java`, `dto/platform/CreateTenantRequest.java`, `dto/platform/TenantCreatedResponse.java`
- Modify: `config/SecurityConfig.java`
- Test: `backend/src/test/java/com/backoffice/backend/web/PlatformTenantApiTest.java`

**Interfaces:**
- Produces: `POST /api/v1/platform/tenants`, restricted by `hasRole("PLATFORM_ADMIN")` in `SecurityConfig`. The body is `CreateTenantRequest(@NotBlank String tenantName, @NotBlank String userName, @Email @NotBlank String email, @Size(min = 12) String password)`. It returns `201` with `TenantCreatedResponse(UUID tenantId, UUID userId)`.
- Produces: `TenantService.createTenantWithOwner(CreateTenantRequest): TenantCreatedResponse`. It is `@Transactional` and saves the `Tenant`, then an `AppUser` with that tenant, role `ADMIN`, `platformAdmin = false` and a hashed password. If the email already exists, it throws `ApiException(HttpStatus.CONFLICT, "Email already in use")`.

- [ ] **Step 1: Write the failing test `PlatformTenantApiTest`.**
  - `nonPlatformUserForbidden`: a regular tenant user's token returns 403.
  - `platformAdminCreatesTenantAndOwnerCanLogIn`: a platform admin's token returns 201. Then `POST /api/v1/auth/login` with the new email and password returns 200, and with that access token `GET /customers` returns `[]`.
  - `duplicateEmailConflict`: returns 409.
  - `shortPasswordRejected`: an 11-character password returns 400.
- [ ] **Step 2: Run it to verify it fails.** Run: `./mvnw test -Dtest=PlatformTenantApiTest`. Expected: FAIL (404 on the route).
- [ ] **Step 3: Implement the interfaces above.**
- [ ] **Step 4: Run it to verify it passes.** Run: `./mvnw test`. Expected: all PASS.
- [ ] **Step 5: Commit.** `git commit -m "Add platform-admin endpoint to create a tenant with its first user"`

### Task 8: Rollout runbook and docs

**Files:**
- Create: `docs/runbooks/2026-11-multi-tenancy-rollout.md`
- Modify: `CLAUDE.md` (Architecture → Backend conventions: add a "Multi-tenancy" bullet. Auth bullet: replace "the only admin account is created by AdminSeeder…" with the platform endpoint.)

- [ ] **Step 1: Write the runbook.** It follows the spec's "Production rollout" section. Commands are run through SSM on the instance, and the database name and user come from `/home/ec2-user/app/.env`.
  - **Backup:** `docker compose exec -T postgres pg_dump -U "$POSTGRES_USER" -Fc "$POSTGRES_DB" > ~/backups/pre-v12-$(date +%F).dump`, then copy it to `s3://<storage bucket>/backups/`. Note: first check that the instance role has `s3:PutObject` on that prefix. If it doesn't, grant it as a separate, explicit IAM change.
  - **Restore check:** `createdb rehearsal_v12` plus `pg_restore` into it, and compare `count(*)` per table against production.
  - **Rehearsal:** run the new backend image once with `DB_URL` pointing at `rehearsal_v12` on the compose network, with no published ports. Then check the counts are unchanged, and confirm `select count(*) from <t> where tenant_id <> '…0001'` is 0 for all 11 tables. Then drop `rehearsal_v12`.
  - **Deploy:** merge to `main` in a quiet hour, then repeat the count queries on production.
  - **Rollback rule:** redeploy the previous image tag, which is only allowed while `select count(*) from tenants` = 1.
  - **The SQL**, as a copy-paste block for every count query.
- [ ] **Step 2: Update `CLAUDE.md`.**
- [ ] **Step 3: Run the final full check.** Run `./mvnw test` from `backend/`, expecting all PASS. Then run `./mvnw -DskipTests package`, expecting BUILD SUCCESS.
- [ ] **Step 4: Commit.** `git commit -m "Add multi-tenancy rollout runbook and update CLAUDE.md"`
