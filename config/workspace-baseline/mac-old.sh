# shellcheck shell=bash
# shellcheck disable=SC2034,SC2154 # `consumer` reads and defines these names.
# The Mac of `consumer`: a hosted runner, because macOS has no container. This file works with the Bash 3.2 of macOS.
#
# The home of a Mac user has the name of that user, and an index works only at the path that made it. Thus producer and
# consumers give Kast one home below /Users/Shared.
home=${BASELINE_HOME:?MISSING_ENV: BASELINE_HOME}
produced=/Users/Shared/kast-producer/$(basename "$source")
restored=/Users/Shared/kast-consumer/$(basename "$source")
releases=/Library/Java/JavaVirtualMachines
offline=
hidden=
older=

# start CHECKOUT DIRECTORY MODE makes the new home with Kast, copies the source to CHECKOUT, and names DIRECTORY $shared.
start() {
  local checkout=$1 build=()
  shared=$2
  [[ $home == /Users/Shared/?* ]] || { echo "HOME_REJECTED: $home is not below /Users/Shared" >&2; exit 2; }
  [[ -z ${BASELINE_PACKAGES:-} ]] || { echo "PACKAGES_REJECTED: a Mac has no Ubuntu packages" >&2; exit 2; }
  # A home that exists could hide a file that the baseline lacks.
  for path in "$home" "$checkout"; do
    [[ ! -e $path ]] || { echo "NOT_FRESH: $path exists" >&2; exit 1; }
  done
  if [[ -n ${KAST_PRODUCT:-} ]]; then
    build=(--local-artifact "$(cd "$KAST_PRODUCT" && pwd -P)")
  elif [[ ${KAST_BUILD:?MISSING_ENV: KAST_BUILD} =~ ^[0-9a-f]{40}$ ]]; then
    build=(--commit "$KAST_BUILD")
  else
    build=(--version "$KAST_BUILD")
  fi
  older=" $(processes | awk '{ print $1 }' | paste -s -d " " -) "
  trap restore_machine EXIT
  # Gradle finds each Java release of the runner image there, and a consumer has none of them.
  if [[ -d $releases ]]; then
    sudo mv "$releases" "$releases.hidden"
    hidden=yes
  fi
  # Kast refuses a store that others can enter.
  (umask 077 && mkdir -p "$home/.local/share")
  mkdir -p "$(dirname "$checkout")"
  cp -a "$source" "$checkout"
  for attempt in 1 2 3; do
    HOMEBREW_NO_AUTO_UPDATE=1 brew install --quiet amichne/tap/kast && run kast install "${build[@]}" && break
    (( attempt < 3 )) || { echo "TOOLS_FAILED: no Kast after 3 attempts" >&2; exit 1; }
    sleep 30
  done
}

# run COMMAND... executes with a new environment, because the environment of a runner holds tokens, a Java release and a
# CI variable. It keeps only what `passed` names. No value is in a command line.
run() {
  (
    path=$(brew --prefix)/bin:/usr/bin:/bin:/usr/sbin:/sbin
    account=$(id -un)
    temporary=$(getconf DARWIN_USER_TEMP_DIR)
    for name in $(compgen -e); do
      case " ${passed[*]-} " in *" $name "*) ;; *) unset "$name" ;; esac
    done
    export HOME=$home PATH=$path USER=$account LOGNAME=$account TMPDIR=$temporary LANG=en_US.UTF-8
    cd "$home" || exit 1
    exec "$@"
  )
}

