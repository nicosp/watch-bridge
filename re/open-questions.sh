#!/usr/bin/env bash
# Lists the open questions recorded in the specs and code: lines marked TODO(capture), UNKNOWN,
# "unconfirmed", numbered unknowns such as **U4** / **U-O3**, and "Unknowns" / "Open questions"
# section headings (read the section below them), grouped by file. These are what a
# capture or a report from a real watch can answer (CONTRIBUTING.md, "What we most want to learn").
#   re/open-questions.sh            # everything
#   re/open-questions.sh health     # only files whose path contains "health"
#   re/open-questions.sh --count    # how many per file
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
PATTERN='TODO\(capture\)|UNKNOWN|[Uu]nconfirmed|\*\*U-?[A-Z]?[0-9]+\*\*|^#+ .*([Uu]nknown|[Oo]pen question)'
COUNT=0; FILTER=""
for a in "$@"; do case "$a" in --count) COUNT=1 ;; *) FILTER="$a" ;; esac; done

files() { git ls-files 'docs/*.md' 'services/*.java' 'sap/src/main/java/*.java' 'app/src/main/java/*.java' '*.md' \
  | sort -u | grep -v '^docs/FINDINGS.md$' | grep -i -- "${FILTER}" || true; }

if [ "$COUNT" = 1 ]; then
  files | while read -r f; do n=$(grep -cE "$PATTERN" "$f" || true); if [ "$n" -gt 0 ]; then printf '%4d  %s\n' "$n" "$f"; fi; done | sort -rn
  exit 0
fi
files | while read -r f; do
  out=$(grep -nE "$PATTERN" "$f" || true)
  [ -z "$out" ] && continue
  echo "== $f"
  echo "$out" | sed -E 's/^([0-9]+):[[:space:]]*/  \1: /' | cut -c1-200
done
