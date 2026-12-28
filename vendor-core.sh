#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/native"
manifest() {
  find pinpoint-core pinpoint tests/fixtures -type f ! -path pinpoint-core/pinpoint-c-oracle -print0 |
    LC_ALL=C sort -z | xargs -0 sha256sum
}
verify() {
  diff -u checksums <(manifest)
}
case ${1:-check} in
  check) verify; exit ;;
  compare|update) verify ;;
  *) echo 'Usage: vendor-core.sh check | compare | update REV' >&2; exit 2 ;;
esac
repo=${PINPOINT_NG:-../../pinpoint-ng}
rev=$(cat upstream)
if [[ $1 == update ]]; then rev=${2:?Specify a revision}; fi
rev=$(git -C "$repo" rev-parse --verify --end-of-options "$rev^{commit}")
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
git -C "$repo" archive "$rev" pinpoint-core pinpoint/src/transition_renderer.rs tests/fixtures | tar -xC "$tmp"
test -z "$(find "$tmp" -type l -print -quit)"
patch -d "$tmp" -p1 --batch --fuzz=0 --no-backup-if-mismatch < android.patch
(cd "$tmp"; manifest) > "$tmp/checksums"
if [[ $1 == compare ]]; then
  diff -u checksums "$tmp/checksums"
else
  for path in pinpoint-core pinpoint tests/fixtures; do
    mv "$path" "$tmp/old-${path##*/}"
    cp -a "$tmp/$path" "$path"
  done
  cp "$tmp/checksums" checksums
  echo "$rev" > upstream
  verify
fi
