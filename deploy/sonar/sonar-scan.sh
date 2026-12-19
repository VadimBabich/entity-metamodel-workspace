#!/usr/bin/env bash
#
# Scans the repository with a throwaway SonarQube Community Build: starts it in one container published on
# 127.0.0.1, replaces the default admin password with a random one, compiles the modules and analyses them through
# the Maven scanner, and writes target/sonar/report.json. From any directory:
#
#   deploy/sonar/sonar-scan.sh
#
# Removes the container and its volumes when it ends, also after a failure, and first of all one a killed run left.
# The image stays. Needs docker, curl and python3; the first run pulls the image (about 1 GB) and the scanner.
# Exits 0 without findings, 1 with findings, 2 when the scan could not run or its container could not be removed.

set -euo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
repository_root="$(cd "${script_dir}/../.." && pwd)"
readonly REPOSITORY_ROOT="${repository_root}"

readonly FINDINGS=1
readonly COULD_NOT_RUN=2
readonly SONARQUBE_IMAGE='sonarqube:26.12.0.136340-community'
readonly SCANNER_GOAL='org.sonarsource.scanner.maven:sonar-maven-plugin:5.9.0.7382:sonar'
readonly CONTAINER_NAME='workspace-sonar-scan'
readonly PROJECT_KEY='entity-metamodel-workspace'
readonly REPORT_PATH='target/sonar/report.json'
readonly SCANNER_TASK_FILE='target/sonar/report-task.txt'
readonly ADMIN_LOGIN='admin'
# SonarQube ships with it; it is replaced before anything else is asked of the server.
readonly SHIPPED_ADMIN_PASSWORD='admin'
readonly START_ATTEMPTS=100
readonly TASK_ATTEMPTS=100
readonly RETRY_INTERVAL_SECONDS=3
readonly CONNECT_TIMEOUT_SECONDS=5
readonly REQUEST_TIMEOUT_SECONDS=30

# The fixed prefix satisfies SonarQube's password rule: upper case, lower case, a digit and a special character.
readonly RANDOM_PASSWORD='
import secrets
print("Aa1!" + secrets.token_hex(24))
'

# argv: the member to print. stdin: a JSON object. Prints nothing when the member is missing or stdin is not JSON.
readonly JSON_MEMBER='
import json, sys
try:
    answer = json.load(sys.stdin)
except ValueError:
    sys.exit(0)
member = answer
for name in sys.argv[1].split("."):
    if not isinstance(member, dict) or name not in member:
        sys.exit(0)
    member = member[name]
print(member)
'

# argv: the server, the project key, the report path, the image. stdin: the admin password. Writes the report and
# prints the number of findings. A list the server cut short fails: a report of some findings would read as all.
readonly WRITE_REPORT='
import base64, json, sys, urllib.error, urllib.parse, urllib.request

PAGE_SIZE = 500

server, project_key, report_path, image = sys.argv[1:5]
password = sys.stdin.readline().rstrip("\n")
authorization = "Basic " + base64.b64encode(("admin:" + password).encode()).decode()


def answer_of(path, **parameters):
    url = server + path + "?" + urllib.parse.urlencode(parameters)
    request = urllib.request.Request(url, headers={"Authorization": authorization})
    try:
        with urllib.request.urlopen(request, timeout=60) as response:
            return json.load(response)
    except (urllib.error.URLError, ValueError) as error:
        sys.exit("%s was not read: %s" % (path, error))


def every_page_of(path, member, **parameters):
    listed = []
    page_number = 1
    while True:
        page = answer_of(path, p=page_number, ps=PAGE_SIZE, **parameters)
        listed.extend(page[member])
        total = page["paging"]["total"]
        if len(page[member]) < PAGE_SIZE or len(listed) >= total:
            break
        page_number += 1
    if len(listed) != total:
        sys.exit("%s listed %d of %d: the report would be incomplete" % (path, len(listed), total))
    return listed


def file_of(component):
    return component.split(":", 1)[1] if ":" in component else component


