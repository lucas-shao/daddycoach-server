#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
HEALTHCHECK="$SCRIPT_DIR/healthcheck.sh"

fail() {
  echo "FAIL: $*" >&2
  exit 1
}

pass() {
  echo "PASS: $*"
}

[[ -f "$HEALTHCHECK" ]] || fail "missing healthcheck.sh"
bash -n "$HEALTHCHECK" || fail "syntax error in healthcheck.sh"
bash -n "$SCRIPT_DIR/test-healthcheck.sh" || fail "syntax error in test-healthcheck.sh"
grep -q 'set -euo pipefail' "$HEALTHCHECK" || fail "healthcheck.sh must use set -euo pipefail"
if grep -Eq 'curl[^\n]*\|\|[[:space:]]*true' "$HEALTHCHECK"; then
  fail "healthcheck.sh must not swallow curl failures with || true"
fi
pass "healthcheck.sh exists and is syntax-clean"

WORKDIR="$(mktemp -d)"
HTTP_PID=""
TLS_PID=""
cleanup() {
  if [[ -n "${HTTP_PID}" ]]; then
    kill "$HTTP_PID" >/dev/null 2>&1 || true
    wait "$HTTP_PID" >/dev/null 2>&1 || true
  fi
  if [[ -n "${TLS_PID}" ]]; then
    kill "$TLS_PID" >/dev/null 2>&1 || true
    wait "$TLS_PID" >/dev/null 2>&1 || true
  fi
  rm -rf "$WORKDIR"
}
trap cleanup EXIT

CONFIG_FILE="$WORKDIR/mock-config.json"
WEBHOOK_LOG="$WORKDIR/webhook.log"
: > "$WEBHOOK_LOG"

write_config() {
  cat > "$CONFIG_FILE" <<EOF
$1
EOF
}

python3 - "$WORKDIR/mock_http.py" <<'PY'
from pathlib import Path
import sys
Path(sys.argv[1]).write_text(r'''#!/usr/bin/env python3
import json
import os
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse

CONFIG_FILE = os.environ["MOCK_CONFIG_FILE"]
WEBHOOK_LOG = os.environ["MOCK_WEBHOOK_LOG"]
PORT_FILE = os.environ["MOCK_PORT_FILE"]

def load_config():
    with open(CONFIG_FILE, "r", encoding="utf-8") as fh:
        return json.load(fh)

class Handler(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        return

    def _send(self, status, body, headers=None, content_type="text/html; charset=utf-8"):
        payload = body if isinstance(body, bytes) else body.encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(payload)))
        for key, value in (headers or {}).items():
            self.send_header(key, value)
        self.end_headers()
        self.wfile.write(payload)

    def do_GET(self):
        cfg = load_config()
        path = urlparse(self.path).path
        if path in ("/", "/home"):
            delay = float(cfg.get("home_delay", 0) or 0)
            if delay > 0:
                time.sleep(delay)
            self._send(int(cfg.get("home_status", 200)), cfg.get("home_body", "<html>daddycoach</html>"))
            return
        if path in ("/www", "/www/"):
            delay = float(cfg.get("www_delay", 0) or 0)
            if delay > 0:
                time.sleep(delay)
            status = int(cfg.get("www_status", 301))
            location = cfg.get("www_location", "https://daddycoach.me/")
            headers = {}
            if location is not None:
                headers["Location"] = location
            self._send(status, cfg.get("www_body", ""), headers, "text/plain; charset=utf-8")
            return
        if path in ("/health", "/api/v1/health"):
            delay = float(cfg.get("health_delay", 0) or 0)
            if delay > 0:
                time.sleep(delay)
            body = cfg.get("health_body", {"code": "OK", "data": {"status": "UP", "db": "UP"}})
            if not isinstance(body, str):
                body = json.dumps(body)
            self._send(int(cfg.get("health_status", 200)), body, content_type="application/json")
            return
        self._send(404, "not found", content_type="text/plain; charset=utf-8")

    def do_POST(self):
        cfg = load_config()
        path = urlparse(self.path).path
        length = int(self.headers.get("Content-Length", "0") or 0)
        raw = self.rfile.read(length) if length else b""
        if path != "/webhook":
            self._send(404, "not found", content_type="text/plain; charset=utf-8")
            return
        record = {
            "path": path,
            "authorization": self.headers.get("Authorization"),
            "content_type": self.headers.get("Content-Type"),
            "body": raw.decode("utf-8", errors="replace"),
        }
        with open(WEBHOOK_LOG, "a", encoding="utf-8") as fh:
            fh.write(json.dumps(record, ensure_ascii=False) + "\n")
        status = int(cfg.get("webhook_status", 200))
        self._send(status, cfg.get("webhook_body", '{"ok":true}'), content_type="application/json")

def main():
    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    with open(PORT_FILE, "w", encoding="utf-8") as fh:
        fh.write(str(server.server_address[1]))
    server.serve_forever()

if __name__ == "__main__":
    main()
''', encoding="utf-8")
PY

