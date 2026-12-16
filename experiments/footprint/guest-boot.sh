#!/bin/bash
# Small initramfs for the Debian 13 cloud-amd64 guest. No host mounts or administrator permissions.
set -euo pipefail
: "${BUSYBOX:?need a statically linked busybox}"
modules=${1:?kernel module directory matching vmlinuz}
output=${2:?new absolute output file}
[[ "$output" = /* && ! -e "$output" ]]
scratch=$(mktemp -d)
trap 'rm -rf -- "$scratch"' EXIT
mkdir "$scratch"/{bin,newroot,dev,proc,sys}
cp "$BUSYBOX" "$scratch/bin/busybox"
ln -s busybox "$scratch/bin/sh"
for name in libcrc32c raid6_pq xor virtio_blk btrfs; do
    xz -dc "$(find "$modules" -name "$name.ko.xz")" >"$scratch/$name.ko"
done
cat >"$scratch/init" <<'GUEST'
#!/bin/sh
set -e
export PATH=/bin
busybox mount -t devtmpfs devtmpfs /dev
busybox mount -t proc proc /proc
busybox mount -t sysfs sysfs /sys
for name in virtio_blk libcrc32c raid6_pq xor btrfs; do
    busybox insmod "/$name.ko"
done
busybox mount -t btrfs /dev/vda /newroot
busybox umount /proc
busybox umount /sys
busybox mount --move /dev /newroot/dev
exec /bin/busybox switch_root /newroot /sbin/init
GUEST
chmod +x "$scratch/init"
(cd "$scratch" && find . -print0 | cpio --null -o -H newc | gzip -1) >"$output"
