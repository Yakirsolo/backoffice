#!/usr/bin/env bash
# End-to-end deployment rehearsal for multi-tenancy (V12 + V13), on a COPY of a database that is
# still at the production schema (V11). The source database is never modified.
#
#   scripts/rehearsal/rehearse-local.sh [SOURCE_DB]      (default: backoffice_dev)
#
#   1. clone SOURCE_DB -> throwaway rehearsal DB; snapshot every original row
#   2. NEW app (this branch): boots, migrates V12+V13, smoke tests (read + write)
#   3. ROLLBACK: OLD app (origin/main) on the migrated DB: boots, smoke tests, sees new-app data
#   4. ROLL FORWARD: NEW app again: sees old-app data; second tenant is fully isolated
#   5. every original row is still present and unchanged (except the new tenant columns)
#
# Requires local Postgres, Java 17, jq, htpasswd. Set KEEP_DB=1 to keep the rehearsal DB.
set -euo pipefail

SRC=${1:-backoffice_dev}
RDB="rehearsal_mt_$(date +%s)"
PORT=${PORT:-18080}
BASE="http://localhost:$PORT"
ROOT=$(git rev-parse --show-toplevel)
WORK=$(mktemp -d)
PASS="rehearsalPass123!"
APP_PID=""
TENANT_ONE=00000000-0000-0000-0000-000000000001
SMOKE="$ROOT/scripts/rehearsal/smoke.sh"
TABLES="users customers progress_measurements photos documents payments meetings timeline_events todos expenses signature_requests"

log() { printf '\n=== %s\n' "$*"; }
die() { echo "REHEARSAL FAIL: $*" >&2; exit 1; }
sql() { psql -X -q -At -v ON_ERROR_STOP=1 -d "$RDB" -c "$1"; }

stop_app() {
  if [ -n "$APP_PID" ] && kill -0 "$APP_PID" 2>/dev/null; then
    kill "$APP_PID"; wait "$APP_PID" 2>/dev/null || true
  fi
  APP_PID=""
}
cleanup() {
  stop_app
  git -C "$ROOT" worktree remove --force "$WORK/old" 2>/dev/null || true
  [ "${KEEP_DB:-0}" = 1 ] || dropdb --if-exists "$RDB" 2>/dev/null || true
  rm -rf "$WORK"
}
trap cleanup EXIT

start_app() { # start_app JAR LABEL
  stop_app
  DB_URL="jdbc:postgresql://localhost:5432/$RDB" PORT=$PORT ADMIN_EMAIL=unused@rehearsal.local ADMIN_PASSWORD=unused \
    java -jar "$1" > "$WORK/$2.log" 2>&1 &
  APP_PID=$!
  for _ in $(seq 1 90); do
    if curl -sf "$BASE/actuator/health" > /dev/null 2>&1; then echo "  $2 app is up"; return; fi
    kill -0 "$APP_PID" 2>/dev/null || { tail -40 "$WORK/$2.log"; die "$2 app exited during startup"; }
    sleep 2
  done
  tail -40 "$WORK/$2.log"; die "$2 app did not become healthy"
}

login_token() { # login_token EMAIL PASSWORD
  curl -sf -X POST "$BASE/api/v1/auth/login" -H 'Content-Type: application/json' \
    --data "{\"email\":\"$1\",\"password\":\"$2\"}" | jq -r .accessToken
}
api() { # api TOKEN METHOD PATH [BODY] -> body; status in $WORK/status
  curl -sS -o "$WORK/body" -w '%{http_code}' -X "$2" -H "Authorization: Bearer $1" -H 'Content-Type: application/json' \
    ${4:+--data "$4"} "$BASE/api/v1$3" > "$WORK/status"
  cat "$WORK/body"
}

# ---------------------------------------------------------------------------------------------
log "1. Clone $SRC -> $RDB"
SRC_VERSION=$(psql -X -At -d "$SRC" -c "select version from flyway_schema_history where success order by installed_rank desc limit 1")
[ "$SRC_VERSION" = 11 ] || die "$SRC is at schema V$SRC_VERSION; the rehearsal needs a production-schema (V11) database"
createdb -T "$SRC" "$RDB" || die "could not clone $SRC (close other connections to it, e.g. a running dev server)"

COACH=$(sql "select email from users order by created_at limit 1")
[ -n "$COACH" ] || die "$SRC has no users"
HASH=$(htpasswd -bnBC 10 "" "$PASS" | tr -d ':\n')
sql "update users set password_hash = '$HASH' where email = '$COACH'"   # rehearsal copy only
echo "  acting as the original coach: $COACH"

# Remember every original row's id, and fingerprint its content.
sql "create table _rehearsal_original (tbl text, id uuid)"
for t in $TABLES; do sql "insert into _rehearsal_original select '$t', id from $t"; done
fingerprint() {
  for t in $TABLES; do
    sql "select '$t', count(*), md5(coalesce(string_agg((to_jsonb(x) - 'tenant_id' - 'platform_admin')::text, '|' order by x.id), ''))
         from $t x where x.id in (select id from _rehearsal_original where tbl = '$t')"
  done
}
fingerprint > "$WORK/before.txt"
CUSTOMERS=$(sql "select count(*) from customers")
echo "  $(wc -l < "$WORK/before.txt" | tr -d ' ') tables snapshotted, $CUSTOMERS customers"

