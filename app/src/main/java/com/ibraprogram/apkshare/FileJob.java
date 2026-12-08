package com.ibraprogram.apkshare;

import android.content.Context;
import android.media.MediaScannerConnection;
import android.os.SystemClock;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/** عملية نسخ / نقل / حذف في الخلفية مع تقدم وإلغاء. */
public class FileJob implements Runnable {

    public interface Callback {
        void onProgress(FileJob job);

        void onDone(FileJob job);
    }

    public static final int COPY = 0, MOVE = 1, DELETE = 2;
    public static final int KEEP_BOTH = 0, REPLACE = 1, SKIP = 2;

    private static class Cancelled extends RuntimeException {
    }

    public final int op;
    private final Context ctx;
    private final List<File> sources;
    private final File dest;
    private final int policy;
    private final Callback cb;

    public volatile boolean cancelled;
    public volatile long totalBytes, doneBytes;
    public volatile int totalFiles, doneFiles;
    public volatile String current = "";
    public int errors;
    public String lastError;
    public boolean wasCancelled;

    private long lastReport;
    private final ArrayList<String> scan = new ArrayList<>();

    public FileJob(Context ctx, int op, List<File> sources, File dest, int policy, Callback cb) {
        this.ctx = ctx.getApplicationContext();
        this.op = op;
        this.sources = new ArrayList<>(sources);
        this.dest = dest;
        this.policy = policy;
        this.cb = cb;
    }

    @Override
    public void run() {
        try {
            for (File s : sources) measure(s);
            report(true);
            if (op == DELETE) {
                for (File s : sources) {
                    check();
                    deleteRec(s, true);
                }
            } else {
                for (File s : sources) {
                    check();
                    transfer(s);
                }
            }
        } catch (Cancelled c) {
            wasCancelled = true;
        } catch (Exception e) {
            errors++;
            lastError = String.valueOf(e.getMessage());
        } finally {
            try {
                if (!scan.isEmpty()) {
                    int n = Math.min(scan.size(), 2000);
                    MediaScannerConnection.scanFile(ctx, scan.subList(0, n).toArray(new String[0]), null, null);
                }
            } catch (Exception ignored) {
            }
            cb.onDone(this);
        }
    }

    private void check() {
        if (cancelled) throw new Cancelled();
    }

    private void report(boolean force) {
        long now = SystemClock.uptimeMillis();
        if (force || now - lastReport > 120) {
            lastReport = now;
            cb.onProgress(this);
        }
    }

    private void measure(File f) {
        check();
        if (f.isDirectory()) {
            File[] k = f.listFiles();
            if (k != null) for (File x : k) measure(x);
            if (op == DELETE) totalFiles++;
        } else {
            totalFiles++;
            totalBytes += f.length();
        }
    }

    private long sizeOf(File f) {
        if (!f.isDirectory()) return f.length();
        long s = 0;
        File[] k = f.listFiles();
        if (k != null) for (File x : k) s += sizeOf(x);
        return s;
    }

    private int countOf(File f) {
        if (!f.isDirectory()) return 1;
        int s = 0;
        File[] k = f.listFiles();
        if (k != null) for (File x : k) s += countOf(x);
        return s;
    }

    private void fail(String msg) {
        errors++;
        lastError = msg;
    }

    // ===================== نسخ / نقل =====================

    private void transfer(File src) throws IOException {
        String name = src.getName();
        boolean isDir = src.isDirectory();
        File target = new File(dest, name);
        File srcParent = src.getParentFile();
        boolean sameFolder = srcParent != null && srcParent.getAbsolutePath().equals(dest.getAbsolutePath());

        if (target.exists()) {
            if (sameFolder) {
                if (op == MOVE) {
                    skip(src);
                    return;
                }
                name = Storage.uniqueName(dest, name, isDir);
            } else if (policy == SKIP) {
                skip(src);
                return;
            } else if (policy == KEEP_BOTH) {
                name = Storage.uniqueName(dest, name, isDir);
            } else if (!(isDir && target.isDirectory())) {
                // استبدال: احذف القديم (المجلدات تُدمج)
                if (!Storage.deleteTree(ctx, target)) {
                    fail(ctx.getString(R.string.fm_readonly) + ": " + name);
                    skip(src);
                    return;
                }
            }
        }

        // نقل سريع داخل نفس الذاكرة
        File to = new File(dest, name);
        if (op == MOVE && !to.exists()) {
            long size = sizeOf(src);
            int count = countOf(src);
            current = name;
            if (src.renameTo(to)) {
                doneBytes += size;
                doneFiles += count;
                scan.add(src.getAbsolutePath());
                scan.add(to.getAbsolutePath());
                report(true);
                return;
            }
        }

        boolean ok = copyRec(src, dest, name);
        if (op == MOVE && ok) {
            if (!deleteRec(src, false)) fail(ctx.getString(R.string.fm_readonly) + ": " + src.getName());
        }
    }

