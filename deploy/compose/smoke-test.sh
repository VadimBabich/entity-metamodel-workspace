#!/usr/bin/env bash
#
# End-to-end check of the local stack on the demonstration data it seeds: identities, access, writes, the audit trail,
# file contents, logs, metrics, alert rules and dashboards. Run after `./mvnw -B package -DskipTests`, from any
# directory:
#
#   deploy/compose/smoke-test.sh
#
# Leaves the stack running; a second run reaches the same end state. Remove it with
# `docker compose -f deploy/compose/compose.yaml --profile app --profile observability down -v`.
# Exits 1 when a check fails, 2 when given arguments.

set -euo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
readonly SCRIPT_DIR="${script_dir}"
repository_root="$(cd "${SCRIPT_DIR}/../.." && pwd)"
readonly REPOSITORY_ROOT="${repository_root}"

source "${SCRIPT_DIR}/keycloak-tokens.sh"

readonly USAGE_ERROR=2
readonly COMPOSE_FILE='deploy/compose/compose.yaml'
readonly COMPOSE=(docker compose -f "${COMPOSE_FILE}" --profile app --profile observability)
readonly PACKAGED_JAR_PATTERN='workspace-app/target/workspace-app-*.jar'
readonly API_URL='http://localhost:8080'
readonly PROMETHEUS_URL='http://localhost:9090'
readonly MANAGEMENT_URL='http://localhost:9091'
readonly GRAFANA_URL='http://localhost:3000'
readonly TOP_LEVEL_PATH='/api/v1/top-level-folders'
readonly AUDIT_TRAIL_PATH='/api/v1/audit-records'
readonly ATTEMPTS=60
readonly TOKEN_LESS_BURST=40
# Twice workspace.security-events.unauthenticated-lines-per-minute, the application's default.
readonly TOKEN_LESS_LINES_IN_TWO_MINUTES=20
readonly DISABLED_USER_REASON='the user is disabled'
# The refusal itself, not the line that reports a minute's held-back count with the same reason.
readonly TOKEN_LESS_REFUSAL_LINE='"message":"A token was refused".*"reason":"no bearer token"'
readonly RETRY_INTERVAL_SECONDS=2
readonly LOG_ATTEMPTS=3
readonly UNKNOWN_FOLDER_ID=9007199254740991
readonly CLIENT_TRACE_ID='0af7651916cd43dd8448eb211c80319c'
readonly CLIENT_TRACEPARENT="00-${CLIENT_TRACE_ID}-b7ad6b7169203331-01"
readonly ACME_TOP_LEVEL_FOLDERS=3
readonly GLOBEX_TOP_LEVEL_FOLDERS=1
readonly HANDBOOK_ITEMS='FOLDER:drafts,FILE:brief.txt,FILE:budget.txt'
readonly WRITTEN_FOLDER_NAME='smoke-test'
readonly PURGED_FOLDER_NAME='smoke-purge'
readonly COPIED_FILE_NAME='brief.txt'
readonly MERGE_PATCH='application/merge-patch+json'
readonly READ_FOR_EVERYONE='{"policies": [{"attributes": {}, "level": "READ"}]}'
readonly SMALLEST_STORAGE_LIMIT=1
readonly DEFAULT_STORAGE_LIMIT='null'
readonly NO_POLICIES='{"policies": []}'

readonly DOCUMENTATION_PATHS=(
  /openapi/workspace.yaml
  /docs/index.html
  /docs/swagger-initializer.js
  /webjars/swagger-ui/swagger-ui-bundle.js
  /webjars/swagger-ui/swagger-ui-standalone-preset.js
  /webjars/swagger-ui/swagger-ui.css
)

# username, company, top level as name=read sorted by name.
readonly LISTINGS=(
  'alice acme handbook=false,projects=true'
  'carol acme handbook=false,projects=false,unshared=false'
  'dave acme handbook=false,projects=true'
  'erin acme handbook=false,projects=true'
  'frank acme handbook=true,projects=true'
  'ivan acme handbook=false,projects=false'
  'bob globex globex-projects=true'
)

readonly NAMES_AND_READ='
import json, sys

page = json.load(sys.stdin)
entries = []

for item in page["items"]:
    readable = str(item["capabilities"]["read"]).lower()
    entries.append(item["name"] + "=" + readable)

print(",".join(sorted(entries)))
'

readonly ITEMS_IN_ORDER='
import json, sys

page = json.load(sys.stdin)
entries = []

for item in page["items"]:
    entries.append(item["kind"] + ":" + item["name"])

print(",".join(entries))
'

readonly TREE_FOLDERS='
import json, sys

tree = json.load(sys.stdin)
entries = []

for folder in tree["folders"]:
    entries.append(folder["name"] + "@" + str(folder["depth"]))

truncated = str(tree["truncated"]).lower()
print(",".join(entries) + " truncated=" + truncated)
'

readonly ID_OF_THE_NAMED_ITEM='
import json, sys

wanted_name = sys.argv[1]
page = json.load(sys.stdin)
named_items = []

for item in page["items"]:
    if item["name"] == wanted_name:
        named_items.append(item)

if len(named_items) != 1:
    sys.exit("expected one item named " + wanted_name + ", found " + str(len(named_items)))

print(named_items[0]["id"])
'

readonly ID_OF_THE_WRITTEN_FOLDER='
import json
import sys


def main():
    answer = json.load(sys.stdin)
    folder_id = answer.get("id")

    if folder_id is None:
        folder_id = answer.get("existingItemId")

    if folder_id is None:
        sys.exit("the answer names neither a created folder nor the one that holds the name")

    print(folder_id)


main()
'

readonly OPERATION_ID='
import json, sys
print(json.load(sys.stdin)["id"])
'

# stdin: an item. Prints its id, unless it is no plain text file.
readonly UPLOADED_TEXT_FILE_ID='
import json, sys

item = json.load(sys.stdin)

if item.get("contentType") != "text/plain" or item.get("mediaKind") != "TEXT":
    sys.exit("the uploaded file is described as %s" % json.dumps(item))

print(item["id"])
'

# stdout: a PNG of 600 by 300 pixels in one colour.
readonly PNG_IMAGE='
import struct, sys, zlib

WIDTH, HEIGHT = 600, 300

def chunk(kind, data):
    body = kind + data
    return struct.pack(">I", len(data)) + body + struct.pack(">I", zlib.crc32(body))

row = b"\x00" + b"\x20\x60\xa0" * WIDTH

sys.stdout.buffer.write(
    b"\x89PNG\r\n\x1a\n"
    + chunk(b"IHDR", struct.pack(">IIBBBBB", WIDTH, HEIGHT, 8, 2, 0, 0, 0))
    + chunk(b"IDAT", zlib.compress(row * HEIGHT))
    + chunk(b"IEND", b""))
'

# stdin: an item. Prints its id, unless it is no PNG image.
readonly UPLOADED_IMAGE_ID='
import json, sys

item = json.load(sys.stdin)

if item.get("contentType") != "image/png" or item.get("mediaKind") != "IMAGE":
    sys.exit("the uploaded image is described as %s" % json.dumps(item))

print(item["id"])
'

# stdin: an item. Prints the stated size of its thumbnail.
readonly STATED_THUMBNAIL_SIZE='
import json, sys

thumbnail = json.load(sys.stdin).get("thumbnail")

if thumbnail is None:
    sys.exit("the item states no thumbnail")

print("%dx%d" % (thumbnail["width"], thumbnail["height"]))
'

# stdin: an item's tags. Prints the id of the tag of the given name, which must be the only tag.
readonly ID_OF_THE_ONLY_TAG='
import json, sys

wanted_name = sys.argv[1]
tags = json.load(sys.stdin)["tags"]

if len(tags) != 1 or tags[0]["name"] != wanted_name:
    sys.exit("expected the one tag %s, found %s" % (wanted_name, json.dumps(tags)))

print(tags[0]["id"])
'

# stdin: a page. Prints the names of its items on one line, separated by commas.
readonly NAMES_ON_THE_PAGE='
import json, sys

names = []

for item in json.load(sys.stdin)["items"]:
    names.append(item["name"])

print(",".join(names))
'

# stdin: a problem. Prints the last segment of its type and whose limit it names.
readonly REFUSED_BY_LIMIT='
import json, sys

problem = json.load(sys.stdin)
print("%s %s" % (problem["type"].rsplit("/", 1)[-1], problem.get("scope")))
'

# stdin: a problem. Prints the request's trace id.
readonly TRACE_ID_OF_THE_PROBLEM='
import json, sys
print(json.load(sys.stdin)["traceId"])
'

# stdin: a page of audit records. argv: a name. Prints how many of them gave an item that name.
readonly RENAMES_TO='
import json, sys

new_name = sys.argv[1]
renames = 0

for record in json.load(sys.stdin)["items"]:
    for change in record["changes"]:
        if change["name"] == "name" and change.get("new") == new_name:
            renames += 1

print(renames)
'

# stdin: a page of audit records. argv: a trace id. Prints who was refused in that request, and why.
readonly REFUSALS_IN_THE_REQUEST='
import json, sys

trace_id = sys.argv[1]
refusals = []

for record in json.load(sys.stdin)["items"]:
    if record.get("requestId") == trace_id and record["outcome"] == "REFUSED":
        refusals.append(record["actor"]["subject"] + " " + record["problemCode"])

print(",".join(refusals))
'

readonly OPERATION_STATE='
import json, sys
print(json.load(sys.stdin)["state"])
'

readonly ITEM_CAPABILITY='
import json, sys
capability = json.load(sys.stdin)["capabilities"][sys.argv[1]]
print(str(capability).lower())
'

readonly ITEM_IDS='
import json, sys

page = json.load(sys.stdin)

