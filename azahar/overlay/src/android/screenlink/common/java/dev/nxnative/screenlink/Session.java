// SPDX-License-Identifier: GPL-3.0-or-later
// Banana Native screen link (azahar/README.md)
package dev.nxnative.screenlink;

import java.io.IOException;
import java.nio.ByteBuffer;

/** One open link and what the other side said in its HELLO */
public final class Session {
    public final Link link;
    private final Wire.Writer writer;
    private final int role;
    private final int[] hello;
    volatile boolean closed;
    private volatile int[] peer;   // role, then the HELLO's other values; null until the other side said HELLO (again null after its BYE)

    Session(Link link, boolean screen, int[] hello) {
        this.link = link;
        this.writer = new Wire.Writer(link);
        this.role = screen ? Wire.ROLE_SCREEN : Wire.ROLE_SOURCE;
        this.hello = hello;
    }

    public boolean closed() { return closed; }

    /** The other side's role once it said HELLO, else 0 */
    public int peerRole() { int[] p = peer; return p == null ? 0 : p[0]; }

    /** The other side's HELLO value i after its role (screen: 0 width, 1 height, 2 density), or 0 */
    public int peerValue(int i) { int[] p = peer; return p == null || i + 1 >= p.length ? 0 : p[i + 1]; }

    public void send(int type, int flags, byte[] head, ByteBuffer body) throws IOException {
        if (closed) throw new IOException("screen link closed");
        writer.send(type, flags, head, body);
    }

    public void send(int type, int flags, byte[] payload) throws IOException { send(type, flags, payload, null); }

    /** Sends and reports a failure as false (the reader notices a link that is gone) */
    public boolean trySend(int type, int flags, byte[] payload) {
        try {
            send(type, flags, payload, null);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    void sendHello(boolean reply) throws IOException {
        int[] v = new int[2 + hello.length];
        v[0] = Wire.VERSION;
        v[1] = role;
        System.arraycopy(hello, 0, v, 2, hello.length);
        send(Wire.HELLO, reply ? Wire.F_REPLY : 0, Wire.ints(v));
    }

    /** Takes the other side's HELLO; false if its version or role does not fit */
    boolean takeHello(Wire.Msg m) {
        ByteBuffer b = m.payload();
        if (b.remaining() < 8) return false;
        int version = b.getInt(), r = b.getInt();
        if (version != Wire.VERSION || r == role || (r != Wire.ROLE_SOURCE && r != Wire.ROLE_SCREEN)) return false;
        int[] p = new int[1 + b.remaining() / 4];
        p[0] = r;
        for (int i = 1; i < p.length; i++) p[i] = b.getInt();
        peer = p;
        return true;
    }

    void peerLeft() { peer = null; }

    void close() {
        closed = true;
        try { link.close(); } catch (IOException ignored) { /* gone */ }
    }
}
