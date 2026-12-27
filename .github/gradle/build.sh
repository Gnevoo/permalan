#!/usr/bin/env bash
# Runs one task of several variants, configuring only those.
# Usage, from the folder of the mod: bash .github/gradle/build.sh <mod id> <task> <variants...>
set -uo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
mod="$1"
task="$2"
shift 2

# Forge 1.13.2 to 1.16.5 go on their own, afterwards: their nested build has another Loom, and two Looms working at
# once in one Gradle close each other's jars (ClosedFileSystemException in remapJar).
together=()
alone=()
for variant in "$@"; do
  case "$variant" in
    1.13.2-forge | 1.14.4-forge | 1.15.2-forge | 1.16.5-forge) alone+=("$variant") ;;
    *) together+=("$variant") ;;
  esac
done

# --continue, and the second group even if the first one failed: one broken variant does not hide the others.
status=0
for group in "${together[*]}" "${alone[*]}"; do
  if [ -z "$group" ]; then continue; fi
  bash "$here/run.sh" $(printf ":%s:$task " $group) "-P$mod.variants=${group// /,}" --continue --stacktrace || status=$?
done
exit "$status"