for item in page["items"]:
    print(item["id"])
'

readonly NEXT_CURSOR='
import json, sys
print(json.load(sys.stdin).get("nextCursor", ""))
'

readonly SCRAPE_TARGET_HEALTH='
import json, sys

response = json.load(sys.stdin)
active_targets = response["data"]["activeTargets"]

if not active_targets:
    print("none")
    sys.exit(0)

print(active_targets[0]["health"])
'

# stdin: /api/v1/rules. Prints the alert names; exits 3 while a rule is not evaluated yet, and 1 naming any alert
# that fails to evaluate or fires.
readonly HEALTHY_ALERT_NAMES='
import json, sys

NOT_EVALUATED_YET = 3

response = json.load(sys.stdin)
unhealthy_rules = []
any_rule_not_evaluated = False

for group in response["data"]["groups"]:
    for rule in group["rules"]:
        if rule["type"] != "alerting":
            continue

        alert_name = rule["name"]
        rule_health = rule["health"]
        print(alert_name)

        if rule_health == "unknown":
            any_rule_not_evaluated = True
        elif rule_health != "ok":
            unhealthy_rules.append("%s does not evaluate: %s" % (alert_name, rule.get("lastError", "")))
        elif rule["state"] == "firing":
            unhealthy_rules.append("%s fires on a healthy stack" % alert_name)

if unhealthy_rules:
    print("; ".join(unhealthy_rules), file=sys.stderr)
    sys.exit(1)

if any_rule_not_evaluated:
    sys.exit(NOT_EVALUATED_YET)
'

readonly REFUSED_REQUEST_LINE='
import json
import sys

SERVICE_MEMBERS = ("name", "version", "environment")


def check_first_line(first_line):
    service = first_line["service"]

    for member in SERVICE_MEMBERS:
        if not service.get(member):
            sys.exit("the first line has no service." + member)

    service_node = service.get("node", {})

    if not service_node.get("name"):
        sys.exit("the first line has no service.node.name")

    if not first_line["@timestamp"].endswith("Z"):
        sys.exit("the first line has no UTC timestamp")

    log_fields = first_line.get("log", {})

    if not log_fields.get("level") or not log_fields.get("logger"):
        sys.exit("the first line has no log.level or log.logger")

    ecs_fields = first_line.get("ecs", {})

    if not first_line.get("message") or not ecs_fields.get("version"):
        sys.exit("the first line has no message or ecs.version")


def refusal_lines(lines, refusal_reason):
    refusals = []

    for line in lines:
        if not line.startswith("{"):
            continue

        log_line = json.loads(line)
        event = log_line.get("event", {})

        if event.get("reason") == refusal_reason:
            refusals.append(log_line)

    return refusals


def main():
    expected_refusals = int(sys.argv[1])
    expected_trace_id = sys.argv[2]
    disabled_user_reason = sys.argv[3]

    lines = sys.stdin.read().splitlines()
    check_first_line(json.loads(lines[0]))

    refusals = refusal_lines(lines, disabled_user_reason)

    if len(refusals) != expected_refusals:
        sys.exit("expected " + str(expected_refusals) + " refusal lines, found " + str(len(refusals)))

    last_refusal = refusals[-1]
    refusal_trace_id = last_refusal.get("trace", {}).get("id")

    if refusal_trace_id != expected_trace_id:
        sys.exit("the refusal line carries trace.id " + str(refusal_trace_id)
                 + ", the request sent " + expected_trace_id)

    print(last_refusal["http"]["request"]["id"])


main()
'

log_info() {
  printf '[smoke] %s\n' "$1" >&2
}

fail() {
  printf '[smoke] FAILED: %s\n' "$1" >&2
  exit 1
}

on_one_line() {
  printf '%s' "$1" | tr '\n' ' '
}

require_no_arguments() {
  if [ "$#" -gt 0 ]; then
    printf '[smoke] FAILED: takes no arguments, got %s; usage: %s\n' "$#" "$0" >&2
    exit "${USAGE_ERROR}"
  fi
}

require_packaged_jar() {
  if ! compgen -G "${PACKAGED_JAR_PATTERN}" > /dev/null; then
    fail "no packaged jar at ${PACKAGED_JAR_PATTERN}; run ./mvnw -B package -DskipTests first"
  fi
}

start_stack() {
  if ! "${COMPOSE[@]}" up -d --build --wait; then
    fail "the stack did not start; docker compose ${COMPOSE_FILE} ps and its logs say which service"
  fi
}

reload_prometheus_configuration() {
  if ! "${COMPOSE[@]}" kill -s SIGHUP prometheus > /dev/null; then
    fail "Prometheus could not be told to re-read its mounted configuration"
  fi

  log_info "Prometheus re-read its mounted configuration; a running container keeps the one it started with"
}

run_seed() {
  local seed_service="$1"
  local seeded_data="$2"

  if ! "${COMPOSE[@]}" --profile seed run --rm "${seed_service}" > /dev/null; then
    fail "the seed ${seed_service} failed; its output above says why"
  fi

  log_info "${seeded_data} are seeded"
}

query_value() {
  "${COMPOSE[@]}" exec -T postgres psql -U workspace -d workspace -tAc "$1"
}

# Carol sees every top-level folder of acme, hidden ones included.
acme_folder_id() {
  local folder_name="$1"
  local carol_token
  local top_level_page
  local folder_id

  carol_token="$(token_for carol)"
  top_level_page="$(page_at carol "${carol_token}" "${TOP_LEVEL_PATH}?limit=100")"

  if ! folder_id="$(printf '%s' "${top_level_page}" | python3 -c "${ID_OF_THE_NAMED_ITEM}" "${folder_name}")"; then
    fail "carol's top level holds no single folder named ${folder_name}; the reason is above"
  fi

  if [[ ! "${folder_id}" =~ ^[A-Za-z0-9_-]+$ ]]; then
    fail "the id of ${folder_name} is not an identifier the contract admits: [${folder_id}]"
  fi

  printf '%s' "${folder_id}"
}

token_for() {
  local username="$1"
  local access_token

  if ! access_token="$(user_token "${username}")"; then
    fail "Keycloak issued no token for ${username}"
  fi

  printf '%s' "${access_token}"
}

token_in_company() {
  local username="$1"
  local company="$2"
  local access_token

  if ! access_token="$(user_token_in_company "${username}" "${company}")"; then
    fail "Keycloak issued no token for ${username} in ${company}"
  fi

  printf '%s' "${access_token}"
}

api_get() {
  local access_token="$1"
  local path="$2"

  http_call -H "Authorization: Bearer ${access_token}" "${API_URL}${path}"
}

page_at() {
  local username="$1"
  local access_token="$2"
  local path="$3"
  local api_response
  local response_status

  if ! api_response="$(api_get "${access_token}" "${path}")"; then
    fail "${username}'s GET ${path} did not complete"
  fi

  response_status="$(status_of "${api_response}")"
  expect_status "${username}'s GET ${path}" "${response_status}" 200

  body_of "${api_response}"
}

read_page() {
  local page_description="$1"
  local page_program="$2"
  local page_body="$3"
  local page_content

  if ! page_content="$(printf '%s' "${page_body}" | python3 -c "${page_program}" "${@:4}" 2> /dev/null)"; then
    fail "${page_description} is not the page the contract describes: [${page_body:0:200}]"
  fi

  printf '%s' "${page_content}"
}

anonymous_status_for() {
  local path="$1"
  local api_response

  if ! api_response="$(http_call "${API_URL}${path}")"; then
    fail "GET ${path} without a token did not complete"
  fi

  status_of "${api_response}"
}

status_for() {
  local path="$1"
  local access_token="$2"
  local api_response

  if ! api_response="$(api_get "${access_token}" "${path}")"; then
    fail "GET ${path} did not complete"
  fi

  status_of "${api_response}"
}

check_problem() {
  local username="$1"
  local access_token="$2"
  local path="$3"
  local expected_status="$4"
  local outcome

  if ! outcome="$(curl -sS -o /dev/null \
    --connect-timeout "${CONNECT_TIMEOUT_SECONDS}" --max-time "${REQUEST_TIMEOUT_SECONDS}" \
    -w '%{http_code} %{content_type}' -H "Authorization: Bearer ${access_token}" "${API_URL}${path}")"; then
    fail "${username}'s GET ${path} did not complete"
  fi

  if [ "${outcome}" != "${expected_status} application/problem+json" ]; then
    fail "${username}'s GET ${path} answered [${outcome}], expected a ${expected_status} problem"
  fi
}

check_not_found() {
  local username="$1"
  local access_token="$2"
  local folder_id="$3"

  check_problem "${username}" "${access_token}" "/api/v1/folders/${folder_id}/children" 404
}

is_one_of() {
  local wanted="$1"
  local candidate

  shift
  for candidate in "$@"; do
    if [ "${candidate}" = "${wanted}" ]; then
      return 0
    fi
  done

  return 1
}

check_unauthenticated_calls() {
  local scrape_status
  local anonymous_status
  local documentation_path

  scrape_status="$(anonymous_status_for /actuator/prometheus)"
  if [ "${scrape_status}" != "404" ]; then
    fail "the application port answered ${scrape_status} to the scrape path, expected 404"
  fi
  log_info "the application port serves no management endpoint (404)"

  anonymous_status="$(anonymous_status_for "${TOP_LEVEL_PATH}")"
  if [ "${anonymous_status}" != "401" ]; then
    fail "a call without a token answered ${anonymous_status}, expected 401"
  fi
  log_info "a call without a token is refused (401)"

  for documentation_path in "${DOCUMENTATION_PATHS[@]}"; do
    anonymous_status="$(anonymous_status_for "${documentation_path}")"
    if [ "${anonymous_status}" != "200" ]; then
      fail "${documentation_path} without a token answered ${anonymous_status}, expected 200"
    fi
  done
  log_info "the API document and Swagger UI are served without a token"
}

