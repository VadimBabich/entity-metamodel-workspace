#!/usr/bin/env bash
#
# Checks that every query of every provisioned dashboard returns at least one series from the stack's Prometheus,
# for the compose job, and that every metric a query reads exists there: a renamed metric leaves a panel empty or
# showing only its fallback, and nothing else notices. A renamed label is not caught. A panel whose
# description carries a `requires:` line reads a family the stack may not expose, and is skipped; annotation queries
# are not read, as they return a series only after the event they mark. Needs the application scraped and some
# traffic served:
#
#   deploy/compose/check-dashboard-targets.sh                 # the committed dashboards
#   deploy/compose/check-dashboard-targets.sh <dashboard>…    # other files
#
# Read-only. Exits 0 when every query returns a series, 1 when one stays empty or Prometheus cannot be reached, 2 on
# a dashboard that cannot be read.

set -euo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
readonly DEFAULT_DASHBOARD_DIR="${script_dir}/grafana/provisioning/dashboards/json"
readonly PROMETHEUS_URL='http://localhost:9090'
readonly SCRAPED_JOB='workspace'
# Four scrapes, as Grafana resolves $__rate_interval for the 15 s scrape interval of prometheus.yml.
readonly RATE_INTERVAL='1m'
readonly CONNECT_TIMEOUT_SECONDS=5
readonly REQUEST_TIMEOUT_SECONDS=15
# A rate needs two scrapes of a series that the first request has only just created.
readonly ATTEMPTS=20
readonly RETRY_INTERVAL_SECONDS=3
readonly UNREADABLE_DASHBOARD=2

# argv: job, rate interval, dashboards. Prints "<panel title><TAB><query>" per target; exits 2 on unreadable input
# or a variable it cannot resolve.
readonly DASHBOARD_QUERIES='
import json, re, sys

job, rate_interval = sys.argv[1], sys.argv[2]

VARIABLE_SIGN = chr(36)
JOB_VARIABLE = VARIABLE_SIGN + "job"
RATE_INTERVAL_VARIABLE = VARIABLE_SIGN + "__rate_interval"

def every_panel(dashboard):
    for panel in dashboard.get("panels", []):
        yield panel
        for row_panel in panel.get("panels", []):
            yield row_panel

def reads_an_optional_family(panel):
    description = panel.get("description") or ""
    return any(line.startswith("requires:") for line in description.splitlines())

METRIC_OF_A_SELECTOR = re.compile(r"([a-zA-Z_:][a-zA-Z0-9_:]*)\s*\{")

def existence_query(metric):
    return "count(%s{job=\"%s\"})" % (metric, job)

queries = 0
checked_metrics = set()

for path in sys.argv[3:]:
    try:
        with open(path) as dashboard_file:
            dashboard = json.load(dashboard_file)
    except (OSError, json.JSONDecodeError) as error:
        print("%s: %s" % (path, error), file=sys.stderr)
        sys.exit(2)

    for panel in every_panel(dashboard):
        title = panel.get("title", "(untitled)")

        if reads_an_optional_family(panel):
            print("skipped, requires an optional family: %s" % title, file=sys.stderr)
            continue

        for target in panel.get("targets", []):
            expression = target.get("expr", "")
            query = expression.replace(RATE_INTERVAL_VARIABLE, rate_interval).replace(JOB_VARIABLE, job)

            if VARIABLE_SIGN in query:
                print("%s: %s: a variable this check cannot resolve in %s" % (path, title, expression),
                      file=sys.stderr)
                sys.exit(2)

            readable_title = title.replace("\t", " ")

            print("%s\t%s" % (readable_title, " ".join(query.split())))
            queries += 1

            for metric in METRIC_OF_A_SELECTOR.findall(query):
                if metric not in checked_metrics:
                    checked_metrics.add(metric)
                    print("%s reads %s\t%s" % (readable_title, metric, existence_query(metric)))

if queries == 0:
    print("no query in %s" % " ".join(sys.argv[3:]), file=sys.stderr)
    sys.exit(2)
'

readonly SERIES_COUNT='
import json, sys
print(len(json.load(sys.stdin)["data"]["result"]))
'

log_ok() {
  printf 'OK    %s\n' "$1"
}

log_error() {
  printf 'ERROR %s\n' "$1" >&2
}

committed_dashboards() {
  local dashboard

  for dashboard in "${DEFAULT_DASHBOARD_DIR}"/*.json; do
    if [ -f "${dashboard}" ]; then
      printf '%s\n' "${dashboard}"
    fi
  done
}

series_returned_by() {
  local query="$1"
  local query_response

  if ! query_response="$(curl -fsS --connect-timeout "${CONNECT_TIMEOUT_SECONDS}" \
    --max-time "${REQUEST_TIMEOUT_SECONDS}" --data-urlencode "query=${query}" "${PROMETHEUS_URL}/api/v1/query")"; then
    return 1
  fi

  printf '%s' "${query_response}" | python3 -c "${SERIES_COUNT}"
}

# Prints one line per query that returns no series; fails when Prometheus refuses a query.
empty_targets() {
  local dashboard_queries="$1"
  local panel_title
  local query
  local series_count

  while IFS=$'\t' read -r panel_title query; do
    if ! series_count="$(series_returned_by "${query}")"; then
      log_error "Prometheus did not answer the query of ${panel_title}: ${query}"
      return 1
    fi

    if [ "${series_count}" -eq 0 ]; then
      printf '%s: %s\n' "${panel_title}" "${query}"
    fi
  done <<< "${dashboard_queries}"
}

main() {
  local dashboards=()
  local dashboard
  local dashboard_list
  local dashboard_queries
  local still_empty
  local attempt=1
  local extraction_status=0

  if [ "$#" -ge 1 ]; then
    dashboards=("$@")
  else
    dashboard_list="$(committed_dashboards)"
    while IFS= read -r dashboard; do
      if [ -n "${dashboard}" ]; then
        dashboards+=("${dashboard}")
      fi
    done <<< "${dashboard_list}"
  fi

  if [ "${#dashboards[@]}" -eq 0 ]; then
    log_error "no dashboard to check in ${DEFAULT_DASHBOARD_DIR}"
    exit "${UNREADABLE_DASHBOARD}"
  fi

  dashboard_queries="$(python3 -c "${DASHBOARD_QUERIES}" "${SCRAPED_JOB}" "${RATE_INTERVAL}" "${dashboards[@]}")" \
    || extraction_status=$?

  if [ "${extraction_status}" -ne 0 ]; then
    log_error "the dashboards' queries could not be read (exit ${extraction_status})"
    exit "${UNREADABLE_DASHBOARD}"
  fi

  while [ "${attempt}" -le "${ATTEMPTS}" ]; do
    if ! still_empty="$(empty_targets "${dashboard_queries}")"; then
      exit 1
    fi

    if [ -z "${still_empty}" ]; then
      log_ok "every dashboard query returns a series for job ${SCRAPED_JOB}, and every metric it reads exists"
      return 0
    fi

    sleep "${RETRY_INTERVAL_SECONDS}"
    attempt=$((attempt + 1))
  done

  log_error "dashboard queries that return no series for job ${SCRAPED_JOB} after ${ATTEMPTS} attempts:"
  while IFS= read -r empty_target; do
    printf '  %s\n' "${empty_target}" >&2
  done <<< "${still_empty}"
  exit 1
}

main "$@"
