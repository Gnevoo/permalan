#!/usr/bin/env bash
# Runs one task of several variants, configuring only those.
# Usage, from the folder of the mod: bash .github/gradle/build.sh <mod id> <task> <variants...>
set -uo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
mod="$1"
task="$2"
shift 2

# 1.16.5-forge goes on its own, afterwards: its nested build has another Loom, and two Looms working at
# once in one Gradle close each other's jars (ClosedFileSystemException in remapJar).
together=()
alone=()
for variant in "$@"; do
  if [ "$variant" = 1.16.5-forge ]; then alone+=("$variant"); else together+=("$variant"); fi
done

# --continue, and the second group even if the first one failed: one broken variant does not hide the others.
status=0
for group in "${together[*]}" "${alone[*]}"; do
  if [ -z "$group" ]; then continue; fi
  bash "$here/run.sh" $(printf ":%s:$task " $group) "-P$mod.variants=${group// /,}" --continue --stacktrace || status=$?
done
exit "$status"