check_subtree_and_tree() {
  local handbook_id
  local frank_token
  local page
  local items
  local tree

  handbook_id="$(acme_folder_id handbook)"
  frank_token="$(token_for frank)"

  page="$(page_at frank "${frank_token}" "/api/v1/folders/${handbook_id}/descendants")"
  items="$(read_page "frank's handbook subtree" "${ITEMS_IN_ORDER}" "${page}")"
  if [ "${items}" != "${HANDBOOK_ITEMS}" ]; then
    fail "frank's handbook subtree lists [${items}], expected its subfolder first, then its two files by name"
  fi
  log_info "frank lists everything below the handbook"

  page="$(page_at frank "${frank_token}" "/api/v1/folders/${handbook_id}/tree")"
  tree="$(read_page "frank's handbook tree" "${TREE_FOLDERS}" "${page}")"
  if [ "${tree}" != "drafts@1 truncated=false" ]; then
    fail "frank's handbook tree is [${tree}], expected its one subfolder at level 1, not truncated"
  fi
  log_info "frank reads the handbook's folder tree"
}

# Prints the folder ids, one per line, for the cross-company check.
check_top_level() {
  local username="$1"
  local expected_listing="$2"
  local access_token
  local request
  local page
  local listing

  access_token="$(token_for "${username}")"

  for request in first second; do
    page="$(page_at "${username}" "${access_token}" "${TOP_LEVEL_PATH}")"
    listing="$(read_page "${username}'s ${request} top-level page" "${NAMES_AND_READ}" "${page}")"

    if [ "${listing}" != "${expected_listing}" ]; then
      fail "${username}'s ${request} top-level listing is [${listing}], expected [${expected_listing}]"
    fi
  done

  read_page "${username}'s top-level page" "${ITEM_IDS}" "${page}"
}

check_listings() {
  local entry
  local username
  local company
  local expected_listing
  local folder_ids
  local folder_id
  local acme_folder_ids=()
  local globex_folder_ids=()
  local bob_token

  for entry in "${LISTINGS[@]}"; do
    read -r username company expected_listing <<< "${entry}"
    folder_ids="$(check_top_level "${username}" "${expected_listing}")"

    while read -r folder_id; do
      if [ -z "${folder_id}" ]; then
        continue
      fi

      # bash 3.2 with set -u calls an empty array's expansion unbound; ${a[@]+"${a[@]}"} expands it to nothing.
      case "${company}" in
        acme)
          if ! is_one_of "${folder_id}" ${acme_folder_ids[@]+"${acme_folder_ids[@]}"}; then
            acme_folder_ids+=("${folder_id}")
          fi
          ;;
        globex)
          if ! is_one_of "${folder_id}" ${globex_folder_ids[@]+"${globex_folder_ids[@]}"}; then
            globex_folder_ids+=("${folder_id}")
          fi
          ;;
        *)
          fail "LISTINGS names an unknown company: ${company}"
          ;;
      esac
    done <<< "${folder_ids}"
  done

  if [ "${#acme_folder_ids[@]}" -ne "${ACME_TOP_LEVEL_FOLDERS}" ]; then
    fail "found ${#acme_folder_ids[@]} distinct acme folders, expected ${ACME_TOP_LEVEL_FOLDERS}"
  fi
  if [ "${#globex_folder_ids[@]}" -ne "${GLOBEX_TOP_LEVEL_FOLDERS}" ]; then
    fail "found ${#globex_folder_ids[@]} distinct globex folders, expected ${GLOBEX_TOP_LEVEL_FOLDERS}"
  fi
  log_info "every user lists exactly the folders the policies show them, with their role's read capability, twice"

  for folder_id in "${globex_folder_ids[@]}"; do
    if is_one_of "${folder_id}" "${acme_folder_ids[@]}"; then
      fail "bob, of globex, lists acme's folder ${folder_id}"
    fi
  done

  bob_token="$(token_for bob)"
  for folder_id in "${acme_folder_ids[@]}"; do
    check_not_found bob "${bob_token}" "${folder_id}"
  done
  log_info "bob, of globex, lists no acme folder and is answered 404 for each of them"
}

check_refused_without_role() {
  local heidi_token
  local heidi_rows

  heidi_token="$(token_for heidi)"
  check_problem heidi "${heidi_token}" "${TOP_LEVEL_PATH}" 403
  check_problem heidi "${heidi_token}" "/api/v1/folders/${UNKNOWN_FOLDER_ID}/children" 403

  if ! heidi_rows="$(query_value "select count(*) from app_user where username = 'heidi'")"; then
    fail "heidi's user rows could not be counted"
  fi
  if [ "${heidi_rows}" != "0" ]; then
    fail "heidi, refused for holding no role, has ${heidi_rows} user row(s), expected none"
  fi

  log_info "heidi, without the list role, is answered 403 on both listings and leaves no user row"
}

check_hidden_folder() {
  local unshared_id
  local ivan_token

  unshared_id="$(acme_folder_id unshared)"
  ivan_token="$(token_for ivan)"
  check_not_found ivan "${ivan_token}" "${unshared_id}"

  log_info "ivan, another member, is answered 404 for carol's folder, which carol's policy hides from others"
}

check_children() {
  local handbook_id
  local frank_token
  local page
  local items

  handbook_id="$(acme_folder_id handbook)"
  frank_token="$(token_for frank)"
  page="$(page_at frank "${frank_token}" "/api/v1/folders/${handbook_id}/children")"
  items="$(read_page "frank's handbook" "${ITEMS_IN_ORDER}" "${page}")"

  if [ "${items}" != "${HANDBOOK_ITEMS}" ]; then
    fail "frank's handbook lists [${items}], expected its subfolder first, then its two files by name"
  fi
  log_info "frank lists the handbook's children, folders first"

  check_second_page frank "${frank_token}" "/api/v1/folders/${handbook_id}/children"
}

# The folder must hold exactly three items, the last being budget.txt.
check_second_page() {
  local username="$1"
  local access_token="$2"
  local path="$3"
  local page
  local cursor
  local items

  page="$(page_at "${username}" "${access_token}" "${path}?limit=2")"
  cursor="$(read_page "${username}'s first page of two" "${NEXT_CURSOR}" "${page}")"
  if [ -z "${cursor}" ]; then
    fail "${username}'s first page of two items carries no next cursor"
  fi

  page="$(page_at "${username}" "${access_token}" "${path}?limit=2&cursor=${cursor}")"
  items="$(read_page "${username}'s second page" "${ITEMS_IN_ORDER}" "${page}")"
  cursor="$(read_page "${username}'s second page" "${NEXT_CURSOR}" "${page}")"
  if [ "${items}" != "FILE:budget.txt" ] || [ -n "${cursor}" ]; then
    fail "${username}'s second page lists [${items}] with cursor [${cursor}], expected only budget.txt and no cursor"
  fi

  log_info "${username} pages through the folder with the cursor; the last page carries none"
}

# Inside frank's handbook, list-only for others, the brief carries a wider policy of its own.
check_wider_policy_inside() {
  local handbook_id
  local alice_token
  local page
  local listing

  handbook_id="$(acme_folder_id handbook)"
  alice_token="$(token_for alice)"
  page="$(page_at alice "${alice_token}" "/api/v1/folders/${handbook_id}/children")"
  listing="$(read_page "frank's handbook as alice sees it" "${NAMES_AND_READ}" "${page}")"

  if [ "${listing}" != "brief.txt=true,budget.txt=false,drafts=false" ]; then
    fail "alice lists frank's handbook as [${listing}], expected only the brief readable"
  fi

  log_info "an item's own policy replaces its folder's: alice reads the brief in frank's list-only handbook, \
nothing else"
}

api_write() {
  local method="$1"
  local access_token="$2"
  local path="$3"
  local content_type="$4"
  local body="$5"
  shift 5

  http_call -X "${method}" \
    -H "Authorization: Bearer ${access_token}" \
    -H "Content-Type: ${content_type}" \
    --data "${body}" \
    "$@" \
    "${API_URL}${path}"
}

post_folder() {
  local access_token="$1"
  local parent_id="$2"
  local folder_name="$3"

  api_write POST "${access_token}" "/api/v1/folders/${parent_id}/children" \
    'application/json' "{\"name\": \"${folder_name}\"}"
}

post_written_folder() {
  local access_token="$1"
  local parent_id="$2"

  post_folder "${access_token}" "${parent_id}" "${WRITTEN_FOLDER_NAME}"
}

written_folder_status() {
  local access_token="$1"
  local parent_id="$2"
  local api_response

  if ! api_response="$(post_written_folder "${access_token}" "${parent_id}")"; then
    fail "the POST of a folder ${WRITTEN_FOLDER_NAME} below ${parent_id} did not complete"
  fi

  status_of "${api_response}"
}

# On a later run the folder exists, and the 409 names it.
created_or_found_folder_id() {
  local access_token="$1"
  local parent_id="$2"
  local folder_name="$3"
  local api_response
  local response_status
  local folder_id

  if ! api_response="$(post_folder "${access_token}" "${parent_id}" "${folder_name}")"; then
    fail "the POST of the folder ${folder_name} did not complete"
  fi

  response_status="$(status_of "${api_response}")"
  if ! is_one_of "${response_status}" 201 409; then
    fail "the POST of the folder ${folder_name} answered HTTP ${response_status}, expected 201, or 409 on a later run"
  fi

  if ! folder_id="$(body_of "${api_response}" | python3 -c "${ID_OF_THE_WRITTEN_FOLDER}")"; then
    fail "the POST of the folder ${folder_name} answered HTTP ${response_status} without its id; the reason is above"
  fi

  printf '%s' "${folder_id}"
}

