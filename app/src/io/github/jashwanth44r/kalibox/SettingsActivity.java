package io.github.jashwanth44r.kalibox;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;

/** Settings screen for PRoot runtime, desktop resolution, GPU mode, storage, repair, and lifecycle. */
public final class SettingsActivity extends Activity {
    private LinearLayout list;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(getColor(R.color.back));
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(18), dp(22), dp(18), dp(28));
        scroll.addView(list);
        setContentView(scroll);
        populate();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (list != null) populate();
    }

    private void populate() {
        list.removeAllViews();
        SharedPreferences p = KaliEnv.prefs(this);

        TextView title = new TextView(this);
        title.setText(R.string.settings_title);
        title.setTextSize(24);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextColor(getColor(R.color.ink));
        title.setPadding(0, 0, 0, dp(10));
        list.addView(title);

        addItem(getString(R.string.settings_user), KaliEnv.loginUser(this), () -> pickOption(
                getString(R.string.settings_user),
                new String[]{"root", "kali"},
                val -> {
                    p.edit().putString(KaliEnv.KEY_USER, val).apply();
                    if ("kali".equals(val)) runInTerm("User", "kalibox-setup-user kali; exec $SHELL -l");
                    populate();
                }));

        addItem(getString(R.string.settings_shell), KaliEnv.defaultShell(this), () -> pickOption(
                getString(R.string.settings_shell),
                new String[]{"/bin/bash", "/bin/zsh", "/bin/sh"},
                val -> {
                    p.edit().putString(KaliEnv.KEY_SHELL, val).apply();
                    populate();
                }));

        addItem(getString(R.string.settings_res), p.getString(KaliEnv.KEY_DESKTOP_RES, "auto"), () -> pickOption(
                getString(R.string.settings_res),
                new String[]{"auto", "1280x720", "1280x800", "1920x1080", "2560x1440"},
                val -> {
                    p.edit().putString(KaliEnv.KEY_DESKTOP_RES, val).apply();
                    populate();
                }));

        addItem(getString(R.string.settings_gpu), p.getString(KaliEnv.KEY_GPU_MODE, "auto"), () -> pickOption(
                getString(R.string.settings_gpu),
                new String[]{"auto", "llvmpipe", "zink"},
                val -> {
                    p.edit().putString(KaliEnv.KEY_GPU_MODE, val).apply();
                    populate();
                }));

        boolean sdOn = p.getBoolean(KaliEnv.KEY_BIND_SDCARD, true) && KaliEnv.hasStoragePermission(this);
        addItem(getString(R.string.settings_sdcard),
                (sdOn ? "Enabled" : "Disabled") + " — " + getString(R.string.settings_sdcard_desc),
                () -> {
                    if (!KaliEnv.hasStoragePermission(this)) {
                        requestStoragePermission();
                    } else {
                        p.edit().putBoolean(KaliEnv.KEY_BIND_SDCARD, !p.getBoolean(KaliEnv.KEY_BIND_SDCARD, true)).apply();
                        populate();
                    }
                });

        boolean noSec = p.getBoolean(KaliEnv.KEY_NO_SECCOMP, false);
        addItem(getString(R.string.settings_seccomp),
                (noSec ? "Disabled (compat mode)" : "Enabled (faster)") + " — " + getString(R.string.settings_seccomp_desc),
                () -> {
                    p.edit().putBoolean(KaliEnv.KEY_NO_SECCOMP, !noSec).apply();
                    populate();
                });

        boolean awake = p.getBoolean(KaliEnv.KEY_KEEP_AWAKE, true);
        addItem(getString(R.string.settings_awake), awake ? "On" : "Off", () -> {
            p.edit().putBoolean(KaliEnv.KEY_KEEP_AWAKE, !awake).apply();
            if (SessionManager.get().count() > 0) SessionManager.startService(this);
            populate();
        });

        addItem(getString(R.string.settings_create_user), "Run kalibox-setup-user kali",
                () -> runInTerm("User", "kalibox-setup-user kali; exec $SHELL -l"));

        addItem(getString(R.string.settings_repair), getString(R.string.settings_repair_desc), () -> {
            try {
                KaliEnv.bootstrapRootfs(this);
                Toast.makeText(this, R.string.settings_repair_done, Toast.LENGTH_SHORT).show();
            } catch (IOException e) {
                Toast.makeText(this, "Repair failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        });

        addItem(getString(R.string.settings_info),
                getString(R.string.settings_storage_usage,
                        KaliEnv.rootfsDir(this).getAbsolutePath(),
                        p.getString(KaliEnv.KEY_EDITION, "unknown"))
                        + "\n" + getString(R.string.settings_files_hint),
                () -> runInTerm("Info", "kalibox-info; exec $SHELL -l"));

        addItem(getString(R.string.settings_report), "Copy environment details", () -> Report.show(this));
        addItem(getString(R.string.settings_updates), "v" + Updates.version(this), () -> Updates.lookNow(this));
        addItem(getString(R.string.settings_about), "GPL-3.0 · Based on PocketNT", () -> About.show(this));

        addItem(getString(R.string.settings_kill_all), "Stop all running terminals & background service", () -> {
            SessionManager.get().stopAll(this);
            Toast.makeText(this, R.string.settings_kill_done, Toast.LENGTH_SHORT).show();
        });

        addItem(getString(R.string.settings_reinstall), "Permanently remove rootfs and run setup again", () -> {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.settings_reinstall)
                    .setMessage(R.string.settings_reinstall_confirm)
                    .setPositiveButton(R.string.delete, (d, w) -> {
                        SessionManager.get().stopAll(this);
                        new Thread(() -> {
                            KaliEnv.deleteRecursive(KaliEnv.rootfsDir(this));
                            KaliEnv.prefs(this).edit().remove(KaliEnv.KEY_EDITION).apply();
                            KaliDocuments.notifyChanged(this);
                            runOnUiThread(() -> {
                                startActivity(new Intent(this, SetupActivity.class)
                                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK | Intent.FLAG_ACTIVITY_NEW_TASK));
                                finish();
                            });
                        }, "kalibox-wipe").start();
                    })
                    .setNegativeButton(R.string.cancel, null)
                    .show();
        });
    }

    private interface StrCb { void pick(String v); }

    private void pickOption(String title, String[] options, StrCb cb) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setItems(options, (d, which) -> cb.pick(options[which]))
                .show();
    }

    private void runInTerm(String title, String cmd) {
        startActivity(new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_RUN_TITLE, title)
                .putExtra(MainActivity.EXTRA_RUN_CMD, cmd));
        finish();
    }

    private void requestStoragePermission() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Throwable t) {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            }
        } else {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 2);
        }
    }

    private void addItem(String title, String desc, Runnable action) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(getColor(R.color.card));
        bg.setCornerRadius(dp(10));
        bg.setStroke(dp(1), getColor(R.color.card_line));
        card.setBackground(bg);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(15);
        t.setTypeface(null, Typeface.BOLD);
        t.setTextColor(getColor(R.color.ink));
        card.addView(t);

        TextView d = new TextView(this);
        d.setText(desc);
        d.setTextSize(12);
        d.setTextColor(getColor(R.color.faint));
        d.setPadding(0, dp(3), 0, 0);
        card.addView(d);

        card.setOnClickListener(v -> action.run());

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(8);
        list.addView(card, lp);
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }
}
