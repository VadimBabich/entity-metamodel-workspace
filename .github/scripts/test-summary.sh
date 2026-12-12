#!/usr/bin/env bash
#
# Writes the CI job summary as Markdown on stdout: tests per phase, the slowest test classes, the Spring contexts
# the integration tests loaded, and the merged coverage. It reports and never judges; it fails only when a report it
# needs is missing or unreadable, so an empty summary cannot pass for a good one.
#
# Usage:
#   test-summary.sh                 # workspace-app
#   test-summary.sh <module-dir>

set -euo pipefail

readonly DEFAULT_MODULE='workspace-app'
readonly SLOWEST_CLASS_COUNT=10

# argv: module directory, slowest-class count. Prints the summary; exits 1 when a report is missing or does not parse.
readonly RENDER_SUMMARY='
import csv
import glob
import os
import sys
import xml.etree.ElementTree as ElementTree
from dataclasses import dataclass

PHASES = (
    ("Unit (Surefire)", "Unit", "surefire-reports"),
    ("Integration (Failsafe)", "Integration", "failsafe-reports"),
)
COVERAGE_COLUMNS = ("LINE_COVERED", "LINE_MISSED", "BRANCH_COVERED", "BRANCH_MISSED")


@dataclass(frozen=True)
class TimedClass:
    seconds: float
    class_name: str
    phase_name: str


@dataclass(frozen=True)
class Phase:
    title: str
    short_name: str
    suites: tuple

    def total_of(self, attribute):
        total = 0

        for suite in self.suites:
            total += int(suite.get(attribute, "0"))

        return total

    def seconds(self):
        phase_seconds = 0.0

        for suite in self.suites:
            phase_seconds += suite_seconds(suite)

        return phase_seconds

    def timed_classes(self):
        timed_classes = []

        for suite in self.suites:
            timed_classes.append(TimedClass(suite_seconds(suite), suite.get("name"), self.short_name))

        return timed_classes


def fail(message):
    print("ERROR %s" % message, file=sys.stderr)
    sys.exit(1)


def suite_seconds(suite):
    reported_time = suite.get("time", "0")
    return float(reported_time.replace(",", ""))


def read_suites(report_dir):
    suites = []
    report_paths = sorted(glob.glob(os.path.join(report_dir, "TEST-*.xml")))

    for report_path in report_paths:
        try:
            suite = ElementTree.parse(report_path).getroot()
        except ElementTree.ParseError as error:
            fail("%s does not parse: %s" % (report_path, error))

        suites.append(suite)

    return tuple(suites)


def read_phases(target):
    phases = []

    for title, short_name, report_folder in PHASES:
        suites = read_suites(os.path.join(target, report_folder))
        phases.append(Phase(title, short_name, suites))

    return phases


def slowest_classes(phases, slowest_class_count):
    timed_classes = []

    for phase in phases:
        timed_classes.extend(phase.timed_classes())

    ranked_classes = sorted(
        timed_classes,
        key=lambda timed_class: (timed_class.seconds, timed_class.class_name, timed_class.phase_name),
        reverse=True)

    return ranked_classes[:slowest_class_count]


def cache_statistics(cache_file):
    statistics = {}

    with open(cache_file) as statistics_file:
        for pair in statistics_file.read().split():
            key, _, number = pair.partition("=")
            statistics[key] = number

    return statistics


def coverage_totals(coverage_csv):
    totals = dict.fromkeys(COVERAGE_COLUMNS, 0)

    with open(coverage_csv, newline="") as csv_file:
        try:
            for row in csv.DictReader(csv_file):
                for column in COVERAGE_COLUMNS:
                    totals[column] += int(row[column])
        except (KeyError, ValueError) as error:
            fail("%s is not a JaCoCo CSV report: %r" % (coverage_csv, error))

    return totals


def ratio(covered, missed):
    total = covered + missed

    if total == 0:
        return "none measured"

    covered_percent = 100.0 * covered / total
    return "%d of %d (%.1f %%)" % (covered, total, covered_percent)


def print_tests(phases):
    print("## Tests")
    print()
    print("| Phase | Tests | Failures | Errors | Skipped | Time |")
    print("|---|---|---|---|---|---|")

    for phase in phases:
        tests = phase.total_of("tests")
        failures = phase.total_of("failures")
        errors = phase.total_of("errors")
        skipped = phase.total_of("skipped")

        print("| %s | %d | %d | %d | %d | %.1f s |" % (phase.title, tests, failures, errors, skipped, phase.seconds()))

    print()


def print_time_report(slowest):
    print("### Time report")
    print()
    print("Reported only; nothing fails on time.")
    print()
    print("| Slowest test classes | Phase | Time |")
    print("|---|---|---|")

    for timed_class in slowest:
        print("| %s | %s | %.1f s |" % (timed_class.class_name, timed_class.phase_name, timed_class.seconds))

    print()


def print_contexts(cache_file):
    print("### Spring contexts")
    print()

    if not os.path.isfile(cache_file):
        print("No statistics: ContextBudgetCheck did not run.")
        print()
        return

    statistics = cache_statistics(cache_file)
    configurations = statistics.get("configurations", "?")
    budget = statistics.get("budget", "?")
    jvms = statistics.get("jvms", "?")

    print("| Context configurations | Budget | JVMs |")
    print("|---|---|---|")
    print("| %s | %s | %s |" % (configurations, budget, jvms))
    print()


def print_coverage(coverage_csv):
    print("### Coverage")
    print()

    if not os.path.isfile(coverage_csv):
        print("No coverage: the build stopped before the integration phase.")
        return

    totals = coverage_totals(coverage_csv)
    lines = ratio(totals["LINE_COVERED"], totals["LINE_MISSED"])
    branches = ratio(totals["BRANCH_COVERED"], totals["BRANCH_MISSED"])

    print("Merged unit and integration coverage of hand-written code; reported only.")
    print()
    print("| Lines | Branches |")
    print("|---|---|")
    print("| %s | %s |" % (lines, branches))


def main():
    module_dir = sys.argv[1]
    slowest_class_count = int(sys.argv[2])
    target = os.path.join(module_dir, "target")
    cache_file = os.path.join(target, "context-cache.txt")
    coverage_csv = os.path.join(target, "site", "jacoco-aggregate", "jacoco.csv")

    phases = read_phases(target)
    slowest = slowest_classes(phases, slowest_class_count)

    if not slowest:
        fail("no test reports under %s" % target)

    integration_phase = phases[1]

    if integration_phase.suites and not os.path.isfile(coverage_csv):
        fail("no coverage report at %s" % coverage_csv)

    print_tests(phases)
    print_time_report(slowest)
    print_contexts(cache_file)
    print_coverage(coverage_csv)


main()
'

log_error() {
  printf 'ERROR %s\n' "$1" >&2
}

main() {
  local module_dir="${1:-${DEFAULT_MODULE}}"
  local summary

  if [ ! -d "${module_dir}" ]; then
    log_error "no module directory ${module_dir}"
    exit 1
  fi

  if ! summary="$(python3 -c "${RENDER_SUMMARY}" "${module_dir}" "${SLOWEST_CLASS_COUNT}")"; then
    exit 1
  fi

  printf '%s\n' "${summary}"
}

main "$@"
