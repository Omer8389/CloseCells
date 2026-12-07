#!/usr/bin/env bash
set -euo pipefail

apk="${1:?Pass the signed APK to test}"
package=com.closecells.app.directcontacttest
adb shell input keyevent 82
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 26
adb install -g "$apk"
adb shell am start -W -n "$package/com.closecells.app.MainActivity"

read_ui() {
    adb shell uiautomator dump /sdcard/closecells-ui.xml >/dev/null
    adb pull /sdcard/closecells-ui.xml "$RUNNER_TEMP/closecells-ui.xml" >/dev/null
}

tap_label() {
    read_ui
    local point
    point=$(python3 - "$RUNNER_TEMP/closecells-ui.xml" "$1" <<'PY'
import re
import sys
import xml.etree.ElementTree as ET

def normalize(label):
    return (label or '').casefold().replace('\u0307', '').replace('ı', 'i')

for node in ET.parse(sys.argv[1]).iter('node'):
    if normalize(sys.argv[2]) in (normalize(node.get('text')), normalize(node.get('content-desc'))):
        left, top, right, bottom = map(int, re.findall(r'\d+', node.get('bounds')))
        print((left + right) // 2, (top + bottom) // 2)
        break
else:
    sys.exit(f'Label missing: {sys.argv[2]}')
PY
)
    read -r x y <<< "$point"
    adb shell input tap "$x" "$y"
}

tap_label 'Daha sonra'
tap_label 'İzin ver'
tap_label 'İndirme barkodu'
read_ui
grep -q 'CloseCells GitHub indirme QR kodu' "$RUNNER_TEMP/closecells-ui.xml"
grep -iq 'GitHub’da aç' "$RUNNER_TEMP/closecells-ui.xml"
echo 'Verified the download QR dialog on Android API 26.'
