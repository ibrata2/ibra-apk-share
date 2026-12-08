#!/bin/bash
# اختبار تلقائي على محاكي بحجم شاشة السيارة مع لقطات شاشة
set +e
PKG=com.ibraprogram.apkshare
mkdir -p shots
log(){ echo "== $*" | tee -a shots/log.txt; }

adb root; sleep 4; adb wait-for-device
adb shell wm size 1024x600
adb shell wm density 160
adb shell settings put system accelerometer_rotation 0
adb install -r -g app/build/outputs/apk/release/app-release.apk 2>&1 | tee -a shots/log.txt
adb shell appops set $PKG MANAGE_EXTERNAL_STORAGE allow

# ملفات تجريبية
adb shell mkdir -p /sdcard/Music /sdcard/Movies/Car /sdcard/Download
adb shell "dd if=/dev/zero of=/sdcard/Movies/Car/big_video.mp4 bs=1048576 count=250" 2>/dev/null
adb shell "for i in 1 2 3 4 5 6; do echo x > /sdcard/Music/song_\$i.mp3; done"
adb shell "echo x > /sdcard/Movies/Car/clip.mkv; echo x > /sdcard/Movies/Car/photo.jpg"
adb shell cp /data/app/$PKG*/base.apk /sdcard/Download/Ibra-APK-Share.apk
for i in $(seq 1 20); do adb shell sm list-volumes public | grep -q " mounted" && break; sleep 2; done
adb shell sm list-volumes all | tee -a shots/log.txt
adb shell ls /storage | tee -a shots/log.txt

N=0
shot(){ sleep ${2:-3}; N=$((N+1)); f=$(printf "shots/%02d_%s.png" $N "$1"); adb exec-out screencap -p > "$f"; log "shot $f"; }

# يضغط على عنصر حسب النص أو الوصف
tap(){
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  adb pull /sdcard/ui.xml /tmp/ui.xml >/dev/null 2>&1
  xy=$(python3 - "$1" "${2:-tap}" <<'PY'
import re,sys
t=sys.argv[1]; s=open('/tmp/ui.xml',encoding='utf-8').read()
for m in re.finditer(r'<node [^>]*>', s):
    n=m.group(0)
    tx=re.search(r' text="([^"]*)"',n).group(1); cd=re.search(r'content-desc="([^"]*)"',n).group(1)
    if tx==t or cd==t or (len(t)>3 and t in tx):
        b=re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',n).groups()
        x1,y1,x2,y2=map(int,b); print((x1+x2)//2,(y1+y2)//2); break
PY
)
  if [ -z "$xy" ]; then log "NOT FOUND: $1"; return 1; fi
  log "tap $1 @ $xy"
  if [ "$2" = "long" ]; then adb shell input swipe $xy $xy 1200; else adb shell input tap $xy; fi
  return 0
}

adb logcat -c
adb shell am start -n $PKG/.MainActivity
shot apps 7
tap "مدير الملفات"; shot files_root 4
tap "ذاكرة الجهاز"; shot internal
tap "Movies"; sleep 2; tap "Car"; shot car_folder
tap "big_video.mp4" long; shot selected 2
tap "photo.jpg"; shot selected_two 2
tap "نسخ"; shot clipboard 2
tap "الرئيسية"; sleep 2
tap "ذاكرة الجهاز"; sleep 2; tap "Download"; shot download_paste_bar
tap "لصق هنا"; shot copy_progress 0.4
shot copy_done 12
tap "big_video.mp4" long; sleep 1; tap "تسمية"; shot rename_dialog 2
adb shell input keyevent KEYCODE_BACK; sleep 1; adb shell input keyevent KEYCODE_BACK

# الكارت / الفلاش (يحتاج إذن أندرويد)
tap "الرئيسية"; sleep 2
if tap "كارت الذاكرة" || tap "فلاش USB"; then
  shot volume_root
  tap "مجلد جديد"; shot saf_dialog 2
  tap "متابعة"; shot saf_system 3
  tap "ALLOW" || tap "Allow" || tap "السماح"; sleep 3
  shot after_allow 2
  # مجلد جديد بعد الإذن
  tap "مجلد جديد"; sleep 2; tap "تم"; shot sd_new_folder 3
  # لصق الملفات المنسوخة على الكارت
  tap "big_video.mp4" || true
  tap "الرئيسية"; sleep 2; tap "ذاكرة الجهاز"; sleep 2; tap "Music"; sleep 2
  tap "song_1.mp3" long; tap "الكل"; tap "نقل"; sleep 1
  tap "الرئيسية"; sleep 2; tap "كارت الذاكرة" || tap "فلاش USB"; sleep 2
  tap "لصق هنا"; shot sd_paste 6
  adb shell ls -la /storage/*/ | tee -a shots/log.txt
fi

tap "التطبيقات"; shot back_to_apps 3
adb logcat -d -s IbraStorage > shots/storage_log.txt
adb logcat -d -b crash > shots/crash.txt
adb logcat -d | grep -E "AndroidRuntime|$PKG|FATAL" | tail -200 > shots/logcat.txt
log "done"