written_folder_id() {
  local access_token="$1"
  local parent_id="$2"

  created_or_found_folder_id "${access_token}" "${parent_id}" "${WRITTEN_FOLDER_NAME}"
}

# Further arguments go to curl, for an If-Match header.
rename_status() {
  local access_token="$1"
  local item_id="$2"
  local new_name="$3"
  shift 3

  patch_status "${access_token}" "${item_id}" "{\"name\": \"${new_name}\"}" "$@"
}

patch_status() {
  local access_token="$1"
  local item_id="$2"
  local merge_patch="$3"
  shift 3
  local api_response

  if ! api_response="$(api_write PATCH "${access_token}" "/api/v1/items/${item_id}" \
    "${MERGE_PATCH}" "${merge_patch}" "$@")"; then
    fail "the PATCH of item ${item_id} did not complete"
  fi

  status_of "${api_response}"
}

item_tag() {
  local access_token="$1"
  local item_id="$2"
  local entity_tag

  if ! entity_tag="$(curl -sS -o /dev/null \
    --connect-timeout "${CONNECT_TIMEOUT_SECONDS}" --max-time "${REQUEST_TIMEOUT_SECONDS}" \
    -w '%header{etag}' -H "Authorization: Bearer ${access_token}" "${API_URL}/api/v1/items/${item_id}")"; then
    fail "the GET of item ${item_id} did not complete"
  fi

  if [ -z "${entity_tag}" ]; then
    fail "the GET of item ${item_id} answered no ETag"
  fi

  printf '%s' "${entity_tag}"
}

check_recorded_rename() {
  local access_token="$1"
  local new_name="$2"
  local subject_in_token
  local recorded_renames

  if ! subject_in_token="$(printf '%s' "${access_token}" | token_subject)"; then
    fail "erin's token names no subject"
  fi

  if ! recorded_renames="$(query_value "select count(*) from audit.record
      where actor = '${subject_in_token}' and action = 'update' and request_id ~ '^[0-9a-f]{32}\$'
        and changes -> 'name' ->> 'new' = '${new_name}'")"; then
    fail "the audit records could not be read"
  fi
  if [ "${recorded_renames}" != "1" ]; then
    fail "erin's rename to ${new_name} left ${recorded_renames} audit records under her sub and a trace id, expected 1"
  fi

  log_info "erin's rename is recorded once in the audit table, under the token's sub and the request's trace id"
}

trace_id_of_the_refused_trail() {
  local access_token="$1"
  local api_response
  local response_status
  local trace_id

  if ! api_response="$(api_get "${access_token}" "${AUDIT_TRAIL_PATH}")"; then
    fail "erin's GET ${AUDIT_TRAIL_PATH} did not complete"
  fi

  response_status="$(status_of "${api_response}")"
  expect_status "erin's GET of the company's audit trail, without the administrator's role," "${response_status}" 403

  if ! trace_id="$(body_of "${api_response}" | python3 -c "${TRACE_ID_OF_THE_PROBLEM}")"; then
    fail "erin's refusal names no trace id"
  fi

  printf '%s' "${trace_id}"
}

expect_one_rename_at() {
  local username="$1"
  local access_token="$2"
  local path="$3"
  local new_name="$4"
  local page
  local renames

  page="$(page_at "${username}" "${access_token}" "${path}")"
  renames="$(read_page "${username}'s page of audit records" "${RENAMES_TO}" "${page}" "${new_name}")"

  if [ "${renames}" != "1" ]; then
    fail "${username}'s GET ${path} shows ${renames} renames to ${new_name}, expected 1"
  fi
}

# Call it right after the rename: it reads one page of the newest records.
check_audit_trail() {
  local erin_token="$1"
  local folder_id="$2"
  local new_name="$3"
  local renames_of_the_folder="itemId=${folder_id}&subjectKind=ITEM&action=UPDATE&limit=100"
  local erin_subject
  local ivan_token
  local refused_trace_id
  local page
  local refusals

  if ! erin_subject="$(printf '%s' "${erin_token}" | token_subject)"; then
    fail "erin's token names no subject"
  fi

  refused_trace_id="$(trace_id_of_the_refused_trail "${erin_token}")"
  expect_one_rename_at erin "${erin_token}" "/api/v1/me/audit-records?${renames_of_the_folder}" "${new_name}"

  ivan_token="$(token_for ivan)"
  expect_one_rename_at ivan "${ivan_token}" "${AUDIT_TRAIL_PATH}?${renames_of_the_folder}" "${new_name}"

  page="$(page_at ivan "${ivan_token}" "${AUDIT_TRAIL_PATH}?outcome=REFUSED&limit=100")"
  refusals="$(read_page "ivan's page of refused requests" "${REFUSALS_IN_THE_REQUEST}" "${page}" \
    "${refused_trace_id}")"
  if [ "${refusals}" != "${erin_subject} permission-denied" ]; then
    fail "ivan finds [${refusals}] refused in the request ${refused_trace_id}, expected erin once, permission-denied"
  fi

  log_info "erin is refused the company's audit trail (403) and finds her rename among her own records; ivan, the \
administrator, finds the rename and, by its trace id, the refusal"
}

bodiless_status() {
  local method="$1"
  local access_token="$2"
  local path="$3"
  local api_response

  if ! api_response="$(http_call -X "${method}" -H "Authorization: Bearer ${access_token}" \
    "${API_URL}${path}")"; then
    fail "the ${method} ${path} did not complete"
  fi

  status_of "${api_response}"
}

expect_status() {
  local request_description="$1"
  local response_status="$2"
  local expected_status="$3"

  if [ "${response_status}" != "${expected_status}" ]; then
    fail "${request_description} answered HTTP ${response_status}, expected ${expected_status}"
  fi
}

# Leaves the folder live. Uses force, so a folder someone filled by hand is trashed too.
check_trash_and_restore() {
  local erin_token="$1"
  local folder_id="$2"
  local frank_token
  local response_status
  local page
  local trashed_ids
  local trashed_id
  local found_in_the_trash=false

  response_status="$(bodiless_status DELETE "${erin_token}" "/api/v1/items/${folder_id}?force=true")"
  expect_status "erin's DELETE of a folder, holding only the write role," "${response_status}" 403

  frank_token="$(token_for frank)"
  response_status="$(bodiless_status DELETE "${frank_token}" "/api/v1/items/${folder_id}?force=true")"
  expect_status "frank's DELETE of the folder" "${response_status}" 204

  response_status="$(status_for "/api/v1/items/${folder_id}" "${erin_token}")"
  expect_status "erin's read of the trashed folder" "${response_status}" 404

  page="$(page_at erin "${erin_token}" '/api/v1/trash?limit=100')"
  trashed_ids="$(read_page "erin's trash" "${ITEM_IDS}" "${page}")"
  while IFS= read -r trashed_id; do
    if [ "${trashed_id}" = "${folder_id}" ]; then
      found_in_the_trash=true
    fi
  done <<< "${trashed_ids}"

  if [ "${found_in_the_trash}" != "true" ]; then
    fail "erin's trash does not list the folder frank trashed: [${trashed_ids}]"
  fi

  response_status="$(bodiless_status POST "${erin_token}" "/api/v1/trash/${folder_id}/restoration")"
  expect_status "erin's restore of the folder" "${response_status}" 200

  response_status="$(status_for "/api/v1/items/${folder_id}" "${erin_token}")"
  expect_status "erin's read of the restored folder" "${response_status}" 200
  log_info "erin may not trash (403); frank, holding the delete role, trashes the folder, and erin finds it in \
the trash and restores it"
}

operation_state() {
  local access_token="$1"
  local operation_id="$2"
  local operation
  local state

  operation="$(page_at 'the requester' "${access_token}" "/api/v1/operations/${operation_id}")"

  if ! state="$(printf '%s' "${operation}" | python3 -c "${OPERATION_STATE}")"; then
    fail "operation ${operation_id} was answered without a state"
  fi

  printf '%s' "${state}"
}

wait_until_succeeded() {
  local access_token="$1"
  local operation_id="$2"
  local attempt=1
  local state

  while [ "${attempt}" -le "${ATTEMPTS}" ]; do
    state="$(operation_state "${access_token}" "${operation_id}")"

    if [ "${state}" = "SUCCEEDED" ]; then
      return 0
    fi
    if [ "${state}" != "PENDING" ]; then
      fail "operation ${operation_id} ended as ${state}, expected SUCCEEDED; the application's log says why"
    fi

    sleep "${RETRY_INTERVAL_SECONDS}"
    attempt=$((attempt + 1))
  done

  fail "operation ${operation_id} was still pending after ${ATTEMPTS} attempts: the purge job does not run"
}

move_status() {
  local access_token="$1"
  local item_id="$2"
  local new_folder_id="$3"
  local new_name="$4"

  patch_status "${access_token}" "${item_id}" "{\"name\": \"${new_name}\", \"parentId\": \"${new_folder_id}\"}"
}

