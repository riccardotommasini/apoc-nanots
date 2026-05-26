#!/usr/bin/env bash

set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
NANOTS_ROOT="${REPO_ROOT}/../nanots"

if [[ ! -d "${NANOTS_ROOT}" ]]; then
  echo "NanoTS source directory was not found at ${NANOTS_ROOT}." >&2
  exit 1
fi

TARGET_PLATFORM="${NEO4J_PLATFORM:-linux/arm64/v8}"
BUILD_IMAGE="${NANOTS_BUILD_IMAGE:-debian:bookworm-slim}"
BUILD_TYPE="${NANOTS_BUILD_TYPE:-Release}"
OUTPUT_PATH="${REPO_ROOT}/neo4j/plugins/libnanots.so"

usage() {
  cat <<'EOF'
Usage:
  ./scripts/build-nanots-for-docker.sh [--platform PLATFORM] [--image IMAGE] [--output PATH]

Builds a Linux NanoTS shared library inside a Docker container and copies the
resulting libnanots.so to the requested output path.

Options:
  --platform PLATFORM  Docker platform to build for. Defaults to $NEO4J_PLATFORM
                       or linux/arm64/v8 when unset.
  --image IMAGE        Docker image used for the build. Defaults to
                       debian:bookworm-slim.
  --output PATH        Host output path for the final libnanots.so. Defaults to
                       ./neo4j/plugins/libnanots.so.
  --help               Show this help text.
EOF
}

while (($# > 0)); do
  case "$1" in
    --platform)
      TARGET_PLATFORM="$2"
      shift 2
      ;;
    --image)
      BUILD_IMAGE="$2"
      shift 2
      ;;
    --output)
      OUTPUT_PATH="$2"
      shift 2
      ;;
    --help|-h)
      usage
      exit 0
      ;;
    *)
      echo "Unknown argument: $1" >&2
      usage >&2
      exit 1
      ;;
  esac
done

if ! command -v docker >/dev/null 2>&1; then
  echo "Docker is required but was not found on PATH." >&2
  exit 1
fi

if ! docker info >/dev/null 2>&1; then
  echo "Docker is installed but the daemon is not reachable." >&2
  echo "Start Docker Desktop or your Docker service, then run the script again." >&2
  exit 1
fi

absolute_path() {
  local input_path="$1"
  if [[ "${input_path}" = /* ]]; then
    printf '%s\n' "${input_path}"
  else
    printf '%s/%s\n' "$(cd "$(dirname "${input_path}")" && pwd)" "$(basename "${input_path}")"
  fi
}

platform_slug() {
  printf '%s' "$1" | tr '/:' '-'
}

OUTPUT_PATH="$(absolute_path "${OUTPUT_PATH}")"
OUTPUT_DIR="$(dirname "${OUTPUT_PATH}")"
OUTPUT_NAME="$(basename "${OUTPUT_PATH}")"
BUILD_DIR_NAME="build-docker-$(platform_slug "${TARGET_PLATFORM}")"
BUILD_DIR_HOST="${NANOTS_ROOT}/${BUILD_DIR_NAME}"

mkdir -p "${OUTPUT_DIR}" "${BUILD_DIR_HOST}"

HOST_UID="$(id -u)"
HOST_GID="$(id -g)"

echo "Building NanoTS for Docker"
echo "  platform: ${TARGET_PLATFORM}"
echo "  image:    ${BUILD_IMAGE}"
echo "  build:    ${BUILD_DIR_HOST}"
echo "  output:   ${OUTPUT_PATH}"

docker run --rm \
  --platform "${TARGET_PLATFORM}" \
  -e DEBIAN_FRONTEND=noninteractive \
  -e HOST_UID="${HOST_UID}" \
  -e HOST_GID="${HOST_GID}" \
  -e BUILD_DIR_NAME="${BUILD_DIR_NAME}" \
  -e BUILD_TYPE="${BUILD_TYPE}" \
  -e OUTPUT_NAME="${OUTPUT_NAME}" \
  -v "${NANOTS_ROOT}:/workspace/nanots" \
  -v "${OUTPUT_DIR}:/workspace/output" \
  "${BUILD_IMAGE}" \
  /bin/sh -lc '
    set -eu
    apt-get update
    apt-get install -y --no-install-recommends build-essential cmake
    cmake -S /workspace/nanots -B "/workspace/nanots/${BUILD_DIR_NAME}" -DCMAKE_BUILD_TYPE="${BUILD_TYPE}"
    cmake --build "/workspace/nanots/${BUILD_DIR_NAME}" --config "${BUILD_TYPE}"
    cp "/workspace/nanots/${BUILD_DIR_NAME}/libnanots.so" "/workspace/output/${OUTPUT_NAME}"
    chown -R "${HOST_UID}:${HOST_GID}" "/workspace/nanots/${BUILD_DIR_NAME}" "/workspace/output/${OUTPUT_NAME}"
  '

echo "NanoTS Linux shared library is ready:"
echo "  ${OUTPUT_PATH}"
