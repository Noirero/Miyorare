package org.koitharu.kotatsu.core.network.vpn.lab;

import android.app.Activity;
import android.content.Intent;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;

/** Runs in the test APK's separate UID. Requests ordinary consent, never creates a tunnel. */
public final class SecondVpnConsentActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (!"org.noirero.miyorare.debug".equals(getCallingPackage())
                || !("ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE))) {
            finish();
            return;
        }
        if (state != null) return;
        Intent prompt = VpnService.prepare(this);
        if (prompt != null) {
            startActivityForResult(prompt, 1);
        } else {
            finish();
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        finish();
    }
}
