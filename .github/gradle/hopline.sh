#!/usr/bin/env bash
# Puts the released Hopline that PermaLAN compiles against in Maven Local, so it is not compiled again.
# Usage: bash .github/gradle/hopline.sh            downloads it
#        bash .github/gradle/hopline.sh --check    only checks that it can be downloaded
#        bash .github/gradle/hopline.sh --version  only prints its version
# Two versions when the oldest Minecrafts need a newer one (old-forge-hopline): both are downloaded and checked.
# For a Hopline that is not released yet, use `./gradlew publishToMavenLocal` in its repository instead.
set -euo pipefail

versions=$(sed -nE 's/^(old-forge-)?hopline = "(.*)"/\2/p' "$(dirname "$0")/../../gradle/libs.versions.toml" | sort -u)
if [ "${1:-}" = --version ]; then echo $versions | tr ' ' -; exit; fi

url() { echo "https://github.com/Gnevoo/hopline/releases/download/v$1/hopline-maven-$1.zip"; }
download=(curl -fsSL --retry 10 --retry-delay 1 --retry-all-errors --connect-timeout 20)
if [ "${1:-}" = --check ]; then
  for version in $versions; do
    # Its first byte: GitHub answers 401 to HEAD
    "${download[@]}" --range 0-0 -o /dev/null "$(url "$version")" || { echo "::error::Hopline $version is not released with its Maven files ($(url "$version"))"; exit 1; }
  done
  exit
fi

folder=$(mktemp -d)
trap 'rm -rf "$folder"' EXIT
mkdir -p ~/.m2/repository
for version in $versions; do
  "${download[@]}" -o "$folder/$version.zip" "$(url "$version")"
  unzip -q "$folder/$version.zip" -d "$folder/$version"
  cp -r "$folder/$version/dev" ~/.m2/repository/
  echo "Hopline $version is in Maven Local"
done
