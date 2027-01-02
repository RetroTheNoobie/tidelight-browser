#!/bin/sh
# One file that is an Android app and an iOS app at once: sh ios/both.sh app.apk app.ipa out (unsigned for Android)
# Both kinds are ZIP files. Android reads AndroidManifest.xml, classes.dex and lib/, iOS tools read Payload/, and each ignores the rest.
set -eu
T=$(mktemp -d); cp "$1" "$T/both.zip"; unzip -q "$2" -d "$T"; (cd "$T" && zip -d -q both.zip 'META-INF/*' || true; cd "$T" && zip -qry9 both.zip Payload)
cp "$T/both.zip" "$3"; rm -r "$T"