def issue_of(issue):
    return {
        "rule": issue["rule"],
        "severity": issue.get("severity"),
        "type": issue.get("type"),
        "impacts": issue.get("impacts", []),
        "file": file_of(issue["component"]),
        "line": issue.get("line"),
        "message": issue.get("message"),
    }


def hotspot_of(hotspot):
    return {
        "rule": hotspot.get("ruleKey"),
        "category": hotspot.get("securityCategory"),
        "probability": hotspot.get("vulnerabilityProbability"),
        "file": file_of(hotspot["component"]),
        "line": hotspot.get("line"),
        "message": hotspot.get("message"),
    }


def analysed_files_of(components):
    counted = {"main": {}, "test": {}}
    for component in components:
        scope = "test" if component["qualifier"] == "UTS" else "main"
        language = component.get("language", "none")
        counted[scope][language] = counted[scope].get(language, 0) + 1
    return counted


def profile_of(profile):
    return {
        "language": profile["language"],
        "name": profile["name"],
        "activeRules": profile["activeRuleCount"],
    }


issues = every_page_of("/api/issues/search", "issues", components=project_key, issueStatuses="OPEN,CONFIRMED")
hotspots = every_page_of("/api/hotspots/search", "hotspots", project=project_key, status="TO_REVIEW")
gate = answer_of("/api/qualitygates/project_status", projectKey=project_key)
measures = answer_of(
    "/api/measures/component",
    component=project_key,
    metricKeys="files,ncloc,ncloc_language_distribution,duplicated_lines_density")
profiles = answer_of("/api/qualityprofiles/search", project=project_key)
components = every_page_of("/api/components/tree", "components", component=project_key, qualifiers="FIL,UTS")
analysed_files = analysed_files_of(components)
analysed_languages = set(analysed_files["main"]) | set(analysed_files["test"])

if not analysed_files["main"].get("java"):
    sys.exit("the server holds no Java source of %s: nothing was examined" % project_key)

report = {
    "image": image,
    "qualityGate": gate["projectStatus"]["status"],
    "measures": {measure["metric"]: measure["value"] for measure in measures["component"]["measures"]},
    "analysedFiles": analysed_files,
    "profiles": [profile_of(profile) for profile in profiles["profiles"] if profile["language"] in analysed_languages],
    "issues": [issue_of(issue) for issue in issues],
    "hotspots": [hotspot_of(hotspot) for hotspot in hotspots],
}

with open(report_path, "w") as report_file:
    json.dump(report, report_file, indent=2)
    report_file.write("\n")

print(len(issues) + len(hotspots))
'

log_info() {
  printf '[sonar] %s\n' "$1" >&2
}

log_warn() {
  printf '[sonar] WARN: %s\n' "$1" >&2
}

fail() {
  printf '[sonar] NOT RUN: %s\n' "$1" >&2
  exit "${COULD_NOT_RUN}"
}

require_no_arguments() {
  if [ "$#" -gt 0 ]; then
    fail "takes no arguments, got $#; usage: $0"
  fi
}

require_tools() {
  local tool

  for tool in docker curl python3; do
    if ! command -v "${tool}" > /dev/null; then
      fail "${tool} is not on PATH"
    fi
  done

  if ! docker info > /dev/null 2>&1; then
    fail "Docker is unavailable; start it and run again"
  fi
}

# Prints the container's id, nothing when there is none.
scan_container_id() {
  docker ps -aq --filter "name=^/${CONTAINER_NAME}\$"
}

remove_leftover_container() {
  local leftover_id

  if ! leftover_id="$(scan_container_id)"; then
    fail "the containers could not be listed"
  fi

  if [ -z "${leftover_id}" ]; then
    return 0
  fi

  log_warn "removing the container ${CONTAINER_NAME} that an earlier run left"
  if ! docker rm -f -v "${CONTAINER_NAME}" > /dev/null; then
    fail "the leftover container was not removed; remove it with: docker rm -f -v ${CONTAINER_NAME}"
  fi
}

