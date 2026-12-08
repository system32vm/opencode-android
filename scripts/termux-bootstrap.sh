#!/usr/bin/env bash
# Generate server/src/main/assets/termux-bootstrap.tar: the official
# Termux bootstrap (pinned APK + SHA-256) relocated to ai.opencode.local.
# Runs in CI only; the artifact is gitignored and rebuilt for every build.
set -euo pipefail
cd "$(dirname "$0")/.."

VERSION="${TERMUX_BOOTSTRAP_VERSION:-v0.118.3}"
PREFIX="/data/data/ai.opencode.local/files/usr"
APK_SHA256="${TERMUX_APK_SHA256:-72fdb596045116bf5ba1b5bdf5b26fddb9acc0bd074ad9f2da9eb0ae85e83a4e}"
APK_URL="https://github.com/termux/termux-app/releases/download/${VERSION}/termux-app_${VERSION}+github-debug_arm64-v8a.apk"

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

curl -fsSL -o "$WORK/termux.apk" "$APK_URL"
echo "${APK_SHA256}  $WORK/termux.apk" | sha256sum -c -

python3 - "$WORK/termux.apk" "$WORK/bootstrap.zip" <<'PY'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as apk:
    data = apk.read("lib/arm64-v8a/libtermux-bootstrap.so")
with open(sys.argv[2], "wb") as fh:
    fh.write(data)
PY

if ! command -v patchelf >/dev/null 2>&1; then
  sudo apt-get update -qq
  sudo apt-get install -y -qq patchelf
fi

mkdir -p server/src/main/assets
python3 scripts/termux-bootstrap.py \
  --bootstrap-zip "$WORK/bootstrap.zip" \
  --out server/src/main/assets/termux-bootstrap.tar \
  --prefix "$PREFIX" \
  --version "$VERSION" \
  --patchelf "$(command -v patchelf)" \
  --require-patchelf \
  --format tar

ls -lh server/src/main/assets/termux-bootstrap.tar
sha256sum server/src/main/assets/termux-bootstrap.tar
