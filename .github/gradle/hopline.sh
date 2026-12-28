#!/usr/bin/env bash
# Publishes some variants of Hopline to Maven Local, for PermaLAN's build.
# Usage, from the folder of Hopline: bash <PermaLAN>/.github/gradle/hopline.sh <variants...>
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
bash "$here/build.sh" hopline publishToMavenLocal "$@"

# Forge 1.18.2 to 1.19.4: the jar for Maven has no Kotlin inside. PermaLAN carries the one players download,
# so that one goes next to it with the classifier "players".
for variant in "$@"; do
  case "$variant" in
    1.18.2-forge | 1.19.2-forge | 1.19.4-forge) ;;
    *) continue ;;
  esac
  bash "$here/build.sh" hopline buildAndCollect "$variant"
  jar=$(ls build/libs/*/"hopline-forge-${variant%-forge}"-*.jar)
  name=$(basename "$jar" .jar)
  version=${name##*-}
  cp "$jar" "$HOME/.m2/repository/dev/hopline/${name%-*}/$version/$name-players.jar"
done
