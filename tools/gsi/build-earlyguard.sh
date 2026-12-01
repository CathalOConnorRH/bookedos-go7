#!/bin/sh
# SPDX-License-Identifier: AGPL-3.0-only
# Builds the static early boot guard for the Go 7 (apps/updater/system/earlyguard/bookedos-earlyguard.c):
# musl, static-pie, aarch64, in the display daemon's build image (tools/epdbridge/builder.Dockerfile), then a smoke
# run of the built binary in the same image on temp files (count, then undo of a system table on a fake super).
#   sh tools/gsi/build-earlyguard.sh
set -e
cd apps/updater/system/earlyguard
export PATH=/opt/homebrew/bin:$PATH
docker run --rm -v "$PWD":/w -w /w boox-bridge-builder:1 sh -c '
  gcc -O2 -Wall -Werror -static-pie -o bookedos-earlyguard bookedos-earlyguard.c && strip bookedos-earlyguard &&
  set -e; D=$(mktemp -d); export BOOTGUARD_DIR=$D/m BOOTGUARD_NO_KMSG=1 BOOTGUARD_REBOOT_FILE=$D/rebooted BOOTGUARD_MOUNTS=$D/mounts
  : > $D/mounts; mkdir $D/m
  ./bookedos-earlyguard check; test -s $D/m/last-check
  head -c 1048576 /dev/zero > $D/super; head -c 8192 /dev/urandom > $D/m/rollback-lp.bin
  cp $D/m/rollback-lp.bin $D/want.bin; SHA=$(sha256sum $D/m/rollback-lp.bin | cut -d" " -f1)
  printf "SUPER=$D/super\nSIZE=8192\nPRIMARY=4096\nBACKUP=65536\nSHA256=$SHA\n" > $D/m/rollback-lp.env
  printf "kind=system\nbuild=7\n" > $D/m/pending; echo 0 > $D/m/starts
  ./bookedos-earlyguard check; ./bookedos-earlyguard check; test ! -e $D/rebooted
  ./bookedos-earlyguard check; test -e $D/rebooted
  dd if=$D/super bs=4096 skip=1 count=2 2>/dev/null | cmp - $D/want.bin
  dd if=$D/super bs=4096 skip=16 count=2 2>/dev/null | cmp - $D/want.bin
  grep -q "reason=starts" $D/m/rolled-back; test ! -e $D/m/pending
  echo "smoke ok: 3 starts counted, table back at both places, rolled-back written"'
file bookedos-earlyguard
shasum -a 256 bookedos-earlyguard | cut -c1-16
