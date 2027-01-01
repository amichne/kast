#!/usr/bin/env bash
# EXPERIMENT for pull request 2140: the filter of mac.sh on an idle machine. It must never reach main.
set -euo pipefail
mode=$1 limit=$2 out=$3
mkdir -p "$out"
source=/x BASELINE_HOME=/Users/Shared/kast
export BASELINE_HOME
source "$(dirname "$0")/mac.sh"
sudo ifconfig pflog0 create || true
trap 'restore_machine' EXIT
{ netstat -an -f inet; netstat -an -f inet6; sudo lsof -nP -iTCP -sTCP:LISTEN; ifconfig; ps -Ao user=,pid=,ppid=,command=; } > "$out/before.txt" 2>&1 || true
disconnect
sudo pfctl -s rules 2>/dev/null | tee "$out/rules.txt"
# The same rules, and each one logs what it blocks.
sed -E 's/^block (return|drop) out quick/block \1 out log quick/' "$out/rules.txt" > "$out/logged.txt"
{
  echo "table <runner> persist { $(peers) }"
  echo 'set skip on lo0'
  if [[ $mode == gateway ]]; then
    echo 'pass in quick all keep state'
    echo 'pass out quick from any to 192.168.64.0/24 keep state'
  fi
  grep -E '^(pass|block)' "$out/logged.txt"
} > "$out/final.txt"
sudo pfctl -f "$out/final.txt" || true
sudo pfctl -s rules 2>/dev/null
sudo tcpdump -n -l -tttt -i pflog0 > "$out/blocked.txt" 2> "$out/tcpdump.txt" &
began=$SECONDS
while (( SECONDS - began < limit )); do
  {
    echo "== $((SECONDS - began)) $(date -u +%T)"
    sudo lsof -nP -iTCP -c Runner -c hosted -c prov -a -Fpcn | paste -s -d ' ' -
    netstat -an -f inet | grep 192.168.64.1 | grep -v '192.168.64.2.*->' || true
    sudo pfctl -t runner -T show 2>/dev/null | paste -s -d ' ' -
  } >> "$out/observe.txt" 2>&1 || true
  sleep 10
done
grep -hE "Exception|timed out|Back off|renew" /Users/runner/actions-runner/*/_diag/*.log /Users/runner/actions-runner/_diag/*.log /Users/runner/runners/*/_diag/*.log 2>/dev/null | cut -c1-240 | tail -n 300 > "$out/runner.txt" || true
sudo pkill tcpdump || true
echo "survived $limit seconds"
