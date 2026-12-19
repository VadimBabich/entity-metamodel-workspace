#!/usr/bin/env bash
#
# Fails when the files listed in .github/doc-ceilings.txt are longer than their ceiling: they may grow, but
# only by a raised ceiling, a diff line that a reviewer can question. Fails as well when a Markdown file
# names, in backticks, a path below a top-level file or folder of the repository that does not exist, or
# when a SKILL.md description is longer than the Agent Skills format allows.
#
# Usage:
#   check-doc-ceilings.sh          # the checked-out tree (Guards workflow)
#   check-doc-ceilings.sh staged   # content as staged in the index (pre-commit hook, commit gate)

set -euo pipefail

readonly CEILINGS_FILE='.github/doc-ceilings.txt'
readonly ENTRY_PATTERN='^[^[:space:]+]+(\+[^[:space:]+]+)* [0-9]+$'
readonly COMMENT_PATTERN='^#'
readonly SKILL_FILE_PATTERN='(^|/)SKILL\.md$'
readonly SKILL_LINE_LIMIT=500
readonly SKILL_DESCRIPTION_LIMIT=1024
readonly CONTENT_END='x'
readonly BACKTICK=$'\x60'
readonly PATH_TOKEN_PATTERN="${BACKTICK}[^${BACKTICK}[:space:]]+${BACKTICK}"
readonly NOT_A_LITERAL_PATH_PATTERN='[*?<>{}$…]|\.\.\.'
readonly GREP_NO_MATCH_STATUS=1
readonly NOT_IGNORED_STATUS=1
readonly USAGE_ERROR=2

covered_paths=''
top_level_names=''
failure_count=0

log_ok() {
  printf 'OK    %s\n' "$1"
}

log_error() {
  printf 'ERROR %s\n' "$1" >&2
}

failure() {
  log_error "$1"
  failure_count=$((failure_count + 1))
}

usage_error() {
  log_error "usage: $0 [staged]"
  exit "${USAGE_ERROR}"
}

# CONTENT_END follows the content because a command substitution drops trailing newlines, and those are the
# lines `wc -l` counts. The caller removes it.
content_of() {
  local mode="$1"
  local path="$2"

  if [ "${mode}" = 'staged' ]; then
    git cat-file blob ":${path}" 2>/dev/null || return 1
  else
    cat -- "${path}" 2>/dev/null || return 1
  fi

  printf '%s' "${CONTENT_END}"
}

line_count_of() {
  local content="$1"

  printf '%s\n' "$(($(printf '%s' "${content}" | wc -l)))"
}

exists_in() {
  local mode="$1"
  local path="$2"

  if [ "${mode}" = 'staged' ]; then
    git cat-file -e ":${path}" 2>/dev/null
  else
    [ -f "${path}" ]
  fi
}

# The tree's list holds every tracked file, so one deleted and not yet staged is dropped by exists_in.
documentation_paths() {
  local mode="$1"
  local listed_paths
  local listed_path

  if [ "${mode}" = 'staged' ]; then
    if ! listed_paths="$(git ls-files --cached -- '*.md')"; then
      return 1
    fi
  elif ! listed_paths="$(git ls-files --cached --others --exclude-standard -- '*.md')"; then
    return 1
  fi

  while IFS= read -r listed_path; do
    if [ -n "${listed_path}" ] && exists_in "${mode}" "${listed_path}"; then
      printf '%s\n' "${listed_path}"
    fi
  done <<< "${listed_paths}"
}

is_covered() {
  local path="$1"

  case $'\n'"${covered_paths}" in
    *$'\n'"${path}"$'\n'*)
      return 0
      ;;
  esac

  return 1
}

