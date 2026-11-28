#!/usr/bin/env bash
#
# Runs the k6 load smoke of perf/smoke.js, which sets the load and the threshold, with alice's token; p(95) is printed
# and, in CI, written to the job summary, never judged. Run after smoke-test.sh, in the same compose project:
#
#   deploy/compose/perf-smoke.sh
#
# Exits 0 when the load holds, 1 when it does not or the stack is not ready, 2 when given arguments, 130 or 143 when
# interrupted.

set -euo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
readonly SCRIPT_DIR="${script_dir}"

source "${SCRIPT_DIR}/keycloak-tokens.sh"

readonly USAGE_ERROR=2
readonly INTERRUPTED_STATUS=130
readonly TERMINATED_STATUS=143
readonly COMPOSE_FILE="${SCRIPT_DIR}/compose.yaml"
readonly APP_SERVICE='app'
readonly APP_URL='http://app:8080'
readonly K6_IMAGE='grafana/k6:2.4.0@sha256:d41bb79cd8de5a7ad619b53570e3712633e8bff0937010a5c6c57a4747e7a276'
readonly K6_SCRIPT="${SCRIPT_DIR}/perf/smoke.js"
readonly K6_CONTAINER="workspace-perf-smoke-$$"

# stdin: the compose configuration as JSON. Prints the name of the project's default network.
readonly DEFAULT_NETWORK_NAME='
import json, sys
print(json.load(sys.stdin)["networks"]["default"]["name"])
'

# argv: summary export file. Prints the request count and p(95) of the request duration in milliseconds.
readonly RUN_SUMMARY_LINE='
import json, sys
metrics = json.load(open(sys.argv[1]))["metrics"]
requests = metrics["http_reqs"]["count"]
p95 = metrics["http_req_duration"]["p(95)"]
print("%d requests, p(95) %.2f ms" % (requests, p95))
'

# Script level, not local to main: the traps that use them run after main has returned or while it waits.
summary_dir=''
load_pid=''

log_info() {
  printf '[perf] %s\n' "$1" >&2
}

log_warn() {
  printf '[perf] WARN: %s\n' "$1" >&2
}

fail() {
  printf '[perf] FAILED: %s\n' "$1" >&2
  exit 1
}

remove_summary_dir() {
  if [ -n "${summary_dir}" ]; then
    rm -rf "${summary_dir}"
  fi
}

# Without this, a signal to the script leaves the k6 container loading the application with no one to read it.
stop_load_and_exit() {
  local exit_status="$1"

  if [ -n "${load_pid}" ]; then
    log_warn "interrupted; stopping the k6 container ${K6_CONTAINER}"
    # The container may already have ended; there is then nothing to stop.
    docker stop "${K6_CONTAINER}" > /dev/null 2>&1 || true
  fi

  exit "${exit_status}"
}

trap remove_summary_dir EXIT
trap 'stop_load_and_exit "${INTERRUPTED_STATUS}"' INT
trap 'stop_load_and_exit "${TERMINATED_STATUS}"' TERM

require_no_arguments() {
  if [ "$#" -gt 0 ]; then
    printf '[perf] FAILED: takes no arguments, got %s; usage: %s\n' "$#" "$0" >&2
    exit "${USAGE_ERROR}"
  fi
}

require_k6_script() {
  if [ ! -f "${K6_SCRIPT}" ]; then
    fail "no k6 script at ${K6_SCRIPT}"
  fi
}

compose_network() {
  local compose_config
  local network_name

  if ! compose_config="$(docker compose -f "${COMPOSE_FILE}" config --format json)"; then
    fail "the compose configuration could not be read; is Docker running?"
  fi

  if ! network_name="$(printf '%s' "${compose_config}" | python3 -c "${DEFAULT_NETWORK_NAME}" 2> /dev/null)"; then
    fail "the compose configuration names no default network"
  fi

  printf '%s' "${network_name}"
}

# A stopped stack can leave its network behind; k6 would then load nothing and report a crossed threshold.
require_application_running() {
  local network_name="$1"
  local running_services

  if ! docker network inspect "${network_name}" > /dev/null 2>&1; then
    fail "there is no network ${network_name}; start the stack with deploy/compose/smoke-test.sh in the same project"
  fi

  if ! running_services="$(docker compose -f "${COMPOSE_FILE}" --profile "${APP_SERVICE}" ps --status running \
    --services)"; then
    fail "the compose project's services could not be listed"
  fi

  if ! grep -qx "${APP_SERVICE}" <<< "${running_services}"; then
    fail "the ${APP_SERVICE} service is not running on ${network_name}; start the stack with deploy/compose/smoke-test.sh"
  fi
}

token_for_alice() {
  local access_token

  if ! access_token="$(user_token alice)"; then
    fail "Keycloak issued no token for alice; is the stack running?"
  fi

  printf '%s' "${access_token}"
}

create_summary_dir() {
  if ! summary_dir="$(mktemp -d)"; then
    fail "no temporary directory for k6's summary could be created"
  fi
}

# In the background with a wait, so a signal reaches the trap at once instead of after the whole run.
run_load() {
  local network_name="$1"
  local access_token="$2"
  local host_user
  local host_group
  local k6_status=0

  host_user="$(id -u)"
  host_group="$(id -g)"

  # The token is passed by name only, so it never appears on a command line.
  TOKEN="${access_token}" docker run --rm -i \
    --name "${K6_CONTAINER}" \
    --network "${network_name}" \
    --user "${host_user}:${host_group}" \
    -e TOKEN -e BASE_URL="${APP_URL}" \
    -v "${summary_dir}:/out" \
    "${K6_IMAGE}" run --summary-export /out/summary.json - < "${K6_SCRIPT}" &
  load_pid=$!

  wait "${load_pid}" || k6_status=$?
  load_pid=''

  return "${k6_status}"
}

read_run_summary() {
  local k6_status="$1"
  local summary_file="${summary_dir}/summary.json"
  local run_summary

  if [ ! -s "${summary_file}" ]; then
    fail "k6 wrote no summary (exit ${k6_status})"
  fi

  if ! run_summary="$(python3 -c "${RUN_SUMMARY_LINE}" "${summary_file}" 2> /dev/null)"; then
    fail "k6's summary lacks the request count or p(95) (k6 exit ${k6_status})"
  fi

  printf '%s' "${run_summary}"
}

# Reporting never fails the run.
report_to_job_summary() {
  local run_summary="$1"

  if [ -z "${GITHUB_STEP_SUMMARY:-}" ]; then
    return 0
  fi

  if ! printf '## k6 smoke\n\n%s; reported only.\n' "${run_summary}" >> "${GITHUB_STEP_SUMMARY}"; then
    log_warn "the job summary at ${GITHUB_STEP_SUMMARY} could not be written; the result above stands"
  fi
}

main() {
  local network_name
  local access_token
  local k6_status=0
  local run_summary

  require_no_arguments "$@"
  require_k6_script

  network_name="$(compose_network)"
  require_application_running "${network_name}"
  access_token="$(token_for_alice)"
  create_summary_dir

  run_load "${network_name}" "${access_token}" || k6_status=$?

  run_summary="$(read_run_summary "${k6_status}")"
  log_info "${run_summary}"
  report_to_job_summary "${run_summary}"

  if [ "${k6_status}" -ne 0 ]; then
    fail "k6 exited ${k6_status}; its output above names the failed threshold or error"
  fi

  log_info "the folder listing held under load"
}

main "$@"