# check_purge removes the moved folder. Its name is this run's own, so an interrupted run blocks no later one.
check_move() {
  local projects_id="$1"
  local erin_token="$2"
  local frank_token
  local folder_id
  local moved_folder_id
  local new_folder_id
  local moved_name
  local response_status
  local page
  local ids_in_the_new_folder

  frank_token="$(token_for frank)"
  moved_name="moved-$(date +%s)"
  folder_id="$(created_or_found_folder_id "${frank_token}" "${projects_id}" "${PURGED_FOLDER_NAME}")"
  moved_folder_id="$(created_or_found_folder_id "${frank_token}" "${folder_id}" 'to-move')"
  new_folder_id="$(created_or_found_folder_id "${frank_token}" "${folder_id}" "new-place-for-${moved_name}")"

  response_status="$(move_status "${erin_token}" "${moved_folder_id}" "${new_folder_id}" "${moved_name}")"
  expect_status "erin's move of a folder, holding only the write role," "${response_status}" 403

  response_status="$(move_status "${frank_token}" "${folder_id}" "${new_folder_id}" "${moved_name}")"
  expect_status "frank's move of a folder into one below it" "${response_status}" 409

  response_status="$(move_status "${frank_token}" "${moved_folder_id}" "${new_folder_id}" "${moved_name}")"
  expect_status "frank's move of a folder" "${response_status}" 200

  page="$(page_at frank "${frank_token}" "/api/v1/folders/${new_folder_id}/children")"
  ids_in_the_new_folder="$(read_page "the new folder" "${ITEM_IDS}" "${page}")"
  if [ "${ids_in_the_new_folder}" != "${moved_folder_id}" ]; then
    fail "the new folder lists [${ids_in_the_new_folder}], expected only the moved folder ${moved_folder_id}"
  fi

  log_info "erin may not move a folder (403); frank, holding the delete role, moves and renames it in one request, \
but not into a folder below itself (409)"
}

policies_status() {
  local access_token="$1"
  local item_id="$2"
  local policies="$3"
  local api_response

  if ! api_response="$(api_write PUT "${access_token}" "/api/v1/items/${item_id}/policies" \
    'application/json' "${policies}")"; then
    fail "the PUT of the policies of item ${item_id} did not complete"
  fi

  status_of "${api_response}"
}

expect_capability() {
  local username="$1"
  local access_token="$2"
  local folder_id="$3"
  local capability="$4"
  local expected="$5"
  local item
  local granted

  item="$(page_at "${username}" "${access_token}" "/api/v1/items/${folder_id}")"
  granted="$(read_page "the folder as ${username} reads it" "${ITEM_CAPABILITY}" "${item}" "${capability}")"

  if [ "${granted}" != "${expected}" ]; then
    fail "${username}'s capability to ${capability} the folder ${folder_id} is ${granted}, expected ${expected}"
  fi
}

user_status_status() {
  local access_token="$1"
  local username="$2"
  local user_state="$3"
  local user_token
  local subject
  local api_response

  user_token="$(token_for "${username}")"
  if ! subject="$(printf '%s' "${user_token}" | token_subject)"; then
    fail "${username}'s token names no subject"
  fi

  if ! api_response="$(api_write POST "${access_token}" '/api/v1/user-status-changes' \
    'application/json' "{\"subject\": \"${subject}\", \"status\": \"${user_state}\"}")"; then
    fail "the change of ${username}'s status did not complete"
  fi

  status_of "${api_response}"
}

# ivan is the company's administrator, and holds only the list role of the API.
set_user_status() {
  local username="$1"
  local user_state="$2"
  local ivan_token
  local response_status

  ivan_token="$(token_for ivan)"
  response_status="$(user_status_status "${ivan_token}" "${username}" "${user_state}")"
  expect_status "ivan's request that sets ${username}'s status to ${user_state}" "${response_status}" 200
}

mark_inactive() {
  set_user_status "$1" INACTIVE
}

mark_active() {
  set_user_status "$1" ACTIVE
}

# Leaves frank active. alice holds the stand-in role; frank owns the handbook.
check_user_status_and_stand_in() {
  local handbook_id
  local alice_token
  local frank_token
  local response_status
  local status_while_inactive

  handbook_id="$(acme_folder_id handbook)"
  alice_token="$(token_for alice)"
  frank_token="$(token_for frank)"

  response_status="$(user_status_status "${alice_token}" frank INACTIVE)"
  expect_status "alice's change of frank's status, holding every role of the API but not the administrator's," \
    "${response_status}" 403
  expect_capability alice "${alice_token}" "${handbook_id}" assign false

  mark_inactive frank

  status_while_inactive="$(status_for "${TOP_LEVEL_PATH}" "${frank_token}")"
  expect_capability alice "${alice_token}" "${handbook_id}" assign true

  mark_active frank

  expect_status "frank's request while he was marked inactive" "${status_while_inactive}" 401
  response_status="$(status_for "${TOP_LEVEL_PATH}" "${frank_token}")"
  expect_status "frank's request once he is active again" "${response_status}" 200
  expect_capability alice "${alice_token}" "${handbook_id}" assign false

  log_info "alice, without the administrator's role, changes no user's status (403); ivan, the administrator, \
marks frank inactive: frank's valid token is refused (401) and alice, the stand-in, may set the policies of \
frank's handbook; with frank active again both are as before"
}

# Leaves the folder without a policy of its own; check_purge removes it.
check_policies() {
  local projects_id="$1"
  local erin_token="$2"
  local frank_token
  local alice_token
  local folder_id
  local response_status

  frank_token="$(token_for frank)"
  alice_token="$(token_for alice)"
  folder_id="$(created_or_found_folder_id "${frank_token}" "${projects_id}" "${PURGED_FOLDER_NAME}")"

  response_status="$(policies_status "${frank_token}" "${folder_id}" "${READ_FOR_EVERYONE}")"
  expect_status "frank's PUT of policies on his own folder, holding only the delete role," "${response_status}" 403

  response_status="$(policies_status "${alice_token}" "${folder_id}" "${READ_FOR_EVERYONE}")"
  expect_status "alice's PUT of a policy on a folder in her projects" "${response_status}" 200
  expect_capability erin "${erin_token}" "${folder_id}" write false

  response_status="$(policies_status "${alice_token}" "${folder_id}" "${NO_POLICIES}")"
  expect_status "alice's PUT of no policies" "${response_status}" 200
  expect_capability erin "${erin_token}" "${folder_id}" write true

  log_info "frank, the folder's owner without the assign role, sets no policy (403); alice, who owns the folder \
above and holds the role, lets everyone only read it, which erin's capabilities show, and removes the policy again"
}

copy_status() {
  local access_token="$1"
  local item_id="$2"
  local folder_id="$3"
  local api_response

  if ! api_response="$(api_write POST "${access_token}" "/api/v1/items/${item_id}/copies" \
    'application/json' "{\"parentId\": \"${folder_id}\"}")"; then
    fail "the POST of a copy of item ${item_id} did not complete"
  fi

  status_of "${api_response}"
}

# check_purge removes the copy with its folder.
check_copy() {
  local projects_id="$1"
  local erin_token="$2"
  local frank_token
  local dave_token
  local folder_id
  local children
  local brief_id
  local response_status

  frank_token="$(token_for frank)"
  dave_token="$(token_for dave)"
  folder_id="$(created_or_found_folder_id "${frank_token}" "${projects_id}" "${PURGED_FOLDER_NAME}")"
  children="$(page_at erin "${erin_token}" "/api/v1/folders/${projects_id}/children?limit=100")"

  if ! brief_id="$(printf '%s' "${children}" | python3 -c "${ID_OF_THE_NAMED_ITEM}" "${COPIED_FILE_NAME}")"; then
    fail "erin's listing of projects holds no single file named ${COPIED_FILE_NAME}; the reason is above"
  fi

  response_status="$(copy_status "${dave_token}" "${brief_id}" "${folder_id}")"
  expect_status "dave's copy of a file, holding only the read role," "${response_status}" 403

  response_status="$(copy_status "${erin_token}" "${brief_id}" "${folder_id}")"
  if ! is_one_of "${response_status}" 201 409; then
    fail "erin's copy of ${COPIED_FILE_NAME} answered HTTP ${response_status}, expected 201, or 409 on a later run"
  fi

  response_status="$(copy_status "${erin_token}" "${brief_id}" "${folder_id}")"
  expect_status "erin's second copy of ${COPIED_FILE_NAME} into the same folder" "${response_status}" 409

  response_status="$(copy_status "${erin_token}" "${folder_id}" "${projects_id}")"
  expect_status "erin's copy of a folder" "${response_status}" 422

  log_info "dave, holding the read role, copies nothing (403); erin copies a file into a folder, is refused a \
second copy of that name there (409), and is refused the copy of a folder (422)"
}

# ivan is the company's administrator. A limit of null is the default.
limit_storage_of() {
  local username="$1"
  local limit_bytes="$2"
  local ivan_token
  local user_token
  local subject
  local api_response

  ivan_token="$(token_for ivan)"
  user_token="$(token_for "${username}")"
  if ! subject="$(printf '%s' "${user_token}" | token_subject)"; then
    fail "${username}'s token names no subject"
  fi

  if ! api_response="$(api_write POST "${ivan_token}" '/api/v1/user-storage-limit-changes' \
    'application/json' "{\"subject\": \"${subject}\", \"limitBytes\": ${limit_bytes}}")"; then
    fail "the change of ${username}'s storage limit did not complete"
  fi

  expect_status "ivan's change of ${username}'s storage limit to ${limit_bytes}" "$(status_of "${api_response}")" 200
}