write_config '{
  "home_status": 200,
  "home_body": "<html>daddycoach home</html>",
  "www_status": 301,
  "www_location": "https://daddycoach.me/",
  "health_status": 200,
  "health_body": {"code":"OK","data":{"status":"UP","db":"UP"}},
  "webhook_status": 200
}'

MOCK_CONFIG_FILE="$CONFIG_FILE" MOCK_WEBHOOK_LOG="$WEBHOOK_LOG" MOCK_PORT_FILE="$WORKDIR/http.port" \
  python3 "$WORKDIR/mock_http.py" >"$WORKDIR/http.out" 2>"$WORKDIR/http.err" &
HTTP_PID=$!

for _ in $(seq 1 50); do
  [[ -s "$WORKDIR/http.port" ]] && break
  sleep 0.1
done
[[ -s "$WORKDIR/http.port" ]] || fail "mock HTTP server did not start"
HTTP_PORT="$(cat "$WORKDIR/http.port")"
HTTP_BASE="http://127.0.0.1:${HTTP_PORT}"

issue_cert() {
  local days="$1"
  local cert="$2"
  local key="$3"
  openssl req -x509 -newkey rsa:2048 -sha256 -nodes \
    -keyout "$key" -out "$cert" -days "$days" \
    -subj "/CN=localhost" >/dev/null 2>&1
}

start_tls() {
  local cert="$1"
  local key="$2"
  if [[ -n "${TLS_PID}" ]]; then
    kill "$TLS_PID" >/dev/null 2>&1 || true
    wait "$TLS_PID" >/dev/null 2>&1 || true
    TLS_PID=""
  fi
  local port
  port="$(python3 - <<'PY'
import socket
s = socket.socket()
s.bind(("127.0.0.1", 0))
print(s.getsockname()[1])
s.close()
PY
)"
  openssl s_server -accept "127.0.0.1:${port}" -cert "$cert" -key "$key" -quiet \
    >"$WORKDIR/tls.out" 2>"$WORKDIR/tls.err" &
  TLS_PID=$!
  local ready=0
  for _ in $(seq 1 50); do
    if echo | openssl s_client -connect "127.0.0.1:${port}" -servername localhost 2>/dev/null | openssl x509 -noout >/dev/null 2>&1; then
      ready=1
      break
    fi
    sleep 0.1
  done
  [[ "$ready" -eq 1 ]] || fail "mock TLS server did not start on port ${port}"
  TLS_PORT="$port"
}

issue_cert 40 "$WORKDIR/ok.crt" "$WORKDIR/ok.key"
issue_cert 7 "$WORKDIR/short.crt" "$WORKDIR/short.key"
start_tls "$WORKDIR/ok.crt" "$WORKDIR/ok.key"

run_healthcheck() {
  local out="$1"
  local err="$2"
  shift 2
  set +e
  env -u ALERT_WEBHOOK_URL -u ALERT_WEBHOOK_SECRET \
    HEALTHCHECK_HOME_URL="${HTTP_BASE}/home" \
    HEALTHCHECK_WWW_URL="${HTTP_BASE}/www" \
    HEALTHCHECK_HEALTH_URL="${HTTP_BASE}/health" \
    HEALTHCHECK_TLS_HOST="127.0.0.1" \
    HEALTHCHECK_TLS_PORT="$TLS_PORT" \
    HEALTHCHECK_TLS_SERVERNAME="localhost" \
    HEALTHCHECK_TIMEOUT_SECONDS=5 \
    HEALTHCHECK_SLOW_SECONDS=5 \
    HEALTHCHECK_TLS_MIN_DAYS=15 \
    HEALTHCHECK_RUN_URL="https://github.com/lucas-shao/daddycoach-server/actions/runs/123456" \
    "$@" \
    bash "$HEALTHCHECK" >"$out" 2>"$err"
  local rc=$?
  # Leave errexit off; the caller records rc. `set -e` plus `return 1` would abort the suite.
  return "$rc"
}