# The EXIT trap: keeps the scan's status unless the removal fails.
remove_scan_container() {
  local scan_status=$?

  if ! docker rm -f -v "${CONTAINER_NAME}" > /dev/null; then
    printf '[sonar] NOT RUN: %s was left behind; remove it with: docker rm -f -v %s\n' \
      "${CONTAINER_NAME}" "${CONTAINER_NAME}" >&2
    exit "${COULD_NOT_RUN}"
  fi

  log_info "the container ${CONTAINER_NAME} and its volumes are removed"
  exit "${scan_status}"
}

# The port is Docker's choice, so the scan needs no free port of its own.
start_sonarqube() {
  if ! docker run -d --name "${CONTAINER_NAME}" \
    -p '127.0.0.1::9000' \
    -e 'SONAR_ES_BOOTSTRAP_CHECKS_DISABLE=true' \
    "${SONARQUBE_IMAGE}" > /dev/null; then
    fail "${SONARQUBE_IMAGE} did not start"
  fi
}

# Prints the server's URL on the host.
published_url() {
  local published_address

  if ! published_address="$(docker port "${CONTAINER_NAME}" 9000/tcp)"; then
    fail "the published port of ${CONTAINER_NAME} could not be read"
  fi

  if [ -z "${published_address}" ]; then
    fail "${CONTAINER_NAME} published no port"
  fi

  printf 'http://%s' "${published_address%%$'\n'*}"
}

# $1: login:password, read by curl from stdin so that it is in no process list. $2…: curl arguments.
# Prints the body; fails on a status of 400 or more.
sonar_call() {
  local credentials="$1"
  shift

  curl -sS --fail \
    --connect-timeout "${CONNECT_TIMEOUT_SECONDS}" \
    --max-time "${REQUEST_TIMEOUT_SECONDS}" \
    -K - "$@" <<< "user = \"${credentials}\""
}

wait_until_up() {
  local server="$1"
  local attempt
  local status_answer
  local server_status=''

  for ((attempt = 1; attempt <= START_ATTEMPTS; attempt++)); do
    # A refused connection is expected while the server starts; the loop's end reports a server that never came up.
    status_answer="$(curl -s --max-time "${CONNECT_TIMEOUT_SECONDS}" "${server}/api/system/status")" || true
    server_status="$(printf '%s' "${status_answer}" | python3 -c "${JSON_MEMBER}" status)"

    if [ "${server_status}" = 'UP' ]; then
      log_info "SonarQube is up at ${server}"
      return 0
    fi

    sleep "${RETRY_INTERVAL_SECONDS}"
  done

  fail "SonarQube was not up after $((START_ATTEMPTS * RETRY_INTERVAL_SECONDS)) s (last status '${server_status}'); docker logs ${CONTAINER_NAME} says why, before this script removes it"
}

replace_shipped_password() {
  local server="$1"
  local new_password="$2"

  # The new password goes in the body from stdin, like the credentials.
  if ! curl -sS --fail \
    --connect-timeout "${CONNECT_TIMEOUT_SECONDS}" \
    --max-time "${REQUEST_TIMEOUT_SECONDS}" \
    -K - -X POST "${server}/api/users/change_password" > /dev/null << CURL_CONFIG
user = "${ADMIN_LOGIN}:${SHIPPED_ADMIN_PASSWORD}"
data = "login=${ADMIN_LOGIN}&previousPassword=${SHIPPED_ADMIN_PASSWORD}&password=${new_password}"
CURL_CONFIG
  then
    fail "the shipped admin password was not replaced"
  fi

  log_info "the shipped admin password is replaced by a random one"
}

