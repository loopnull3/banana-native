// SPDX-License-Identifier: GPL-3.0-or-later
// Banana Native screen link (azahar/README.md)
package dev.nxnative.screenlink;

import android.content.Context;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.Surface;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * The emulator's side: while a screen app is linked, a private display whose picture is H.264-encoded and sent to it. The host shows the bottom screen on that
 * display (a Presentation) and takes the screen's touches. Main thread, except onTouch, which comes on the link's reader thread.
 */
public final class ScreenSource implements LinkManager.Listener {
    public interface Host {
        /** The display is ready: show the picture on it */
        void onDisplay(Display d);

        /** The display is about to go: move the picture back */
        void onDisplayGone();

        /** A touch on the screen (Wire.DOWN / MOVE / UP) in the display's pixels */
        void onTouch(int action, float x, float y);
    }

    private static final String TAG = LinkManager.TAG;
    private static final String MIME = MediaFormat.MIMETYPE_VIDEO_AVC;
    /** The largest picture: 4x the 3DS's 320x240 bottom screen */
    private static final int MAX_HEIGHT = 960;

    private final Context ctx;
    private final Host host;
    private final LinkManager links;
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean active;
    private Session session;
    private Encoder enc;
    private volatile int width, height;

    public ScreenSource(Context c, Host h) {
        ctx = c.getApplicationContext();
        host = h;
        links = LinkManager.get(ctx, false);
    }

    public static void handleIntent(Context c, Intent i) { LinkManager.get(c, false).handleIntent(i); }

    /** A game started: send its bottom screen whenever a screen is linked */
    public void start() {
        active = true;
        links.setListener(this);
        links.start();
    }

    /** The game ended: stop the picture (the link stays for the next game) */
    public void stop() {
        active = false;
        links.setListener(null);
        stopVideo(true);
        session = null;
    }

    /** The display carrying the picture, or null */
    public Display display() {
        Encoder e = enc;
        return e == null ? null : e.vd.getDisplay();
    }

    @Override public void onLink(Session s) {
        session = s;
        if (s.peerRole() == Wire.ROLE_SCREEN) startVideo();   // linked before this game: the screen's HELLO came already
    }

    @Override public void onMessage(Session s, Wire.Msg m) {
        switch (m.type) {
            case Wire.HELLO:
                main.post(() -> { if (session == s && active) startVideo(); });
                break;
            case Wire.KEYFRAME:
                main.post(() -> {
                    if (session == s && enc != null) {
                        enc.sendConfig();
                        enc.keyFrame();
                    }
                });
                break;
            case Wire.BYE:
                main.post(() -> { if (session == s) stopVideo(false); });
                break;
            case Wire.TOUCH: {
                ByteBuffer b = m.payload();
                if (b.remaining() < 8) break;
                float x = b.getFloat(), y = b.getFloat();
                int action = m.flags;
                float px = Math.max(0f, Math.min(1f, x)) * width, py = Math.max(0f, Math.min(1f, y)) * height;
                main.post(() -> { if (session == s && enc != null) host.onTouch(action, px, py); });
                break;
            }
            default:
                break;
        }
    }

    @Override public void onLinkLost(Session s) {
        if (session != s) return;
        stopVideo(false);
        session = null;
    }

    /** (Re)starts the picture at the size that fits the linked screen; a picture of that size already running only sends its configuration and a key frame again */
    private void startVideo() {
        Session s = session;
        if (s == null || s.closed() || s.peerRole() != Wire.ROLE_SCREEN) return;
        int sw = s.peerValue(0), sh = s.peerValue(1), dpi = s.peerValue(2);
        int h = Math.min(MAX_HEIGHT, sh > 0 ? Math.min(sh, sw > 0 ? sw * 3 / 4 : sh) : MAX_HEIGHT);
        h = Math.max(240, h / 16 * 16);
        int w = h * 4 / 3 / 16 * 16;
        if (enc != null && enc.session == s && enc.w == w && enc.h == h) {
            enc.sendConfig();
            enc.keyFrame();
            return;
        }
        stopVideo(false);
        try {
            enc = new Encoder(s, w, h, dpi > 0 ? dpi : 240);
        } catch (IOException | RuntimeException e) {
            Log.e(TAG, "cannot start the picture for the linked screen", e);
            enc = null;
            return;
        }
        width = w;
        height = h;
        Log.i(TAG, "sending the bottom screen at " + w + "x" + h + " to the linked screen (" + sw + "x" + sh + ")");
        host.onDisplay(enc.vd.getDisplay());
    }

    private void stopVideo(boolean tell) {
        Encoder e = enc;
        if (e == null) return;
        enc = null;
        host.onDisplayGone();
        e.release();
        if (tell && !e.session.closed()) new Thread(() -> e.session.trySend(Wire.STOP, 0, null), "ScreenLinkStop").start();
    }

    /** An encoder whose input surface is a private display, and the thread that sends what it writes */
    private final class Encoder {
        final Session session;
        final int w, h;
        final MediaCodec codec;
        final Surface input;
        final VirtualDisplay vd;
        final Thread out;
        volatile boolean running = true;
        /** VIDEO_CONFIG (and the codec's configuration, once known) go before the next frame: sent from the encoder's thread, so before any frame */
        volatile boolean needHeader = true;
        private byte[] config;

