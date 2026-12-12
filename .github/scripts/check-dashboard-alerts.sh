#!/usr/bin/env bash
#
# Fails when a threshold-coloured panel is not bound to the alert rule watching what it shows: such a panel stays
# green while the alert fires, or turns red with none firing. A coloured panel names its rule in an `alert:`
# description line and reads that rule's metric family, or names a `limit:` on a family no rule watches.
# The family is the first selector of the first target, since verdict panels append `up` only as a guard.
# Threshold values are not compared. A rule whose expression is not on one `expr:` line is refused, not skipped.
#
# Usage:
#   check-dashboard-alerts.sh                             # the committed dashboards and alert rules
#   check-dashboard-alerts.sh <rules.yml> <dashboard>…    # other files
set -euo pipefail

readonly DEFAULT_RULE_FILE='deploy/compose/prometheus/rules/workspace.yml'
readonly DEFAULT_DASHBOARD_DIR='deploy/compose/grafana/provisioning/dashboards/json'
readonly USAGE_ERROR=2

# argv: rule file, dashboards. Prints one line per unbound panel; exits 2 on unreadable input.
readonly UNBOUND_PANELS='
import json, re, sys

FAMILY = re.compile(r"([a-zA-Z_:][a-zA-Z0-9_:]*)\s*\{")
ALERT_LINE = re.compile(r"^\s*-\s*alert:\s*(\S+)")
EXPRESSION_LINE = re.compile(r"^\s*expr:\s*(.+)$")
UNREADABLE_INPUT = 2


def fail_unreadable(message):
    print(message, file=sys.stderr)
    sys.exit(UNREADABLE_INPUT)


def families(expression):
    return set(FAMILY.findall(expression))


def alert_rules(rule_path):
    rules = {}
    current_alert = None

    with open(rule_path) as rule_file:
        for line in rule_file:
            alert_match = ALERT_LINE.match(line)
            expression_match = EXPRESSION_LINE.match(line)

            if alert_match:
                current_alert = alert_match.group(1)
            elif expression_match and current_alert:
                rules[current_alert] = families(expression_match.group(1))
                current_alert = None

    return rules


def checked_alert_rules(rule_path):
    try:
        rules = alert_rules(rule_path)
    except OSError as error:
        fail_unreadable("%s: %s" % (rule_path, error))

    if not rules:
        fail_unreadable("no alert rule in %s" % rule_path)

    for alert_name, watched_families in sorted(rules.items()):
        if not watched_families:
            fail_unreadable("%s: no metric selector read from the expr of %s; write it on one line"
                            % (rule_path, alert_name))

    return rules


def loaded_dashboard(dashboard_path):
    try:
        with open(dashboard_path) as dashboard_file:
            return json.load(dashboard_file)
    except (OSError, json.JSONDecodeError) as error:
        fail_unreadable("%s: %s" % (dashboard_path, error))


def every_panel(dashboard):
    for panel in dashboard.get("panels", []):
        yield panel

        for row_panel in panel.get("panels", []):
            yield row_panel


def is_threshold_coloured(panel):
    field_defaults = panel.get("fieldConfig", {}).get("defaults", {})
    threshold_steps = field_defaults.get("thresholds", {}).get("steps", [])

    for step in threshold_steps:
        if step.get("value") is not None:
            return True

    return False


def header_value(description, key):
    prefix = key + ":"

    for line in description.splitlines():
        if line.startswith(prefix):
            return line[len(prefix):].strip()

    return None


def panel_families(panel):
    read_families = set()

    for target in panel.get("targets", []):
        read_families |= families(target.get("expr", ""))

    return read_families


def coloured_family(panel):
    targets = panel.get("targets", [])

    if not targets:
        return None

    selectors = FAMILY.findall(targets[0].get("expr", ""))

    if not selectors:
        return None

    return selectors[0]


def rules_watching(family, rules):
    watching_alerts = []

    for alert_name, watched_families in sorted(rules.items()):
        if family in watched_families:
            watching_alerts.append(alert_name)

    return watching_alerts


def alert_problems(title, alert_name, rules, read_families):
    if alert_name not in rules:
        return ["%s: alert: %s is not a rule in the rule source" % (title, alert_name)]

    alert_families = rules[alert_name]

    if not alert_families <= read_families:
        missing_families = ", ".join(sorted(alert_families))
        return ["%s: does not read %s, the family of %s" % (title, missing_families, alert_name)]

    return []


def limit_problems(title, panel, rules):
    watching_alerts = rules_watching(coloured_family(panel), rules)

    if watching_alerts:
        return ["%s: limit: on a family %s watches; bind it with alert:" % (title, ", ".join(watching_alerts))]

    return []


def problems_of(panel, rules):
    title = panel.get("title", "(untitled)")
    description = panel.get("description") or ""
    alert_name = header_value(description, "alert")
    limit = header_value(description, "limit")

    if alert_name is None and limit is None:
        return ["%s: coloured, but names neither alert: nor limit:" % title]

    if alert_name is not None:
        return alert_problems(title, alert_name, rules, panel_families(panel))

    return limit_problems(title, panel, rules)


def main():
    rule_path = sys.argv[1]
    dashboard_paths = sys.argv[2:]
    rules = checked_alert_rules(rule_path)
    coloured_panels = 0

    for dashboard_path in dashboard_paths:
        dashboard = loaded_dashboard(dashboard_path)

        for panel in every_panel(dashboard):
            if not is_threshold_coloured(panel):
                continue

            coloured_panels += 1

            for problem in problems_of(panel, rules):
                print("%s: %s" % (dashboard_path, problem))

    if coloured_panels == 0:
        fail_unreadable("no threshold-coloured panel in %s" % " ".join(dashboard_paths))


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
    printf 'usage: %s [rules.yml dashboard...]\n' "$0" >&2
    exit "${USAGE_ERROR}"
  fi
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
  local rule_file="${DEFAULT_RULE_FILE}"
  local dashboards=()
  local dashboard
  local dashboard_list
  local unbound_panels
  local check_status=0

  require_valid_arguments "$@"

  if [ "$#" -ge 2 ]; then
    rule_file="$1"
    shift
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
    exit "${USAGE_ERROR}"
  fi

  unbound_panels="$(python3 -c "${UNBOUND_PANELS}" "${rule_file}" "${dashboards[@]}")" || check_status=$?

  if [ "${check_status}" -ne 0 ]; then
    log_error "the dashboards or ${rule_file} could not be read (exit ${check_status})"
    exit "${check_status}"
  fi

  if [ -n "${unbound_panels}" ]; then
    log_error "threshold-coloured panels not bound to the alert rules of ${rule_file}:"
    while IFS= read -r unbound_panel; do
      printf '  %s\n' "${unbound_panel}" >&2
    done <<< "${unbound_panels}"
    exit 1
  fi

  log_ok "every threshold-coloured panel names its alert rule or a limit no rule watches"
}

main "$@"
