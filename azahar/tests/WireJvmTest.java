// SPDX-License-Identifier: GPL-3.0-or-later
// The screen link's wire format (azahar/README.md) on a plain JVM: dm/tools/tests/test_azahar_wire.py compiles it with Wire.java and Link.java and runs it.
package dev.nxnative.screenlink;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

public final class WireJvmTest {
    /** Transfers as USB carries them: each write is one transfer, each read returns one whole transfer */
    static final class Pipe implements Link {
        final ArrayDeque<byte[]> q = new ArrayDeque<>();
        final List<Integer> sizes = new ArrayList<>();

        @Override public int read(byte[] b, int off, int len) {
            byte[] t = q.poll();
            if (t == null) return -1;
            check(t.length <= len, "a transfer of " + t.length + " bytes for a read of " + len);
            System.arraycopy(t, 0, b, off, t.length);
            return t.length;
        }

        @Override public void write(byte[] b, int off, int len) {
            check(len <= Wire.CHUNK, "a transfer of " + len + " bytes");
            q.add(Arrays.copyOfRange(b, off, off + len));
            sizes.add(len);
        }

        @Override public String describe() { return "pipe"; }

        @Override public void close() {}
    }

    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    static byte[] bytes(Random r, int n) {
        byte[] b = new byte[n];
        r.nextBytes(b);
        return b;
    }

    public static void main(String[] args) throws IOException {
        Random r = new Random(1);
        int[] lengths = {0, 1, 56, 64, 120, 504, 512, 16376, 16384, 16392, 40000, 65528, 1 << 20};

        // Round trip, with the payload split between head and body; every message ends on a short transfer, all others are whole chunks
        Pipe p = new Pipe();
        Wire.Writer w = new Wire.Writer(p);
        List<byte[]> sent = new ArrayList<>();
        for (int i = 0; i < lengths.length; i++) {
            byte[] payload = bytes(r, lengths[i]);
            sent.add(payload);
            int split = payload.length / 3;
            int before = p.sizes.size();
            ByteBuffer body = ByteBuffer.wrap(payload, split, payload.length - split);
            w.send(Wire.VIDEO, i & 3, Arrays.copyOf(payload, split), body);
            check(body.position() == split, "the body's position moved");
            List<Integer> t = p.sizes.subList(before, p.sizes.size());
            for (int k = 0; k < t.size() - 1; k++) check(t.get(k) == Wire.CHUNK, "a transfer within a message is not a whole chunk");
            check(t.get(t.size() - 1) % Wire.PACKET != 0, "message " + lengths[i] + " ends on a whole packet: " + t);
        }
        Wire.Reader rd = new Wire.Reader(p);
        Wire.Msg m = new Wire.Msg();
        for (int i = 0; i < lengths.length; i++) {
            rd.next(m);
            check(m.type == Wire.VIDEO && m.flags == (i & 3), "type or flags of message " + i);
            check(m.len == lengths[i] && Arrays.equals(Arrays.copyOf(m.data, m.len), sent.get(i)), "payload of message " + i);
        }
        try {
            rd.next(m);
            check(false, "no EOF at the end");
        } catch (EOFException expected) { /* the end */ }
        check(rd.dropped == 0, "dropped without cause");

        // A message cut off after its first transfer (the other side went away mid-message and started again): the reader drops it and finds the next one
        byte[] hello = Wire.ints(Wire.VERSION, Wire.ROLE_SCREEN, 2000, 1200, 240);
        for (int tail : new int[]{0, 70000, 50000 + 16384}) {
            Pipe q = new Pipe();
            new Wire.Writer(q).send(Wire.VIDEO, 0, bytes(r, 50000));
            byte[] first = q.q.poll();
            q.q.clear();
            q.q.add(first);
            if (tail > 0) {   // and then the end of another message that was cut off at its start
                Pipe t = new Pipe();
                new Wire.Writer(t).send(Wire.VIDEO, 0, bytes(r, tail));
                t.q.poll();
                q.q.addAll(t.q);
            }
            new Wire.Writer(q).send(Wire.HELLO, Wire.F_REPLY, hello);
            new Wire.Writer(q).send(Wire.KEYFRAME, 0, null);
            Wire.Reader rq = new Wire.Reader(q);
            rq.next(m);
            check(m.type == Wire.HELLO && m.flags == Wire.F_REPLY && Arrays.equals(Arrays.copyOf(m.data, m.len), hello), "the message after a cut-off one, tail " + tail);
            rq.next(m);
            check(m.type == Wire.KEYFRAME && m.len == 0, "the message after that, tail " + tail);
            check(rq.dropped > 0, "nothing dropped, tail " + tail);
        }

        System.out.println("ok " + lengths.length + " messages");
    }
}
