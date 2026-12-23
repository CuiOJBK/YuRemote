#!/usr/bin/env bash
# 无 Gradle 构建 APK：aapt2 -> javac -> R8 -> 打包(lib/assets) -> zipalign -> apksigner
# 内置 GeckoView 内核（../geckoview），用于系统 WebView < 90 时承载网页控制台。
# 设置 NO_GECKO=1 可构建不含 GeckoView 的瘦包（退回 D8，不压缩混淆也照旧）。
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

# GeckoView 内核目录（AAR 解包产物）
GECKO="$ROOT/../geckoview"
GECKO_CLASSES="$GECKO/classes.jar"
GECKO_RES="$GECKO/extracted/res"
GECKO_ASSETS="$GECKO/extracted/assets"
GECKO_JNI="$GECKO/extracted/jni/arm64-v8a"
GECKO_PRO="$GECKO/proguard.txt"
WITH_GECKO="${NO_GECKO:-0}"
WITH_GECKO=$((1 - WITH_GECKO))
if [ "$WITH_GECKO" = "1" ]; then
  for f in "$GECKO_CLASSES" "$GECKO_ASSETS/omni.ja" "$GECKO_JNI/libxul.so"; do
    [ -f "$f" ] || { echo "缺少 GeckoView 产物：$f（先解包 AAR）"; exit 1; }
  done
fi
echo "GeckoView 内核: $([ "$WITH_GECKO" = "1" ] && echo 启用 || echo 关闭)"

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

# 新版 R8/D8（9.6.3）：build-tools 34 自带的 8.2.2 处理 GeckoView 的 Java 17 class 会内部 NPE
R8_JAR="$GECKO/r8-9.6.3.jar"
R8_CP="$BTW\\lib\\d8.jar"
if [ "$WITH_GECKO" = "1" ] && [ -f "$R8_JAR" ]; then
  R8_CP="$(cygpath -w "$R8_JAR")"
fi


export JAVA_HOME="$JDK"
export PATH="$JDK/bin:$PATH"

rm -rf "$OUT"
mkdir -p "$OUT"/{res,gen,classes,dex}

echo "[1/6] aapt2 compile"
"$BT/aapt2.exe" compile --dir "$(cygpath -w "$APP/res")" -o "$OUTW\\compiled.zip"
AAPT_EXTRA_ZIPS=()
AAPT_EXTRA_PKGS=""
if [ "$WITH_GECKO" = "1" ]; then
  mkdir -p "$OUT/gecko-res"
  "$BT/aapt2.exe" compile --dir "$(cygpath -w "$GECKO_RES")" -o "$OUTW\\gecko-compiled.zip"
  AAPT_EXTRA_ZIPS+=("$OUTW\\gecko-compiled.zip")
  # androidx 依赖（core/lifecycle/startup…）也带资源，和 Gradle 一样一并编进来并生成它们的 R
  axn=0
  while IFS= read -r d; do
    d="${d%$'\r'}"
    [ -z "$d" ] && continue
    axn=$((axn+1))
    "$BT/aapt2.exe" compile --dir "$(cygpath -w "$GECKO/androidx-deps/$d")" -o "$OUTW\\axres-$axn.zip"
    AAPT_EXTRA_ZIPS+=("$OUTW\\axres-$axn.zip")
  done < "$GECKO/androidx-deps/resdirs.txt"
  AAPT_EXTRA_PKGS="org.mozilla.geckoview,$(tr -d '\r\n' < "$GECKO/androidx-deps/packages.txt")"
fi

echo "[2/6] aapt2 link"
# AGP 8 的 manifest 不含 package，aapt2 独立链接需要，构建时注入副本
sed '0,/<manifest/s|<manifest|<manifest package="com.yu.remote"|' \
  "$APP/AndroidManifest.xml" > "$OUT/AndroidManifest.xml"
LINK_EXTRA=()
if [ "$WITH_GECKO" = "1" ]; then
  # 额外生成 org.mozilla.geckoview.R 与各 androidx 包的 R（它们内部类引用了自己的 R）
  # --extra-packages 只能单包名重复传，不能逗号拼接
  for pkg in org.mozilla.geckoview $(tr ',' ' ' < "$GECKO/androidx-deps/packages.txt"); do
    LINK_EXTRA+=(--extra-packages "$pkg")
  done
