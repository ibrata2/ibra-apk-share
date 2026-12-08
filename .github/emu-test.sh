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
# فلاش وهمي بنفس مسار شاشات السيارة الصينية
adb shell setenforce 0
U=/mnt/usb_storage/USB_DISK0/udisk0
adb shell mkdir -p $U
adb shell mount -t tmpfs -o mode=0777,size=600m tmpfs $U
adb shell chmod 755 /mnt/usb_storage /mnt/usb_storage/USB_DISK0
adb shell "mkdir -p $U/Songs $U/Videos && echo x > $U/Songs/old_song.mp3 && chmod -R 777 $U"
adb shell ls -laR /mnt/usb_storage | tee -a shots/log.txt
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
if tap "فلاش USB" || tap "كارت الذاكرة"; then
  shot usb_root
  tap "udisk0"; shot usb_inside
  tap "مجلد جديد"; sleep 2; tap "تم"; shot usb_new_folder 3
  # نقل الأغاني من الذاكرة إلى الفلاش
  tap "الرئيسية"; sleep 2; tap "ذاكرة الجهاز"; sleep 2; tap "Music"; sleep 2
  tap "song_1.mp3" long; tap "الكل"; shot music_all 2
  tap "نقل"; sleep 1
  tap "الرئيسية"; sleep 2; tap "فلاش USB"; sleep 2; tap "udisk0"; sleep 2; tap "Songs"; sleep 2
  shot usb_paste_bar 1
  tap "لصق هنا"; shot usb_after_move 6
  # نسخ الفيديو الكبير للفلاش
  tap "الرئيسية"; sleep 2; tap "ذاكرة الجهاز"; sleep 2; tap "Movies"; sleep 2; tap "Car"; sleep 2
  tap "big_video.mp4" long; tap "نسخ"; sleep 1
  tap "الرئيسية"; sleep 2; tap "فلاش USB"; sleep 2; tap "udisk0"; sleep 2; tap "Videos"; sleep 2
  tap "لصق هنا"; shot usb_video_progress 0.5
  shot usb_video_done 12
  # حذف من الفلاش
  tap "big_video.mp4" long; tap "حذف"; shot delete_confirm 2
  tap "حذف"; shot after_delete 4
  adb shell ls -laR /mnt/usb_storage | tee -a shots/log.txt
  echo "--- internal Music after move:" | tee -a shots/log.txt
  adb shell ls -la /sdcard/Music | tee -a shots/log.txt
fi