        Encoder(Session s, int w, int h, int dpi) throws IOException {
            this.session = s;
            this.w = w;
            this.h = h;
            int fps = 60;
            int bitrate = (int) Math.min(20_000_000L, (long) w * h * fps / 6);   // about 12 Mbit/s at 1280x960
            MediaCodec c = MediaCodec.createEncoderByType(MIME);
            try {
                try {
                    c.configure(format(w, h, fps, bitrate, true), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                } catch (RuntimeException e) {
                    Log.w(TAG, "the encoder took no low-latency keys (" + e + "); trying without them");
                    c.reset();
                    c.configure(format(w, h, fps, bitrate, false), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                }
                input = c.createInputSurface();
                c.start();
            } catch (RuntimeException e) {
                c.release();
                throw e;
            }
            codec = c;
            DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
            VirtualDisplay v;
            try {
                v = dm.createVirtualDisplay("Banana Screen Link", w, h, dpi, input, DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION);
            } catch (RuntimeException e) {
                v = null;
            }
            if (v == null) {
                release(c, input);
                throw new IOException("cannot create the display for the linked screen");
            }
            vd = v;
            out = new Thread(this::drain, "ScreenLinkEncode");
            out.setPriority(Thread.MAX_PRIORITY);
            out.start();
        }

        private MediaFormat format(int w, int h, int fps, int bitrate, boolean lowLatency) {
            MediaFormat f = MediaFormat.createVideoFormat(MIME, w, h);
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            f.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
            f.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
            f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
            f.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 250_000);   // us: a still picture still reaches a screen that (re)started
            if (lowLatency) {
                f.setInteger(MediaFormat.KEY_PRIORITY, 0);   // real time
                if (Build.VERSION.SDK_INT >= 29) f.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0);
                f.setInteger(MediaFormat.KEY_LATENCY, 1);
            }
            return f;
        }

        /** The screen's decoder restarted: the header and the codec's configuration go again before the next frame, which is a key frame */
        void sendConfig() {
            needHeader = true;
        }

        void keyFrame() {
            if (!running) return;
            Bundle b = new Bundle();
            b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
            try {
                codec.setParameters(b);
            } catch (IllegalStateException ignored) { /* stopping */ }
        }

        private void drain() {
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            byte[] head = new byte[8];
            byte[] mime = MIME.getBytes(StandardCharsets.UTF_8);
            byte[] header = new byte[8 + mime.length];
            ByteBuffer.wrap(header).putInt(w).putInt(h).put(mime);
            long frames = 0, bytes = 0, t0 = System.nanoTime();
            try {
                while (running) {
                    int i = codec.dequeueOutputBuffer(info, 100_000);
                    if (i < 0) continue;   // try again, or the output format (the configuration also comes as a buffer)
                    ByteBuffer b = codec.getOutputBuffer(i);
                    boolean ok = true;
                    if (b != null && info.size > 0) {
                        b.position(info.offset).limit(info.offset + info.size);
                        boolean cfg = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                        boolean key = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                        if (cfg) {
                            byte[] x = new byte[info.size];
                            b.duplicate().get(x);
                            config = x;
                        }
                        ByteBuffer.wrap(head).putLong(0, info.presentationTimeUs);
                        try {
                            if (needHeader) {
                                needHeader = false;
                                session.send(Wire.VIDEO_CONFIG, 0, header);
                                if (!cfg && config != null) session.send(Wire.VIDEO, Wire.F_CONFIG, new byte[8], ByteBuffer.wrap(config));
                            }
                            session.send(Wire.VIDEO, (cfg ? Wire.F_CONFIG : 0) | (key ? Wire.F_KEY : 0), head, b);
                            frames++;
                            bytes += info.size;
                        } catch (IOException e) {
                            ok = false;
                            Log.i(TAG, "the linked screen stopped taking the picture: " + e.getMessage());
                        }
                    }
                    codec.releaseOutputBuffer(i, false);
                    if (!ok) {
                        main.post(() -> { if (enc == this) stopVideo(false); });
                        break;
                    }
                    long t = System.nanoTime();
                    if (t - t0 >= 10_000_000_000L) {
                        Log.i(TAG, String.format(java.util.Locale.ROOT, "linked screen: %.1f fps, %.1f Mbit/s", frames * 1e9 / (t - t0), bytes * 8e3 / (t - t0)));
                        frames = bytes = 0;
                        t0 = t;
                    }
                }
            } catch (IllegalStateException e) {
                if (running) Log.w(TAG, "encoder stopped: " + e);
            }
            release(codec, input);
        }

        /** Main thread: the display goes now; the encoder goes when its thread sees running false */
        void release() {
            running = false;
            vd.release();
        }

        private void release(MediaCodec c, Surface s) {
            try { c.stop(); } catch (RuntimeException ignored) { /* not started or broken */ }
            c.release();
            s.release();
        }
    }
}
