// SPDX-License-Identifier: GPL-3.0-or-later
// Banana Native screen link (azahar/README.md): the messages two Android devices exchange over a USB cable.
package dev.nxnative.screenlink;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * The wire format of the screen link. Every message is an 8-byte header (type u8, flags u8, the bytes 'N' 'X', payload length u32, big-endian) and its payload:
 * <ul>
 * <li>HELLO, both ways when a side opens the link: version u32, role u32 (ROLE_SOURCE / ROLE_SCREEN), then for the screen its display's width, height
 * (landscape) and density u32. A side answers a HELLO without F_REPLY with its own, flagged F_REPLY: either side can restart and find the other.</li>
 * <li>VIDEO_CONFIG, source to screen: the picture's width and height u32, then the codec's MIME type (UTF-8).</li>
 * <li>VIDEO, source to screen: presentation time u64 (us), then one encoded access unit; flags F_CONFIG (the codec's configuration: SPS/PPS) and F_KEY.</li>
 * <li>TOUCH, screen to source: flags the action (DOWN / MOVE / UP), payload x and y float, 0-1 across the picture.</li>
 * <li>KEYFRAME, screen to source: the decoder (re)started and needs the configuration and a key frame.</li>
 * <li>STOP, source to screen: the picture ended (the game was closed); the next VIDEO_CONFIG starts another.</li>
 * <li>BYE, either way: the side is leaving.</li>
 * <li>NOP: padding, skipped.</li>
 * </ul>
 * USB bulk transfers: Android's accessory function reads at most 16 KiB a transfer and a transfer ends at a short packet, so the writer sends at most CHUNK bytes a
 * transfer, the reader always asks for CHUNK bytes, and a message whose length is a whole number of 64-byte packets is followed by a NOP (no zero-length packet is
 * needed on either side, which Android's bulkTransfer does not send). A message always starts a transfer, and all its transfers but the last are whole chunks, so a
 * reader finds a message cut off when the other side went away (Reader.next) and starts again with the next one.
 */
public final class Wire {
    private Wire() {}

    public static final int VERSION = 1;
    public static final int NOP = 0, HELLO = 1, VIDEO_CONFIG = 2, VIDEO = 3, TOUCH = 4, KEYFRAME = 5, BYE = 6, STOP = 7;
    public static final int ROLE_SOURCE = 1, ROLE_SCREEN = 2;
    public static final int F_CONFIG = 1, F_KEY = 2, F_REPLY = 1;
    public static final int DOWN = 0, MOVE = 1, UP = 2;
    public static final int HEADER = 8;
    /** The most one USB transfer carries (Android's f_accessory buffer) */
    public static final int CHUNK = 16384;
    static final int PACKET = 64;
    private static final byte MAGIC0 = 'N', MAGIC1 = 'X';
    static final int MAX_PAYLOAD = 16 << 20;

    /** One message: its payload is data[0, len) */
    public static final class Msg {
        public int type, flags, len;
        public byte[] data = new byte[256];

        public ByteBuffer payload() { return ByteBuffer.wrap(data, 0, len).order(ByteOrder.BIG_ENDIAN); }
    }

    /** Sends messages over a link; safe to call from several threads */
    public static final class Writer {
        private final Link link;
        private byte[] buf = new byte[CHUNK];

        public Writer(Link link) { this.link = link; }

        /** A message whose payload is head[0, head.length) and then body's remaining bytes (either may be null); body's position is left as it was */
        public synchronized void send(int type, int flags, byte[] head, ByteBuffer body) throws IOException {
            int hl = head == null ? 0 : head.length, bl = body == null ? 0 : body.remaining();
            int total = HEADER + hl + bl;
            int pad = total % PACKET == 0 ? HEADER : 0;   // a NOP after it: the last transfer never ends on a full packet
            int n = total + pad;
            if (buf.length < n) buf = new byte[Math.max(n, buf.length * 2)];
            header(buf, 0, type, flags, hl + bl);
            if (hl > 0) System.arraycopy(head, 0, buf, HEADER, hl);
            if (bl > 0) body.duplicate().get(buf, HEADER + hl, bl);
            if (pad > 0) header(buf, total, NOP, 0, 0);
            for (int o = 0; o < n; o += CHUNK) link.write(buf, o, Math.min(CHUNK, n - o));
        }

        public void send(int type, int flags, byte[] payload) throws IOException { send(type, flags, payload, null); }

        private static void header(byte[] b, int o, int type, int flags, int len) {
            b[o] = (byte) type;
            b[o + 1] = (byte) flags;
            b[o + 2] = MAGIC0;
            b[o + 3] = MAGIC1;
            b[o + 4] = (byte) (len >>> 24);
            b[o + 5] = (byte) (len >>> 16);
            b[o + 6] = (byte) (len >>> 8);
            b[o + 7] = (byte) len;
        }
    }

    /** Reads messages from a link, one thread */
    public static final class Reader {
        private final Link link;
        private byte[] buf = new byte[CHUNK * 4];
        private int start, end;
        /** Where the last transfer read begins in buf */
        private int last;
        /** Transfers dropped while finding the next message (for logs) */
        public int dropped;

        public Reader(Link link) { this.link = link; }

        /**
         * The next message other than NOP, into m (its data array grows as needed); EOFException at the link's end. A message the other side cut off (it went
         * away mid-message and started again) shows by the writer's rules: only a message's last transfer is short, and only a NOP follows a message in its last
         * transfer. Such a message is dropped, and reading starts again at the transfer that broke the rule (a new message starts a transfer).
         */
        public Msg next(Msg m) throws IOException {
            for (;;) {
                int have = end - start, need = HEADER;
                if (have >= HEADER) {
                    int len = ((buf[start + 4] & 0xff) << 24) | ((buf[start + 5] & 0xff) << 16) | ((buf[start + 6] & 0xff) << 8) | (buf[start + 7] & 0xff);
                    if (buf[start + 2] != MAGIC0 || buf[start + 3] != MAGIC1 || len < 0 || len > MAX_PAYLOAD) {
                        start = end = last = 0;   // not a header: the rest of a cut-off message
                        dropped++;
                        continue;
                    }
                    need = HEADER + len;
                    if (have >= need) {
                        int type = buf[start] & 0xff, flags = buf[start + 1] & 0xff;
                        int after = have - need;   // what the message's last transfer holds after it: nothing, or its NOP
                        if (after != 0 && !(after == HEADER && (buf[start + need] & 0xff) == NOP && buf[start + need + 2] == MAGIC0
                                && buf[start + need + 3] == MAGIC1)) {
                            restart();
                            continue;
                        }
                        if (type != NOP) {
                            if (m.data.length < len) m.data = new byte[Math.max(len, m.data.length * 2)];
                            System.arraycopy(buf, start + HEADER, m.data, 0, len);
                            m.type = type;
                            m.flags = flags;
                            m.len = len;
                        }
                        start += need;
                        if (start == end) start = end = last = 0;
                        if (type != NOP) return m;
                        continue;
                    }
                }
                // room for a whole transfer after the bytes held (the reader always asks for CHUNK bytes: a transfer is never split)
                if (buf.length - end < CHUNK) {
                    System.arraycopy(buf, start, buf, 0, have);
                    last -= start;
                    start = 0;
                    end = have;
                    if (buf.length - end < CHUNK || buf.length < need + CHUNK) {
                        byte[] b = new byte[Math.max(buf.length * 2, need + CHUNK)];
                        System.arraycopy(buf, 0, b, 0, end);
                        buf = b;
                    }
                }
                last = end;
                int r = link.read(buf, end, CHUNK);
                if (r < 0) throw new EOFException("screen link closed");
                end += r;
                if (r < CHUNK && end - start < HEADER) { start = end = last = 0; dropped++; }   // a short transfer ends a message, and none is this short
                else if (r < CHUNK && end - start < need) restart();   // a short transfer that does not end the message
            }
        }

        /** Drops the message being read: everything before the last transfer, or everything when the message began in it */
        private void restart() {
            dropped++;
            if (last > start) start = last;
            else start = end = last = 0;
        }
    }

    public static byte[] ints(int... v) {
        ByteBuffer b = ByteBuffer.allocate(v.length * 4).order(ByteOrder.BIG_ENDIAN);
        for (int x : v) b.putInt(x);
        return b.array();
    }
}
