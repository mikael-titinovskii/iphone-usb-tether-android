#!/usr/bin/env bash
set -euo pipefail

SDK="$HOME/android-tools/sdk"
BT="$SDK/build-tools/35.0.0"
PLATFORM="$SDK/platforms/android-35/android.jar"
NDK="$SDK/ndk/26.1.10909125"
CC="$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin/aarch64-linux-android29-clang.cmd"
JAVA_HOME="$HOME/android-tools/jdk17/jdk-17.0.21.1+2"
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"

cd "$(dirname "$0")"
rm -rf build
mkdir -p build/classes build/dex build/lib/arm64-v8a build/gen/net/spike/usbtether

if [ -f pairing/ApplePairRecord.java ]; then
  cp pairing/ApplePairRecord.java build/gen/net/spike/usbtether/ApplePairRecord.java
else
  cp pairing/ApplePairRecord.java.template build/gen/net/spike/usbtether/ApplePairRecord.java
  echo "WARNING: using placeholder pairing record; install pairing/ApplePairRecord.java to connect."
fi

"$CC" -shared -fPIC -o build/lib/arm64-v8a/libusbreset.so jni/usb_reset.c

find src build/gen -name '*.java' > build/sources.txt
javac -source 8 -target 8 -classpath "$PLATFORM" -d build/classes @build/sources.txt

find build/classes -name '*.class' > build/classes.txt
"$BT/d8.bat" --min-api 29 --lib "$PLATFORM" --output build/dex $(cat build/classes.txt)

"$BT/aapt2.exe" link -o build/base.apk -I "$PLATFORM" --manifest AndroidManifest.xml
cp build/base.apk build/app.apk
python - <<'PY'
import zipfile
with zipfile.ZipFile('build/app.apk', 'a') as z:
    z.write('build/dex/classes.dex', 'classes.dex')
    z.write('build/lib/arm64-v8a/libusbreset.so', 'lib/arm64-v8a/libusbreset.so')
PY

"$BT/zipalign.exe" -f 4 build/app.apk build/app-aligned.apk

KEYSTORE=pairing/debug.keystore
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -keystore "$KEYSTORE" -alias androiddebugkey \
    -storepass android -keypass android -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US"
fi

"$BT/apksigner.bat" sign --ks "$KEYSTORE" --ks-pass pass:android \
  --key-pass pass:android --out build/app-signed.apk build/app-aligned.apk

ls -l build/app-signed.apk
echo BUILD_OK