# Leaves erin with the default limit. check_purge removes the file with its folder.
check_storage_limit() {
  local projects_id="$1"
  local erin_token="$2"
  local frank_token
  local folder_id
  local files_path
  local refused_upload
  local request_status=0
  local refusal
  local api_response

  frank_token="$(token_for frank)"
  folder_id="$(created_or_found_folder_id "${frank_token}" "${projects_id}" "${PURGED_FOLDER_NAME}")"
  files_path="/api/v1/folders/${folder_id}/files?name=limited-$$.txt"

  limit_storage_of erin "${SMALLEST_STORAGE_LIMIT}"

  # Captured, not failed on, so erin has the default again before a failure is reported.
  refused_upload="$(api_write POST "${erin_token}" "${files_path}" 'application/octet-stream' 'over the limit')" \
    || request_status=$?

  limit_storage_of erin "${DEFAULT_STORAGE_LIMIT}"

  if [ "${request_status}" -ne 0 ]; then
    fail "erin's upload over her storage limit did not complete (curl exit ${request_status})"
  fi
  expect_status "erin's upload over her storage limit" "$(status_of "${refused_upload}")" 403

  if ! refusal="$(body_of "${refused_upload}" | python3 -c "${REFUSED_BY_LIMIT}")"; then
    fail "erin's upload over her storage limit answered no problem; the reason is above"
  fi
  if [ "${refusal}" != 'quota-exceeded user' ]; then
    fail "erin's upload over her storage limit was refused as [${refusal}], expected her own quota-exceeded"
  fi

  if ! api_response="$(api_write POST "${erin_token}" "${files_path}" \
    'application/octet-stream' 'under the default')"; then
    fail "erin's upload under the default limit did not complete"
  fi
  expect_status "erin's upload once she has the default limit again" "$(status_of "${api_response}")" 201

  log_info "ivan, the administrator, lowers erin's storage limit and her upload is refused (403 quota-exceeded); \
with the default again the same file is taken"
}

# Prints the answer with the status on its last line.
content_of() {
  local access_token="$1"
  local file_id="$2"
  shift 2

  http_call -H "Authorization: Bearer ${access_token}" "$@" "${API_URL}/api/v1/files/${file_id}/content"
}

# check_purge removes the file with its folder. Its name is this run's own, so an interrupted run blocks no later one.
check_content() {
  local projects_id="$1"
  local erin_token="$2"
  local dave_token
  local frank_token
  local folder_id
  local file_name="notes-$$.txt"
  local content='Meeting at noon'
  local new_content='Meeting at one'
  local api_response
  local response_status
  local file_id

  frank_token="$(token_for frank)"
  dave_token="$(token_for dave)"
  folder_id="$(created_or_found_folder_id "${frank_token}" "${projects_id}" "${PURGED_FOLDER_NAME}")"

  if ! api_response="$(api_write POST "${dave_token}" "/api/v1/folders/${folder_id}/files?name=${file_name}" \
    'application/octet-stream' "${content}")"; then
    fail "dave's upload did not complete"
  fi
  expect_status "dave's upload, holding only the read role," "$(status_of "${api_response}")" 403

  if ! api_response="$(api_write POST "${erin_token}" "/api/v1/folders/${folder_id}/files?name=${file_name}" \
    'application/octet-stream' "${content}")"; then
    fail "erin's upload did not complete"
  fi
  expect_status "erin's upload of a file" "$(status_of "${api_response}")" 201

  if ! file_id="$(body_of "${api_response}" | python3 -c "${UPLOADED_TEXT_FILE_ID}")"; then
    fail "erin's upload answered no text file; the reason is above"
  fi

  if ! api_response="$(content_of "${dave_token}" "${file_id}")"; then
    fail "dave's download did not complete"
  fi
  expect_status "dave's download of erin's file" "$(status_of "${api_response}")" 200
  if [ "$(body_of "${api_response}")" != "${content}" ]; then
    fail "dave's download differs from what erin uploaded: $(body_of "${api_response}")"
  fi

  if ! api_response="$(content_of "${dave_token}" "${file_id}" -H 'Range: bytes=11-14')"; then
    fail "dave's download of a range did not complete"
  fi
  expect_status "dave's download of a range" "$(status_of "${api_response}")" 206
  if [ "$(body_of "${api_response}")" != "noon" ]; then
    fail "the range holds $(body_of "${api_response}"), expected noon"
  fi

  if ! api_response="$(api_write PUT "${erin_token}" "/api/v1/files/${file_id}/content" \
    'application/octet-stream' "${new_content}")"; then
    fail "erin's upload of a new version did not complete"
  fi
  expect_status "erin's upload of a new version" "$(status_of "${api_response}")" 200

  if ! api_response="$(content_of "${dave_token}" "${file_id}")"; then
    fail "dave's download of the new version did not complete"
  fi
  if [ "$(body_of "${api_response}")" != "${new_content}" ]; then
    fail "after a new version the download still holds $(body_of "${api_response}")"
  fi

  log_info "erin uploads a file and a new version of it; dave, holding the read role, downloads both and a range \
(206), and uploads nothing (403)"
}

thumbnail_outcome() {
  local access_token="$1"
  local file_id="$2"

  curl -sS -o /dev/null \
    --connect-timeout "${CONNECT_TIMEOUT_SECONDS}" --max-time "${REQUEST_TIMEOUT_SECONDS}" \
    -w '%{http_code} %{content_type}' -H "Authorization: Bearer ${access_token}" \
    "${API_URL}/api/v1/files/${file_id}/thumbnail"
}

wait_for_thumbnail() {
  local access_token="$1"
  local file_id="$2"
  local attempt=1
  local outcome

  while [ "${attempt}" -le "${ATTEMPTS}" ]; do
    if ! outcome="$(thumbnail_outcome "${access_token}" "${file_id}")"; then
      fail "the read of the thumbnail did not complete"
    fi

    if [ "${outcome}" = '200 image/png' ]; then
      return 0
    fi
    if [ "${outcome}" != '404 application/problem+json' ]; then
      fail "the thumbnail was answered [${outcome}], expected a 404 problem until it is made, then a PNG"
    fi

    sleep "${RETRY_INTERVAL_SECONDS}"
    attempt=$((attempt + 1))
  done

  fail "the image had no thumbnail after ${ATTEMPTS} attempts: the thumbnail job does not run"
}

# check_purge removes the image with its folder.
check_thumbnail() {
  local projects_id="$1"
  local erin_token="$2"
  local frank_token
  local folder_id
  local file_name="picture-$$.png"
  local api_response
  local file_id
  local stated_size

  frank_token="$(token_for frank)"
  folder_id="$(created_or_found_folder_id "${frank_token}" "${projects_id}" "${PURGED_FOLDER_NAME}")"

  # Piped, because a variable cannot hold the bytes. If the first stage fails, the upload refuses the empty body.
  if ! api_response="$(python3 -c "${PNG_IMAGE}" | http_call -X POST \
    -H "Authorization: Bearer ${erin_token}" -H 'Content-Type: image/png' --data-binary @- \
    "${API_URL}/api/v1/folders/${folder_id}/files?name=${file_name}")"; then
    fail "erin's upload of an image did not complete"
  fi
  expect_status "erin's upload of an image" "$(status_of "${api_response}")" 201

  if ! file_id="$(body_of "${api_response}" | python3 -c "${UPLOADED_IMAGE_ID}")"; then
    fail "erin's upload answered no PNG image; the reason is above"
  fi

  wait_for_thumbnail "${erin_token}" "${file_id}"

  if ! api_response="$(api_get "${erin_token}" "/api/v1/items/${file_id}")"; then
    fail "erin's read of the image did not complete"
  fi
  if ! stated_size="$(body_of "${api_response}" | python3 -c "${STATED_THUMBNAIL_SIZE}")"; then
    fail "the image with a thumbnail states none; the reason is above"
  fi
  if [ "${stated_size}" != '256x128' ]; then
    fail "the thumbnail of a 600 by 300 image is stated as ${stated_size}, expected 256x128"
  fi

  log_info "erin uploads an image; the job makes its thumbnail, a PNG the item states as 256 by 128"
}

tag_setting_response() {
  local access_token="$1"
  local item_id="$2"
  local tag_name="$3"

  api_write POST "${access_token}" "/api/v1/items/${item_id}/tags" 'application/json' "{\"name\": \"${tag_name}\"}"
}

names_listed_at() {
  local username="$1"
  local access_token="$2"
  local path="$3"
  local page
  local names

  page="$(page_at "${username}" "${access_token}" "${path}")"

  if ! names="$(printf '%s' "${page}" | python3 -c "${NAMES_ON_THE_PAGE}")"; then
    fail "${username}'s page at ${path} holds no list of named items; the reason is above"
  fi

  printf '%s' "${names}"
}

# check_purge removes the tagged folder. The tag's name is this run's own, so one left behind breaks no later run.
check_tags() {
  local projects_id="$1"
  local erin_token="$2"
  local frank_token
  local dave_token
  local folder_id
  local tag_name="Smoke-$$"
  local same_tag_in_capitals="SMOKE-$$"
  local api_response
  local tag_id
  local listed_names
  local response_status

  frank_token="$(token_for frank)"
  dave_token="$(token_for dave)"
  folder_id="$(created_or_found_folder_id "${frank_token}" "${projects_id}" "${PURGED_FOLDER_NAME}")"

  if ! api_response="$(tag_setting_response "${dave_token}" "${folder_id}" "${tag_name}")"; then
    fail "dave's POST of a tag did not complete"
  fi
  expect_status "dave's tag, holding only the read role," "$(status_of "${api_response}")" 403

  if ! api_response="$(tag_setting_response "${erin_token}" "${folder_id}" "${tag_name}")"; then
    fail "erin's POST of a tag did not complete"
  fi
  expect_status "erin's tag on a folder" "$(status_of "${api_response}")" 200

  if ! api_response="$(tag_setting_response "${erin_token}" "${folder_id}" "${same_tag_in_capitals}")"; then
    fail "erin's POST of the same tag in capitals did not complete"
  fi
  expect_status "erin's same tag in capitals" "$(status_of "${api_response}")" 200

  if ! tag_id="$(body_of "${api_response}" | python3 -c "${ID_OF_THE_ONLY_TAG}" "${tag_name}")"; then
    fail "the folder tagged twice, in two cases, does not carry the one tag as first typed; the reason is above"
  fi

  listed_names="$(names_listed_at erin "${erin_token}" \
    "/api/v1/folders/${projects_id}/children?tag=${same_tag_in_capitals}")"
  if [ "${listed_names}" != "${PURGED_FOLDER_NAME}" ]; then
    fail "the children of projects carrying the tag are '${listed_names}', expected ${PURGED_FOLDER_NAME}"
  fi

  listed_names="$(names_listed_at erin "${erin_token}" "/api/v1/tags?prefix=${same_tag_in_capitals}")"
  if [ "${listed_names}" != "${tag_name}" ]; then
    fail "the company's tags beginning with ${same_tag_in_capitals} are '${listed_names}', expected ${tag_name}"
  fi

  response_status="$(bodiless_status DELETE "${erin_token}" "/api/v1/items/${folder_id}/tags/${tag_id}")"
  expect_status "erin's removal of the tag" "${response_status}" 204

  listed_names="$(names_listed_at erin "${erin_token}" "/api/v1/tags?prefix=${tag_name}")"
  if [ -n "${listed_names}" ]; then
    fail "the tag removed from its only item is still among the company's: '${listed_names}'"
  fi

  log_info "dave, holding the read role, tags nothing (403); erin tags a folder, twice in two cases for one tag, \
finds the folder by the tag and the tag by its prefix, and removes it, which ends the tag"
}

