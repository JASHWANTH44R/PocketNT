package io.github.jashwanth44r.kalibox;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Map;

/** First-run setup: pick a Kali NetHunter ARM64 edition, verify SHA-256, extract, and bootstrap. */
public final class SetupActivity extends Activity {
    private static final int REQ_IMPORT = 101;

    private final Handler main = new Handler(Looper.getMainLooper());
    private KaliImage.Edition selected = KaliImage.Edition.MINIMAL;
    private Flow activeFlow;
    private boolean working;

    private LinearLayout rootLayout;
    private LinearLayout pickerPane;
    private LinearLayout workPane;
    private TextView workStage;
    private TextView workDetail;
    private TextView workNetNote;
    private ProgressBar progressBar;
    private final LinearLayout[] editionCards = new LinearLayout[KaliImage.Edition.values().length];
    private Button primaryBtn;

    private final Runnable flowTick = new Runnable() {
        @Override public void run() {
            if (!working || activeFlow == null) return;
            activeFlow.look();
            Integer prob = activeFlow.problem(SetupActivity.this);
            if (prob != null) {
                workNetNote.setText(prob);
                workNetNote.setVisibility(View.VISIBLE);
            } else {
                workNetNote.setVisibility(View.GONE);
            }
            main.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(getColor(R.color.back));
        scroll.setFillViewport(true);

        rootLayout = new LinearLayout(this);
        rootLayout.setOrientation(LinearLayout.VERTICAL);
        rootLayout.setPadding(dp(20), dp(28), dp(20), dp(28));
        scroll.addView(rootLayout);

        // Header
        TextView title = new TextView(this);
        title.setText(R.string.setup_title);
        title.setTextSize(26);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextColor(getColor(R.color.ink));
        rootLayout.addView(title);

        TextView sub = new TextView(this);
        sub.setText(R.string.setup_subtitle);
        sub.setTextSize(14);
        sub.setTextColor(getColor(R.color.faint));
        sub.setPadding(0, dp(6), 0, dp(10));
        rootLayout.addView(sub);

        TextView space = new TextView(this);
        long free = getFilesDir().getUsableSpace();
        space.setText(getString(R.string.setup_space, KaliImage.humanSize(free)));
        space.setTextSize(13);
        space.setTextColor(getColor(R.color.accent));
        space.setPadding(0, 0, 0, dp(16));
        rootLayout.addView(space);

        // Picker pane
        pickerPane = new LinearLayout(this);
        pickerPane.setOrientation(LinearLayout.VERTICAL);
        rootLayout.addView(pickerPane);

        TextView choose = new TextView(this);
        choose.setText(R.string.setup_choose);
        choose.setTextSize(15);
        choose.setTypeface(null, Typeface.BOLD);
        choose.setTextColor(getColor(R.color.ink));
        choose.setPadding(0, 0, 0, dp(8));
        pickerPane.addView(choose);

        KaliImage.Edition[] editions = KaliImage.Edition.values();
        for (int i = 0; i < editions.length; i++) {
            final KaliImage.Edition ed = editions[i];
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(16), dp(14), dp(16), dp(14));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = dp(10);

            TextView et = new TextView(this);
            et.setText(ed.titleRes);
            et.setTextSize(16);
            et.setTypeface(null, Typeface.BOLD);
            et.setTextColor(getColor(R.color.ink));
            card.addView(et);

            TextView edesc = new TextView(this);
            edesc.setText(ed.descRes);
            edesc.setTextSize(13);
            edesc.setTextColor(getColor(R.color.faint));
            edesc.setPadding(0, dp(4), 0, 0);
            card.addView(edesc);

            card.setOnClickListener(v -> {
                selected = ed;
                updateSelectionUi();
            });
            editionCards[i] = card;
            pickerPane.addView(card, lp);
        }

        primaryBtn = makeButton(getString(R.string.setup_download_btn), true);
        primaryBtn.setOnClickListener(v -> confirmAndDownload());
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(-1, dp(50));
        btnLp.topMargin = dp(6);
        pickerPane.addView(primaryBtn, btnLp);

        // Local import card
        LinearLayout importBox = new LinearLayout(this);
        importBox.setOrientation(LinearLayout.VERTICAL);
        importBox.setPadding(dp(16), dp(14), dp(16), dp(14));
        importBox.setBackground(rounded(getColor(R.color.card), getColor(R.color.card_line), 1));
        LinearLayout.LayoutParams impLp = new LinearLayout.LayoutParams(-1, -2);
        impLp.topMargin = dp(18);

        TextView it = new TextView(this);
        it.setText(R.string.setup_import_title);
        it.setTextSize(15);
        it.setTypeface(null, Typeface.BOLD);
        it.setTextColor(getColor(R.color.ink));
        importBox.addView(it);

        TextView id = new TextView(this);
        id.setText(R.string.setup_import_desc);
        id.setTextSize(13);
        id.setTextColor(getColor(R.color.faint));
        id.setPadding(0, dp(4), 0, dp(10));
        importBox.addView(id);

        Button impBtn = makeButton(getString(R.string.setup_import_btn), false);
        impBtn.setOnClickListener(v -> openFileChooser());
        importBox.addView(impBtn, new LinearLayout.LayoutParams(-1, dp(44)));
        pickerPane.addView(importBox, impLp);

        // Work pane
        workPane = new LinearLayout(this);
        workPane.setOrientation(LinearLayout.VERTICAL);
        workPane.setVisibility(View.GONE);
        workPane.setPadding(dp(16), dp(20), dp(16), dp(20));
        workPane.setBackground(rounded(getColor(R.color.card), getColor(R.color.card_line), 1));
        rootLayout.addView(workPane);

        TextView wt = new TextView(this);
        wt.setText(R.string.work_title);
        wt.setTextSize(18);
        wt.setTypeface(null, Typeface.BOLD);
        wt.setTextColor(getColor(R.color.ink));
        workPane.addView(wt);

        TextView wa = new TextView(this);
        wa.setText(R.string.work_about);
        wa.setTextSize(13);
        wa.setTextColor(getColor(R.color.faint));
        wa.setPadding(0, dp(4), 0, dp(16));
        workPane.addView(wa);

        workStage = new TextView(this);
        workStage.setTextSize(15);
        workStage.setTextColor(getColor(R.color.accent));
        workPane.addView(workStage);

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(1000);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(-1, -2);
        pbLp.topMargin = dp(8);
        pbLp.bottomMargin = dp(8);
        workPane.addView(progressBar, pbLp);

        workDetail = new TextView(this);
        workDetail.setTextSize(13);
        workDetail.setTextColor(getColor(R.color.ink));
        workPane.addView(workDetail);

        workNetNote = new TextView(this);
        workNetNote.setTextSize(13);
        workNetNote.setTextColor(getColor(R.color.warning));
        workNetNote.setPadding(0, dp(8), 0, 0);
        workNetNote.setVisibility(View.GONE);
        workPane.addView(workNetNote);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(-1, -2);
        actLp.topMargin = dp(18);

        Button pauseBtn = makeButton(getString(R.string.work_pause), false);
        pauseBtn.setOnClickListener(v -> {
            if (activeFlow != null) {
                activeFlow.pauseOnly = true;
                activeFlow.cancelled = true;
            }
        });
        Button discardBtn = makeButton(getString(R.string.work_discard), false);
        discardBtn.setOnClickListener(v -> {
            if (activeFlow != null) {
                activeFlow.pauseOnly = false;
                activeFlow.cancelled = true;
            }
        });
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(0, dp(42), 1);
        gap.rightMargin = dp(8);
        actions.addView(pauseBtn, gap);
        actions.addView(discardBtn, new LinearLayout.LayoutParams(0, dp(42), 1));
        workPane.addView(actions, actLp);

        setContentView(scroll);
        updateSelectionUi();
    }

