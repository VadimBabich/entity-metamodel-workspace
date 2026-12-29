#!/usr/bin/env bash
#
# Checks that every demonstration user's token carries the claims and roles the application relies on, and that no
# client of the realm signs in on its own. Needs only Keycloak:
#
#   docker compose -f deploy/compose/compose.yaml up -d --wait keycloak
#   deploy/compose/check-identity.sh
#
# Read-only. Exits 0 when every check passes, 1 when one fails or Keycloak cannot be reached, 2 when given arguments.

set -euo pipefail

source "$(dirname "$0")/keycloak-tokens.sh"

readonly USAGE_ERROR=2
readonly REALM_URL="${KEYCLOAK_URL}/realms/workspace"
readonly ADMIN_URL="${KEYCLOAK_URL}/admin/realms/workspace"
readonly AUDIENCE='workspace-api'
readonly REMOVED_CLIENT='workspace-sync'
readonly START_KEYCLOAK_HINT='start it with: docker compose -f deploy/compose/compose.yaml up -d --wait keycloak'
readonly STALE_REALM_HINT='the realm in Keycloak may predate the realm file: Keycloak imports it only when the realm does not exist yet; see "Applying an edit to the realm file" in deploy/compose/README.md'

# username, organization alias, API role, administrator role, stand-in role (each -|name).
readonly IDENTITIES=(
  'alice acme assign - stand-in'
  'ivan acme list company-admin -'
  'carol acme list - -'
  'dave acme read - -'
  'erin acme write - -'
  'frank acme delete - -'
  'heidi acme - - -'
  'bob globex write - -'
)

readonly MEMBER_OF_BOTH_COMPANIES='grace'
# organization alias, API role.
readonly ROLES_OF_THE_MEMBER_OF_BOTH=(
  'acme write'
  'globex list'
)

# argv: username, organization alias, audience, API role, administrator role, stand-in role (each -|name), client.
# Prints one line per problem, nothing when the token is as expected.
readonly CLAIM_PROBLEMS="${DECODE_TOKEN}"'
username, organization, audience, api_role, administrator_role, stand_in_role, client = sys.argv[1:8]
API_ROLES = ["list", "read", "write", "delete", "assign"]
STAND_IN_ROLE = "stand-in"
ADMINISTRATOR_ROLE = "company-admin"


def realm_roles_in(holder):
    return holder.get("realm_access", {}).get("roles", [])


def api_roles_in(holder):
    return sorted(holder.get("resource_access", {}).get(audience, {}).get("roles", []))


if not claims.get("sub"):
    print("no sub")
if claims.get("preferred_username") != username:
    print("preferred_username is %r" % claims.get("preferred_username"))
if claims.get("email") != username + "@example.org":
    print("email is %r" % claims.get("email"))

organization_claim = claims.get("organization")
company_entry = {}
if isinstance(organization_claim, list):
    print("organization is the list %r, expected an object" % organization_claim)
elif not isinstance(organization_claim, dict) or list(organization_claim) != [organization]:
    print("organization is %r, expected an object with the one entry %r" % (organization_claim, organization))
else:
    company_entry = organization_claim[organization]

if claims.get("aud") != audience:
    print("aud is %r, expected %r" % (claims.get("aud"), audience))

expected_realm_roles = []
if administrator_role != "-":
    expected_realm_roles = [administrator_role]
realm_roles = realm_roles_in(company_entry)
if realm_roles != expected_realm_roles:
    print("the realm roles in the organization are %r, expected %r" % (realm_roles, expected_realm_roles))

if claims.get("azp") != client:
    print("azp is %r, expected %r" % (claims.get("azp"), client))
expected_api_roles = []
if api_role != "-":
    expected_api_roles = API_ROLES[:API_ROLES.index(api_role) + 1]
if stand_in_role != "-":
    expected_api_roles = expected_api_roles + [stand_in_role]
expected_api_roles = sorted(expected_api_roles)
api_roles = api_roles_in(company_entry)
if api_roles != expected_api_roles:
    print("the API roles in the organization are %r, expected %r" % (api_roles, expected_api_roles))

