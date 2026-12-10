// Copyright 2026 Banana Native contributors
// Licensed under GPLv3 or any later version
// Refer to the LICENSE.txt file included.

package org.citra.citra_emu.display

import android.content.Context
import android.content.Intent
import android.view.Display
import dev.nxnative.screenlink.ScreenSource
import dev.nxnative.screenlink.Wire
import org.citra.citra_emu.NativeLibrary
import org.citra.citra_emu.activities.EmulationActivity
import org.citra.citra_emu.utils.Log
import java.lang.ref.WeakReference

/**
 * A second Android device linked over USB (Banana Screen) as the bottom screen: while one is
 * linked, this phone shows the top screen only and the bottom screen goes to the linked device,
 * whose touches are the 3DS touch screen. See the Banana Native repository's azahar/README.md.
 */
object UsbScreen : ScreenSource.Host {
    private var activity: WeakReference<EmulationActivity>? = null
    private var source: ScreenSource? = null

    /** The display carrying the picture to the linked device, or null when none is linked */
    val display: Display? get() = source?.display()

    fun attach(a: EmulationActivity) {
        activity = WeakReference(a)
        val s = source ?: ScreenSource(a.applicationContext, this).also { source = it }
        s.start()
    }

    fun detach(a: EmulationActivity) {
        if (activity?.get() !== a) return
        source?.stop()
        activity = null
        NativeLibrary.setScreenLinked(false)
    }

    /** A USB device or accessory from UsbLinkActivity */
    fun handleIntent(c: Context, i: Intent) {
        ScreenSource.handleIntent(c, i)
    }

    override fun onDisplay(d: Display) {
        Log.info("[UsbScreen] bottom screen on the linked device")
        NativeLibrary.setScreenLinked(true)
        activity?.get()?.secondaryDisplayManager?.performUpdateDisplay()
    }

    override fun onDisplayGone() {
        Log.info("[UsbScreen] linked device gone; both screens back on this phone")
        NativeLibrary.setScreenLinked(false)
        // Move the presentation off the display that is about to go (UsbScreen.display is null now)
        activity?.get()?.secondaryDisplayManager?.performUpdateDisplay()
    }

    override fun onTouch(action: Int, x: Float, y: Float) {
        when (action) {
            Wire.DOWN -> NativeLibrary.onSecondaryTouchEvent(x, y, true)
            Wire.MOVE -> NativeLibrary.onSecondaryTouchMoved(x, y)
            else -> NativeLibrary.onSecondaryTouchEvent(0f, 0f, false)
        }
    }
}
