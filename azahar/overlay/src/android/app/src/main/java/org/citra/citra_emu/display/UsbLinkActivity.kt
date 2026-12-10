// Copyright 2026 Banana Native contributors
// Licensed under GPLv3 or any later version
// Refer to the LICENSE.txt file included.

package org.citra.citra_emu.display

import android.app.Activity
import android.os.Bundle

/**
 * Takes the USB device or accessory Android offers when the second screen is plugged in (the
 * filters in res/xml/screen_link_*.xml) and hands it to the screen link; invisible, it closes at
 * once and a running game only pauses for that moment.
 */
class UsbLinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UsbScreen.handleIntent(this, intent)
        finish()
    }
}
