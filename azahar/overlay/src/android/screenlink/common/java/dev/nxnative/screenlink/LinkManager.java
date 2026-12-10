// SPDX-License-Identifier: GPL-3.0-or-later
// Banana Native screen link (azahar/README.md)
package dev.nxnative.screenlink;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbAccessory;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;

/**
 * Finds the other device and keeps one link to it, in either USB role: as host this app switches the device to accessory mode (Aoa) and opens it (HostLink); as
 * accessory it opens what the host made of it (AccessoryLink). One per process; everything but onMessage runs on the main thread.
 *
 * Permission: the app's activity with the USB filters gets the device or accessory with permission granted when the person accepts Android's "open with" question
 * (handleIntent). A device switched to accessory mode comes back as a Google one, which the filter matches too, so Android asks that question again and this class
 * does not ask as well. Only start() asks itself, for a device that was there before the app started.
 */
public final class LinkManager {
    static final String TAG = "ScreenLink";
    private static final String USB_STATE = "android.hardware.usb.action.USB_STATE";

    public interface Listener {
        /** Main thread: a link is open (the other side's HELLO arrives as a message) */
        void onLink(Session s);

        /** The reader's thread: a message (a HELLO and a BYE after the session took them) */
        void onMessage(Session s, Wire.Msg m);

        /** Main thread: the link is gone */
        void onLinkLost(Session s);
    }

    private static LinkManager instance;

    /** screen: this app shows the picture (the receiver); else it sends it (the emulator) */
    public static synchronized LinkManager get(Context c, boolean screen) {
        if (instance == null) instance = new LinkManager(c.getApplicationContext(), screen);
        return instance;
    }

    private final Context app;
    private final boolean screen;
    private final UsbManager usb;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final String permissionAction;
    private final Set<String> asked = new HashSet<>();
    private volatile Listener listener;
    private Session session;
    private boolean registered;
    /** Between start() and leave(): looks for the other device by itself, and answers its HELLO with HELLO (else BYE: away) */
    private volatile boolean active;
    private int[] hello = new int[0];

    private LinkManager(Context app, boolean screen) {
        this.app = app;
        this.screen = screen;
        this.usb = (UsbManager) app.getSystemService(Context.USB_SERVICE);
        this.permissionAction = app.getPackageName() + ".SCREEN_LINK_PERMISSION";
    }

    /** The values after the role in this side's HELLO (the screen: width, height, density) */
    public void setHello(int... values) { hello = values.clone(); }

    public void setListener(Listener l) {
        listener = l;
        if (l != null && session != null) l.onLink(session);
    }

    public Session session() { return session; }

    /** Starts watching USB and looks for the other device now, asking for permission for one found; with a link open, says HELLO again (back from leave()) */
    public void start() {
        if (usb == null) return;
        register();
        active = true;
        Session s = session;
        if (s != null) {
            new Thread(() -> {
                try {
                    s.sendHello(false);
                } catch (IOException ignored) { /* the reader notices */ }
            }, "ScreenLinkHello").start();
            return;
        }
        scan(true);
    }

