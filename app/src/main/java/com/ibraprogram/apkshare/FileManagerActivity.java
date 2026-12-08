package com.ibraprogram.apkshare;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.text.InputType;
import android.text.format.Formatter;
import android.view.View;
import android.view.WindowManager;
import android.webkit.MimeTypeMap;
import android.widget.AdapterView;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** مدير ملفات بأزرار كبيرة يناسب شاشة السيارة. */
public class FileManagerActivity extends Activity implements FileJob.Callback {

    public static final String EXTRA_PICK = "pick";      // اختيار ملفات للإرسال
    public static final String EXTRA_RESULT = "paths";
    public static final String EXTRA_PATH = "path";      // فتح مجلد محدد
    public static final String EXTRA_OPEN = "open";      // فتح ملف مباشرة

    private static final int REQ_PERM = 51;
    private static final int REQ_TREE = 52;

    /** الحافظة تبقى حتى لو خرجت من القسم ورجعت. */
    private static final ArrayList<File> clip = new ArrayList<>();
    private static boolean clipMove;

    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final ExecutorService jobExec = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private FileAdapter adapter;
    private GridView grid;
    private TextView pathText, emptyText, selCount, clipText, bPaste;
    private View permPanel, selBar, pasteBar, jobOverlay, bRename;
    private TextView jobTitle, jobFile, jobPct, jobCount;
    private ProgressBar jobBar;

    private File current; // null = الصفحة الرئيسية
    private boolean pickMode;
    private int loadSeq;
    private FileJob job;

    private Storage.Volume pendingVolume;
    private Runnable pendingRetry;

    private final BroadcastReceiver mountReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (current == null) {
                load();
            } else if (Intent.ACTION_MEDIA_UNMOUNTED.equals(i.getAction())
                    || Intent.ACTION_MEDIA_REMOVED.equals(i.getAction())
                    || Intent.ACTION_MEDIA_EJECT.equals(i.getAction())
                    || Intent.ACTION_MEDIA_BAD_REMOVAL.equals(i.getAction())) {
                if (!current.exists()) {
                    current = null;
                    load();
                }
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_files);
        pickMode = getIntent().getBooleanExtra(EXTRA_PICK, false);
        if (pickMode) findViewById(R.id.tabsBar).setVisibility(View.GONE);
        else MainActivity.setupTabs(this, 1);

        grid = findViewById(R.id.grid);
        pathText = findViewById(R.id.pathText);
        emptyText = findViewById(R.id.emptyText);
        permPanel = findViewById(R.id.permPanel);
        selBar = findViewById(R.id.selBar);
        selCount = findViewById(R.id.selCount);
        pasteBar = findViewById(R.id.pasteBar);
        clipText = findViewById(R.id.clipText);
        bPaste = findViewById(R.id.bPaste);
        bRename = findViewById(R.id.bRename);
        jobOverlay = findViewById(R.id.jobOverlay);
        jobTitle = findViewById(R.id.jobTitle);
        jobFile = findViewById(R.id.jobFile);
        jobPct = findViewById(R.id.jobPct);
        jobCount = findViewById(R.id.jobCount);
        jobBar = findViewById(R.id.jobBar);

