#!/usr/bin/env bash

set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DEFAULT_OUTPUT="${REPO_ROOT}/neo4j/data/timeseries/sensors.nts"
OUTPUT_PATH="${1:-${DEFAULT_OUTPUT}}"

if [[ -x /usr/libexec/java_home ]]; then
  JAVA_21_HOME="$(
    /usr/libexec/java_home -v 21 2>/dev/null || true
  )"
  if [[ -n "${JAVA_21_HOME}" ]]; then
    export JAVA_HOME="${JAVA_21_HOME}"
    export PATH="${JAVA_HOME}/bin:${PATH}"
  fi
fi

if ! java -version 2>&1 | head -n 1 | grep -q '"21\.'; then
  echo "Java 21 is required. Set JAVA_HOME to a JDK 21 install and try again." >&2
  exit 1
fi

infer_nanots_library() {
  local os_name
  os_name="$(uname -s)"

  case "${os_name}" in
    Darwin)
      echo "${REPO_ROOT}/../nanots/build/libnanots.dylib"
      ;;
    Linux)
      echo "${REPO_ROOT}/../nanots/build/libnanots.so"
      ;;
    MINGW*|MSYS*|CYGWIN*)
      if [[ -f "${REPO_ROOT}/../nanots/build/Release/nanots.dll" ]]; then
        echo "${REPO_ROOT}/../nanots/build/Release/nanots.dll"
      else
        echo "${REPO_ROOT}/../nanots/build/nanots.dll"
      fi
      ;;
    *)
      return 1
      ;;
  esac
}

if [[ -z "${NANOTS_LIBRARY_PATH:-}" ]]; then
  NANOTS_LIBRARY_PATH="$(infer_nanots_library || true)"
  export NANOTS_LIBRARY_PATH
fi

if [[ -z "${NANOTS_LIBRARY_PATH:-}" || ! -f "${NANOTS_LIBRARY_PATH}" ]]; then
  echo "NanoTS shared library not found." >&2
  echo "Build it first, then set NANOTS_LIBRARY_PATH to the resulting library path." >&2
  echo "Expected a library such as:" >&2
  echo "  ${REPO_ROOT}/../nanots/build/libnanots.dylib" >&2
  echo "  ${REPO_ROOT}/../nanots/build/libnanots.so" >&2
  echo "  ${REPO_ROOT}/../nanots/build/Release/nanots.dll" >&2
  exit 1
fi

(
  cd "${REPO_ROOT}"
  ./mvnw -DskipTests package
)

JAR_PATH="$(
  find "${REPO_ROOT}/target" -maxdepth 1 -type f -name '*.jar' ! -name 'original-*' | head -n 1
)"

if [[ -z "${JAR_PATH}" ]]; then
  echo "No packaged jar was found under ${REPO_ROOT}/target." >&2
  exit 1
fi

mkdir -p "$(dirname "${OUTPUT_PATH}")"

java -cp "${JAR_PATH}" example.NanoTsSensorDatasetGenerator "${OUTPUT_PATH}" --overwrite

echo
echo "Example sensor dataset is ready:"
echo "  ${OUTPUT_PATH}"
