# Runbook: multi-tenancy phase 1 rollout (V12 + V13)

This runbook ships migrations `V12__add_tenants.sql` and `V13__tenant_consistent_foreign_keys.sql` and the tenant-aware backend to production without losing data. It follows the spec `docs/superpowers/specs/2026-11-28-multi-tenancy-design.md` ("Production rollout").

**Where commands run:** on the EC2 instance through SSM Session Manager (`aws ssm start-session --target <instance-id>`), or SSH from the admin IP, in `/home/ec2-user/app`. The Postgres container's own `$POSTGRES_USER` and `$POSTGRES_DB` are used, so no credentials are typed.

**What V12 does:** it adds a `tenants` table, puts every existing row in tenant #1 (`00000000-0000-0000-0000-000000000001`), and adds `users.platform_admin`. It only adds and drops nothing. It runs as one transaction, so if anything fails, nothing changes.

**What V13 does:** it adds composite foreign keys, so every child row (payment, meeting, photo, and so on) must reference a parent in the **same tenant**. It also only adds. If any row broke the rule, V13 would fail and roll back as a whole, but production has only tenant #1, so it can't.

## Migration compatibility

| Change | Previous app version on the new schema? | Verified by |
|---|---|---|
| V12 (tenants, `tenant_id` with default, `platform_admin`) | **Yes.** Flyway ignores the applied migration as a "future" one, Hibernate `validate` ignores extra columns, and old-app inserts get tenant #1 from the column default. | `scripts/rehearsal/rehearse-local.sh`, phase 3 |
| V13 (same-tenant composite FKs) | **Yes.** The old app only ever writes tenant #1 rows that reference tenant #1 parents. | same |
| Tenant-prefixed storage keys (`tenants/<id>/...`) | **Yes.** Keys are stored per row, and the old app presigns whatever key a row holds. | rehearsal smoke tests |
| **Phase 3: dropping the `tenant_id` defaults (not written yet)** | **No.** The old app doesn't set `tenant_id`, so its inserts would fail `NOT NULL`. After phase 3 ships, rolling back to a pre-tenancy image is impossible. | needs its own runbook |
| **Creating a second tenant** (data, not schema) | **No.** The old app ignores tenants and would show every coach everyone's data. | rollback rule in step 6 |

---

## 0. Before you start

- [ ] The branch is reviewed and CI is green. Don't merge yet.
- [ ] Pick a quiet hour, when the coach isn't working.
- [ ] Record the running backend image's **registry digest**, which is what rollback needs. `:latest` gets overwritten by CI, so the tag alone can't bring the old version back:
  ```bash
  sudo docker inspect --format '{{index .RepoDigests 0}}' $(sudo docker compose ps -q backend)
  # → <account>.dkr.ecr.il-central-1.amazonaws.com/backoffice-backend@sha256:...   ← save this line
  ```
- [ ] Use one date for every file name in this rollout, so it doesn't break if the work crosses midnight: `export STAMP=$(date +%F)`

## 1. Back up

```bash
cd /home/ec2-user/app
mkdir -p ~/backups
sudo docker compose exec -T postgres sh -c 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc' > ~/backups/pre-v12-$STAMP.dump
ls -lh ~/backups/                       # the file must be non-trivial in size
sha256sum ~/backups/pre-v12-$STAMP.dump | tee ~/backups/pre-v12-$STAMP.dump.sha256
```

Copy it off the instance:

```bash
aws s3 cp ~/backups/pre-v12-$STAMP.dump s3://<backups bucket>/pre-v12/
aws s3 cp ~/backups/pre-v12-$STAMP.dump.sha256 s3://<backups bucket>/pre-v12/
```

> **Don't** use the app's storage bucket. The app's IAM user (`backoffice-app-storage`) has `GetObject` and `DeleteObject` on every object there, so an app bug or leaked app key could presign or delete a full copy of all client data. Use a separate private bucket (for example `backoffice-<account-id>-backups`, same region, versioning on, public access blocked) that the app user has **no** access to. The instance role needs `s3:PutObject` on it. If that's missing, grant it as a separate, explicit IAM change. Don't continue without an off-instance copy.