# An interrupted run may leave this folder: the next run removes a live one, and a trashed one is in nobody's way.
check_purge() {
  local projects_id="$1"
  local frank_token
  local subject_in_token
  local folder_id
  local inner_folder_id
  local api_response
  local response_status
  local operation_id
  local remaining_rows
  local recorded_removals

  frank_token="$(token_for frank)"
  if ! subject_in_token="$(printf '%s' "${frank_token}" | token_subject)"; then
    fail "frank's token names no subject"
  fi

  folder_id="$(created_or_found_folder_id "${frank_token}" "${projects_id}" "${PURGED_FOLDER_NAME}")"
  inner_folder_id="$(created_or_found_folder_id "${frank_token}" "${folder_id}" 'inner')"

  response_status="$(bodiless_status DELETE "${frank_token}" "/api/v1/items/${folder_id}?force=true")"
  expect_status "frank's DELETE of the folder to purge" "${response_status}" 204

  if ! api_response="$(http_call -X DELETE -H "Authorization: Bearer ${frank_token}" \
    "${API_URL}/api/v1/trash/${folder_id}")"; then
    fail "frank's purge of the trashed folder did not complete"
  fi

  response_status="$(status_of "${api_response}")"
  expect_status "frank's purge of a trashed folder with content" "${response_status}" 202

  if ! operation_id="$(body_of "${api_response}" | python3 -c "${OPERATION_ID}")"; then
    fail "frank's purge was accepted without an operation to read"
  fi

  wait_until_succeeded "${frank_token}" "${operation_id}"

  if ! remaining_rows="$(query_value "select count(*) from node
      where node_id in (${folder_id}, ${inner_folder_id})")"; then
    fail "the purged folders could not be looked for"
  fi
  if [ "${remaining_rows}" != "0" ]; then
    fail "the purge succeeded and left ${remaining_rows} of the 2 folders"
  fi

  if ! recorded_removals="$(query_value "select count(*) from audit.record
      where actor = '${subject_in_token}' and action = 'delete'
        and item_id in (${folder_id}, ${inner_folder_id})")"; then
    fail "the audit records could not be read"
  fi
  if [ "${recorded_removals}" != "2" ]; then
    fail "the purge left ${recorded_removals} audit records under frank's sub, expected 2"
  fi

  folder_id="$(created_or_found_folder_id "${frank_token}" "${projects_id}" "${PURGED_FOLDER_NAME}")"
  response_status="$(bodiless_status DELETE "${frank_token}" "/api/v1/items/${folder_id}")"
  expect_status "frank's DELETE of the empty folder to purge" "${response_status}" 204

  response_status="$(bodiless_status DELETE "${frank_token}" "/api/v1/trash/${folder_id}")"
  expect_status "frank's purge of an empty trashed folder" "${response_status}" 204

  log_info "frank purges a trashed folder with content (202, done by the job, recorded under his sub) and an \
empty one (204)"
}

# Renames the folder back for the next run. The other name is this run's own, so an interrupted run blocks no later one.
check_folder_writes() {
  local renamed_name
  local projects_id
  local erin_token
  local dave_token
  local folder_id
  local tag_read
  local response_status

  renamed_name="${WRITTEN_FOLDER_NAME}-renamed-$(date +%s)"
  projects_id="$(acme_folder_id projects)"
  erin_token="$(token_for erin)"
  folder_id="$(written_folder_id "${erin_token}" "${projects_id}")"
  log_info "erin, holding the write role, creates a folder in alice's projects, or is told which one has the name"

  tag_read="$(item_tag "${erin_token}" "${folder_id}")"

  response_status="$(rename_status "${erin_token}" "${folder_id}" "${renamed_name}" \
    -H "If-Match: ${tag_read}")"
  expect_status "erin's rename under the ETag just read" "${response_status}" 200

  response_status="$(rename_status "${erin_token}" "${folder_id}" "${WRITTEN_FOLDER_NAME}" \
    -H "If-Match: ${tag_read}")"
  expect_status "erin's rename under the ETag from before the first rename" "${response_status}" 412

  response_status="$(rename_status "${erin_token}" "${folder_id}" "${WRITTEN_FOLDER_NAME}")"
  expect_status "erin's rename back, without If-Match," "${response_status}" 200
  log_info "erin renames the folder under its ETag, is refused under the stale one (412), and renames it back"

  check_recorded_rename "${erin_token}" "${renamed_name}"
  check_audit_trail "${erin_token}" "${folder_id}" "${renamed_name}"
  check_trash_and_restore "${erin_token}" "${folder_id}"
  check_move "${projects_id}" "${erin_token}"
  check_policies "${projects_id}" "${erin_token}"
  check_copy "${projects_id}" "${erin_token}"
  check_content "${projects_id}" "${erin_token}"
  check_storage_limit "${projects_id}" "${erin_token}"
  check_thumbnail "${projects_id}" "${erin_token}"
  check_tags "${projects_id}" "${erin_token}"
  check_purge "${projects_id}"

  dave_token="$(token_for dave)"
  response_status="$(written_folder_status "${dave_token}" "${projects_id}")"
  expect_status "dave's POST of a folder, holding only the read role," "${response_status}" 403
  log_info "dave, holding the read role, creates nothing (403)"
}

# The role is checked before the folder, so an unknown folder shows which role counts and creates nothing.
check_member_of_both_companies() {
  local acme_token
  local globex_token
  local token_without_company
  local response_status

  acme_token="$(token_in_company grace acme)"
  globex_token="$(token_in_company grace globex)"
  token_without_company="$(token_for grace)"

  response_status="$(status_for "${TOP_LEVEL_PATH}" "${acme_token}")"
  expect_status "grace's listing in acme" "${response_status}" 200

  response_status="$(status_for "${TOP_LEVEL_PATH}" "${globex_token}")"
  expect_status "grace's listing in globex" "${response_status}" 200

  response_status="$(status_for "${TOP_LEVEL_PATH}" "${token_without_company}")"
  expect_status "grace's listing with no company named" "${response_status}" 401

  response_status="$(written_folder_status "${acme_token}" "${UNKNOWN_FOLDER_ID}")"
  expect_status "grace's POST below an unknown folder in acme, holding the write role there," "${response_status}" 404

  response_status="$(written_folder_status "${globex_token}" "${UNKNOWN_FOLDER_ID}")"
  expect_status "grace's POST below an unknown folder in globex, holding only the list role there," \
    "${response_status}" 403

  log_info "grace, a member of both companies, lists each one she names and is refused when she names none (401); \
her write role counts in acme (404 for an unknown folder), not in globex (403)"
}

check_stored_subject() {
  local alice_token
  local subject_in_token
  local stored_subject

  alice_token="$(token_for alice)"
  if ! subject_in_token="$(printf '%s' "${alice_token}" | token_subject)"; then
    fail "alice's token names no subject"
  fi

  if ! stored_subject="$(query_value "select sub from app_user where username = 'alice'")"; then
    fail "alice's user row could not be read"
  fi
  if [ "${stored_subject}" != "${subject_in_token}" ]; then
    fail "alice's user row holds sub [${stored_subject}], the token carries [${subject_in_token}]"
  fi

  log_info "alice's user row holds the token's sub"
}

check_refusals() {
  local alice_token
  local other_audience_token
  local other_audience_status

  alice_token="$(token_for alice)"
  check_not_found alice "${alice_token}" "${UNKNOWN_FOLDER_ID}"
  log_info "an unknown folder is answered 404 with a problem body"

  # admin-cli is built into every realm and issues tokens for the Admin API, not for workspace-api.
  if ! other_audience_token="$(user_token_from admin-cli alice)"; then
    fail "Keycloak issued no admin-cli token for alice"
  fi

  other_audience_status="$(status_for "${TOP_LEVEL_PATH}" "${other_audience_token}")"
  if [ "${other_audience_status}" != "401" ]; then
    fail "alice's admin-cli token answered ${other_audience_status}, expected 401"
  fi

  log_info "a token issued for another audience (alice through admin-cli) is refused (401)"
}

