#!/usr/bin/env bash
#
# Merges a Dependabot pull request into main when every update in it is minor or patch and every check of its last
# commit passed, then starts CI on main. A pull request that does not qualify stays open, and the exit code is 0.
#
# Usage, with GH_TOKEN and GITHUB_REPOSITORY set:
#   merge-dependabot-update.sh <pull request number> <checked commit>

set -euo pipefail

readonly USAGE_ERROR=2
readonly DEPENDABOT='dependabot[bot]'
# GitHub refuses a merge that changes a workflow when it is made with a workflow's own token.
readonly WORKFLOW_UPDATE_BRANCHES='dependabot/github_actions/'
readonly MUTATION_TESTING_DEPENDENCY='org.pitest:'
readonly REQUIRED_WORKFLOWS=('CI' 'Guards' 'CodeQL' 'Dependency review')

log_ok() {
  printf 'OK    %s\n' "$1"
}

log_warn() {
  printf 'WARN  %s\n' "$1" >&2
}

log_error() {
  printf 'ERROR %s\n' "$1" >&2
}

# Reads one GitHub API resource and prints what the jq filter selects.
read_api() {
  local resource="$1"
  local filter="$2"

  if ! gh api --paginate "repos/${GITHUB_REPOSITORY}/${resource}" --jq "${filter}"; then
    log_error "reading ${resource} from GitHub failed"
    return 1
  fi
}

# Prints why the pull request itself does not qualify; prints nothing when it does.
pull_request_obstacle() {
  local pull_request="$1"
  local checked_sha="$2"
  local facts
  local author state base_branch head_sha head_branch

  if ! facts="$(read_api "pulls/${pull_request}" \
    '[.user.login, .state, .base.ref, .head.sha, .head.ref] | @tsv')"; then
    return 1
  fi

  IFS=$'\t' read -r author state base_branch head_sha head_branch <<< "${facts}"

  if [ "${author}" != "${DEPENDABOT}" ]; then
    printf 'its author is %s' "${author}"
  elif [ "${state}" != 'open' ]; then
    printf 'it is %s' "${state}"
  elif [ "${base_branch}" != 'main' ]; then
    printf 'it targets %s' "${base_branch}"
  elif [ "${head_sha}" != "${checked_sha}" ]; then
    printf 'it has newer commits than %s' "${checked_sha}"
  elif [[ "${head_branch}" == "${WORKFLOW_UPDATE_BRANCHES}"* ]]; then
    printf 'it changes a workflow, which needs a merge by hand'
  fi
}

# Prints why the commits do not qualify.
commits_obstacle() {
  local pull_request="$1"
  local foreign_commits

  if ! foreign_commits="$(read_api "pulls/${pull_request}/commits" \
    ".[] | select(.author.login != \"${DEPENDABOT}\" or (.commit.verification.verified | not)) | .sha")"; then
    return 1
  fi

  if [ -n "${foreign_commits}" ]; then
    printf 'it holds a commit that Dependabot did not sign'
  fi
}

# Prints why the updates do not qualify. Dependabot lists each update and its size in the commit message.
updates_obstacle() {
  local pull_request="$1"
  local mutation_testing_updates
  local major_changes
  local update_types
  local update_type

  if ! mutation_testing_updates="$(read_api "pulls/${pull_request}/commits" \
    ".[].commit.message | select(contains(\"dependency-name: ${MUTATION_TESTING_DEPENDENCY}\"))")"; then
    return 1
  fi

  if [ -n "${mutation_testing_updates}" ]; then
    printf 'it updates PIT, which no check of a pull request runs'
    return 0
  fi

  if ! major_changes="$(read_api "pulls/${pull_request}/commits" \
    '.[].commit.message | capture("from v?(?<old>[0-9]+)\\S* to v?(?<new>[0-9]+)"; "g") | select(.old != .new) | "\(.old) to \(.new)"')"; then
    return 1
  fi

  if [ -n "${major_changes}" ]; then
    printf 'it changes a major version: %s' "$(tr '\n' ';' <<< "${major_changes}")"
    return 0
  fi

  if ! update_types="$(read_api "pulls/${pull_request}/commits" \
    '.[].commit.message | split("- dependency-name: ")[1:][] | (capture("update-type: (?<type>\\S+)").type) // "unstated"')"; then
    return 1
  fi

  if [ -z "${update_types}" ]; then
    printf 'its commits list no update'
    return 0
  fi

  while IFS= read -r update_type; do
    case "${update_type}" in
      version-update:semver-minor | version-update:semver-patch) ;;
      *)
        printf 'it holds an update of type %s' "${update_type}"
        return 0
        ;;
    esac
  done <<< "${update_types}"
}

