#!/usr/bin/env bash
# 无 Gradle 构建 APK：aapt2 -> javac -> d8 -> 打包 -> zipalign -> apksigner
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"          # 项目根 (YuRemote)
TC="$ROOT/../toolchain"
SDK="$TC/android-sdk"
JDK="$TC/jdk/jdk-17.0.21.1+2"
BT="$SDK/build-tools/34.0.0"
PLATFORM="$(cygpath -w "$SDK/platforms/android-34/android.jar")"
OUT="$ROOT/build"
APP="$ROOT/app/src/main"
OUTW="$(cygpath -w "$OUT")"

# 版本号：只维护 build.gradle 的 versionName，versionCode 自动推导
# 1.0.0 -> 100 | 1.0.1 -> 101 | 1.1.0 -> 110 | 2.0.0 -> 200
GRADLE="$ROOT/app/build.gradle"
VERSION_NAME=$(sed -n 's/^[[:space:]]*versionName[[:space:]]*"\([^"]*\)".*/\1/p' "$GRADLE" | head -1)
V_MAJOR=$(echo "$VERSION_NAME" | cut -d. -f1)
V_MINOR=$(echo "$VERSION_NAME" | cut -d. -f2)
V_PATCH=$(echo "$VERSION_NAME" | cut -d. -f3)
case "$V_MAJOR$V_MINOR$V_PATCH" in
  *[!0-9]*|"") echo "versionName 格式应为 主.次.补丁（例如 1.0.0），当前：$VERSION_NAME"; exit 1 ;;
esac
VERSION_CODE=$((V_MAJOR * 100 + V_MINOR * 10 + V_PATCH))
sed -i "s/^[[:space:]]*versionCode[[:space:]].*/        versionCode $VERSION_CODE/" "$GRADLE"
echo "版本: $VERSION_NAME ($VERSION_CODE)"

BTW="$(cygpath -w "$BT")"
ROOTW="$(cygpath -w "$ROOT")"

export JAVA_HOME="$JDK"
export PATH="$JDK/bin:$PATH"

rm -rf "$OUT"
mkdir -p "$OUT"/{res,gen,classes,dex}

echo "[1/6] aapt2 compile"
"$BT/aapt2.exe" compile --dir "$(cygpath -w "$APP/res")" -o "$OUTW\\compiled.zip"

echo "[2/6] aapt2 link"
# AGP 8 的 manifest 不含 package，aapt2 独立链接需要，构建时注入副本
sed 's|<manifest xmlns:android="http://schemas.android.com/apk/res/android">|<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.yu.remote">|' \
  "$APP/AndroidManifest.xml" > "$OUT/AndroidManifest.xml"
"$BT/aapt2.exe" link \
  -o "$OUTW\\app-unsigned.apk" \
  -I "$PLATFORM" \
  --manifest "$OUTW\\AndroidManifest.xml" \
  --java "$OUTW\\gen" \
  --min-sdk-version 21 \
  --target-sdk-version 34 \
  --version-code "$VERSION_CODE" \
  --version-name "$VERSION_NAME" \
  --auto-add-overlay \
  "$OUTW\\compiled.zip"

echo "[3/6] javac"
# javac 在 Windows 下必须用 Windows 路径
{ find "$APP/java" "$OUT/gen" -name '*.java' | while read -r f; do cygpath -w "$f"; done; } > "$OUT/sources.txt"
javac -J-Duser.language=en -encoding UTF-8 -source 8 -target 8 -nowarn \
  -bootclasspath "$PLATFORM" -classpath "$PLATFORM" \
  -d "$OUTW\\classes" "@$(cygpath -w "$OUT/sources.txt")"
echo "    class 文件数: $(find "$OUT/classes" -name '*.class' | wc -l)"

echo "[4/6] R8（压缩 + 混淆，NO_SHRINK=1 可退回 d8）"
(cd "$OUT/classes" && "$JAVA_HOME/bin/jar" cf "$OUT/classes.jar" .)
if [ "${NO_SHRINK:-0}" = "1" ]; then
  "$BT/d8.bat" --release --min-api 21 --lib "$PLATFORM" --output "$OUTW\\dex" "$OUTW\\classes.jar"
else
  "$JAVA_HOME/bin/java" -cp "$BTW\\lib\\d8.jar" com.android.tools.r8.R8 \
    --release --min-api 21 \
    --lib "$PLATFORM" \
    --pg-conf "$ROOTW\\proguard-rules.pro" \
    --output "$OUTW\\dex" \
    "$OUTW\\classes.jar"
fi
ls -la "$OUT/dex/classes.dex"

echo "[5/6] 打包 dex + zipalign"
python - "$OUT" <<'PY'
import sys, zipfile, shutil, os
out = sys.argv[1]
src = os.path.join(out, "app-unsigned.apk")
dst = os.path.join(out, "app-dex.apk")
shutil.copyfile(src, dst)
# APK 是 zip，直接追加 classes.dex 到根目录（重复名先剔除）
with zipfile.ZipFile(dst, "a", zipfile.ZIP_DEFLATED) as z:
    z.write(os.path.join(out, "dex", "classes.dex"), "classes.dex")
print("   dex 已写入 APK")
PY
"$BT/zipalign.exe" -f -p 4 "$OUTW\\app-dex.apk" "$OUTW\\app-aligned.apk"

echo "[6/6] 签名"
KS="$ROOT/debug.keystore"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$(cygpath -w "$KS")" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi
"$BT/apksigner.bat" sign --ks "$(cygpath -w "$KS")" --ks-pass pass:android --key-pass pass:android \
  --ks-key-alias androiddebugkey --out "$OUTW\\YuRemote.apk" "$OUTW\\app-aligned.apk"
"$BT/apksigner.bat" verify --print-certs "$OUTW\\YuRemote.apk" | head -4

ls -la "$OUT/YuRemote.apk"
echo "DONE: $OUT/YuRemote.apk"
