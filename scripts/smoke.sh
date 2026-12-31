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

tap Rana; sleep 10
[ "$(media jpg)" -ge 1 ]; alive
[ "$(adb shell ls /sdcard/DCIM/FhhmiCam | grep -c 'MP\.jpg')" -ge 1 ]
tap 'Open last capture'; sleep 5; shot album-photo
tap 'Putar Live'; sleep 20; shot live-viewer
tap BOUNCE; shot live-bounce
tap 'LONG EXPOSURE'; sleep 45; shot live-exposure
before=$(media jpg); tap Simpan; sleep 4
[ "$(media jpg)" -eq $((before + 1)) ]; alive
tap Selesai; sleep 2
tap Info; shot album-info
tap Album; shot album; tap Kamera; sleep 2
tap '\.5'; adb exec-out screencap -p > shots/wide.png; alive

tap SINEMATIK; tap VIDEO; tap DOKUMEN; sleep 4; shot document
before=$(media jpg); tap Rana; sleep 10
[ "$(media jpg)" -eq $((before + 1)) ]; alive

tap PRO; tap ISO; find_center 'ISO Auto'
adb shell input swipe $((cx + 200)) $((y2 - 20)) $((cx - 200)) $((y2 - 20)) 600
shot pro-mode; alive
if find_center 'ISO Auto' 2>/dev/null; then echo "ISO dial did not move" >&2; exit 1; fi

tap DOKUMEN; tap VIDEO; sleep 4
before=$(media jpg)
tap Rana; sleep 5; shot recording
tap 'Foto saat merekam'; sleep 3
tap Rana; sleep 6
[ "$(media mp4)" -ge 1 ]; [ "$(media jpg)" -eq $((before + 1)) ]; alive

tap SINEMATIK; sleep 4; shot cinema
videos=$(media mp4); tap Rana; sleep 5; tap Rana; sleep 6
[ "$(media mp4)" -eq $((videos + 1)) ]; alive

tap FOTO; tap POTRET; sleep 4; shot portrait; tap Percantik
before=$(media jpg); tap Rana; sleep 12
[ "$(media jpg)" -eq $((before + 1)) ]; alive

tap FOTO; tap Kontrol; tap 'Tilt-shift'; shot tilt-shift; tap 'Tilt-shift'; tap Kontrol
tap Kontrol; tap Glass; shot pro-theme; alive
tap Pro; tap Edit; tap Timer; tap Beres; tap Kontrol; shot pinned
find_center Timer; alive
tap Kontrol; tap Edit; tap Timer; tap Beres; tap Kontrol

tap Kontrol; tap Rasio; tap '16:9'; tap Gaya; tap 'Teal-Amber'; shot drawer; tap Kontrol
tap Kontrol; tap 'False color'; shot false-color; tap 'False color'; tap Kontrol
tap Kontrol; tap Setelan; shot settings; tap 'Tambah info waktu di foto'; tap Selesai; alive
before=$(media jpg)
tap Rana; sleep 10; shot watermark
[ "$(media jpg)" -eq $((before + 1)) ]; alive

tap Flip; sleep 4; shot front; tap Rana; sleep 10
[ "$(media jpg)" -eq $((before + 2)) ]; alive
tap Flip; sleep 4

tap JPG; sleep 3
if find_center RAW 2>/dev/null; then
  tap Rana; sleep 12
  [ "$(media dng)" -ge 1 ]; alive
else
  echo "RAW not offered by this emulator camera"
fi

before=$(media jpg)
tap POTRET; tap 'MALAM HARI'; sleep 3; shot night; tap Rana; sleep 30
[ "$(media jpg)" -eq $((before + 1)) ]; alive

tap TREN; sleep 3; shot trend; before=$(media jpg)
tap Rana; sleep 12
[ "$(media jpg)" -eq $((before + 1)) ]; alive
find_center 'Digicam 2000'; adb shell input swipe 1000 $cy 80 $cy 200; sleep 2; tap 'Photobooth 4x'; sleep 2; tap Rana; sleep 45; shot booth
[ "$(media jpg)" -eq $((before + 2)) ]; alive
before=$(($(media jpg) - 1))

tap LAINNYA; shot more; tap PERSEGI; sleep 3; shot square
tap LAINNYA; tap RUNTUN; sleep 3; tap Rana; sleep 40
[ "$(media jpg)" -eq $((before + 11)) ]; alive

tap LAINNYA; tap 'JEJAK CAHAYA'; sleep 3; adb shell input keyevent KEYCODE_VOLUME_DOWN; sleep 45
[ "$(media jpg)" -eq $((before + 12)) ]; alive

tap LAINNYA; tap 'SELANG WAKTU'; sleep 4
tap Rana; sleep 8; shot timelapse; tap Rana; sleep 6
[ "$(media mp4)" -ge 3 ]; alive
tap TREN; tap 'MALAM HARI'; tap POTRET; tap FOTO

adb shell input keyevent KEYCODE_HOME; sleep 3
adb shell am start -W -n $pkg/.MainActivity; shot resumed; alive

mkdir -p shots/media && adb pull /sdcard/DCIM/FhhmiCam shots/media
rm -f shots/media/FhhmiCam/*.dng
echo "Smoke test passed"
