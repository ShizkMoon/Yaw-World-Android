#!/usr/bin/env bash
# Boot the API 33 arm64 emulator system image under mainline qemu (TCG).
# Each run gets its own log; guest disks are copied so the AVD is untouched.
set -u

ROOT=$(cd "$(dirname "$0")/.." && pwd)
IMG=${IMG:-$HOME/Android/sdk-rw/system-images/android-33/google_apis/arm64-v8a}
AVD=${AVD:-$HOME/.android/avd/arm64-api33.avd}
WORK=$ROOT/analysis/dump/qemu-2026-10-29
BOOT=$WORK/boot-virt
TIMEOUT=${TIMEOUT:-900}
RAMDISK=${RAMDISK:-$IMG/ramdisk.img}

mkdir -p "$WORK/logs" "$BOOT"
for f in cache.img encryptionkey.img; do
  if [ ! -f "$BOOT/$f" ]; then
    cp "$AVD/$f" "$BOOT/$f"
  fi
done
if [ ! -f "$BOOT/userdata.img" ]; then
  truncate -s 2G "$BOOT/userdata.img"
fi

LOG=$WORK/logs/qemu-virt-$(date +%Y%m%d-%H%M%S).log
ERRLOG=${LOG%.log}.stderr.log
echo "log=$LOG stderr=$ERRLOG" >&2
date +%s >&2

timeout "$TIMEOUT" qemu-system-aarch64 \
  -M virt,gic-version=2,highmem=off -cpu cortex-a57 -smp 4 -m 2048 \
  -display none -monitor none -serial "file:$LOG" -no-reboot \
  -kernel "$IMG/kernel-ranchu" \
  -initrd "$RAMDISK" \
  -drive if=none,id=system,format=raw,file="$IMG/system.img",read-only=on \
  -device virtio-blk-device,drive=system \
  -drive if=none,id=vendor,format=raw,file="$IMG/vendor.img",read-only=on \
  -device virtio-blk-device,drive=vendor \
  -drive if=none,id=userdata,format=raw,file="$BOOT/userdata.img" \
  -device virtio-blk-device,drive=userdata \
  -drive if=none,id=cache,format=raw,file="$BOOT/cache.img" \
  -device virtio-blk-device,drive=cache \
  -drive if=none,id=encrypt,format=raw,file="$BOOT/encryptionkey.img" \
  -device virtio-blk-device,drive=encrypt \
  -netdev user,id=net0 -device virtio-net-device,netdev=net0 \
  -device virtio-rng-device \
  -append "console=ttyAMA0 earlycon=pl011,0x09000000 qemu=1 \
androidboot.hardware=ranchu androidboot.fstab_suffix=ranchu androidboot.selinux=permissive \
androidboot.force_normal_boot=1 androidboot.boot_devices=a000000.virtio_mmio,a000200.virtio_mmio,a000400.virtio_mmio,a000600.virtio_mmio,a000800.virtio_mmio,a000a00.virtio_mmio \
androidboot.vbmeta.size=6592 androidboot.vbmeta.hash_alg=sha256 \
androidboot.vbmeta.digest=adf8628e8323788ef86179836a2969780b70d1e6d8e16532ea68df5084a123b6 \
androidboot.verifiedbootstate=orange qemu.encrypt=1 qemu.gles=0 ndns=2" \
  >/dev/null 2>"$ERRLOG"
rc=$?
echo "exit=$rc log=$LOG stderr=$ERRLOG" >&2
exit "$rc"