webhook_count() {
  if [[ ! -s "$WEBHOOK_LOG" ]]; then
    echo 0
    return 0
  fi
  wc -l < "$WEBHOOK_LOG" | tr -d ' '
}

# 1. Healthy path: no webhook, exit 0, secrets not required.
: > "$WEBHOOK_LOG"
write_config '{
  "home_status": 200,
  "home_body": "<html>daddycoach home</html>",
  "www_status": 301,
  "www_location": "https://daddycoach.me/",
  "health_status": 200,
  "health_body": {"code":"OK","data":{"status":"UP","db":"UP"}},
  "webhook_status": 200
}'
set +e
run_healthcheck "$WORKDIR/ok.out" "$WORKDIR/ok.err"
ok_rc=$?
set -e
[[ "$ok_rc" -eq 0 ]] || fail "healthy checks should exit 0, got ${ok_rc}: $(cat "$WORKDIR/ok.err")"
[[ "$(webhook_count)" == "0" ]] || fail "healthy checks must not POST the webhook"
grep -q "All production health checks passed" "$WORKDIR/ok.out" || fail "healthy success message missing"

write_config '{
  "home_status": 200,
  "home_body": "<html>daddycoach home</html>",
  "www_status": 301,
  "www_location": "https://daddycoach.me",
  "health_status": 200,
  "health_body": {"code":"OK","data":{"status":"UP","db":"UP"}},
  "webhook_status": 200
}'
set +e
run_healthcheck "$WORKDIR/ok-noslash.out" "$WORKDIR/ok-noslash.err"
ok_noslash_rc=$?
set -e
[[ "$ok_noslash_rc" -eq 0 ]] || fail "www Location without trailing slash should pass, got ${ok_noslash_rc}: $(cat "$WORKDIR/ok-noslash.err")"
[[ "$(webhook_count)" == "0" ]] || fail "healthy www Location variant must not POST the webhook"
pass "healthy checks skip webhook and accept Location with or without trailing slash"

# 2. Combined fault injection collects every anomaly and posts one legal payload.
: > "$WEBHOOK_LOG"
start_tls "$WORKDIR/short.crt" "$WORKDIR/short.key"
write_config '{
  "home_status": 500,
  "home_body": "internal error",
  "home_delay": 1.2,
  "www_status": 302,
  "www_location": "https://example.invalid/",
  "health_status": 200,
  "health_delay": 1.2,
  "health_body": {"code":"OK","data":{"status":"UP","db":"DOWN"}},
  "webhook_status": 200
}'
set +e
run_healthcheck "$WORKDIR/fault.out" "$WORKDIR/fault.err" \
  HEALTHCHECK_SLOW_SECONDS=1 \
  ALERT_WEBHOOK_URL="${HTTP_BASE}/webhook" \
  ALERT_WEBHOOK_SECRET="test-webhook-secret"
fault_rc=$?
set -e
[[ "$fault_rc" -ne 0 ]] || fail "combined faults should exit non-zero"
[[ "$(webhook_count)" == "1" ]] || fail "combined faults should POST the webhook exactly once, got $(webhook_count)"
python3 - "$WEBHOOK_LOG" "$WORKDIR/fault.err" <<'PY'
import json, sys
log_path, err_path = sys.argv[1], sys.argv[2]
with open(log_path, "r", encoding="utf-8") as fh:
    record = json.loads(fh.readline())
if record.get("authorization") != "Bearer test-webhook-secret":
    raise SystemExit(f"missing or wrong Authorization header: {record.get('authorization')!r}")
content_type = record.get("content_type") or ""
if "application/json" not in content_type:
    raise SystemExit(f"missing JSON Content-Type: {content_type!r}")
payload = json.loads(record["body"])
for key in ("service", "repo", "checkedAt", "runUrl", "anomalies"):
    if key not in payload:
        raise SystemExit(f"payload missing {key}")
if payload["service"] != "daddycoach.me":
    raise SystemExit(f"unexpected service: {payload['service']!r}")
if payload["repo"] != "lucas-shao/daddycoach-server":
    raise SystemExit(f"unexpected repo: {payload['repo']!r}")
if payload["runUrl"] != "https://github.com/lucas-shao/daddycoach-server/actions/runs/123456":
    raise SystemExit(f"unexpected runUrl: {payload['runUrl']!r}")
