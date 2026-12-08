package com.ibraprogram.apkshare;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.media.ThumbnailUtils;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.format.DateFormat;
import android.text.format.Formatter;
import android.util.LruCache;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class FileAdapter extends BaseAdapter {

    public static final int T_FOLDER = 0, T_FILE = 1, T_IMAGE = 2, T_VIDEO = 3, T_AUDIO = 4, T_APK = 5, T_ZIP = 6;

    public static class Entry {
        public File file;
        public String name;
        public boolean dir;
        public long size, modified;
        public int type;
        public Storage.Volume volume; // عنصر في الصفحة الرئيسية
        public int shortcutIcon;      // اختصار (التنزيلات)
    }

    private final Context ctx;
    private final LayoutInflater inflater;
    private final List<Entry> items = new ArrayList<>();
    private final Set<String> selected = new HashSet<>();
    private boolean selectionMode;
    private final LruCache<String, Drawable> thumbs = new LruCache<>(120);
    private final Set<String> noThumb = java.util.Collections.synchronizedSet(new HashSet<String>());
    private final ExecutorService exec = Executors.newFixedThreadPool(2);
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final java.text.DateFormat dateFmt;

    public FileAdapter(Context ctx) {
        this.ctx = ctx;
        this.inflater = LayoutInflater.from(ctx);
        this.dateFmt = DateFormat.getMediumDateFormat(ctx);
    }

    public static int typeOf(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        int dot = n.lastIndexOf('.');
        String e = dot >= 0 ? n.substring(dot + 1) : "";
        switch (e) {
            case "jpg": case "jpeg": case "png": case "gif": case "webp": case "bmp": case "heic": case "heif":
                return T_IMAGE;
            case "mp4": case "mkv": case "avi": case "mov": case "3gp": case "webm": case "ts": case "flv":
            case "wmv": case "m4v": case "mpg": case "mpeg": case "vob":
                return T_VIDEO;
            case "mp3": case "m4a": case "aac": case "wav": case "flac": case "ogg": case "opus": case "wma":
            case "amr": case "mid":
                return T_AUDIO;
            case "apk": case "apks": case "xapk":
                return T_APK;
            case "zip": case "rar": case "7z": case "tar": case "gz":
                return T_ZIP;
            default:
                return T_FILE;
        }
    }

    public void setItems(List<Entry> list) {
        items.clear();
        items.addAll(list);
        selected.retainAll(paths());
        notifyDataSetChanged();
    }

    private Set<String> paths() {
        Set<String> s = new HashSet<>();
        for (Entry e : items) if (e.file != null) s.add(e.file.getAbsolutePath());
        return s;
    }

    public boolean isSelectionMode() {
        return selectionMode;
    }

    public void setSelectionMode(boolean on) {
        selectionMode = on;
        if (!on) selected.clear();
        notifyDataSetChanged();
    }

    public void toggle(Entry e) {
        if (e.volume != null || e.file == null) return;
        String p = e.file.getAbsolutePath();
        if (!selected.remove(p)) selected.add(p);
        notifyDataSetChanged();
    }

    public void selectAll() {
        for (Entry e : items) if (e.volume == null && e.file != null) selected.add(e.file.getAbsolutePath());
        notifyDataSetChanged();
    }

    public List<File> getSelected() {
        List<File> out = new ArrayList<>();
        for (Entry e : items) if (e.file != null && selected.contains(e.file.getAbsolutePath())) out.add(e.file);
        return out;
    }

    public int selectedCount() {
        return selected.size();
    }

    /** حجم بصيغة سليمة داخل نص عربي (5.9 GB وليس GB 5.9). */
    private String size(long b) {
        return "\u200E" + Formatter.formatShortFileSize(ctx, b) + "\u200E";
    }

    public void shutdown() {
        exec.shutdownNow();
    }

    @Override
    public int getCount() {
        return items.size();
    }

    @Override
    public Entry getItem(int position) {
        return items.get(position);
    }

    @Override
    public long getItemId(int position) {
        return position;
    }

    static class Holder {
        View row;
        ImageView icon;
        TextView name, sub;
        ProgressBar bar;
        CheckBox check;
    }

    private static int iconFor(int type) {
        switch (type) {
            case T_FOLDER: return R.drawable.ic_f_folder;
            case T_IMAGE: return R.drawable.ic_f_image;
            case T_VIDEO: return R.drawable.ic_f_video;
            case T_AUDIO: return R.drawable.ic_f_audio;
            case T_APK: return R.drawable.ic_f_apk;
            case T_ZIP: return R.drawable.ic_f_zip;
            default: return R.drawable.ic_f_file;
        }
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        final Holder h;
        if (convertView == null) {
            convertView = inflater.inflate(R.layout.item_file, parent, false);
            h = new Holder();
            h.row = convertView.findViewById(R.id.row);
            h.icon = convertView.findViewById(R.id.icon);
            h.name = convertView.findViewById(R.id.name);
            h.sub = convertView.findViewById(R.id.sub);
            h.bar = convertView.findViewById(R.id.bar);
            h.check = convertView.findViewById(R.id.check);
            convertView.setTag(h);
        } else {
            h = (Holder) convertView.getTag();
        }
        final Entry e = items.get(position);
        h.icon.setTag(null);
        h.icon.setScaleType(ImageView.ScaleType.FIT_CENTER);

        if (e.volume != null) {
            Storage.Volume v = e.volume;
            h.icon.setImageResource(v.kind == Storage.KIND_USB ? R.drawable.ic_v_usb
                    : v.kind == Storage.KIND_SD ? R.drawable.ic_v_sd : R.drawable.ic_v_phone);
            h.name.setText(v.title);
            if (v.total > 0) {
                h.sub.setText(ctx.getString(R.string.fm_free_fmt,
                        size(v.free), size(v.total)));
                h.bar.setVisibility(View.VISIBLE);
                h.bar.setProgress((int) (1000 * (v.total - v.free) / v.total));
            } else {
                h.sub.setText(v.path);
                h.bar.setVisibility(View.GONE);
            }
            h.check.setVisibility(View.GONE);
            h.row.setActivated(false);
            return convertView;
        }

        h.bar.setVisibility(View.GONE);
        h.name.setText(e.name);
        if (e.shortcutIcon != 0) {
            h.icon.setImageResource(e.shortcutIcon);
            h.sub.setText(e.file.getAbsolutePath());
            h.check.setVisibility(View.GONE);
            h.row.setActivated(false);
            return convertView;
        }
        String date = e.modified > 0 ? dateFmt.format(new Date(e.modified)) : "";
        if (e.dir) h.sub.setText(ctx.getString(R.string.fm_folder) + (date.isEmpty() ? "" : "  •  " + date));
        else h.sub.setText(size(e.size) + (date.isEmpty() ? "" : "  •  " + date));

        boolean sel = selected.contains(e.file.getAbsolutePath());
        h.check.setVisibility(selectionMode ? View.VISIBLE : View.GONE);
        h.check.setChecked(sel);
        h.row.setActivated(sel);

        h.icon.setImageResource(iconFor(e.type));
        if (e.type == T_IMAGE || e.type == T_VIDEO || (e.type == T_APK && e.name.toLowerCase(Locale.ROOT).endsWith(".apk"))) {
            final String key = e.file.getAbsolutePath();
            Drawable d = thumbs.get(key);
            if (d != null) {
                setThumb(h.icon, d, e.type);
            } else if (!noThumb.contains(key) && !exec.isShutdown()) {
                h.icon.setTag(key);
                exec.execute(new Runnable() {
                    @Override
                    public void run() {
                        final Drawable t = loadThumb(e);
                        if (t == null) {
                            synchronized (noThumb) {
                                noThumb.add(key);
                            }
                            return;
                        }
                        thumbs.put(key, t);
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                if (key.equals(h.icon.getTag())) setThumb(h.icon, t, e.type);
                            }
                        });
                    }
                });
            }
        }
        return convertView;
    }

    private void setThumb(ImageView iv, Drawable d, int type) {
        iv.setScaleType(type == T_APK ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_CROP);
        iv.setImageDrawable(d);
    }

    @SuppressWarnings("deprecation")
    private Drawable loadThumb(Entry e) {
        try {
            String path = e.file.getAbsolutePath();
            if (e.type == T_IMAGE) {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(path, o);
                int s = 1;
                while (o.outWidth / (s * 2) >= 120 && o.outHeight / (s * 2) >= 120) s *= 2;
                o = new BitmapFactory.Options();
                o.inSampleSize = s;
                Bitmap b = BitmapFactory.decodeFile(path, o);
                return b == null ? null : new BitmapDrawable(ctx.getResources(), b);
            }
            if (e.type == T_VIDEO) {
                Bitmap b = ThumbnailUtils.createVideoThumbnail(path, MediaStore.Images.Thumbnails.MINI_KIND);
                return b == null ? null : new BitmapDrawable(ctx.getResources(), b);
            }
            if (e.type == T_APK) {
                PackageManager pm = ctx.getPackageManager();
                PackageInfo pi = pm.getPackageArchiveInfo(path, 0);
                if (pi == null || pi.applicationInfo == null) return null;
                ApplicationInfo ai = pi.applicationInfo;
                ai.sourceDir = path;
                ai.publicSourceDir = path;
                return ai.loadIcon(pm);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
