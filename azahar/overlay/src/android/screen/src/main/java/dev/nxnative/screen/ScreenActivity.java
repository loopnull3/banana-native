// SPDX-License-Identifier: GPL-3.0-or-later
// Banana Screen: the second device's app of the Banana Native screen link (azahar/README.md in the Banana Native repository).
package dev.nxnative.screen;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Point;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import dev.nxnative.screenlink.LinkManager;
import dev.nxnative.screenlink.Session;
import dev.nxnative.screenlink.Wire;

/** Shows the picture the linked emulator sends, as large as the display allows at its shape, and sends touches back */
public final class ScreenActivity extends Activity implements LinkManager.Listener, SurfaceHolder.Callback {
    private static final String TAG = "BananaScreen";

    private final Handler main = new Handler(Looper.getMainLooper());
    /** Messages this side sends (touches, key-frame requests): never on the main thread */
    private final ExecutorService sender = Executors.newSingleThreadExecutor();
    private LinkManager links;
    private FrameLayout root;
    private SurfaceView view;
    private TextView status;
    private Surface surface;

    // The picture the source announced (main thread)
    private int picW, picH;
    private String mime;
    // The decoder: made and released on the main thread, fed on the link's reader thread
    private final Object lock = new Object();
    private Decoder dec;
    private byte[] codecConfig;   // reader thread
    private int touchId = -1;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        if (Build.VERSION.SDK_INT >= 28) w.getAttributes().layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        view = new SurfaceView(this);
        view.getHolder().addCallback(this);
        view.setOnTouchListener((v, e) -> touch(v, e));
        root.addView(view, new FrameLayout.LayoutParams(0, 0, Gravity.CENTER));
        status = new TextView(this);
        status.setTextColor(0xFFDDDDDD);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        status.setGravity(Gravity.CENTER);
        int pad = (int) (48 * getResources().getDisplayMetrics().density);
        status.setPadding(pad, pad, pad, pad);
        status.setText(R.string.screen_no_link);
        root.addView(status, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        root.addOnLayoutChangeListener((v, l, t, r, bt, ol, ot, or, ob) -> fit());
        setContentView(root);

        links = LinkManager.get(this, true);
        Point size = displaySize();   // the HELLO of every link this process opens: the display in landscape
        links.setHello(Math.max(size.x, size.y), Math.min(size.x, size.y), getResources().getDisplayMetrics().densityDpi);
        handleIntent(getIntent());
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        handleIntent(i);
    }

    private void handleIntent(Intent i) {
        if (links != null) links.handleIntent(i);
    }

    @Override protected void onStart() {
        super.onStart();
        immersive();
        links.setListener(this);
        links.start();
    }

    @Override protected void onStop() {
        // Out of sight: the emulator stops sending and shows both screens itself until this comes back (start() says HELLO again)
        links.leave();
        links.setListener(null);
        stopDecoder();
        picW = picH = 0;
        showStatus(R.string.screen_no_link);
        super.onStop();
    }