for role in realm_roles_in(claims) + api_roles_in(claims):
    if role in API_ROLES + [STAND_IN_ROLE, ADMINISTRATOR_ROLE]:
        print("the role %s stands outside the organization" % role)
'

# stdin: an access token. Prints its organization claim, nothing when the claim is absent or empty.
readonly NAMED_ORGANIZATIONS="${DECODE_TOKEN}"'
organization_claim = claims.get("organization")
if organization_claim:
    print(json.dumps(organization_claim))
'

readonly OAUTH_ERROR='
import json, sys
print(json.load(sys.stdin).get("error", ""))
'

log_info() {
  printf '[identity] %s\n' "$1" >&2
}

log_error() {
  printf '[identity] FAILED: %s\n' "$1" >&2
}

require_command() {
  local command_name="$1"

  if ! command -v "${command_name}" > /dev/null; then
    log_error "${command_name} is not installed; this check needs curl and python3"
    return 1
  fi
}

require_realm() {
  local realm_response
  local realm_status

  if ! realm_response="$(http_call "${REALM_URL}")"; then
    log_error "Keycloak does not answer at ${KEYCLOAK_URL}; ${START_KEYCLOAK_HINT}"
    return 1
  fi

  realm_status="$(status_of "${realm_response}")"
  if [ "${realm_status}" = "404" ]; then
    log_error "Keycloak has no realm workspace; it imports deploy/compose/keycloak/import/workspace-realm.json at start-up, so its log says why the import failed"
    return 1
  fi

  if [ "${realm_status}" != "200" ]; then
    log_error "Keycloak answered HTTP ${realm_status} for the realm at ${REALM_URL}, expected 200"
    return 1
  fi
}

check_token_claims() {
  local username="$1"
  local organization="$2"
  local api_role="$3"
  local administrator_role="$4"
  local stand_in_role="$5"
  local access_token="$6"
  local claim_problems

  if ! claim_problems="$(printf '%s' "${access_token}" | python3 -c "${CLAIM_PROBLEMS}" \
    "${username}" "${organization}" "${AUDIENCE}" "${api_role}" "${administrator_role}" "${stand_in_role}" \
    "${TOKEN_CLIENT}" 2> /dev/null)"; then
    log_error "${username}'s token could not be decoded as a JWT"
    return 1
  fi

  if [ -z "${claim_problems}" ]; then
    return 0
  fi

  if [[ "${claim_problems}" == *"no sub"* || "${claim_problems}" == *"organization is the list"* ]]; then
    claim_problems="${claim_problems}; ${STALE_REALM_HINT}"
  fi

  log_error "${username}'s token: ${claim_problems//$'\n'/; }"
  return 1
}

check_demonstration_tokens() {
  local identity
  local username
  local organization
  local api_role
  local administrator_role
  local stand_in_role
  local access_token
  local checked_users=0

  for identity in "${IDENTITIES[@]}"; do
    read -r username organization api_role administrator_role stand_in_role <<< "${identity}"

    if ! access_token="$(user_token "${username}")"; then
      log_error "Keycloak issued no token for ${username}; ${STALE_REALM_HINT}"
      return 1
    fi

    if ! check_token_claims "${username}" "${organization}" "${api_role}" "${administrator_role}" \
      "${stand_in_role}" "${access_token}"; then
      return 1
    fi

    checked_users=$((checked_users + 1))
  done

  log_info "the token of every demonstration user of one company (${checked_users}) carries its profile, one organization, its client and its roles"
}

check_token_names_the_company_asked_for() {
  local company_role
  local organization
  local api_role
  local access_token

  for company_role in "${ROLES_OF_THE_MEMBER_OF_BOTH[@]}"; do
    read -r organization api_role <<< "${company_role}"

    if ! access_token="$(user_token_in_company "${MEMBER_OF_BOTH_COMPANIES}" "${organization}")"; then
      log_error "Keycloak issued no token for ${MEMBER_OF_BOTH_COMPANIES} in ${organization}; ${STALE_REALM_HINT}"
      return 1
    fi

    if ! check_token_claims "${MEMBER_OF_BOTH_COMPANIES}" "${organization}" "${api_role}" - - "${access_token}"; then
      log_error "${MEMBER_OF_BOTH_COMPANIES}'s token asked for ${organization} is not as expected; the reason is above"
      return 1
    fi

    log_info "${MEMBER_OF_BOTH_COMPANIES}'s token asked for ${organization} names that company alone, with the role ${api_role}"
  done
}

