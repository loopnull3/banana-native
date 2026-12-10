package dev.nxnative.android;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Writes a .nup (android/NUP.md; the format's SPEC.md, 1.0-draft) from package trees whose files are read from elsewhere: the app's one writer of the format,
 * for an NSP decrypted with the player's keys ({@link RetailNsp}). Every file is raw (codec 0), one 16-byte aligned extent, its SHA-256 in the TOC; no files share
 * an extent. The layout is the clean-room writer's (dm/tools/nup_pack.py): directories breadth first from the package roots (each directory's children one run of
 * slots), then the files, a pooled name per distinct name, the meta blocks after the blobs. The blobs are written first, in the order of each file's
 * {@link FileEnt#order} (where it lies in its source, so the source is read front to back), then the TOC with the hashes, the superblock last: a file cut off
 * part way has no valid superblock. No Android classes: RetailJvmTest runs it.
 */
final class NupWriter {
    private NupWriter() {}

    static final long NONE = 0xFFFFFFFFL;
    static final int BASE = 0, UPDATE = 1, ADDON = 2;

    /** A file's bytes by position */
    interface Bytes {
        void read(long off, byte[] b, int o, int n) throws IOException;
    }

    /** Called as the blobs are written; throw an InterruptedIOException to stop */
    interface Progress {
        void at(long done, long total) throws IOException;
    }

    static final class Dir {
        final byte[] name;
        final List<Dir> dirs = new ArrayList<>();
        final List<FileEnt> files = new ArrayList<>();
        int id;
        long first, count;

        Dir(byte[] name) { this.name = name; }
    }

    static final class FileEnt {
        final byte[] name;
        final long size, order;
        final Bytes data;
        int id;
        long extent;
        byte[] sha;

        FileEnt(byte[] name, long size, long order, Bytes data) { this.name = name; this.size = size; this.order = order; this.data = data; }
    }

    static final class Pkg {
        final long titleId, version;
        final int kind, flags;
        final Dir root = new Dir(new byte[0]);
        Dir exefs, romfs;   // null: none
        byte[] meta;        // the meta block (SPEC section 5), null: none
        long metaAt;

        Pkg(long titleId, long version, int kind, int flags) { this.titleId = titleId; this.version = version; this.kind = kind; this.flags = flags; }
    }

    /** Records for a meta block: icon (3), version (4), title (5), publisher (6), each when not null */
    static byte[] metaBlock(byte[] icon, String version, String title, String publisher) {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        Object[][] recs = {{3, icon}, {4, version}, {5, title}, {6, publisher}};
        for (Object[] r : recs) {
            if (r[1] == null) continue;
            byte[] d = r[1] instanceof byte[] ? (byte[]) r[1] : ((String) r[1]).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            ByteBuffer h = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
            h.putShort((short) (int) (Integer) r[0]).putShort((short) 0).putInt(d.length);
            o.write(h.array(), 0, 8);
            o.write(d, 0, d.length);
        }
        return o.size() == 0 ? null : o.toByteArray();
    }

    static final Comparator<byte[]> BYTES = (a, b) -> {
        int n = Math.min(a.length, b.length);
        for (int i = 0; i < n; i++) {
            int c = (a[i] & 0xff) - (b[i] & 0xff);
            if (c != 0) return c;
        }
        return a.length - b.length;
    };

    /** What {@link #plan} lays out */
    static final class Layout {
        final List<Pkg> pkgs;
        final List<Dir> dirs = new ArrayList<>();
        final List<FileEnt> files = new ArrayList<>();
        final List<Long> kids = new ArrayList<>();
        final Map<String, Long> names = new HashMap<>();
        final java.io.ByteArrayOutputStream pool = new java.io.ByteArrayOutputStream();
        long tocSize, blob, size, data;
        int oPkg = 0x30, oDir, oFile, oKids, oPool;

        Layout(List<Pkg> pkgs) { this.pkgs = pkgs; }

        long name(byte[] n) {
            String k = new String(n, java.nio.charset.StandardCharsets.ISO_8859_1);
            Long at = names.get(k);
            if (at == null) { at = (long) pool.size(); pool.write(n, 0, n.length); names.put(k, at); }
            return at;
        }
    }

    private static long align(long x) { return (x + 15) & ~15L; }

    /** The layout: node IDs, the TOC's size, each file's extent and the meta blocks' places; size is the .nup's size in bytes */
    static Layout plan(List<Pkg> pkgs) throws IOException {
        if (pkgs.isEmpty()) throw new IOException("no package to write");
        Layout l = new Layout(pkgs);
        int bases = 0;
        for (Pkg p : pkgs) {
            if (p.kind == BASE) bases++;
            p.root.dirs.clear();
            p.root.files.clear();
            if (p.exefs != null) p.root.dirs.add(p.exefs);
            if (p.romfs != null) p.root.dirs.add(p.romfs);
            l.dirs.add(p.root);
            p.root.id = l.dirs.size() - 1;
        }
        if (bases > 1) throw new IOException("two base packages");
        for (int i = 0; i < l.dirs.size(); i++) {
            Dir d = l.dirs.get(i);
            d.dirs.sort((a, b) -> BYTES.compare(a.name, b.name));
            d.files.sort((a, b) -> BYTES.compare(a.name, b.name));
            for (Dir c : d.dirs) {
                if (l.dirs.size() > (1 << 24)) throw new IOException("too many directories");
                c.id = l.dirs.size();
                l.dirs.add(c);
            }
        }
        for (Dir d : l.dirs) for (FileEnt f : d.files) { f.id = l.files.size(); l.files.add(f); }
        long nd = l.dirs.size();
        for (Dir d : l.dirs) {
            // the children sorted by name, directories and files together
            List<Object> all = new ArrayList<>(d.dirs);
            all.addAll(d.files);
            all.sort((a, b) -> BYTES.compare(a instanceof Dir ? ((Dir) a).name : ((FileEnt) a).name, b instanceof Dir ? ((Dir) b).name : ((FileEnt) b).name));
            for (int i = 1; i < all.size(); i++) {
                byte[] x = all.get(i - 1) instanceof Dir ? ((Dir) all.get(i - 1)).name : ((FileEnt) all.get(i - 1)).name;
                byte[] y = all.get(i) instanceof Dir ? ((Dir) all.get(i)).name : ((FileEnt) all.get(i)).name;
                if (BYTES.compare(x, y) == 0) throw new IOException("a name twice in one directory: " + new String(y, java.nio.charset.StandardCharsets.UTF_8));
            }
            d.first = l.kids.size();
            d.count = all.size();
            for (Object o : all) l.kids.add(o instanceof Dir ? (long) ((Dir) o).id : nd + ((FileEnt) o).id);
        }
        for (Dir d : l.dirs) l.name(d.name);
        for (FileEnt f : l.files) l.name(f.name);
        l.oDir = 0x30 + 0x40 * pkgs.size();
        l.oFile = (int) Math.min(Integer.MAX_VALUE, l.oDir + 0x18L * nd);
        long oKids = l.oFile + 0x50L * l.files.size(), oPool = oKids + 4L * l.kids.size(), toc = oPool + l.pool.size();
        if (toc > (1L << 30)) throw new IOException("the table of contents would be over 1 GiB");
        l.oKids = (int) oKids;
        l.oPool = (int) oPool;
        l.tocSize = toc;
        l.blob = align(0x80 + toc);
        long at = l.blob;
        for (FileEnt f : writeOrder(l)) {
            if (f.size == 0) { f.extent = 0; continue; }
            f.extent = at;
            at = align(at + f.size);
            l.data += f.size;
        }
        long end = l.blob;
        for (FileEnt f : l.files) if (f.size > 0) end = Math.max(end, f.extent + f.size);
        for (Pkg p : pkgs) {
            if (p.meta == null) continue;
            p.metaAt = align(end);
            end = p.metaAt + p.meta.length;
        }
        l.size = end;
        return l;
    }

    private static List<FileEnt> writeOrder(Layout l) {
        List<FileEnt> order = new ArrayList<>(l.files);
        Map<FileEnt, Integer> pkgOf = new HashMap<>();
        for (int i = 0; i < l.pkgs.size(); i++) mark(l.pkgs.get(i).root, i, pkgOf);
        order.sort((a, b) -> {
            int c = Integer.compare(pkgOf.getOrDefault(a, 0), pkgOf.getOrDefault(b, 0));
            return c != 0 ? c : Long.compare(a.order, b.order);
        });
        return order;
    }

    private static void mark(Dir d, int pkg, Map<FileEnt, Integer> out) {
        List<Dir> stack = new ArrayList<>();
        stack.add(d);
        while (!stack.isEmpty()) {
            Dir x = stack.remove(stack.size() - 1);
            for (FileEnt f : x.files) out.put(f, pkg);
            stack.addAll(x.dirs);
        }
    }

    private static void put(FileChannel ch, long at, ByteBuffer b) throws IOException {
        b.rewind();
        while (b.hasRemaining()) at += ch.write(b, at);
    }

    /** Writes the layout to ch (from byte 0; ch is cut to the .nup's size) */
    static void write(FileChannel ch, Layout l, Progress p) throws IOException {
        final int chunk = 4 << 20;
        byte[] buf = new byte[chunk];
        long done = 0;
        for (long z = 0; z < l.blob; ) {   // the header's bytes stay zero until the end: no valid .nup until it is whole
            int n = (int) Math.min(1 << 20, l.blob - z);
            put(ch, z, ByteBuffer.allocate(n));
            z += n;
        }
        long pos = l.blob;
        for (FileEnt f : writeOrder(l)) {
            if (f.size == 0) { f.sha = Nup.sha256().digest(); continue; }
            if (f.extent > pos) { put(ch, pos, ByteBuffer.allocate((int) (f.extent - pos))); pos = f.extent; }
            MessageDigest h = Nup.sha256();
            for (long o = 0; o < f.size; ) {
                int n = (int) Math.min(chunk, f.size - o);
                f.data.read(o, buf, 0, n);
                h.update(buf, 0, n);
                put(ch, f.extent + o, ByteBuffer.wrap(buf, 0, n).slice());
                o += n;
                done += n;
                if (p != null) p.at(done, l.data);
                if (Thread.interrupted()) throw new InterruptedIOException("stopped");
            }
            f.sha = h.digest();
            pos = f.extent + f.size;
        }
        for (Pkg k : l.pkgs) {
            if (k.meta == null) continue;
            if (k.metaAt > pos) put(ch, pos, ByteBuffer.allocate((int) (k.metaAt - pos)));
            put(ch, k.metaAt, ByteBuffer.wrap(k.meta));
            pos = k.metaAt + k.meta.length;
        }
        if (pos < l.size) put(ch, pos, ByteBuffer.allocate((int) (l.size - pos)));
        ch.truncate(l.size);

        ByteBuffer t = ByteBuffer.allocate((int) l.tocSize).order(ByteOrder.LITTLE_ENDIAN);
        byte[] pool = l.pool.toByteArray();
        t.put(new byte[] {'T', 'O', 'C', 1}).putInt(l.pkgs.size()).putLong(l.dirs.size()).putLong(l.files.size()).putLong(l.oPool).putLong(pool.length).putLong(0);
        for (int i = 0; i < l.pkgs.size(); i++) {
            Pkg k = l.pkgs.get(i);
            t.position(l.oPkg + 0x40 * i);
            t.putLong(k.titleId).putInt(k.root.id).putInt(k.exefs == null ? (int) NONE : k.exefs.id).putInt(k.romfs == null ? (int) NONE : k.romfs.id)
                    .putInt((int) k.version).put((byte) k.kind).put((byte) k.flags).putShort((short) 0).putInt(0)
                    .putLong(k.meta == null ? 0 : k.metaAt).putInt(k.meta == null ? 0 : k.meta.length);
        }
        for (Dir d : l.dirs) {
            t.position(l.oDir + 0x18 * d.id);
            t.putInt((int) (long) l.names.get(new String(d.name, java.nio.charset.StandardCharsets.ISO_8859_1))).putInt(d.name.length).putInt((int) d.first).putInt((int) d.count).putLong(0);
        }
        for (FileEnt f : l.files) {
            t.position((int) (l.oFile + 0x50L * f.id));
            t.putInt((int) (long) l.names.get(new String(f.name, java.nio.charset.StandardCharsets.ISO_8859_1))).putInt(f.name.length).putLong(f.size)
                    .putLong(f.size == 0 ? 0 : f.extent).putLong(f.size).put(f.sha).put((byte) 0);
        }
        for (int i = 0; i < l.kids.size(); i++) t.putInt(l.oKids + 4 * i, (int) (long) l.kids.get(i));
        t.position(l.oPool);
        t.put(pool);
        byte[] toc = t.array();
        byte[] tsha = Nup.sha256().digest(toc);
        MessageDigest u = Nup.sha256();
        for (Pkg k : l.pkgs) {
            ByteBuffer b = ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN);
            b.putLong(k.titleId).putInt((int) k.version).put((byte) k.kind);
            u.update(b.array());
        }
        ByteBuffer sb = ByteBuffer.allocate(0x80).order(ByteOrder.LITTLE_ENDIAN);
        sb.put(new byte[] {'N', 'U', 'P', 1}).putShort((short) 0x80).putShort((short) 1).putLong(0x80).putLong(l.tocSize).put(tsha).putLong(l.blob).putLong(l.size)
                .putInt(l.pkgs.size()).putInt(0).put(Arrays.copyOf(u.digest(), 16));
        put(ch, 0x80, ByteBuffer.wrap(toc));
        ch.force(false);
        put(ch, 0, ByteBuffer.wrap(sb.array()));
        ch.force(false);
    }
}
