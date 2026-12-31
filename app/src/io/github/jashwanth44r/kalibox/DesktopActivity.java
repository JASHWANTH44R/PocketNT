package io.github.jashwanth44r.kalibox;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Map;

/** Graphical Kali XFCE desktop viewer powered by built-in VncClient talking to 127.0.0.1:5901. */
public final class DesktopActivity extends Activity implements VncClient.Listener {
    private static final String VNC_HOST = "127.0.0.1";
    private static final int VNC_PORT = 5901;

    private final Handler main = new Handler(Looper.getMainLooper());
    private DesktopView desktopView;
    private KeyRow keyRow;
    private TextView statusBanner;
    private TextView modeBtn;
    private VncClient vnc;
    private boolean destroyed;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        if (!KaliEnv.isDesktopInstalled(this)) {
            showNotInstalledDialog();
        } else {
            ensureDesktopAndConnect();
        }
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);

        // Compact top toolbar
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(getColor(R.color.bar));
        int barH = dp(40);

        bar.addView(toolBtn("Term", v -> finish()), new LinearLayout.LayoutParams(-2, barH));
        modeBtn = toolBtn(getString(R.string.desktop_mode_touch), v -> {
            boolean pad = !desktopView.isTrackpadMode();
            desktopView.setTrackpadMode(pad);
            modeBtn.setText(pad ? R.string.desktop_mode_pad : R.string.desktop_mode_touch);
        });
        bar.addView(modeBtn, new LinearLayout.LayoutParams(-2, barH));
        bar.addView(toolBtn("Keys", v -> {
            keyRow.setVisibility(keyRow.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            desktopView.requestFocus();
            InputMethodManager imm = getSystemService(InputMethodManager.class);
            if (imm != null) imm.showSoftInput(desktopView, InputMethodManager.SHOW_IMPLICIT);
        }), new LinearLayout.LayoutParams(-2, barH));
        bar.addView(toolBtn(getString(R.string.desktop_fit), v -> desktopView.fitToScreen()),
                new LinearLayout.LayoutParams(-2, barH));
        bar.addView(toolBtn("Ext", v -> openExternalViewer()), new LinearLayout.LayoutParams(-2, barH));
        bar.addView(toolBtn("Stop", v -> stopDesktopServer()), new LinearLayout.LayoutParams(-2, barH));

        statusBanner = new TextView(this);
        statusBanner.setText(R.string.desktop_starting);
        statusBanner.setTextColor(getColor(R.color.accent));
        statusBanner.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        statusBanner.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        statusBanner.setPadding(dp(8), 0, dp(10), 0);
        bar.addView(statusBanner, new LinearLayout.LayoutParams(0, barH, 1));

        root.addView(bar, new LinearLayout.LayoutParams(-1, barH));

        FrameLayout frame = new FrameLayout(this);
        desktopView = new DesktopView(this);
        frame.addView(desktopView, new FrameLayout.LayoutParams(-1, -1));
        root.addView(frame, new LinearLayout.LayoutParams(-1, 0, 1));

        keyRow = new KeyRow(this, new KeyRow.Sink() {
            @Override public void onSpecialKey(String name, int mods) {
                desktopView.sendSpecialKey(name, mods);
            }
            @Override public void onPaste() {
                ClipboardManager cm = getSystemService(ClipboardManager.class);
                if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) {
                    CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(DesktopActivity.this);
                    if (cs != null && vnc != null) vnc.sendClipboard(cs.toString());
                }
            }
            @Override public void onModifiersChanged(int mods) { }
        });
        keyRow.setVisibility(View.GONE);
        root.addView(keyRow, new LinearLayout.LayoutParams(-1, -2));

        setContentView(root);
    }

    private TextView toolBtn(String label, View.OnClickListener click) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(getColor(R.color.bar_ink));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(9), 0, dp(9), 0);
        tv.setOnClickListener(click);
        return tv;
    }

    private void showNotInstalledDialog() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.desktop_not_installed_title)
                .setMessage(R.string.desktop_not_installed_about)
                .setPositiveButton(R.string.desktop_install_btn, (d, w) -> {
                    Intent i = new Intent(this, MainActivity.class)
                            .putExtra(MainActivity.EXTRA_RUN_TITLE, "XFCE")
                            .putExtra(MainActivity.EXTRA_RUN_CMD, "kalibox-tools desktop; exec $SHELL -l");
                    startActivity(i);
                    finish();
                })
                .setNegativeButton(R.string.cancel, (d, w) -> finish())
                .setCancelable(false)
                .show();
    }

    private void ensureDesktopAndConnect() {
        statusBanner.setText(R.string.desktop_starting);
        new Thread(() -> {
            try {
                KaliEnv.installHelperScripts(this);
            } catch (Throwable ignored) { }
            StringBuilder startupLog = new StringBuilder();
            if (!isPortOpen(VNC_HOST, VNC_PORT)) {
                SessionManager.startService(this);
                try {
                    String[] args = KaliEnv.buildProotArgs(this, "kalibox-desktop --fg");
                    String[] env = KaliEnv.buildProotEnv(this);
                    ProcessBuilder pb = new ProcessBuilder(args);
                    pb.directory(getFilesDir());
                    pb.redirectErrorStream(true);
                    Map<String, String> eMap = pb.environment();
                    eMap.clear();
                    for (String kv : env) {
                        int eq = kv.indexOf('=');
                        if (eq > 0) eMap.put(kv.substring(0, eq), kv.substring(eq + 1));
                    }
                    Process p = pb.start();
                    SessionManager.get().setDesktopProcess(p);
                    Thread logDrainer = new Thread(() -> {
                        try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                            for (String line; (line = br.readLine()) != null; ) {
                                synchronized (startupLog) {
                                    if (startupLog.length() > 1500) startupLog.delete(0, startupLog.length() - 1000);
                                    startupLog.append(line).append('\n');
                                }
                            }
                        } catch (Throwable ignored) { }
                    }, "kalibox-desktop-log");
                    logDrainer.setDaemon(true);
                    logDrainer.start();
                } catch (Throwable t) {
                    startupLog.append(t.getMessage());
                }

                for (int i = 0; i < 40 && !destroyed; i++) {
                    if (isPortOpen(VNC_HOST, VNC_PORT)) break;
                    if (!SessionManager.get().hasDesktopProcess()) break;
                    try { Thread.sleep(500); } catch (InterruptedException ignored) { }
                }
            }
            if (destroyed) return;
            if (!isPortOpen(VNC_HOST, VNC_PORT)) {
                String msg;
                synchronized (startupLog) { msg = startupLog.toString().trim(); }
                main.post(() -> {
                    if (destroyed || isFinishing()) return;
                    statusBanner.setText(getString(R.string.desktop_disconnected, "server did not start"));
                    if (!msg.isEmpty()) {
                        new AlertDialog.Builder(this)
                                .setTitle(R.string.desktop_title)
                                .setMessage(msg)
                                .setPositiveButton(R.string.close, (d, w) -> finish())
                                .show();
                    }
                });
                return;
            }
            main.post(() -> {
                if (destroyed) return;
                statusBanner.setText(R.string.desktop_connecting);
                vnc = new VncClient(VNC_HOST, VNC_PORT, this);
                desktopView.attachClient(vnc);
                vnc.start();
            });
        }, "kalibox-desktop-start").start();
    }

    private void runProotHelper(String cmd) {
        try {
            String[] args = KaliEnv.buildProotArgs(this, cmd);
            String[] env = KaliEnv.buildProotEnv(this);
            ProcessBuilder pb = new ProcessBuilder(args);
            pb.directory(getFilesDir());
            pb.redirectErrorStream(true);
            Map<String, String> eMap = pb.environment();
            eMap.clear();
            for (String kv : env) {
                int eq = kv.indexOf('=');
                if (eq > 0) eMap.put(kv.substring(0, eq), kv.substring(eq + 1));
            }
            Process p = pb.start();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                while (br.readLine() != null) { /* drain merged output */ }
            }
            p.waitFor();
        } catch (Throwable ignored) { }
    }

    private void stopDesktopServer() {
        if (vnc != null) { vnc.stop(); vnc = null; }
        new Thread(() -> {
            runProotHelper("kalibox-desktop-stop");
            SessionManager.get().stopDesktopProcess();
            main.post(() -> {
                Toast.makeText(this, R.string.desktop_stopped, Toast.LENGTH_SHORT).show();
                finish();
            });
        }, "kalibox-desktop-stop").start();
    }

    private void openExternalViewer() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("vnc://" + VNC_HOST + ":" + VNC_PORT)));
        } catch (Throwable t) {
            Toast.makeText(this, "No external VNC viewer installed (try NetHunter KeX or AVNC).", Toast.LENGTH_LONG).show();
        }
    }

    private static boolean isPortOpen(String host, int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), 300);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override public void onConnected(int w, int h, String name) {
        main.post(() -> {
            if (destroyed) return;
            desktopView.onConnected(w, h);
            statusBanner.setText(name + " (" + w + "x" + h + ")");
        });
    }

    @Override public void onFramebufferUpdated() {
        main.post(() -> { if (!destroyed) desktopView.refreshFrame(); });
    }

    @Override public void onServerClipboard(String text) {
        main.post(() -> {
            ClipboardManager cm = getSystemService(ClipboardManager.class);
            if (cm != null && text != null) cm.setPrimaryClip(ClipData.newPlainText("Kali Desktop", text));
        });
    }

    @Override public void onAuthRequired() {
        main.post(() -> {
            if (destroyed) return;
            new AlertDialog.Builder(this)
                    .setTitle(R.string.desktop_title)
                    .setMessage(R.string.desktop_auth_unsupported)
                    .setPositiveButton(R.string.desktop_external_btn, (d, w) -> openExternalViewer())
                    .setNegativeButton(R.string.close, (d, w) -> finish())
                    .show();
        });
    }

    @Override public void onDisconnected(String reason) {
        main.post(() -> {
            if (destroyed) return;
            statusBanner.setText(getString(R.string.desktop_disconnected, reason));
        });
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        if (vnc != null) { vnc.stop(); vnc = null; }
        super.onDestroy();
    }
}
