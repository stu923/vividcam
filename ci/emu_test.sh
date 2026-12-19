#!/bin/bash
# Real end-to-end test on an Android emulator: open the app, share links into it, download, check the files.
set +e
mkdir -p out
shot() { adb exec-out screencap -p > "out/$1.png"; }
adb install -r MyDM-x86_64.apk
adb shell am start -n com.mashok.mydm/.MainActivity
python3 ci/ui.py wait 300 "Engine ready" "Engine up to date" "update failed" "failed to start" | tee out/engine.txt
sleep 5; python3 ci/ui.py wait 180 "Engine up to date" "update failed" "failed to start" | tee -a out/engine.txt
shot 0_start
i=0
for url in $TEST_URLS; do
  i=$((i+1))
  echo "=== $url" | tee -a out/result.txt
  adb shell am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT "$url" -n com.mashok.mydm/.MainActivity
  python3 ci/ui.py wait 240 "tap a quality" "Could not get" | tee -a out/result.txt
  shot "${i}_a_formats"; python3 ci/ui.py texts >> out/result.txt
  if python3 ci/ui.py tap_lowest | tee -a out/result.txt; then
    python3 ci/ui.py wait 420 "Saved to" "Remove" | tee -a out/result.txt
    shot "${i}_b_downloaded"; python3 ci/ui.py texts >> out/result.txt
  fi
done
echo "=== quick background share" | tee -a out/result.txt
adb shell input keyevent KEYCODE_HOME
adb shell am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT "https://test-videos.co.uk/vids/bigbuckbunny/mp4/h264/720/Big_Buck_Bunny_720_10s_1MB.mp4" -n com.mashok.mydm/.QuickActivity
sleep 45
adb shell dumpsys notification --noredact | grep -E "android.title|android.text" | tee -a out/result.txt
shot quick_home
echo "=== tiktok probe from this server" >> out/result.txt
curl -s -m 30 "https://www.tikwm.com/api/?hd=1&url=https://www.tiktok.com/@tiktok/video/7106594312292453675" | cut -c1-300 >> out/result.txt
echo "=== files" >> out/result.txt
adb shell ls -la /sdcard/Movies/MyDM >> out/result.txt 2>&1
adb shell "cd /sdcard/Movies/MyDM && for f in *; do echo \"$f\"; done" >> out/result.txt 2>&1
adb logcat -d -s AndroidRuntime:E "*:F" | tail -150 > out/logcat.txt
cd out && zip -q ../test-results.zip * ; exit 0