## 2. Verify the backup by restoring the off-instance copy

Restore from the copy **downloaded back from S3**, not the local file. That proves the copy you would actually rely on is complete and readable:

```bash
mkdir -p ~/restore-check
aws s3 cp s3://<backups bucket>/pre-v12/pre-v12-$STAMP.dump ~/restore-check/
(cd ~/restore-check && sed "s#$HOME/backups/#$HOME/restore-check/#" ~/backups/pre-v12-$STAMP.dump.sha256 | sha256sum -c -)   # must print: OK
sudo docker compose exec -T postgres sh -c 'createdb -U "$POSTGRES_USER" rehearsal_v12'
sudo docker compose exec -T postgres sh -c 'pg_restore -U "$POSTGRES_USER" -d rehearsal_v12 --no-owner --exit-on-error' < ~/restore-check/pre-v12-$STAMP.dump
```

Run the **count query** (below) against both `$POSTGRES_DB` and `rehearsal_v12`. The numbers must match exactly.

> **GATE: don't start step 3, and never merge (step 4), unless all of these are true:**
> - [ ] the dump exists off-instance in the backups bucket
> - [ ] the downloaded copy's `sha256sum -c` printed `OK`
> - [ ] `pg_restore --exit-on-error` finished without errors
> - [ ] every count in the count query matches production
>
> If any box is unchecked, stop. The migration doesn't proceed without a backup that has been proven restorable.

## 3. Rehearse: migrate, run the new app, roll back, roll forward

**3a. Local, before touching the server (already passed once on this branch):**

```bash
scripts/rehearsal/rehearse-local.sh backoffice_dev   # any local DB still at V11, i.e. the production schema
```

This runs the new app on a copy (migrating V12 and V13), then the old app from `origin/main` on the migrated copy (rollback), then the new app again (roll forward). Each phase gets `scripts/rehearsal/smoke.sh` (login, all list endpoints, customer detail and children, todo create and delete, signing link with public view). It checks cross-version visibility and second-tenant isolation, and finishes with a content hash of **every original row**, which must be unchanged.

**3b. On the instance, against the restored production copy `rehearsal_v12` from step 2.** Production data never leaves the instance, and the live containers aren't touched.

1. Build this branch's backend image for arm64 and push it under a **rehearsal tag**, never `:latest`, so CI and compose are unaffected:
   ```bash
   docker buildx build --platform linux/arm64 -t <repo>:rehearsal-$(git rev-parse --short HEAD) --push backend/
   ```
2. On the instance, run it against the copy. Bind it to localhost only, and don't touch the live `backend` container:
   ```bash
   cd /home/ec2-user/app
   NET=$(sudo docker inspect -f '{{range $k,$v := .NetworkSettings.Networks}}{{$k}}{{end}}' $(sudo docker compose ps -q postgres))
   sudo docker run -d --name rehearsal-new --network "$NET" --env-file .env -p 127.0.0.1:18080:8080 \
     -e DB_URL=jdbc:postgresql://postgres:5432/rehearsal_v12 <repo>:rehearsal-<sha>
   sudo docker logs -f rehearsal-new      # wait for "Started", and check V12 + V13 applied
   ```
3. Smoke test it as the coach. `--write` is OK here because this is the copy. You need the coach's password, or temporarily set a known bcrypt hash on the copy only:
   ```bash
   scripts/rehearsal/smoke.sh http://127.0.0.1:18080 <coach email> <password> --write --expect-customers <count from step 2>
   ```
4. Roll back on the copy: stop `rehearsal-new`, then start the **old** image by the digest from step 0 the same way (`--name rehearsal-old`). Run `smoke.sh` again, then confirm it boots and that rows created in step 3 are visible.
5. Against `rehearsal_v12`:
   - [ ] The count query equals step 2, plus only the rows the smoke tests created (a todo is created and deleted, plus one signature request per `--write` run, plus meetings the startup backfill may schedule).
   - [ ] The tenant check query returns `0` for every table.
   - [ ] `select id, name from tenants;` returns one row, tenant #1, named after the coach's business.
   - [ ] `select email, platform_admin from users order by created_at;` shows only the original coach with `true`.
