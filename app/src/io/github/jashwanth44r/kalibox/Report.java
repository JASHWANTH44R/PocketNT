package io.github.jashwanth44r.kalibox;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Build;
import android.widget.Toast;

import java.io.File;
import java.util.Arrays;

/** Builds and copies a diagnostic report for troubleshooting PRoot/Kali issues. */
final class Report {
    private Report() { }

    static String build(Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("KaliBox ").append(Updates.version(ctx)).append(" (build ").append(Updates.build(ctx)).append(")\n");
        sb.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
        sb.append("Android: ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("ABIs: ").append(Arrays.toString(Build.SUPPORTED_ABIS)).append('\n');
        sb.append("Kernel: ").append(System.getProperty("os.version")).append('\n');
        sb.append("Installed: ").append(KaliEnv.isInstalled(ctx)).append('\n');
        sb.append("Edition: ").append(KaliEnv.prefs(ctx).getString(KaliEnv.KEY_EDITION, "none")).append('\n');
        sb.append("Desktop installed: ").append(KaliEnv.isDesktopInstalled(ctx)).append('\n');
        sb.append("Login user: ").append(KaliEnv.loginUser(ctx)).append('\n');
        sb.append("Shell: ").append(KaliEnv.defaultShell(ctx)).append('\n');
        sb.append("GPU mode: ").append(KaliEnv.prefs(ctx).getString(KaliEnv.KEY_GPU_MODE, "auto")).append('\n');
        sb.append("No seccomp: ").append(KaliEnv.prefs(ctx).getBoolean(KaliEnv.KEY_NO_SECCOMP, false)).append('\n');
        sb.append("Storage permission: ").append(KaliEnv.hasStoragePermission(ctx)).append('\n');
        File proot = KaliEnv.prootBin(ctx);
        sb.append("PRoot bin: ").append(proot.isFile()).append(" canExec=").append(proot.canExecute()).append('\n');
        sb.append("Free space: ").append(KaliImage.humanSize(ctx.getFilesDir().getUsableSpace())).append('\n');
        sb.append("/proc/stat readable: ").append(new File("/proc/stat").canRead()).append('\n');
        return sb.toString();
    }

    static void show(Activity a) {
        String text = build(a);
        new AlertDialog.Builder(a)
                .setTitle(R.string.report_title)
                .setMessage(text)
                .setPositiveButton(R.string.copy, (d, w) -> {
                    ClipboardManager cm = a.getSystemService(ClipboardManager.class);
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("KaliBox Report", text));
                    Toast.makeText(a, R.string.report_copied, Toast.LENGTH_SHORT).show();
                })
                .setNeutralButton(R.string.report_issue, (d, w) -> Help.open(a, Help.ISSUES))
                .setNegativeButton(R.string.close, null)
                .show();
    }
}
