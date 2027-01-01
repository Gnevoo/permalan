#!/usr/bin/env bash
# Makes Gradle ask again for the dependencies a repository said it did not have. Keeps the downloaded files.
set -uo pipefail

bash gradlew --stop > /dev/null 2>&1
rm -rf "${GRADLE_USER_HOME:-$HOME/.gradle}"/caches/modules-2/metadata-*
