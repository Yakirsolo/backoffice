#!/usr/bin/env bash
# Critical-workflow smoke test against a running backend.
#
#   scripts/rehearsal/smoke.sh BASE_URL EMAIL PASSWORD [--write] [--expect-customers N]
#
# Default is READ-ONLY (safe against production after a deploy). --write also creates and
# deletes a todo and opens a signing link (leaves one pending signature request) - rehearsal only.
# Exits non-zero on the first failed check.
set -euo pipefail

BASE=${1:?BASE_URL}; EMAIL=${2:?EMAIL}; PASSWORD=${3:?PASSWORD}; shift 3
WRITE=0; EXPECT_CUSTOMERS=""
while [ $# -gt 0 ]; do
  case "$1" in
    --write) WRITE=1 ;;
    --expect-customers) EXPECT_CUSTOMERS=$2; shift ;;
    *) echo "unknown option $1" >&2; exit 2 ;;
  esac
  shift
done

API="$BASE/api/v1"
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
fail() { echo "SMOKE FAIL: $*" >&2; exit 1; }
ok() { echo "  ok  $*"; }

# call METHOD PATH [JSON_BODY] -> body on stdout, HTTP status in $TMP/status
call() {
  local method=$1 path=$2 body=${3:-} auth=()
  [ -n "${TOKEN:-}" ] && auth=(-H "Authorization: Bearer $TOKEN")
  if [ -n "$body" ]; then
    curl -sS -o "$TMP/body" -w '%{http_code}' -X "$method" ${auth[@]+"${auth[@]}"} -H 'Content-Type: application/json' \
      -b "$TMP/cookies" -c "$TMP/cookies" --data "$body" "$API$path" > "$TMP/status"
  else
    curl -sS -o "$TMP/body" -w '%{http_code}' -X "$method" ${auth[@]+"${auth[@]}"} \
      -b "$TMP/cookies" -c "$TMP/cookies" "$API$path" > "$TMP/status"
  fi
  cat "$TMP/body"
}
status() { cat "$TMP/status"; }
expect() { # expect CODE METHOD PATH [BODY]
  local want=$1; shift
  call "$@" > /dev/null
  [ "$(status)" = "$want" ] || fail "$1 $2 -> $(status), expected $want: $(head -c 300 "$TMP/body")"
  ok "$1 $2 -> $want"
}

echo "smoke: $BASE as $EMAIL ($([ $WRITE = 1 ] && echo write || echo read-only))"

LOGIN=$(call POST /auth/login "{\"email\":\"$EMAIL\",\"password\":\"$PASSWORD\"}")
TOKEN=$(echo "$LOGIN" | jq -r '.accessToken // empty')
[ "$(status)" = 200 ] && [ -n "$TOKEN" ] || fail "login -> $(status)"
# LEGACY agreements exist only for tenant #1; an older backend without the flag offers them to everyone.
LEGACY=$(echo "$LOGIN" | jq -r 'if (.user | has("legacyAgreements")) then .user.legacyAgreements else true end')
ok "login (legacy agreements: $LEGACY)"

case "$BASE" in https://*)  # the refresh cookie is Secure, so it only travels over HTTPS
  TOKEN=""
  NEW=$(call POST /auth/refresh | jq -r '.accessToken // empty')
  [ "$(status)" = 200 ] && [ -n "$NEW" ] || fail "refresh -> $(status)"
  TOKEN=$NEW; ok "refresh (session survives reload)";;
esac

expect 200 GET /me
CUSTOMERS=$(call GET /customers); [ "$(status)" = 200 ] || fail "GET /customers -> $(status)"
COUNT=$(echo "$CUSTOMERS" | jq 'length')
ok "GET /customers -> $COUNT customers"
if [ -n "$EXPECT_CUSTOMERS" ] && [ "$COUNT" != "$EXPECT_CUSTOMERS" ]; then
  fail "expected $EXPECT_CUSTOMERS customers, got $COUNT"
fi

for path in /payments /meetings /dashboard /expenses /todos; do
  expect 200 GET "$path"
done
if [ "$LEGACY" = true ]; then
  expect 200 GET /agreements/unlinked
else
  expect 404 GET /agreements/unlinked   # LEGACY guard: agreements are tenant #1 only
fi

if [ "$COUNT" -gt 0 ]; then
  CID=$(echo "$CUSTOMERS" | jq -r '.[0].id')
  expect 200 GET "/customers/$CID"
  for child in payments meetings measurements timeline; do
    expect 200 GET "/customers/$CID/$child"
  done
  for child in photos documents; do  # list endpoints presign download URLs; 503 = storage not configured (local)
    call GET "/customers/$CID/$child" > /dev/null
    case "$(status)" in
      200) ok "GET /customers/$CID/$child -> 200" ;;
      503) echo "  skip GET /customers/$CID/$child -> 503 (storage not configured here)" ;;
      *) fail "GET /customers/$CID/$child -> $(status)" ;;
    esac
  done
fi

if [ $WRITE = 1 ]; then
  TODO=$(call POST /todos '{"text":"smoke test"}' | jq -r '.id // empty')
  [ -n "$TODO" ] || fail "POST /todos -> $(status)"
  ok "POST /todos"
  expect 204 DELETE "/todos/$TODO"
  if [ "$LEGACY" = true ]; then
  SIGN=$(call POST /agreements/signature-requests \
    '{"customerName":"Smoke","customerIdNumber":"1","customerAddress":"a","program":"P","agreementDate":"2026-01-01"}' | jq -r '.token // empty')
  [ -n "$SIGN" ] || fail "POST /agreements/signature-requests -> $(status)"
  ok "POST /agreements/signature-requests"
  TOKEN=""; expect 200 GET "/public/sign/$SIGN"   # signer is not logged in
  else
    expect 404 POST /agreements/signature-requests '{"customerName":"Smoke","customerIdNumber":"1","customerAddress":"a","program":"P","agreementDate":"2026-01-01"}'
  fi
fi

echo "SMOKE OK"
