#!/usr/bin/env bash
# cases.sh HOST BUILD WORK   Runs the correctness cases of read-only shards on small JARs. BUILD comes from build.sh.
# Each line gives the case, how many values came from a shard, how many the IDE computed, and the comparison of every
# answer with a cold run on the same files.
set -euo pipefail
(($# == 3)) || { sed -n '2,4p' "$0" >&2; exit 2; }
here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)
host=$1 build=$2 work=$3
mkdir -p "$work"
"$here/fixtures.sh" "$work/jars"
list() { printf '%s\n' "$@"; }
list "$work"/jars/producer/{app,first}.jar > "$work/producer-1.txt"
list "$work"/jars/producer/second.jar > "$work/producer-2.txt"
list "$work"/jars/consumer/deeper/{app,first,second}.jar > "$work/consumer.txt"
classes=-Dshard.classes=x.Keep,x.Change,x.Gone,y.Same,y.Twice
lab() { # NAME JARS_FILE OPTIONS...   Keeps the state when KEEP=1
  local name=$1 jars=$2
  shift 2
  [[ ${KEEP:-} ]] || rm -rf "$work/state-$name"
  "$here/lab.sh" "$host" "$build" "$work/state-$name" - "$jars" "$work/$name.answers" "$work/$name.json" "$classes" "$@" > /dev/null
}
verdict() { # NAME EXPECTED_ANSWERS
  python3 -I - "$1" "$work/$1.json" "$work/$1.answers" "$work/$2.answers" <<'P'
import json, sys
name, metrics, answers, expected = sys.argv[1:]
indexes = json.load(open(metrics))
total = lambda key: sum(index[key] for index in indexes["indexes"].values())
got, want = (set(open(path)) for path in (answers, expected))
print(f"{name}: served={total('served')} withoutContent={total('withoutContent')} computed={total('computed')}"
      f" disagreed={total('disagreed')} refused={len(indexes['refused'])} answers={'SAME' if got == want else 'DIFFERENT'}")
for line in sorted(got - want)[:6]: print("   got     ", line.strip()[:200])
for line in sorted(want - got)[:6]: print("   expected", line.strip()[:200])
P
}
rm -rf "$work"/shard-*
lab record-1 "$work/producer-1.txt" "-Dshard.record=$work/shard-1"
lab record-2 "$work/producer-2.txt" "-Dshard.record=$work/shard-2"
lab cold "$work/consumer.txt"
echo "cold answers:"; grep '^Q' "$work/cold.answers" | sed 's/^/   /'

lab two-shards "$work/consumer.txt" "-Dshard.serve=$work/shard-1:$work/shard-2"
verdict two-shards cold

# One platform index takes a value from the JAR name but claims that it can be shared. The other cases leave it out.
skip=-Dshard.skip=java.source.module.name
lab without-module-name "$work/consumer.txt" "-Dshard.serve=$work/shard-1:$work/shard-2" "$skip"
verdict without-module-name cold
lab two-shards-by-entry "$work/consumer.txt" "-Dshard.serve=$work/shard-1:$work/shard-2" -Dshard.entries=true "$skip"
verdict two-shards-by-entry cold
KEEP=1 lab two-shards-by-entry "$work/consumer.txt"
verdict two-shards-by-entry cold
echo "   files queued by the warm restart without a shard: $(grep -o 'files for indexing: .*' "$work/state-two-shards-by-entry/log/idea.log" | tail -1)"

old='|Stubs|' new='|Stubs|older-'
cp -r "$work/shard-1" "$work/shard-other-version"
"$here/tamper.py" "$work/shard-1/Stubs.shard" "$work/shard-other-version/Stubs.shard" "$old" "$new" --rotate
lab other-version "$work/consumer.txt" "-Dshard.serve=$work/shard-other-version:$work/shard-2" "$skip"
verdict other-version cold
lab other-version-unchecked "$work/consumer.txt" "-Dshard.serve=$work/shard-other-version:$work/shard-2" "$skip" -Dshard.ignoreVersion=true
verdict other-version-unchecked cold

cp -r "$work/shard-1" "$work/shard-disagrees"
"$here/tamper.py" "$work/shard-1/Stubs.shard" "$work/shard-disagrees/Stubs.shard" "$old" "$old" --rotate
lab shards-disagree "$work/consumer.txt" "-Dshard.serve=$work/shard-1:$work/shard-disagrees:$work/shard-2" "$skip"
verdict shards-disagree cold

# The same path first holds the producer's JARs and then the consumer's: one class changes and one goes away.
mkdir -p "$work/jars/live"
cp "$work"/jars/producer/*.jar "$work/jars/live/"
list "$work"/jars/live/{app,first,second}.jar > "$work/live.txt"
lab replaced "$work/live.txt" "-Dshard.serve=$work/shard-1:$work/shard-2" "$skip"
grep '^Q.x.Gone' "$work/replaced.answers" | sed 's/^/   before the replacement: /'
cp "$work"/jars/consumer/deeper/*.jar "$work/jars/live/"
KEEP=1 lab replaced "$work/live.txt" "-Dshard.serve=$work/shard-1:$work/shard-2" "$skip"
verdict replaced cold