# Prints why the checks do not allow a merge. A required workflow that has not started yet has no check to wait for,
# so each one is looked up by name as well.
checks_obstacle() {
  local checked_sha="$1"
  local unfinished_checks
  local workflow_name
  local conclusion

  for workflow_name in "${REQUIRED_WORKFLOWS[@]}"; do
    if ! conclusion="$(read_api "actions/runs?head_sha=${checked_sha}&event=pull_request&per_page=100" \
      "[.workflow_runs[] | select(.name == \"${workflow_name}\")] | max_by(.run_number) | .conclusion // \"not finished\"")"; then
      return 1
    fi

    if [ "${conclusion}" != 'success' ]; then
      printf 'the workflow %s is: %s' "${workflow_name}" "${conclusion}"
      return 0
    fi
  done

  if ! unfinished_checks="$(read_api "commits/${checked_sha}/check-runs?per_page=100" \
    '.check_runs[] | select(IN(.conclusion; "success", "neutral", "skipped") | not) | .name')"; then
    return 1
  fi

  if [ -n "${unfinished_checks}" ]; then
    printf 'these checks have not passed: %s' "$(tr '\n' ';' <<< "${unfinished_checks}")"
  fi
}

base_obstacle() {
  local checked_sha="$1"
  local missing_commits

  if ! missing_commits="$(read_api "compare/main...${checked_sha}" '.behind_by')"; then
    return 1
  fi

  if [ "${missing_commits}" != '0' ]; then
    printf 'it was tested without %s newer commit(s) of main; comment "@dependabot rebase"' "${missing_commits}"
  fi
}

first_obstacle() {
  local pull_request="$1"
  local checked_sha="$2"
  local obstacle

  if ! obstacle="$(pull_request_obstacle "${pull_request}" "${checked_sha}")"; then
    return 1
  fi

  if [ -z "${obstacle}" ] && ! obstacle="$(commits_obstacle "${pull_request}")"; then
    return 1
  fi

  if [ -z "${obstacle}" ] && ! obstacle="$(updates_obstacle "${pull_request}")"; then
    return 1
  fi

  if [ -z "${obstacle}" ] && ! obstacle="$(checks_obstacle "${checked_sha}")"; then
    return 1
  fi

  if [ -z "${obstacle}" ] && ! obstacle="$(base_obstacle "${checked_sha}")"; then
    return 1
  fi

  printf '%s' "${obstacle}"
}

merge() {
  local pull_request="$1"
  local checked_sha="$2"

  if ! gh pr merge "${pull_request}" --repo "${GITHUB_REPOSITORY}" --rebase --match-head-commit "${checked_sha}"; then
    log_error "merging #${pull_request} failed; if it conflicts with main, Dependabot rebases it"
    return 1
  fi

  log_ok "merged #${pull_request} at ${checked_sha}"

  if ! gh workflow run ci.yml --repo "${GITHUB_REPOSITORY}" --ref main; then
    log_error "#${pull_request} is merged, but CI on main did not start; start it by hand"
    return 1
  fi
}

main() {
  local obstacle

  if [ "$#" -ne 2 ] || [ -z "$1" ] || [ -z "$2" ] || [ -z "${GITHUB_REPOSITORY:-}" ]; then
    log_error "usage: GITHUB_REPOSITORY=<owner/name> $0 <pull request number> <checked commit>"
    exit "${USAGE_ERROR}"
  fi

  if ! obstacle="$(first_obstacle "$1" "$2")"; then
    return 1
  fi

  if [ -n "${obstacle}" ]; then
    log_warn "#$1 stays open: ${obstacle}"
    return 0
  fi

  merge "$1" "$2"
}

if ! main "$@"; then
  exit 1
fi
