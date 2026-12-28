#!/usr/bin/env bash
set -euo pipefail

# Production availability probe for daddycoach.me.
# Override URLs / thresholds with HEALTHCHECK_* environment variables for tests.

HOME_URL="${HEALTHCHECK_HOME_URL:-https://daddycoach.me/}"
WWW_URL="${HEALTHCHECK_WWW_URL:-https://www.daddycoach.me/}"
HEALTH_URL="${HEALTHCHECK_HEALTH_URL:-https://daddycoach.me/api/v1/health}"
TLS_HOST="${HEALTHCHECK_TLS_HOST:-daddycoach.me}"
TLS_PORT="${HEALTHCHECK_TLS_PORT:-443}"
TLS_SERVERNAME="${HEALTHCHECK_TLS_SERVERNAME:-$TLS_HOST}"
REQUEST_TIMEOUT_SECONDS="${HEALTHCHECK_TIMEOUT_SECONDS:-10}"
SLOW_SECONDS="${HEALTHCHECK_SLOW_SECONDS:-5}"
TLS_MIN_DAYS="${HEALTHCHECK_TLS_MIN_DAYS:-15}"
WWW_EXPECTED_ORIGIN="${HEALTHCHECK_WWW_EXPECTED_ORIGIN:-https://daddycoach.me}"
SERVICE_NAME="${HEALTHCHECK_SERVICE:-daddycoach.me}"
REPO_NAME="${HEALTHCHECK_REPO:-lucas-shao/daddycoach-server}"

WORKDIR="$(mktemp -d)"
cleanup() {
  rm -rf "$WORKDIR"
}
trap cleanup EXIT

ANOMALY_FILE="$WORKDIR/anomalies.tsv"
: > "$ANOMALY_FILE"

require_command() {
  local name="$1"
  if ! command -v "$name" >/dev/null 2>&1; then
    echo "Required command is missing: $name" >&2
    exit 1
  fi
}

require_command curl
require_command openssl
require_command python3

add_anomaly() {
  local check="$1"
  local target="$2"
  local detail="$3"
  detail="${detail//$'\t'/ }"
  detail="${detail//$'\n'/ }"
  detail="${detail//$'\r'/ }"
  printf '%s\t%s\t%s\n' "$check" "$target" "$detail" >> "$ANOMALY_FILE"
}

is_slow() {
  local elapsed="$1"
  python3 - "$elapsed" "$SLOW_SECONDS" <<'PY'
import sys
elapsed = float(sys.argv[1])
threshold = float(sys.argv[2])
sys.exit(0 if elapsed > threshold else 1)
PY
}

looks_like_gateway_error_page() {
  local body_file="$1"
  grep -Eiq '502[[:space:]]+Bad Gateway|503[[:space:]]+Service Unavailable|<title>[^<]*50[23]|<h1[^>]*>[[:space:]]*50[23]|Error[[:space:]]*50[23]' "$body_file"
}

header_value() {
  local headers_file="$1"
  local name="$2"
  python3 - "$headers_file" "$name" <<'PY'
import sys
path, want = sys.argv[1], sys.argv[2].lower()
value = ""
with open(path, "r", encoding="utf-8", errors="replace") as fh:
    for raw in fh:
        line = raw.rstrip("\r\n")
        if not line or line.lower().startswith("http/"):
            continue
        if ":" not in line:
            continue
        key, val = line.split(":", 1)
        if key.strip().lower() == want:
            value = val.strip()
print(value)
PY
}

location_points_to_apex() {
  local location="$1"
  local origin="$2"
  origin="${origin%/}"
  [[ "$location" == "$origin" || "$location" == "$origin/" ]]
}

# Fetch URL without following redirects. Writes body, headers, http_code, time_total.
# Returns curl's exit code. Never treats HTTP error status as curl failure.
fetch_url() {
  local url="$1"
  local body_file="$2"
  local headers_file="$3"
  local meta_file="$4"
  local timeout="$5"
  local curl_rc=0
  set +e
  curl -sS -m "$timeout" --connect-timeout "$timeout" \
    -D "$headers_file" -o "$body_file" \
    -w '%{http_code}\t%{time_total}' \
    "$url" > "$meta_file"
  curl_rc=$?
  # Keep errexit off so a failed probe can be recorded instead of aborting the remaining checks.
  return "$curl_rc"
}

