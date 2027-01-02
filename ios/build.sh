#!/bin/sh
# On a Mac with Xcode and Rust: sh ios/build.sh -> ios/out/Tidelight.ipa (unsigned; a sideloading tool signs it).
# sh ios/build.sh test -> ios/out/sim/Tidelight.app for the simulator, with the steps of Steps.swift.
set -eu
cd "$(dirname "$0")"
export IPHONEOS_DEPLOYMENT_TARGET=16.0
if [ "${1:-}" = test ]; then SDK=iphonesimulator; RUST=aarch64-apple-ios-sim; TRIPLE=arm64-apple-ios16.0-simulator; DIR=out/sim; X="-D TEST Steps.swift"
else SDK=iphoneos; RUST=aarch64-apple-ios; TRIPLE=arm64-apple-ios16.0; DIR=out/Payload; X=""; fi
A=$DIR/Tidelight.app; rm -rf "$DIR"; mkdir -p "$A"
RUSTFLAGS="--remap-path-prefix=$HOME=/home" cargo rustc --locked --release --lib --crate-type staticlib --manifest-path ../core/Cargo.toml --target $RUST
xcrun -sdk $SDK swiftc -Osize -wmo -swift-version 5 -parse-as-library -module-name Tidelight -target $TRIPLE -import-objc-header Core.h $X Core.swift Browser.swift Views.swift ../core/target/$RUST/release/libtidelight.a -Xlinker -dead_strip -o "$A/Tidelight"
strip -x "$A/Tidelight"; cp Info.plist icon/*.png ../core/src/blocklist.txt "$A/"; cp ../licenses/GUNWALE-LICENSE.txt "$A/gunwale-license.txt"
# The list of other software is the one of the Android app, without the part that is only used there.
sed 's/Android System WebView, which is part of your phone/WebKit, which is part of iOS/' ../android/assets/licenses.txt > "$A/licenses.txt"
[ $SDK = iphoneos ] || plutil -replace CFBundleSupportedPlatforms -json '["iPhoneSimulator"]' "$A/Info.plist"
plutil -convert binary1 "$A/Info.plist"; codesign -f -s - "$A"
[ $SDK = iphonesimulator ] || (cd out && rm -f Tidelight.ipa && zip -qry9 Tidelight.ipa Payload && ls -l Tidelight.ipa)
