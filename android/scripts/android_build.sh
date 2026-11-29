#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -z "${JAVA_HOME:-}" && -d .tools/jdk-17.0.21+9 ]]; then
  export JAVA_HOME="$PWD/.tools/jdk-17.0.21+9"
fi
if [[ -z "${ANDROID_HOME:-}" && -z "${ANDROID_SDK_ROOT:-}" && -d .tools/sdk ]]; then
  export ANDROID_HOME="$PWD/.tools/sdk"
fi
if [[ -x .tools/gradle-8.13/bin/gradle ]]; then
  export ANDROID_USER_HOME="${ANDROID_USER_HOME:-$PWD/.tools/user}"
  export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$PWD/.tools/gradle-home}"
  exec .tools/gradle-8.13/bin/gradle --no-daemon --max-workers="${TRANSCAR_GRADLE_WORKERS:-1}" "$@"
fi
exec sh ./gradlew --no-daemon --max-workers="${TRANSCAR_GRADLE_WORKERS:-1}" "$@"
