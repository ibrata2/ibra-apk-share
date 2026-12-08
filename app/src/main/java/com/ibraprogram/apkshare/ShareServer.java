package com.ibraprogram.apkshare;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.os.Environment;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.security.SecureRandom;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * سيرفر صغير على الواي فاي: صفحة ويب للمتصفح + واجهة JSON لتطبيق الآيفون.
 * الحماية برمز من 4 أرقام يتغير كل تشغيل.
 */
public class ShareServer {

    public interface Listener {
        void onEvent(String text);
    }

    public static final int[] PORTS = {8080, 8181, 8282, 8383, 9090};

    private final Context ctx;
    private final Listener listener;
    private ServerSocket server;
    private ExecutorService pool;
    private volatile boolean running;
    public final String pin;
    public int port;
    private int badPins;
    private long lockUntil;

    public ShareServer(Context ctx, Listener l) {
        this.ctx = ctx.getApplicationContext();
        this.listener = l;
        this.pin = String.valueOf(1000 + new SecureRandom().nextInt(9000));
    }

    public static File receiveDir() {
        @SuppressWarnings("deprecation")
        File d = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                ApkUtils.FOLDER + "/Received");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    /** عناوين الجهاز على الشبكة المحلية (واي فاي أو هوتسبوت). */
    public static List<String> addresses() {
        List<String> wifi = new ArrayList<>(), other = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
            while (en != null && en.hasMoreElements()) {
                NetworkInterface ni = en.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                String n = ni.getName().toLowerCase(Locale.ROOT);
                Enumeration<InetAddress> as = ni.getInetAddresses();
                while (as.hasMoreElements()) {
                    InetAddress a = as.nextElement();
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress()) continue;
                    String ip = a.getHostAddress();
                    if (n.startsWith("wlan") || n.startsWith("ap") || n.startsWith("swlan") || n.contains("wifi")
                            || n.startsWith("eth") || n.startsWith("rndis") || n.startsWith("softap")) wifi.add(ip);
                    else if (a.isSiteLocalAddress()) other.add(ip);
                }
            }
        } catch (Exception ignored) {
        }
        wifi.addAll(other);
        return wifi;
    }

    public synchronized void start() throws IOException {
        if (running) return;
        IOException last = null;
        for (int p : PORTS) {
            try {
                server = new ServerSocket(p);
                port = p;
                break;
            } catch (IOException e) {
                last = e;
            }
        }
        if (server == null) throw last != null ? last : new IOException("no port");
        running = true;
        pool = Executors.newFixedThreadPool(8);
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                while (running) {
                    try {
                        final Socket s = server.accept();
                        pool.execute(new Runnable() {
                            @Override
                            public void run() {
                                handle(s);
                            }
                        });
                    } catch (IOException e) {
                        if (!running) break;
                    }
                }
            }
        }, "ibra-server");
        t.start();
    }

    public synchronized void stop() {
        running = false;
        try {
            if (server != null) server.close();
        } catch (IOException ignored) {
        }
        server = null;
        if (pool != null) pool.shutdownNow();
    }

    public boolean isRunning() {
        return running;
    }

    // ===================== HTTP =====================

    private static class Req {
        String method, path;
        Map<String, String> q = new HashMap<>();
        Map<String, String> h = new HashMap<>();
        InputStream body;
        long length = -1;
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
            if (b.size() > 16384) throw new IOException("line too long");
        }
        if (c == -1 && b.size() == 0) return null;
        return b.toString("UTF-8");
    }

    private void handle(Socket s) {
        try {
            s.setSoTimeout(120000);
            InputStream in = new BufferedInputStream(s.getInputStream(), 64 * 1024);
            OutputStream out = s.getOutputStream();
            String line = readLine(in);
            if (line == null) return;
            String[] parts = line.split(" ");
            if (parts.length < 2) return;
            Req r = new Req();
            r.method = parts[0];
            String target = parts[1];
            int qi = target.indexOf('?');
            r.path = URLDecoder.decode(qi >= 0 ? target.substring(0, qi) : target, "UTF-8");
            if (qi >= 0) {
                for (String kv : target.substring(qi + 1).split("&")) {
                    int e = kv.indexOf('=');
                    if (e > 0) r.q.put(URLDecoder.decode(kv.substring(0, e), "UTF-8"), URLDecoder.decode(kv.substring(e + 1), "UTF-8"));
                }
            }
            String h;
            while ((h = readLine(in)) != null && !h.isEmpty()) {
                int c = h.indexOf(':');
                if (c > 0) r.h.put(h.substring(0, c).trim().toLowerCase(Locale.ROOT), h.substring(c + 1).trim());
            }
            if (r.h.containsKey("content-length")) {
                try {
                    r.length = Long.parseLong(r.h.get("content-length"));
                } catch (NumberFormatException ignored) {
                }
            }
            r.body = in;
            route(r, out);
        } catch (Exception ignored) {
        } finally {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    private void send(OutputStream out, int code, String type, byte[] body) throws IOException {
        String head = "HTTP/1.1 " + code + " " + (code == 200 ? "OK" : "Error") + "\r\n"
                + "Content-Type: " + type + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes("UTF-8"));
        out.write(body);
        out.flush();
    }

    private void json(OutputStream out, int code, Object o) throws IOException {
        send(out, code, "application/json; charset=utf-8", o.toString().getBytes("UTF-8"));
    }

    private void error(OutputStream out, int code, String msg) throws IOException {
        JSONObject j = new JSONObject();
        try {
            j.put("error", msg);
        } catch (Exception ignored) {
        }
        json(out, code, j);
    }

    private boolean auth(Req r) {
        if (System.currentTimeMillis() < lockUntil) return false;
        String p = r.q.get("pin");
        if (p == null) p = r.h.get("x-pin");
        if (pin.equals(p)) {
            badPins = 0;
            return true;
        }
        if (++badPins >= 15) {
            lockUntil = System.currentTimeMillis() + 60000;
            badPins = 0;
        }
        return false;
    }

    private void route(Req r, OutputStream out) throws Exception {
        if ("OPTIONS".equals(r.method)) {
            String head = "HTTP/1.1 204 No Content\r\nAccess-Control-Allow-Origin: *\r\n"
                    + "Access-Control-Allow-Methods: GET, PUT, POST, OPTIONS\r\n"
                    + "Access-Control-Allow-Headers: *\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
            out.write(head.getBytes("UTF-8"));
            return;
        }
        String p = r.path;
        if (p.equals("/") || p.equals("/index.html")) {
            InputStream a = ctx.getAssets().open("web/index.html");
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = a.read(buf)) != -1) b.write(buf, 0, n);
            a.close();
            send(out, 200, "text/html; charset=utf-8", b.toByteArray());
            return;
        }
        if (p.equals("/icon.png")) {
            InputStream a = ctx.getAssets().open("web/icon.png");
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = a.read(buf)) != -1) b.write(buf, 0, n);
            a.close();
            send(out, 200, "image/png", b.toByteArray());
            return;
        }
        if (p.equals("/api/hello")) { // بدون رمز: لمعرفة أن الجهاز موجود
            JSONObject j = new JSONObject();
            j.put("app", "IbraApkShare");
            j.put("name", Build.MANUFACTURER + " " + Build.MODEL);
            j.put("v", 1);
            json(out, 200, j);
            return;
        }
        if (!p.startsWith("/api/")) {
            error(out, 404, "not found");
            return;
        }
        if (!auth(r)) {
            error(out, 401, "pin");
            return;
        }
        switch (p) {
            case "/api/info":
                apiInfo(out);
                break;
            case "/api/list":
                apiList(r, out);
                break;
            case "/api/dl":
                apiDownload(r, out);
                break;
            case "/api/up":
                apiUpload(r, out);
                break;
            case "/api/apps":
                apiApps(out);
                break;
            case "/api/apk":
                apiApk(r, out);
                break;
            default:
                error(out, 404, "not found");
        }
    }

    private void apiInfo(OutputStream out) throws Exception {
        JSONObject j = new JSONObject();
        j.put("name", Build.MANUFACTURER + " " + Build.MODEL);
        j.put("receive", receiveDir().getAbsolutePath());
        JSONArray vols = new JSONArray();
        for (Storage.Volume v : Storage.volumes(ctx)) {
            JSONObject o = new JSONObject();
            o.put("title", v.title);
            o.put("path", v.path);
            o.put("kind", v.kind == Storage.KIND_USB ? "usb" : v.kind == Storage.KIND_SD ? "sd" : "internal");
            o.put("free", v.free);
            o.put("total", v.total);
            vols.put(o);
        }
        j.put("volumes", vols);
        json(out, 200, j);
    }

    /** يسمح فقط بالمسارات داخل وحدات التخزين. */
    private File safe(String path) {
        if (path == null || path.contains("/../") || path.endsWith("/..")) return null;
        File f = new File(path);
        return Storage.volumeOf(ctx, f) == null ? null : f;
    }

    private void apiList(Req r, OutputStream out) throws Exception {
        File d = safe(r.q.get("path"));
        if (d == null || !d.isDirectory()) {
            error(out, 404, "no dir");
            return;
        }
        File[] fs = d.listFiles();
        List<File> list = new ArrayList<>();
        if (fs != null) for (File f : fs) if (!f.getName().startsWith(".")) list.add(f);
        final Collator col = Collator.getInstance();
        Collections.sort(list, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                boolean da = a.isDirectory(), db = b.isDirectory();
                if (da != db) return da ? -1 : 1;
                return col.compare(a.getName(), b.getName());
            }
        });
        JSONArray arr = new JSONArray();
        for (File f : list) {
            JSONObject o = new JSONObject();
            o.put("name", f.getName());
            o.put("path", f.getAbsolutePath());
            o.put("dir", f.isDirectory());
            o.put("size", f.isDirectory() ? 0 : f.length());
            o.put("modified", f.lastModified());
            arr.put(o);
        }
        JSONObject j = new JSONObject();
        j.put("path", d.getAbsolutePath());
        Storage.Volume v = Storage.volumeOf(ctx, d);
        j.put("volume", v == null ? "" : v.title);
        j.put("volumePath", v == null ? "" : v.path);
        j.put("items", arr);
        json(out, 200, j);
    }

    private static String asciiName(String n) {
        StringBuilder b = new StringBuilder();
        for (char c : n.toCharArray()) b.append(c < 128 && c != '"' ? c : '_');
        return b.toString();
    }

    private void streamFile(File f, String name, OutputStream out) throws IOException {
        String encoded = java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20");
        String head = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: " + (FileManagerActivity.mimeOf(name).equals("*/*") ? "application/octet-stream" : FileManagerActivity.mimeOf(name)) + "\r\n"
                + "Content-Length: " + f.length() + "\r\n"
                + "Content-Disposition: attachment; filename=\"" + asciiName(name) + "\"; filename*=UTF-8''" + encoded + "\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes("UTF-8"));
        InputStream in = new FileInputStream(f);
        try {
            byte[] buf = new byte[256 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            out.flush();
        } finally {
            in.close();
        }
    }

    private void apiDownload(Req r, OutputStream out) throws Exception {
        File f = safe(r.q.get("path"));
        if (f == null || !f.isFile()) {
            error(out, 404, "no file");
            return;
        }
        if (listener != null) listener.onEvent("⬆️ " + f.getName());
        streamFile(f, f.getName(), out);
    }

    private void apiUpload(Req r, OutputStream out) throws Exception {
        String name = r.q.get("name");
        if (name == null || name.isEmpty() || name.contains("/") || name.contains("\\") || name.equals("..")) {
            error(out, 400, "bad name");
            return;
        }
        File dir = r.q.containsKey("dir") ? safe(r.q.get("dir")) : receiveDir();
        if (dir == null || !dir.isDirectory()) dir = receiveDir();
        if (r.length < 0) {
            error(out, 411, "length required");
            return;
        }
        String finalName = Storage.uniqueName(dir, name, false);
        OutputStream fo;
        try {
            fo = Storage.openOut(ctx, dir, finalName);
        } catch (IOException e) {
            dir = receiveDir();
            finalName = Storage.uniqueName(dir, name, false);
            fo = Storage.openOut(ctx, dir, finalName);
        }
        long left = r.length;
        boolean ok = false;
        try {
            byte[] buf = new byte[256 * 1024];
            while (left > 0) {
                int n = r.body.read(buf, 0, (int) Math.min(buf.length, left));
                if (n == -1) break;
                fo.write(buf, 0, n);
                left -= n;
            }
            fo.flush();
            if (fo instanceof java.io.FileOutputStream) {
                try {
                    ((java.io.FileOutputStream) fo).getFD().sync();
                } catch (Exception ignored) {
                }
            }
            ok = left == 0;
        } finally {
            fo.close();
            if (!ok) Storage.deleteOne(ctx, new File(dir, finalName));
        }
        if (!ok) {
            error(out, 400, "incomplete");
            return;
        }
        File saved = new File(dir, finalName);
        try {
            android.media.MediaScannerConnection.scanFile(ctx, new String[]{saved.getAbsolutePath()}, null, null);
        } catch (Exception ignored) {
        }
        if (listener != null) listener.onEvent("⬇️ " + finalName);
        JSONObject j = new JSONObject();
        j.put("ok", true);
        j.put("path", saved.getAbsolutePath());
        j.put("name", finalName);
        json(out, 200, j);
    }

    private void apiApps(OutputStream out) throws Exception {
        List<AppInfo> apps = AppInfo.loadAll(ctx);
        final Collator col = Collator.getInstance();
        Collections.sort(apps, new Comparator<AppInfo>() {
            @Override
            public int compare(AppInfo a, AppInfo b) {
                return col.compare(a.label, b.label);
            }
        });
        JSONArray arr = new JSONArray();
        for (AppInfo a : apps) {
            if (a.system) continue;
            JSONObject o = new JSONObject();
            o.put("name", a.label);
            o.put("pkg", a.packageName);
            o.put("version", a.versionLabel());
            o.put("size", a.size);
            o.put("split", a.isSplit());
            arr.put(o);
        }
        JSONObject j = new JSONObject();
        j.put("apps", arr);
        json(out, 200, j);
    }

    private void apiApk(Req r, OutputStream out) throws Exception {
        String pkg = r.q.get("pkg");
        PackageInfo pi;
        try {
            pi = ctx.getPackageManager().getPackageInfo(pkg, 0);
        } catch (Exception e) {
            error(out, 404, "no app");
            return;
        }
        AppInfo a = AppInfo.from(ctx.getPackageManager(), pi);
        if (a == null) {
            error(out, 404, "no app");
            return;
        }
        List<AppInfo> one = new ArrayList<>();
        one.add(a);
        File f = ApkUtils.prepareShareFiles(ctx, one, false).get(0);
        if (listener != null) listener.onEvent("⬆️ " + f.getName());
        streamFile(f, f.getName(), out);
    }
}
