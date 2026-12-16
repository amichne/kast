#!/bin/bash
# One isolated full-system run. The root disk is a read-only backing file with a new temporary overlay.
set -euo pipefail
umask 077
vm=${1:?VM directory with clean.img and boot.gz}
out=${2:?new output directory}
memory=${3:?guest MiB}
: "${KERNEL:?Debian cloud-amd64 vmlinuz matching the boot modules}"
[[ "$memory" =~ ^[1-9][0-9]*$ && "$vm" != *,* && "$out" != *,* ]]
mkdir "$out"
truncate -s 128M "$out/results.img"
qemu-system-x86_64 -nodefaults -no-user-config -cpu max -m "$memory" \
    -smp 1 -icount shift=0,align=off,sleep=on -accel tcg,thread=single,tb-size=256 \
    -display none -monitor none -serial stdio -no-reboot -net none \
    -kernel "$KERNEL" -initrd "$vm/boot.gz" \
    -append 'console=ttyS0 root=/dev/vda rw init=/init panic=1 quiet' \
    -drive "file=$vm/clean.img,if=virtio,format=raw,snapshot=on" \
    -drive "file=$out/results.img,if=virtio,format=raw" </dev/null >"$out/console.log" 2>&1
tar -xf "$out/results.img" -C "$out" --no-same-owner status data
test "$(cat "$out/status")" = 0
python3 "$(dirname "$0")/check.py" "$out"