    private void skip(File src) {
        doneBytes += sizeOf(src);
        doneFiles += countOf(src);
        report(false);
    }

    /** يرجع true إذا نُسخ كل شيء بنجاح. */
    private boolean copyRec(File src, File parent, String name) throws IOException {
        check();
        if (src.isDirectory()) {
            if (!Storage.mkdir(ctx, parent, name)) {
                fail("mkdir: " + name);
                skip(src);
                return false;
            }
            File nd = new File(parent, name);
            boolean all = true;
            File[] kids = src.listFiles();
            if (kids != null) {
                for (File k : kids) {
                    File t = new File(nd, k.getName());
                    if (t.exists() && !(k.isDirectory() && t.isDirectory())) {
                        if (policy == SKIP) {
                            skip(k);
                            continue;
                        }
                        if (!Storage.deleteTree(ctx, t)) {
                            fail(k.getName());
                            skip(k);
                            all = false;
                            continue;
                        }
                    }
                    if (!copyRec(k, nd, k.getName())) all = false;
                }
            }
            return all;
        }
        return copyFile(src, parent, name);
    }

    private boolean copyFile(File src, File parent, String name) throws IOException {
        current = name;
        report(true);
        InputStream in;
        OutputStream out;
        try {
            in = new FileInputStream(src);
        } catch (IOException e) {
            fail(name + ": " + e.getMessage());
            skip(src);
            return false;
        }
        try {
            out = Storage.openOut(ctx, parent, name);
        } catch (IOException e) {
            in.close();
            throw e; // لا فائدة من المتابعة إذا الوجهة غير قابلة للكتابة
        }
        long start = doneBytes;
        boolean done = false;
        try {
            byte[] buf = new byte[512 * 1024];
            int r;
            while ((r = in.read(buf)) != -1) {
                if (cancelled) throw new Cancelled();
                out.write(buf, 0, r);
                doneBytes += r;
                report(false);
            }
            out.flush();
            if (out instanceof FileOutputStream) {
                try {
                    ((FileOutputStream) out).getFD().sync(); // مهم للفلاش قبل فصله
                } catch (Exception ignored) {
                }
            }
            done = true;
        } catch (IOException e) {
            fail(name + ": " + e.getMessage());
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
            try {
                out.close();
            } catch (IOException ignored) {
            }
            if (!done) {
                Storage.deleteOne(ctx, new File(parent, name)); // ملف ناقص
                doneBytes = start + src.length();
            }
        }
        File t = new File(parent, name);
        if (done) {
            //noinspection ResultOfMethodCallIgnored
            t.setLastModified(src.lastModified());
            scan.add(t.getAbsolutePath());
        }
        doneFiles++;
        report(false);
        return done;
    }

    // ===================== حذف =====================

    private boolean deleteRec(File f, boolean progress) {
        check();
        boolean ok = true;
        if (f.isDirectory()) {
            File[] k = f.listFiles();
            if (k != null) for (File x : k) if (!deleteRec(x, progress)) ok = false;
        }
        if (progress) current = f.getName();
        boolean d = Storage.deleteOne(ctx, f);
        if (!d) {
            ok = false;
            if (progress) fail(ctx.getString(R.string.fm_readonly) + ": " + f.getName());
        } else if (!f.isDirectory()) {
            scan.add(f.getAbsolutePath());
        }
        if (progress) {
            doneFiles++;
            report(false);
        }
        return ok;
    }
}
