package dev.nxnative.android;

import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Encrypted (retail) NSPs, read with the player's own keys ({@link SwitchKeys}; android/README.md "Keys and firmware") and written out as one .nup
 * ({@link NupWriter}) that the rest of the app reads as any .nup: the game's version (its base, or an update laid over the base) and its DLC. The NSPs are only
 * read. A file's bytes come through, from the top (the order of Atmosphère's NcaFileSystemDriver, as {@link Nx.NxNca} reads a decrypted NCA, whose storages,
 * bucket tables and LZ4 decoder are used here):
 * <ol>
 * <li>the RomFS or PartitionFS data, then compressed storage when the FS header's compression info is set,</li>
 * <li>the hash layer's data (IVFC level 6, or the PFS0 region of the HierarchicalSha256 data; the hashes are not checked),</li>
 * <li>for an update's RomFS, the patch: an indirect storage (BKTR) over the base's decrypted section (storage 0) and the update's own (storage 1),</li>
 * <li>the decryption: AES-CTR with the section's counter (FS header 0x140, the NCA offset / 16 in the low half), or for a patch section AES-CTR-EX, whose
 *     table (FS header 0x120) gives each range its generation; the table itself and the indirect one are read through the section's plain AES-CTR and
 *     AES-CTR-EX storages as Atmosphère reads them (CreatePatchMetaStorage, CreateAesCtrExStorageMetaStorage),</li>
 * <li>the NCA's bytes in the NSP.</li>
 * </ol>
 * The header is AES-XTS with the header key (0x200-byte sectors, the sector number big-endian in the tweak); the section key is the key area's AES-CTR key,
 * decrypted with the key area key of the NCA's key generation, or for an NCA with a rights ID its title key: from a common ticket in the NSPs, else the
 * player's title.keys, decrypted with the titlekek of that generation. Not read (the refusal says which): a personalized ticket with no title.keys line,
 * a sparse layer, XTS or skip-layer-hash sections, SHA-3 hash layers, programs other than program 0 (skipped with a note), DLC data patches (skipped).
 * Already plain NCAs (NSP Box's) are read too, with no keys. No Android classes: RetailJvmTest runs it.
 */
final class RetailNsp {
    private RetailNsp() {}

    // ---- What to tell the player (Nsp.Refused's plain text) ----

    static final String NO_KEYS = "Import your prod.keys first: Settings › Keys and firmware. The app has no keys of its own.";
    static final String BAD_KEY = "Your keys do not open this file (its NCA header does not decrypt with your header key). Import the prod.keys of your own console again.";
    static final String NEWER_KEYS = "This content needs newer keys than the ones you imported (key generation %d). Import the prod.keys of your console after updating it.";
    static final String NO_TITLE_KEY = "The title key of this content is missing: the NSP has no usable ticket for it and your title.keys does not list it. Import your title.keys, or use an NSP with its ticket.";
    static final String LAYOUT = "This NSP stores its content in a way the app does not read yet (%s).";
    static final String DLC_ONLY = "These NSPs hold only DLC, no game. Add the game's own NSP (and its update) together with the DLC.";
    static final String NEEDS_BASE = "This is an update: its files are a patch over the base game. Add the base game's NSP together with the update.";
    static final String NOT_NSP = "This file is not an NSP (it has no NSP header), although its name ends in .nsp.";
    static final String DAMAGED = "This NSP is incomplete or damaged (a table or a section lies outside the file). Copy it again and check its size.";

    private static Nsp.Refused refused(String plain, String detail) { return new Nsp.Refused(plain, detail); }

    private static void need(boolean ok, String what) throws IOException { if (!ok) throw refused(DAMAGED, what); }

    private static long u32(byte[] b, int o) { return Nup.u32(b, o); }
    private static long u64(byte[] b, int o) { return Nup.u64(b, o); }

    private static boolean magic(byte[] b, int o, String m) {
        for (int i = 0; i < m.length(); i++) if (b[o + i] != m.charAt(i)) return false;
        return true;
    }

    // ---- Storages ----

    /** Bytes [at, at + size) of a source; the source passed down the chain is not used (base and update may be in two files) */
    static final class Part implements Nx.NxNca.Storage {
        final Nup.Source src;
        final long at, size;

        Part(Nup.Source src, long at, long size) { this.src = src; this.at = at; this.size = size; }

        public long size() { return size; }

        public void read(Nup.Source r, long off, byte[] b, int o, int n) throws IOException {
            if (off < 0 || n < 0 || off > size || n > size - off) throw new IOException("a read past its range");
            src.read(at + off, b, o, n);
        }
    }

    /** Bytes in memory */
    static final class Mem implements Nx.NxNca.Storage {
        final byte[] b;

        Mem(byte[] b) { this.b = b; }

        public long size() { return b.length; }

        public void read(Nup.Source r, long off, byte[] out, int o, int n) throws IOException {
            if (off < 0 || n < 0 || off > b.length || n > b.length - off) throw new IOException("a read past its range");
            System.arraycopy(b, (int) off, out, o, n);
        }
    }

    static final int CHUNK = 1 << 20;

    /** The 16-byte counter: the upper 8 bytes, then the byte offset in the NCA / 16, big-endian */
    static byte[] iv(byte[] upper, long at) {
        byte[] iv = new byte[16];
        System.arraycopy(upper, 0, iv, 0, 8);
        long c = at >>> 4;
        for (int i = 15; i >= 8; i--) { iv[i] = (byte) c; c >>>= 8; }
        return iv;
    }

    /** The section counter's upper half: FS header 0x140 (generation, secure value: a u64, little-endian) as big-endian bytes */
    static byte[] upper(byte[] fh) {
        byte[] u = new byte[8];
        for (int i = 0; i < 8; i++) u[i] = fh[0x147 - i];
        return u;
    }

    /** AES-CTR decryption of [off, off + n) of s, whose byte 0 is at NCA offset base */
    private static final class Crypt {
        final Cipher c;
        final SecretKeySpec key;
        final byte[] in = new byte[CHUNK + 32], out = new byte[CHUNK + 32];

        Crypt(byte[] key) throws IOException {
            try { c = Cipher.getInstance("AES/CTR/NoPadding"); } catch (GeneralSecurityException e) { throw new IOException("AES-CTR: " + e, e); }
            this.key = new SecretKeySpec(key, "AES");
        }

        void read(Nx.NxNca.Storage s, byte[] upper, long base, long off, byte[] b, int o, int n) throws IOException {
            while (n > 0) {
                long blk = off & ~15L;
                int skip = (int) (off - blk), take = Math.min(n, CHUNK - skip);
                int len = (int) Math.min((skip + take + 15) & ~15L, s.size() - blk);
                s.read(null, blk, in, 0, len);
                try {
                    c.init(Cipher.DECRYPT_MODE, key, new IvParameterSpec(iv(upper, base + blk)));
                    c.doFinal(in, 0, len, out, 0);
                } catch (GeneralSecurityException e) {
                    throw new IOException("AES-CTR: " + e, e);
                }
                System.arraycopy(out, skip, b, o, take);
                off += take; o += take; n -= take;
            }
        }
    }

    /** An AES-CTR section (or a range of one: base is its first byte's NCA offset) */
    static final class Ctr implements Nx.NxNca.Storage {
        final Nx.NxNca.Storage s;
        final byte[] upper;
        final long base;
        private final Crypt crypt;

        Ctr(Nx.NxNca.Storage s, byte[] key, byte[] upper, long base) throws IOException { this.s = s; this.upper = upper; this.base = base; crypt = new Crypt(key); }

        public long size() { return s.size(); }

        public synchronized void read(Nup.Source r, long off, byte[] b, int o, int n) throws IOException {
            if (off < 0 || n < 0 || off > s.size() || n > s.size() - off) throw new IOException("a read past the section");
            crypt.read(s, upper, base, off, b, o, n);
        }
    }

    /** A patch section's AES-CTR-EX: entries {offset s64, encryption u8 (0 encrypted, 1 not), 3 reserved, generation s32} over its data */
    static final class CtrEx implements Nx.NxNca.Storage {
        final Nx.NxNca.Storage s;
        final Nx.NxNca.Table t;
        final byte[] secure;   // the upper half's first 4 bytes: the secure value, big-endian
        final long base;
        private final Crypt crypt;

        CtrEx(Nx.NxNca.Storage s, Nx.NxNca.Table t, byte[] key, byte[] upper, long base) throws IOException {
            if (t.width != 0x10) throw new IOException("AES-CTR-EX entries");
            this.s = s; this.t = t; this.base = base; secure = Arrays.copyOf(upper, 4); crypt = new Crypt(key);
        }

        public long size() { return Math.min(s.size(), t.end); }

        public synchronized void read(Nup.Source r, long off, byte[] b, int o, int n) throws IOException {
            if (off < 0 || n < 0 || off > size() || n > size() - off) throw new IOException("a read past the patch data");
            while (n > 0) {
                int k = find(t, off);
                long v = t.virt(k), end = k + 1 < t.count ? t.virt(k + 1) : t.end;
                int take = (int) Math.min(n, end - off);
                int e = k * 0x10;
                if ((t.entries[e + 8] & 0xff) == 1) s.read(null, off, b, o, take);
                else {
                    byte[] up = Arrays.copyOf(secure, 8);
                    for (int i = 0; i < 4; i++) up[4 + i] = t.entries[e + 15 - i];   // the generation, big-endian
                    crypt.read(s, up, base, off, b, o, take);
                }
                if (take <= 0) throw new IOException("an empty AES-CTR-EX entry at " + v);
                off += take; o += take; n -= take;
            }
        }
    }

    /** The entry that covers pos (the last whose virtual offset is at most pos) */
    static int find(Nx.NxNca.Table t, long pos) {
        int lo = 0, hi = t.count - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (t.virt(mid) <= pos) lo = mid; else hi = mid - 1;
        }
        return lo;
    }

    // ---- NSPs ----

    /** One NSP: its PFS0 entries (absolute offsets) and the title keys of its common tickets */
    static final class Input implements Closeable {
        final String name;
        final Nup.Source src;
        final Map<String, long[]> ents = new java.util.LinkedHashMap<>();   // name → offset, size

        Input(String name, Nup.Source src) throws IOException {
            this.name = name;
            this.src = src;
            if (src.size < 0x10) throw refused(NOT_NSP, name + " is too short for an NSP");
            Part whole = new Part(src, 0, src.size);
            byte[] h = Nx.NxNca.read(whole, null, 0, 0x10);
            if (!magic(h, 0, "PFS0")) throw refused(NOT_NSP, name + " is not an NSP (no PFS0 header)");
            Nx.NxNca.Pfs p;
            try { p = Nx.NxNca.pfs(whole, null, name); } catch (IOException e) { throw refused(DAMAGED, e.getMessage()); }
            for (int i = 0; i < p.names.size(); i++) ents.put(p.names.get(i), new long[] {p.data + p.ents.get(i)[0], p.ents.get(i)[1]});
        }

        Part part(String entry) { long[] e = ents.get(entry); return e == null ? null : new Part(src, e[0], e[1]); }

        @Override public void close() throws IOException { src.close(); }
    }

    /**
     * The encrypted title key of a ticket (a common one: its title key block's first 16 bytes), keyed by its rights ID; null for a personalized ticket (its
     * title key is encrypted for one console) or one that cannot be read
     */
    static Map.Entry<String, byte[]> ticket(byte[] t) {
        if (t.length < 4) return null;
        long sig = u32(t, 0);
        int d;
        if (sig == 0x10000 || sig == 0x10003) d = 0x240;
        else if (sig == 0x10001 || sig == 0x10004) d = 0x140;
        else if (sig == 0x10002 || sig == 0x10005) d = 0x80;
        else return null;
        if (t.length < d + 0x170) return null;
        if ((t[d + 0x141] & 0xff) != 0) return null;   // title key type 1: personalized
        String rights = SwitchKeys.hex(Arrays.copyOfRange(t, d + 0x160, d + 0x170));
        return new java.util.AbstractMap.SimpleEntry<>(rights, Arrays.copyOfRange(t, d + 0x40, d + 0x50));
    }

    // ---- NCAs ----

    /** An NCA with its header decrypted, and the key of its encrypted sections (found when a section needs it) */
    static final class Nca {
        final String name;
        final Nx.NxNca.Storage file;
        final byte[] h;
        final int contentType, rev;
        final long programId;
        private final SwitchKeys keys;
        private final Map<String, byte[]> tickets;
        private byte[] key;

        Nca(String name, Nx.NxNca.Storage file, byte[] h, SwitchKeys keys, Map<String, byte[]> tickets) {
            this.name = name; this.file = file; this.h = h; this.keys = keys; this.tickets = tickets;
            contentType = h[0x205] & 0xff;
            programId = u64(h, 0x210);
            int kg = Math.max(h[0x206] & 0xff, h[0x220] & 0xff);
            rev = kg == 0 ? 0 : kg - 1;
        }

        boolean hasRights() { for (int i = 0x230; i < 0x240; i++) if (h[i] != 0) return true; return false; }

        String rightsId() { return SwitchKeys.hex(Arrays.copyOfRange(h, 0x230, 0x240)); }

        /** The AES-CTR key of the sections */
        synchronized byte[] key() throws IOException {
            if (key != null) return key;
            if (keys == null) throw refused(NO_KEYS, name + ": an encrypted section, and no keys are imported");
            try {
                if (hasRights()) {
                    byte[] enc = tickets.get(rightsId());
                    if (enc == null) enc = keys.titleKeys.get(rightsId());
                    if (enc == null) throw refused(NO_TITLE_KEY, name + ": no title key for rights ID " + rightsId());
                    byte[] kek = keys.titleKek(rev);
                    if (kek == null) throw refused(String.format(Locale.ROOT, NEWER_KEYS, rev + 1), name + ": no titlekek_" + String.format(Locale.ROOT, "%02x", rev));
                    key = SwitchKeys.ecb(kek, enc, false);
                } else {
                    int idx = h[0x207] & 0xff;
                    byte[] kak = keys.keyAreaKey(idx, rev);
                    if (kak == null) throw refused(String.format(Locale.ROOT, NEWER_KEYS, rev + 1), name + ": no key area key " + idx + " of revision " + String.format(Locale.ROOT, "%02x", rev));
                    byte[] area = SwitchKeys.ecb(kak, Arrays.copyOfRange(h, 0x300, 0x340), false);
                    key = Arrays.copyOfRange(area, 0x20, 0x30);   // key 2: AES-CTR
                }
            } catch (GeneralSecurityException e) {
                throw new IOException(name + ": " + e, e);
            }
            return key;
        }

        long start(int i) { return u32(h, 0x240 + 16 * i) * 0x200; }

        /** Section i's FS header (checked against its SHA-256 in the header), null when the section is not there */
        byte[] fs(int i) throws IOException {
            long st = u32(h, 0x240 + 16 * i), en = u32(h, 0x244 + 16 * i);
            if (st == 0 && en == 0) return null;
            need(en > st && en * 0x200 <= file.size(), name + ": section " + i + " is outside the NCA");
            byte[] fh = Arrays.copyOfRange(h, 0x400 + 0x200 * i, 0x600 + 0x200 * i);
            if (!Arrays.equals(Nup.sha256().digest(fh), Arrays.copyOfRange(h, 0x280 + 0x20 * i, 0x2A0 + 0x20 * i)))
                throw refused(BAD_KEY, name + ": section " + i + "'s header does not match its SHA-256 (a wrong header key, or a damaged NCA)");
            if (u64(fh, 0x150) != 0 || Nup.u16(fh, 0x170) != 0) throw refused(String.format(LAYOUT, "a sparse layer"), name + ": section " + i + " is sparse");
            return fh;
        }

        /** The first section of a file system type (0 RomFS, 1 PartitionFS), -1 when none */
        int first(int fsType) throws IOException {
            for (int i = 0; i < 4; i++) {
                byte[] fh = fs(i);
                if (fh != null && (fh[2] & 0xff) == fsType) return i;
            }
            return -1;
        }

        Nx.NxNca.Storage raw(int i) throws IOException {
            return new Nx.NxNca.Sub(file, start(i), u32(h, 0x244 + 16 * i) * 0x200 - start(i));
        }

        private Nx.NxNca.Storage[] plain = new Nx.NxNca.Storage[4];

        /** Section i decrypted (for a patch section: its data before the AES-CTR-EX table, decrypted by that table) */
        synchronized Nx.NxNca.Storage plain(int i) throws IOException {
            if (plain[i] != null) return plain[i];
            byte[] fh = fs(i);
            Nx.NxNca.Storage raw = raw(i);
            int enc = fh[4] & 0xff;
            long base = start(i);
            Nx.NxNca.Storage out;
            if (enc == 1) out = raw;
            else if (enc == 3) out = new Ctr(raw, key(), upper(fh), base);
            else if (enc == 4) {
                long ceOff = u64(fh, 0x120), ceSize = u64(fh, 0x128);
                need(magic(fh, 0x130, "BKTR") && ceSize > 0 && ceOff >= 0 && ceOff <= raw.size(), name + ": section " + i + ": no AES-CTR-EX table");
                long metaSize = Math.min((ceSize + 0x1FF) & ~0x1FFL, raw.size() - ceOff);
                Nx.NxNca.Storage meta = new Ctr(new Nx.NxNca.Sub(raw, ceOff, metaSize), key(), upper(fh), base + ceOff);
                Nx.NxNca.Table t;
                try { t = Nx.NxNca.table(meta, null, 0, Math.min(ceSize, metaSize), u32(fh, 0x138), 0x10); } catch (IOException e) { throw refused(DAMAGED, name + ": section " + i + ": " + e.getMessage()); }
                out = new CtrEx(new Nx.NxNca.Sub(raw, 0, ceOff), t, key(), upper(fh), base);
            } else {
                String what = enc == 2 ? "AES-XTS sections" : enc == 5 || enc == 6 ? "sections whose hash layer is not encrypted" : "encryption type " + enc;
                throw refused(String.format(LAYOUT, what), name + ": section " + i + " has encryption type " + enc);
            }
            plain[i] = out;
            return out;
        }
    }

    /** An NCA of an NSP (or of a firmware), its header decrypted with the header key (or already plain) */
    static Nca nca(String name, Nx.NxNca.Storage file, SwitchKeys keys, Map<String, byte[]> tickets) throws IOException {
        need(file.size() >= 0xC00, name + " is shorter than an NCA header");
        byte[] h = Nx.NxNca.read(file, null, 0, 0xC00);
        if (!magic(h, 0x200, "NCA3") && !magic(h, 0x200, "NCA2")) {
            byte[] hk = keys == null ? null : keys.headerKey();
            if (hk == null) throw refused(NO_KEYS, name + ": an encrypted NCA header, and no header key is imported");
            try {
                SwitchKeys.xtsDecrypt(hk, h, 0, 0x400, 0, 0x200);
                if (magic(h, 0x200, "NCA3")) SwitchKeys.xtsDecrypt(hk, h, 0x400, 0x800, 2, 0x200);
                else if (magic(h, 0x200, "NCA2")) for (int i = 0; i < 4; i++) SwitchKeys.xtsDecrypt(hk, h, 0x400 + 0x200 * i, 0x200, 0, 0x200);
                else throw refused(BAD_KEY, name + ": the header decrypts to no NCA3 or NCA2 magic (another header key, or not an NCA)");
            } catch (GeneralSecurityException e) {
                throw new IOException(name + ": " + e, e);
            }
        }
        return new Nca(name, file, h, keys, tickets);
    }

    /**
     * Section i's file system data: the patch over base's section i when its patch info has an indirect table, then the hash layer's data, then the compressed
     * storage when its compression info is set (Nx.NxNca.data's order, over decrypted sections)
     */
    static Nx.NxNca.Storage data(Nca n, int i, Nca base) throws IOException {
        byte[] fh = n.fs(i);
        Nx.NxNca.Storage st = n.plain(i);
        int fsType = fh[2] & 0xff, hashType = fh[3] & 0xff;
        long indOff = u64(fh, 0x100), indSize = u64(fh, 0x108);
        try {
            if (indSize != 0) {
                need(magic(fh, 0x110, "BKTR"), n.name + ": section " + i + ": no BKTR indirect table");
                if (base == null) throw refused(NEEDS_BASE, n.name + ": section " + i + " is a patch, and no base NCA was given for it");
                if (base.fs(i) == null) throw refused(NEEDS_BASE, base.name + ": no section " + i + " for the patch");
                Nx.NxNca.Table t = Nx.NxNca.table(st, null, indOff, indSize, u32(fh, 0x118), 0x14);
                st = new Nx.NxNca.Indirect(t, base.plain(i), new Nx.NxNca.Sub(st, 0, indOff));
            }
            Nx.NxNca.Storage fsData;
            if (fsType == 0 && hashType == 3) {   // RomFS, IVFC: the data level is the last
                need(magic(fh, 8, "IVFC"), n.name + ": section " + i + ": no IVFC header");
                long lv = u32(fh, 0x14);
                need(lv >= 3 && lv <= 7, n.name + ": section " + i + ": " + lv + " IVFC levels");
                int at = 0x18 + 24 * (int) (lv - 2);
                fsData = new Nx.NxNca.Sub(st, u64(fh, at), u64(fh, at + 8));
            } else if (fsType == 1 && hashType == 2) fsData = new Nx.NxNca.Sub(st, u64(fh, 0x40), u64(fh, 0x48));   // PartitionFS, HierarchicalSha256
            else throw refused(String.format(LAYOUT, "file system " + fsType + " with hash type " + hashType), n.name + ": section " + i + ": file system " + fsType + ", hash type " + hashType);
            long cOff = u64(fh, 0x178), cSize = u64(fh, 0x180);
            if (cSize == 0) return fsData;
            need(magic(fh, 0x188, "BKTR"), n.name + ": section " + i + ": no BKTR compression table");
            return new Nx.NxNca.Compressed(Nx.NxNca.table(fsData, null, cOff, cSize, u32(fh, 0x190), 0x18), new Nx.NxNca.Sub(fsData, 0, cOff));
        } catch (Nsp.Refused e) {
            throw e;
        } catch (IOException e) {
            throw refused(DAMAGED, n.name + ": section " + i + ": " + e.getMessage());
        }
    }

    // ---- Content metas ----

    /** A content meta: its NSP, its NCA, title ID, version, type, application ID and records {content ID, ncm content type, ID offset} */
    static final class Meta {
        Input in;
        long id, version, appId;
        int type;
        final List<Object[]> records = new ArrayList<>();
    }

    static Meta meta(Input in, Nca n) throws IOException {
        need(n.contentType == 1, n.name + ": not a meta NCA");
        int s = n.first(1);
        need(s >= 0, n.name + ": no PartitionFS section");
        Nx.NxNca.Storage d = data(n, s, null);
        Nx.NxNca.Pfs p = Nx.NxNca.pfs(d, null, n.name);
        need(p.names.size() == 1 && p.names.get(0).endsWith(".cnmt") && p.ents.get(0)[1] >= 0x20 && p.ents.get(0)[1] <= (1 << 20), n.name + ": expected one .cnmt");
        byte[] c = Nx.NxNca.read(d, null, p.data + p.ents.get(0)[0], p.ents.get(0)[1]);
        Meta m = new Meta();
        m.in = in;
        m.id = u64(c, 0);
        m.version = u32(c, 8);
        m.type = c[12] & 0xff;
        int exs = Nup.u16(c, 14), cnt = Nup.u16(c, 16);
        need(0x20L + exs + 0x38L * cnt <= c.length, n.name + ": the .cnmt is cut off");
        // the extended header's application ID: a patch's and an add-on's first u64, a data patch's second (its first is the add-on's)
        m.appId = (m.type == 0x81 || m.type == 0x82) && exs >= 8 ? u64(c, 0x20) : m.type == 0x84 && exs >= 0x10 ? u64(c, 0x28) : m.id;
        for (int j = 0; j < cnt; j++) {
            int at = 0x20 + exs + 0x38 * j;
            m.records.add(new Object[] {SwitchKeys.hex(Arrays.copyOfRange(c, at + 0x20, at + 0x30)), c[at + 0x36] & 0xff, c[at + 0x37] & 0xff});
        }
        return m;
    }

    // ---- The plan: what goes into the .nup ----

    /** A version of the game: the base (kind BASE) or an update (UPDATE, over the base's NCAs) */
    static final class Version {
        int kind;
        long version;
        Meta meta;
        Nca program, base, control;   // base: the base's Program NCA a patch needs (null for the base itself, or when it is missing)
        String buildId;               // main's NSO build ID (64 hex digits), null when it cannot be read
        String problem;               // why it cannot be written (the base it patches is missing), null when it can

        @Override public String toString() { return kind == NupWriter.BASE ? "base" : "update " + version; }
    }

    static final class Addon {
        Meta meta;
        Nca data;
    }

    static final class Plan {
        long appId;
        final List<Version> versions = new ArrayList<>();   // oldest first
        final List<Addon> addons = new ArrayList<>();
        final List<String> notes = new ArrayList<>();       // what is left out, for the log and the dialog
        Version chosen;
        String title, publisher, displayVersion;            // the chosen version's control data, once packages read it (null when it has none)
    }

    private static Nca need(Input in, Map<String, byte[]> tickets, SwitchKeys keys, String contentId) throws IOException {
        Part p = in.part(contentId + ".nca");
        if (p == null) p = in.part(contentId + ".ncz");
        if (p == null) throw refused(DAMAGED, in.name + ": content " + contentId + ".nca, which its content meta names, is not in the NSP");
        if (in.part(contentId + ".nca") == null) throw refused(String.format(LAYOUT, "an NCZ, a compressed NCA"), in.name + ": " + contentId + ".ncz");
        return nca(contentId + ".nca", p, keys, tickets);
    }

    /**
     * What a set of NSPs holds for one game: the application of the first NSP that has a game (a base or an update), its versions, and the newest version of
     * each of its DLC. Tickets of every NSP count for every NCA. A version or add-on that cannot be read is a note, unless nothing is left
     */
    static Plan plan(List<Input> ins, SwitchKeys keys) throws IOException {
        Map<String, byte[]> tickets = new HashMap<>();
        for (Input in : ins)
            for (String e : in.ents.keySet())
                if (e.endsWith(".tik")) {
                    long[] t = in.ents.get(e);
                    if (t[1] > 0x10000) continue;
                    Map.Entry<String, byte[]> tk = ticket(Nx.NxNca.read(in.part(e), null, 0, t[1]));
                    if (tk != null) tickets.put(tk.getKey(), tk.getValue());
                }
        List<Meta> metas = new ArrayList<>();
        for (Input in : ins)
            for (String e : in.ents.keySet())
                if (e.endsWith(".cnmt.nca")) metas.add(meta(in, nca(e, in.part(e), keys, tickets)));
        Plan p = new Plan();
        Long app = null;
        for (Meta m : metas) if (m.type == 0x80 || m.type == 0x81) { app = m.appId; break; }
        if (app == null) {
            if (metas.isEmpty()) throw refused(Nsp.NOT_PACKAGE, "no content meta (*.cnmt.nca) in " + names(ins));
            boolean dlc = false;
            for (Meta m : metas) dlc |= m.type == 0x82;
            throw refused(dlc ? DLC_ONLY : String.format(LAYOUT, "content meta type 0x" + Integer.toHexString(metas.get(0).type)), names(ins) + ": no application or patch content meta");
        }
        p.appId = app;
        Meta baseMeta = null;
        for (Meta m : metas) if (m.type == 0x80 && m.appId == app) baseMeta = m;
        Nca baseProgram = null;
        for (Meta m : metas) {
            if (m.appId != app) {
                p.notes.add(m.in.name + ": " + String.format(Locale.ROOT, "%016X", m.id) + " is of another game; left out");
                continue;
            }
            if (m.type == 0x80 || m.type == 0x81) {
                Version v = new Version();
                v.kind = m.type == 0x80 && m.version == 0 ? NupWriter.BASE : NupWriter.UPDATE;   // an application meta of a later version (a reissued card's): a whole snapshot, a base-less update as Nsp.java has it
                v.version = m.version;
                v.meta = m;
                for (Object[] r : m.records) {
                    int type = (int) r[1], idOff = (int) r[2];
                    if (idOff != 0) {
                        if (type == 1) p.notes.add(m.in.name + ": program " + idOff + " (a second program of the game) is left out");
                        continue;
                    }
                    if (type == 1) v.program = need(m.in, tickets, keys, (String) r[0]);
                    else if (type == 3) v.control = need(m.in, tickets, keys, (String) r[0]);
                }
                if (v.program == null) { p.notes.add(m.in.name + ": " + v + " has no program; left out"); continue; }
                if (m.type == 0x80) baseProgram = v.program;
                p.versions.add(v);
            } else if (m.type == 0x82) {
                Addon a = new Addon();
                a.meta = m;
                for (Object[] r : m.records) if ((int) r[1] == 2 && a.data == null) a.data = need(m.in, tickets, keys, (String) r[0]);
                if (a.data == null) { p.notes.add(m.in.name + ": DLC " + String.format(Locale.ROOT, "%016X", m.id) + " names no data; left out"); continue; }
                Addon old = null;
                for (Addon x : p.addons) if (x.meta.id == m.id) old = x;
                if (old != null && old.meta.version >= m.version) continue;
                if (old != null) p.addons.remove(old);
                p.addons.add(a);
            } else if (m.type == 0x84) p.notes.add(m.in.name + ": a DLC update (data patch) of " + String.format(Locale.ROOT, "%016X", m.id) + " is left out: the app does not read those yet");
            else if (m.type != 0x83) p.notes.add(m.in.name + ": content meta type 0x" + Integer.toHexString(m.type) + " left out");
        }
        if (p.versions.isEmpty()) throw refused(DLC_ONLY, names(ins) + ": no version of game " + String.format(Locale.ROOT, "%016X", app) + " to write");
        p.versions.sort((a, b) -> Long.compare(a.version, b.version));
        for (Version v : p.versions) {
            if (v.kind == NupWriter.UPDATE) {
                int rs = v.program.first(0);
                boolean patch = rs >= 0 && u64(v.program.fs(rs), 0x108) != 0;
                if (patch) {
                    v.base = baseProgram;
                    if (baseProgram == null) v.problem = NEEDS_BASE;
                }
            }
            try { v.buildId = buildId(v.program); } catch (IOException e) { v.buildId = null; }
        }
        p.addons.sort((a, b) -> Long.compareUnsigned(a.meta.id, b.meta.id));
        if (baseMeta == null && p.versions.get(0).problem != null) p.notes.add(names(ins) + ": no base game NSP; an update needs it");
        choose(p, null);
        return p;
    }

    private static String names(List<Input> ins) {
        StringBuilder s = new StringBuilder();
        for (Input in : ins) s.append(s.length() == 0 ? "" : ", ").append(in.name);
        return s.toString();
    }

    /** The version to write: the newest that can be written and that want takes (a build this app supports), else the newest that can be written */
    static void choose(Plan p, Predicate<Version> want) throws IOException {
        Version pick = null;
        for (int i = p.versions.size() - 1; i >= 0 && pick == null; i--) {
            Version v = p.versions.get(i);
            if (v.problem == null && want != null && want.test(v)) pick = v;
        }
        for (int i = p.versions.size() - 1; i >= 0 && pick == null; i--) if (p.versions.get(i).problem == null) pick = p.versions.get(i);
        if (pick == null) throw refused(p.versions.get(p.versions.size() - 1).problem, "every version of " + String.format(Locale.ROOT, "%016X", p.appId) + " lacks the base it patches");
        p.chosen = pick;
    }

    /** main's NSO build ID (64 hex digits) */
    static String buildId(Nca program) throws IOException {
        int xs = program.first(1);
        if (xs < 0) return null;
        Nx.NxNca.Storage d = data(program, xs, null);
        Nx.NxNca.Pfs p = Nx.NxNca.pfs(d, null, program.name);
        int i = p.names.indexOf("main");
        if (i < 0 || p.ents.get(i)[1] < 0x60) return null;
        byte[] h = Nx.NxNca.read(d, null, p.data + p.ents.get(i)[0], 0x60);
        if (!magic(h, 0, "NSO0")) return null;
        return SwitchKeys.hex(Arrays.copyOfRange(h, 0x40, 0x60));
    }

    // ---- Trees ----

    private static boolean plainName(byte[] n) {
        if (n.length == 0 || n.length > 0x300) return false;
        String s = new String(n, StandardCharsets.UTF_8);
        return s.indexOf('/') < 0 && s.indexOf('\0') < 0 && !s.equals(".") && !s.equals("..");
    }

    /** The ExeFS (a PartitionFS section) as a directory named exefs */
    static NupWriter.Dir exefs(Nca n, int sec) throws IOException {
        Nx.NxNca.Storage d = data(n, sec, null);
        Nx.NxNca.Pfs p = Nx.NxNca.pfs(d, null, n.name + " (ExeFS)");
        NupWriter.Dir out = new NupWriter.Dir("exefs".getBytes(StandardCharsets.UTF_8));
        for (int i = 0; i < p.names.size(); i++) {
            long at = p.data + p.ents.get(i)[0];
            out.files.add(new NupWriter.FileEnt(p.names.get(i).getBytes(StandardCharsets.UTF_8), p.ents.get(i)[1], at, (off, b, o, k) -> d.read(null, at + off, b, o, k)));
        }
        return out;
    }

    /** A RomFS as a directory of the given name (its root's children), its files read from the storage s */
    static NupWriter.Dir romfs(Nx.NxNca.Storage s, String name, String what) throws IOException {
        need(s.size() >= 0x50, what + ": no RomFS header");
        byte[] h = Nx.NxNca.read(s, null, 0, 0x50);
        need(u64(h, 0) == 0x50, what + ": no RomFS header");
        long dto = u64(h, 0x18), dts = u64(h, 0x20), fto = u64(h, 0x38), fts = u64(h, 0x40), data = u64(h, 0x48);
        need(dts >= 0x18 && dts <= (64 << 20) && fts <= (64 << 20) && dto <= s.size() && dts <= s.size() - dto && fto <= s.size() && fts <= s.size() - fto && data <= s.size(),
                what + ": its tables are outside it");
        byte[] dt = Nx.NxNca.read(s, null, dto, dts), ft = Nx.NxNca.read(s, null, fto, fts);
        NupWriter.Dir root = new NupWriter.Dir(name.getBytes(StandardCharsets.UTF_8));
        long[] left = {dt.length / 0x18 + 1, ft.length / 0x20 + 1};
        walk(s, dt, ft, data, 0, root, 0, left, what);
        return root;
    }

    private static void walk(Nx.NxNca.Storage s, byte[] dt, byte[] ft, long data, long d, NupWriter.Dir out, int depth, long[] left, String what) throws IOException {
        need(depth <= 255, what + ": RomFS nested too deep");
        need(d + 0x18 <= dt.length, what + ": a RomFS directory outside its table");
        for (long c = u32(dt, (int) d + 8); c != 0xFFFFFFFFL; ) {
            need(left[0]-- > 0 && c + 0x18 <= dt.length, what + ": a bad or cyclic RomFS directory");
            long nl = u32(dt, (int) c + 20);
            need(nl <= dt.length - c - 0x18, what + ": a RomFS directory name out of bounds");
            byte[] nm = Arrays.copyOfRange(dt, (int) c + 0x18, (int) (c + 0x18 + nl));
            need(plainName(nm), what + ": a RomFS name that is not a plain file name");
            NupWriter.Dir sub = new NupWriter.Dir(nm);
            out.dirs.add(sub);
            walk(s, dt, ft, data, c, sub, depth + 1, left, what);
            c = u32(dt, (int) c + 4);
        }
        for (long c = u32(dt, (int) d + 12); c != 0xFFFFFFFFL; ) {
            need(left[1]-- > 0 && c + 0x20 <= ft.length, what + ": a bad or cyclic RomFS file");
            int ci = (int) c;
            long fo = u64(ft, ci + 8), sz = u64(ft, ci + 16), nl = u32(ft, ci + 28);
            need(nl <= ft.length - c - 0x20 && fo >= 0 && sz >= 0 && fo <= s.size() - data && sz <= s.size() - data - fo, what + ": a RomFS file out of bounds");
            byte[] nm = Arrays.copyOfRange(ft, ci + 0x20, (int) (c + 0x20 + nl));
            need(plainName(nm), what + ": a RomFS name that is not a plain file name");
            long at = data + fo;
            out.files.add(new NupWriter.FileEnt(nm, sz, at, (off, b, o, k) -> s.read(null, at + off, b, o, k)));
            c = u32(ft, ci + 4);
        }
    }

    /** A file's bytes in a tree (a path of names from its root), null when there is none */
    static byte[] file(NupWriter.Dir root, String path, int max) throws IOException {
        NupWriter.Dir d = root;
        String[] parts = path.split("/");
        for (int i = 0; i < parts.length - 1 && d != null; i++) {
            NupWriter.Dir next = null;
            for (NupWriter.Dir x : d.dirs) if (new String(x.name, StandardCharsets.UTF_8).equals(parts[i])) next = x;
            d = next;
        }
        if (d == null) return null;
        for (NupWriter.FileEnt f : d.files)
            if (new String(f.name, StandardCharsets.UTF_8).equals(parts[parts.length - 1])) {
                if (f.size > max) return null;
                byte[] b = new byte[(int) f.size];
                f.data.read(0, b, 0, b.length);
                return b;
            }
        return null;
    }

    /** The game's packages for the .nup: the chosen version (base, or a base-less update: the update laid over the base), then each DLC */
    static List<NupWriter.Pkg> packages(Plan p, String langTag) throws IOException {
        List<NupWriter.Pkg> out = new ArrayList<>();
        Version v = p.chosen;
        int xs = v.program.first(1), rs = v.program.first(0);
        NupWriter.Pkg g = new NupWriter.Pkg(v.program.programId, v.version, v.kind, v.kind == NupWriter.UPDATE ? 1 : 0);
        if (xs >= 0) g.exefs = exefs(v.program, xs);
        if (rs >= 0) g.romfs = romfs(data(v.program, rs, v.base), "romfs", v.program.name + " (RomFS)");
        if (v.control != null) {
            int cs = v.control.first(0);
            if (cs >= 0) {
                try {
                    NupWriter.Dir c = romfs(data(v.control, cs, null), "", v.control.name + " (control)");
                    byte[] nacp = file(c, "control.nacp", 1 << 20);
                    if (nacp != null) {
                        int lang = Nacp.language(langTag == null ? "en-US" : langTag);
                        Nacp.Control ct = Nacp.control(nacp, lang, null);
                        byte[] icon = file(c, "icon_" + Nacp.LANGUAGES[lang][1] + ".dat", 1 << 20);
                        if (icon == null) icon = file(c, "icon_AmericanEnglish.dat", 1 << 20);
                        for (NupWriter.FileEnt f : c.files)
                            if (icon == null && new String(f.name, StandardCharsets.UTF_8).startsWith("icon_") && f.size <= (1 << 20)) icon = file(c, new String(f.name, StandardCharsets.UTF_8), 1 << 20);
                        if (icon != null && !(icon.length > 4 && (icon[0] & 0xff) == 0xFF && (icon[1] & 0xff) == 0xD8)) icon = null;
                        g.meta = NupWriter.metaBlock(icon, ct.version, ct.title, ct.publisher);
                        p.title = ct.title;
                        p.publisher = ct.publisher;
                        p.displayVersion = ct.version;
                    }
                } catch (IOException e) {
                    p.notes.add(v.control.name + ": the icon and title are left out (" + e.getMessage() + ")");
                }
            }
        }
        out.add(g);
        for (Addon a : p.addons) {
            int s = a.data.first(0);
            if (s < 0) { p.notes.add(a.meta.in.name + ": DLC " + String.format(Locale.ROOT, "%016X", a.meta.id) + " has no RomFS; left out"); continue; }
            NupWriter.Pkg k = new NupWriter.Pkg(a.meta.id, a.meta.version, NupWriter.ADDON, 0);
            k.romfs = romfs(data(a.data, s, null), "romfs", a.data.name + " (DLC RomFS)");
            out.add(k);
        }
        return out;
    }

    /** The name a .nup of the plan gets by default: the game's title (when the control data has one) and its ID and version */
    static String fileName(String title, Plan p) {
        String t = title == null ? "" : title.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", " ").replaceAll("\\s+", " ").trim();
        String id = String.format(Locale.ROOT, "%016X", p.appId);
        return (t.isEmpty() ? id : t + " [" + id + "]") + (p.chosen.kind == NupWriter.UPDATE ? " [v" + p.chosen.version + "]" : "") + ".nup";
    }
}
