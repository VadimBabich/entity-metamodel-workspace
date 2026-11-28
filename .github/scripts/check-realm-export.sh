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

try:
    realm = json.load(open(sys.argv[1]))
except json.JSONDecodeError as error:
    print("not JSON: %s" % error, file=sys.stderr)
    sys.exit(2)

scope_names = []
for scope in realm.get("clientScopes", []):
    scope_names.append(scope.get("name"))
if "basic" not in scope_names:
    print("no basic client scope: tokens would carry no sub")

key_providers = realm.get("components", {}).get("org.keycloak.keys.KeyProvider", [])
if key_providers:
    print("%d key provider component(s): the export came from the server" % len(key_providers))

if "privateKey" in json.dumps(realm):
    print("a privateKey value")

for client in realm.get("clients", []):
    if client.get("secret") is not None:
        print("client %s carries a secret" % client.get("clientId"))
    if client.get("serviceAccountsEnabled"):
        print("client %s has a service account" % client.get("clientId"))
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
