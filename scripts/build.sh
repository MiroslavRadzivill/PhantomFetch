#!/usr/bin/env bash
set -euo pipefail

mode="${1:-release}"
case "$mode" in
  test)
    ./gradlew testDebugUnitTest --no-daemon --stacktrace
    ;;
  release)
    ./gradlew assembleRelease --no-daemon --stacktrace
    ;;
  release-unsigned)
    ./gradlew assembleRelease --no-daemon --stacktrace
    ;;
  debug)
    ./gradlew assembleDebug --no-daemon --stacktrace
    ;;
  *)
    echo "Usage: scripts/build.sh [test|release|release-unsigned|debug]" >&2
    exit 2
    ;;
esac
