#!/usr/bin/env bash
# Which files in a watch firmware image contain a text? Unpacks nothing.
#   fw-find.sh <rootfs.img> <text>
# Read-only. Needs debugfs (e2fsprogs) and an ext4 image. Misses text inside compressed files (.tpk, .zip),
# text stored as UTF-16, and text that crosses a gap between two blocks of a file.
set -euo pipefail
[ $# = 2 ] || { sed -n '2,5s/^# \{0,1\}//p' "$0"; exit 2; }
img="$1" text="$2"
PATH="$PATH:/usr/sbin:/sbin"
command -v debugfs >/dev/null || { echo "debugfs not found: install e2fsprogs" >&2; exit 1; }
[ -r "$img" ] || { echo "can't read $img" >&2; exit 1; }
bs="$(debugfs -R stats "$img" 2>/dev/null | awk '/^Block size:/ {print $3}')"
[ -n "$bs" ] || { echo "$img is not an ext4 image debugfs can read" >&2; exit 1; }
blocks="$({ LC_ALL=C grep -aobF -- "$text" "$img" || true; } | cut -d: -f1 | awk -v b="$bs" '{print int($1 / b)}' | sort -nu)"
[ -n "$blocks" ] || { echo "not found: $text"; exit 1; }
inodes="$(tr '\n' ' ' <<<"$blocks" | xargs -n 500 | while read -r l; do debugfs -R "icheck $l" "$img" 2>/dev/null; done \
  | awk '$2 ~ /^[0-9]+$/ {print $2}' | sort -nu | tr '\n' ' ')"
[ -n "$inodes" ] || { echo "found, but only outside files (deleted data)"; exit 1; }
debugfs -R "ncheck $inodes" "$img" 2>/dev/null | awk 'NR > 1 {$1 = ""; sub(/^ /, ""); print}' | sort
