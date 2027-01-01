#!/usr/bin/env bash
# Runs Gradle, and up to 10 times more if a download failed. Compile errors and failed tests are never retried.
# Usage: bash .github/gradle/run.sh <Gradle arguments>. Not for tasks that upload anything.
set -uo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
log="$(mktemp)"
probe="$(mktemp)"
retries=10
network='Received status code (403|408|429|5[0-9][0-9])|HTTP (403|408|429|5[0-9][0-9]):|Could not (GET|HEAD) |Read timed out|Connect timed out|Connection reset|Connection refused|UnknownHostException|Remote host terminated the handshake|is disabled due to earlier error|Premature end of |Unexpected end of (file|ZLIB)|Connection (is )?closed|Broken pipe|SocketException|SocketTimeoutException|SSLException|Failed to download|Downloading from .* failed|timed out|[Uu]nsuccessful status|status code:? (403|408|429|5[0-9][0-9])|header parser received no bytes|GOAWAY|EOF reached while reading|NoHttpResponseException|failed to respond|name resolution|Network is unreachable|No route to host|Could not download |Exception: https?://'

for ((attempt = 0; ; attempt++)); do
  bash gradlew "$@" 2>&1 | tee "$log"
  status=${PIPESTATUS[0]}
  if [ "$status" -eq 0 ]; then exit 0; fi

  # A real failure, even if its output also mentions the network.
  if grep -qE '^e: |Compilation failed; see|There were failing tests|Could not complete execution for Gradle Test Executor' "$log"; then
    exit "$status"
  fi

  # Gradle reports a repository error for a plugin as "not found", and tells the reason only with --info.
  if grep -q 'was not found in any of the following sources' "$log"; then
    bash gradlew help --info > "$probe" 2>&1
    grep -E 'Failed to get resource' "$probe" | sort -u | head -5 | tee -a "$log"
  fi
  # A server in trouble may answer that a file it has does not exist (Forge's, on 2027-01-01, with 1.13.2 to 1.18.2).
  # Gradle remembers that answer for a day, so it has to forget it first. The files already downloaded stay.
  if grep -q 'Could not find ' "$log" && grep -qE '^ *(- )?https?://' "$log"; then
    bash "$here/forget-missing.sh"
  elif ! grep -qE "$network" "$log"; then
    # The probe may have found the repository working again.
    if ! { grep -q 'was not found in any of the following sources' "$log" && grep -q 'BUILD SUCCESSFUL' "$probe"; }; then exit "$status"; fi
  fi
  if [ "$attempt" -ge "$retries" ]; then exit "$status"; fi

  if grep -E "$network" "$log" | grep -qE 'repo\.maven\.apache\.org|repo1\.maven\.org'; then
    init="${GRADLE_USER_HOME:-$HOME/.gradle}/init.d"
    mkdir -p "$init" && cp "$here/central-mirror.gradle" "$init/"
    echo "::warning::Maven Central refuses this runner: using Google's mirror of it"
  fi
  echo "::warning::A download failed (attempt $((attempt + 1)) of $((retries + 1))): trying again"
  sleep 1
done
