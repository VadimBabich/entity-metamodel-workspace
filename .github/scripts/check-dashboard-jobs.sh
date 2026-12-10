#!/usr/bin/env bash
#
# Fails when a provisioned dashboard names a Prometheus job that prometheus.yml does not define: a renamed job
# is an ordinary edit there and leaves every panel scoped to the old name empty, with nothing else noticing.
# Reads the options of each dashboard's `job` variable and every literal job="…" matcher in its queries.
#
# Usage:
#   check-dashboard-jobs.sh                                # the committed dashboards and scrape configuration
#   check-dashboard-jobs.sh <prometheus.yml> <dashboard>…  # other files

set -euo pipefail

readonly DEFAULT_SCRAPE_CONFIG='deploy/compose/prometheus/prometheus.yml'
readonly DEFAULT_DASHBOARD_DIR='deploy/compose/grafana/provisioning/dashboards/json'
readonly USAGE_ERROR=2

# argv: scrape configuration, dashboards. Prints one line per undefined job; exits 2 on unreadable input.
readonly UNDEFINED_JOBS='
import json, re, sys

with open(sys.argv[1]) as scrape_file:
    defined = set(re.findall(r"^\s*-\s*job_name:\s*[\"\x27]?([^\"\x27\s#]+)", scrape_file.read(), re.M))
if not defined:
    print("no job_name in %s" % sys.argv[1], file=sys.stderr)
    sys.exit(2)

def expressions(node):
    if isinstance(node, dict):
        for key, value in node.items():
            if key == "expr" and isinstance(value, str):
                yield value
            else:
                yield from expressions(value)
    elif isinstance(node, list):
        for item in node:
            yield from expressions(item)

for path in sys.argv[2:]:
    try:
        with open(path) as dashboard_file:
            dashboard = json.load(dashboard_file)
    except (OSError, json.JSONDecodeError) as error:
        print("%s: %s" % (path, error), file=sys.stderr)
        sys.exit(2)

    used = set()
    for variable in dashboard.get("templating", {}).get("list", []):
        if variable.get("name") == "job":
            for option in variable.get("options", []):
                used.add(option.get("value"))
    for expr in expressions(dashboard):
        used.update(re.findall(r"\bjob\s*=\s*\"([^\"$]+)\"", expr))

    for job in sorted(used - defined):
        print("%s: job %s" % (path, job))
'

log_ok() {
  printf 'OK    %s\n' "$1"
}

log_error() {
  printf 'ERROR %s\n' "$1" >&2
}

require_valid_arguments() {
  if [ "$#" -eq 1 ]; then
    printf 'usage: %s [prometheus.yml dashboard...]\n' "$0" >&2
    exit "${USAGE_ERROR}"
  fi
}

report_undefined_jobs() {
  local scrape_config="$1"
  local undefined_jobs="$2"
  local undefined_job

  log_error "jobs not defined in ${scrape_config}:"

  while IFS= read -r undefined_job; do
    printf '  %s\n' "${undefined_job}" >&2
  done <<< "${undefined_jobs}"
}

main() {
  local scrape_config
  local dashboards=()
  local dashboard
  local undefined_jobs
  local check_status=0

  require_valid_arguments "$@"

  if [ "$#" -ge 2 ]; then
    scrape_config="$1"
    shift
    dashboards=("$@")
  else
    scrape_config="${DEFAULT_SCRAPE_CONFIG}"

    for dashboard in "${DEFAULT_DASHBOARD_DIR}"/*.json; do
      if [ -f "${dashboard}" ]; then
        dashboards+=("${dashboard}")
      fi
    done
  fi

  if [ "${#dashboards[@]}" -eq 0 ]; then
    log_error "no dashboard to check in ${DEFAULT_DASHBOARD_DIR}"
    return 1
  fi

  if [ ! -f "${scrape_config}" ]; then
    log_error "scrape configuration not found: ${scrape_config}"
    return 1
  fi

  undefined_jobs="$(python3 -c "${UNDEFINED_JOBS}" "${scrape_config}" "${dashboards[@]}")" || check_status=$?

  if [ "${check_status}" -ne 0 ]; then
    log_error "the scrape configuration or a dashboard could not be read (exit ${check_status}); the reason is above"
    return "${check_status}"
  fi

  if [ -n "${undefined_jobs}" ]; then
    report_undefined_jobs "${scrape_config}" "${undefined_jobs}"
    return 1
  fi

  log_ok "every job in ${#dashboards[@]} dashboard(s) is defined in ${scrape_config}"
}

# Called plainly, not under `if !`: set -e stays armed inside main, and an unreadable input keeps its exit status 2.
main "$@"
