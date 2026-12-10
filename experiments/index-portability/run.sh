#!/usr/bin/env bash
# Steps of the index portability experiment. Each subcommand takes its inputs as arguments or named environment
# variables, and stops with a named error when one is missing.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
KAST="${KAST_EXECUTABLE:-$HOME/.local/bin/kast}"
STORE="${KAST_WORKSPACE_STORE:-$HOME/.local/share/kast-workspaces}"
PYTHON="$(command -v python3)" || { echo "MISSING_TOOL: python3 is not on PATH" >&2; exit 2; }
command -v jq >/dev/null || { echo "MISSING_TOOL: jq is not on PATH" >&2; exit 2; }

# The workspace root of SUBJECT inside CHECKOUT. A fixture borrows the checkout's Gradle wrapper.
project_root() {
  local checkout="$1"
  case "${SUBJECT:?MISSING_ENV: set SUBJECT to kast or semantic-fixture}" in
    kast) echo "$checkout" ;;
    semantic-fixture)
      local root="$checkout/fixtures/semantic-fixture"
      mkdir -p "$root/noise0"
      if [[ ! -e "$root/gradle/wrapper/gradle-wrapper.properties" ]]; then
        mkdir -p "$root/gradle"
        cp -R "$checkout/gradle/wrapper" "$root/gradle/wrapper"
        cp "$checkout/gradlew" "$root/gradlew"
      fi
      echo "$root" ;;
    *) echo "UNKNOWN_SUBJECT: $SUBJECT" >&2; exit 2 ;;
  esac
}

container_for() {
  local root
  root="$(cd "$1" && pwd -P)"
  local found=""
  for record in "$STORE"/containers/*/container.json; do
    [[ -e "$record" ]] || continue
    if [[ "$(jq -r .workspace "$record")" == "$root" ]]; then found="$(dirname "$record")"; fi
  done
  [[ -n "$found" ]] || { echo "MISSING_CONTAINER: no workspace record for $root" >&2; exit 2; }
  echo "$found"
}

# Runs `kast workspace wait` in ROOT, stamping each output line with epoch seconds.
cmd_wait() {
  local label="$1" root="$2" out="$3/$1"
  mkdir -p "$out"
  local start end status
  start="$(date +%s)"
  set +e
  (cd "$root" && "$KAST" workspace wait 2>&1) | while IFS= read -r line; do printf '%s %s\n' "$(date +%s)" "$line"; done \
    | tee "$out/wait.log"
  status="${PIPESTATUS[0]}"
  set -e
  end="$(date +%s)"
  printf '{"label":"%s","start":%s,"end":%s,"seconds":%s,"exit":%s}\n' "$label" "$start" "$end" $((end - start)) "$status" \
    > "$out/wait.json"
  cat "$out/wait.json"
  return "$status"
}

# Copies the evidence of ROOT's workspace into OUT/LABEL and prints the summary.
cmd_collect() {
  local label="$1" root="$2" out="$3/$1"
  mkdir -p "$out"
  local container
  container="$(container_for "$root")"
  cp "$container/container.json" "$out/"
  for file in workspace-seed.json gradle-home.json host-progress.json; do
    [[ -e "$container/state/$file" ]] && cp "$container/state/$file" "$out/"
  done
  mkdir -p "$out/log"
  for file in idea.log gradle-import.log launcher.log; do
    [[ -e "$container/state/log/$file" ]] && cp "$container/state/log/$file" "$out/log/"
  done
  [[ -e "$container/state/launcher.log" ]] && cp "$container/state/launcher.log" "$out/log/state-launcher.log"
  cp -R "$container/state/log/indexing-diagnostic" "$out/indexing-diagnostic"
  local gradle_home
  gradle_home="$(jq -r .gradleHome "$container/container.json")"
  {
    find "$gradle_home" -type f -name '*.jar' -printf 'gradle/%P\t%s\t%T@\n'
    find "$STORE/shared/jdks" -type f -printf 'jdks/%P\t%s\t%T@\n'
  } | sort > "$out/inventory.tsv"
  du -sh "$gradle_home" "$STORE/shared/jdks" "$container/state/system" > "$out/sizes.txt" 2>&1 || true
  df -h / >> "$out/sizes.txt"
  echo "## $label seed: $(cat "$out/workspace-seed.json" 2>/dev/null || echo none)"
  cat "$out/sizes.txt"
  "$PYTHON" -I "$HERE/summarize.py" "$out/indexing-diagnostic" "$label" "$out/summary.json"
}

# Fails unless ROOT's workspace seed record has one of the EXPECTED result types.
cmd_assert_seed() {
  local root="$1"; shift
  local container actual
  container="$(container_for "$root")"
  actual="$(jq -r .result.type "$container/state/workspace-seed.json")"
  echo "seed record: $(cat "$container/state/workspace-seed.json")"
  for expected in "$@"; do [[ "$actual" == "$expected" ]] && return 0; done
  echo "SEED_NOT_APPLIED: expected one of $*, found $actual" >&2
  exit 1
}

case "${1:-}" in
  root) project_root "$2" ;;
  wait) cmd_wait "$2" "$3" "$4" ;;
  collect) cmd_collect "$2" "$3" "$4" ;;
  assert-seed) shift; cmd_assert_seed "$@" ;;
  compare) "$PYTHON" -I "$HERE/compare_inventory.py" "$2" "$3" ;;
  *) echo "usage: run.sh root|wait|collect|assert-seed|compare ..." >&2; exit 2 ;;
esac