read_meta() {
  local meta_file="$1"
  local http_code=""
  local time_total=""
  if [[ -s "$meta_file" ]]; then
    IFS=$'\t' read -r http_code time_total < "$meta_file" || true
  fi
  printf '%s\t%s\n' "${http_code:-000}" "${time_total:-0}"
}

check_homepage() {
  local body="$WORKDIR/home.body"
  local headers="$WORKDIR/home.headers"
  local meta="$WORKDIR/home.meta"
  local curl_rc=0
  : > "$body"
  : > "$headers"
  : > "$meta"

  set +e
  fetch_url "$HOME_URL" "$body" "$headers" "$meta" "$REQUEST_TIMEOUT_SECONDS"
  curl_rc=$?
  set -e

  local http_code time_total
  IFS=$'\t' read -r http_code time_total < <(read_meta "$meta")

  if [[ "$curl_rc" -ne 0 ]]; then
    add_anomaly "homepage" "$HOME_URL" "request failed (curl exit ${curl_rc}, http ${http_code}, ${time_total}s)"
    return 0
  fi
  if [[ "$http_code" != "200" ]]; then
    add_anomaly "homepage" "$HOME_URL" "expected HTTP 200, got ${http_code}"
  fi
  if [[ ! -s "$body" ]]; then
    add_anomaly "homepage" "$HOME_URL" "response body is empty"
  elif looks_like_gateway_error_page "$body"; then
    add_anomaly "homepage" "$HOME_URL" "response looks like a 502/503 error page"
  fi
  if [[ "$http_code" == "502" || "$http_code" == "503" ]]; then
    add_anomaly "homepage" "$HOME_URL" "gateway error HTTP ${http_code}"
  fi
  if is_slow "$time_total"; then
    add_anomaly "homepage_slow" "$HOME_URL" "slow response: ${time_total}s exceeds ${SLOW_SECONDS}s"
  fi
}

check_www_redirect() {
  local body="$WORKDIR/www.body"
  local headers="$WORKDIR/www.headers"
  local meta="$WORKDIR/www.meta"
  local curl_rc=0
  : > "$body"
  : > "$headers"
  : > "$meta"

  set +e
  fetch_url "$WWW_URL" "$body" "$headers" "$meta" "$REQUEST_TIMEOUT_SECONDS"
  curl_rc=$?
  set -e

  local http_code time_total
  IFS=$'\t' read -r http_code time_total < <(read_meta "$meta")

  if [[ "$curl_rc" -ne 0 ]]; then
    add_anomaly "www_redirect" "$WWW_URL" "request failed (curl exit ${curl_rc}, http ${http_code}, ${time_total}s)"
    return 0
  fi
  if [[ "$http_code" != "301" ]]; then
    add_anomaly "www_redirect" "$WWW_URL" "expected HTTP 301 without following redirects, got ${http_code}"
  fi
  local location
  location="$(header_value "$headers" "Location")"
  if [[ -z "$location" ]]; then
    add_anomaly "www_redirect" "$WWW_URL" "missing Location header"
  elif ! location_points_to_apex "$location" "$WWW_EXPECTED_ORIGIN"; then
    add_anomaly "www_redirect" "$WWW_URL" "Location must be ${WWW_EXPECTED_ORIGIN} or ${WWW_EXPECTED_ORIGIN}/, got ${location}"
  fi
}

