#!/usr/bin/env bash
# baseline.sh produce|consume|verify URL REVISION NAME QUERY POLICY LAYOUTS [ARM]: the real commands on two machines
set -uo pipefail
umask 077 # Kast refuses a store that other users can read
action=$1 url=$2 revision=$3 name=$4 query=$5 policy=$6 layouts=$7 arm=${8:-}
work=${RUNNER_TEMP:?MISSING_ENV: set RUNNER_TEMP}/${PLACE:-$action} store=$HOME/.local/share/kast-workspaces out=$PWD/evidence
mkdir -p "$work" "$out"
since() { python3 -c "import sys,time; print(f'{time.time()-float(sys.argv[1]):.1f}')" "$1"; }
begin() { date +%s.%N; }
policy() { # ARM [REFERENCE], because a repository pins the digest only after the baseline exists
  python3 - "$policy" "$1" "${2:-}" <<'PY' > kast-baseline.json
import json,sys
policy=json.loads(sys.argv[1]); policy["gradleModel"]=sys.argv[2]=="model"
if sys.argv[3]: policy["baseline"]=sys.argv[3]
print(json.dumps(policy,indent=2))
PY
  git add -A && git -c user.name=trial -c user.email=trial@example.invalid commit -qm "policy $1"
}
logs() { cat "$store"/containers/*/state/log/idea.log 2>/dev/null | grep -aE "kast_(managed|gradle)|Gradle|IndexingReason|scanning|indexed" | cut -c1-400 > "$out/$1.log"; }
git clone -q "$url" "$work/$name" && cd "$work/$name" && git checkout -q "$revision" || exit 1
policy=${policy/@FILESPEC@/$(git ls-files | grep '/FileSpec.kt$' | head -1)}
if [ "$action" = produce ]; then
  mkdir -p "$layouts" || exit 1
  for arm in model index; do
    policy $arm
    for pause in 20 60 120 0; do # a public repository sometimes refuses a runner
      began=$(begin)
      kast baseline produce --output "$layouts/$arm" --json > "$out/produce-$arm.json" 2> "$out/produce-$arm.err"; code=$?
      echo "produce $arm exit $code after $(since "$began") s" | tee -a "$out/summary.txt"
      [ $code != 0 ] || break
      tail -c 1500 "$out/produce-$arm.json" "$out/produce-$arm.err"; rm -rf "${layouts:?}/$arm"; sleep $pause
    done
    logs "produce-$arm"; [ $code = 0 ] || exit 1
    tail -c 1500 "$out/produce-$arm.json"
  done
  find . -name '*.klib' -path '*/.kotlin/metadata/*' -printf '%P %s %T@\n' | sort | tee "$out/klibs.txt"
  du -sh "$layouts"/*
  exit 0
fi
digest=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["manifests"][0]["digest"])' "$layouts/index.json") || exit 1
policy "$arm" "ghcr.io/example/trial@$digest"; cat kast-baseline.json
if [ "$action" = verify ]; then # it needs a machine that restored nothing
  kast baseline verify --from "oci:$layouts" > "$out/verify.txt" 2>&1; echo "verify exit $?" | tee -a "$out/verify.txt"
  tail -40 "$out/verify.txt"; logs verify; grep -ah "kast_managed_import" "$out/verify.log"; exit 0
fi
began=$(begin)
kast workspace prepare --from "oci:$layouts" --baseline required --json > "$out/prepare.json" 2> "$out/prepare.err"; code=$?
prepared=$(since "$began")
kast find "$query" --json > "$out/find.json" 2> "$out/find.err"; answered=$(since "$began")
[ $code = 0 ] || tail -c 3000 "$out/prepare.json" "$out/prepare.err"
logs consume
python3 - "$out/find.json" <<'PY' > "$out/answer.json"
import sys,re
print(re.sub(r'"(?:elapsed\w*|generation|request\w*|\w*[tT]oken|\w*Millis)":[^,}]*,?','',open(sys.argv[1]).read()))
PY
sed "s#$work/$name#ROOT#g" "$out/answer.json" | sha256sum | cut -c1-8 > "$out/answer.sha"
reuse=$(grep -oh 'kast_managed_import_reuse outcome=[A-Z_]*' "$out/consume.log" | sort | uniq -c | tr -s ' \n' ' ')
libraries=$(grep -oh 'kast_managed_import_checkout.*' "$out/consume.log" | tr '\n' ';')
{ echo "| project | arm | prepared s | first answer s | answer | Host decision | Gradle daemons | libraries |"
  echo "| --- | --- | --- | --- | --- | --- | --- | --- |"
  echo "| $name | $arm | $prepared | $answered | $(cat "$out/answer.sha") | $reuse | $(pgrep -fc GradleDaemon) | $libraries |"
} | tee "$out/table.md" | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
find . -name '*.klib' -path '*/.kotlin/metadata/*' -printf '%P %s %T@\n' | sort | tee "$out/klibs.txt"
git status --short | head
