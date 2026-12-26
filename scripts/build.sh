#!/usr/bin/env bash
set -euo pipefail

mode="${1:-release}"
case "$mode" in
  test)
    ./gradlew testLiteDebugUnitTest --no-daemon --stacktrace
    ;;
  lite)
    ./gradlew assembleLiteRelease --no-daemon --stacktrace
    ;;
  full)
    ./gradlew assembleFullRelease --no-daemon --stacktrace
    ;;
  release|release-unsigned)
    ./gradlew assembleLiteRelease assembleFullRelease --no-daemon --stacktrace
    ;;
  debug)
    ./gradlew assembleLiteDebug --no-daemon --stacktrace
    ;;
  *)
    echo "Usage: scripts/build.sh [test|lite|full|release|debug]" >&2
    exit 2
    ;;
esac