    private void updateSelectionUi() {
        KaliImage.Edition[] editions = KaliImage.Edition.values();
        for (int i = 0; i < editions.length; i++) {
            boolean sel = editions[i] == selected;
            editionCards[i].setBackground(rounded(
                    getColor(R.color.card),
                    getColor(sel ? R.color.accent : R.color.card_line),
                    sel ? 2 : 1));
        }
        File part = new File(selected.archiveFile(this).getPath() + ".part");
        if (part.isFile() && part.length() > 0) {
            primaryBtn.setText(getString(R.string.setup_resume_btn,
                    KaliImage.humanSize(part.length()), KaliImage.humanSize(selected.approxBytes)));
        } else {
            primaryBtn.setText(R.string.setup_download_btn);
        }
    }

    private Button makeButton(String text, boolean accent) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(getColor(accent ? R.color.on_accent : R.color.ink));
        b.setBackground(rounded(getColor(accent ? R.color.accent : R.color.button), 0, 0));
        return b;
    }

    private GradientDrawable rounded(int fill, int stroke, int strokeDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setCornerRadius(dp(12));
        if (strokeDp > 0) gd.setStroke(dp(strokeDp), stroke);
        return gd;
    }

    private void confirmAndDownload() {
        long free = getFilesDir().getUsableSpace();
        if (free < selected.neededFreeBytes) {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.setup_error_title)
                    .setMessage(getString(R.string.setup_error_space,
                            KaliImage.humanSize(selected.neededFreeBytes), KaliImage.humanSize(free)))
                    .setPositiveButton(R.string.ok, null)
                    .show();
            return;
        }
        if (Flow.metered(this)) {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.metered_title)
                    .setMessage(getString(R.string.metered_about, KaliImage.humanSize(selected.approxBytes)))
                    .setPositiveButton(R.string.metered_button, (d, w) -> startDownload(selected))
                    .setNegativeButton(R.string.cancel, null)
                    .show();
        } else {
            startDownload(selected);
        }
    }

    private void startDownload(KaliImage.Edition ed) {
        working = true;
        activeFlow = new Flow();
        pickerPane.setVisibility(View.GONE);
        workPane.setVisibility(View.VISIBLE);
        workNetNote.setVisibility(View.GONE);
        progressBar.setIndeterminate(true);
        workStage.setText(R.string.work_checksum);
        workDetail.setText(ed.filename);
        main.postDelayed(flowTick, 1000);

        new Thread(() -> {
            File archive = ed.archiveFile(this);
            try {
                Map<String, String> sums = KaliImage.fetchSha256Sums();
                String expectedSha = sums.get(ed.filename);

                setStage(getString(R.string.work_download), false);
                Download.get(this, ed.url(), null, archive, activeFlow, (done, total) -> {
                    activeFlow.at(done);
                    long denom = total > 0 ? total : ed.approxBytes;
                    int p = (int) Math.min(1000, (done * 1000L) / Math.max(1L, denom));
                    main.post(() -> {
                        progressBar.setIndeterminate(false);
                        progressBar.setProgress(p);
                        workDetail.setText(getString(R.string.work_amount,
                                KaliImage.humanSize(done), KaliImage.humanSize(denom))
                                + activeFlow.speedText());
                    });
                    return true;
                });

                setStage(getString(R.string.work_verify), true);
                if (expectedSha != null && !expectedSha.isEmpty()) {
                    String actual = Download.sha256Of(archive);
                    if (!expectedSha.equalsIgnoreCase(actual)) {
                        archive.delete();
                        throw new IOException(getString(R.string.setup_error_checksum));
                    }
                }

                extractAndBootstrap(archive, true, ed.id, true);
            } catch (Download.Cancelled e) {
                main.post(() -> {
                    working = false;
                    main.removeCallbacks(flowTick);
                    workPane.setVisibility(View.GONE);
                    pickerPane.setVisibility(View.VISIBLE);
                    updateSelectionUi();
                });
            } catch (Throwable t) {
                fail(t);
            }
        }, "kalibox-setup").start();
    }

    private void openFileChooser() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*");
        try {
            startActivityForResult(i, REQ_IMPORT);
        } catch (Throwable t) {
            Toast.makeText(this, R.string.error_no_chooser, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_IMPORT && resultCode == RESULT_OK && data != null && data.getData() != null) {
            importLocalArchive(data.getData());
        }
    }

    private void importLocalArchive(Uri uri) {
        working = true;
        activeFlow = new Flow();
        pickerPane.setVisibility(View.GONE);
        workPane.setVisibility(View.VISIBLE);
        workNetNote.setVisibility(View.GONE);
        progressBar.setIndeterminate(true);
        workStage.setText("Copying archive…");
        workDetail.setText(String.valueOf(uri.getLastPathSegment()));

        new Thread(() -> {
            File dir = new File(getCacheDir(), "downloads");
            if (!dir.exists()) dir.mkdirs();
            File tmp = new File(dir, "imported-rootfs.tar.xz");
            try {
                try (InputStream in = getContentResolver().openInputStream(uri);
                     OutputStream out = new FileOutputStream(tmp)) {
                    if (in == null) throw new IOException("Cannot open selected file");
                    byte[] buf = new byte[1 << 16];
                    long copied = 0;
                    for (int n; (n = in.read(buf)) > 0; ) {
                        if (activeFlow.cancelled) throw new Download.Cancelled(false);
                        out.write(buf, 0, n);
                        copied += n;
                        final long c = copied;
                        main.post(() -> workDetail.setText(KaliImage.humanSize(c)));
                    }
                }
                extractAndBootstrap(tmp, false, "custom", true);
            } catch (Download.Cancelled e) {
                tmp.delete();
                main.post(() -> {
                    working = false;
                    workPane.setVisibility(View.GONE);
                    pickerPane.setVisibility(View.VISIBLE);
                    updateSelectionUi();
                });
            } catch (Throwable t) {
                tmp.delete();
                fail(t);
            }
        }, "kalibox-import").start();
    }

    private void extractAndBootstrap(File archive, boolean stripTop, String editionId, boolean deleteAfter) throws IOException {
        setStage(getString(R.string.work_extract), false);
        main.post(() -> {
            workNetNote.setVisibility(View.GONE);
            progressBar.setIndeterminate(false);
            progressBar.setProgress(0);
        });
        KaliImage.extract(this, archive, stripTop, (files, bytesOut, bytesIn, totalIn) -> {
            int p = totalIn > 0 ? (int) Math.min(1000, (bytesIn * 1000L) / totalIn) : 0;
            main.post(() -> {
                progressBar.setProgress(p);
                workDetail.setText(getString(R.string.work_extract_count, files, KaliImage.humanSize(bytesOut)));
            });
        });

        setStage(getString(R.string.work_bootstrap), true);
        KaliEnv.bootstrapRootfs(this);
        KaliEnv.prefs(this).edit()
                .putString(KaliEnv.KEY_EDITION, editionId)
                .putString(KaliEnv.KEY_INSTALLED_VERSION, Updates.version(this))
                .apply();
        if (deleteAfter) archive.delete();
        KaliDocuments.notifyChanged(this);

        main.post(() -> {
            working = false;
            main.removeCallbacks(flowTick);
            if (isDestroyed() || isFinishing()) return;
            Toast.makeText(this, R.string.setup_ready_title, Toast.LENGTH_SHORT).show();
            startActivity(new Intent(this, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK));
            finish();
        });
    }

    private void setStage(String s, boolean indet) {
        main.post(() -> {
            if (isDestroyed() || isFinishing()) return;
            workStage.setText(s);
            progressBar.setIndeterminate(indet);
        });
    }

    private void fail(Throwable t) {
        main.post(() -> {
            working = false;
            main.removeCallbacks(flowTick);
            if (isDestroyed() || isFinishing()) return;
            workPane.setVisibility(View.GONE);
            pickerPane.setVisibility(View.VISIBLE);
            updateSelectionUi();
            new AlertDialog.Builder(this)
                    .setTitle(R.string.setup_error_title)
                    .setMessage(t.getMessage() != null ? t.getMessage() : t.toString())
                    .setPositiveButton(R.string.ok, null)
                    .show();
        });
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacks(flowTick);
        super.onDestroy();
    }
}
