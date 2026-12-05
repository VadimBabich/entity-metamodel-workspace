#!/usr/bin/env bash
#
# End-to-end check of the local stack: seeds the demonstration data, runs check-identity.sh, and checks every user's
# listings and refusals and Prometheus's scrape. Run after `./mvnw -B package -DskipTests`, from any directory:
#
#   deploy/compose/smoke-test.sh
#
# Starts the stack with every profile and leaves it running, `docker compose -f deploy/compose/compose.yaml --profile
# app --profile observability down -v` removes it; a second run reaches the same end state. Exits 0 when every check
# passes, 1 when one fails, 2 when given arguments.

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
readonly ATTEMPTS=60
readonly RETRY_INTERVAL_SECONDS=2
readonly UNKNOWN_FOLDER_ID=9007199254740991
readonly ACME_TOP_LEVEL_FOLDERS=3
readonly GLOBEX_TOP_LEVEL_FOLDERS=1

# username, company, the top level as name=read, sorted. frank's handbook is list-only for others,
# carol's unshared folder is hidden from others, and carol's role is list.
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
items = json.load(sys.stdin)["items"]
print(",".join(sorted(item["name"] + "=" + str(item["capabilities"]["read"]).lower() for item in items)))
'

readonly ITEMS_IN_ORDER='
import json, sys
print(",".join(item["kind"] + ":" + item["name"] for item in json.load(sys.stdin)["items"]))
'

readonly TREE_FOLDERS='
import json, sys
tree = json.load(sys.stdin)
folders = ",".join(folder["name"] + "@" + str(folder["depth"]) for folder in tree["folders"])
print(folders + " truncated=" + str(tree["truncated"]).lower())
'

readonly ITEM_IDS='
import json, sys
for item in json.load(sys.stdin)["items"]:
    print(item["id"])
'

readonly NEXT_CURSOR='
import json, sys
print(json.load(sys.stdin).get("nextCursor", ""))
'

readonly SCRAPE_TARGET_HEALTH='
import json, sys
targets = json.load(sys.stdin)["data"]["activeTargets"]
if targets:
    print(targets[0]["health"])
else:
    print("none")
'

log_info() {
  printf '[smoke] %s\n' "$1" >&2
}

fail() {
  printf '[smoke] FAILED: %s\n' "$1" >&2
  exit 1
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

acme_folder_id() {
  local folder_name="$1"
  local folder_id

  if ! folder_id="$(query_value "select node.node_id from node join company using (company_id)
    where company.alias = 'acme' and node.name = '${folder_name}'")"; then
    fail "the id of acme's folder ${folder_name} could not be read"
  fi

  if [[ ! "${folder_id}" =~ ^[0-9]+$ ]]; then
    fail "acme has no single folder named ${folder_name}: the query returned [${folder_id}]"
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
  if [ "${response_status}" != "200" ]; then
    fail "${username}'s GET ${path} answered HTTP ${response_status}, expected 200"
  fi

  body_of "${api_response}"
}

read_page() {
  local page_description="$1"
  local page_program="$2"
  local page_body="$3"
  local page_content

  if ! page_content="$(printf '%s' "${page_body}" | python3 -c "${page_program}" 2> /dev/null)"; then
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
  if [ "${items}" != "FOLDER:drafts,FILE:brief.txt,FILE:budget.txt" ]; then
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

# Reads the top level twice and prints its folder ids, one per line.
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

  if [ "${items}" != "FOLDER:drafts,FILE:brief.txt,FILE:budget.txt" ]; then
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

  log_info "an item's own policy replaces its folder's: alice reads the brief in frank's list-only handbook, nothing else"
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

# The management port is published only to the compose network, so the request is made from inside the container.
check_management_endpoint_takes_its_own_parameters() {
  local filtered_scrape="${MANAGEMENT_URL}/actuator/prometheus?includedNames=jvm_memory_used_bytes"

  if ! "${COMPOSE[@]}" exec -T app wget -q -O /dev/null "${filtered_scrape}"; then
    fail "the management port refused a scrape filtered by includedNames"
  fi
  log_info "the management port serves a scrape filtered by includedNames"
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
  check_unauthenticated_calls
  check_listings
  check_refused_without_role
  check_hidden_folder
  check_children
  check_subtree_and_tree
  check_wider_policy_inside
  check_stored_subject
  check_refusals
  check_management_endpoint_takes_its_own_parameters
  check_prometheus_scrapes_the_application
  wait_for "Grafana" "${GRAFANA_URL}/api/health"

  log_info "all checks passed"
}

# Called plainly, not under `if !`: set -e stays armed in every function as a net beneath the explicit checks.
main "$@"
