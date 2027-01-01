#!/usr/bin/env bash
# Puts the released Hopline that PermaLAN compiles against in Maven Local, so it is not compiled again.
# Usage: bash .github/gradle/hopline.sh            downloads it
#        bash .github/gradle/hopline.sh --check    only checks that it can be downloaded
#        bash .github/gradle/hopline.sh --version  only prints its version
# For a Hopline that is not released yet, use `./gradlew publishToMavenLocal` in its repository instead.
set -euo pipefail

version=$(sed -n 's/^hopline = "\(.*\)"/\1/p' "$(dirname "$0")/../../gradle/libs.versions.toml")
if [ "${1:-}" = --version ]; then echo "$version"; exit; fi

url="https://github.com/Gnevoo/hopline/releases/download/v$version/hopline-maven-$version.zip"
download=(curl -fsSL --retry 10 --retry-delay 1 --retry-all-errors --connect-timeout 20)
if [ "${1:-}" = --check ]; then
  # Its first byte: GitHub answers 401 to HEAD
  "${download[@]}" --range 0-0 -o /dev/null "$url" || { echo "::error::Hopline $version is not released with its Maven files ($url)"; exit 1; }
  exit
fi

folder=$(mktemp -d)
trap 'rm -rf "$folder"' EXIT
"${download[@]}" -o "$folder/hopline.zip" "$url"
unzip -q "$folder/hopline.zip" -d "$folder/files"
mkdir -p ~/.m2/repository
cp -r "$folder/files/dev" ~/.m2/repository/
echo "Hopline $version is in Maven Local"
