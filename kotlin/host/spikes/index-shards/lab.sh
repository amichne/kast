#!/usr/bin/env bash
# lab.sh HOST BUILD STATE JDK_HOME|- JARS_FILE ANSWERS|- METRICS [-Dname=value ...]
# Starts the IDE in HOST with the plugin from build.sh. STATE holds its index storage, so a new STATE is a cold start
# and an old one a warm start. The project itself is new each time.
set -euo pipefail
(($# >= 7)) || { sed -n '2,4p' "$0" >&2; exit 2; }
host=$1 build=$2 state=$3 jdk=$4 jars=$5 answers=$6 metrics=$7
shift 7
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
mkdir -p "$state/config" "$state/system" "$state/log" "$state/home"
project=$state/project
# The cached global model names a JDK that the settings of this run do not have. The IDE would remove it while running.
rm -rf "$project" "$metrics" "$state/system/global-model-cache"
printf '%s\n' "idea.config.path=$state/config" "idea.system.path=$state/system" "idea.log.path=$state/log" \
  "idea.plugins.path=$build/plugins" > "$state/idea.properties"
{
  grep -v '^#' "$host/bin/idea64.vmoptions"
  printf '%s\n' -Djava.awt.headless=true -Didea.trust.all.projects=true -Dunknown.sdk.auto=false \
    -Didea.plugins.host=https://plugins.invalid "-Duser.home=$state/home" "$@"
} > "$state/idea.vmoptions"
export HOME=$state/home IDEA_PROPERTIES=$state/idea.properties IDEA_VM_OPTIONS=$state/idea.vmoptions
status=0
"$host/bin/idea" shardlab "$project" "$jdk" "$jars" "$answers" "$metrics" > "$state/run.out" 2>&1 || status=$?
[[ -f $metrics ]] || { echo "NO_RESULT: status=$status, see $state/run.out and $state/log/idea.log" >&2; exit 1; }
cat "$metrics"
