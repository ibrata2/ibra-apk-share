package com.ibraprogram.apkshare;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.text.format.DateFormat;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.io.File;
import java.util.ArrayList;
import java.util.Date;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** تبويب النقل: استقبال/إرسال بالواي فاي، وإرسال/استلام بالسحابة برمز. */
public class TransferActivity extends Activity {

    public static final String EXTRA_CLOUD_PATHS = "cloud_paths";
    private static final int REQ_PICK = 61;
    private static final int REQ_NOTIF = 62;

    private static final long[] DURATIONS = {10 * 60000L, 20 * 60000L, 60 * 60000L, 6 * 3600000L, 24 * 3600000L};
    private static final int[] DURATION_NAMES = {R.string.tr_d10, R.string.tr_d20, R.string.tr_d60, R.string.tr_d6h, R.string.tr_d24h};

    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private View wifiOn, overlay;
    private TextView btnWifi, addrText, pinText, eventText, wifiHint, sendsTitle;
    private TextView trTitle, trFile, trPct;
    private ProgressBar trBar;
    private ImageView qrImage;
    private LinearLayout sendsList;
    private volatile boolean cancelled;
    private String shownAddr;
    private String wifiState = "";
    private String sendsSig = null;
    private final List<TextView> leftViews = new ArrayList<>();
    private final List<CloudSends.Send> shownSends = new ArrayList<>();

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            refreshSends();
            refreshWifi();
            ui.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_transfer);
        MainActivity.setupTabs(this, 2);

        wifiOn = findViewById(R.id.wifiOn);
        overlay = findViewById(R.id.trOverlay);
        btnWifi = findViewById(R.id.btnWifi);
        addrText = findViewById(R.id.addrText);
        pinText = findViewById(R.id.pinText);
        eventText = findViewById(R.id.eventText);
        wifiHint = findViewById(R.id.wifiHint);
        qrImage = findViewById(R.id.qrImage);
        sendsTitle = findViewById(R.id.sendsTitle);
        sendsList = findViewById(R.id.sendsList);
        trTitle = findViewById(R.id.trTitle);
        trFile = findViewById(R.id.trFile);
        trPct = findViewById(R.id.trPct);
        trBar = findViewById(R.id.trBar);

        // شاشة عريضة (السيارة): البطاقتين جنب بعض
        android.content.res.Configuration cfg = getResources().getConfiguration();
        if (cfg.screenWidthDp >= 600 && cfg.screenWidthDp > cfg.screenHeightDp) {
            LinearLayout cards = findViewById(R.id.cards);
            cards.setOrientation(LinearLayout.HORIZONTAL);
            for (int id : new int[]{R.id.cardWifi, R.id.cardCloud}) {
                View v = findViewById(id);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                int m = (int) (4 * getResources().getDisplayMetrics().density);
                lp.setMargins(m, m, m, m);
                v.setLayoutParams(lp);
            }
        }

        btnWifi.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleWifi();
            }
        });
        findViewById(R.id.btnReceived).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openReceived();
            }
        });
        findViewById(R.id.btnCloudSend).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivityForResult(new Intent(TransferActivity.this, FileManagerActivity.class)
                        .putExtra(FileManagerActivity.EXTRA_PICK, true), REQ_PICK);
            }
        });
        findViewById(R.id.btnCloudReceive).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                askCode();
            }
        });
        findViewById(R.id.trCancel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cancelled = true;
            }
        });

        ServerService.uiListener = new Runnable() {
            @Override
            public void run() {
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        refreshWifi();
                    }
                });
            }
        };
        CloudSends.cleanup(this);
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    private void handleIntent(Intent i) {
        if (i == null) return;
        String[] paths = i.getStringArrayExtra(EXTRA_CLOUD_PATHS);
        if (paths != null && paths.length > 0) {
            i.removeExtra(EXTRA_CLOUD_PATHS);
            List<File> fs = new ArrayList<>();
            for (String p : paths) fs.add(new File(p));
            askSendOptions(fs);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        getSharedPreferences("ibra_apk_share", MODE_PRIVATE).edit().putString("tab", "transfer").apply();
        ui.post(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        ui.removeCallbacks(tick);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (ServerService.uiListener != null) ServerService.uiListener = null;
        bg.shutdown();
    }

    @Override
    public void onBackPressed() {
        if (overlay.getVisibility() == View.VISIBLE) return;
        super.onBackPressed();
        overridePendingTransition(0, 0);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private static String size(Activity a, long b) {
        return "‎" + Formatter.formatShortFileSize(a, b) + "‎";
    }

    // ===================== الواي فاي =====================

    private void toggleWifi() {
        if (ServerService.isRunning()) {
            ServerService.stop(this);
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    refreshWifi();
                }
            }, 300);
            return;
        }
        if (!Storage.hasAccess(this)) {
            toast(getString(R.string.fm_perm_title));
            startActivity(new Intent(this, FileManagerActivity.class));
            return;
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
        }
        try {
            ServerService.start(this);
        } catch (Exception e) {
            toast(getString(R.string.fm_failed_fmt, String.valueOf(e.getMessage())));
        }
    }

    private void refreshWifi() {
        ShareServer s = ServerService.server;
        boolean on = s != null && s.isRunning();
        String state = on + "|" + (on ? ServerService.addressText(s) + "|" + s.pin : "") + "|" + ServerService.lastEvent + "|" + ServerService.error;
        if (state.equals(wifiState)) return;   // لا تغيير: لا نعيد الرسم
        wifiState = state;
        btnWifi.setText(on ? R.string.tr_stop : R.string.tr_start);
        btnWifi.setBackgroundResource(on ? R.drawable.bg_btn_red : R.drawable.bg_btn_green);
        wifiOn.setVisibility(on ? View.VISIBLE : View.GONE);
        if (!on) {
            shownAddr = null;
            if (ServerService.error != null) {
                toast(getString(R.string.fm_failed_fmt, ServerService.error));
                ServerService.error = null;
            }
            return;
        }
        String addr = ServerService.addressText(s);
        if (addr == null) {
            addrText.setText(R.string.tr_no_wifi_short);
            pinText.setText(s.pin);
            qrImage.setVisibility(View.GONE);
            wifiHint.setText(R.string.tr_no_wifi);
        } else {
            addrText.setText(addr);
            pinText.setText(s.pin);
            wifiHint.setText(R.string.tr_wifi_hint);
            String url = "http://" + addr + "/#pin=" + s.pin;
            if (!url.equals(shownAddr)) {
                shownAddr = url;
                Bitmap qr = qr(url, dp(140));
                qrImage.setImageBitmap(qr);
                qrImage.setVisibility(qr == null ? View.GONE : View.VISIBLE);
            }
        }
        String ev = ServerService.lastEvent;
        eventText.setText(ev == null ? "" : ev);
    }

    private static Bitmap qr(String text, int size) {
        try {
            Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
            hints.put(EncodeHintType.MARGIN, 1);
            BitMatrix m = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints);
            int w = m.getWidth(), h = m.getHeight();
            int[] px = new int[w * h];
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++) px[y * w + x] = m.get(x, y) ? Color.BLACK : Color.WHITE;
            return Bitmap.createBitmap(px, w, h, Bitmap.Config.RGB_565);
        } catch (Throwable t) {
            return null;
        }
    }

    private void openReceived() {
        File d = ShareServer.receiveDir();
        startActivity(new Intent(this, FileManagerActivity.class).putExtra(FileManagerActivity.EXTRA_PATH, d.getAbsolutePath()));
    }

    // ===================== السحابة: إرسال =====================

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK && resultCode == RESULT_OK && data != null) {
            String[] paths = data.getStringArrayExtra(FileManagerActivity.EXTRA_RESULT);
            if (paths == null || paths.length == 0) return;
            List<File> fs = new ArrayList<>();
            for (String p : paths) {
                File f = new File(p);
                if (f.isFile()) fs.add(f);
            }
            if (fs.isEmpty()) {
                toast(getString(R.string.tr_files_only));
                return;
            }
            askSendOptions(fs);
        }
    }

    private void askSendOptions(final List<File> files) {
        long total = 0;
        for (File f : files) total += f.length();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        box.setPadding(dp(22), dp(6), dp(22), 0);

        TextView sum = new TextView(this);
        sum.setText(getString(R.string.tr_send_summary, files.size(), size(this, total)));
        sum.setTextColor(getResources().getColor(R.color.green));
        sum.setTextSize(16);
        box.addView(sum);

        TextView l = new TextView(this);
        l.setText(R.string.tr_expire_label);
        l.setTextColor(getResources().getColor(R.color.text));
        l.setTextSize(15);
        l.setPadding(0, dp(12), 0, dp(4));
        box.addView(l);

        final RadioGroup rg = new RadioGroup(this);
        for (int i = 0; i < DURATIONS.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(1000 + i);
            rb.setText(DURATION_NAMES[i]);
            rb.setTextColor(getResources().getColor(R.color.text));
            rb.setTextSize(16);
            rb.setButtonTintList(android.content.res.ColorStateList.valueOf(getResources().getColor(R.color.green)));
            rb.setMinHeight(dp(44));
            rg.addView(rb);
        }
        rg.check(1001);
        box.addView(rg);

        final CheckBox once = new CheckBox(this);
        once.setText(R.string.tr_once);
        once.setChecked(true);
        once.setTextColor(getResources().getColor(R.color.text));
        once.setTextSize(15);
        once.setButtonTintList(android.content.res.ColorStateList.valueOf(getResources().getColor(R.color.green)));
        once.setPadding(0, dp(8), 0, dp(8));
        box.addView(once);

        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(box);
        new AlertDialog.Builder(this, R.style.IbraDialog)
                .setTitle(R.string.tr_send_title)
                .setView(sv)
                .setPositiveButton(R.string.tr_upload, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        int idx = Math.max(0, rg.getCheckedRadioButtonId() - 1000);
                        upload(files, DURATIONS[Math.min(idx, DURATIONS.length - 1)], once.isChecked());
                    }
                })
                .setNegativeButton(R.string.fm_cancel, null)
                .show();
    }

    private void showOverlay(int title) {
        cancelled = false;
        trTitle.setText(title);
        trFile.setText("");
        trPct.setText("");
        trBar.setProgress(0);
        overlay.setVisibility(View.VISIBLE);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void hideOverlay() {
        overlay.setVisibility(View.GONE);
        getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private final CloudClient.Progress progress = new CloudClient.Progress() {
        long last;

        @Override
        public boolean onProgress(final String file, final long done, final long total) {
            long now = System.currentTimeMillis();
            if (now - last > 150 || done >= total) {
                last = now;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        trFile.setText(file);
                        int per = total > 0 ? (int) (1000L * done / total) : 0;
                        trBar.setProgress(Math.min(1000, per));
                        trPct.setText(getString(R.string.fm_progress_fmt, per / 10, size(TransferActivity.this, done), size(TransferActivity.this, total)));
                    }
                });
            }
            return !cancelled;
        }
    };

    private void upload(final List<File> files, final long duration, final boolean once) {
        showOverlay(R.string.tr_uploading);
        bg.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final long expires = System.currentTimeMillis() + duration;
                    final String code = CloudClient.upload(files, expires, once, progress);
                    CloudSends.Send s = new CloudSends.Send();
                    s.code = code;
                    s.expires = expires;
                    s.once = once;
                    StringBuilder n = new StringBuilder();
                    for (File f : files) {
                        if (n.length() > 0) n.append("، ");
                        n.append(f.getName());
                    }
                    s.names = n.toString();
                    CloudSends.add(TransferActivity.this, s);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            hideOverlay();
                            refreshSends();
                            showCode(code, expires);
                        }
                    });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            hideOverlay();
                            if (!cancelled) toast(getString(R.string.tr_net_error, String.valueOf(e.getMessage())));
                        }
                    });
                }
            }
        });
    }

    private void showCode(final String code, long expires) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(20), dp(10), dp(20), 0);
        TextView c = new TextView(this);
        c.setText(code.substring(0, 3) + " " + code.substring(3));
        c.setTextSize(50);
        c.setTypeface(Typeface.DEFAULT_BOLD);
        c.setTextColor(getResources().getColor(R.color.green));
        c.setTextDirection(View.TEXT_DIRECTION_LTR);
        c.setGravity(Gravity.CENTER);
        box.addView(c);
        TextView t = new TextView(this);
        t.setText(getString(R.string.tr_code_until, DateFormat.getTimeFormat(this).format(new Date(expires))));
        t.setTextColor(getResources().getColor(R.color.muted));
        t.setTextSize(15);
        t.setGravity(Gravity.CENTER);
        box.addView(t);
        new AlertDialog.Builder(this, R.style.IbraDialog)
                .setTitle(R.string.tr_code_title)
                .setView(box)
                .setPositiveButton(R.string.fm_done_btn, null)
                .setNeutralButton(R.string.tr_copy_code, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                        cm.setPrimaryClip(ClipData.newPlainText("code", code));
                        toast(getString(R.string.tr_copied));
                    }
                })
                .setNegativeButton(R.string.act_share, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        Intent i = new Intent(Intent.ACTION_SEND);
                        i.setType("text/plain");
                        i.putExtra(Intent.EXTRA_TEXT, getString(R.string.tr_share_code_text, code));
                        try {
                            startActivity(Intent.createChooser(i, getString(R.string.share_title)));
                        } catch (Exception ignored) {
                        }
                    }
                })
                .show();
    }

    private String remaining(long expires, long now) {
        long left = Math.max(0, (expires - now) / 1000);
        return left >= 3600 ? String.format(java.util.Locale.ROOT, "%d:%02d:%02d", left / 3600, (left % 3600) / 60, left % 60)
                : String.format(java.util.Locale.ROOT, "%d:%02d", left / 60, left % 60);
    }

    private String leftText(CloudSends.Send s, long now) {
        return getString(R.string.tr_left_fmt, "\u200E" + remaining(s.expires, now) + "\u200E")
                + (s.once ? "  •  " + getString(R.string.tr_once_short) : "") + "\n" + s.names;
    }

    private void refreshSends() {
        long now = System.currentTimeMillis();
        List<CloudSends.Send> active = new ArrayList<>();
        StringBuilder sig = new StringBuilder();
        for (CloudSends.Send s : CloudSends.list(this)) {
            if (s.expires <= now) continue;
            active.add(s);
            sig.append(s.code).append(',');
        }
        if (sig.toString().equals(sendsSig)) {
            // نفس القائمة: نحدّث العد التنازلي فقط
            for (int i = 0; i < leftViews.size() && i < shownSends.size(); i++) {
                leftViews.get(i).setText(leftText(shownSends.get(i), now));
            }
            return;
        }
        sendsSig = sig.toString();
        sendsList.removeAllViews();
        leftViews.clear();
        shownSends.clear();
        for (final CloudSends.Send s : active) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundResource(R.drawable.bg_btn_ghost);
            row.setPadding(dp(12), dp(8), dp(8), dp(8));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(8);
            row.setLayoutParams(lp);

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView code = new TextView(this);
            code.setText("\u200E" + s.code.substring(0, 3) + " " + s.code.substring(3));
            code.setTextSize(26);
            code.setTypeface(Typeface.DEFAULT_BOLD);
            code.setTextColor(getResources().getColor(R.color.green));
            col.addView(code);
            TextView info = new TextView(this);
            info.setText(leftText(s, now));
            info.setTextColor(getResources().getColor(R.color.muted));
            info.setTextSize(13);
            info.setMaxLines(2);
            info.setEllipsize(android.text.TextUtils.TruncateAt.END);
            col.addView(info);
            row.addView(col);
            leftViews.add(info);
            shownSends.add(s);

            TextView del = new TextView(this);
            del.setText(R.string.fm_delete);
            del.setTextColor(Color.WHITE);
            del.setTextSize(15);
            del.setGravity(Gravity.CENTER);
            del.setBackgroundResource(R.drawable.bg_btn_red);
            del.setLayoutParams(new LinearLayout.LayoutParams(dp(84), dp(52)));
            del.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    deleteSend(s.code);
                }
            });
            row.addView(del);
            sendsList.addView(row);
        }
        sendsTitle.setVisibility(active.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void deleteSend(final String code) {
        bg.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    CloudClient.delete(code);
                    CloudSends.remove(TransferActivity.this, code);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            toast(getString(R.string.fm_done_delete));
                            refreshSends();
                        }
                    });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            toast(getString(R.string.tr_net_error, String.valueOf(e.getMessage())));
                        }
                    });
                }
            }
        });
    }

    // ===================== السحابة: استلام =====================

    private void askCode() {
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
        et.setTextSize(38);
        et.setGravity(Gravity.CENTER);
        et.setLetterSpacing(0.3f);
        et.setTextColor(getResources().getColor(R.color.text));
        et.setHint("000000");
        et.setHintTextColor(0x448EA3CF);
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(22), dp(6), dp(22), 0);
        box.addView(et, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        final AlertDialog d = new AlertDialog.Builder(this, R.style.IbraDialog)
                .setTitle(R.string.tr_enter_code)
                .setView(box)
                .setPositiveButton(R.string.tr_fetch, null)
                .setNegativeButton(R.string.fm_cancel, null)
                .create();
        d.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override
            public void onShow(DialogInterface di) {
                d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        String code = et.getText().toString().trim();
                        if (code.length() != 6) {
                            toast(getString(R.string.tr_code_6));
                            return;
                        }
                        d.dismiss();
                        fetchInfo(code);
                    }
                });
            }
        });
        d.show();
        et.requestFocus();
    }

    private void fetchInfo(final String code) {
        showOverlay(R.string.tr_checking);
        bg.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final CloudClient.Info info = CloudClient.info(code);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            hideOverlay();
                            confirmDownload(info);
                        }
                    });
                } catch (final CloudClient.CloudException e) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            hideOverlay();
                            toast(getString(e.kind == 2 ? R.string.tr_expired : e.kind == 3 ? R.string.tr_incomplete : R.string.tr_not_found));
                        }
                    });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            hideOverlay();
                            toast(getString(R.string.tr_net_error, String.valueOf(e.getMessage())));
                        }
                    });
                }
            }
        });
    }

    private void confirmDownload(final CloudClient.Info info) {
        StringBuilder b = new StringBuilder();
        for (CloudClient.Item it : info.files) {
            b.append("• ").append(it.name).append("  (").append(size(this, it.bytes)).append(")\n");
        }
        b.append("\n").append(getString(R.string.tr_total_fmt, size(this, info.total)));
        if (info.once) b.append("\n").append(getString(R.string.tr_once_note));
        new AlertDialog.Builder(this, R.style.IbraDialog)
                .setTitle(getString(R.string.tr_found_fmt, info.files.size()))
                .setMessage(b.toString())
                .setPositiveButton(R.string.tr_download, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        download(info);
                    }
                })
                .setNegativeButton(R.string.fm_cancel, null)
                .show();
    }

    private void download(final CloudClient.Info info) {
        showOverlay(R.string.tr_downloading);
        bg.execute(new Runnable() {
            @Override
            public void run() {
                final File dir = ShareServer.receiveDir();
                final List<File> saved = new ArrayList<>();
                try {
                    long[] dt = {0, info.total};
                    for (CloudClient.Item it : info.files) {
                        String name = Storage.uniqueName(dir, it.name, false);
                        File f = new File(dir, name);
                        try {
                            CloudClient.download(info.code, it, new java.io.FileOutputStream(f), progress, dt);
                        } catch (Exception e) {
                            //noinspection ResultOfMethodCallIgnored
                            f.delete();
                            throw e;
                        }
                        saved.add(f);
                    }
                    if (info.once) {
                        try {
                            CloudClient.delete(info.code);
                        } catch (Exception ignored) {
                        }
                    }
                    List<String> paths = new ArrayList<>();
                    for (File f : saved) paths.add(f.getAbsolutePath());
                    android.media.MediaScannerConnection.scanFile(TransferActivity.this, paths.toArray(new String[0]), null, null);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            hideOverlay();
                            downloaded(saved);
                        }
                    });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            hideOverlay();
                            if (!cancelled) toast(getString(R.string.tr_net_error, String.valueOf(e.getMessage())));
                        }
                    });
                }
            }
        });
    }

    private void downloaded(final List<File> saved) {
        AlertDialog.Builder b = new AlertDialog.Builder(this, R.style.IbraDialog)
                .setTitle(R.string.tr_received_title)
                .setMessage(getString(R.string.tr_received_fmt, saved.size(), ApkUtils.FOLDER + "/Received"))
                .setPositiveButton(R.string.tr_open_folder, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        openReceived();
                    }
                })
                .setNegativeButton(R.string.fm_done_btn, null);
        if (saved.size() == 1 && saved.get(0).getName().toLowerCase(java.util.Locale.ROOT).endsWith(".apk")) {
            b.setNeutralButton(R.string.tr_install, new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int w) {
                    startActivity(new Intent(TransferActivity.this, FileManagerActivity.class)
                            .putExtra(FileManagerActivity.EXTRA_OPEN, saved.get(0).getAbsolutePath()));
                }
            });
        }
        b.show();
    }
}
