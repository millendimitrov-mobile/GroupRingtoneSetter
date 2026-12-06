#!/usr/bin/env bash
# Run only on a fresh, disposable Android API 35+ emulator.
set -Eeuo pipefail
locale="${1:-es-ES}"
case "$locale" in es-ES|it-IT|pl-PL) ;; *) echo "Unsupported locale"; exit 2;; esac
short="${locale%%-*}"
pkg=com.milen.grounpringtonesetter
out=promo/videos
diag=promo/diagnostics
remote=/sdcard/promo-recording.mp4
mkdir -p "$out" "$diag"
test_pid=
record_pid=
cleanup() {
  set +e
  adb shell run-as "$pkg" touch files/promo-stop >/dev/null 2>&1
  if [[ -n "$record_pid" ]]; then
    adb shell 'pkill -INT screenrecord' >/dev/null 2>&1
    wait "$record_pid" 2>/dev/null
  fi
  adb exec-out screencap -p > "$diag/final-$short.png"
  adb shell uiautomator dump /sdcard/promo-ui.xml >/dev/null 2>&1
  adb pull /sdcard/promo-ui.xml "$diag/ui-$short.xml" >/dev/null 2>&1
  adb logcat -d -t 3000 > "$diag/logcat-$short.txt"
  if [[ -n "$test_pid" ]]; then kill "$test_pid" 2>/dev/null; fi
}
trap cleanup EXIT
adb shell wm size 720x1280
adb shell wm density 280
adb shell settings put system show_touches 1
adb shell settings put system font_scale 1.0
adb shell cmd uimode night no
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell cmd locale set-app-locales "$pkg" --user 0 --locales "$locale"
adb shell cmd locale get-app-locales "$pkg" --user 0
# Localize external picker packages where present; app language is verified by instrumentation.
for p in com.android.soundpicker com.android.documentsui com.android.settings; do
  if adb shell pm path "$p" | grep -q '^package:'; then
    adb shell cmd locale set-app-locales "$p" --user 0 --locales "$locale" || true
  fi
done
adb shell rm -f "$remote"
adb shell am instrument -w -r -e class "$pkg.ui.PromoRecordingTest" -e promoLocale "$locale" "$pkg.test/$pkg.ui.PromoRecordingRunner" > "$diag/instrumentation-$short.txt" 2>&1 &
test_pid=$!
await_marker() {
  local marker="$1" limit="$2"
  for ((i=0;i<limit;i++)); do
    if adb shell run-as "$pkg" test -f "files/$marker" 2>/dev/null; then return 0; fi
    if ! kill -0 "$test_pid" 2>/dev/null; then
      cat "$diag/instrumentation-$short.txt"
      return 1
    fi
    sleep 1
  done
  echo "Timed out waiting for $marker"; cat "$diag/instrumentation-$short.txt"; return 1
}
await_marker promo-ready 90
adb shell run-as "$pkg" cat files/promo-fixtures.txt | tee "$diag/fixtures-$short.txt"
adb exec-out screencap -p > "$diag/initial-$short.png"
adb shell screenrecord --size 720x1280 --bit-rate 8000000 --time-limit 180 --verbose "$remote" > "$diag/screenrecord-$short.txt" 2>&1 &
record_pid=$!
sleep 2
adb shell run-as "$pkg" touch files/promo-record
await_marker promo-done 155
# Keep the verified final group visible while the recorder is still active.
kill -0 "$record_pid"
sleep 4
adb exec-out screencap -p > "$diag/completed-$short.png"
adb shell 'pkill -INT screenrecord'
wait "$record_pid" || true
record_pid=
adb shell run-as "$pkg" touch files/promo-stop
wait "$test_pid"
test_pid=
cat "$diag/instrumentation-$short.txt"
grep -Eq 'OK \(1 test\)' "$diag/instrumentation-$short.txt"
adb pull "$remote" "$diag/raw-$short.mp4"
# Real screen capture only. Add a five-second still of the verified final UI.
# Normalize variable-frame-rate capture to 30 fps (repeated frames, not synthetic motion).
# Explicit video-only mapping removes audio and Android screenrecord metadata tracks.
ffmpeg -y -v error -i "$diag/raw-$short.mp4" -loop 1 -framerate 30 -t 5 -i "$diag/completed-$short.png" -filter_complex '[0:v]fps=30,setsar=1,format=yuv420p[a];[1:v]scale=720:1280,fps=30,setsar=1,format=yuv420p[b];[a][b]concat=n=2:v=1:a=0[v]' -map '[v]' -an -sn -dn -c:v libx264 -preset fast -crf 18 -movflags +faststart "$out/group_ringtone_setter_$short.mp4"
test -z "$(ffprobe -v error -select_streams a -show_entries stream=index -of csv=p=0 "$out/group_ringtone_setter_$short.mp4")"
ffprobe -v error -show_format -show_streams "$out/group_ringtone_setter_$short.mp4" > "$diag/video-$short.txt"
ffmpeg -v error -i "$out/group_ringtone_setter_$short.mp4" -f null -
ffmpeg -y -v error -i "$out/group_ringtone_setter_$short.mp4" -vf 'fps=1/5,scale=216:-1,tile=4x6' -frames:v 1 "$diag/contact-sheet-$short.jpg"
