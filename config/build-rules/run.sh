#!/usr/bin/env bash
# Runs a script of the `structural-prevention` skill: run.sh <script> <argument>...
set -euo pipefail
script=${1:?MISSING_SCRIPT: name a script, such as gate_ratchet.py}
shift

# The commit identifies the bytes of the scripts, so no copy of them is kept here.
revision=e285bf768d1875872c29cd0c14079390bfe65343
source=$(mktemp -d)
trap 'rm -rf "$source"' EXIT
git init --quiet "$source"
git -C "$source" fetch --quiet --depth 1 https://github.com/amichne/slopsentral.git "$revision"
git -C "$source" checkout --quiet FETCH_HEAD -- source/skills/structural-prevention/scripts
uv run --locked --script "$source/source/skills/structural-prevention/scripts/$script" "$@"