6. Clean up: `sudo docker rm -f rehearsal-new rehearsal-old; sudo docker compose exec -T postgres sh -c 'dropdb -U "$POSTGRES_USER" rehearsal_v12'`

Note: the rehearsal containers read the real `.env`, including storage credentials. They only presign URLs and never upload or delete objects unless you do so in the UI, so don't use their UI to delete files.

## 4. Deploy

Merge the PR to `main`. CI builds the image and runs `docker compose pull && up -d`. Flyway applies V12 and V13 on boot. If either fails, Postgres rolls the whole migration back and the backend won't start, so go to step 6.

## 5. Verify production

- [ ] `sudo docker compose logs backend | grep -i "migrat"` shows V12 and V13 applied successfully.
- [ ] Read-only smoke test against production. It doesn't create anything, and it also checks the HTTPS refresh-cookie flow:
  `scripts/rehearsal/smoke.sh https://backoffice-nutrition.duckdns.org <coach email> <password> --expect-customers <count>`
- [ ] The count query matches the step 2 numbers. A few new rows are fine if the coach was working.
- [ ] The tenant check query returns `0` everywhere.
- [ ] The coach logs in at https://backoffice-nutrition.duckdns.org and sees all clients, payments, meetings and documents.
- [ ] Upload one test photo or document and download it. New files go under `tenants/<id>/...`. Then delete the test file.
- [ ] Open an existing (pre-deploy) document. Old file paths must still work.

## 6. Rollback

**Allowed only while** `select count(*) from tenants;` = **1**.

1. **Freeze merges to `main`** until this is fixed forward. Every push to `main` runs `docker compose pull && up -d` and would silently bring the new image back.
2. Put the old image back, using the digest saved in step 0. **Don't** run `docker compose pull`:
   ```bash
   cd /home/ec2-user/app
   aws ecr get-login-password --region il-central-1 | sudo docker login --username AWS --password-stdin <account>.dkr.ecr.il-central-1.amazonaws.com
   sudo docker pull <repo>@sha256:<digest from step 0>
   sudo docker tag  <repo>@sha256:<digest from step 0> <repo>:latest
   sudo docker compose up -d backend
   ```
   The old app boots on the new schema for three reasons: Flyway ignores the already-applied V12 as a "future" migration by default, Hibernate `validate` tolerates the extra columns, and the `tenant_id` defaults fill new rows.
3. Optionally, re-point ECR `:latest` at the old digest, so a stray deploy can't undo the rollback: `aws ecr batch-get-image` with that digest, then `aws ecr put-image --image-tag latest`.
4. Leave the schema as it is. Don't drop V12 or V13. Fix forward on a branch, then unfreeze `main`.

**Last resort, if the app can't run at all: restore the backup.** This loses every change made since the step 1 dump, so record what the coach did after that point first.

```bash
sudo docker compose stop backend
sudo docker compose exec -T postgres sh -c 'dropdb -U "$POSTGRES_USER" "$POSTGRES_DB" && createdb -U "$POSTGRES_USER" "$POSTGRES_DB"'
sudo docker compose exec -T postgres sh -c 'pg_restore -U "$POSTGRES_USER" -d "$POSTGRES_DB" --no-owner --exit-on-error' < ~/restore-check/pre-v12-$STAMP.dump
# then put the OLD image back as in step 2 above, start it, and run the count query
```

## 7. Points of no return

From each of these moments onward, rolling back to the pre-tenancy application is **not supported**. The only options left are fixing forward or restoring a backup, which loses data written since that backup.

