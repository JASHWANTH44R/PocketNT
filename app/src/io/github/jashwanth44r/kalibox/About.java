package io.github.jashwanth44r.kalibox;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** About dialog displaying KaliBox version, GPL-3.0 license, and PocketNT attribution. */
final class About {
    private About() { }

    static void show(Activity a) {
        AlertDialog.Builder b = new AlertDialog.Builder(a);
        float dp = a.getResources().getDisplayMetrics().density;

        LinearLayout head = new LinearLayout(b.getContext());
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(Math.round(24 * dp), Math.round(20 * dp), Math.round(24 * dp), Math.round(8 * dp));
        ImageView icon = new ImageView(b.getContext());
        icon.setImageDrawable(a.getApplicationInfo().loadIcon(a.getPackageManager()));
        head.addView(icon, new LinearLayout.LayoutParams(Math.round(48 * dp), Math.round(48 * dp)));

        LinearLayout words = new LinearLayout(b.getContext());
        words.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(b.getContext());
        title.setText(R.string.app_name);
        title.setTextSize(20);
        title.setTypeface(title.getTypeface(), Typeface.BOLD);
        TextView ver = new TextView(b.getContext());
        ver.setText(a.getString(R.string.about_version, Updates.version(a), Updates.build(a)));
        ver.setTextSize(13);
        words.addView(title);
        words.addView(ver);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        lp.setMarginStart(Math.round(14 * dp));
        head.addView(words, lp);

        b.setCustomTitle(head)
                .setMessage(R.string.about_body)
                .setPositiveButton(R.string.about_source, (d, w) -> Help.open(a, Help.SOURCE))
                .setNeutralButton(R.string.about_license, (d, w) -> Help.open(a, Help.LICENSE_URL))
                .setNegativeButton(R.string.close, null)
                .show();
    }
}
