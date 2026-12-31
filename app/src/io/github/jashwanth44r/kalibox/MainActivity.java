package io.github.jashwanth44r.kalibox;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/** Main entry point: multi-tab interactive Kali Linux terminal with Desktop, Tools, and Menu controls. */
public final class MainActivity extends Activity implements TerminalSession.Listener {
    static final String EXTRA_RUN_CMD = "run_cmd";
    static final String EXTRA_RUN_TITLE = "run_title";

    private LinearLayout tabStrip;
    private TerminalView termView;
    private KeyRow keyRow;
    private TerminalSession current;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!KaliEnv.isInstalled(this)) {
            startActivity(new Intent(this, SetupActivity.class));
            finish();
            return;
        }
        try {
            KaliEnv.ensureAptSources(KaliEnv.rootfsDir(this));
            KaliEnv.installHelperScripts(this);
        } catch (Throwable ignored) { }
        requestNotificationsIfNeeded();
        buildUi();
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (!KaliEnv.isInstalled(this)) {
            startActivity(new Intent(this, SetupActivity.class));
            finish();
            return;
        }
        handleIntent(intent);
    }

    private void handleIntent(Intent intent) {
        SessionManager sm = SessionManager.get();
        String cmd = intent != null ? intent.getStringExtra(EXTRA_RUN_CMD) : null;
        String title = intent != null ? intent.getStringExtra(EXTRA_RUN_TITLE) : null;
        if (cmd != null && !cmd.isEmpty()) {
            intent.removeExtra(EXTRA_RUN_CMD);
            intent.removeExtra(EXTRA_RUN_TITLE);
            attachSession(sm.create(this, title != null ? title : "Task", cmd));
        } else {
            attachSession(sm.ensureDefault(this));
        }
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(getColor(R.color.term_bg));

        // Top bar: scrollable tabs + Desktop / Tools / Menu
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(getColor(R.color.bar));
        int barH = dp(44);

        HorizontalScrollView tabScroll = new HorizontalScrollView(this);
        tabScroll.setHorizontalScrollBarEnabled(false);
        tabStrip = new LinearLayout(this);
        tabStrip.setOrientation(LinearLayout.HORIZONTAL);
        tabScroll.addView(tabStrip, new HorizontalScrollView.LayoutParams(-2, barH));
        topBar.addView(tabScroll, new LinearLayout.LayoutParams(0, barH, 1));

        topBar.addView(barButton("+", v -> {
            attachSession(SessionManager.get().create(this, null, null));
        }), new LinearLayout.LayoutParams(dp(40), barH));

        topBar.addView(barButton("GUI", v -> {
            startActivity(new Intent(this, DesktopActivity.class));
        }), new LinearLayout.LayoutParams(-2, barH));

        topBar.addView(barButton("Tools", v -> {
            startActivity(new Intent(this, ToolsActivity.class));
        }), new LinearLayout.LayoutParams(-2, barH));

        topBar.addView(barButton("\u2630", v -> showMenu()), new LinearLayout.LayoutParams(dp(42), barH));

        root.addView(topBar, new LinearLayout.LayoutParams(-1, barH));

        // Terminal surface
        termView = new TerminalView(this);
        termView.setPadding(dp(4), dp(2), dp(4), dp(2));
        root.addView(termView, new LinearLayout.LayoutParams(-1, 0, 1));

        // Extra keys bar
        keyRow = new KeyRow(this, new KeyRow.Sink() {
            @Override public void onSpecialKey(String name, int mods) {
                termView.sendSpecialKey(name, mods);
            }
            @Override public void onPaste() {
                termView.pasteClipboard();
            }
            @Override public void onModifiersChanged(int mods) { }
        });
        termView.setKeyRow(keyRow);
        root.addView(keyRow, new LinearLayout.LayoutParams(-1, -2));

        setContentView(root);
    }

    private TextView barButton(String label, View.OnClickListener click) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setTextColor(getColor(R.color.bar_ink));
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(10), 0, dp(10), 0);
        tv.setOnClickListener(click);
        return tv;
    }

    private void attachSession(TerminalSession s) {
        if (current != null) current.setListener(null);
        current = s;
        SessionManager.get().setActive(s);
        s.setListener(this);
        termView.setSession(s);
        refreshTabs();
    }

    private void refreshTabs() {
        tabStrip.removeAllViews();
        List<TerminalSession> list = SessionManager.get().list();
        int activeColor = getColor(R.color.accent);
        int idleInk = getColor(R.color.bar_ink);
        for (TerminalSession s : list) {
            boolean active = (s == current);
            LinearLayout chip = new LinearLayout(this);
            chip.setOrientation(LinearLayout.HORIZONTAL);
            chip.setGravity(Gravity.CENTER_VERTICAL);
            chip.setPadding(dp(10), 0, dp(6), 0);
            chip.setBackgroundColor(active ? 0xFF1E3050 : 0);

            TextView tv = new TextView(this);
            String title = s.getTitle();
            if (title.length() > 14) title = title.substring(0, 13) + "…";
            tv.setText(title);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            tv.setTextColor(active ? activeColor : idleInk);
            tv.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
            chip.addView(tv);
            chip.setOnClickListener(v -> attachSession(s));
            chip.setOnLongClickListener(v -> {
                confirmCloseTab(s);
                return true;
            });

            if (list.size() > 1) {
                TextView close = new TextView(this);
                close.setText(" ×");
                close.setTextColor(Color.GRAY);
                close.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
                close.setPadding(dp(4), 0, dp(2), 0);
                close.setOnClickListener(v -> confirmCloseTab(s));
                chip.addView(close);
            }
            tabStrip.addView(chip, new LinearLayout.LayoutParams(-2, -1));
        }
    }

    private void confirmCloseTab(TerminalSession s) {
        SessionManager sm = SessionManager.get();
        sm.close(this, s);
        if (sm.count() == 0) {
            attachSession(sm.ensureDefault(this));
        } else {
            attachSession(sm.active());
        }
    }

    private void showMenu() {
        String[] items = {
                getString(R.string.term_new_tab),
                getString(R.string.term_desktop),
                getString(R.string.term_tools),
                getString(R.string.settings_title),
                getString(R.string.settings_info),
                getString(R.string.settings_report),
                getString(R.string.settings_updates),
                getString(R.string.settings_about),
                getString(R.string.settings_kill_all)
        };
        new AlertDialog.Builder(this)
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0: attachSession(SessionManager.get().create(this, null, null)); break;
                        case 1: startActivity(new Intent(this, DesktopActivity.class)); break;
                        case 2: startActivity(new Intent(this, ToolsActivity.class)); break;
                        case 3: startActivity(new Intent(this, SettingsActivity.class)); break;
                        case 4: attachSession(SessionManager.get().create(this, "Info", "kalibox-info; exec $SHELL -l")); break;
                        case 5: Report.show(this); break;
                        case 6: Updates.lookNow(this); break;
                        case 7: About.show(this); break;
                        case 8:
                            SessionManager.get().stopAll(this);
                            Toast.makeText(this, R.string.settings_kill_done, Toast.LENGTH_SHORT).show();
                            finish();
                            break;
                    }
                })
                .show();
    }

    private void requestNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!KaliEnv.isInstalled(this)) {
            startActivity(new Intent(this, SetupActivity.class));
            finish();
            return;
        }
        if (current != null) {
            current.setListener(this);
            termView.setSession(current);
            refreshTabs();
        }
    }

    @Override
    protected void onPause() {
        if (current != null) current.setListener(null);
        super.onPause();
    }

    @Override public void onOutput() { termView.invalidate(); }
    @Override public void onTitleChanged(String title) { refreshTabs(); }
    @Override public void onExited(int code) { termView.invalidate(); }
}