check_entry() {
  local mode="$1"
  local entry="$2"
  local entry_paths="${entry% *}"
  local ceiling="$((10#${entry##* }))"
  local paths=()
  local path
  local content
  local total_lines=0

  IFS='+' read -r -a paths <<< "${entry_paths}"

  for path in "${paths[@]}"; do
    if is_covered "${path}"; then
      failure "${CEILINGS_FILE} lists ${path} twice; keep one entry."
      continue
    fi

    covered_paths="${covered_paths}${path}"$'\n'

    if [[ "${path}" =~ ${SKILL_FILE_PATTERN} ]] && [ "${ceiling}" -gt "${SKILL_LINE_LIMIT}" ]; then
      failure "${path} has a ceiling of ${ceiling}; a SKILL.md may not pass ${SKILL_LINE_LIMIT} lines."
    fi

    if ! exists_in "${mode}" "${path}"; then
      failure "${CEILINGS_FILE} names ${path}, which does not exist (${mode}); remove the entry."
      continue
    fi

    if ! content="$(content_of "${mode}" "${path}")"; then
      failure "${path} could not be read (${mode})."
      continue
    fi

    total_lines=$((total_lines + $(line_count_of "${content%"${CONTENT_END}"}")))
  done

  if [ "${total_lines}" -gt "${ceiling}" ]; then
    failure "${entry_paths} has ${total_lines} lines; its ceiling is ${ceiling}. Cut something, or raise the ceiling in ${CEILINGS_FILE} in the same commit and say why in the commit body."
  fi
}

check_entries() {
  local mode="$1"
  local ceilings="$2"
  local entry
  local entry_count=0

  while IFS= read -r entry; do
    if [ -z "${entry}" ] || [[ "${entry}" =~ ${COMMENT_PATTERN} ]]; then
      continue
    fi

    entry_count=$((entry_count + 1))

    if ! [[ "${entry}" =~ ${ENTRY_PATTERN} ]]; then
      failure "${CEILINGS_FILE} has a line that is not '<path>[+<path>] <lines>': ${entry}"
      continue
    fi

    check_entry "${mode}" "${entry}"
  done <<< "${ceilings}"

  if [ "${entry_count}" -eq 0 ]; then
    failure "${CEILINGS_FILE} has no entry (${mode}), so nothing was checked."
    return 1
  fi
}

# Prints the text between `description:` and the next key of the front matter, its lines joined by spaces.
skill_description() {
  local skill_content="$1"

  awk '
    /^---[[:space:]]*$/ { fences++; next }
    fences != 1 { next }
    /^description:/ {
      in_description = 1
      sub(/^description:[[:space:]]*/, "")
      if ($0 !~ /^[>|][+-]?$/) { text = $0 }
      next
    }
    in_description && /^[[:space:]]/ {
      sub(/^[[:space:]]+/, "")
      if (text != "") { text = text " " }
      text = text $0
      next
    }
    { in_description = 0 }
    END { print text }
  ' <<< "${skill_content}"
}

check_skill_description() {
  local mode="$1"
  local path="$2"
  local content
  local description

  if ! content="$(content_of "${mode}" "${path}")"; then
    failure "${path} could not be read (${mode})."
    return 0
  fi

  if ! description="$(skill_description "${content%"${CONTENT_END}"}")"; then
    failure "the description of ${path} could not be read."
    return 0
  fi

  if [ "${#description}" -gt "${SKILL_DESCRIPTION_LIMIT}" ]; then
    failure "${path} has a description of ${#description} characters; the limit is ${SKILL_DESCRIPTION_LIMIT}."
  fi
}

# Every path of the mode, not only the Markdown files: the first segment of each is a top-level name.
top_level_names_in() {
  local mode="$1"
  local all_paths

  if [ "${mode}" = 'staged' ]; then
    if ! all_paths="$(git ls-files --cached)"; then
      return 1
    fi
  elif ! all_paths="$(git ls-files --cached --others --exclude-standard)"; then
    return 1
  fi

  printf '%s\n' "${all_paths}" | cut -d/ -f1 | sort -u
}

is_top_level_name() {
  local name="$1"

  case $'\n'"${top_level_names}"$'\n' in
    *$'\n'"${name}"$'\n'*)
      return 0
      ;;
  esac

  return 1
}

