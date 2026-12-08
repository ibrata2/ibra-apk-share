package com.ibraprogram.apkshare;

import android.Manifest;
import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.DocumentsContract;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * وحدات التخزين (ذاكرة الجهاز / فلاش USB / كارت) وعمليات الكتابة عليها.
 * القراءة دائماً بالملفات العادية، والكتابة تجرب الطريقة العادية أولاً
 * ثم إذن أندرويد (SAF) للفلاش والكارت عند الحاجة.
 */
public final class Storage {

    public static final int KIND_INTERNAL = 0, KIND_USB = 1, KIND_SD = 2;
    public static final int WRITE_OK = 0, WRITE_NEED_SAF = 1, WRITE_READ_ONLY = 2;

    public static class Volume {
        public File root;
        public String path;
        public int kind;
        public String title;
        public String desc;
        public long free = -1, total = -1;
    }

    private static volatile List<Volume> cached = new ArrayList<>();

    private Storage() {
    }

    // ===================== الصلاحيات =====================

    public static boolean hasAccess(Context c) {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        if (Build.VERSION.SDK_INT >= 23) {
            return c.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
                    && c.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    // ===================== اكتشاف وحدات التخزين =====================

    public static List<Volume> cachedVolumes() {
        return cached;
    }

    public static List<Volume> volumes(Context c) {
        LinkedHashMap<String, Volume> out = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();

        File primary = Environment.getExternalStorageDirectory();
        add(out, seen, primary, KIND_INTERNAL, null, true);

        // القائمة الرسمية من النظام
        try {
            StorageManager sm = (StorageManager) c.getSystemService(Context.STORAGE_SERVICE);
            Object[] vols;
            if (Build.VERSION.SDK_INT >= 24) vols = sm.getStorageVolumes().toArray();
            else vols = (Object[]) sm.getClass().getMethod("getVolumeList").invoke(sm);
            if (vols != null) {
                for (Object v : vols) {
                    try {
                        String p = volPath(v);
                        if (p == null) continue;
                        // بعض الأجهزة ترجع مسار /mnt/media_rw غير المقروء، والمسار الصحيح تحت /storage
                        if (p.startsWith("/mnt/media_rw/") && !new File(p).canRead()) {
                            File alt = new File("/storage/" + new File(p).getName());
                            if (alt.canRead()) p = alt.getPath();
                        }
                        String state = null;
                        try {
                            state = (String) v.getClass().getMethod("getState").invoke(v);
                        } catch (Exception ignored) {
                        }
                        if (state != null && !Environment.MEDIA_MOUNTED.equals(state)
                                && !Environment.MEDIA_MOUNTED_READ_ONLY.equals(state)) continue;
                        String desc = null;
                        try {
                            desc = (String) v.getClass().getMethod("getDescription", Context.class).invoke(v, c);
                        } catch (Exception ignored) {
                        }
                        android.util.Log.i("IbraStorage", "system volume " + p + " state=" + state + " desc=" + desc
                                + " dir=" + new File(p).isDirectory() + " read=" + new File(p).canRead());
                        add(out, seen, new File(p), guessKind(p, desc), desc, false);
                    } catch (Exception e) {
                        android.util.Log.w("IbraStorage", "volume error", e);
                    }
                }
            }
        } catch (Exception e) {
            android.util.Log.w("IbraStorage", "volume list error", e);
        }

        // مجلدات التطبيق على كل وحدة
        try {
            for (File d : c.getExternalFilesDirs(null)) {
                if (d == null) continue;
                String p = d.getAbsolutePath();
                int i = p.indexOf("/Android/data/");
                if (i > 0) {
                    String r = p.substring(0, i);
                    add(out, seen, new File(r), guessKind(r, null), null, false);
                }
            }
        } catch (Exception ignored) {
        }

        // مسارات شاشات السيارات والأجهزة الصينية
        scan(out, seen, new File("/storage"));
        String[] parents = {"/mnt/usb_storage", "/mnt/usbhost", "/mnt/usbhost1", "/mnt/udisk", "/mnt/usb",
                "/mnt/media_rw", "/storage/usb", "/mnt/sdcard/usb_storage"};
        for (String s : parents) scan(out, seen, new File(s));
        String[] direct = {"/mnt/external_sd", "/mnt/extsd", "/mnt/sdcard2", "/mnt/usbdisk", "/mnt/usb_storage1",
                "/storage/usbotg", "/storage/usbdisk", "/storage/extsd", "/storage/sdcard1", "/mnt/sdcard/external_sd"};
        for (String s : direct) {
            File f = new File(s);
            if (hasContent(f)) add(out, seen, f, guessKind(s, null), null, false);
        }

        // العناوين
        List<Volume> list = new ArrayList<>(out.values());
        int usb = 0, sd = 0;
        for (Volume v : list) if (v.kind == KIND_USB) usb++;
        else if (v.kind == KIND_SD) sd++;
        int u = 0, s = 0;
        for (Volume v : list) {
            if (v.kind == KIND_INTERNAL) v.title = c.getString(R.string.fm_internal);
            else if (v.kind == KIND_USB) v.title = c.getString(R.string.fm_usb) + (usb > 1 ? " " + (++u) : "");
            else v.title = c.getString(R.string.fm_sd) + (sd > 1 ? " " + (++s) : "");
            try {
                StatFs st = new StatFs(v.path);
                v.free = st.getAvailableBytes();
                v.total = st.getTotalBytes();
            } catch (Exception ignored) {
            }
        }
        for (Volume v : list) android.util.Log.i("IbraStorage", "-> " + v.title + " " + v.path);
        cached = list;
        return list;
    }

    private static String volPath(Object v) throws Exception {
        if (Build.VERSION.SDK_INT >= 30 && v instanceof StorageVolume) {
            File f = ((StorageVolume) v).getDirectory();
            return f == null ? null : f.getPath();
        }
        try {
            return (String) v.getClass().getMethod("getPath").invoke(v);
        } catch (NoSuchMethodException e) {
            File f = (File) v.getClass().getMethod("getPathFile").invoke(v);
            return f == null ? null : f.getPath();
        }
    }

    private static boolean hasContent(File f) {
        try {
            if (!f.isDirectory() || !f.canRead()) return false;
            String[] l = f.list();
            return l != null && l.length > 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static void scan(LinkedHashMap<String, Volume> out, Set<String> seen, File parent) {
        File[] kids;
        try {
            kids = parent.listFiles();
        } catch (Exception e) {
            return;
        }
        if (kids == null) return;
        for (File k : kids) {
            String n = k.getName().toLowerCase(Locale.ROOT);
            if (n.equals("emulated") || n.equals("self") || n.equals("sdcard0") || n.contains("knox")
                    || n.equals("enc_emulated") || n.equals("container")) continue;
            if (hasContent(k)) add(out, seen, k, guessKind(k.getPath(), null), null, false);
        }
    }

    private static void add(LinkedHashMap<String, Volume> out, Set<String> seen, File f, int kind, String desc, boolean force) {
        try {
            if (f == null) return;
            if (!force && (!f.isDirectory() || !f.canRead())) return;
            String canon;
            try {
                canon = f.getCanonicalPath();
            } catch (IOException e) {
                canon = f.getAbsolutePath();
            }
            if (seen.contains(canon) || seen.contains(f.getAbsolutePath())) return;
            // تجاهل مجلد داخل وحدة موجودة أصلاً
            for (String s : seen) {
                if (canon.startsWith(s + "/")) return;
                // أو مجلد أب لوحدة موجودة (مثل /mnt/usb_storage/USB_DISK0 فوق udisk0)
                if (!force && s.startsWith(canon + "/")) return;
            }
            seen.add(canon);
            seen.add(f.getAbsolutePath());
            Volume v = new Volume();
            v.root = f;
            v.path = f.getAbsolutePath();
            v.kind = kind;
            v.desc = desc;
            out.put(v.path, v);
        } catch (Exception ignored) {
        }
    }

    private static int guessKind(String path, String desc) {
        String p = path.toLowerCase(Locale.ROOT);
        String d = desc == null ? "" : desc.toLowerCase(Locale.ROOT);
        if (d.contains("usb") || d.contains("otg") || d.contains("flash") || d.contains("فلاش")) return KIND_USB;
        if (d.contains("sd") || d.contains("card") || d.contains("بطاقة") || d.contains("كارت")) return KIND_SD;
        if (p.contains("usb") || p.contains("udisk") || p.contains("otg") || p.contains("usbhost")) return KIND_USB;
        return KIND_SD;
    }

    /** الوحدة التي يقع فيها الملف (أطول تطابق). */
    public static Volume volumeOf(Context c, File f) {
        List<Volume> list = cached;
        if (list.isEmpty()) list = volumes(c);
        String p = f.getAbsolutePath();
        Volume best = null;
        for (Volume v : list) {
            if (p.equals(v.path) || p.startsWith(v.path + "/")) {
                if (best == null || v.path.length() > best.path.length()) best = v;
            }
        }
        return best;
    }

    public static boolean isVolumeRoot(Context c, File f) {
        Volume v = volumeOf(c, f);
        return v != null && v.path.equals(f.getAbsolutePath());
    }

    // ===================== إذن الكتابة (SAF) =====================

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("ibra_storage", Context.MODE_PRIVATE);
    }

    public static void saveTree(Context c, Volume v, Uri tree) {
        prefs(c).edit().putString("saf:" + v.path, tree.toString()).apply();
    }

    private static Uri treeFor(Context c, Volume v) {
        if (v == null) return null;
        String s = prefs(c).getString("saf:" + v.path, null);
        if (s == null) return null;
        Uri u = Uri.parse(s);
        try {
            for (UriPermission p : c.getContentResolver().getPersistedUriPermissions()) {
                if (p.getUri().equals(u) && p.isWritePermission()) return u;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** رابط المستند لملف داخل وحدة لها إذن كتابة. */
    public static Uri safUri(Context c, File f) {
        Volume v = volumeOf(c, f);
        Uri tree = treeFor(c, v);
        if (tree == null) return null;
        try {
            String base = DocumentsContract.getTreeDocumentId(tree);
            int colon = base.indexOf(':');
            if (colon < 0) return null;
            String prefix = base.substring(0, colon + 1);
            String baseRel = base.substring(colon + 1);
            String rel = f.getAbsolutePath().equals(v.path) ? "" : f.getAbsolutePath().substring(v.path.length() + 1);
            if (!baseRel.isEmpty() && !(rel.equals(baseRel) || rel.startsWith(baseRel + "/"))) return null;
            return DocumentsContract.buildDocumentUriUsingTree(tree, prefix + rel);
        } catch (Exception e) {
            return null;
        }
    }

    /** هل يمكن الكتابة في هذا المجلد؟ */
    public static int checkWritable(Context c, File dir) {
        File t = new File(dir, ".ibra_write_test_" + System.nanoTime());
        try {
            if (t.createNewFile()) {
                //noinspection ResultOfMethodCallIgnored
                t.delete();
                return WRITE_OK;
            }
        } catch (Exception ignored) {
        }
        if (safUri(c, dir) != null) return WRITE_OK;
        Volume v = volumeOf(c, dir);
        if (v != null && v.kind != KIND_INTERNAL) return WRITE_NEED_SAF;
        return WRITE_READ_ONLY;
    }

    // ===================== عمليات الكتابة =====================

    public static boolean mkdir(Context c, File parent, String name) {
        File d = new File(parent, name);
        if (d.isDirectory()) return true;
        if (d.mkdir()) return true;
        Uri p = safUri(c, parent);
        if (p == null) return false;
        try {
            return DocumentsContract.createDocument(c.getContentResolver(), p,
                    DocumentsContract.Document.MIME_TYPE_DIR, name) != null;
        } catch (Exception e) {
            return false;
        }
    }

    public static OutputStream openOut(Context c, File parent, String name) throws IOException {
        File f = new File(parent, name);
        try {
            return new FileOutputStream(f);
        } catch (IOException | SecurityException ignored) {
        }
        Uri p = safUri(c, parent);
        if (p == null) throw new IOException(c.getString(R.string.fm_readonly));
        ContentResolver cr = c.getContentResolver();
        Uri u;
        try {
            u = DocumentsContract.createDocument(cr, p, "application/octet-stream", name);
        } catch (Exception e) {
            throw new IOException(String.valueOf(e.getMessage()));
        }
        if (u == null) throw new IOException("create failed: " + name);
        OutputStream os = cr.openOutputStream(u, "w");
        if (os == null) throw new IOException("open failed: " + name);
        return os;
    }

    /** يحذف ملفاً أو مجلداً فارغاً (أو المجلد كاملاً عبر SAF). */
    public static boolean deleteOne(Context c, File f) {
        if (f.delete() || !f.exists()) return true;
        Uri u = safUri(c, f);
        if (u == null) return false;
        try {
            return DocumentsContract.deleteDocument(c.getContentResolver(), u);
        } catch (Exception e) {
            return false;
        }
    }

    /** حذف كامل (للاستبدال). */
    public static boolean deleteTree(Context c, File f) {
        if (f.isDirectory()) {
            File[] k = f.listFiles();
            if (k != null) for (File x : k) deleteTree(c, x);
        }
        return deleteOne(c, f);
    }

    public static boolean rename(Context c, File f, String newName) {
        File to = new File(f.getParentFile(), newName);
        if (f.renameTo(to)) return true;
        Uri u = safUri(c, f);
        if (u == null) return false;
        try {
            return DocumentsContract.renameDocument(c.getContentResolver(), u, newName) != null;
        } catch (Exception e) {
            return false;
        }
    }

    public static String uniqueName(File dir, String name, boolean isDir) {
        if (!new File(dir, name).exists()) return name;
        String base = name, ext = "";
        int dot = name.lastIndexOf('.');
        if (!isDir && dot > 0) {
            base = name.substring(0, dot);
            ext = name.substring(dot);
        }
        for (int i = 2; i < 10000; i++) {
            String n = base + " (" + i + ")" + ext;
            if (!new File(dir, n).exists()) return n;
        }
        return base + "_" + System.currentTimeMillis() + ext;
    }
}
