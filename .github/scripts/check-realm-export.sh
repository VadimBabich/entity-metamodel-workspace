#!/usr/bin/env bash
#
# Fails when the Keycloak realm export would issue tokens without `sub`, or carries what an export
# made by the server carries and a commit must not: key providers, private keys, a client secret or
# service account (the application calls no Admin API).
#
# Usage:
#   check-realm-export.sh                  # the committed export (Guards workflow)
#   check-realm-export.sh <realm.json>     # another file

set -euo pipefail

readonly DEFAULT_EXPORT='deploy/compose/keycloak/import/workspace-realm.json'
readonly USAGE_ERROR=2

# argv: export file. Prints one line per problem; exits 2 when the file is not JSON.
readonly PROBLEMS='
import json, sys

KEY_PROVIDER_COMPONENT = "org.keycloak.keys.KeyProvider"
SUB_CARRYING_SCOPE = "basic"
UNREADABLE_INPUT = 2


def loaded_realm(export_path):
    try:
        with open(export_path) as export_file:
            return json.load(export_file)
    except json.JSONDecodeError as error:
        print("not JSON: %s" % error, file=sys.stderr)
        sys.exit(UNREADABLE_INPUT)


def scope_problems(realm):
    scope_names = set()

    for scope in realm.get("clientScopes", []):
        scope_names.add(scope.get("name"))

    if SUB_CARRYING_SCOPE not in scope_names:
        return ["no basic client scope: tokens would carry no sub"]

    return []


def key_problems(realm):
    problems = []
    components = realm.get("components", {})
    key_providers = components.get(KEY_PROVIDER_COMPONENT, [])

    if key_providers:
        problems.append("%d key provider component(s): the export came from the server" % len(key_providers))

    serialized_realm = json.dumps(realm)

    if "privateKey" in serialized_realm:
        problems.append("a privateKey value")

    return problems


def client_problems(realm):
    problems = []

    for client in realm.get("clients", []):
        client_id = client.get("clientId")

        if client.get("secret") is not None:
            problems.append("client %s carries a secret" % client_id)

        if client.get("serviceAccountsEnabled"):
            problems.append("client %s has a service account" % client_id)

    return problems


def main():
    realm = loaded_realm(sys.argv[1])
    problems = scope_problems(realm) + key_problems(realm) + client_problems(realm)

    for problem in problems:
        print(problem)


main()
'

if [ "$#" -gt 1 ]; then
  printf 'usage: %s [realm.json]\n' "$0" >&2
  exit "${USAGE_ERROR}"
fi

export_file="${1:-${DEFAULT_EXPORT}}"
if [ ! -f "${export_file}" ]; then
  printf 'ERROR realm export not found: %s\n' "${export_file}" >&2
  exit 1
fi

problems="$(python3 -c "${PROBLEMS}" "${export_file}")"

if [ -z "${problems}" ]; then
  printf 'OK    realm export has the basic scope and no key, secret or service account (%s)\n' \
    "${export_file}"
  exit 0
fi

printf 'ERROR realm export %s:\n' "${export_file}" >&2
printf '%s\n' "${problems}" | sed 's/^/  /' >&2
exit 1