checked = payload["checkedAt"]
if not (isinstance(checked, str) and checked.endswith("+08:00") and "T" in checked):
    raise SystemExit(f"checkedAt is not UTC+8 ISO-8601: {checked!r}")
anomalies = payload["anomalies"]
if not isinstance(anomalies, list) or not anomalies:
    raise SystemExit("anomalies must be a non-empty array")
for item in anomalies:
    for key in ("check", "target", "detail"):
        if key not in item or not item[key]:
            raise SystemExit(f"anomaly missing {key}: {item!r}")
checks = {item["check"] for item in anomalies}
needed = {"homepage", "homepage_slow", "www_redirect", "health", "health_slow", "tls"}
missing = needed - checks
if missing:
    raise SystemExit(f"combined faults missing checks {sorted(missing)}; got {sorted(checks)}; payload={payload}")
details = " ".join(item["detail"] for item in anomalies)
if "500" not in details:
    raise SystemExit("homepage HTTP 500 detail missing")
if "302" not in details and "301" not in details:
    raise SystemExit("www non-301 detail missing")
if "db" not in details.lower() and "DOWN" not in details:
    raise SystemExit("db != UP detail missing")
if "slow response" not in details:
    raise SystemExit("slow response detail missing")
if "15" not in details and "expires" not in details:
    raise SystemExit("TLS remaining-days detail missing")
err = open(err_path, encoding="utf-8").read()
if "test-webhook-secret" in err:
    raise SystemExit("webhook secret leaked to stderr")
print("payload-ok")
PY
grep -q "Alert webhook delivered" "$WORKDIR/fault.err" || fail "successful webhook delivery message missing"
if grep -q "test-webhook-secret" "$WORKDIR/fault.out" "$WORKDIR/fault.err"; then
  fail "webhook secret leaked to healthcheck output"
fi
pass "fault injection collects homepage/www/db/slow/TLS anomalies and posts one authorized JSON alert"

# 3. Missing webhook secret exits non-zero and does not swallow the error.
: > "$WEBHOOK_LOG"
start_tls "$WORKDIR/ok.crt" "$WORKDIR/ok.key"
write_config '{
  "home_status": 500,
  "home_body": "internal error",
  "www_status": 301,
  "www_location": "https://daddycoach.me/",
  "health_status": 200,
  "health_body": {"code":"OK","data":{"status":"UP","db":"UP"}},
  "webhook_status": 200
}'
set +e
run_healthcheck "$WORKDIR/missing-secret.out" "$WORKDIR/missing-secret.err" \
  ALERT_WEBHOOK_URL="${HTTP_BASE}/webhook"
missing_secret_rc=$?
set -e
[[ "$missing_secret_rc" -ne 0 ]] || fail "missing ALERT_WEBHOOK_SECRET should exit non-zero"
[[ "$(webhook_count)" == "0" ]] || fail "missing secret must not POST the webhook"
grep -q "ALERT_WEBHOOK_URL and/or ALERT_WEBHOOK_SECRET is missing" "$WORKDIR/missing-secret.err" \
  || fail "missing secret error message absent"

set +e
run_healthcheck "$WORKDIR/missing-url.out" "$WORKDIR/missing-url.err" \
  ALERT_WEBHOOK_SECRET="test-webhook-secret"
missing_url_rc=$?
set -e
[[ "$missing_url_rc" -ne 0 ]] || fail "missing ALERT_WEBHOOK_URL should exit non-zero"
grep -q "ALERT_WEBHOOK_URL and/or ALERT_WEBHOOK_SECRET is missing" "$WORKDIR/missing-url.err" \
  || fail "missing webhook URL error message absent"
pass "missing webhook URL or secret exits non-zero without sending"

# 4. Webhook HTTP 500 must fail and surface the error.
: > "$WEBHOOK_LOG"
write_config '{
  "home_status": 500,
  "home_body": "internal error",
  "www_status": 301,
  "www_location": "https://daddycoach.me/",
  "health_status": 200,
  "health_body": {"code":"OK","data":{"status":"UP","db":"UP"}},
  "webhook_status": 500,
  "webhook_body": "{\"error\":\"upstream failed\"}"
}'
set +e
run_healthcheck "$WORKDIR/webhook-500.out" "$WORKDIR/webhook-500.err" \
  ALERT_WEBHOOK_URL="${HTTP_BASE}/webhook" \
  ALERT_WEBHOOK_SECRET="test-webhook-secret"
