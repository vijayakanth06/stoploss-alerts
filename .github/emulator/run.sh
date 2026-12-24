#!/bin/bash
# Runs inside the emulator job: installs the latest APK and drives the app like a person would.
set -x
mkdir -p shots
adb install -r apk/StopLoss-*.apk 2>&1 | tee shots/install.txt
adb shell pm grant com.stoploss.app android.permission.POST_NOTIFICATIONS || true
adb logcat -c
python3 .github/emulator/smoke.py
adb logcat -d > /tmp/logcat-full.txt
grep -iE "stoploss|AndroidRuntime|FATAL|ActivityManager.*com.stoploss" /tmp/logcat-full.txt | tail -400 > shots/logcat.txt
adb shell dumpsys notification --noredact | grep -A3 -iE "pkg=com.stoploss.app|android.title|android.text" | head -120 > shots/notifications.txt
adb shell dumpsys activity services com.stoploss.app | head -40 > shots/services.txt
adb shell dumpsys alarm | grep -A4 -i "com.stoploss.app" | head -60 > shots/alarms.txt
exit 0