| # | Exact moment | How to check | What it rules out | What's still possible |
|---|---|---|---|---|
| 1 | The **phase 3 migration commits** in production, meaning Flyway applies the migration that drops the `tenant_id` defaults when the phase 3 release boots | `select version, success from flyway_schema_history order by installed_rank desc limit 1;` shows the phase 3 version with `success = t` | **Any pre-tenancy image** (the current `main` before this PR). Its inserts don't set `tenant_id` and fail `NOT NULL`. | Rolling back to the **phase 1 release** (this PR), because it always sets `tenant_id` explicitly. |
| 2 | The **second tenant is created**, meaning `POST /api/v1/platform/tenants` returns 201 for the first time | `select count(*) from tenants;` > 1 | **Any pre-tenancy image.** It ignores `tenant_id` and would show every coach everyone's data. | Rolling back between tenant-aware releases (phase 1 and later). |

**Required order:** deploy phase 1 (this PR), verify it, then deploy phase 3 as its **own release** with its **own fresh backup and restore gate** (steps 1 and 2 again). Only then create the second tenant (point 2). Point 1 must come before point 2, as the spec requires.

Until point 1, everything in this runbook can be undone by redeploying the old image. Phase 3 needs its own runbook entry that repeats the gate above and states, before it runs: "after this deploy, rollback is only to the phase 1 release, never to the pre-tenancy one".

---

## Queries

**Count query** (compare before and after):

```sql
select 'users' t, count(*) from users union all
select 'customers', count(*) from customers union all
select 'progress_measurements', count(*) from progress_measurements union all
select 'photos', count(*) from photos union all
select 'documents', count(*) from documents union all
select 'payments', count(*) from payments union all
select 'meetings', count(*) from meetings union all
select 'timeline_events', count(*) from timeline_events union all
select 'todos', count(*) from todos union all
select 'expenses', count(*) from expenses union all
select 'signature_requests', count(*) from signature_requests
order by 1;
```

**Tenant check** (every value must be 0):

```sql
select 'users' t, count(*) from users where tenant_id <> '00000000-0000-0000-0000-000000000001' union all
select 'customers', count(*) from customers where tenant_id <> '00000000-0000-0000-0000-000000000001' union all
select 'progress_measurements', count(*) from progress_measurements where tenant_id <> '00000000-0000-0000-0000-000000000001' union all
select 'photos', count(*) from photos where tenant_id <> '00000000-0000-0000-0000-000000000001' union all
select 'documents', count(*) from documents where tenant_id <> '00000000-0000-0000-0000-000000000001' union all
select 'payments', count(*) from payments where tenant_id <> '00000000-0000-0000-0000-000000000001' union all
select 'meetings', count(*) from meetings where tenant_id <> '00000000-0000-0000-0000-000000000001' union all
select 'timeline_events', count(*) from timeline_events where tenant_id <> '00000000-0000-0000-0000-000000000001' union all
select 'todos', count(*) from todos where tenant_id <> '00000000-0000-0000-0000-000000000001' union all
select 'expenses', count(*) from expenses where tenant_id <> '00000000-0000-0000-0000-000000000001' union all
select 'signature_requests', count(*) from signature_requests where tenant_id <> '00000000-0000-0000-0000-000000000001'
order by 1;
```

Run any query with: `sudo docker compose exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB"'`, then paste the query.

## Creating the second coach (after verification)

Do this only after step 5 passes **and phase 3 (dropping the `tenant_id` defaults) has shipped**, as the spec requires before a second tenant exists. Once it exists, rollback is no longer allowed.

```bash
curl -X POST https://backoffice-nutrition.duckdns.org/api/v1/platform/tenants \
  -H "Authorization: Bearer <platform admin access token>" -H "Content-Type: application/json" \
  -d '{"tenantName":"<business>","userName":"<coach name>","email":"<email>","password":"<12+ chars>"}'
```

Known gap before onboarding coach #2: the agreement text and the coach's details (name, ID number, address) are still hard-coded in `frontend/src/app/shared/components/agreement-document/agreement-document.component.ts`. Coach #2 would see coach #1's details on agreements. That's the separate "remove one-coach assumptions" item.
