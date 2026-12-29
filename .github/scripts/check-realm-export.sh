#!/usr/bin/env bash
#
# Fails when the Keycloak realm export would issue tokens without `sub`, or carries keys, a client
# secret or a service account. An export made by the server holds the realm's private keys.
#
# Only an organization group may hold one of the application's roles, which count per company. It may
# name only roles the file defines, because the import creates an unknown one silently.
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
ADMINISTRATOR_ROLE = "company-admin"
API_CLIENT = "workspace-api"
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


# Undefined roles count too, because the import creates them.
def application_roles(realm_roles, client_roles):
    held_roles = list(client_roles.get(API_CLIENT, []))

    if ADMINISTRATOR_ROLE in realm_roles:
        held_roles.append(ADMINISTRATOR_ROLE)

    return held_roles


# A composite of the default role is held by every user of the realm.
def default_role_problems(realm):
    problems = []
    default_role = realm.get("defaultRole", {}).get("name", "default-roles-%s" % realm.get("realm"))

    for role in realm.get("roles", {}).get("realm", []):
        if role.get("name") != default_role:
            continue

        composites = role.get("composites", {})

        for held_role in application_roles(composites.get("realm", []), composites.get("client", {})):
            problems.append("every user is given %s by the default role %s" % (held_role, default_role))

    return problems


def direct_role_problems(holder, role_holder):
    problems = []

    for held_role in application_roles(role_holder.get("realmRoles", []), role_holder.get("clientRoles", {})):
        problems.append("%s holds %s directly: only an organization group may give it" % (holder, held_role))

    return problems


def user_problems(realm):
    problems = []

    for user in realm.get("users", []):
        problems += direct_role_problems("user %s" % user.get("username"), user)

    return problems


def with_subgroups(groups, parent_path=""):
    groups_by_path = []

    for group in groups:
        group_path = "%s/%s" % (parent_path, group.get("name"))
        groups_by_path.append((group_path, group))
        groups_by_path += with_subgroups(group.get("subGroups", []), group_path)

    return groups_by_path


def realm_group_problems(realm):
    problems = []

    for group_path, group in with_subgroups(realm.get("groups", [])):
        problems += direct_role_problems("realm group %s" % group_path, group)

    return problems


def role_names(roles):
    return [role.get("name") for role in roles]


def undefined_roles(group, defined_roles):
    undefined = []
    defined_realm_roles = role_names(defined_roles.get("realm", []))

    for realm_role in group.get("realmRoles", []):
        if realm_role not in defined_realm_roles:
            undefined.append("realm role %s" % realm_role)

    for client_id, client_roles in group.get("clientRoles", {}).items():
        defined_client_roles = role_names(defined_roles.get("client", {}).get(client_id, []))

        for client_role in client_roles:
            if client_role not in defined_client_roles:
                undefined.append("role %s of the client %s" % (client_role, client_id))

    return undefined


def organization_group_problems(realm):
    problems = []

    for organization in realm.get("organizations", []):
        for group_path, group in with_subgroups(organization.get("groups", [])):
            for undefined_role in undefined_roles(group, realm.get("roles", {})):
                problems.append("group %s of the organization %s names the %s, which the file does not define"
                                % (group_path, organization.get("alias"), undefined_role))

    return problems


def main():
    realm = loaded_realm(sys.argv[1])
    problems = scope_problems(realm) + key_problems(realm) + client_problems(realm)
    problems += default_role_problems(realm) + user_problems(realm) + realm_group_problems(realm)
    problems += organization_group_problems(realm)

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
  printf 'OK    realm export has the basic scope, no key, secret or service account, and roles only in organization groups (%s)\n' \
    "${export_file}"
  exit 0
fi

printf 'ERROR realm export %s:\n' "${export_file}" >&2
printf '%s\n' "${problems}" | sed 's/^/  /' >&2
exit 1
