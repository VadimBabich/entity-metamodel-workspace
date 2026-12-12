#!/usr/bin/env bash
#
# Fails when a provisioned dashboard can mix values of two jobs or data sources. Prometheus scrapes the application
# twice when it runs both in compose and on the host, so every metric selector must match job="$job", `job` must be
# single-select without "All", and every panel and target must read the `datasource` variable.
#
# Usage:
#   check-dashboard-variables.sh                 # the committed dashboards
#   check-dashboard-variables.sh <dashboard>…    # other files
#
# Exits 1 on a problem, 2 on a dashboard that is missing, unreadable or has no query.
set -euo pipefail

readonly DEFAULT_DASHBOARD_DIR='deploy/compose/grafana/provisioning/dashboards/json'
readonly UNREADABLE_DASHBOARD=2

# argv: dashboards. Prints one line per problem; exits 2 on unreadable input.
readonly VARIABLE_PROBLEMS='
import json, re, sys

VARIABLE_SIGN = chr(36)
JOB_VARIABLE = VARIABLE_SIGN + "job"
JOB_MATCHER = "job=\"" + JOB_VARIABLE + "\""
DATASOURCE_VARIABLE = VARIABLE_SIGN + "{datasource}"
UNREADABLE_INPUT = 2

SELECTOR = re.compile(r"(?:[a-zA-Z_:][a-zA-Z0-9_:]*)?\s*\{(?:[^}\"]|\"[^\"]*\")*\}")
LABEL_MATCHER = re.compile(r"([a-zA-Z_][a-zA-Z0-9_]*)\s*(=~|!~|!=|=)\s*\"([^\"]*)\"")
QUOTED = re.compile(r"\"[^\"]*\"")
RANGE = re.compile(r"\[[^\]]*\]")
LABEL_LIST = re.compile(r"\b(by|without|on|ignoring|group_left|group_right)\s*\([^)]*\)")
VARIABLE = re.compile(re.escape(VARIABLE_SIGN) + r"\{?[a-zA-Z_]+\}?")
NAME_OR_CALL = re.compile(r"(?<![\w.])([a-zA-Z_:][a-zA-Z0-9_:]*)(\s*\()?")

NOT_A_METRIC_PATTERNS = (SELECTOR, QUOTED, RANGE, LABEL_LIST, VARIABLE)
KEYWORDS = frozenset({"or", "and", "unless", "atan2", "bool", "offset", "nan", "inf",
                      "by", "without", "on", "ignoring", "group_left", "group_right"})


def fail_unreadable(message):
    print(message, file=sys.stderr)
    sys.exit(UNREADABLE_INPUT)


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


def every_panel(dashboard):
    for panel in dashboard.get("panels", []):
        yield panel

        for row_panel in panel.get("panels", []):
            yield row_panel


def bare_metrics(expression):
    remainder = expression

    for not_a_metric in NOT_A_METRIC_PATTERNS:
        remainder = not_a_metric.sub(" ", remainder)

    metric_names = []

    for name, call_parenthesis in NAME_OR_CALL.findall(remainder):
        is_function_call = bool(call_parenthesis)
        is_keyword = name.lower() in KEYWORDS

        if not is_function_call and not is_keyword:
            metric_names.append(name)

    return metric_names


def is_scoped_by_job(selector):
    for label, operator, matched_text in LABEL_MATCHER.findall(selector):
        if label == "job" and operator == "=" and matched_text == JOB_VARIABLE:
            return True

    return False


def expression_problems(expression):
    problems = []

    for selector in SELECTOR.findall(expression):
        if not is_scoped_by_job(selector):
            problems.append("selector not scoped by %s: %s" % (JOB_MATCHER, selector))

    for metric_name in bare_metrics(expression):
        problems.append("metric without a selector, so not scoped by job: %s" % metric_name)

    return problems


def job_variable_problems(dashboard):
    variables = dashboard.get("templating", {}).get("list", [])

    for variable in variables:
        if variable.get("name") != "job":
            continue

        if variable.get("multi") or variable.get("includeAll"):
            return ["the job variable allows several jobs at once, which adds their values"]

        return []

    return ["no job variable"]


def reads_the_datasource_variable(datasource):
    if not isinstance(datasource, dict):
        return False

    return datasource.get("uid") == DATASOURCE_VARIABLE


def datasource_problems(dashboard):
    problems = []

    for panel in every_panel(dashboard):
        targets = panel.get("targets", [])

        if not targets:
            continue

        title = panel.get("title", "(untitled)")

        if not reads_the_datasource_variable(panel.get("datasource")):
            problems.append("%s: the panel does not read the datasource variable" % title)

        for target in targets:
            if not reads_the_datasource_variable(target.get("datasource")):
                problems.append("%s: a target does not read the datasource variable" % title)

    return problems


def dashboard_problems(dashboard_path, dashboard):
    checked_expressions = list(expressions(dashboard))

    if not checked_expressions:
        fail_unreadable("%s: no query to check" % dashboard_path)

    problems = job_variable_problems(dashboard) + datasource_problems(dashboard)

    for expression in checked_expressions:
        problems += expression_problems(expression)

    return problems


def main():
    for dashboard_path in sys.argv[1:]:
        dashboard = loaded_dashboard(dashboard_path)

        for problem in dashboard_problems(dashboard_path, dashboard):
            print("%s: %s" % (dashboard_path, problem))


main()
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

main() {
  local dashboards=()
  local dashboard
  local dashboard_list
  local variable_problems
  local variable_problem
  local check_status=0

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

  variable_problems="$(python3 -c "${VARIABLE_PROBLEMS}" "${dashboards[@]}")" || check_status=$?

  if [ "${check_status}" -ne 0 ]; then
    log_error "the dashboards could not be read (exit ${check_status})"
    exit "${UNREADABLE_DASHBOARD}"
  fi

  if [ -n "${variable_problems}" ]; then
    log_error "dashboards not scoped by the job and datasource variables:"
    while IFS= read -r variable_problem; do
      printf '  %s\n' "${variable_problem}" >&2
    done <<< "${variable_problems}"
    exit 1
  fi

  log_ok "every selector in ${#dashboards[@]} dashboard(s) is scoped by job, every panel by the datasource variable"
}

main "$@"