log "Build NEW (this branch) and OLD (origin/main) jars"
(cd "$ROOT/backend" && ./mvnw -q -DskipTests package) && cp "$ROOT"/backend/target/backend-0.0.1-SNAPSHOT.jar "$WORK/new.jar"
git -C "$ROOT" fetch -q origin main
git -C "$ROOT" worktree add -q --detach "$WORK/old" origin/main
(cd "$WORK/old/backend" && ./mvnw -q -DskipTests package) && cp "$WORK"/old/backend/target/backend-0.0.1-SNAPSHOT.jar "$WORK/old.jar"
echo "  OLD = $(git -C "$WORK/old" log --oneline -1)"

# ---------------------------------------------------------------------------------------------
log "2. NEW app: migrate + smoke"
start_app "$WORK/new.jar" new
[ "$(sql "select string_agg(version, ',' order by installed_rank) from flyway_schema_history where version in ('12','13') and success")" = "12,13" ] \
  || die "V12/V13 not recorded as applied"
for t in $TABLES; do
  [ "$(sql "select count(*) from $t where tenant_id <> '$TENANT_ONE'")" = 0 ] || die "$t has rows outside tenant #1"
done
echo "  V12+V13 applied; every row in tenant #1"
[ "$(sql "select platform_admin from users where email = '$COACH'")" = t ] || die "original coach is not platform admin"
"$SMOKE" "$BASE" "$COACH" "$PASS" --write --expect-customers "$CUSTOMERS"
TOKEN=$(login_token "$COACH" "$PASS")
api "$TOKEN" POST /todos '{"text":"rehearsal: written by NEW app"}' > /dev/null

# ---------------------------------------------------------------------------------------------
log "3. ROLLBACK: OLD app on the migrated schema"
stop_app
start_app "$WORK/old.jar" old
"$SMOKE" "$BASE" "$COACH" "$PASS" --write --expect-customers "$CUSTOMERS"
TOKEN=$(login_token "$COACH" "$PASS")
api "$TOKEN" GET /todos | jq -e 'map(.text) | index("rehearsal: written by NEW app")' > /dev/null \
  || die "OLD app cannot see data written by the NEW app"
echo "  OLD app sees the NEW app's data"
api "$TOKEN" POST /todos '{"text":"rehearsal: written by OLD app"}' > /dev/null
[ "$(sql "select tenant_id from todos where text = 'rehearsal: written by OLD app'")" = "$TENANT_ONE" ] \
  || die "row written by OLD app did not land in tenant #1"
echo "  OLD app's writes land in tenant #1 (column default)"

# ---------------------------------------------------------------------------------------------
log "4. ROLL FORWARD: NEW app again + second-tenant isolation"
stop_app
start_app "$WORK/new.jar" new2
"$SMOKE" "$BASE" "$COACH" "$PASS" --expect-customers "$CUSTOMERS"
TOKEN=$(login_token "$COACH" "$PASS")
api "$TOKEN" GET /todos | jq -e 'map(.text) | index("rehearsal: written by OLD app")' > /dev/null \
  || die "NEW app cannot see data written by the OLD app"
echo "  NEW app sees the OLD app's data"

COACH2="rehearsal-coach2-$(date +%s)@rehearsal.local"
api "$TOKEN" POST /platform/tenants "{\"tenantName\":\"Rehearsal Coach 2\",\"userName\":\"Coach 2\",\"email\":\"$COACH2\",\"password\":\"$PASS\"}" > /dev/null
[ "$(cat "$WORK/status")" = 201 ] || die "platform tenant creation -> $(cat "$WORK/status")"
"$SMOKE" "$BASE" "$COACH2" "$PASS" --write --expect-customers 0
TOKEN2=$(login_token "$COACH2" "$PASS")
FIRST_CUSTOMER=$(sql "select id from customers where tenant_id = '$TENANT_ONE' order by created_at limit 1")
if [ -n "$FIRST_CUSTOMER" ]; then
  api "$TOKEN2" GET "/customers/$FIRST_CUSTOMER" > /dev/null
  [ "$(cat "$WORK/status")" = 404 ] || die "coach 2 can read coach 1's customer ($(cat "$WORK/status"))"
  api "$TOKEN2" GET "/customers/$FIRST_CUSTOMER/payments" > /dev/null
  [ "$(cat "$WORK/status")" = 404 ] || die "coach 2 can list coach 1's payments ($(cat "$WORK/status"))"
fi
api "$TOKEN2" GET /agreements/unlinked > /dev/null
[ "$(cat "$WORK/status")" = 404 ] || die "coach 2 can reach the LEGACY agreement feature ($(cat "$WORK/status"))"
for path in /payments /meetings /expenses /todos; do
  [ "$(api "$TOKEN2" GET "$path" | jq 'map(select(.id)) | length')" -le 1 ] || die "coach 2 sees foreign rows on $path"
done
api "$TOKEN" GET /customers | jq -e "length == $CUSTOMERS" > /dev/null || die "coach 1 lost customers after coach 2 was created"
echo "  coach 2 sees only their own (empty) workspace; coach 1 unaffected"
stop_app

# ---------------------------------------------------------------------------------------------
log "5. No data loss: every original row present and unchanged"
fingerprint > "$WORK/after.txt"
if ! diff -u "$WORK/before.txt" "$WORK/after.txt"; then
  die "original rows changed (diff above: table|count|content-hash)"
fi
echo "  all $(awk -F'|' '{s+=$2} END {print s}' "$WORK/before.txt") original rows identical (ignoring the new tenant_id/platform_admin columns)"

log "REHEARSAL PASSED"
