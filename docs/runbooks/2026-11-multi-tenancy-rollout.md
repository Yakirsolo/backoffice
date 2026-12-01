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

## Gate checklist: every gate must be PASS before merge

Each gate gets exactly one status: **PASS**, **FAIL** or **BLOCKED**.

- **PASS** means it was executed and every criterion was met, with the evidence recorded.
- **FAIL** means it was executed and a criterion wasn't met.
- **BLOCKED** means it couldn't be executed, for any reason (missing bucket, missing access, unavailable environment). A BLOCKED gate is **never** treated as PASS.

**Merge PR #48 only when G1 to G6 are all PASS**, recorded in this table (copy it into the PR or the deploy ticket). G1 to G4 are also **production deployment gates**: they're re-run on deploy day, immediately before merging, even if they passed earlier.

| Gate | What | Where in this runbook | PASS criteria | Status | Evidence |
|---|---|---|---|---|---|
| **G1** PostgreSQL backup | `pg_dump` plus SHA-256, copied off-instance to the backups bucket | step 1 | dump non-empty, checksum file written, both objects in `s3://<backups bucket>/pre-v12/` | BLOCKED: the backups bucket doesn't exist yet (checked 2026-11-30) | |
| **G2** PostgreSQL restore | restore **from the downloaded off-instance copy** into `rehearsal_v12` | step 2 | `sha256sum -c` OK, `pg_restore --exit-on-error` exit 0, every count-query row equals production | BLOCKED (needs G1) | |
| **G3** S3 backup | full copy of the storage bucket to the backups bucket, with a manifest | step 1b | snapshot object count and total bytes equal the live bucket; manifest (key, size, ETag) stored next to it | BLOCKED: backups bucket missing. Versioning is **off** on the storage bucket, so no other recovery exists. | |
| **G4** S3 restore | restore sample objects from the snapshot and compare them byte-for-byte | step 2b | the largest object plus 4 random objects: the SHA-256 of the restored copy equals the SHA-256 of the live object | BLOCKED (needs G3) | |
| **G5** Server rehearsal (actual deployment procedure) | the deploy-identical image, run through the production `docker-compose.yml` definition against `rehearsal_v12` | step 3b | V12 and V13 applied; `smoke.sh --write` PASS; rollback to the step 0 digest boots and passes `smoke.sh`; roll forward PASS; count and tenant-check queries as specified | BLOCKED (needs G2 and a rehearsal image) | |
| **G6** Real S3 smoke test (isolated test prefix, test data) | upload, download, delete, presigned-URL behaviour, cross-tenant isolation and cleanup, through the rehearsal backend's real S3 credentials | step 3c | every check in 3c PASS, **and** the test prefixes are empty afterwards, **and** the live bucket's object count and bytes are unchanged | BLOCKED (needs G5) | |

Supporting checks that aren't gates on their own: CI green on the PR head, local `rehearse-local.sh` PASS (done 2026-11-29), and the step 0 digest recorded.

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

### 1b. S3 backup (G3)

The storage bucket has **no versioning, replication or object lock** (checked 2026-11-30). An object deleted by mistake can't be recovered, so take a full copy first. Run this from an admin machine, not the instance: the instance role can't read the storage bucket, by design.

```bash
SRC=backoffice-<account-id>-storage; DST=<backups bucket>; SNAP=s3-snapshot/$STAMP
aws s3 sync "s3://$SRC" "s3://$DST/$SNAP/objects/" --only-show-errors
aws s3api list-objects-v2 --bucket "$SRC" --query 'Contents[].[Key,Size,ETag]' --output text | sort > manifest-live.tsv
aws s3api list-objects-v2 --bucket "$DST" --prefix "$SNAP/objects/" --query 'Contents[].[Key,Size,ETag]' --output text \
  | sed "s#^$SNAP/objects/##" | sort > manifest-snapshot.tsv
diff manifest-live.tsv manifest-snapshot.tsv && echo "G3 PASS: $(wc -l < manifest-live.tsv) objects identical (key, size, ETag)"
aws s3 cp manifest-live.tsv "s3://$DST/$SNAP/manifest.tsv"
```

**G3 is PASS** only if `diff` prints nothing. Any difference, or any error, is **FAIL**. If the backups bucket doesn't exist or isn't writable, it's **BLOCKED**.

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

> **Gates G1 and G2: don't start step 3, and never merge (step 4), unless all of these are true:**
> - [ ] the dump exists off-instance in the backups bucket
> - [ ] the downloaded copy's `sha256sum -c` printed `OK`
> - [ ] `pg_restore --exit-on-error` finished without errors
> - [ ] every count in the count query matches production
>
> If any box is unchecked, record G1 or G2 as FAIL or BLOCKED and stop. The migration doesn't proceed without a backup that has been proven restorable.

