#!/usr/bin/env bash
#
# Checks the committed Prometheus configuration and alert rules with promtool from the image compose runs, then
# runs the rules' unit tests: a rule that never fires, or fires before its `for`, passes `check config` alone.
#
# Usage:
#   check-prometheus-rules.sh
set -euo pipefail

readonly COMPOSE_FILE='deploy/compose/compose.yaml'
readonly PROMETHEUS_DIR='deploy/compose/prometheus'
readonly RULE_TESTS='rules/workspace.test.yml'
readonly MOUNTED_DIR='/etc/prometheus'
readonly PROMETHEUS_IMAGE_LINE='^[[:space:]]*image:[[:space:]]*prom/prometheus:'

log_ok() {
  printf 'OK    %s\n' "$1"
}

log_error() {
  printf 'ERROR %s\n' "$1" >&2
}

require_no_arguments() {
  if [ "$#" -ne 0 ]; then
    printf 'usage: %s\n' "$0" >&2
    exit 2
  fi
}

prometheus_image() {
  local image_line
  local grep_status=0

  image_line="$(grep -E "${PROMETHEUS_IMAGE_LINE}" "${COMPOSE_FILE}")" || grep_status=$?

  if [ "${grep_status}" -ne 0 ]; then
    log_error "no prom/prometheus image in ${COMPOSE_FILE} (grep exit ${grep_status})"
    return 1
  fi

  printf '%s\n' "${image_line}" | sed -E 's/^[[:space:]]*image:[[:space:]]*//'
}

promtool() {
  local image="$1"
  shift

  docker run --rm --volume "${PWD}/${PROMETHEUS_DIR}:${MOUNTED_DIR}:ro" --workdir "${MOUNTED_DIR}" \
    --entrypoint promtool "${image}" "$@"
}

main() {
  local image

  require_no_arguments "$@"

  if ! image="$(prometheus_image)"; then
    exit 1
  fi

  if ! promtool "${image}" check config "${MOUNTED_DIR}/prometheus.yml"; then
    log_error "promtool check config failed for ${PROMETHEUS_DIR}/prometheus.yml"
    exit 1
  fi
  log_ok "the Prometheus configuration and its rule files load (${image})"

  if ! promtool "${image}" test rules "${RULE_TESTS}"; then
    log_error "the alert rules do not behave as ${PROMETHEUS_DIR}/${RULE_TESTS} expects"
    exit 1
  fi
  log_ok "the alert rules pass their unit tests"
}

main "$@"