    private void register() {
        if (!registered) {
            registered = true;
            IntentFilter f = new IntentFilter();
            f.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
            f.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
            f.addAction(UsbManager.ACTION_USB_ACCESSORY_DETACHED);
            f.addAction(USB_STATE);
            f.addAction(permissionAction);
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED);
            else app.registerReceiver(receiver, f);
        }
    }

    /**
     * Says BYE and stops looking until start() (the screen app when it goes out of sight). The link stays open: an accessory's file cannot be opened again while
     * the reader's thread still waits in it, and start() only has to say HELLO.
     */
    public void leave() {
        active = false;
        Session s = session;
        if (s != null) new Thread(() -> s.trySend(Wire.BYE, 0, null), "ScreenLinkBye").start();
    }

    /** An intent from the activity with the USB filters: the device or accessory comes with permission */
    public void handleIntent(Intent i) {
        if (i == null || usb == null) return;
        register();
        String a = i.getAction();
        if (UsbManager.ACTION_USB_ACCESSORY_ATTACHED.equals(a)) {
            UsbAccessory acc = i.getParcelableExtra(UsbManager.EXTRA_ACCESSORY);
            if (acc != null) accessory(acc);
        } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(a)) {
            UsbDevice d = i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
            if (d != null) device(d, false);
        }
    }

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            String a = i.getAction();
            if (a == null) return;
            if (a.equals(permissionAction)) {
                UsbDevice d = i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                UsbAccessory acc = i.getParcelableExtra(UsbManager.EXTRA_ACCESSORY);
                if (!i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                    Log.i(TAG, "USB permission refused");
                } else if (acc != null) {
                    accessory(acc);
                } else if (d != null) {
                    device(d, false);
                }
            } else if (a.equals(UsbManager.ACTION_USB_DEVICE_ATTACHED)) {
                UsbDevice d = i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if (active && d != null && usb.hasPermission(d)) device(d, false);   // else Android asks through the activity's filter
            } else if (a.equals(UsbManager.ACTION_USB_DEVICE_DETACHED)) {
                UsbDevice d = i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if (d == null) return;
                asked.remove(d.getDeviceName());
                Session s = session;
                if (s != null && s.link instanceof HostLink && ((HostLink) s.link).device().getDeviceName().equals(d.getDeviceName())) lost(s, "unplugged");
            } else if (a.equals(UsbManager.ACTION_USB_ACCESSORY_DETACHED)) {
                asked.remove("accessory");
                Session s = session;
                if (s != null && s.link instanceof AccessoryLink) lost(s, "unplugged");
            } else if (a.equals(USB_STATE)) {
                if (active && session == null && i.getBooleanExtra("accessory", false)) scan(false);
            }
        }
    };

    private void scan(boolean ask) {
        if (session != null) return;
        UsbAccessory[] accs = usb.getAccessoryList();
        if (accs != null) {
            for (UsbAccessory a : accs) {
                if (!Aoa.matches(a, screen)) continue;
                if (usb.hasPermission(a)) { accessory(a); return; }
                if (ask) { request(null, a); return; }
            }
        }
        for (UsbDevice d : usb.getDeviceList().values()) {
            if (!Aoa.isAccessoryMode(d)) continue;
            if (usb.hasPermission(d)) { device(d, true); if (session != null) return; }
            else if (ask) { request(d, null); return; }
        }
        for (UsbDevice d : usb.getDeviceList().values()) {
            if (!Aoa.looksLikeAndroid(d)) continue;
            if (usb.hasPermission(d)) device(d, true);
            else if (ask) { request(d, null); return; }
        }
    }

    private void request(UsbDevice d, UsbAccessory a) {
        String key = d != null ? d.getDeviceName() : "accessory";
        if (!asked.add(key)) return;
        Intent i = new Intent(permissionAction).setPackage(app.getPackageName());
        int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
        PendingIntent pi = PendingIntent.getBroadcast(app, 0, i, flags);
        if (d != null) usb.requestPermission(d, pi);
        else usb.requestPermission(a, pi);
    }

    /** A device with permission: open it if it is in accessory mode, else ask it to switch (quiet: from a scan, no log for devices that refuse) */
    private void device(UsbDevice d, boolean quiet) {
        if (session != null) return;
        if (Aoa.isAccessoryMode(d)) {
            try {
                open(HostLink.open(usb, d));
            } catch (IOException e) {
                Log.w(TAG, "cannot open the accessory-mode device: " + e.getMessage());
            }
            return;
        }
        if (!Aoa.looksLikeAndroid(d) && quiet) return;
        boolean ok = Aoa.switchToAccessory(usb, d, !screen);
        if (ok) Log.i(TAG, String.format("asked %04x:%04x to become the %s's accessory", d.getVendorId(), d.getProductId(), screen ? "screen" : "source"));
        else if (!quiet) Log.i(TAG, String.format("%04x:%04x does not speak Android Open Accessory", d.getVendorId(), d.getProductId()));
    }

    private void accessory(UsbAccessory a) {
        if (session != null || !Aoa.matches(a, screen)) return;
        try {
            open(AccessoryLink.open(usb, a));
        } catch (IOException e) {
            Log.w(TAG, "cannot open the accessory: " + e.getMessage());
        }
    }

    private void open(Link l) {
        Session s = new Session(l, screen, hello);
        session = s;
        Log.i(TAG, "linked: " + l.describe());
        Thread t = new Thread(() -> read(s), "ScreenLinkRead");
        t.setPriority(Thread.MAX_PRIORITY);
        t.start();
        Listener li = listener;
        if (li != null) li.onLink(s);
    }

    private void read(Session s) {
        Wire.Reader r = new Wire.Reader(s.link);
        Wire.Msg m = new Wire.Msg();
        String why = "closed";
        try {
            if (active) s.sendHello(false);
            for (;;) {
                r.next(m);
                if (m.type == Wire.HELLO) {
                    if (!s.takeHello(m)) { Log.w(TAG, "HELLO from an app of another version or the same role; ignored"); continue; }
                    if ((m.flags & Wire.F_REPLY) == 0) {
                        if (active) s.sendHello(true);
                        else s.send(Wire.BYE, 0, null);   // away: the other side waits for this one's HELLO
                    }
                } else if (m.type == Wire.BYE) {
                    s.peerLeft();
                }
                Listener l = listener;
                if (l != null) l.onMessage(s, m);
            }
        } catch (IOException e) {
            why = e.getMessage();
        } catch (RuntimeException e) {
            why = e.toString();
            Log.e(TAG, "screen link reader failed", e);
        }
        String w = why;
        main.post(() -> lost(s, w));
    }

    private void lost(Session s, String why) {
        if (s.closed) return;
        s.close();
        if (session != s) return;
        session = null;
        Log.i(TAG, "link ended: " + why);
        Listener l = listener;
        if (l != null) l.onLinkLost(s);
        main.postDelayed(() -> { if (active) scan(false); }, 1000);
    }
}