### 2b. S3 restore check (G4)

```bash
# largest object + 4 random ones; restored copy must be byte-identical to the live object
{ sort -k2 -n -r manifest-live.tsv | head -1; sort -R manifest-live.tsv | head -4; } | cut -f1 | sort -u > sample.txt
fail=0; while IFS= read -r k; do
  a=$(aws s3 cp "s3://$SRC/$k" - | sha256sum | cut -d' ' -f1)
  b=$(aws s3 cp "s3://$DST/$SNAP/objects/$k" - | sha256sum | cut -d' ' -f1)
  [ "$a" = "$b" ] && echo "match ($(printf %s "$k" | sha256sum | cut -c1-8))" || { echo "MISMATCH"; fail=1; }
done < sample.txt; [ $fail = 0 ] && echo "G4 PASS"
```

This prints hashes of the keys only, never the object names or contents, which may be client documents. **G4 is PASS** only if every sampled object matches.

## 3. Rehearse: migrate, run the new app, roll back, roll forward

**3a. Local, before touching the server (already passed once on this branch):**

```bash
scripts/rehearsal/rehearse-local.sh backoffice_dev   # any local DB still at V11, i.e. the production schema
```

This runs the new app on a copy (migrating V12 and V13), then the old app from `origin/main` on the migrated copy (rollback), then the new app again (roll forward). Each phase gets `scripts/rehearsal/smoke.sh` (login, all list endpoints, customer detail and children, todo create and delete, signing link with public view). It checks cross-version visibility and second-tenant isolation, and finishes with a content hash of **every original row**, which must be unchanged.

**3b. Server rehearsal using the actual deployment procedure (G5)**, against the restored production copy `rehearsal_v12` from step 2. Production data never leaves the instance, and the live containers aren't touched.

1. **Build exactly what `deploy.yml` builds**, the same context and platform, but push it under a rehearsal tag, **never `:latest`**:
   ```bash
   docker buildx build --platform linux/arm64 -t <repo>:rehearsal-$(git rev-parse --short HEAD) --push ./backend
   ```
2. **Run it through the production compose definition.** The rehearsal service *extends* the real `backend` service, so it gets the same environment, secrets, storage settings and network. Only the image, the database name and a localhost-only port differ. On the instance, create `/home/ec2-user/app/docker-compose.rehearsal.yml`:
   ```yaml
   services:
     backend-rehearsal:
       extends: { file: docker-compose.yml, service: backend }
       image: <repo>:rehearsal-<sha>
       environment:
         DB_URL: jdbc:postgresql://postgres:5432/rehearsal_v12
       ports: ["127.0.0.1:18080:8080"]
       restart: "no"
   ```
   ```bash
   cd /home/ec2-user/app && sudo -u ec2-user ./fetch-env.sh          # same env generation as a deploy
   R="sudo docker compose -f docker-compose.yml -f docker-compose.rehearsal.yml"
   $R up -d --no-deps backend-rehearsal                               # --no-deps: never touches postgres/backend/frontend
   $R logs -f backend-rehearsal                                       # wait for "Started"; V12 + V13 must be applied
   ```
   **Never** run `$R up` without `--no-deps backend-rehearsal`, and never `$R pull`.
3. **Smoke-test it as the coach.** `--write` is fine because this is the copy. Set a known bcrypt hash on the copy only if you don't want to use the coach's real password:
   ```bash
   scripts/rehearsal/smoke.sh http://127.0.0.1:18080 <coach email> <password> --write --expect-customers <count from step 2>
   ```
4. **Rollback:** `$R rm -sf backend-rehearsal`, then change `image:` in the override to the **step 0 digest** (`<repo>@sha256:…`) and start it again with `$R up -d --no-deps backend-rehearsal`. Run `smoke.sh` again, and confirm the rows the new version created in step 3 are visible.
5. **Roll forward:** set `image:` back to the rehearsal tag, start it again, and run `smoke.sh` once more.
6. Against `rehearsal_v12`:
   - [ ] The count query equals step 2, plus only the rows the smoke tests created (each `--write` run creates and deletes a todo and adds one signature request), plus meetings the startup backfill may schedule.
   - [ ] The tenant check query returns `0` for every table. Before step 3c, `tenants` has exactly one row: tenant #1, named after the coach's business.
   - [ ] `select email, platform_admin from users order by created_at;` shows only the original coach with `true`.