# ===================== النقل =====================
textof(){
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  adb pull /sdcard/ui.xml /tmp/ui.xml >/dev/null 2>&1
  python3 - "$1" <<'PY'
import re,sys
s=open('/tmp/ui.xml',encoding='utf-8').read()
for n in re.findall(r'<node [^>]*>', s):
    if 'resource-id="'+sys.argv[1]+'"' in n:
        print(re.search(r' text="([^"]*)"',n).group(1)); break
PY
}
tap "نقل الملفات"; shot transfer_tab 3
tap "تشغيل الاستقبال"; shot wifi_on 4
PIN=$(textof com.ibraprogram.apkshare:id/pinText); ADDR=$(textof com.ibraprogram.apkshare:id/addrText)
log "server addr=$ADDR pin=$PIN"
PORT=${ADDR##*:}; [ -z "$PORT" ] && PORT=8080
adb forward tcp:18080 tcp:$PORT
B=http://127.0.0.1:18080
{
  echo "--- hello"; curl -sS -m 10 $B/api/hello; echo
  echo "--- wrong pin"; curl -sS -m 10 "$B/api/info?pin=0000"; echo
  echo "--- info"; curl -sS -m 10 "$B/api/info?pin=$PIN"; echo
  echo "--- list"; curl -sS -m 10 "$B/api/list?pin=$PIN&path=/storage/emulated/0/Download" | head -c 600; echo
  head -c 5000000 /dev/urandom > /tmp/up.bin
  echo "--- upload"; curl -sS -m 60 -T /tmp/up.bin "$B/api/up?pin=$PIN&name=from_iphone.mov"; echo
  echo "--- download back"; curl -sS -m 60 -o /tmp/back.bin "$B/api/dl?pin=$PIN&path=/storage/emulated/0/Download/Ibra%20APK%20Share/Received/from_iphone.mov" -w "%{http_code} %{size_download}\n"; cmp /tmp/up.bin /tmp/back.bin && echo "ROUNDTRIP SAME"
  echo "--- apps"; curl -sS -m 20 "$B/api/apps?pin=$PIN" | head -c 400; echo
  echo "--- apk"; curl -sS -m 60 -o /tmp/a.apk "$B/api/apk?pin=$PIN&pkg=com.ibraprogram.apkshare" -w "%{http_code} %{size_download}\n"; unzip -l /tmp/a.apk | tail -1
  echo "--- page"; curl -sS -m 10 $B/ | head -c 200; echo
} 2>&1 | tee -a shots/log.txt
# صفحة المتصفح كما يشوفها الآيفون
for C in google-chrome chromium chromium-browser; do command -v $C >/dev/null && CH=$C && break; done
if [ -n "$CH" ]; then
  $CH --headless=new --disable-gpu --no-sandbox --hide-scrollbars --window-size=390,844 --force-device-scale-factor=2 --virtual-time-budget=6000 --screenshot=shots/web_files.png "$B/#pin=$PIN" 2>/dev/null
  log "web screenshot via $CH"
fi
adb shell input tap 10 300; shot wifi_after_transfer 2

# ===================== السحابة =====================
# 1) استلام: الرانر يرفع ملف برمز، والتطبيق يستلمه
CODE=$(( RANDOM % 900000 + 100000 )); BIN=ibrashare$CODE
head -c 2000000 /dev/urandom > /tmp/cloud.bin
curl -sS -m 60 -X POST --data-binary @/tmp/cloud.bin -o /dev/null -w "cloud up %{http_code}\n" "https://filebin.net/$BIN/song_from_iphone.mp3" | tee -a shots/log.txt
EXP=$(( ($(date +%s) + 1200) * 1000 ))
echo "{\"v\":1,\"expires\":$EXP,\"once\":true,\"from\":\"iPhone\",\"names\":[\"song_from_iphone.mp3\"]}" > /tmp/meta.json
curl -sS -m 60 -X POST --data-binary @/tmp/meta.json -o /dev/null -w "meta up %{http_code}\n" "https://filebin.net/$BIN/ibra-meta.json" | tee -a shots/log.txt
tap "استلام برمز"; sleep 2; adb shell input text $CODE; shot code_entry 1
tap "بحث"; shot code_found 6
tap "تنزيل"; shot code_downloaded 10
adb shell ls -la "/sdcard/Download/Ibra\ APK\ Share/Received/" | tee -a shots/log.txt
curl -sS -m 30 -H "Accept: application/json" -o /dev/null -w "bin after once-download: %{http_code}\n" https://filebin.net/$BIN | tee -a shots/log.txt
tap "فتح المجلد"; shot received_folder 4
adb shell input keyevent KEYCODE_BACK; sleep 2

# 2) إرسال: التطبيق يرفع والرانر يتحقق
tap "إرسال ملفات"; sleep 3
tap "ذاكرة الجهاز"; sleep 2; tap "Download"; sleep 2
tap "photo.jpg"; shot pick_mode 2
tap "إرسال"; shot send_options 2
tap "رفع"; shot send_code 10
SENT=$(adb shell uiautomator dump /sdcard/ui.xml >/dev/null; adb shell cat /sdcard/ui.xml | grep -oE 'text="[0-9]{3} [0-9]{3}"' | head -1 | grep -oE '[0-9]{3} [0-9]{3}' | tr -d ' ')
log "app sent code=$SENT"
curl -sS -m 30 -H "Accept: application/json" "https://filebin.net/ibrashare$SENT" | python3 -c "import sys,json;j=json.load(sys.stdin);print('BIN FILES',[ (f['filename'],f['bytes']) for f in j['files']])" 2>&1 | tee -a shots/log.txt
curl -sSL -m 30 -A "curl/8" "https://filebin.net/ibrashare$SENT/ibra-meta.json" | tee -a shots/log.txt; echo
tap "تم"; shot active_codes 2
tap "حذف"; sleep 5
curl -sS -m 30 -H "Accept: application/json" -o /dev/null -w "after app delete: %{http_code}\n" "https://filebin.net/ibrashare$SENT" | tee -a shots/log.txt
tap "إيقاف"; sleep 1

tap "التطبيقات"; shot back_to_apps 3
adb logcat -d -s IbraStorage > shots/storage_log.txt
adb logcat -d -b crash > shots/crash.txt
adb logcat -d | grep -E "AndroidRuntime|$PKG|FATAL" | tail -200 > shots/logcat.txt
log "done"