fi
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
  "${LINK_EXTRA[@]}" \
  "$OUTW\\compiled.zip" \
  "${AAPT_EXTRA_ZIPS[@]}"

echo "[3/6] javac"
# javac 在 Windows 下必须用 Windows 路径
{ find "$APP/java" "$OUT/gen" -name '*.java' | while read -r f; do cygpath -w "$f"; done; } > "$OUT/sources.txt"
JAVAC_CP="$PLATFORM"
if [ "$WITH_GECKO" = "1" ]; then
  JAVAC_CP="$PLATFORM;$(cygpath -w "$GECKO_CLASSES")"
fi
javac -J-Duser.language=en -encoding UTF-8 -source 8 -target 8 -nowarn \
  -bootclasspath "$PLATFORM" -classpath "$JAVAC_CP" \
  -d "$OUTW\\classes" "@$(cygpath -w "$OUT/sources.txt")"
echo "    class 文件数: $(find "$OUT/classes" -name '*.class' | wc -l)"

echo "[4/6] R8（我们的类做压缩混淆）+ d8（GeckoView 原样 dex）"
(cd "$OUT/classes" && "$JAVA_HOME/bin/jar" cf "$OUT/classes.jar" .)
if [ "${NO_SHRINK:-0}" = "1" ]; then
  "$BT/d8.bat" --release --min-api 21 --lib "$PLATFORM" --output "$OUTW\\dex" "$OUTW\\classes.jar"
else
  PG_CONF="$ROOTW\\proguard-rules.pro"
  R8_LIB_EXTRA=()
  if [ "$WITH_GECKO" = "1" ]; then
    # GeckoView 的 class 不能作为 R8 的 program 输入（会有内部 NPE），但必须以 --lib 提供：
    # 让 R8 认识 GeckoSession.ProgressDelegate 等接口，才能保留我们的 @Override 回调方法名，
    # 否则 R8 会把 onPageStop 之类当普通方法混淆掉，运行时 GeckoView 调不到。
    R8_LIB_EXTRA=(--lib "$(cygpath -w "$GECKO_CLASSES")")
  fi
  "$JAVA_HOME/bin/java" -cp "$R8_CP" com.android.tools.r8.R8 \
    --release --min-api 21 \
    --lib "$PLATFORM" \
    "${R8_LIB_EXTRA[@]}" \
    --pg-conf "$PG_CONF" \
    --output "$OUTW\\dex" \
    "$OUTW\\classes.jar"
fi
if [ "$WITH_GECKO" = "1" ]; then
  # GeckoView + 它运行时依赖的 androidx（lifecycle/startup/collection/core/kotlin-stdlib…）原样 dex
  rm -rf "$OUT/gecko-dex"; mkdir -p "$OUT/gecko-dex"
  GECKO_DEX_INPUTS=("$(cygpath -w "$GECKO_CLASSES")")
  while IFS= read -r j; do
    j="${j%$'\r'}"
    [ -n "$j" ] && GECKO_DEX_INPUTS+=("$(cygpath -w "$GECKO/androidx-deps/$j")")
  done < "$GECKO/androidx-deps/jars.txt"
  "$JAVA_HOME/bin/java" -cp "$R8_CP" com.android.tools.r8.D8 --release --min-api 26 --lib "$PLATFORM" --output "$OUTW\\gecko-dex" "${GECKO_DEX_INPUTS[@]}"
fi
ls -la "$OUT/dex"

echo "[5/6] 打包 dex + GeckoView(lib/assets) + zipalign"
python - "$OUT" "$WITH_GECKO" "$GECKO" <<'PY'
import sys, zipfile, shutil, os
out, with_gecko, gecko = sys.argv[1], sys.argv[2] == "1", sys.argv[3]
src = os.path.join(out, "app-unsigned.apk")
dst = os.path.join(out, "app-dex.apk")
shutil.copyfile(src, dst)
entries = []
dex = os.path.join(out, "dex")
for n in sorted(os.listdir(dex)):
    if n.endswith(".dex"):
        entries.append((os.path.join(dex, n), n))
