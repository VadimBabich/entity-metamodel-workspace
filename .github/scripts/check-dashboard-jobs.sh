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

JOB_NAME_LINE = re.compile(r"^\s*-\s*job_name:\s*[\"\x27]?([^\"\x27\s#]+)", re.MULTILINE)
LITERAL_JOB_MATCHER = re.compile(r"\bjob\s*=\s*\"([^\"$]+)\"")
UNREADABLE_INPUT = 2


def fail_unreadable(message):
    print(message, file=sys.stderr)
    sys.exit(UNREADABLE_INPUT)


def defined_jobs(scrape_config_path):
    try:
        with open(scrape_config_path) as scrape_file:
            scrape_config = scrape_file.read()
    except OSError as error:
        fail_unreadable("%s: %s" % (scrape_config_path, error))

    job_names = set(JOB_NAME_LINE.findall(scrape_config))

    if not job_names:
        fail_unreadable("no job_name in %s" % scrape_config_path)

    return job_names


def loaded_dashboard(dashboard_path):
    try:
        with open(dashboard_path) as dashboard_file:
            return json.load(dashboard_file)
    except (OSError, json.JSONDecodeError) as error:
        fail_unreadable("%s: %s" % (dashboard_path, error))


def expressions(node):
    if isinstance(node, dict):
        for key, child in node.items():
            if key == "expr" and isinstance(child, str):
                yield child
            else:
                yield from expressions(child)
    elif isinstance(node, list):
        for child in node:
            yield from expressions(child)


def job_variable_options(dashboard):
    option_jobs = set()
    variables = dashboard.get("templating", {}).get("list", [])

    for variable in variables:
        if variable.get("name") != "job":
            continue

        for option in variable.get("options", []):
            option_job = option.get("value")

            if option_job is not None:
                option_jobs.add(option_job)

    return option_jobs


def literal_job_matchers(dashboard):
    matched_jobs = set()

    for expression in expressions(dashboard):
        matched_jobs.update(LITERAL_JOB_MATCHER.findall(expression))

    return matched_jobs


def main():
    scrape_config_path = sys.argv[1]
    dashboard_paths = sys.argv[2:]
    known_jobs = defined_jobs(scrape_config_path)

    for dashboard_path in dashboard_paths:
        dashboard = loaded_dashboard(dashboard_path)
        named_jobs = job_variable_options(dashboard) | literal_job_matchers(dashboard)
        undefined_jobs = sorted(named_jobs - known_jobs)

        for undefined_job in undefined_jobs:
            print("%s: job %s" % (dashboard_path, undefined_job))


main()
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
