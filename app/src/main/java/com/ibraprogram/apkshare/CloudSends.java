package com.ibraprogram.apkshare;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** الرموز المرسلة من هذا الجهاز، وحذفها تلقائياً عند انتهاء مدتها. */
public class CloudSends extends BroadcastReceiver {

    public static class Send {
        public String code;
        public long expires;
        public boolean once;
        public String names;
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("ibra_cloud", Context.MODE_PRIVATE);
    }

    public static synchronized List<Send> list(Context c) {
        List<Send> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefs(c).getString("sends", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Send s = new Send();
                s.code = o.getString("code");
                s.expires = o.getLong("expires");
                s.once = o.optBoolean("once");
                s.names = o.optString("names");
                out.add(s);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static synchronized void save(Context c, List<Send> list) {
        JSONArray a = new JSONArray();
        try {
            for (Send s : list) {
                JSONObject o = new JSONObject();
                o.put("code", s.code);
                o.put("expires", s.expires);
                o.put("once", s.once);
                o.put("names", s.names);
                a.put(o);
            }
        } catch (Exception ignored) {
        }
        prefs(c).edit().putString("sends", a.toString()).apply();
    }

    public static void add(Context c, Send s) {
        List<Send> l = list(c);
        l.add(0, s);
        save(c, l);
        schedule(c);
    }

    public static void remove(Context c, String code) {
        List<Send> l = list(c);
        for (int i = l.size() - 1; i >= 0; i--) if (l.get(i).code.equals(code)) l.remove(i);
        save(c, l);
    }

    /** يحذف المنتهية من السحابة (في الخلفية). */
    public static void cleanup(final Context ctx) {
        final Context c = ctx.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                long now = System.currentTimeMillis();
                for (Send s : list(c)) {
                    if (s.expires <= now) {
                        try {
                            CloudClient.delete(s.code);
                            remove(c, s.code);
                        } catch (Exception ignored) {
                            // لا إنترنت: نحاول لاحقاً
                        }
                    }
                }
                schedule(c);
            }
        }).start();
    }

    /** منبه عند أقرب وقت انتهاء. */
    public static void schedule(Context c) {
        long next = Long.MAX_VALUE;
        for (Send s : list(c)) next = Math.min(next, s.expires);
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        int flags = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        PendingIntent pi = PendingIntent.getBroadcast(c, 9, new Intent(c, CloudSends.class), flags | PendingIntent.FLAG_UPDATE_CURRENT);
        if (next == Long.MAX_VALUE) {
            am.cancel(pi);
            return;
        }
        long at = Math.max(next, System.currentTimeMillis() + 15000);
        try {
            if (Build.VERSION.SDK_INT >= 23) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            else am.set(AlarmManager.RTC_WAKEUP, at, pi);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        final PendingResult pr = goAsync();
        final Context c = context.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                long now = System.currentTimeMillis();
                for (Send s : list(c)) {
                    if (s.expires <= now) {
                        try {
                            CloudClient.delete(s.code);
                            remove(c, s.code);
                        } catch (Exception ignored) {
                        }
                    }
                }
                // إذا بقي شيء لم يُحذف (بدون إنترنت) نعيد المحاولة بعد دقيقتين
                List<Send> left = list(c);
                boolean pendingExpired = false;
                for (Send s : left) if (s.expires <= now) pendingExpired = true;
                if (pendingExpired) {
                    AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
                    int flags = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
                    PendingIntent pi = PendingIntent.getBroadcast(c, 9, new Intent(c, CloudSends.class), flags | PendingIntent.FLAG_UPDATE_CURRENT);
                    am.set(AlarmManager.RTC_WAKEUP, now + 120000, pi);
                } else {
                    schedule(c);
                }
                pr.finish();
            }
        }).start();
    }
}
