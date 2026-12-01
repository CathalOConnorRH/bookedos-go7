#!/bin/sh
# SPDX-License-Identifier: AGPL-3.0-only
# BookedOS installer for Linux (it works on macOS too). Run:  sh start-on-linux.sh
DIR=$(cd "$(dirname "$0")" && pwd -P) || exit 1
# the installer itself is in installer-files (a kit from before 3.2 had it next to this file)
SRC="$DIR/installer-files"; [ -f "$SRC/bookedos.py" ] || SRC="$DIR"
cd "$SRC" || exit 1
PY=""
if [ "$(uname -s)" = "Darwin" ]; then
  xattr -dr com.apple.quarantine "$DIR" 2>/dev/null
  case "$(uname -m)" in
    arm64) B="$SRC/payload/python/macos-arm64/bin/python3.12" ;;
    *)     B="$SRC/payload/python/macos-x86_64/bin/python3.12" ;;
  esac
  if [ -f "$B" ]; then
    [ -x "$B" ] || chmod +x "$B" 2>/dev/null
    "$B" -I -c 'import sys' 2>/dev/null && PY="$B"
  fi
fi
if [ -z "$PY" ]; then
  for c in python3.14 python3.13 python3.12 python3.11 python3.10 python3; do
    if command -v "$c" >/dev/null 2>&1 && "$c" -c 'import sys; sys.exit(0 if sys.version_info >= (3,10) else 1)' 2>/dev/null; then PY="$c"; break; fi
  done
fi
if [ -z "$PY" ]; then
  echo "Python 3.10 or newer is needed. Install it with your package manager, for example:"
  echo "  sudo apt install python3      (Debian, Ubuntu, Mint)"
  echo "  sudo dnf install python3      (Fedora)"
  echo "  sudo pacman -S python         (Arch)"
  echo "then run this again:  sh start-on-linux.sh"
  exit 1
fi
exec "$PY" -I -W ignore bookedos.py "$@"
