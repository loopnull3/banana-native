// SPDX-License-Identifier: GPL-3.0-or-later
// Banana Native screen link (azahar/README.md)
package dev.nxnative.screenlink;

import android.hardware.usb.UsbAccessory;
import android.hardware.usb.UsbManager;
import android.os.ParcelFileDescriptor;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;

/** This device is the Android accessory and the other one the USB host (which sent our identity, Aoa.identity): the accessory's file */
final class AccessoryLink implements Link {
    private final UsbAccessory accessory;
    private final ParcelFileDescriptor pfd;
    private final FileInputStream in;
    private final FileOutputStream out;
    private volatile boolean closed;

    private AccessoryLink(UsbAccessory accessory, ParcelFileDescriptor pfd) {
        this.accessory = accessory;
        this.pfd = pfd;
        this.in = new FileInputStream(pfd.getFileDescriptor());
        this.out = new FileOutputStream(pfd.getFileDescriptor());
    }

    static AccessoryLink open(UsbManager usb, UsbAccessory a) throws IOException {
        ParcelFileDescriptor p = usb.openAccessory(a);
        if (p == null) throw new IOException("cannot open the accessory " + a.getModel());
        return new AccessoryLink(a, p);
    }

    UsbAccessory accessory() { return accessory; }

    @Override public int read(byte[] b, int off, int len) throws IOException {
        if (closed) return -1;
        try {
            return in.read(b, off, len);
        } catch (IOException e) {
            if (closed) return -1;
            throw e;
        }
    }

    @Override public void write(byte[] b, int off, int len) throws IOException {
        if (closed) throw new IOException("screen link closed");
        out.write(b, off, len);
    }

    @Override public String describe() { return "USB accessory of " + accessory.getManufacturer() + " " + accessory.getModel(); }

    @Override public void close() {
        if (closed) return;
        closed = true;
        try { pfd.close(); } catch (IOException ignored) { /* gone */ }
    }
}