check_token_without_a_company_asked_for() {
  local access_token
  local named_organizations

  if ! access_token="$(user_token "${MEMBER_OF_BOTH_COMPANIES}")"; then
    log_error "Keycloak issued no token for ${MEMBER_OF_BOTH_COMPANIES}; ${STALE_REALM_HINT}"
    return 1
  fi

  if ! named_organizations="$(printf '%s' "${access_token}" | python3 -c "${NAMED_ORGANIZATIONS}" 2> /dev/null)"; then
    log_error "${MEMBER_OF_BOTH_COMPANIES}'s token could not be decoded as a JWT"
    return 1
  fi

  if [ -n "${named_organizations}" ]; then
    log_error "${MEMBER_OF_BOTH_COMPANIES}'s token asked for no company names ${named_organizations}, expected none"
    return 1
  fi

  log_info "${MEMBER_OF_BOTH_COMPANIES}'s token asked for no company names none"
}

# The application calls no Admin API, so the realm keeps no client that signs in without a user. Without a
# secret, Keycloak answers unauthorized_client for a client it knows and invalid_client for one it does not.
check_removed_client_is_unknown() {
  local token_response
  local response_status
  local oauth_error

  if ! token_response="$(http_call -X POST "${TOKEN_URL}" \
    -d grant_type=client_credentials -d "client_id=${REMOVED_CLIENT}")"; then
    log_error "Keycloak's token endpoint does not answer at ${TOKEN_URL}; ${START_KEYCLOAK_HINT}"
    return 1
  fi

  response_status="$(status_of "${token_response}")"
  if ! oauth_error="$(body_of "${token_response}" | python3 -c "${OAUTH_ERROR}" 2> /dev/null)"; then
    log_error "asking for a ${REMOVED_CLIENT} token was answered HTTP ${response_status} without an OAuth error body"
    return 1
  fi

  if [ "${oauth_error}" != "invalid_client" ]; then
    log_error "Keycloak still knows ${REMOVED_CLIENT} (error '${oauth_error}', expected invalid_client); ${STALE_REALM_HINT}"
    return 1
  fi

  log_info "Keycloak knows no ${REMOVED_CLIENT} client"
}

check_user_token_refused_on_admin_api() {
  local access_token
  local subject
  local admin_response
  local admin_status

  if ! access_token="$(user_token alice)"; then
    log_error "Keycloak issued no token for alice; ${STALE_REALM_HINT}"
    return 1
  fi

  if ! subject="$(printf '%s' "${access_token}" | token_subject 2> /dev/null)"; then
    log_error "alice's token names no subject"
    return 1
  fi

  if ! admin_response="$(http_call -H "Authorization: Bearer ${access_token}" \
    "${ADMIN_URL}/organizations/members/${subject}/organizations")"; then
    log_error "Keycloak's Admin API does not answer at ${ADMIN_URL}; ${START_KEYCLOAK_HINT}"
    return 1
  fi

  admin_status="$(status_of "${admin_response}")"
  if [ "${admin_status}" != "401" ]; then
    log_error "alice's own token read the Admin API (HTTP ${admin_status}), expected 401"
    return 1
  fi

  log_info "a user's own token is refused on the Admin API (401)"
}

main() {
  if [ "$#" -gt 0 ]; then
    log_error "takes no arguments, got $#; usage: $0"
    exit "${USAGE_ERROR}"
  fi

  if ! require_command curl; then
    return 1
  fi

  if ! require_command python3; then
    return 1
  fi

  if ! require_realm; then
    return 1
  fi

  if ! check_demonstration_tokens; then
    return 1
  fi

  if ! check_token_names_the_company_asked_for; then
    return 1
  fi

  if ! check_token_without_a_company_asked_for; then
    return 1
  fi

  if ! check_removed_client_is_unknown; then
    return 1
  fi

  if ! check_user_token_refused_on_admin_api; then
    return 1
  fi
}

if ! main "$@"; then
  exit 1
fi
