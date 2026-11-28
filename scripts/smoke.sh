#!/usr/bin/env bash
# End-to-end smoke test of the main workflow against a running deployment (local or live):
# sign up -> workspace -> invite -> template from starter + custom field -> preview -> publish ->
# issue (idempotent) -> PDF -> batch with an invalid row, corrected -> ZIP -> verify -> revoke ->
# isolation between workspaces.
#   ./scripts/smoke.sh http://localhost:8090
# Creates throwaway accounts (smoke-<random>@example.com). Needs bash, curl and python3.
set -euo pipefail
BASE=${1:-http://localhost:8090}
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
RUN=$(date +%s)$RANDOM
H=(-H "X-Requested-With: smoke" -H "Content-Type: application/json")
pass() { printf '  \033[32m✓\033[0m %s\n' "$1"; }
fail() { printf '  \033[31m✗ %s\033[0m\n' "$1"; exit 1; }
# req JAR METHOD PATH [BODY] [extra curl args...] -> body in $TMP/out, status in $CODE
req() {
  local jar=$1 method=$2 path=$3 body=${4:-}; shift 4 || shift $#
  local args=(-s -o "$TMP/out" -w '%{http_code}' -X "$method" -b "$TMP/$jar" -c "$TMP/$jar" "${H[@]}" "$@")
  [ -n "$body" ] && args+=(--data "$body")
  CODE=$(curl "${args[@]}" "$BASE$path")
}
# upload JAR PATH FILE [form fields...] -> multipart POST
upload() {
  local jar=$1 path=$2 file=$3; shift 3
  local args=(-s -o "$TMP/out" -w '%{http_code}' -b "$TMP/$jar" -c "$TMP/$jar" -H "X-Requested-With: smoke" -F "file=@$file;type=application/pdf")
  for f in "$@"; do args+=(--form-string "$f"); done
  CODE=$(curl "${args[@]}" "$BASE$path")
}
json() { python3 -c "import json,sys; d=json.load(open('$TMP/out')); print(eval(sys.argv[1]))" "$1"; }
expect() { [ "$CODE" = "$1" ] || { cat "$TMP/out"; echo; fail "$2 (HTTP $CODE, expected $1)"; }; pass "$2"; }

echo "Smoke test against $BASE"
CODE=$(curl -s -o "$TMP/out" -w '%{http_code}' "$BASE/actuator/health"); expect 200 "health"
CODE=$(curl -s -o "$TMP/out" -w '%{http_code}' "$BASE/login"); expect 200 "web app served"
grep -q '<div id="root">' "$TMP/out" || fail "index.html content"

req owner POST /api/auth/signup "{\"name\":\"Smoke Owner\",\"email\":\"smoke-$RUN@example.com\",\"password\":\"smoke-pass-123\"}"; expect 200 "owner signs up"
req owner POST /api/workspaces '{"name":"Smoke Test Academy"}'; expect 200 "creates workspace"; WS=$(json 'd["id"]')
req owner POST "/api/w/$WS/invitations" "{\"email\":\"smoke-ed-$RUN@example.com\",\"role\":\"EDITOR\"}"; expect 200 "invites an editor"
TOKEN=$(json 'd["link"].rsplit("/",1)[1]')
req editor POST /api/auth/signup "{\"name\":\"Smoke Editor\",\"email\":\"smoke-ed-$RUN@example.com\",\"password\":\"smoke-pass-123\",\"inviteToken\":\"$TOKEN\"}"
expect 200 "editor accepts the invitation"

req editor POST "/api/w/$WS/templates" '{"starter":"participation"}'; expect 200 "editor starts from a starter template"
python3 - "$TMP/out" > "$TMP/draft.json" <<'PY'
import json, sys
t = json.load(open(sys.argv[1]))
t["fields"].append({"key": "teamName", "label": "Team", "type": "text", "required": True, "disclose": True})
t["design"]["pages"][0]["blocks"].insert(5, {"id": "smk", "type": "paragraph", "props": {"text": "Team: {{teamName}}"}})
t["testData"]["teamName"] = "Smoke Signals"
print(json.dumps({k: t[k] for k in ("design", "fields", "testData", "revision")}))
PY
TID=$(json 'd["id"]')
req editor PUT "/api/w/$WS/templates/$TID" "$(cat "$TMP/draft.json")"; expect 200 "adds a custom field"
python3 -c "import json;d=json.load(open('$TMP/draft.json'));print(json.dumps({'design':d['design'],'fields':d['fields'],'values':d['testData']}))" > "$TMP/prev.json"
req editor POST "/api/w/$WS/templates/$TID/preview" "$(cat "$TMP/prev.json")"; expect 200 "previews HTML with sample data"
grep -q "Smoke Signals" "$TMP/out" && grep -q PREVIEW "$TMP/out" || fail "preview content"
req editor POST "/api/w/$WS/templates/$TID/preview?format=pdf" "$(cat "$TMP/prev.json")"; expect 200 "previews PDF"
head -c 5 "$TMP/out" | grep -q '%PDF-' || fail "preview is a PDF"
req editor POST "/api/w/$WS/templates/$TID/publish" '{"note":"smoke"}'; expect 200 "publishes v1"

KEY="smoke-$RUN"
BODY="{\"templateId\":$TID,\"values\":{\"recipientName\":\"Smoke Recipient\",\"eventName\":\"Smoke Fest\",\"eventDate\":\"2026-11-28\",\"teamName\":\"Blue\"}}"
req owner POST "/api/w/$WS/certificates" "$BODY" -H "Idempotency-Key: $KEY"; expect 201 "issues one certificate"
CID=$(json 'd["id"]'); NO=$(json 'd["certificateNo"]'); CODEV=$(json 'd["verifyUrl"].rsplit("/",1)[1]')
req owner POST "/api/w/$WS/certificates" "$BODY" -H "Idempotency-Key: $KEY"; expect 200 "retry returns the same certificate"
[ "$(json 'd["id"]')" = "$CID" ] || fail "idempotent replay id"
req owner GET "/api/w/$WS/certificates/$CID/pdf"; expect 200 "downloads the PDF ($NO)"
head -c 5 "$TMP/out" | grep -q '%PDF-' || fail "PDF bytes"
cp "$TMP/out" "$TMP/cert.pdf"

ROWS='[{"recipientName":"Ana","eventName":"Smoke Fest","eventDate":"2026-11-28","teamName":"A"},{"recipientName":"","eventName":"Smoke Fest","eventDate":"31-31-2026","teamName":"B"}]'
req owner POST "/api/w/$WS/batches/validate" "{\"templateId\":$TID,\"rows\":$ROWS}"; expect 200 "validates a batch"
[ "$(json 'd["invalid"]')" = "1" ] || fail "invalid row detected"
ROWS='[{"values":{"recipientName":"Ana","eventName":"Smoke Fest","eventDate":"2026-11-28","teamName":"A"}},{"values":{"recipientName":"Bo","eventName":"Smoke Fest","eventDate":"2026-11-29","teamName":"B"}}]'
req owner POST "/api/w/$WS/jobs" "{\"templateId\":$TID,\"rows\":$ROWS}" -H "Idempotency-Key: job-$RUN"; expect 202 "queues the corrected batch"
JID=$(json 'd["id"]')
for i in $(seq 1 60); do req owner GET "/api/w/$WS/jobs/$JID"; S=$(json 'd["status"]'); [[ $S == COMPLETED* ]] && break; sleep 1; done
[ "$S" = "COMPLETED" ] || fail "batch finished ($S)"; pass "batch completed"
req owner GET "/api/w/$WS/jobs/$JID/zip"; expect 200 "downloads the batch ZIP"
head -c 2 "$TMP/out" | grep -q 'PK' || fail "zip bytes"

CODE=$(curl -s -o "$TMP/out" -w '%{http_code}' "$BASE/api/public/verify/$CODEV"); expect 200 "public verification"
[ "$(json 'd["status"]')" = "ISSUED" ] || fail "status ISSUED"
req owner POST "/api/w/$WS/certificates/$CID/revoke" '{"reason":"smoke test"}'; expect 200 "revokes with a reason"
CODE=$(curl -s -o "$TMP/out" -w '%{http_code}' "$BASE/api/public/verify/$CODEV"); [ "$(json 'd["status"]')" = "REVOKED" ] || fail "revoked status"; pass "verification shows revoked"

# First-release features: expiry, e-mail delivery, approval, exports.
BODY="{\"templateId\":$TID,\"values\":{\"recipientName\":\"Cy Expiry\",\"eventName\":\"Smoke Fest\",\"eventDate\":\"2026-11-28\",\"teamName\":\"C\"},\"validityMonths\":12}"
req owner POST "/api/w/$WS/certificates" "$BODY" -H "Idempotency-Key: exp-$RUN"; expect 201 "issues a certificate valid for 12 months"
EID=$(json 'd["id"]'); [ "$(json 'd.get("expiresOn","")')" != "" ] || fail "expiry date set"
req owner GET "/api/w/$WS/certificates?expiringWithinDays=400"; expect 200 "lists renewals due"
[ "$(json 'd["total"]')" -ge 1 ] || fail "renewal listed"
req owner POST "/api/w/$WS/certificates/$EID/send" '{"email":"smoke-recipient@example.com"}'; expect 200 "queues a certificate e-mail"
for i in $(seq 1 30); do req owner GET "/api/w/$WS/certificates/$EID/deliveries"; S=$(json 'd[0]["status"]'); [[ $S == SENT || $S == LOGGED || $S == FAILED ]] && break; sleep 1; done
[[ $S == SENT || $S == LOGGED ]] || { cat "$TMP/out"; fail "e-mail delivered ($S)"; }; pass "e-mail delivery recorded ($S)"
req owner GET "/api/w/$WS/certificates/export.csv?templateId=$TID"; expect 200 "exports certificates as CSV"
head -c 400 "$TMP/out" | grep -q "Certificate number" || fail "CSV header"
req owner GET "/api/w/$WS/audit/export.csv"; expect 200 "exports the activity log"
req owner PUT "/api/w/$WS/settings" '{"approval":{"requireForBatches":true}}'; expect 200 "turns on batch approval"
ROWS='[{"values":{"recipientName":"Di","eventName":"Smoke Fest","eventDate":"2026-11-28","teamName":"D"}}]'
req owner POST "/api/w/$WS/jobs" "{\"templateId\":$TID,\"rows\":$ROWS}" -H "Idempotency-Key: appr-$RUN"; expect 202 "batch waits for approval"
AJID=$(json 'd["id"]'); [ "$(json 'd["status"]')" = "PENDING_APPROVAL" ] || fail "pending approval"
req owner POST "/api/w/$WS/jobs/$AJID/approve" '{}'; expect 403 "submitter cannot approve own batch"
req editor POST "/api/w/$WS/jobs/$AJID/approve" '{}'; expect 403 "editor cannot approve"
req owner POST "/api/w/$WS/jobs/$AJID/reject" '{"note":"smoke test"}'; expect 200 "rejects the batch"
req owner PUT "/api/w/$WS/settings" '{"approval":{"requireForBatches":false}}'; expect 200 "turns off batch approval"

# Document workspace: library, PDF tools, share links, brochures.
upload owner "/api/w/$WS/documents" "$TMP/cert.pdf" "title=Smoke reference" "category=reference" "tags=smoke"; expect 200 "uploads a PDF to the library"
DOCID=$(json 'd["id"]'); SHA=$(json 'd["sha256"]')
req owner POST "/api/w/$WS/documents/$DOCID/approve"; expect 200 "approves it"
req owner GET "/api/w/$WS/library?q=smoke%20reference"; expect 200 "finds it in the library"
[ "$(json 'len(d["items"])')" = "1" ] || fail "library hit"
req owner GET "/api/w/$WS/documents/$DOCID/pages/1.png"; expect 200 "renders a page preview"
req owner POST "/api/w/$WS/documents/$DOCID/transform" '{"pages":[{"page":1,"rotate":90}],"watermark":{"text":"COPY"},"save":true}'; expect 200 "saves an edited copy"
[ "$(json 'd["source"]["id"]')" = "$DOCID" ] || fail "copy links to its source"
req owner GET "/api/w/$WS/documents/$DOCID"; [ "$(json 'd["sha256"]')" = "$SHA" ] || fail "source unchanged"; pass "source kept unchanged"
printf 'not a pdf' > "$TMP/bad.pdf"
upload owner "/api/w/$WS/documents" "$TMP/bad.pdf"; expect 422 "refuses a non-PDF upload"
req owner POST "/api/w/$WS/shares" "{\"targetType\":\"DOCUMENT\",\"targetId\":$DOCID,\"expiresInDays\":1}"; expect 200 "creates a share link"
SLINK=$(json 'd["url"].split("/s/")[1]'); SID=$(json 'd["id"]')
CODE=$(curl -s -o "$TMP/out" -w '%{http_code}' "$BASE/api/public/share/$SLINK/file"); expect 200 "recipient downloads through the link"
head -c 5 "$TMP/out" | grep -q '%PDF-' || fail "shared PDF bytes"
req owner POST "/api/w/$WS/shares/$SID/revoke"; expect 200 "withdraws the link"
CODE=$(curl -s -o "$TMP/out" -w '%{http_code}' "$BASE/api/public/share/$SLINK/file"); expect 410 "withdrawn link is refused"
req owner POST "/api/w/$WS/templates" '{"starter":"brochure-flyer","name":"Smoke flyer"}'; expect 200 "creates a brochure"
BID=$(json 'd["id"]')
req owner POST "/api/w/$WS/templates/$BID/publish" '{}'; expect 200 "publishes the brochure"
req owner POST "/api/w/$WS/templates/$BID/export" '{}'; expect 200 "exports the brochure to the library"
EXPID=$(json 'd["id"]')
req owner POST "/api/w/$WS/documents/$EXPID/send" '{"email":"smoke-recipient@example.com","expiresInDays":7}'; expect 200 "shares the brochure by e-mail"

req other POST /api/auth/signup "{\"name\":\"Other\",\"email\":\"smoke-other-$RUN@example.com\",\"password\":\"smoke-pass-123\"}"; expect 200 "second account"
req other GET "/api/w/$WS/certificates/$CID/pdf"; expect 404 "other workspace cannot read the PDF"
req other GET "/api/w/$WS/templates"; expect 404 "other workspace cannot list templates"
req other GET "/api/w/$WS/documents/$DOCID/file"; expect 404 "other workspace cannot read library files"
req other GET "/api/w/$WS/library"; expect 404 "other workspace cannot list the library"
echo "All smoke checks passed."