# disconnect blocks each new connection. Only the addresses to which the runner service is connected now stay open, or
# GitHub would lose the job. No Gradle daemon runs before this, so none keeps an older connection.
disconnect() {
  local peers
  peers=$(sudo lsof -nP -a -iTCP -sTCP:ESTABLISHED -c Runner -c provisio -Fn |
    sed -nE 's/^n.*->\[?([0-9a-fA-F.:]+)\]?:[0-9]+$/\1/p' | sort -u | grep -vE '^(127\.|::1$)' | paste -s -d ' ' - || true)
  [[ -n $peers ]] || { echo "RUNNER_UNKNOWN: no connection of the runner service is open" >&2; exit 1; }
  offline=yes
  # Name lookups stay open, because they carry no artifact and the runner service needs them.
  printf '%s\n' \
    "table <runner> { $peers }" \
    'set skip on lo0' \
    'block return out quick proto tcp from any to ! <runner>' \
    'block return out quick proto udp from any to ! <runner> port != 53' |
    sudo pfctl -q -f -
  # pfctl fails when the filter is already on. The caller proves the block with a request.
  sudo pfctl -q -e || true
  if [[ -n ${DIAG:-} ]]; then
    mkdir -p "$DIAG"; { ipconfig getpacket en0; ps -Ao user=,pid=,comm= | grep -i "runner\|provis\|hosted" ; } > "$DIAG/start.txt" 2>&1 || true
    observe $$ > /dev/null 2>&1 &
  fi
}

# EXPERIMENT. Write the state of the machine, and give it back its network before GitHub gives up.
observe() {
  local began=$SECONDS out=$DIAG/observe.log
  while sleep 10; do
    {
      echo "== $((SECONDS - began)) $(date -u +%T) load $(sysctl -n vm.loadavg) $(sysctl -n vm.swapusage)"
      vm_stat | awk -F: '/free|active|wired|compressor|Swapouts|Swapins/ { printf "%s=%d ", $1, $2 } END { print "" }'
      ps -Aro pid=,pcpu=,rss=,etime=,command= | head -5 | cut -c1-150
      ps -Amo pid=,rss=,command= | head -6 | cut -c1-150
      echo "net"; sudo lsof -nP -iTCP -iUDP -Fpcn 2>/dev/null | awk '/^c/ { c = $0 } /^n.*->/ && !/127.0.0.1|\[::1\]/ { print c, $0 }' | sort | uniq -c | head -20
      sudo pfctl -q -t runner -T show 2>/dev/null | paste -s -d " " -
      sudo pfctl -q -s rules -v 2>/dev/null | grep -A1 "block\|pass" | grep -v "^--" | cut -c1-120
      ipconfig getifaddr en0
    } >> "$out" 2>&1
    if (( SECONDS - began > DIAG_LIMIT )); then
      echo "WATCHDOG" >> "$out"
      for pid in $(pgrep java); do sample "$pid" 2 -mayDie > "$DIAG/sample-$pid.txt" 2>&1; kill -QUIT "$pid"; done
      sleep 5
      sudo pfctl -q -d; echo "network open $(date -u +%T)" >> "$out"
      kill -TERM "$1"; return
    fi
  done
}

restore_machine() {
  if [[ -n ${DIAG:-} && -n $offline ]]; then
    tail -n 60 "$DIAG/observe.log" || true
    (cd "$home" && find . -type d -path "*state/log" 2>/dev/null | tar -czf "$DIAG/logs.tgz" -T - 2>/dev/null) || true
    grep -hE "Exception|timed out|Back off|renew" /Users/runner/actions-runner/*/_diag/*.log /Users/runner/actions-runner/_diag/*.log /Users/runner/runners/*/_diag/*.log 2>/dev/null |
      cut -c1-220 | tail -n 300 > "$DIAG/runner.txt" || true
  fi
  [[ -z $offline ]] || sudo pfctl -q -d
  [[ -z $hidden ]] || sudo mv "$releases.hidden" "$releases"
}

# processes prints the id and the program of each process of this account.
processes() {
  ps -x -o pid=,comm=
}

# release ends each process of this account that is newer than the machine. The build can leave a Gradle daemon, a Kast
# Host or a program of its own, and macOS has no container that ends with them.
release() {
  local pid program all running
  for attempt in 1 2 3 4 5; do
    running=
    all=$(processes)
    while read -r pid program; do
      case $program in
        # launchd starts these again, and a build cannot replace them.
        /System/* | /usr/libexec/* | /usr/sbin/*) continue ;;
      esac
      # The list also holds the process that made it. It has ended, so kill fails for it.
      if [[ $older != *" $pid "* ]] && kill -9 "$pid" 2>/dev/null; then
        running+=" $pid $program"
      fi
    done <<< "$all"
    [[ -n $running ]] || return 0
    sleep 1
  done
  echo "PROCESSES_REMAIN:$running" >&2
  exit 1
}
