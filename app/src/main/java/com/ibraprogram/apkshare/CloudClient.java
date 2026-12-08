package com.ibraprogram.apkshare;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;

/**
 * السحابة المؤقتة: كل إرسال له رمز من 6 أرقام = مجلد خاص على filebin.net.
 * المرسل يرفع الملفات ثم ملف ibra-meta.json (وقت الانتهاء + حذف بعد أول تحميل).
 * المستلم يتحقق من الوقت، وبعد التحميل يحذف المجلد إذا كان "مرة واحدة".
 */
public final class CloudClient {

    public static final String HOST = "https://filebin.net/";
    public static final String META = "ibra-meta.json";
    private static final String UA = "IbraApkShare/1.2 curl/8.5.0";
    private static final SecureRandom RND = new SecureRandom();

    public interface Progress {
        /** يرجع false للإلغاء. */
        boolean onProgress(String file, long done, long total);
    }

    public static class Item {
        public String name;
        public long bytes;
    }

    public static class Info {
        public String code;
        public long expires;   // ms
        public boolean once;
        public String from;
        public List<Item> files = new ArrayList<>();
        public long total;
    }

    public static class CloudException extends IOException {
        public final int kind; // 1 غير موجود، 2 منتهي، 3 لم يكتمل الرفع

        CloudException(int kind, String msg) {
            super(msg);
            this.kind = kind;
        }
    }

    private CloudClient() {
    }

    public static String bin(String code) {
        return "ibrashare" + code;
    }

    private static String enc(String s) throws IOException {
        return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
    }

    private static HttpURLConnection open(String url, String method) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod(method);
        c.setRequestProperty("User-Agent", UA);
        // بدونه filebin يرجع صفحة تحذير HTML بدل الملف
        c.setRequestProperty("Cookie", "verified=2024-05-24");
        c.setConnectTimeout(20000);
        c.setReadTimeout(60000);
        c.setInstanceFollowRedirects(true);
        return c;
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int r;
        while ((r = in.read(buf)) != -1) b.write(buf, 0, r);
        in.close();
        return b.toString("UTF-8");
    }

    /** محتوى المجلد أو null إذا غير موجود. */
    private static JSONObject listing(String code) throws IOException {
        HttpURLConnection c = open(HOST + bin(code), "GET");
        c.setRequestProperty("Accept", "application/json");
        int st = c.getResponseCode();
        if (st == 404) return null;
        if (st >= 400) throw new IOException("HTTP " + st);
        try {
            return new JSONObject(readAll(c.getInputStream()));
        } catch (Exception e) {
            throw new IOException("bad response");
        }
    }

    private static boolean isEmptyBin(JSONObject j) {
        if (j == null) return true;
        JSONArray f = j.optJSONArray("files");
        return f == null || f.length() == 0;
    }

    public static String newFreeCode() throws IOException {
        for (int i = 0; i < 12; i++) {
            String code = String.valueOf(100000 + RND.nextInt(900000));
            if (isEmptyBin(listing(code))) return code;
        }
        throw new IOException("no free code");
    }

    private static void put(String code, String name, InputStream in, long len, Progress p, long[] doneTotal) throws IOException {
        HttpURLConnection c = open(HOST + bin(code) + "/" + enc(name), "POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/octet-stream");
        c.setFixedLengthStreamingMode(len);
        c.setReadTimeout(180000);
        OutputStream os = c.getOutputStream();
        try {
            byte[] buf = new byte[64 * 1024];
            int r;
            while ((r = in.read(buf)) != -1) {
                os.write(buf, 0, r);
                doneTotal[0] += r;
                if (p != null && !p.onProgress(name, doneTotal[0], doneTotal[1])) {
                    c.disconnect();
                    throw new IOException("cancelled");
                }
            }
            os.flush();
        } finally {
            in.close();
            try {
                os.close();
            } catch (IOException ignored) {
            }
        }
        int st = c.getResponseCode();
        if (st >= 300) throw new IOException("upload HTTP " + st);
    }

    /** يرفع الملفات ويرجع الرمز. */
    public static String upload(List<File> files, long expiresAt, boolean once, Progress p) throws IOException {
        String code = newFreeCode();
        long total = 0;
        for (File f : files) total += f.length();
        long[] dt = {0, total};
        JSONArray names = new JSONArray();
        try {
            for (File f : files) {
                put(code, f.getName(), new FileInputStream(f), f.length(), p, dt);
                names.put(f.getName());
            }
            JSONObject meta = new JSONObject();
            meta.put("v", 1);
            meta.put("expires", expiresAt);
            meta.put("once", once);
            meta.put("from", "Android");
            meta.put("names", names);
            byte[] mb = meta.toString().getBytes("UTF-8");
            put(code, META, new java.io.ByteArrayInputStream(mb), mb.length, null, new long[]{0, 0});
        } catch (Exception e) {
            try {
                delete(code);
            } catch (Exception ignored) {
            }
            if (e instanceof IOException) throw (IOException) e;
            throw new IOException(e.getMessage());
        }
        return code;
    }

    public static Info info(String code) throws IOException {
        JSONObject j = listing(code);
        if (isEmptyBin(j)) throw new CloudException(1, "not found");
        Info in = new Info();
        in.code = code;
        JSONArray arr = j.optJSONArray("files");
        boolean hasMeta = false;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject f = arr.optJSONObject(i);
            if (f == null) continue;
            String n = f.optString("filename");
            if (META.equals(n)) {
                hasMeta = true;
                continue;
            }
            Item it = new Item();
            it.name = n;
            it.bytes = f.optLong("bytes");
            in.files.add(it);
            in.total += it.bytes;
        }
        if (!hasMeta) throw new CloudException(3, "incomplete");
        HttpURLConnection c = open(HOST + bin(code) + "/" + META, "GET");
        if (c.getResponseCode() >= 400) throw new CloudException(3, "incomplete");
        try {
            JSONObject m = new JSONObject(readAll(c.getInputStream()));
            in.expires = m.optLong("expires");
            in.once = m.optBoolean("once");
            in.from = m.optString("from");
        } catch (Exception e) {
            throw new CloudException(3, "bad meta");
        }
        if (in.expires > 0 && System.currentTimeMillis() > in.expires) {
            try {
                delete(code);
            } catch (Exception ignored) {
            }
            throw new CloudException(2, "expired");
        }
        return in;
    }

    public static void download(String code, Item item, OutputStream out, Progress p, long[] doneTotal) throws IOException {
        HttpURLConnection c = open(HOST + bin(code) + "/" + enc(item.name), "GET");
        c.setReadTimeout(180000);
        int st = c.getResponseCode();
        if (st >= 400) throw new IOException("download HTTP " + st);
        InputStream in = c.getInputStream();
        try {
            byte[] buf = new byte[64 * 1024];
            int r;
            while ((r = in.read(buf)) != -1) {
                out.write(buf, 0, r);
                doneTotal[0] += r;
                if (p != null && !p.onProgress(item.name, doneTotal[0], doneTotal[1])) {
                    throw new IOException("cancelled");
                }
            }
            out.flush();
        } finally {
            in.close();
            out.close();
        }
    }

    public static void delete(String code) throws IOException {
        HttpURLConnection c = open(HOST + bin(code), "DELETE");
        int st = c.getResponseCode();
        if (st >= 400 && st != 404) throw new IOException("delete HTTP " + st);
    }
}
