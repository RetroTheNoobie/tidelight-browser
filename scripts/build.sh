#!/usr/bin/env bash
# Builds dist/unsigned.apk with the tools of the Android SDK, without Gradle.
# Needs ANDROID_HOME, a JDK, Rust with the three Android targets, python3 and zip.
set -euo pipefail
cd "$(dirname "$0")/.."

MIN=24
PLATFORM=android-35
TOOLS=35.0.0
NDK=27.2.12479018
manager="$(command -v sdkmanager || ls "$ANDROID_HOME"/cmdline-tools/*/bin/sdkmanager | sort -V | tail -1)"
need=()
[ -f "$ANDROID_HOME/platforms/$PLATFORM/android.jar" ] || need+=("platforms;$PLATFORM")
[ -x "$ANDROID_HOME/build-tools/$TOOLS/aapt2" ] || need+=("build-tools;$TOOLS")
[ -d "$ANDROID_HOME/ndk/$NDK" ] || need+=("ndk;$NDK")
if [ ${#need[@]} -gt 0 ]; then
  echo "Installing ${need[*]}"
  # sdkmanager stops reading before `yes` stops writing.
  (set +o pipefail; yes | "$manager" "${need[@]}" > /dev/null)
fi
jar="$ANDROID_HOME/platforms/$PLATFORM/android.jar"
bt="$ANDROID_HOME/build-tools/$TOOLS"
clang="$ANDROID_HOME/ndk/$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"

version="$(tr -d '[:space:]' < VERSION)"
IFS=. read -r major minor patch <<< "$version"
code=$((major * 10000 + minor * 100 + patch))

rm -rf build dist
mkdir -p build/{res,gen,classes,apk/lib,assets} dist

rust() { # Rust target, clang prefix, folder in the APK
  local name="${1^^}"
  env "CARGO_TARGET_${name//-/_}_LINKER=$clang/$2$MIN-clang" \
      "CARGO_TARGET_${name//-/_}_RUSTFLAGS=-Clink-arg=-Wl,-z,max-page-size=16384 --remap-path-prefix=$HOME=/home" \
    cargo build --locked --release --lib --manifest-path core/Cargo.toml --target "$1"
  mkdir -p "build/apk/lib/$3"
  cp "core/target/$1/release/libtidelight.so" "build/apk/lib/$3/"
}
rust aarch64-linux-android aarch64-linux-android arm64-v8a
rust armv7-linux-androideabi armv7a-linux-androideabi armeabi-v7a
rust x86_64-linux-android x86_64-linux-android x86_64

cp -r android/assets/. build/assets/
cp licenses/GUNWALE-LICENSE.txt build/assets/gunwale-license.txt
"$bt/aapt2" compile --dir android/res -o build/res.zip
"$bt/aapt2" link -I "$jar" --manifest android/AndroidManifest.xml -A build/assets --java build/gen \
  --version-code "$code" --version-name "$version" -o build/base.apk build/res.zip

javac --release 8 -nowarn -cp "$jar" -d build/classes $(find android/java build/gen -name '*.java')
"$bt/d8" --release --min-api "$MIN" --lib "$jar" --output build/apk $(find build/classes -name '*.class')

cp build/base.apk build/app.apk
# The libraries stay uncompressed: Android then reads them from the APK and needs no second copy.
(cd build/apk && zip -q ../app.apk classes.dex && zip -q -0 -r ../app.apk lib)
"$bt/zipalign" -f -P 16 4 build/app.apk dist/unsigned.apk
"$bt/zipalign" -c -P 16 4 dist/unsigned.apk
# A file that is missing in the app would only be noticed by the person who needs it.
inside="$(unzip -Z1 dist/unsigned.apk)"
(cd build/assets && find . -type f) | while read -r file; do
  grep -qxF "assets/${file#./}" <<< "$inside" || { echo "${file#./} is not in the APK"; exit 1; }
done
grep -qx assets/words/de.txt <<< "$inside"
ls -l dist/unsigned.apk