check_health() {
  local body="$WORKDIR/health.body"
  local headers="$WORKDIR/health.headers"
  local meta="$WORKDIR/health.meta"
  local curl_rc=0
  : > "$body"
  : > "$headers"
  : > "$meta"

  set +e
  fetch_url "$HEALTH_URL" "$body" "$headers" "$meta" "$REQUEST_TIMEOUT_SECONDS"
  curl_rc=$?
  set -e

  local http_code time_total
  IFS=$'\t' read -r http_code time_total < <(read_meta "$meta")

  if [[ "$curl_rc" -ne 0 ]]; then
    add_anomaly "health" "$HEALTH_URL" "request failed (curl exit ${curl_rc}, http ${http_code}, ${time_total}s)"
    return 0
  fi
  if [[ "$http_code" != "200" ]]; then
    add_anomaly "health" "$HEALTH_URL" "expected HTTP 200, got ${http_code}"
  fi

  local parse_detail=""
  local parse_rc=0
  set +e
  parse_detail="$(python3 - "$body" <<'PY'
import json, sys
path = sys.argv[1]
try:
    with open(path, "r", encoding="utf-8") as fh:
        payload = json.load(fh)
except Exception as exc:
    print(f"response is not valid JSON: {exc}")
    sys.exit(2)
if not isinstance(payload, dict):
    print("JSON root is not an object")
    sys.exit(2)
problems = []
if payload.get("code") != "OK":
    problems.append(f'code == "OK" failed, got {payload.get("code")!r}')
data = payload.get("data")
if not isinstance(data, dict):
    problems.append("data is missing or not an object")
else:
    if data.get("status") != "UP":
        problems.append(f'data.status == "UP" failed, got {data.get("status")!r}')
    if data.get("db") != "UP":
        problems.append(f'data.db == "UP" failed, got {data.get("db")!r}')
if problems:
    print("; ".join(problems))
    sys.exit(3)
PY
)"
  parse_rc=$?
  set -e
  if [[ "$parse_rc" -ne 0 ]]; then
    add_anomaly "health" "$HEALTH_URL" "${parse_detail:-health JSON check failed}"
  fi
  if is_slow "$time_total"; then
    add_anomaly "health_slow" "$HEALTH_URL" "slow response: ${time_total}s exceeds ${SLOW_SECONDS}s"
  fi
}

check_tls() {
  local target="${TLS_HOST}:${TLS_PORT}"
  local pem_file="$WORKDIR/tls.pem"
  local s_client_err="$WORKDIR/tls.s_client.err"
  local openssl_rc=0
  : > "$pem_file"
  : > "$s_client_err"

  set +e
  # Retrieve the leaf certificate; expiry is inspected with openssl x509.
  echo | openssl s_client -connect "$target" -servername "$TLS_SERVERNAME" \
    > "$WORKDIR/tls.s_client.out" 2> "$s_client_err"
  openssl_rc=$?
  set -e

  set +e
  python3 - "$WORKDIR/tls.s_client.out" "$pem_file" <<'PY'
import pathlib, sys
src, dest = sys.argv[1], sys.argv[2]
text = pathlib.Path(src).read_text(encoding="utf-8", errors="replace")
begin = "-----BEGIN CERTIFICATE-----"
end = "-----END CERTIFICATE-----"
start = text.find(begin)
stop = text.find(end)
if start < 0 or stop < 0 or stop < start:
    raise SystemExit(1)
pem = text[start:stop + len(end)] + "\n"
pathlib.Path(dest).write_text(pem, encoding="utf-8")
PY
  local extract_rc=$?
  set -e
  local x509_rc=1
  if [[ "$extract_rc" -eq 0 && -s "$pem_file" ]]; then
    set +e
    openssl x509 -in "$pem_file" -noout >/dev/null 2>"$WORKDIR/tls.x509.err"
    x509_rc=$?
    set -e
  fi

  if [[ "$x509_rc" -ne 0 || ! -s "$pem_file" ]]; then
    local detail="unable to read TLS certificate from ${target}"
    if [[ -s "$s_client_err" ]]; then
      detail="${detail}: $(tr '\n' ' ' < "$s_client_err")"
    elif [[ "$openssl_rc" -ne 0 ]]; then
      detail="${detail} (openssl s_client exit ${openssl_rc})"
    fi
    add_anomaly "tls" "$target" "$detail"
    return 0
  fi

  local date_detail=""
  local date_rc=0
  set +e
  date_detail="$(python3 - "$pem_file" "$TLS_MIN_DAYS" <<'PY'
import subprocess, sys
from datetime import datetime, timezone

pem_file, min_days_raw = sys.argv[1], sys.argv[2]
min_days = float(min_days_raw)

def openssl_date(flag):
    out = subprocess.check_output(["openssl", "x509", "-in", pem_file, "-noout", flag], text=True).strip()
    raw = out.split("=", 1)[1]
    return datetime.strptime(raw, "%b %d %H:%M:%S %Y %Z").replace(tzinfo=timezone.utc)

now = datetime.now(timezone.utc)
not_before = openssl_date("-startdate")
not_after = openssl_date("-enddate")
if now < not_before:
    print(f"certificate is not yet valid (notBefore={not_before.isoformat()})")
    sys.exit(4)
if now >= not_after:
    print(f"certificate has expired (notAfter={not_after.isoformat()})")
    sys.exit(5)
remaining = (not_after - now).total_seconds() / 86400.0
if remaining < min_days:
    print(f"certificate expires in {remaining:.2f} days, minimum is {min_days:g} days (notAfter={not_after.isoformat()})")
    sys.exit(6)
PY
)"
  date_rc=$?
  set -e
  if [[ "$date_rc" -ne 0 ]]; then
    add_anomaly "tls" "$target" "${date_detail:-TLS certificate validity check failed}"
  fi
}

