#!/usr/bin/env bash
# Runs each AppFlowTest method in its own instrumentation process.
# Why: every test builds a fresh Hilt graph, but a DataStore for settings.json from the previous test is still alive in the
# same process ("multiple DataStores active for the same file"). Use ANDROID_SERIAL to pick a device and
# -PqaSuffix=.qa (second arg) to match the installed applicationId suffix.
set -euo pipefail
SUFFIX="${1:-}"
./gradlew ${SUFFIX:+-PqaSuffix=$SUFFIX} :app:assembleDebug :app:assembleDebugAndroidTest -q
APP="com.borovas.animadroid$SUFFIX"
adb install -r app/build/outputs/apk/debug/app-debug.apk >/dev/null
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk >/dev/null
rc=0
OUT=$(mktemp); trap 'rm -f "$OUT"' EXIT
# Every non-@Ignore'd @Test in AppFlowTest, so new tests are picked up automatically.
TESTS=$(awk '/Ignore/ {ign=1} /@Test fun / {if (!ign) {sub(/.*@Test fun /, ""); sub(/\(.*/, ""); print}; ign=0}' app/src/androidTest/kotlin/com/borovas/animadroid/AppFlowTest.kt)
for t in $TESTS; do
  echo "== $t"
  timeout 120 adb shell am instrument -w -e class "com.borovas.animadroid.AppFlowTest#$t" "$APP.test/com.borovas.animadroid.HiltTestRunner" >"$OUT" 2>&1 </dev/null || true
  # `am instrument` exits 0 even when tests fail or the process crashes; only "OK (n tests)" means success.
  if grep -q '^OK (' "$OUT"; then echo "PASS"; else cat "$OUT"; echo "FAIL $t"; rc=1; fi
  adb shell am force-stop "$APP.test"; adb shell am force-stop "$APP"
done
exit $rc
