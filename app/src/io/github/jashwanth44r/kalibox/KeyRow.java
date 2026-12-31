package io.github.jashwanth44r.kalibox;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Extra keys row for terminal and desktop sessions with latched Ctrl/Alt/Shift modifiers. */
final class KeyRow extends HorizontalScrollView {
    static final int MOD_CTRL = 1;
    static final int MOD_ALT = 2;
    static final int MOD_SHIFT = 4;

    interface Sink {
        void onSpecialKey(String name, int modifiers);
        void onPaste();
        void onModifiersChanged(int modifiers);
    }

    private static final String[] LABELS = {
            "Esc", "Tab", "Ctrl", "Alt", "Shift", "^C", "^D", "^Z", "^L",
            "|", "/", "-", "~", "←", "↑", "↓", "→",
            "Home", "End", "PgUp", "PgDn", "Paste",
            "F1", "F2", "F3", "F4", "F5", "F6", "F7", "F8", "F9", "F10", "F11", "F12"
    };

    private final List<TextView> buttons = new ArrayList<>();
    private final Sink sink;
    private int latched;

    KeyRow(Context ctx, Sink sink) {
        super(ctx);
        this.sink = sink;
        setHorizontalScrollBarEnabled(false);
        setBackgroundColor(ctx.getColor(R.color.keys));

        LinearLayout row = new LinearLayout(ctx);
        float d = getResources().getDisplayMetrics().density;
        int h = Math.round(42 * d);

        for (String label : LABELS) {
            TextView tv = new TextView(ctx);
            tv.setText(label);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            tv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            tv.setGravity(Gravity.CENTER);
            tv.setMinWidth(Math.round(44 * d));
            tv.setPadding(Math.round(10 * d), 0, Math.round(10 * d), 0);
            tv.setTextColor(ctx.getColor(R.color.keys_ink));
            tv.setFocusable(false);
            tv.setOnClickListener(v -> handleClick(label));
            buttons.add(tv);
            row.addView(tv, new LinearLayout.LayoutParams(-2, h));
        }
        addView(row, new LayoutParams(-2, h));
    }

    int getLatched() {
        return latched;
    }

    void clearLatched() {
        if (latched != 0) {
            latched = 0;
            refreshHighlights();
            sink.onModifiersChanged(0);
        }
    }

    private void handleClick(String label) {
        switch (label) {
            case "Ctrl":
                latched ^= MOD_CTRL;
                refreshHighlights();
                sink.onModifiersChanged(latched);
                return;
            case "Alt":
                latched ^= MOD_ALT;
                refreshHighlights();
                sink.onModifiersChanged(latched);
                return;
            case "Shift":
                latched ^= MOD_SHIFT;
                refreshHighlights();
                sink.onModifiersChanged(latched);
                return;
            case "Paste":
                sink.onPaste();
                return;
            default:
                int m = latched;
                clearLatched();
                sink.onSpecialKey(label, m);
        }
    }

    private void refreshHighlights() {
        int activeBg = getContext().getColor(R.color.keys_active);
        int normalInk = getContext().getColor(R.color.keys_ink);
        for (TextView tv : buttons) {
            String t = tv.getText().toString();
            boolean on = ("Ctrl".equals(t) && (latched & MOD_CTRL) != 0)
                    || ("Alt".equals(t) && (latched & MOD_ALT) != 0)
                    || ("Shift".equals(t) && (latched & MOD_SHIFT) != 0);
            tv.setBackgroundColor(on ? activeBg : 0);
            tv.setTextColor(on ? Color.BLACK : normalInk);
        }
    }
}