# Prints a token that may analyse any project and read nothing.
analysis_token() {
  local server="$1"
  local admin_password="$2"
  local token_answer
  local token

  if ! token_answer="$(sonar_call "${ADMIN_LOGIN}:${admin_password}" -X POST "${server}/api/user_tokens/generate" \
    --data-urlencode 'name=sonar-scan' \
    --data-urlencode 'type=GLOBAL_ANALYSIS_TOKEN')"; then
    fail "no analysis token was generated"
  fi

  token="$(printf '%s' "${token_answer}" | python3 -c "${JSON_MEMBER}" token)"
  if [ -z "${token}" ]; then
    fail "the token answer held no token"
  fi

  printf '%s' "${token}"
}

# The scanner reads the token from its environment. -q leaves Maven's errors and nothing else.
compile_and_analyse() {
  local server="$1"
  local token="$2"

  log_info "compiling and analysing; this takes a few minutes"
  if ! SONAR_TOKEN="${token}" ./mvnw -B -ntp -q test-compile "${SCANNER_GOAL}" \
    "-Dsonar.host.url=${server}" \
    "-Dsonar.projectKey=${PROJECT_KEY}" \
    '-Dsonar.maven.scanAll=true' >&2; then
    fail "the build or the scanner failed; its output is above"
  fi
}

# Prints the id of the server-side task that turns the scanner's upload into findings.
uploaded_task_id() {
  local task_line
  local grep_status=0

  if [ ! -s "${SCANNER_TASK_FILE}" ]; then
    fail "the scanner left no ${SCANNER_TASK_FILE}"
  fi

  task_line="$(grep '^ceTaskId=' "${SCANNER_TASK_FILE}")" || grep_status=$?
  if [ "${grep_status}" -ne 0 ]; then
    fail "${SCANNER_TASK_FILE} names no ceTaskId (grep exit ${grep_status})"
  fi

  printf '%s' "${task_line#ceTaskId=}"
}

wait_until_processed() {
  local server="$1"
  local admin_password="$2"
  local task_id="$3"
  local attempt
  local task_answer
  local task_status=''

  for ((attempt = 1; attempt <= TASK_ATTEMPTS; attempt++)); do
    if ! task_answer="$(sonar_call "${ADMIN_LOGIN}:${admin_password}" "${server}/api/ce/task?id=${task_id}")"; then
      fail "the analysis task ${task_id} could not be read"
    fi

    task_status="$(printf '%s' "${task_answer}" | python3 -c "${JSON_MEMBER}" task.status)"
    case "${task_status}" in
      SUCCESS)
        return 0
        ;;
      FAILED | CANCELED)
        fail "the server ended the analysis task as ${task_status}"
        ;;
    esac

    sleep "${RETRY_INTERVAL_SECONDS}"
  done

  fail "the analysis task was still '${task_status}' after $((TASK_ATTEMPTS * RETRY_INTERVAL_SECONDS)) s"
}

# Prints the number of findings.
write_report() {
  local server="$1"
  local admin_password="$2"

  if ! python3 -c "${WRITE_REPORT}" "${server}" "${PROJECT_KEY}" "${REPORT_PATH}" "${SONARQUBE_IMAGE}" \
    <<< "${admin_password}"; then
    fail "the report was not written"
  fi
}

main() {
  local server
  local admin_password
  local token
  local task_id
  local finding_count

  require_no_arguments "$@"
  require_tools
  cd "${REPOSITORY_ROOT}"

  remove_leftover_container
  trap remove_scan_container EXIT
  start_sonarqube

  server="$(published_url)"
  wait_until_up "${server}"

  if ! admin_password="$(python3 -c "${RANDOM_PASSWORD}")"; then
    fail "no password was generated"
  fi
  replace_shipped_password "${server}" "${admin_password}"
  token="$(analysis_token "${server}" "${admin_password}")"

  compile_and_analyse "${server}" "${token}"
  task_id="$(uploaded_task_id)"
  wait_until_processed "${server}" "${admin_password}" "${task_id}"

  finding_count="$(write_report "${server}" "${admin_password}")"
  printf '%s findings; report: %s\n' "${finding_count}" "${REPORT_PATH}"

  if [ "${finding_count}" -gt 0 ]; then
    exit "${FINDINGS}"
  fi
}

main "$@"
