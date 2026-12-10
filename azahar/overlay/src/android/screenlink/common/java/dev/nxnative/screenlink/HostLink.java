// SPDX-License-Identifier: GPL-3.0-or-later
// Banana Native screen link (azahar/README.md)
package dev.nxnative.screenlink;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.SystemClock;

import java.io.IOException;

/** This device is the USB host and the other one an Android accessory (after Aoa.switchToAccessory): the accessory interface's two bulk endpoints */
final class HostLink implements Link {
    private final UsbDevice device;
    private final UsbDeviceConnection conn;
    private final UsbInterface intf;
    private final UsbEndpoint in, out;
    private volatile boolean closed;

    private HostLink(UsbDevice device, UsbDeviceConnection conn, UsbInterface intf, UsbEndpoint in, UsbEndpoint out) {
        this.device = device;
        this.conn = conn;
        this.intf = intf;
        this.in = in;
        this.out = out;
    }

    static HostLink open(UsbManager usb, UsbDevice d) throws IOException {
        for (int i = 0; i < d.getInterfaceCount(); i++) {
            UsbInterface f = d.getInterface(i);
            UsbEndpoint in = null, out = null;
            for (int e = 0; e < f.getEndpointCount(); e++) {
                UsbEndpoint ep = f.getEndpoint(e);
                if (ep.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
                if (ep.getDirection() == UsbConstants.USB_DIR_IN) { if (in == null) in = ep; }
                else if (out == null) out = ep;
            }
            if (in == null || out == null) continue;   // the accessory interface is the first with a bulk pair (the second, with ADB, is skipped)
            UsbDeviceConnection c = usb.openDevice(d);
            if (c == null) throw new IOException("cannot open " + d.getDeviceName());
            if (!c.claimInterface(f, true)) { c.close(); throw new IOException("cannot claim the accessory interface of " + d.getDeviceName()); }
            return new HostLink(d, c, f, in, out);
        }
        throw new IOException("no bulk endpoints on " + d.getDeviceName());
    }

    UsbDevice device() { return device; }

    @Override public int read(byte[] b, int off, int len) throws IOException {
        for (;;) {
            if (closed) return -1;
            long t0 = SystemClock.elapsedRealtime();
            int r = conn.bulkTransfer(in, b, off, len, 500);
            if (r > 0) return r;
            if (r < 0 && SystemClock.elapsedRealtime() - t0 < 300) {   // failed at once, not a timeout: the device is gone
                if (closed) return -1;
                throw new IOException("bulk read failed on " + device.getDeviceName());
            }
        }
    }

    @Override public void write(byte[] b, int off, int len) throws IOException {
        int done = 0;
        while (done < len) {
            if (closed) throw new IOException("screen link closed");
            int r = conn.bulkTransfer(out, b, off + done, len - done, 2000);
            if (r < 0) throw new IOException("bulk write failed on " + device.getDeviceName());
            done += r;
        }
    }

    @Override public String describe() { return "USB host to " + device.getDeviceName() + String.format(" (%04x:%04x)", device.getVendorId(), device.getProductId()); }

    @Override public void close() {
        if (closed) return;
        closed = true;
        try { conn.releaseInterface(intf); } catch (RuntimeException ignored) { /* gone */ }
        conn.close();
    }
}
