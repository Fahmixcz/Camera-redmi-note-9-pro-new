#!/usr/bin/env bash
set -euo pipefail
pkg=com.luminacam.app
mkdir -p shots

trap 'adb logcat -d > shots/logcat.txt; adb exec-out screencap -p > shots/last.png' EXIT

tap() {
  local bounds
  for _ in 1 2 3 4 5; do
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 || true
    bounds=$(adb exec-out cat /sdcard/ui.xml | tr '>' '\n' | grep -E "(text|content-desc)=\"$1\"" |
      grep -oE 'bounds="\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]"' | head -1 || true)
    if [ -n "$bounds" ]; then
      read -r x1 y1 x2 y2 <<<"$(echo "$bounds" | grep -oE '[0-9]+' | tr '\n' ' ')"
      adb shell input tap $(((x1 + x2) / 2)) $(((y1 + y2) / 2))
      return
    fi
    sleep 2
  done
  echo "Not on screen: $1" >&2
  return 1
}

shot() { sleep 3; adb exec-out screencap -p > "shots/$1.png"; }

alive() {
  adb shell pidof $pkg >/dev/null
  ! adb logcat -d -b crash | grep -q "$pkg"
}

media() { adb shell ls /sdcard/DCIM/LuminaCam 2>/dev/null | grep -c "\.$1" || true; }

adb install -g "$1"
adb logcat -c
adb shell am start -W -n $pkg/.MainActivity
sleep 10
shot pro-theme; alive

tap Shutter; sleep 8
[ "$(media jpg)" -ge 1 ]; alive

tap PRO; shot pro-mode; alive

tap VIDEO; sleep 4
tap Shutter; sleep 6; shot recording
tap Shutter; sleep 6
[ "$(media mp4)" -ge 1 ]; alive

tap PHOTO; tap 'Pro \| iOS'; shot ios-theme; alive

adb shell input keyevent KEYCODE_HOME; sleep 3
adb shell am start -W -n $pkg/.MainActivity; shot resumed; alive

mkdir -p shots/media && adb pull /sdcard/DCIM/LuminaCam shots/media
echo "Smoke test passed"