checked_at_utc8() {
  python3 - <<'PY'
from datetime import datetime, timedelta, timezone
print(datetime.now(timezone(timedelta(hours=8))).isoformat(timespec="seconds"))
PY
}

resolve_run_url() {
  if [[ -n "${HEALTHCHECK_RUN_URL:-}" ]]; then
    printf '%s\n' "$HEALTHCHECK_RUN_URL"
    return 0
  fi
  if [[ -n "${GITHUB_SERVER_URL:-}" && -n "${GITHUB_REPOSITORY:-}" && -n "${GITHUB_RUN_ID:-}" ]]; then
    printf '%s/%s/actions/runs/%s\n' "$GITHUB_SERVER_URL" "$GITHUB_REPOSITORY" "$GITHUB_RUN_ID"
    return 0
  fi
  printf '\n'
}

build_payload() {
  local payload_file="$1"
  python3 - "$ANOMALY_FILE" "$payload_file" "$SERVICE_NAME" "$REPO_NAME" "$(checked_at_utc8)" "$(resolve_run_url)" <<'PY'
import json, sys
anomaly_file, payload_file, service, repo, checked_at, run_url = sys.argv[1:7]
anomalies = []
with open(anomaly_file, "r", encoding="utf-8") as fh:
    for raw in fh:
        line = raw.rstrip("\n")
        if not line:
            continue
        check, target, detail = line.split("\t", 2)
        anomalies.append({"check": check, "target": target, "detail": detail})
payload = {
    "service": service,
    "repo": repo,
    "checkedAt": checked_at,
    "runUrl": run_url,
    "anomalies": anomalies,
}
with open(payload_file, "w", encoding="utf-8") as fh:
    json.dump(payload, fh, ensure_ascii=False, separators=(",", ":"))
    fh.write("\n")
PY
}

send_alert() {
  local payload_file="$1"
  if [[ -z "${ALERT_WEBHOOK_URL:-}" || -z "${ALERT_WEBHOOK_SECRET:-}" ]]; then
    echo "Anomalies detected but ALERT_WEBHOOK_URL and/or ALERT_WEBHOOK_SECRET is missing; cannot send alert." >&2
    exit 1
  fi

  local response_file="$WORKDIR/webhook.response"
  local curl_rc=0
  set +e
  curl --fail-with-body -sS -m 15 -X POST "$ALERT_WEBHOOK_URL" \
    -H "Content-Type: application/json" \
    -H "Authorization: Bearer ${ALERT_WEBHOOK_SECRET}" \
    --data-binary @"$payload_file" \
    -o "$response_file"
  curl_rc=$?
  set -e
  if [[ "$curl_rc" -ne 0 ]]; then
    echo "Alert webhook request failed (curl exit ${curl_rc})." >&2
    if [[ -s "$response_file" ]]; then
      echo "Webhook response body:" >&2
      cat "$response_file" >&2
      echo >&2
    fi
    exit 1
  fi
}

check_homepage
check_www_redirect
check_health
check_tls

if [[ ! -s "$ANOMALY_FILE" ]]; then
  echo "All production health checks passed for ${SERVICE_NAME}."
  exit 0
fi

echo "Production health check found anomalies:" >&2
while IFS=$'\t' read -r check target detail; do
  echo "- [${check}] ${target}: ${detail}" >&2
done < "$ANOMALY_FILE"

PAYLOAD_FILE="$WORKDIR/alert.json"
build_payload "$PAYLOAD_FILE"
send_alert "$PAYLOAD_FILE"
echo "Alert webhook delivered; exiting non-zero because anomalies were found." >&2
exit 1