# A folder is no index entry, so the staged form asks for the files below the path.
path_exists_in() {
  local mode="$1"
  local path="$2"
  local staged_files

  if [ "${mode}" != 'staged' ]; then
    [ -e "${path}" ]
    return
  fi

  if ! staged_files="$(git --literal-pathspecs ls-files --cached -- "${path%/}")"; then
    return 1
  fi

  [ -n "${staged_files}" ]
}

# An ignored path passes: build output is named in the documents and is in no checkout.
check_named_path() {
  local mode="$1"
  local document="$2"
  local named_path="$3"
  local ignore_status=0

  if path_exists_in "${mode}" "${named_path}"; then
    return 0
  fi

  git check-ignore -q -- "${named_path}" || ignore_status=$?

  if [ "${ignore_status}" -eq 0 ]; then
    return 0
  fi

  if [ "${ignore_status}" -ne "${NOT_IGNORED_STATUS}" ]; then
    failure "whether ${named_path} is ignored could not be read (git check-ignore exit ${ignore_status})."
    return 0
  fi

  failure "${document} names ${named_path}, which does not exist (${mode}); correct the path or remove it."
}

check_named_paths() {
  local mode="$1"
  local document="$2"
  local content
  local tokens
  local token
  local grep_status=0

  if ! content="$(content_of "${mode}" "${document}")"; then
    failure "${document} could not be read (${mode})."
    return 0
  fi

  tokens="$(grep -oE "${PATH_TOKEN_PATTERN}" <<< "${content%"${CONTENT_END}"}")" || grep_status=$?

  if [ "${grep_status}" -eq "${GREP_NO_MATCH_STATUS}" ]; then
    return 0
  fi

  if [ "${grep_status}" -ne 0 ]; then
    failure "the backticked text of ${document} could not be read (grep exit ${grep_status})."
    return 0
  fi

  while IFS= read -r token; do
    token="${token#"${BACKTICK}"}"
    token="${token%"${BACKTICK}"}"

    if [[ "${token}" != */* ]] || [[ "${token}" =~ ${NOT_A_LITERAL_PATH_PATTERN} ]]; then
      continue
    fi

    if is_top_level_name "${token%%/*}"; then
      check_named_path "${mode}" "${document}" "${token}"
    fi
  done <<< "${tokens}"
}

check_documents() {
  local mode="$1"
  local documents="$2"
  local path

  while IFS= read -r path; do
    check_named_paths "${mode}" "${path}"

    if [[ "${path}" =~ ${SKILL_FILE_PATTERN} ]]; then
      check_skill_description "${mode}" "${path}"
    fi
  done <<< "${documents}"
}

main() {
  local mode="${1:-tree}"
  local repository_root
  local ceilings
  local documents
  local document_count

  if [ "$#" -gt 1 ] || { [ "${mode}" != 'tree' ] && [ "${mode}" != 'staged' ]; }; then
    usage_error
  fi

  if ! repository_root="$(git rev-parse --show-toplevel)"; then
    log_error "git could not open the repository"
    return 1
  fi

  cd "${repository_root}"

  if ! ceilings="$(content_of "${mode}" "${CEILINGS_FILE}")"; then
    log_error "${CEILINGS_FILE} is missing (${mode}), so no ceiling can be checked."
    return 1
  fi

  if ! documents="$(documentation_paths "${mode}")"; then
    log_error "could not list the Markdown files (${mode})"
    return 1
  fi

  if [ -z "${documents}" ]; then
    log_error "no Markdown file was found (${mode}), so nothing was checked."
    return 1
  fi

  if ! top_level_names="$(top_level_names_in "${mode}")" || [ -z "${top_level_names}" ]; then
    log_error "could not list the repository's top-level names (${mode})"
    return 1
  fi

  if ! check_entries "${mode}" "${ceilings%"${CONTENT_END}"}"; then
    return 1
  fi

  check_documents "${mode}" "${documents}"

  if [ "${failure_count}" -gt 0 ]; then
    return 1
  fi

  document_count="$(($(printf '%s\n' "${documents}" | wc -l)))"
  log_ok "the ceilings hold and ${document_count} documentation files name no missing path (${mode})"
}

if ! main "$@"; then
  exit 1
fi
