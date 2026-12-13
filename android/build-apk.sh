#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")"
SDK="/usr/lib/android-sdk"
PLATFORM="$SDK/platforms/android-23"
BUILD="$SDK/build-tools/29.0.3"

rm -rf build/apk gen
mkdir -p build/apk gen smali/io/alyp/mobile

"$BUILD/aapt" package -f -m \
  -J gen \
  -M app/src/main/AndroidManifest.xml \
  -S app/src/main/res \
  -I "$PLATFORM/android.jar"

LAYOUT=$(grep -n 'activity_main' gen/io/alyp/mobile/R.java | sed -n 's/.*=//p' | tr -d '; ' | head -n 1)
STATUS_BADGE=$(grep -n 'statusBadge' gen/io/alyp/mobile/R.java | sed -n 's/.*=//p' | tr -d '; ' | head -n 1)
STATUS_TITLE=$(grep -n 'statusTitle' gen/io/alyp/mobile/R.java | sed -n 's/.*=//p' | tr -d '; ' | head -n 1)
STATUS_DETAIL=$(grep -n 'statusDetail' gen/io/alyp/mobile/R.java | sed -n 's/.*=//p' | tr -d '; ' | head -n 1)

cat > smali/io/alyp/mobile/MainActivity.smali <<EOF
.class public Lio/alyp/mobile/MainActivity;
.super Landroid/app/Activity;
.source "MainActivity.java"

.method public constructor <init>()V
    .registers 1
    invoke-direct {p0}, Landroid/app/Activity;-><init>()V
    return-void
.end method

.method protected onCreate(Landroid/os/Bundle;)V
    .registers 5
    invoke-super {p0, p1}, Landroid/app/Activity;->onCreate(Landroid/os/Bundle;)V
    const v0, $LAYOUT
    invoke-virtual {p0, v0}, Landroid/app/Activity;->setContentView(I)V

    const v0, $STATUS_BADGE
    invoke-virtual {p0, v0}, Landroid/app/Activity;->findViewById(I)Landroid/view/View;
    move-result-object v1
    check-cast v1, Landroid/widget/TextView;
    const-string v2, "Ready"
    invoke-virtual {v1, v2}, Landroid/widget/TextView;->setText(Ljava/lang/CharSequence;)V

    const v0, $STATUS_TITLE
    invoke-virtual {p0, v0}, Landroid/app/Activity;->findViewById(I)Landroid/view/View;
    move-result-object v1
    check-cast v1, Landroid/widget/TextView;
    const-string v2, "Alyp Mobile"
    invoke-virtual {v1, v2}, Landroid/widget/TextView;->setText(Ljava/lang/CharSequence;)V

    const v0, $STATUS_DETAIL
    invoke-virtual {p0, v0}, Landroid/app/Activity;->findViewById(I)Landroid/view/View;
    move-result-object v1
    check-cast v1, Landroid/widget/TextView;
    const-string v2, "Dashboard is ready."
    invoke-virtual {v1, v2}, Landroid/widget/TextView;->setText(Ljava/lang/CharSequence;)V

    return-void
.end method
EOF

smali assemble -o build/apk/classes.dex smali

"$BUILD/aapt" package -f \
  -M app/src/main/AndroidManifest.xml \
  -S app/src/main/res \
  -I "$PLATFORM/android.jar" \
  -F build/apk/alyp-unsigned.apk

"$BUILD/aapt" add build/apk/alyp-unsigned.apk build/apk/classes.dex

if [ ! -f build/apk/alyp.keystore ]; then
  keytool -genkeypair -v \
    -keystore build/apk/alyp.keystore \
    -alias alyp \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass alyp123 -keypass alyp123 \
    -dname "CN=Alyp, OU=Mobile, O=Alyp, L=Unknown, S=Unknown, C=AZ" \
    >/dev/null 2>&1
fi

apksigner sign \
  --ks build/apk/alyp.keystore \
  --ks-key-alias alyp \
  --ks-pass pass:alyp123 \
  --key-pass pass:alyp123 \
  --out build/apk/Alyp.apk \
  build/apk/alyp-unsigned.apk

apksigner verify --verbose build/apk/Alyp.apk
printf 'APK: %s\n' "$(realpath build/apk/Alyp.apk)"