if with_gecko:
    gdex = os.path.join(out, "gecko-dex")
    for n in sorted(os.listdir(gdex)):
        if n.endswith(".dex"):
            base = n.replace("classes", "").replace(".dex", "")
            idx = int(base) if base else 1
            entries.append((os.path.join(gdex, n), "classes%d.dex" % (idx + 1)))
with zipfile.ZipFile(dst, "a", zipfile.ZIP_DEFLATED) as z:
    for path, arc in entries:
        z.write(path, arc)
    if with_gecko:
        z.write(os.path.join(gecko, "extracted", "assets", "omni.ja"), "assets/omni.ja")
        jni = os.path.join(gecko, "extracted", "jni", "arm64-v8a")
        for n in sorted(os.listdir(jni)):
            if n.endswith(".so"):
                z.write(os.path.join(jni, n), "lib/arm64-v8a/" + n)
print("   dex:", [e[1] for e in entries], "gecko:", with_gecko)
PY
"$BT/zipalign.exe" -f -p 4 "$OUTW\\app-dex.apk" "$OUTW\\app-aligned.apk"

echo "[6/6] 签名"
# 正式发布签名：密钥库与口令在仓库之外（默认 ../keys/yuremote-release.properties，
# 可用环境变量 YUREMOTE_SIGN_PROP 指向别的 properties）。绝不回退到 debug 证书。
SIGN_PROP="${YUREMOTE_SIGN_PROP:-$ROOT/../keys/yuremote-release.properties}"
if [ ! -f "$SIGN_PROP" ]; then
  echo "缺少正式签名配置：$SIGN_PROP（需要 storeFile / storePassword / keyAlias / keyPassword）"
  echo "拒绝使用 debug 证书签发布包；密钥丢失将导致存量用户无法升级，请先备份。"
  exit 1
fi
prop() { sed -n "s/^[[:space:]]*$1[[:space:]]*=[[:space:]]*//p" "$SIGN_PROP" | tr -d '\r' | head -1; }
KS_PROP="$(prop storeFile)"
KS_TYPE="$(prop storeType)"; KS_TYPE="${KS_TYPE:-PKCS12}"
KS_ALIAS="$(prop keyAlias)"
export YUREMOTE_KS_PASS="$(prop storePassword)"
export YUREMOTE_KEY_PASS="$(prop keyPassword)"
if [ -z "$KS_PROP" ] || [ ! -f "$KS_PROP" ]; then
  echo "签名配置里的 storeFile 不存在：${KS_PROP:-<空>}"; exit 1
fi
if [ -z "$KS_ALIAS" ] || [ -z "$YUREMOTE_KS_PASS" ] || [ -z "$YUREMOTE_KEY_PASS" ]; then
  echo "签名配置不完整（keyAlias/storePassword/keyPassword）"; exit 1
fi
"$BT/apksigner.bat" sign --ks "$(cygpath -w "$KS_PROP")" --ks-type "$KS_TYPE" \
  --ks-pass env:YUREMOTE_KS_PASS --key-pass env:YUREMOTE_KEY_PASS \
  --ks-key-alias "$KS_ALIAS" --out "$OUTW\\YuRemote.apk" "$OUTW\\app-aligned.apk"
unset YUREMOTE_KS_PASS YUREMOTE_KEY_PASS
CERTS=$("$BT/apksigner.bat" verify --print-certs "$OUTW\\YuRemote.apk" 2>&1)
echo "$CERTS" | grep -E "Signer #1 certificate DN|SHA-256 digest" || echo "$CERTS" | head -6
if echo "$CERTS" | grep -q "CN=Android Debug"; then
  echo "错误：产物仍是 debug 证书签名，中止"; rm -f "$OUT/YuRemote.apk"; exit 1
fi
# 编译产物固定命名为「YUv2 Hub.apk」（先按 ASCII 名 YuRemote.apk 签名，再重命名，避免 bat 处理空格路径）
rm -f "$OUT/YUv2 Hub.apk"
mv "$OUT/YuRemote.apk" "$OUT/YUv2 Hub.apk"

ls -la "$OUT/YUv2 Hub.apk"
echo "DONE: $OUT/YUv2 Hub.apk"