check_log_lines() {
  local frank_token
  local refusals_before
  local refused_response
  local request_status=0
  local refused_status
  local expected_refusals
  local application_log
  local refused_request_id

  frank_token="$(token_for frank)"
  refusals_before="$(refusal_line_count)"
  expected_refusals=$((refusals_before + 1))

  mark_inactive frank

  # Captured, not failed on, so frank is active again before a failure is reported.
  refused_response="$(http_call -H "Authorization: Bearer ${frank_token}" -H "traceparent: ${CLIENT_TRACEPARENT}" \
    "${API_URL}${TOP_LEVEL_PATH}")" || request_status=$?

  mark_active frank

  if [ "${request_status}" -ne 0 ]; then
    fail "GET ${TOP_LEVEL_PATH} as the inactive frank did not complete (curl exit ${request_status})"
  fi

  refused_status="$(status_of "${refused_response}")"
  if [ "${refused_status}" != "401" ]; then
    fail "an inactive user's request answered ${refused_status}, expected 401"
  fi

  wait_for_refusal_lines "${expected_refusals}"
  application_log="$(application_log_lines)"

  if ! refused_request_id="$(printf '%s\n' "${application_log}" | python3 -c "${REFUSED_REQUEST_LINE}" \
    "${expected_refusals}" "${CLIENT_TRACE_ID}" "${DISABLED_USER_REASON}")"; then
    fail "the application's log is not the ECS lines it should be; the reason is above"
  fi

  log_info "the first log line names the service; the refused request ${refused_request_id} has its own line, \
in the client's trace"
}

application_log_lines() {
  local application_log

  if ! application_log="$("${COMPOSE[@]}" logs --no-log-prefix --no-color app)"; then
    fail "the application's log could not be read"
  fi
  if [ -z "${application_log}" ]; then
    fail "the application wrote no log line"
  fi

  printf '%s\n' "${application_log}"
}

# Docker writes container logs asynchronously, so a line may arrive after the response.
wait_for_refusal_lines() {
  local expected_refusals="$1"
  local attempt=1
  local refusal_lines

  while [ "${attempt}" -le "${LOG_ATTEMPTS}" ]; do
    refusal_lines="$(refusal_line_count)"

    if [ "${refusal_lines}" -ge "${expected_refusals}" ]; then
      return 0
    fi

    sleep "${RETRY_INTERVAL_SECONDS}"
    attempt=$((attempt + 1))
  done

  fail "the log holds ${refusal_lines} lines of a disabled user's refusal after ${LOG_ATTEMPTS} attempts, \
expected ${expected_refusals}"
}

refusal_line_count() {
  log_line_count "\"reason\":\"${DISABLED_USER_REASON}\"" 'refusal lines'
}

log_line_count() {
  local line_pattern="$1"
  local counted_lines="$2"
  local application_log
  local matching_lines
  local grep_status=0

  application_log="$(application_log_lines)"
  matching_lines="$(printf '%s\n' "${application_log}" | grep -c "${line_pattern}")" || grep_status=$?

  if [ "${grep_status}" -gt 1 ]; then
    fail "counting the ${counted_lines} failed (grep exit ${grep_status})"
  fi

  printf '%s' "${matching_lines}"
}

wait_for() {
  local description="$1"
  local url="$2"
  local attempt=1

  while [ "${attempt}" -le "${ATTEMPTS}" ]; do
    if curl -fs -o /dev/null --connect-timeout "${CONNECT_TIMEOUT_SECONDS}" --max-time "${REQUEST_TIMEOUT_SECONDS}" \
      "${url}"; then
      log_info "${description} is up"
      return 0
    fi

    sleep "${RETRY_INTERVAL_SECONDS}"
    attempt=$((attempt + 1))
  done

  fail "${description} did not answer at ${url} within ${ATTEMPTS} attempts"
}

scrape_target_health() {
  local targets_response
  local target_health

  if ! targets_response="$(curl -fs --connect-timeout "${CONNECT_TIMEOUT_SECONDS}" \
    --max-time "${REQUEST_TIMEOUT_SECONDS}" "${PROMETHEUS_URL}/api/v1/targets?scrapePool=workspace")"; then
    printf 'unreadable (the targets API did not answer)'
    return 0
  fi

  if ! target_health="$(printf '%s' "${targets_response}" | python3 -c "${SCRAPE_TARGET_HEALTH}" 2> /dev/null)"; then
    printf 'unreadable (the targets API answered an unexpected body)'
    return 0
  fi

  printf '%s' "${target_health}"
}

check_prometheus_scrapes_the_application() {
  local attempt=1
  local target_health

  wait_for "Prometheus" "${PROMETHEUS_URL}/-/ready"

  while [ "${attempt}" -le "${ATTEMPTS}" ]; do
    target_health="$(scrape_target_health)"
    if [ "${target_health}" = "up" ]; then
      log_info "Prometheus scrapes the application"
      return 0
    fi

    sleep "${RETRY_INTERVAL_SECONDS}"
    attempt=$((attempt + 1))
  done

  fail "Prometheus's target for the application is ${target_health} after ${ATTEMPTS} attempts"
}

alert_rules_verdict() {
  local rules_response

  if ! rules_response="$(curl -fs --connect-timeout "${CONNECT_TIMEOUT_SECONDS}" \
    --max-time "${REQUEST_TIMEOUT_SECONDS}" "${PROMETHEUS_URL}/api/v1/rules")"; then
    printf 'the rules API did not answer\n' >&2
    return 1
  fi

  printf '%s' "${rules_response}" | python3 -c "${HEALTHY_ALERT_NAMES}" 2>&1
}

check_prometheus_loads_the_alert_rules() {
  local attempt=1
  local alert_names
  local verdict_status

  while [ "${attempt}" -le "${ATTEMPTS}" ]; do
    verdict_status=0
    alert_names="$(alert_rules_verdict)" || verdict_status=$?

    if [ "${verdict_status}" -eq 0 ]; then
      break
    fi

    if [ "${verdict_status}" -ne 3 ]; then
      fail "the alert rules are not healthy: $(on_one_line "${alert_names}")"
    fi

    sleep "${RETRY_INTERVAL_SECONDS}"
    attempt=$((attempt + 1))
  done

  if [ "${verdict_status}" -ne 0 ]; then
    fail "Prometheus has not evaluated the alert rules after ${ATTEMPTS} attempts"
  fi

  if [ -z "${alert_names}" ]; then
    fail "Prometheus holds no alert rule; rule_files in prometheus.yml or the rules mount is missing"
  fi

  log_info "Prometheus evaluates the alert rules, none firing: $(on_one_line "${alert_names}")"
}

# The management port is reachable only inside the compose network.
check_management_endpoint_takes_its_own_parameters() {
  local filtered_scrape="${MANAGEMENT_URL}/actuator/prometheus?includedNames=jvm_memory_used_bytes"

  if ! "${COMPOSE[@]}" exec -T app wget -q -O /dev/null "${filtered_scrape}"; then
    fail "the management port refused a scrape filtered by includedNames"
  fi

  log_info "the management port serves a scrape filtered by includedNames"
}

token_less_refusal_line_count() {
  log_line_count "${TOKEN_LESS_REFUSAL_LINE}" 'token-less refusal lines'
}

# A burst may straddle a clock minute, so two minutes' shares of lines are allowed.
check_token_less_refusal_lines_are_bounded() {
  local lines_before
  local lines_after
  local lines_written
  local refused_request=1
  local anonymous_status

  lines_before="$(token_less_refusal_line_count)"

  while [ "${refused_request}" -le "${TOKEN_LESS_BURST}" ]; do
    anonymous_status="$(anonymous_status_for "${TOP_LEVEL_PATH}")"
    if [ "${anonymous_status}" != "401" ]; then
      fail "request ${refused_request} of the token-less burst answered ${anonymous_status}, expected 401"
    fi
    refused_request=$((refused_request + 1))
  done

  sleep "${RETRY_INTERVAL_SECONDS}"
  lines_after="$(token_less_refusal_line_count)"
  lines_written=$((lines_after - lines_before))

  if [ "${lines_after}" -eq 0 ]; then
    fail "the log holds no line of a request refused for no token: ${TOKEN_LESS_REFUSAL_LINE}"
  fi

  if [ "${lines_written}" -gt "${TOKEN_LESS_LINES_IN_TWO_MINUTES}" ]; then
    fail "${TOKEN_LESS_BURST} requests without a token wrote ${lines_written} lines, the share allows \
${TOKEN_LESS_LINES_IN_TWO_MINUTES}"
  fi

  log_info "${TOKEN_LESS_BURST} requests without a token wrote ${lines_written} lines, within the share per minute"
}

check_dashboard_targets() {
  if ! "${SCRIPT_DIR}/check-dashboard-targets.sh"; then
    fail "a dashboard query returns no series from the stack"
  fi
}

check_identities() {
  if ! "${SCRIPT_DIR}/check-identity.sh"; then
    fail "the demonstration identities are not as expected"
  fi
}

main() {
  require_no_arguments "$@"
  cd "${REPOSITORY_ROOT}"
  require_packaged_jar

  start_stack
  reload_prometheus_configuration
  run_seed seed-companies "the demonstration companies"
  run_seed seed-content "the demonstration folders and policies"

  check_identities

  # An interrupted run may have left frank inactive, or erin with a limit that refuses her uploads.
  mark_active frank
  limit_storage_of erin "${DEFAULT_STORAGE_LIMIT}"

  check_unauthenticated_calls
  check_listings
  check_refused_without_role
  check_hidden_folder
  check_children
  check_subtree_and_tree
  check_wider_policy_inside
  check_folder_writes
  check_member_of_both_companies
  check_stored_subject
  check_user_status_and_stand_in
  check_refusals
  check_log_lines
  check_token_less_refusal_lines_are_bounded
  check_management_endpoint_takes_its_own_parameters
  check_prometheus_scrapes_the_application
  check_prometheus_loads_the_alert_rules
  check_dashboard_targets
  wait_for "Grafana" "${GRAFANA_URL}/api/health"

  log_info "all checks passed"
}

# Called plainly, not under `if !`: set -e stays armed in every function as a net beneath the explicit checks.
main "$@"
