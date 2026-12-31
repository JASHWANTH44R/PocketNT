package io.github.jashwanth44r.kalibox;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Build;
import android.os.Bundle;

/** Shown on Android versions older than 10 (API 29) instead of failing to parse the APK. */
public final class OldAndroid extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        new AlertDialog.Builder(this)
                .setTitle(R.string.old_title)
                .setMessage(getString(R.string.old_about, Build.VERSION.RELEASE))
                .setPositiveButton(R.string.close, null)
                .setOnDismissListener(d -> finish())
                .show();
    }
}