**G5 is PASS** only if items 2 to 6 all succeed. Any boot failure, smoke failure, or unexpected count is **FAIL**. If the image or the restored copy isn't available, it's **BLOCKED**.

**3c. Real S3 smoke test from the rehearsal backend (G6)**, isolated test prefixes and test data only.

The rehearsal backend uses the production storage credentials, so it talks to the **real bucket**, and this is the first time the code runs against real S3. Isolation comes from the key layout: every object the new code writes goes under `tenants/<tenantId>/…`. The test creates **two throwaway test tenants in the rehearsal copy only** (never in production), so all test objects land under two fresh random prefixes, `tenants/<TA>/` and `tenants/<TB>/`. Real data lives only under `customers/` and `leads/` (the legacy keys) and would live under `tenants/00000000-0000-0000-0000-000000000001/`. The app's storage IAM user is scoped to this one bucket, so a separate test *bucket* would need an IAM change. The prefix approach needs none.

**Before starting, on an admin machine** (the instance role can't list the storage bucket), record the live bucket's size:

```bash
aws s3 ls s3://<storage bucket> --recursive --summarize | tail -2     # write down "Total Objects" and "Total Size" = BEFORE
```

Then run this on the instance, against the rehearsal backend from 3b (rolled forward to the new image):

```bash
set -u; B=http://127.0.0.1:18080/api/v1; J='Content-Type: application/json'; STAMP2=$(date +%s)
pass() { echo "PASS  $*"; }; fail() { echo "FAIL  $*"; FAILED=1; }; FAILED=0
login() { curl -sf -X POST $B/auth/login -H "$J" -d "{\"email\":\"$1\",\"password\":\"$2\"}" | jq -r .accessToken; }
ADM=$(login '<coach email>' '<password>')                    # the platform admin, on the COPY
for t in A B; do
  curl -sf -X POST $B/platform/tenants -H "$J" -H "Authorization: Bearer $ADM" \
    -d "{\"tenantName\":\"s3-smoke-$t-$STAMP2\",\"userName\":\"smoke\",\"email\":\"smoke-$t-$STAMP2@rehearsal.invalid\",\"password\":\"smoke-$t-$STAMP2-pw\"}" > /tmp/t$t.json
done
TA=$(jq -r .tenantId /tmp/tA.json); TB=$(jq -r .tenantId /tmp/tB.json)
A=$(login smoke-A-$STAMP2@rehearsal.invalid smoke-A-$STAMP2-pw); Bt=$(login smoke-B-$STAMP2@rehearsal.invalid smoke-B-$STAMP2-pw)
cust() { curl -sf -X POST $B/customers -H "$J" -H "Authorization: Bearer $1" -d '{"name":"S3 smoke","program":"P","price":1,"billingIntervalValue":1,"billingIntervalUnit":"month","startDate":"2026-01-01","source":"other","startWeight":80,"targetWeight":70}' | jq -r .id; }
CA=$(cust $A); CB=$(cust $Bt)
head -c 2048 /dev/urandom > /tmp/smoke.bin; SUM=$(sha256sum /tmp/smoke.bin | cut -d' ' -f1)

# 1. upload: the backend issues a presigned PUT; the client uploads directly to S3
UP=$(curl -sf -X POST $B/customers/$CA/photos/upload-url -H "$J" -H "Authorization: Bearer $A" -d '{"fileName":"smoke.bin","contentType":"image/jpeg"}')
KEY=$(echo "$UP" | jq -r .storageKey); URL=$(echo "$UP" | jq -r .uploadUrl)
case "$KEY" in "tenants/$TA/customers/$CA/photos/"*) pass "key is under the test tenant's prefix";; *) fail "unexpected key prefix";; esac
[ "$(curl -s -o /dev/null -w %{http_code} -X PUT -H 'Content-Type: image/jpeg' --data-binary @/tmp/smoke.bin "$URL")" = 200 ] && pass "presigned PUT upload" || fail "presigned PUT upload"
PID=$(curl -sf -X POST $B/customers/$CA/photos -H "$J" -H "Authorization: Bearer $A" -d "{\"storageKey\":\"$KEY\",\"type\":\"progress\",\"date\":\"2026-01-01\"}" | jq -r .id)
[ -n "$PID" ] && pass "confirm upload" || fail "confirm upload"

# 2. download + presigned URL behaviour
DL=$(curl -sf $B/customers/$CA/photos -H "Authorization: Bearer $A" | jq -r --arg id "$PID" '.[] | select(.id==$id) | .viewUrl')
[ "$(curl -sf "$DL" | sha256sum | cut -d' ' -f1)" = "$SUM" ] && pass "presigned GET returns identical bytes" || fail "download content"
echo "$DL" | grep -q 'X-Amz-Expires=600' && pass "presigned URL expires in 600 s" || fail "presigned expiry not 600 s"
[ "$(curl -s -o /dev/null -w %{http_code} "${DL%%\?*}")" = 403 ] && pass "unsigned direct object URL is denied (403)" || fail "unsigned URL not denied"
[ "$(curl -s -o /dev/null -w %{http_code} "$(echo "$DL" | sed -E 's/(X-Amz-Signature=[0-9a-f]+)/\1ff/')")" = 403 ] && pass "tampered signature is denied (403)" || fail "tampered signature accepted"

# 3. cross-tenant isolation (B against A's customer, photo and key)
[ "$(curl -s -o /dev/null -w %{http_code} $B/customers/$CA/photos -H "Authorization: Bearer $Bt")" = 404 ] && pass "B cannot list A's photos" || fail "B listed A's photos"
[ "$(curl -s -o /dev/null -w %{http_code} -X POST $B/customers/$CA/photos/upload-url -H "$J" -H "Authorization: Bearer $Bt" -d '{"fileName":"x","contentType":"image/jpeg"}')" = 404 ] && pass "B cannot get an upload URL for A's customer" || fail "B got upload URL for A"
[ "$(curl -s -o /dev/null -w %{http_code} -X POST $B/customers/$CB/photos -H "$J" -H "Authorization: Bearer $Bt" -d "{\"storageKey\":\"$KEY\",\"type\":\"progress\",\"date\":\"2026-01-01\"}")" = 400 ] && pass "B cannot attach A's storage key" || fail "B attached A's key"
[ "$(curl -s -o /dev/null -w %{http_code} -X DELETE $B/customers/$CA/photos/$PID -H "Authorization: Bearer $Bt")" = 404 ] && pass "B cannot delete A's photo" || fail "B deleted A's photo"
[ "$(curl -s -o /dev/null -w %{http_code} "$DL")" = 200 ] && pass "A's object still exists after B's attempts" || fail "A's object missing"

# 4. delete removes the object from S3
[ "$(curl -s -o /dev/null -w %{http_code} -X DELETE $B/customers/$CA/photos/$PID -H "Authorization: Bearer $A")" = 204 ] && pass "A deletes own photo" || fail "delete"
# the app's IAM user has no s3:ListBucket (by design), so S3 answers a missing key with 403, not 404
case "$(curl -s -o /dev/null -w %{http_code} "$DL")" in 403|404) pass "deleted object is gone from S3 (the URL that returned 200 now fails)";; *) fail "object still in S3 after delete";; esac

# 5. cleanup verification (from an admin machine: the instance role cannot list the storage bucket)
#    aws s3 ls s3://<storage bucket>/tenants/$TA/ --recursive  -> must print nothing
#    aws s3 ls s3://<storage bucket>/tenants/$TB/ --recursive  -> must print nothing
#    then re-run the "before" listing: Total Objects and Total Size must equal BEFORE
echo "TA=$TA TB=$TB   failures=$FAILED"
```

- **Cleanup:** the test deletes its only uploaded object through the app. An upload URL that was issued but never used creates no object. If the admin listing in step 5 shows anything under `tenants/$TA/` or `tenants/$TB/`, remove **only those prefixes** (`aws s3 rm --recursive s3://<storage bucket>/tenants/$TA/`, and the same for TB) and record **G6 FAIL**, because the app didn't clean up. **Never** run `aws s3 rm` on any other prefix.
- **G6 is PASS** only if every line prints PASS, `failures=0`, both test prefixes are empty, and the live bucket's object count and bytes equal `BEFORE`. If the rehearsal backend or the S3 credentials aren't available, it's **BLOCKED**.
- The two test tenants exist only in `rehearsal_v12` and disappear when it's dropped in 3d. **No tenant is ever created in production by this gate.**

**3d. Clean up the rehearsal:**

```bash
$R rm -sf backend-rehearsal && rm /home/ec2-user/app/docker-compose.rehearsal.yml
sudo docker compose exec -T postgres sh -c 'dropdb -U "$POSTGRES_USER" rehearsal_v12'
```

## 4. Deploy

**Only when the gate checklist shows G1 to G6 all PASS, with G1 to G4 re-run today.** Merge the PR to `main`. CI builds the image and runs `docker compose pull && up -d`. Flyway applies V12 and V13 on boot. If either fails, Postgres rolls the whole migration back and the backend won't start, so go to step 6.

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
