#!/bin/bash
# Generated from packaging/internal/bootstrap/bootstrap.sh.in.
# Delivers the pinned Go kast command, verified by digest, and lets it install. Every later lifecycle step belongs to
# the installed command. On a Mac, Homebrew delivers the same command.
set -euo pipefail
readonly INSTALL_DOWNLOAD_RETRIES=5
readonly INSTALL_DOWNLOAD_RETRY_DELAY_MILLIS=2000
fail() { printf 'kast: %s\n' "$*" >&2; exit 1; }
arguments=()
selection=0
while [[ $# -gt 0 ]]; do
  case "$1" in
    --help|-h)
      printf '%s\n' 'Usage: install.sh [--channel stable|preview | --version X.Y.Z | --commit SHA | --local-artifact DIRECTORY] [--dry-run] [--replace-existing] [--json]' \
        'Installs one complete private-runtime product. Without a selector, installs the latest stable build.' \
        'An installation that cannot be replaced is removed after you confirm, or without asking with --replace-existing.' \
        'No Python, uv, or IDEA installation is required.' \
        'A local product directory holds build-record.json and payload/.'
      exit 0 ;;
    --channel|--version|--commit|--local-artifact)
      [[ "$selection" == 0 && $# -ge 2 ]] || fail 'select exactly one build with a value'
      value="$2"
      case "$1:$2" in
        --channel:stable|--channel:preview) ;;
        --version:*) [[ "$2" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || fail 'invalid version' ;;
        --commit:*) [[ "$2" =~ ^[0-9a-f]{7,40}$ ]] || fail 'invalid commit' ;;
        --local-artifact:*)
          [[ -d "$2" && ! -L "$2" ]] || fail 'local artifact directory required'
          value="$(cd -- "$2" && pwd -P)" ;;
        *) fail 'unsupported channel' ;;
      esac
      selection=1; arguments+=("$1" "$value"); shift 2 ;;
    --dry-run|--replace-existing|--json) arguments+=("$1"); shift ;;
    *) fail "unsupported product installation option: $1" ;;
  esac
done
[[ "$selection" == 1 ]] || arguments+=(--channel stable)
[[ -n "${HOME:-}" && "$HOME" == /* ]] || fail 'an absolute HOME is required'
# Platform admission precedes downloads, temporary storage, or installation effects.
case "$(uname -s):$(uname -m)" in
  Linux:x86_64|Linux:amd64) ;;
  Darwin:arm64|Darwin:aarch64)
    fail 'this script installs Kast on Linux. On a Mac, run `brew install amichne/tap/kast`, then `kast install`' ;;
  *) fail 'supported complete products: macOS ARM64 and Linux x86-64' ;;
esac
for tool in curl mktemp chmod rm sha256sum; do
  command -v "$tool" >/dev/null 2>&1 || fail "required system tool unavailable: $tool"
done
temporary="$(mktemp -d "${TMPDIR:-/tmp}/kast-bootstrap.XXXXXX")"
temporary="$(cd -- "$temporary" && pwd -P)"
trap 'rm -rf -- "$temporary"' EXIT
# Bash runs these after the installer ends: it finishes or undoes what it started before it exits.
trap 'exit 130' INT
trap 'exit 143' TERM
curl --fail --silent --show-error --location --proto '=https' --proto-redir '=https' \
  --retry "$INSTALL_DOWNLOAD_RETRIES" --retry-delay "$((INSTALL_DOWNLOAD_RETRY_DELAY_MILLIS / 1000))" \
  --connect-timeout 30 --max-time 300 --output "$temporary/kast" 'https://github.com/amichne/kast/releases/download/bootstrap-09752a0ff091/kast-bootstrap-linux-x86_64'
actual="$(sha256sum "$temporary/kast")"
[[ "${actual%% *}" == 'f35829522abd0734968896f1f0ceaca11d233a637ce45d854409ce5de55d6ba1' ]] || fail 'bootstrap artifact digest mismatch'
chmod 700 "$temporary/kast"
status=0
"$temporary/kast" install "${arguments[@]}" || status=$?
exit "$status"
