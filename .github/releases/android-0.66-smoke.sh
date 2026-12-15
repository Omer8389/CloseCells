#!/usr/bin/env bash
set -euo pipefail

apk="${1:?Pass the signed APK to test}"
package=com.closecells.app.directcontacttest
ui="$RUNNER_TEMP/closecells-ui.xml"
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 26
adb install -g "$apk"
adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER \
    -n "$package/com.closecells.app.MainActivity" | tr -d '\r' | tee "$RUNNER_TEMP/closecells-launch.txt"
grep -Fx 'Status: ok' "$RUNNER_TEMP/closecells-launch.txt"

read_ui() {
    adb shell uiautomator dump /sdcard/closecells-ui.xml >/dev/null
    adb pull /sdcard/closecells-ui.xml "$ui" >/dev/null
}

tap_label() {
    read_ui
    local point x y
    point=$(python3 - "$ui" "$1" <<'PY'
import re
import sys
import xml.etree.ElementTree as ET

def normalize(label):
    return (label or '').casefold().replace('\u0307', '').replace('ı', 'i')

for node in ET.parse(sys.argv[1]).iter('node'):
    if normalize(sys.argv[2]) in (normalize(node.get('text')), normalize(node.get('content-desc'))):
        left, top, right, bottom = map(int, re.findall(r'\d+', node.get('bounds')))
        if right > left and bottom > top:
            print((left + right) // 2, (top + bottom) // 2)
            break
else:
    sys.exit(1)
PY
) || return 1
    read -r x y <<< "$point"
    adb shell input tap "$x" "$y"
}

tap_label 'Daha sonra' || true
tap_label 'İzin ver' || true
tap_label 'İndirme barkodu' || {
    cat "$ui"
    timeout 5 adb logcat -d -t 100 || true
    exit 1
}
read_ui
grep -q 'CloseCells GitHub indirme QR kodu' "$ui"
grep -iq 'GitHub’da aç' "$ui"
echo 'Verified the download QR dialog on Android API 26.'
adb exec-out screencap -p > "$RUNNER_TEMP/closecells-qr.png"
java -cp "$RUNNER_TEMP/zxing-core.jar" .github/releases/ReadDownloadQr.java "$RUNNER_TEMP/closecells-qr.png" |
    grep -Fx "https://github.com/$GITHUB_REPOSITORY/releases/latest/download/CloseCells.apk"
echo 'Decoded the APK download URL from the app on Android API 26.'
