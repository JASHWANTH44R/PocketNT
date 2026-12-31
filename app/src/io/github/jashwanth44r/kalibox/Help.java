package io.github.jashwanth44r.kalibox;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;

/** Opens external URLs safely. */
final class Help {
    static final String SOURCE = "https://github.com/" + KaliEnv.REPO;
    static final String ISSUES = SOURCE + "/issues";
    static final String LICENSE_URL = SOURCE + "/blob/main/LICENSE";

    private Help() { }

    static boolean open(Activity a, String url) {
        try {
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            return true;
        } catch (ActivityNotFoundException e) {
            Toast.makeText(a, a.getString(R.string.error_no_browser, url), Toast.LENGTH_LONG).show();
            return false;
        }
    }
}
