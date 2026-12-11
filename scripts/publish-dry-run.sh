#!/usr/bin/env bash

set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

echo "==> Checking release classpath for alpha pins"
DEPS="$(./gradlew :comraid:dependencies --configuration releaseRuntimeClasspath --quiet)"
if echo "$DEPS" | grep -E ':[^ ]+-alpha[0-9]*'; then
  echo "FAIL: alpha dependency on releaseRuntimeClasspath" >&2
  exit 1
fi

echo "==> validatePublication (localTest repo)"
./gradlew :comraid:validatePublication

VERSION="$(grep -E '^comraidVersion=' gradle.properties | cut -d= -f2)"
echo "OK: publish dry-run passed for com.github.comraid-io:comraid-android:$VERSION"
