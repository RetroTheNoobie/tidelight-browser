#!/usr/bin/env bash
# Only checks that the Java part compiles, for machines without the Android SDK.
# Usage: scripts/check-java.sh android.jar (or an android-all jar from Maven Central)
set -euo pipefail
cd "$(dirname "$0")/.."
out="$(mktemp -d)"; trap 'rm -rf "$out"' EXIT
python3 - "$out/R.java" <<'P'
import glob, os, re, sys
kinds = {'drawable': {os.path.splitext(os.path.basename(f))[0] for f in glob.glob('android/res/drawable/*')}}
kinds['style'] = set(re.findall(r'<style name="(\w+)"', open('android/res/values/values.xml').read()))
kinds['id'] = set(re.findall(r'<item name="(\w+)"', open('android/res/values/ids.xml').read()))
with open(sys.argv[1], 'w') as f:
    f.write('package io.github.retrothenoobie.tidelight; final class R {')
    for k, names in kinds.items():
        f.write('static final class %s {%s}' % (k, ''.join('static final int %s = %d;' % (n, i) for i, n in enumerate(sorted(names)))))
    f.write('}')
P
find android/java -name '*.java' > "$out/files"
javac --release 8 -nowarn -cp "$1" -d "$out" "$out/R.java" @"$out/files"
echo "Java compiles"
