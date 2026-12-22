#!/usr/bin/env bash
# Computes the next version from the counter tags on origin.
#
#   scripts/version.sh release|debug
#
# Counter tags are versioncount/<kind>/<major.minor>/<n>. A new major.minor (appVersion in
# gradle.properties) has no tags, so both counters and the patch number start again.
#   release: patch = (n - 1) / 64, so builds 1-64 are X.Y.0 and builds 65-128 are X.Y.1.
#   debug:   X.Y.<patch of the last release>-debug.<n>.
set -euo pipefail

kind="${1:?usage: version.sh release|debug}"
line="$(sed -nE 's/^appVersion=([0-9]+\.[0-9]+)[[:space:]]*$/\1/p' gradle.properties)"
test -n "$line" || { echo "gradle.properties needs appVersion=<major>.<minor>" >&2; exit 1; }

# Highest counter already recorded for this kind and major.minor, or 0.
last() {
  local refs
  refs="$(git ls-remote --tags origin "refs/tags/versioncount/$1/$line/*")"
  sed -nE 's#.*/([0-9]+)$#\1#p' <<<"$refs" | sort -n | tail -1 | grep . || echo 0
}

count=$(( $(last "$kind") + 1 ))
case "$kind" in
  release) patch=$(( (count - 1) / 64 )) ;;
  debug)
    released="$(last release)"
    patch=$(( released > 0 ? (released - 1) / 64 : 0 ))
    echo "DEBUG_BUILD_NUMBER=$count"
    ;;
  *) echo "unknown kind: $kind" >&2; exit 1 ;;
esac

echo "VERSION_NAME=$line.$patch"
echo "VERSION_TAG=versioncount/$kind/$line/$count"
