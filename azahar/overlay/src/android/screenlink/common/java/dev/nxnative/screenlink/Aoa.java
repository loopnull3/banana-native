// SPDX-License-Identifier: GPL-3.0-or-later
// Banana Native screen link (azahar/README.md)
package dev.nxnative.screenlink;

import android.hardware.usb.UsbAccessory;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;

import java.nio.charset.StandardCharsets;

/**
 * Android Open Accessory: the USB host asks the other Android device to become its accessory, naming the app on that device that should open it. The two apps of the
 * screen link use two names, so each one opens only the other's request: a source (the emulator) as host names the screen app, a screen as host names the source.
 * The same strings are in each app's res/xml accessory filter.
 */
public final class Aoa {
    private Aoa() {}

    public static final String MANUFACTURER = "Banana Native";
    /** The accessory the screen app opens: the host is a source */
    public static final String MODEL_SCREEN = "Screen Link Screen";
    /** The accessory the source app opens: the host is a screen */
    public static final String MODEL_SOURCE = "Screen Link Source";
    static final String DESCRIPTION = "Banana Native dual screen";
    static final String VERSION = "1";
    static final String URI = "";
    static final String SERIAL = "1";

    static final int GOOGLE = 0x18D1;
    private static final int GET_PROTOCOL = 51, SEND_STRING = 52, START = 53;

    /** USB vendor IDs of Android phone and tablet makers (the device filters in res/xml list the same) */
    private static final int[] ANDROID_VENDORS = {
        0x04E8, // Samsung
        0x18D1, // Google
        0x2717, // Xiaomi
        0x2A70, // OnePlus
        0x22B8, // Motorola
        0x22D9, // OPPO
        0x2D95, // vivo
        0x12D1, // Huawei
        0x339B, // Honor
        0x0FCE, // Sony
        0x1004, // LG
    };

    /** An Android device already in accessory mode (product IDs 0x2D00-0x2D05: accessory, with ADB, audio or both) */
    public static boolean isAccessoryMode(UsbDevice d) {
        return d.getVendorId() == GOOGLE && d.getProductId() >= 0x2D00 && d.getProductId() <= 0x2D05;
    }

    /** Worth asking to switch: a known maker's device that is not only storage, input, audio, video or a hub, or anything with an ADB interface */
    public static boolean looksLikeAndroid(UsbDevice d) {
        if (isAccessoryMode(d)) return false;
        boolean other = false;
        for (int i = 0; i < d.getInterfaceCount(); i++) {
            UsbInterface f = d.getInterface(i);
            int c = f.getInterfaceClass();
            if (c == UsbConstants.USB_CLASS_VENDOR_SPEC && f.getInterfaceSubclass() == 0x42 && f.getInterfaceProtocol() == 1) return true;   // ADB
            if (c != UsbConstants.USB_CLASS_MASS_STORAGE && c != UsbConstants.USB_CLASS_HID && c != UsbConstants.USB_CLASS_AUDIO
                    && c != UsbConstants.USB_CLASS_HUB && c != UsbConstants.USB_CLASS_VIDEO) other = true;
        }
        if (d.getInterfaceCount() > 0 && !other) return false;
        int v = d.getVendorId();
        for (int x : ANDROID_VENDORS) if (x == v) return true;
        return false;
    }

    /**
     * Asks the device to become an accessory that the app of the other role opens: sends the identity and START. The device then leaves the bus and comes back as
     * an accessory-mode device (isAccessoryMode). False if it does not speak the protocol.
     */
    public static boolean switchToAccessory(UsbManager usb, UsbDevice d, boolean forScreen) {
        UsbDeviceConnection c = usb.openDevice(d);
        if (c == null) return false;
        try {
            byte[] v = new byte[2];
            int r = c.controlTransfer(UsbConstants.USB_DIR_IN | UsbConstants.USB_TYPE_VENDOR, GET_PROTOCOL, 0, 0, v, 2, 1000);
            int protocol = r == 2 ? (v[0] & 0xff) | ((v[1] & 0xff) << 8) : 0;
            if (protocol < 1) return false;
            String[] id = { MANUFACTURER, forScreen ? MODEL_SCREEN : MODEL_SOURCE, DESCRIPTION, VERSION, URI, SERIAL };
            for (int i = 0; i < id.length; i++) {
                byte[] s = (id[i] + "\0").getBytes(StandardCharsets.UTF_8);
                if (c.controlTransfer(UsbConstants.USB_DIR_OUT | UsbConstants.USB_TYPE_VENDOR, SEND_STRING, 0, i, s, s.length, 1000) < 0) return false;
            }
            return c.controlTransfer(UsbConstants.USB_DIR_OUT | UsbConstants.USB_TYPE_VENDOR, START, 0, 0, null, 0, 1000) >= 0;
        } finally {
            c.close();
        }
    }

    /** The accessory a host of the other role made of this device for this app (screen: the screen app's) */
    public static boolean matches(UsbAccessory a, boolean screen) {
        return MANUFACTURER.equals(a.getManufacturer()) && (screen ? MODEL_SCREEN : MODEL_SOURCE).equals(a.getModel());
    }
}
