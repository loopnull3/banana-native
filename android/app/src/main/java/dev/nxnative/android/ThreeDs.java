package dev.nxnative.android;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;

/**
 * The home screen's 3DS button: opens Banana 3DS, the Azahar 3DS emulator with the USB screen link (azahar/README.md), a separate app built from the same
 * repository; says how to get it when it is not installed. The manifest's queries element makes its package visible.
 */
final class ThreeDs {
    private ThreeDs() {}

    static final String PACKAGE = "dev.nxnative.azahar";

    static void open(Activity a) {
        Intent i = a.getPackageManager().getLaunchIntentForPackage(PACKAGE);
        if (i != null) {
            try {
                a.startActivity(i);
                return;
            } catch (ActivityNotFoundException ignored) {
                // uninstalled meanwhile: say how to get it
            }
        }
        new PadFocus.Builder(a).setTitle(Tx.s(R.string.home_3ds_missing_title)).setMessage(Tx.s(R.string.home_3ds_missing_body))
                .setPositiveButton(Tx.s(R.string.common_close), null).show();
    }
}
