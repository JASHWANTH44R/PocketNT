package io.github.jashwanth44r.kalibox;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Catalog of Kali Linux metapackages, desktop environments, and dev/audio extras. */
public final class ToolsActivity extends Activity {
    private static final class Entry {
        final String title;
        final String desc;
        final String command;
        Entry(String title, String desc, String command) {
            this.title = title;
            this.desc = desc;
            this.command = command;
        }
    }

    private static final Entry[] DESKTOPS = {
            new Entry("Kali XFCE Desktop + TigerVNC", "Recommended lightweight graphical desktop for KaliBox (~1.2 GB).",
                    "kalibox-tools desktop"),
            new Entry("Kali LXQt Desktop + TigerVNC", "Minimalist Qt desktop environment.",
                    "kalibox-tools install kali-desktop-lxqt tigervnc-standalone-server dbus-x11"),
            new Entry("Kali MATE Desktop + TigerVNC", "Classic GNOME 2-style desktop.",
                    "kalibox-tools install kali-desktop-mate tigervnc-standalone-server dbus-x11"),
            new Entry("Kali KDE Plasma + TigerVNC", "Full-featured KDE Plasma desktop (heavy).",
                    "kalibox-tools install kali-desktop-kde tigervnc-standalone-server dbus-x11"),
    };

    private static final Entry[] BUNDLES = {
            new Entry("Top 10 Tools (kali-linux-top10)", "nmap, metasploit, burpsuite, aircrack-ng, hydra, john, sqlmap, wireshark, responder, netexec.",
                    "kalibox-tools top10"),
            new Entry("Default Suite (kali-linux-default)", "Standard Kali Linux desktop & security toolkit (~2-3 GB).",
                    "kalibox-tools default"),
            new Entry("Headless (kali-linux-headless)", "CLI security toolkit without GUI packages.",
                    "kalibox-tools headless"),
            new Entry("Everything (kali-linux-everything)", "Nearly every Kali package (>15 GB download/disk). Use with caution.",
                    "kalibox-tools everything"),
    };

    private static final Entry[] CATEGORIES = {
            new Entry("Information Gathering", "kali-tools-information-gathering", "kalibox-tools install kali-tools-information-gathering"),
            new Entry("Vulnerability Analysis", "kali-tools-vulnerability", "kalibox-tools install kali-tools-vulnerability"),
            new Entry("Web Application Assessment", "kali-tools-web", "kalibox-tools install kali-tools-web"),
            new Entry("Password Attacks", "kali-tools-passwords", "kalibox-tools install kali-tools-passwords"),
            new Entry("Exploitation Tools", "kali-tools-exploitation", "kalibox-tools install kali-tools-exploitation"),
            new Entry("Reverse Engineering", "kali-tools-reverse-engineering", "kalibox-tools install kali-tools-reverse-engineering"),
            new Entry("Sniffing & Spoofing", "kali-tools-sniffing-spoofing", "kalibox-tools install kali-tools-sniffing-spoofing"),
            new Entry("Forensics", "kali-tools-forensics", "kalibox-tools install kali-tools-forensics"),
            new Entry("Post-Exploitation", "kali-tools-post-exploitation", "kalibox-tools install kali-tools-post-exploitation"),
            new Entry("Wireless Tools", "kali-tools-wireless (raw monitor mode requires rooted kernel + adapter).",
                    "kalibox-tools install kali-tools-wireless"),
            new Entry("Social Engineering", "kali-tools-social-engineering", "kalibox-tools install kali-tools-social-engineering"),
    };

    private static final Entry[] EXTRAS = {
            new Entry("PulseAudio Sound Server", "Install & start loopback PulseAudio on 127.0.0.1:4713.",
                    "kalibox-audio"),
            new Entry("Developer Essentials", "git, build-essential, python3, pip, curl, wget, vim, tmux, zsh, htop.",
                    "kalibox-tools install git build-essential python3 python3-pip curl wget vim tmux zsh htop"),
            new Entry("Firefox ESR Browser", "Desktop web browser for Kali XFCE.",
                    "kalibox-tools install firefox-esr"),
            new Entry("OpenSSH & Networking", "openssh-client, netcat-openbsd, tcpdump, traceroute, dnsutils, whois.",
                    "kalibox-tools install openssh-client netcat-openbsd tcpdump traceroute dnsutils whois"),
            new Entry("Update & Upgrade Kali", "Run apt-get update && apt-get full-upgrade -y.",
                    "apt-get update && apt-get full-upgrade -y"),
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(getColor(R.color.back));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(18), dp(22), dp(18), dp(28));
        scroll.addView(col);

        TextView title = new TextView(this);
        title.setText(R.string.tools_title);
        title.setTextSize(24);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextColor(getColor(R.color.ink));
        col.addView(title);

        TextView sub = new TextView(this);
        sub.setText(R.string.tools_subtitle);
        sub.setTextSize(13);
        sub.setTextColor(getColor(R.color.faint));
        sub.setPadding(0, dp(4), 0, dp(8));
        col.addView(sub);

        TextView warn = new TextView(this);
        warn.setText(R.string.tools_hw_note);
        warn.setTextSize(12);
        warn.setTextColor(getColor(R.color.warning));
        warn.setPadding(0, 0, 0, dp(14));
        col.addView(warn);

        addSection(col, "Desktop Environments", DESKTOPS);
        addSection(col, "Core Metapackages", BUNDLES);
        addSection(col, "Security Tool Suites", CATEGORIES);
        addSection(col, "Audio, Dev & System Extras", EXTRAS);

        setContentView(scroll);
    }

    private void addSection(LinearLayout parent, String heading, Entry[] entries) {
        TextView h = new TextView(this);
        h.setText(heading);
        h.setTextSize(15);
        h.setTypeface(null, Typeface.BOLD);
        h.setTextColor(getColor(R.color.accent));
        h.setPadding(0, dp(12), 0, dp(6));
        parent.addView(h);

        for (Entry e : entries) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(14), dp(12), dp(14), dp(12));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(getColor(R.color.card));
            bg.setCornerRadius(dp(10));
            bg.setStroke(dp(1), getColor(R.color.card_line));
            card.setBackground(bg);

            TextView t = new TextView(this);
            t.setText(e.title);
            t.setTextSize(15);
            t.setTypeface(null, Typeface.BOLD);
            t.setTextColor(getColor(R.color.ink));
            card.addView(t);

            TextView d = new TextView(this);
            d.setText(e.desc);
            d.setTextSize(12);
            d.setTextColor(getColor(R.color.faint));
            d.setPadding(0, dp(3), 0, 0);
            card.addView(d);

            card.setOnClickListener(v -> confirmAndRun(e));

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = dp(8);
            parent.addView(card, lp);
        }
    }

    private void confirmAndRun(Entry e) {
        new AlertDialog.Builder(this)
                .setTitle(e.title)
                .setMessage(getString(R.string.tools_install_confirm, e.command))
                .setPositiveButton(R.string.tools_run, (d, w) -> {
                    Intent i = new Intent(this, MainActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            .putExtra(MainActivity.EXTRA_RUN_TITLE, e.title.split(" ")[0])
                            .putExtra(MainActivity.EXTRA_RUN_CMD, e.command + "; echo; echo '[Done]'; exec $SHELL -l");
                    startActivity(i);
                    finish();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }
}
