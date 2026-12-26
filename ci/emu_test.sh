set -x
P=com.mashok.vividcam
adb root; sleep 4; adb wait-for-device
adb install -r -g $(ls app/build/outputs/apk/full/debug/*arm64*.apk)
adb install -r -g $(ls app/build/outputs/apk/androidTest/full/debug/*.apk)
adb shell getprop ro.product.cpu.abilist; adb shell dumpsys SurfaceFlinger | grep GLES; adb logcat -c
timeout 1500 adb shell am instrument -w $P.test/androidx.test.runner.AndroidJUnitRunner | tee out/instrument.txt
adb pull /data/data/$P/files out/files
adb logcat -d > out/logcat.txt
grep -q "^OK" out/instrument.txt
