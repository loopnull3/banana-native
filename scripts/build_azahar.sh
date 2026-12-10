#!/bin/bash
# Builds Banana 3DS (the Azahar 3DS emulator with Banana Native's USB screen link) and Banana Screen (the app for the second device), see azahar/README.md.
# Usage: build_azahar.sh <work folder> [gradle arguments...]
# The work folder holds Azahar's source (about 2 GB with its submodules and the build) and the two APKs, in <work folder>/out. Run it again to rebuild: the source
# stays at the commit in azahar/AZAHAR_COMMIT, this repository's patch and files are applied afresh, and the native build is reused.
# Needs: git, a JDK 17, the Android SDK (ANDROID_HOME) with cmake 3.30.3 (sdkmanager "cmake;3.30.3"); Gradle fetches the NDK it names. The APKs are signed with the
# debug key in ~/.android/debug.keystore (made on first use), so both apps install over earlier builds made with the same key.
set -euo pipefail
[ "$#" -ge 1 ] || { echo "usage: $0 <work folder> [gradle arguments...]" >&2; exit 1; }
repo=$(cd "$(dirname "$0")/.." && pwd)
mkdir -p "$1"
work=$(cd "$1" && pwd)
shift
commit=$(tr -d '[:space:]' < "$repo/azahar/AZAHAR_COMMIT")
[[ "$commit" =~ ^[0-9a-f]{40}$ ]] || { echo "[RED] azahar/AZAHAR_COMMIT: not a commit ID" >&2; exit 1; }
src=$work/azahar

if [ ! -d "$src/.git" ]; then
    echo "== fetching Azahar $commit"
    git init -q "$src"
    git -C "$src" remote add origin https://github.com/azahar-emu/azahar.git
fi
if [ "$(git -C "$src" rev-parse -q --verify HEAD 2>/dev/null || true)" != "$commit" ]; then
    git -C "$src" fetch -q --depth 1 origin "$commit"
    git -C "$src" checkout -q --force FETCH_HEAD
fi
# The previous run's patch and files go; build outputs (ignored by Azahar's .gitignore) stay
git -C "$src" reset -q --hard "$commit"
git -C "$src" clean -q -fd
echo "== submodules"
git -C "$src" submodule sync -q --recursive
git -C "$src" submodule update -q --init --recursive --depth 1 || git -C "$src" submodule update -q --init --recursive

echo "== applying azahar/patches and azahar/overlay"
for p in "$repo"/azahar/patches/*.patch; do
    git -C "$src" apply --whitespace=nowarn "$p"
done
cp -R "$repo/azahar/overlay/." "$src/"

echo "== building"
cd "$src/src/android"
chmod +x gradlew
./gradlew --no-daemon -I "$repo/azahar/maven-mirror.init.gradle" "$@" assembleVanillaRelease :screen:assembleRelease

out=$work/out
mkdir -p "$out"
app=$(find app/build/outputs/apk/vanilla/release -name '*.apk' | head -1)
screen=$(find screen/build/outputs/apk/release -name '*.apk' | head -1)
[ -n "$app" ] && [ -n "$screen" ] || { echo "[RED] the build made no APK" >&2; exit 1; }
cp "$app" "$out/banana-3ds.apk"
cp "$screen" "$out/banana-screen.apk"
(cd "$out" && sha256sum banana-3ds.apk banana-screen.apk > SHA256SUMS)
echo "== done"
ls -la "$out"
