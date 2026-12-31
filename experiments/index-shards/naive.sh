#!/usr/bin/env bash
# naive.sh HOST BUILD WORK JDK_HOME JARS_FILE STATE_JDK STATE_LIBRARIES
# Merges two index stores as files. STATE_JDK is the state directory of a lab.sh run on JDK_HOME alone, STATE_LIBRARIES
# that of a run on JARS_FILE alone. Compares the stores, starts the IDE on each merge, and compares every answer with a
# cold run on the JDK and the JARs.
set -euo pipefail
(($# == 7)) || { sed -n '2,5p' "$0" >&2; exit 2; }
here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)
host=$1 build=$2 work=$3 jdk=$4 jars=$5 first=$6 second=$7
mkdir -p "$work"
lab() { # NAME JARS_FILE
  "$here/lab.sh" "$host" "$build" "$work/$1" "$jdk" "$2" "$work/$1.answers" "$work/$1.json" \
    -Dshard.classes=java.util.AbstractMap,java.lang.String,com.google.common.collect.ForwardingObject > /dev/null
}
[[ -f $work/cold.answers ]] || { rm -rf "$work/cold"; lab cold "$jars"; }

echo "== The two stores"
rm -rf "$work/probe"; mkdir "$work/probe"
cp -r "$first/system/caches" "$work/probe/a"
cp -r "$second/system/caches" "$work/probe/b"
env -u JAVA_TOOL_OPTIONS -u _JAVA_OPTIONS "$host/jbr/bin/java" --add-opens=java.base/{java.lang,java.nio,sun.nio.ch,jdk.internal.ref}=ALL-UNNAMED \
  -cp "$host/lib/*" "$here/StoreProbe.java" "$work/probe/a" "$work/probe/b" 2>&1 | grep -v 'WARNING\|SLF4J'

merge() { # NAME, then the entries under system/ that come from the library store
  local name=$1 entry
  shift
  rm -rf "$work/$name"; mkdir -p "$work/$name"
  cp -r "$first/system" "$work/$name/system"
  for entry in "$@"; do
    rm -rf "${work:?}/$name/system/$entry"
    cp -r "$second/system/$entry" "$work/$name/system/$entry"
  done
  echo "== $name: the JDK store with these files from the library store: $*"
  local status=0
  lab "$name" "$jars" || status=$?
  grep -o 'Number of scanned files: .*' "$work/$name/log/idea.log" || true
  grep -o 'vfs creation stamp : [0-9]* -> [0-9]*' "$work/$name/log/idea.log" | sort | uniq -c || true
  grep -h -o -E 'Outdated stub in index[^;]{0,80}|Rebuild requested for index [A-Za-z.]*|[A-Za-z.]*(Exception|Error): .{0,120}' "$work/$name/log/idea.log" \
    | sort | uniq -c | sort -rn | head -5 || true
  ((status == 0)) || return 0
  python3 -I - "$work/cold.answers" "$work/$name.answers" <<'P'
import collections, sys
want, got = (dict((tuple(l.split("\t", 3)[:3 if l[0] == "F" else 2]), l.rstrip("\n")) for l in open(p)) for p in sys.argv[1:])
kinds = {"F": "file values", "C": "class name searches", "M": "method name searches", "Q": "class lookups", "I": "inheritor searches"}
result = collections.Counter()
for key in want.keys() | got.keys():
    state = "missing" if key not in got else "extra" if key not in want else "equal" if want[key] == got[key] else "other answer"
    result[kinds[key[0]], state] += 1
for (kind, state), count in sorted(result.items()): print(f"   {kind}: {state} {count}")
P
  for class in java.util.AbstractMap java.lang.String com.google.common.collect.ForwardingObject; do
    echo "   $class: $(grep -P "^Q\t$class\t" "$work/$name.answers" | cut -c1-230)"
  done
}
merge whole-index index
merge stub-index index/stubs
