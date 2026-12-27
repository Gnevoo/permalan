#!/usr/bin/env bash
# Runs tasks of every variant, a few variants at a time and split as in CI, for the release: with all of
# them in one Gradle, the nested Forge builds would share it with Fabric's Loom (see build.sh).
# Usage, from the folder of the mod: bash .github/gradle/all.sh <mod id> "<tasks>"
# With ONCE=1, for tasks that upload something, nothing is tried again and the first failure ends it.
set -uo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
parts=6

status=0
for ((part = 0; part < parts; part++)); do
  variants=$(bash "$here/variants.sh" "$part" "$parts") || exit 1
  echo "::group::$variants"
  bash "$here/build.sh" "$1" "$2" $variants || status=$?
  echo "::endgroup::"
  if [ "$status" -ne 0 ] && [ -n "${ONCE:-}" ]; then exit "$status"; fi
done
exit "$status"