webhook_500_rc=$?
set -e
[[ "$webhook_500_rc" -ne 0 ]] || fail "webhook HTTP 500 should exit non-zero"
[[ "$(webhook_count)" == "1" ]] || fail "webhook HTTP 500 case should still attempt the POST"
grep -q "Alert webhook request failed" "$WORKDIR/webhook-500.err" || fail "webhook failure message missing"
grep -q "upstream failed" "$WORKDIR/webhook-500.err" || fail "webhook failure body was swallowed"
if grep -q "test-webhook-secret" "$WORKDIR/webhook-500.out" "$WORKDIR/webhook-500.err"; then
  fail "webhook secret leaked during webhook failure"
fi
pass "webhook HTTP 500 exits non-zero and prints the failure"

# 5. Homepage 502/503 error page and empty body are anomalies.
: > "$WEBHOOK_LOG"
write_config '{
  "home_status": 200,
  "home_body": "<html><title>502 Bad Gateway</title><h1>502 Bad Gateway</h1></html>",
  "www_status": 301,
  "www_location": "https://daddycoach.me/",
  "health_status": 200,
  "health_body": {"code":"OK","data":{"status":"UP","db":"UP"}},
  "webhook_status": 200
}'
set +e
run_healthcheck "$WORKDIR/home-502.out" "$WORKDIR/home-502.err" \
  ALERT_WEBHOOK_URL="${HTTP_BASE}/webhook" \
  ALERT_WEBHOOK_SECRET="test-webhook-secret"
home_502_rc=$?
set -e
[[ "$home_502_rc" -ne 0 ]] || fail "homepage 502 error page should exit non-zero"
grep -q "502/503 error page" "$WORKDIR/home-502.err" || fail "502 error page was not detected"

write_config '{
  "home_status": 200,
  "home_body": "",
  "www_status": 301,
  "www_location": "https://daddycoach.me/",
  "health_status": 200,
  "health_body": {"code":"OK","data":{"status":"UP","db":"UP"}},
  "webhook_status": 200
}'
: > "$WEBHOOK_LOG"
set +e
run_healthcheck "$WORKDIR/home-empty.out" "$WORKDIR/home-empty.err" \
  ALERT_WEBHOOK_URL="${HTTP_BASE}/webhook" \
  ALERT_WEBHOOK_SECRET="test-webhook-secret"
home_empty_rc=$?
set -e
[[ "$home_empty_rc" -ne 0 ]] || fail "empty homepage should exit non-zero"
grep -q "response body is empty" "$WORKDIR/home-empty.err" || fail "empty homepage was not detected"
pass "homepage empty body and 502/503 error pages are anomalies"

# 6. Connection failure must still collect remaining checks instead of aborting.
: > "$WEBHOOK_LOG"
write_config '{
  "home_status": 200,
  "home_body": "<html>daddycoach home</html>",
  "www_status": 301,
  "www_location": "https://daddycoach.me/",
  "health_status": 200,
  "health_body": {"code":"OK","data":{"status":"UP","db":"UP"}},
  "webhook_status": 200
}'
set +e
run_healthcheck "$WORKDIR/conn.out" "$WORKDIR/conn.err" \
  HEALTHCHECK_HOME_URL="http://127.0.0.1:1/" \
  HEALTHCHECK_TIMEOUT_SECONDS=2 \
  ALERT_WEBHOOK_URL="${HTTP_BASE}/webhook" \
  ALERT_WEBHOOK_SECRET="test-webhook-secret"
conn_rc=$?
set -e
[[ "$conn_rc" -ne 0 ]] || fail "homepage connection failure should exit non-zero"
[[ "$(webhook_count)" == "1" ]] || fail "connection failure should still POST one webhook after remaining checks"
python3 - "$WEBHOOK_LOG" <<'PY'
import json, sys
with open(sys.argv[1], encoding="utf-8") as fh:
    payload = json.loads(json.loads(fh.readline())["body"])
checks = {item["check"] for item in payload["anomalies"]}
if "homepage" not in checks:
    raise SystemExit(f"connection failure missing homepage anomaly: {payload}")
if checks & {"www_redirect", "health", "tls"}:
    raise SystemExit(f"remaining checks should still pass after homepage connection failure: {payload}")
PY
pass "connection failure is recorded and remaining checks still run"

echo "All deploy/prod healthcheck regression tests passed."
