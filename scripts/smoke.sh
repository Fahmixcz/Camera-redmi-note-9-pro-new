#!/usr/bin/env bash
set -euo pipefail
pkg=com.fhhmicam.app
mkdir -p shots

trap 'adb logcat -d > shots/logcat.txt; adb exec-out screencap -p > shots/last.png' EXIT

find_center() {
  local bounds
  for _ in 1 2 3 4 5; do
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 || true
    bounds=$(adb exec-out cat /sdcard/ui.xml | tr '>' '\n' | grep -E "(text|content-desc)=\"$1\"" |
      grep -oE 'bounds="\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]"' | head -1 || true)
    if [ -n "$bounds" ]; then
      read -r x1 y1 x2 y2 <<<"$(echo "$bounds" | grep -oE '[0-9]+' | tr '\n' ' ')"
      cx=$(((x1 + x2) / 2)) cy=$(((y1 + y2) / 2))
      return
    fi
    sleep 2
  done
  echo "Not on screen: $1" >&2
  return 1
}

tap() { find_center "$1" && adb shell input tap $cx $cy; }

shot() { sleep 3; adb exec-out screencap -p > "shots/$1.png"; }

alive() {
  adb shell pidof $pkg >/dev/null
  ! adb logcat -d -b crash | grep -q "$pkg"
}

media() { adb shell ls /sdcard/DCIM/FhhmiCam 2>/dev/null | grep -c "\.$1" || true; }

adb install -g "$1"
adb logcat -c
adb shell am start -W -n $pkg/.MainActivity
sleep 10
shot ios-default; alive
adb shell input tap 540 900; shot focus; alive

tap Shutter; sleep 8
[ "$(media jpg)" -ge 1 ]; alive

tap PRO; tap ISO; find_center 'ISO Auto'
adb shell input swipe $((cx + 200)) $((y2 - 20)) $((cx - 200)) $((y2 - 20)) 600
shot pro-mode; alive
if find_center 'ISO Auto' 2>/dev/null; then echo "ISO dial did not move" >&2; exit 1; fi

tap VIDEO; sleep 4
tap Shutter; sleep 6; shot recording
tap Shutter; sleep 6
[ "$(media mp4)" -ge 1 ]; alive

tap PHOTO; tap 'Pro \| iOS'; shot pro-theme; alive
tap 'Pro \| iOS'

tap More; tap '16:9'; tap 'Teal-Amber'; shot panel; tap More
tap Shutter; sleep 10
[ "$(media jpg)" -ge 2 ]; alive

tap Flip; sleep 4; shot front; tap Shutter; sleep 10
[ "$(media jpg)" -ge 3 ]; alive
tap Flip; sleep 4

tap JPG; sleep 3
if find_center RAW 2>/dev/null; then
  tap Shutter; sleep 12
  [ "$(media dng)" -ge 1 ]; alive
else
  echo "RAW not offered by this emulator camera"
fi

before=$(media jpg)
tap PRO; tap NIGHT; sleep 3; shot night; tap Shutter; sleep 30
[ "$(media jpg)" -eq $((before + 1)) ]; alive

tap SQUARE; sleep 3; shot square
tap BURST; sleep 3; tap Shutter; sleep 40
[ "$(media jpg)" -eq $((before + 11)) ]; alive

tap TRAILS; sleep 3; adb shell input keyevent KEYCODE_VOLUME_DOWN; sleep 45
[ "$(media jpg)" -eq $((before + 12)) ]; alive

tap BURST; tap SQUARE; tap PRO; tap VIDEO; tap TIME-LAPSE; sleep 4
tap Shutter; sleep 8; shot timelapse; tap Shutter; sleep 6
[ "$(media mp4)" -ge 2 ]; alive
tap VIDEO; tap PHOTO

adb shell input keyevent KEYCODE_HOME; sleep 3
adb shell am start -W -n $pkg/.MainActivity; shot resumed; alive

mkdir -p shots/media && adb pull /sdcard/DCIM/FhhmiCam shots/media
rm -f shots/media/FhhmiCam/*.dng
echo "Smoke test passed"