        adapter = new FileAdapter(this);
        grid.setAdapter(adapter);
        grid.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                onEntryClick(adapter.getItem(pos));
            }
        });
        grid.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> p, View v, int pos, long id) {
                FileAdapter.Entry e = adapter.getItem(pos);
                if (e.volume != null || e.shortcutIcon != 0) return false;
                if (!adapter.isSelectionMode()) adapter.setSelectionMode(true);
                adapter.toggle(e);
                updateBars();
                return true;
            }
        });

        click(R.id.btnUp, new Runnable() {
            @Override
            public void run() {
                goUp();
            }
        });
        click(R.id.btnHome, new Runnable() {
            @Override
            public void run() {
                adapter.setSelectionMode(false);
                current = null;
                load();
            }
        });
        click(R.id.btnRefresh, new Runnable() {
            @Override
            public void run() {
                load();
            }
        });
        click(R.id.btnSelect, new Runnable() {
            @Override
            public void run() {
                if (current == null) {
                    toast(getString(R.string.fm_paste_pick));
                    return;
                }
                adapter.setSelectionMode(!adapter.isSelectionMode());
                updateBars();
            }
        });
        click(R.id.btnNewFolder, new Runnable() {
            @Override
            public void run() {
                newFolder();
            }
        });
        click(R.id.btnGrant, new Runnable() {
            @Override
            public void run() {
                requestAccess();
            }
        });
        click(R.id.bCopy, new Runnable() {
            @Override
            public void run() {
                if (pickMode) finishPick();
                else toClip(false);
            }
        });
        click(R.id.bCut, new Runnable() {
            @Override
            public void run() {
                toClip(true);
            }
        });
        click(R.id.bDelete, new Runnable() {
            @Override
            public void run() {
                confirmDelete();
            }
        });
        click(R.id.bRename, new Runnable() {
            @Override
            public void run() {
                rename();
            }
        });
        click(R.id.bAll, new Runnable() {
            @Override
            public void run() {
                adapter.selectAll();
                updateBars();
            }
        });
        click(R.id.bClose, new Runnable() {
            @Override
            public void run() {
                if (pickMode) {
                    setResult(RESULT_CANCELED);
                    finish();
                    return;
                }
                adapter.setSelectionMode(false);
                updateBars();
            }
        });
        click(R.id.bPaste, new Runnable() {
            @Override
            public void run() {
                paste();
            }
        });
        click(R.id.bClipCancel, new Runnable() {
            @Override
            public void run() {
                clip.clear();
                updateBars();
            }
        });
        click(R.id.jobCancel, new Runnable() {
            @Override
            public void run() {
                if (job != null) job.cancelled = true;
            }
        });

        if (savedInstanceState != null) {
            String p = savedInstanceState.getString("dir");
            if (p != null) current = new File(p);
        } else if (getIntent().hasExtra(EXTRA_PATH)) {
            current = new File(getIntent().getStringExtra(EXTRA_PATH));
        } else if (getIntent().hasExtra(EXTRA_OPEN)) {
            final File f = new File(getIntent().getStringExtra(EXTRA_OPEN));
            current = f.getParentFile();
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    openFile(f);
                }
            }, 400);
        }
        if (pickMode) {
            TextView send = findViewById(R.id.bCopy);
            send.setText(R.string.fm_pick_send);
            send.setCompoundDrawablesWithIntrinsicBounds(0, R.drawable.ic_cloud, 0, 0);
            findViewById(R.id.bCut).setVisibility(View.GONE);
            findViewById(R.id.bDelete).setVisibility(View.GONE);
            findViewById(R.id.bRename).setVisibility(View.GONE);
            findViewById(R.id.btnNewFolder).setVisibility(View.GONE);
            findViewById(R.id.btnSelect).setVisibility(View.GONE);
        }

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_MEDIA_MOUNTED);
        f.addAction(Intent.ACTION_MEDIA_UNMOUNTED);
        f.addAction(Intent.ACTION_MEDIA_REMOVED);
        f.addAction(Intent.ACTION_MEDIA_EJECT);
        f.addAction(Intent.ACTION_MEDIA_BAD_REMOVAL);
        f.addDataScheme("file");
        registerReceiver(mountReceiver, f);
    }

    private void finishPick() {
        List<File> sel = adapter.getSelected();
        ArrayList<String> paths = new ArrayList<>();
        for (File f : sel) if (f.isFile()) paths.add(f.getAbsolutePath());
        if (paths.isEmpty()) {
            toast(getString(R.string.tr_files_only));
            return;
        }
        setResult(RESULT_OK, new Intent().putExtra(EXTRA_RESULT, paths.toArray(new String[0])));
        finish();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!pickMode) getSharedPreferences("ibra_apk_share", MODE_PRIVATE).edit().putString("tab", "files").apply();
        if (Storage.hasAccess(this)) {
            permPanel.setVisibility(View.GONE);
            if (job == null) load();
        } else {
            permPanel.setVisibility(View.VISIBLE);
            adapter.setItems(new ArrayList<FileAdapter.Entry>());
            pathText.setText(R.string.fm_title);
        }
        updateBars();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (current != null) out.putString("dir", current.getAbsolutePath());
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try {
            unregisterReceiver(mountReceiver);
        } catch (Exception ignored) {
        }
        adapter.shutdown();
        bg.shutdown();
        jobExec.shutdown(); // العملية الجارية تكمل حتى النهاية
    }

    @Override
    public void onBackPressed() {
        if (jobOverlay.getVisibility() == View.VISIBLE) return;
        if (adapter.isSelectionMode()) {
            adapter.setSelectionMode(false);
            updateBars();
            return;
        }
        if (current != null) {
            goUp();
            return;
        }
        finish();
        overridePendingTransition(0, 0);
    }

    private void click(int id, final Runnable r) {
        findViewById(id).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                r.run();
            }
        });
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    // ===================== الصلاحيات =====================

    private void requestAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                } catch (Exception e2) {
                    openAppSettings();
                }
            }
        } else if (Build.VERSION.SDK_INT >= 23) {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_PERM);
        }
    }

    private void openAppSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
            toast(getString(R.string.fm_perm_settings));
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERM) return;
        if (Storage.hasAccess(this)) {
            permPanel.setVisibility(View.GONE);
            load();
        } else if (Build.VERSION.SDK_INT >= 23
                && !shouldShowRequestPermissionRationale(Manifest.permission.READ_EXTERNAL_STORAGE)) {
            openAppSettings(); // رُفض نهائياً
        }
    }

    /** يتأكد من إمكانية الكتابة في المجلد، ويطلب إذن الفلاش/الكارت إذا لزم. */
    private boolean ensureWritable(File dir, Runnable retry) {
        int w = Storage.checkWritable(this, dir);
        if (w == Storage.WRITE_OK) return true;
        if (w == Storage.WRITE_NEED_SAF) {
            requestVolumeAccess(Storage.volumeOf(this, dir), retry);
        } else {
            toast(getString(R.string.fm_readonly));
        }
        return false;
    }

    private void requestVolumeAccess(final Storage.Volume v, final Runnable retry) {
        if (v == null) {
            toast(getString(R.string.fm_readonly));
            return;
        }
        pendingVolume = v;
        pendingRetry = retry;
        new AlertDialog.Builder(this, R.style.IbraDialog)
                .setTitle(getString(R.string.fm_saf_title, v.title))
                .setMessage(getString(R.string.fm_saf_desc, v.title))
                .setPositiveButton(R.string.fm_continue, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        launchTreePicker(v);
                    }
                })
                .setNegativeButton(R.string.fm_cancel, null)
                .show();
    }

    @SuppressWarnings("deprecation")
    private void launchTreePicker(Storage.Volume v) {
        Intent i = null;
        if (Build.VERSION.SDK_INT >= 24 && Build.VERSION.SDK_INT < 29) {
            try {
                StorageManager sm = (StorageManager) getSystemService(STORAGE_SERVICE);
                StorageVolume sv = sm.getStorageVolume(v.root);
                if (sv != null && !sv.isPrimary()) i = sv.createAccessIntent(null);
            } catch (Exception ignored) {
            }
        }
        if (i != null) {
            try {
                startActivityForResult(i, REQ_TREE);
                return;
            } catch (Exception ignored) {
            }
        }
        Intent t = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        t.putExtra("android.content.extra.SHOW_ADVANCED", true);
        t.putExtra("android.content.extra.FANCY", true);
        t.putExtra("android.provider.extra.SHOW_ADVANCED", true);
        try {
            startActivityForResult(t, REQ_TREE);
        } catch (ActivityNotFoundException e) {
            toast(getString(R.string.fm_readonly));
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_TREE) return;
        Storage.Volume v = pendingVolume;
        Runnable retry = pendingRetry;
        pendingVolume = null;
        pendingRetry = null;
        if (resultCode != RESULT_OK || data == null || data.getData() == null || v == null) return;
        Uri tree = data.getData();
        try {
            int flags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            if (flags == 0) flags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
            getContentResolver().takePersistableUriPermission(tree, flags);
        } catch (Exception ignored) {
        }
        // تأكد أنه اختار نفس الفلاش/الكارت
        try {
            String id = DocumentsContract.getTreeDocumentId(tree);
            String uuid = id.contains(":") ? id.substring(0, id.indexOf(':')) : id;
            String name = v.root.getName();
            boolean nameIsUuid = name.matches("[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}") || name.matches("[0-9A-Fa-f]{8,16}");
            if (nameIsUuid && !uuid.equalsIgnoreCase(name)) {
                toast(getString(R.string.fm_saf_wrong, v.title));
                return;
            }
            if ("primary".equalsIgnoreCase(uuid) && v.kind != Storage.KIND_INTERNAL) {
                toast(getString(R.string.fm_saf_wrong, v.title));
                return;
            }
        } catch (Exception ignored) {
        }
        Storage.saveTree(this, v, tree);
        toast(getString(R.string.fm_saf_ok));
        if (retry != null) retry.run();
    }

    // ===================== العرض =====================

    private void load() {
        if (!Storage.hasAccess(this)) return;
        final int seq = ++loadSeq;
        final File dir = current;
        emptyText.setText(R.string.fm_loading);
        emptyText.setVisibility(View.VISIBLE);
        updatePath();
        bg.execute(new Runnable() {
            @Override
            public void run() {
                final List<FileAdapter.Entry> list = dir == null ? rootEntries() : listDir(dir);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (seq != loadSeq || isFinishing()) return;
                        if (list == null) { // المجلد لم يعد موجوداً (فُصل الفلاش)
                            current = null;
                            load();
                            return;
                        }
                        adapter.setItems(list);
                        grid.setSelection(0);
                        emptyText.setText(R.string.fm_empty);
                        emptyText.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
                        updatePath();
                        updateBars();
                    }
                });
            }
        });
    }

    private List<FileAdapter.Entry> rootEntries() {
        List<FileAdapter.Entry> out = new ArrayList<>();
        for (Storage.Volume v : Storage.volumes(this)) {
            FileAdapter.Entry e = new FileAdapter.Entry();
            e.volume = v;
            e.file = v.root;
            e.name = v.title;
            e.dir = true;
            out.add(e);
        }
        @SuppressWarnings("deprecation")
        File dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        if (dl != null && dl.isDirectory()) {
            FileAdapter.Entry e = new FileAdapter.Entry();
            e.file = dl;
            e.name = getString(R.string.fm_downloads);
            e.dir = true;
            e.shortcutIcon = R.drawable.ic_v_download;
            out.add(e);
        }
        return out;
    }

    private List<FileAdapter.Entry> listDir(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return dir.isDirectory() ? new ArrayList<FileAdapter.Entry>() : null;
        List<FileAdapter.Entry> out = new ArrayList<>();
        for (File f : files) {
            String n = f.getName();
            if (n.startsWith(".")) continue;
            FileAdapter.Entry e = new FileAdapter.Entry();
            e.file = f;
            e.name = n;
            e.dir = f.isDirectory();
            e.size = e.dir ? 0 : f.length();
            e.modified = f.lastModified();
            e.type = e.dir ? FileAdapter.T_FOLDER : FileAdapter.typeOf(n);
            out.add(e);
        }
        final Collator col = Collator.getInstance();
        Collections.sort(out, new Comparator<FileAdapter.Entry>() {
            @Override
            public int compare(FileAdapter.Entry a, FileAdapter.Entry b) {
                if (a.dir != b.dir) return a.dir ? -1 : 1;
                return col.compare(a.name, b.name);
            }
        });
        return out;
    }

    private void updatePath() {
        if (current == null) {
            pathText.setText(R.string.fm_title);
            return;
        }
        Storage.Volume v = Storage.volumeOf(this, current);
        String p = current.getAbsolutePath();
        if (v != null) {
            String rel = p.length() > v.path.length() ? p.substring(v.path.length() + 1) : "";
            String sep = "\u200F  ›  \u200F";
            pathText.setText(rel.isEmpty() ? v.title : v.title + sep + rel.replace("/", sep));
        } else {
            pathText.setText(p);
        }
    }

    private void updateBars() {
        if (pickMode && current != null && !adapter.isSelectionMode()) adapter.setSelectionMode(true);
        if (pickMode && current == null && adapter.isSelectionMode()) adapter.setSelectionMode(false);
        boolean sel = adapter.isSelectionMode();
        selBar.setVisibility(sel ? View.VISIBLE : View.GONE);
        if (sel) {
            int n = adapter.selectedCount();
            selCount.setText(n == 0 ? getString(pickMode ? R.string.fm_pick_hint : R.string.fm_select_hint) : getString(R.string.fm_selected_fmt, n));
            bRename.setEnabled(n == 1);
            bRename.setAlpha(n == 1 ? 1f : 0.4f);
        }
        boolean showClip = !sel && !clip.isEmpty() && !pickMode;
        pasteBar.setVisibility(showClip ? View.VISIBLE : View.GONE);
        if (showClip) {
            clipText.setText(getString(clipMove ? R.string.fm_clip_move_fmt : R.string.fm_clip_copy_fmt, clip.size()));
            boolean can = current != null;
            bPaste.setEnabled(can);
            bPaste.setAlpha(can ? 1f : 0.45f);
            bPaste.setText(can ? R.string.fm_paste : R.string.fm_paste_pick);
        }
    }

    private void goUp() {
        adapter.setSelectionMode(false);
        if (current == null) {
            finish();
            overridePendingTransition(0, 0);
            return;
        }
        if (Storage.isVolumeRoot(this, current)) {
            current = null;
        } else {
            File p = current.getParentFile();
            current = (p == null || !p.canRead()) ? null : p;
        }
        load();
    }

    private void onEntryClick(FileAdapter.Entry e) {
        if (pickMode && e.dir) {
            adapter.setSelectionMode(false);
            current = e.file;
            load();
            return;
        }
        if (adapter.isSelectionMode() && e.volume == null && e.shortcutIcon == 0) {
            adapter.toggle(e);
            updateBars();
            return;
        }
        if (e.dir) {
            current = e.file;
            load();
            return;
        }
        openFile(e.file);
    }

    // ===================== فتح الملفات =====================

    public static String mimeOf(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".apk") || n.endsWith(".apks") || n.endsWith(".zip")) return ApkUtils.mimeFor(n);
        int dot = n.lastIndexOf('.');
        if (dot >= 0) {
            String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(n.substring(dot + 1));
            if (m != null) return m;
            switch (n.substring(dot + 1)) {
                case "mkv": return "video/x-matroska";
                case "ts": return "video/mp2t";
                case "flac": return "audio/flac";
                case "opus": return "audio/ogg";
            }
        }
        return "*/*";
    }

    @SuppressWarnings("deprecation")
    private void openFile(File f) {
        String mime = mimeOf(f.getName());
        Uri uri = Build.VERSION.SDK_INT < 24 ? Uri.fromFile(f) : ApkProvider.fileUri(this, f);
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri, mime);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (ApkUtils.MIME_APK.equals(mime) && Build.VERSION.SDK_INT >= 26
                && !getPackageManager().canRequestPackageInstalls()) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName())));
                return;
            } catch (Exception ignored) {
            }
        }
        try {
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            if (!"*/*".equals(mime)) {
                try {
                    Intent any = new Intent(Intent.ACTION_VIEW);
                    any.setDataAndType(uri, "*/*");
                    any.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(any, f.getName()));
                    return;
                } catch (Exception ignored) {
                }
            }
            toast(getString(R.string.fm_no_app));
        } catch (Exception e) {
            toast(getString(R.string.fm_failed_fmt, String.valueOf(e.getMessage())));
        }
    }

    // ===================== العمليات =====================

    private void toClip(boolean move) {
        List<File> s = adapter.getSelected();
        if (s.isEmpty()) {
            toast(getString(R.string.fm_select_hint));
            return;
        }
        clip.clear();
        clip.addAll(s);
        clipMove = move;
        adapter.setSelectionMode(false);
        updateBars();
    }

    private void paste() {
        final File dest = current;
        if (dest == null || clip.isEmpty()) return;
        final List<File> src = new ArrayList<>(clip);
        final boolean move = clipMove;

        // منع النسخ داخل نفسه
        String d = dest.getAbsolutePath() + "/";
        for (File s : src) {
            if (d.startsWith(s.getAbsolutePath() + "/")) {
                toast(getString(R.string.fm_into_itself));
                return;
            }
        }
        Runnable retry = new Runnable() {
            @Override
            public void run() {
                paste();
            }
        };
        if (!ensureWritable(dest, retry)) return;
        if (move) {
            File sp = src.get(0).getParentFile();
            if (sp != null && !sp.getAbsolutePath().equals(dest.getAbsolutePath()) && !ensureWritable(sp, retry))
                return;
        }

        int conflicts = 0;
        for (File s : src) {
            File p = s.getParentFile();
            boolean same = p != null && p.getAbsolutePath().equals(dest.getAbsolutePath());
            if (!same && new File(dest, s.getName()).exists()) conflicts++;
        }
        if (conflicts == 0) {
            startJob(move ? FileJob.MOVE : FileJob.COPY, src, dest, FileJob.KEEP_BOTH);
            return;
        }
        final String[] opts = {getString(R.string.fm_keep_both), getString(R.string.fm_replace), getString(R.string.fm_skip)};
        final int[] pol = {FileJob.KEEP_BOTH, FileJob.REPLACE, FileJob.SKIP};
        new AlertDialog.Builder(this, R.style.IbraDialog)
                .setTitle(getString(R.string.fm_conflict_title) + "\n" + getString(R.string.fm_conflict_msg, conflicts))
                .setItems(opts, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dlg, int which) {
                        startJob(move ? FileJob.MOVE : FileJob.COPY, src, dest, pol[which]);
                    }
                })
                .setNegativeButton(R.string.fm_cancel, null)
                .show();
    }

    private void confirmDelete() {
        final List<File> sel = adapter.getSelected();
        if (sel.isEmpty() || current == null) {
            toast(getString(R.string.fm_select_hint));
            return;
        }
        if (!ensureWritable(current, new Runnable() {
            @Override
            public void run() {
                confirmDelete();
            }
        })) return;
        new AlertDialog.Builder(this, R.style.IbraDialog)
                .setTitle(getString(R.string.fm_delete_title, sel.size()))
                .setMessage(R.string.fm_delete_msg)
                .setPositiveButton(R.string.fm_delete, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        adapter.setSelectionMode(false);
                        startJob(FileJob.DELETE, sel, null, 0);
                    }
                })
                .setNegativeButton(R.string.fm_cancel, null)
                .show();
    }

    private void startJob(int op, List<File> src, File dest, int policy) {
        job = new FileJob(this, op, src, dest, policy, this);
        jobTitle.setText(op == FileJob.DELETE ? R.string.fm_deleting : op == FileJob.MOVE ? R.string.fm_moving : R.string.fm_copying);
        jobFile.setText("");
        jobPct.setText("");
        jobCount.setText("");
        jobBar.setProgress(0);
        jobOverlay.setVisibility(View.VISIBLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        jobExec.execute(job);
    }

    @Override
    public void onProgress(final FileJob j) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (j != job) return;
                jobFile.setText(j.current);
                if (j.op == FileJob.DELETE) {
                    int pct = j.totalFiles > 0 ? (int) (100L * j.doneFiles / j.totalFiles) : 0;
                    jobBar.setProgress(pct * 10);
                    jobPct.setText(pct + "٪");
                } else {
                    int per = j.totalBytes > 0 ? (int) (1000L * j.doneBytes / j.totalBytes) : 0;
                    jobBar.setProgress(Math.min(per, 1000));
                    jobPct.setText(getString(R.string.fm_progress_fmt, per / 10,
                            "\u200E" + Formatter.formatShortFileSize(FileManagerActivity.this, j.doneBytes) + "\u200E",
                            "\u200E" + Formatter.formatShortFileSize(FileManagerActivity.this, j.totalBytes) + "\u200E"));
                }
                jobCount.setText(getString(R.string.fm_files_fmt, Math.min(j.doneFiles + 1, Math.max(j.totalFiles, 1)),
                        Math.max(j.totalFiles, 1)));
            }
        });
    }

    @Override
    public void onDone(final FileJob j) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (j != job) return;
                job = null;
                jobOverlay.setVisibility(View.GONE);
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                if (j.op == FileJob.MOVE && !j.wasCancelled) clip.clear();
                if (j.wasCancelled) {
                    toast(getString(R.string.fm_cancelled));
                } else if (j.errors > 0) {
                    new AlertDialog.Builder(FileManagerActivity.this, R.style.IbraDialog)
                            .setMessage(getString(R.string.fm_done_errors_fmt, j.errors, String.valueOf(j.lastError)))
                            .setPositiveButton(R.string.ok, null)
                            .show();
                } else {
                    toast(getString(j.op == FileJob.DELETE ? R.string.fm_done_delete
                            : j.op == FileJob.MOVE ? R.string.fm_done_move : R.string.fm_done_copy));
                }
                adapter.setSelectionMode(false);
                load();
            }
        });
    }

    // ===================== تسمية ومجلد جديد =====================

    private EditText nameInput(String value) {
        EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_TEXT);
        et.setSingleLine(true);
        et.setTextSize(19);
        et.setTextColor(getResources().getColor(R.color.text));
        et.setHintTextColor(getResources().getColor(R.color.muted));
        et.setHint(R.string.fm_name_hint);
        et.setText(value);
        return et;
    }

    private View padded(View v) {
        FrameLayout f = new FrameLayout(this);
        int p = (int) (22 * getResources().getDisplayMetrics().density);
        f.setPadding(p, p / 2, p, 0);
        f.addView(v);
        return f;
    }

    private boolean validName(String n) {
        return !n.isEmpty() && !n.equals(".") && !n.equals("..") && !n.contains("/") && !n.contains("\\")
                && !n.contains(":") && !n.contains("*") && !n.contains("?") && !n.contains("\"")
                && !n.contains("<") && !n.contains(">") && !n.contains("|");
    }

    private void newFolder() {
        final File dir = current;
        if (dir == null) {
            toast(getString(R.string.fm_paste_pick));
            return;
        }
        if (!ensureWritable(dir, new Runnable() {
            @Override
            public void run() {
                newFolder();
            }
        })) return;
        final EditText et = nameInput(getString(R.string.fm_new_folder));
        et.selectAll();
        new AlertDialog.Builder(this, R.style.IbraDialog)
                .setTitle(R.string.fm_new_folder_title)
                .setView(padded(et))
                .setPositiveButton(R.string.fm_done_btn, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        final String n = et.getText().toString().trim();
                        if (!validName(n)) {
                            toast(getString(R.string.fm_name_invalid));
                            return;
                        }
                        if (new File(dir, n).exists()) {
                            toast(getString(R.string.fm_name_exists));
                            return;
                        }
                        bg.execute(new Runnable() {
                            @Override
                            public void run() {
                                final boolean ok = Storage.mkdir(FileManagerActivity.this, dir, n);
                                ui.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (!ok) toast(getString(R.string.fm_readonly));
                                        load();
                                    }
                                });
                            }
                        });
                    }
                })
                .setNegativeButton(R.string.fm_cancel, null)
                .show();
    }

    private void rename() {
        List<File> sel = adapter.getSelected();
        if (sel.size() != 1 || current == null) return;
        final File f = sel.get(0);
        if (!ensureWritable(current, new Runnable() {
            @Override
            public void run() {
                rename();
            }
        })) return;
        final EditText et = nameInput(f.getName());
        int dot = f.getName().lastIndexOf('.');
        if (!f.isDirectory() && dot > 0) et.setSelection(0, dot);
        else et.selectAll();
        new AlertDialog.Builder(this, R.style.IbraDialog)
                .setTitle(R.string.fm_rename_title)
                .setView(padded(et))
                .setPositiveButton(R.string.fm_done_btn, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        final String n = et.getText().toString().trim();
                        if (n.equals(f.getName())) return;
                        if (!validName(n)) {
                            toast(getString(R.string.fm_name_invalid));
                            return;
                        }
                        if (new File(f.getParentFile(), n).exists()) {
                            toast(getString(R.string.fm_name_exists));
                            return;
                        }
                        bg.execute(new Runnable() {
                            @Override
                            public void run() {
                                final boolean ok = Storage.rename(FileManagerActivity.this, f, n);
                                ui.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (!ok) toast(getString(R.string.fm_readonly));
                                        adapter.setSelectionMode(false);
                                        load();
                                    }
                                });
                            }
                        });
                    }
                })
                .setNegativeButton(R.string.fm_cancel, null)
                .show();
    }
}