    @Override protected void onDestroy() {
        sender.shutdown();
        super.onDestroy();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) immersive();
    }

    // --- the link

    @Override public void onLink(Session s) {
        showStatus(R.string.screen_no_game);
    }

    @Override public void onLinkLost(Session s) {
        stopDecoder();
        picW = picH = 0;
        showStatus(R.string.screen_no_link);
    }

    @Override public void onMessage(Session s, Wire.Msg m) {
        switch (m.type) {
            case Wire.VIDEO_CONFIG: {
                ByteBuffer b = m.payload();
                if (b.remaining() < 8) return;
                int w = b.getInt(), h = b.getInt();
                byte[] t = new byte[b.remaining()];
                b.get(t);
                String type = new String(t, StandardCharsets.UTF_8);
                main.post(() -> picture(s, w, h, type));
                break;
            }
            case Wire.VIDEO: {
                if (m.len <= 8) return;
                ByteBuffer b = m.payload();
                long pts = b.getLong();
                boolean cfg = (m.flags & Wire.F_CONFIG) != 0, key = (m.flags & Wire.F_KEY) != 0;
                if (cfg) {
                    byte[] c = new byte[m.len - 8];
                    System.arraycopy(m.data, 8, c, 0, c.length);
                    codecConfig = c;
                }
                boolean wantKey;
                synchronized (lock) {
                    Decoder d = dec;
                    if (d == null) return;
                    if (!d.configured && !cfg && codecConfig != null) d.configured = d.feed(codecConfig, 0, codecConfig.length, 0, true);
                    if (cfg) {
                        d.configured = d.feed(m.data, 8, m.len - 8, pts, true);
                        return;
                    }
                    if (d.needKey && !key) return;   // a frame that needs ones the decoder did not get
                    wantKey = !d.feed(m.data, 8, m.len - 8, pts, false);
                    if (wantKey) d.needKey = true;
                }
                if (wantKey) send(s, Wire.KEYFRAME, 0, null);
                break;
            }
            case Wire.STOP:
            case Wire.BYE:
                main.post(() -> {
                    stopDecoder();
                    picW = picH = 0;
                    fit();
                    showStatus(R.string.screen_no_game);
                });
                break;
            default:
                break;
        }
    }

    /** Main thread: the source announced its picture */
    private void picture(Session s, int w, int h, String type) {
        if (links.session() != s || w <= 0 || h <= 0) return;
        boolean same = w == picW && h == picH && type.equals(mime) && dec != null;
        picW = w;
        picH = h;
        mime = type;
        fit();
        if (!same) startDecoder();
        if (dec == null) showStatus(R.string.screen_starting);
    }

    private void startDecoder() {
        stopDecoder();
        Session s = links.session();
        if (surface == null || s == null || picW <= 0) return;
        Decoder d;
        try {
            d = new Decoder(surface, mime, picW, picH);
        } catch (IOException | RuntimeException e) {
            Log.e(TAG, "cannot start the decoder for " + mime + " " + picW + "x" + picH, e);
            return;
        }
        synchronized (lock) {
            dec = d;
        }
        status.setVisibility(View.GONE);
        send(s, Wire.KEYFRAME, 0, null);   // the configuration and a key frame for this decoder
    }

    private void stopDecoder() {
        Decoder d;
        synchronized (lock) {
            d = dec;
            dec = null;
        }
        if (d != null) d.release();
    }

    private void send(Session s, int type, int flags, byte[] payload) {
        try {
            sender.execute(() -> s.trySend(type, flags, payload));
        } catch (java.util.concurrent.RejectedExecutionException ignored) { /* closing */ }
    }

    // --- the view

    @Override public void surfaceCreated(SurfaceHolder h) {
        surface = h.getSurface();
        if (picW > 0) startDecoder();
    }

    @Override public void surfaceChanged(SurfaceHolder h, int format, int width, int height) {}

    @Override public void surfaceDestroyed(SurfaceHolder h) {
        stopDecoder();
        surface = null;
    }

    /** The picture view: the largest rectangle of the picture's shape (4:3 before one is known) in the window */
    private void fit() {
        int W = root.getWidth(), H = root.getHeight();
        if (W <= 0 || H <= 0) return;
        int pw = picW > 0 ? picW : 4, ph = picH > 0 ? picH : 3;
        int w = W, h = (int) ((long) W * ph / pw);
        if (h > H) {
            h = H;
            w = (int) ((long) H * pw / ph);
        }
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) view.getLayoutParams();
        if (lp.width == w && lp.height == h) return;
        lp.width = w;
        lp.height = h;
        view.setLayoutParams(lp);
    }

    private void showStatus(int text) {
        status.setText(text);
        status.setVisibility(View.VISIBLE);
    }

    private boolean touch(View v, MotionEvent e) {
        Session s = links.session();
        if (s == null || dec == null) return true;
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) v.requestUnbufferedDispatch(e);
        int idx = e.getActionIndex(), id = e.getPointerId(idx);
        float w = v.getWidth(), h = v.getHeight();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN:
                if (touchId == -1) {
                    touchId = id;
                    send(s, Wire.TOUCH, Wire.DOWN, xy(e.getX(idx) / w, e.getY(idx) / h));
                }
                break;
            case MotionEvent.ACTION_MOVE: {
                int i = e.findPointerIndex(touchId);
                if (i >= 0) send(s, Wire.TOUCH, Wire.MOVE, xy(e.getX(i) / w, e.getY(i) / h));
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_CANCEL:
                if (id == touchId || e.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                    touchId = -1;
                    send(s, Wire.TOUCH, Wire.UP, xy(0f, 0f));
                }
                break;
            default:
                break;
        }
        return true;
    }

    private static byte[] xy(float x, float y) {
        return ByteBuffer.allocate(8).putFloat(x).putFloat(y).array();
    }

    private Point displaySize() {
        Point p = new Point();
        if (Build.VERSION.SDK_INT >= 30) {
            android.graphics.Rect r = getWindowManager().getMaximumWindowMetrics().getBounds();
            p.set(r.width(), r.height());
        } else {
            Display d = getWindowManager().getDefaultDisplay();
            DisplayMetrics m = new DisplayMetrics();
            d.getRealMetrics(m);
            p.set(m.widthPixels, m.heightPixels);
        }
        return p;
    }

    @SuppressWarnings("deprecation")
    private void immersive() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        }
    }

    /** A hardware decoder drawing straight to the view; its output thread shows each frame as soon as it is decoded */
    private static final class Decoder {
        final MediaCodec codec;
        final Thread out;
        volatile boolean running = true;
        // under ScreenActivity.lock
        boolean configured, needKey = true;

        Decoder(Surface s, String mime, int w, int h) throws IOException {
            MediaCodec c = MediaCodec.createDecoderByType(mime);
            try {
                try {
                    c.configure(format(mime, w, h, true), s, null, 0);
                } catch (RuntimeException e) {
                    Log.w(TAG, "the decoder took no low-latency keys (" + e + "); trying without them");
                    c.reset();
                    c.configure(format(mime, w, h, false), s, null, 0);
                }
                c.start();
            } catch (RuntimeException e) {
                c.release();
                throw e;
            }
            codec = c;
            out = new Thread(this::drain, "BananaScreenDecode");
            out.setPriority(Thread.MAX_PRIORITY);
            out.start();
        }

        private static MediaFormat format(String mime, int w, int h, boolean lowLatency) {
            MediaFormat f = MediaFormat.createVideoFormat(mime, w, h);
            if (lowLatency) {
                f.setInteger(MediaFormat.KEY_PRIORITY, 0);   // real time
                if (Build.VERSION.SDK_INT >= 30) f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
            }
            return f;
        }

        /** Queues one access unit; false if the decoder had no room for it in time (the caller then waits for a key frame) */
        boolean feed(byte[] data, int off, int len, long pts, boolean config) {
            if (!running) return false;
            try {
                int i = codec.dequeueInputBuffer(30_000);
                if (i < 0) return false;
                ByteBuffer b = codec.getInputBuffer(i);
                if (b == null || b.capacity() < len) {
                    codec.queueInputBuffer(i, 0, 0, pts, 0);
                    return false;
                }
                b.clear();
                b.put(data, off, len);
                codec.queueInputBuffer(i, 0, len, pts, config ? MediaCodec.BUFFER_FLAG_CODEC_CONFIG : 0);
                if (!config) needKey = false;
                return true;
            } catch (IllegalStateException e) {
                return false;
            }
        }

        private void drain() {
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            try {
                while (running) {
                    int i = codec.dequeueOutputBuffer(info, 100_000);
                    if (i >= 0) codec.releaseOutputBuffer(i, info.size > 0);
                }
            } catch (IllegalStateException e) {
                if (running) Log.w(TAG, "decoder stopped: " + e);
            }
            try { codec.stop(); } catch (RuntimeException ignored) { /* broken */ }
            codec.release();
        }

        /** Stops the decoder before the view's surface goes: its thread releases it within one wait */
        void release() {
            running = false;
            try {
                out.join(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
