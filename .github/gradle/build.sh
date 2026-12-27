#!/usr/bin/env bash
# Runs tasks of several variants, configuring only those.
# Usage, from the folder of the mod: bash .github/gradle/build.sh <mod id> "<tasks>" <variants...>
# With ONCE=1, for tasks that upload something, nothing is tried again and the first failure ends it.
set -uo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
mod="$1"
tasks="$2"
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
  names=()
  for variant in $group; do
    for task in $tasks; do names+=(":$variant:$task"); done
  done
  only="-P$mod.variants=${group// /,}"
  if [ -n "${ONCE:-}" ]; then
    bash gradlew "${names[@]}" "$only" --stacktrace || exit $?
  else
    bash "$here/run.sh" "${names[@]}" "$only" --continue --stacktrace || status=$?
  fi
done
exit "$status"
