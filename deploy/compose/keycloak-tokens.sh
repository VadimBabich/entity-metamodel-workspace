#!/usr/bin/env bash
#
# Token helpers the local stack's check scripts source. Each prints its result on stdout, or a reason on stderr and
# returns 1 (2 for wrong arguments); it sets no shell options or traps, which belong to the caller. Needs curl, python3.

readonly KEYCLOAK_URL='http://localhost:8180'
readonly TOKEN_CLIENT='workspace-dev-cli'
readonly TOKEN_URL="${KEYCLOAK_URL}/realms/workspace/protocol/openid-connect/token"
readonly CONNECT_TIMEOUT_SECONDS=5
readonly REQUEST_TIMEOUT_SECONDS=30
readonly USAGE_STATUS=2

# argv: whom the token is for. stdin: a token endpoint's 200 answer. Prints the access token.
readonly ACCESS_TOKEN='
import json, sys
holder = sys.argv[1]
try:
    answer = json.load(sys.stdin)
except ValueError:
    sys.exit("no token for %s: the token endpoint answered 200 with a body that is not JSON" % holder)
if not isinstance(answer, dict) or not answer.get("access_token"):
    sys.exit("no token for %s: the token endpoint answered 200 without an access_token" % holder)
print(answer["access_token"])
'

# stdin: a token endpoint's error answer. Prints its OAuth error and description, nothing when it has none.
readonly OAUTH_ERROR_SUMMARY='
import json, sys
try:
    answer = json.load(sys.stdin)
except ValueError:
    sys.exit(0)
if isinstance(answer, dict) and answer.get("error"):
    print("%s: %s" % (answer["error"], answer.get("error_description", "")))
'

# stdin: an access token. Leaves its payload in claims; exits 1 with a reason when it is not a JWT.
readonly DECODE_TOKEN='
import base64, json, sys
token = sys.stdin.read().strip()
try:
    payload = token.split(".")[1]
    payload += "=" * (-len(payload) % 4)
    claims = json.loads(base64.urlsafe_b64decode(payload))
except (IndexError, ValueError) as error:
    sys.exit("the token is not a JWT: %s" % error)
if not isinstance(claims, dict):
    sys.exit("the token is not a JWT: its payload is not a JSON object")
'

readonly TOKEN_SUBJECT="${DECODE_TOKEN}"'
subject = claims.get("sub")
if not subject:
    sys.exit("the token names no subject")
print(subject)
'

# $@: curl arguments. Prints the body, then the HTTP status on a last line of its own. When the request cannot
# be completed, curl prints its reason on stderr and the status is curl's.
http_call() {
  curl -sS \
    --connect-timeout "${CONNECT_TIMEOUT_SECONDS}" \
    --max-time "${REQUEST_TIMEOUT_SECONDS}" \
    -w '\n%{http_code}' \
    "$@"
}

status_of() {
  printf '%s' "${1##*$'\n'}"
}

body_of() {
  printf '%s' "${1%$'\n'*}"
}

# stdin: an access token. Prints its sub claim.
token_subject() {
  python3 -c "${TOKEN_SUBJECT}"
}

access_token_of() {
  if [ "$#" -ne 2 ]; then
    printf 'usage: access_token_of <holder> <token endpoint response>\n' >&2
    return "${USAGE_STATUS}"
  fi

  local holder="$1"
  local token_response="$2"
  local response_status
  local error_summary

  response_status="$(status_of "${token_response}")"
  if [ "${response_status}" != "200" ]; then
    error_summary="$(body_of "${token_response}" | python3 -c "${OAUTH_ERROR_SUMMARY}")"
    printf 'no token for %s (HTTP %s) %s\n' "${holder}" "${response_status}" "${error_summary}" >&2
    return 1
  fi

  body_of "${token_response}" | python3 -c "${ACCESS_TOKEN}" "${holder}"
}

# Every demonstration password equals the user name. Further arguments go to curl.
requested_user_token() {
  local client="$1"
  local username="$2"
  shift 2
  local token_response

  if ! token_response="$(http_call -X POST "${TOKEN_URL}" \
    --data-urlencode 'grant_type=password' \
    --data-urlencode "client_id=${client}" \
    --data-urlencode "username=${username}" \
    --data-urlencode "password=${username}" \
    "$@")"; then
    printf 'no token for %s through %s: Keycloak did not answer at %s\n' "${username}" "${client}" "${TOKEN_URL}" >&2
    return 1
  fi

  access_token_of "${username} through ${client}" "${token_response}"
}

user_token_from() {
  if [ "$#" -ne 2 ]; then
    printf 'usage: user_token_from <client> <username>\n' >&2
    return "${USAGE_STATUS}"
  fi

  requested_user_token "$1" "$2"
}

user_token() {
  if [ "$#" -ne 1 ]; then
    printf 'usage: user_token <username>\n' >&2
    return "${USAGE_STATUS}"
  fi

  user_token_from "${TOKEN_CLIENT}" "$1"
}

# For a member of several companies, Keycloak names only the one the scope asks for.
user_token_in_company() {
  if [ "$#" -ne 2 ]; then
    printf 'usage: user_token_in_company <username> <organization alias>\n' >&2
    return "${USAGE_STATUS}"
  fi

  requested_user_token "${TOKEN_CLIENT}" "$1" --data-urlencode "scope=organization:$2"
}
