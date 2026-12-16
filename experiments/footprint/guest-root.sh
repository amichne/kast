#!/bin/bash
# Build an offline Linux guest filesystem in a NEW directory. Debian 13 amd64, uid 1000.
set -euo pipefail
source_dir=$PWD
root=${1:?new absolute root}
stage=${2:?staged profile at a short absolute path}
reference=${3:?fresh affected reference}
: "${JAVA_HOME:?}" "${BUSYBOX:?static busybox required}"
[[ "$(id -u)" == 1000 && "$root" = /* && "$stage" =~ ^/tmp/[[:alnum:]]+$ ]]
test ! -e "$root"
test -f "$stage/data/events.jsonl"
mkdir -m 755 "$root"
mkdir -p "$root"/{etc,dev,proc,sys,run,results,usr/bin,sbin,opt,tmp,lib64,usr/lib,usr/share}
chmod 1777 "$root/tmp"
ln -s usr/bin "$root/bin"
ln -s usr/lib "$root/lib"
cp "$BUSYBOX" "$root/bin/busybox"
if [[ -n "${BTRFS:-}" ]]; then
  cp "$BTRFS" "$root/bin/btrfs"
  mkdir -p "$root/lib/x86_64-linux-gnu"
  if [[ -n "${LZO:-}" ]]; then cp -L "$LZO" "$root/lib/x86_64-linux-gnu/liblzo2.so.2"; fi
fi
cp -a "$stage" "$root$stage"
cp -a "$(realpath "$JAVA_HOME")" "$root/opt/jdk"
cp -a /usr/lib/python3.13 "$root/usr/lib/"
mkdir -p "$root/usr/lib/locale"
cp -a /usr/lib/locale/C.utf8 "$root/usr/lib/locale/"
cp -a /usr/share/{git-core,fontconfig} "$root/usr/share/"
mkdir -p "$root/usr/share/fonts/truetype"
cp -a /usr/share/fonts/truetype/dejavu "$root/usr/share/fonts/truetype/"
cp -a /etc/fonts "$root/etc/"
mkdir -p "$root/opt/kast"/{experiments,config,agent-tools/skills/kast}
mkdir "$root/opt/kast/experiments/footprint"
cp "$source_dir"/experiments/footprint/*.py "$root/opt/kast/experiments/footprint/"
cp -a "$source_dir/config/prepared-checkout" "$root/opt/kast/config/"
mkdir -p "$root/opt/kast/fixtures/prepared-checkout"
cp "$source_dir/fixtures/prepared-checkout/expected.json" "$root/opt/kast/fixtures/prepared-checkout/"
cp -a "$source_dir/agent-tools/skills/kast/scripts" "$root/opt/kast/agent-tools/skills/kast/"
cp "$reference" "$root/opt/reference.json"
# Do not take a host proxy, trust store, or JDK path into an offline VM.
printf 'org.gradle.java.home=/opt/jdk\n' >"$root$stage/developer-gradle/gradle.properties"
# An empty external properties file has zero native CRC. Remove the unneeded file from the guest copy.
rm -f -- "$root$stage/home/.local/share/kast-workspaces/shared/gradle/gradle.properties"
for name in env fc-list setsid kill lsof which timeout getconf tee nproc bash dash git dirname basename realpath date hostname stat awk grep cut expr du find sort uniq sed tr paste xargs head tail ps sha256sum python3.13; do
  cp -L "/usr/bin/$name" "$root/bin/$name"
done
ln -s dash "$root/bin/sh"
ln -s python3.13 "$root/bin/python3"
for name in chmod id ls rm cp mkdir cat mv uname sleep ln touch readlink wc df mktemp; do
  test -e "$root/bin/$name" || ln -s busybox "$root/bin/$name"
done
# Resolve system dependencies of the trusted JDKs, CPython extensions and command-line tools.
find "$root/opt/jdk" "$root$stage/home/.local/share/kast-workspaces/runtimes" "$root/usr/lib/python3.13" "$root/usr/bin" -type f \( -name '*.so' -o -perm /111 \) -exec ldd {} + 2>/dev/null >"$root/ldd.txt" || true
awk '$2=="=>" && $3~/^\/(usr\/)?lib/ { print $3 } $1~/^\/lib64\/ld-linux/ { print $1 }' "$root/ldd.txt" | sort -u |
while read -r dep;do
  mkdir -p "$root$(dirname "$dep")"
  cp -L "$dep" "$root$dep"
done
printf '%s\n' '127.0.0.1 localhost kastvm' '::1 localhost' >"$root/etc/hosts"
printf 'hosts: files\npasswd: files\ngroup: files\n' >"$root/etc/nsswitch.conf"
printf 'root:x:0:0:root:/root:/bin/sh\nagent:x:1000:1000:agent:%s/home:/bin/sh\n' "$stage" >"$root/etc/passwd"
printf 'root:x:0:\nagent:x:1000:\n' >"$root/etc/group"
cp /etc/os-release "$root/etc/"
echo "$stage" >"$root/opt/stage"
cat >"$root/sbin/init" <<'EOF'
#!/bin/sh
test "$$" = 1 || exit 2
export PATH=/usr/bin:/bin
b=/bin/busybox
$b mount -t proc proc /proc
$b mount -t sysfs sys /sys
$b mount -t cgroup2 none /sys/fs/cgroup
# Only the QEMU command in the reproduction instructions supplies this new, empty 128 MiB result disk.
test -b /dev/vdb && test "$(cat /sys/block/vdb/size)" = 262144 || $b poweroff -f
$b hostname kastvm
$b ip link set lo up
echo '+memory +cpu +pids' >/sys/fs/cgroup/cgroup.subtree_control
mkdir /sys/fs/cgroup/bench
echo $$ >/sys/fs/cgroup/bench/cgroup.procs
stage=$(cat /opt/stage)
export JAVA_HOME=/opt/jdk
export LC_ALL=C.UTF-8 NO_COLOR=1 KAST_WORKSPACE_PREPARATION_WAIT=indefinite
export PATH="$stage/home/.local/bin:/opt/kast/agent-tools/skills/kast/scripts:$JAVA_HOME/bin:/usr/bin:/bin"
$b su -s /bin/sh agent -c 'cd "$(cat /opt/stage)/ledger" && java -version && python3 /opt/kast/experiments/footprint/guest.py "$(cat /opt/stage)" /opt/reference.json --group /sys/fs/cgroup/bench'
rc=$?
cat /sys/fs/cgroup/bench/memory.events
cat /sys/fs/cgroup/bench/memory.peak
grep '^oom_kill ' /proc/vmstat
cp -r "$stage/data" /results/
echo "$rc" >/results/status
$b tar -cf - -C /results status data >/dev/vdb
echo "Guest status $rc"
$b sync
$b poweroff -f
EOF
chmod +x "$root/sbin/init"
