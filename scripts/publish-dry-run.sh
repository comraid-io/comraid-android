#!/usr/bin/env bash
# Local publish dry-run for io.comraid:comraid (the artifact JitPack builds from a v* tag).
# - Rejects alpha/deprecated pins in the release classpath
# - Publishes to comraid/build/repo and validates the artifacts and POM metadata
#
# Usage: ./scripts/publish-dry-run.sh
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

echo "==> Checking release classpath for alpha pins"
DEPS="$(./gradlew :comraid:dependencies --configuration releaseRuntimeClasspath --quiet)"
if echo "$DEPS" | grep -E ':[^ ]+-alpha[0-9]*'; then
  echo "FAIL: alpha dependency on releaseRuntimeClasspath" >&2
  exit 1
fi
if ! echo "$DEPS" | grep -q 'security-crypto:1.0.0'; then
  echo "FAIL: expected androidx.security:security-crypto:1.0.0" >&2
  exit 1
fi

echo "==> validatePublication (localTest repo)"
./gradlew :comraid:validatePublication

VERSION="$(grep -E '^comraidVersion=' gradle.properties | cut -d= -f2)"
echo "OK: publish dry-run passed for io.comraid:comraid:$VERSION"
