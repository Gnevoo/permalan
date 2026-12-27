#!/usr/bin/env bash
# Prints the variants (Minecraft version and loader) one CI job builds, separated by spaces.
# Usage: bash .github/gradle/variants.sh <job index, from 0> <number of jobs>
# They come from settings.gradle.kts, so a new version needs no change here. Neighbours stay together:
# they share the Java version and most downloads.
set -euo pipefail

settings="$(dirname "$0")/../../settings.gradle.kts"
all=()
while read -r version loaders; do
  for loader in $loaders; do all+=("$version-$loader"); done
done < <(sed -nE 's/, *version *= *"[^"]*"//; s/^ *match\((.*)\).*/\1/p' "$settings" | tr -d '",')

count=${#all[@]}
if [ "$count" -eq 0 ]; then echo "No variants found in settings.gradle.kts" >&2; exit 1; fi
from=$(($1 * count / $2))
to=$((($1 + 1) * count / $2))
if [ "$from" -eq "$to" ]; then echo "More jobs than variants" >&2; exit 1; fi
echo "${all[@]:from:to-from}"
