package dev.nxnative.android;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The player's own Switch firmware (android/README.md "Keys and firmware"): its NCAs, from a folder or a .zip the player picks in Settings › Keys and firmware,
 * read with the player's keys ({@link SwitchKeys}, {@link RetailNsp}). Only the system data archives are kept (program IDs 0100000000000800 to
 * 0100000000000FFF, each RomFS unpacked into files/firmware/systemdata/&lt;id&gt;/), and from them:
 * <ul>
 * <li>the shared fonts (0100000000000810 to 0100000000000814, BFTTF: TrueType XORed in 32-bit words), decoded into files/firmware/fonts as the files the host's
 *     $DM_FONT_DIR holds (dm/host/hle_sdk16.c: standard.ttf, nintendo_ext.ttf, cjk_sc.ttf, cjk_tc.ttf, cjk_kr.ttf), in place of the APK's stand-ins (GameFonts);</li>
 * <li>the version (0100000000000809, SystemVersion: its display version at 0x68), for the settings row;</li>
 * <li>every other archive for the host's MountSystemData ($DM_SYSDATA_DIR, dm/host/hle_fs.c), in place of its stand-ins (the Mii model).</li>
 * </ul>
 * An import is built in files/firmware.part and replaces files/firmware only when it is whole. The app ships no firmware. No Android classes: RetailJvmTest runs it.
 */
final class Firmware {
    private Firmware() {}

    static final long FIRST = 0x0100000000000800L, LAST = 0x0100000000000FFFL, SYSTEM_VERSION = 0x0100000000000809L;
    /** Font archive, the host's file name in $DM_FONT_DIR, a part of the BFTTF's name that picks it when the archive holds two (the extension's ext2, Chinese's ext) */
    static final String[][] FONTS = {
        {"0100000000000811", "standard.ttf", "std"},
        {"0100000000000810", "nintendo_ext.ttf", "nintendo_ext_"},
        {"0100000000000814", "cjk_sc.ttf", "org_zh-cn"},
        {"0100000000000813", "cjk_tc.ttf", "zh-tw"},
        {"0100000000000812", "cjk_kr.ttf", "_ko_"},
    };

    static File dir(File filesDir) { return new File(filesDir, "firmware"); }

    /** The firmware's fonts folder, null when no firmware with fonts is imported */
    static File fonts(File filesDir) {
        File f = new File(dir(filesDir), "fonts");
        return new File(f, "standard.ttf").isFile() ? f : null;
    }

    /** The system data folders ($DM_SYSDATA_DIR), null when none is imported */
    static File systemData(File filesDir) {
        File f = new File(dir(filesDir), "systemdata");
        String[] l = f.list();
        return l != null && l.length > 0 ? f : null;
    }

    /** The imported firmware's version ("18.1.0"), "" when it has none, null when no firmware is imported */
    static String version(File filesDir) {
        File d = dir(filesDir);
        if (!d.isDirectory()) return null;
        try {
            File v = new File(d, "version.txt");
            return v.isFile() ? new String(Files.readAllBytes(v.toPath()), StandardCharsets.UTF_8).trim() : "";
        } catch (IOException e) {
            return "";
        }
    }

    /** How many system data archives the imported firmware has */
    static int archives(File filesDir) {
        File f = new File(dir(filesDir), "systemdata");
        String[] l = f.list();
        return l == null ? 0 : l.length;
    }

    static void remove(File filesDir) {
        delete(dir(filesDir));
        delete(new File(filesDir, "firmware.part"));
    }

    static void delete(File f) {
        File[] l = f.isDirectory() ? f.listFiles() : null;
        if (l != null) for (File c : l) delete(c);
        f.delete();
    }

    /**
     * A shared font's BFTTF decoded to its TrueType: each 32-bit word (little-endian) XORed with the key, which the first word gives (it decodes to the
     * magic 0x7F9A0218), written big-endian; the second word is the size (XORed too); the font follows. yuzu's DecryptSharedFontToTTF does the same.
     */
    static byte[] ttf(byte[] b) throws IOException {
        if (b.length < 12 || (b.length & 3) != 0) throw new IOException("not a BFTTF (its size)");
        long w0 = Nup.u32(b, 0);
        if (w0 != 0x36F81A1EL) throw new IOException("not a BFTTF (its magic)");
        int key = (int) (w0 ^ 0x7F9A0218L);
        int size = Integer.reverseBytes((int) Nup.u32(b, 4)) ^ key;
        int n = size > 0 && size <= b.length - 8 ? size : b.length - 8;
        byte[] out = new byte[n];
        for (int i = 0; i < n; i += 4) {
            int w = (int) Nup.u32(b, 8 + i) ^ key;
            for (int k = 0; k < 4 && i + k < n; k++) out[i + k] = (byte) (w >>> (24 - 8 * k));
        }
        boolean sfnt = n >= 4 && (out[0] == 0 && out[1] == 1 && out[2] == 0 && out[3] == 0 || out[0] == 't' && out[1] == 'r' && out[2] == 'u' && out[3] == 'e' || out[0] == 'O' && out[1] == 'T' && out[2] == 'T' && out[3] == 'O');
        if (!sfnt) throw new IOException("the BFTTF does not decode to a TrueType font");
        return out;
    }

    /** One import: NCAs are given one at a time ({@link #wanted}, {@link #add}), then {@link #finish} puts the result in place */
    static final class Import {
        final File filesDir, work;
        final SwitchKeys keys;
        final List<String> notes = new ArrayList<>();
        int read, kept;
        volatile int seen;            // NCAs looked at, for a progress line
        volatile boolean stop;        // set from another thread: the import ends with an InterruptedIOException at the next NCA
        String version;

        Import(File filesDir, SwitchKeys keys) throws IOException {
            this.filesDir = filesDir;
            this.keys = keys;
            work = new File(filesDir, "firmware.part");
            delete(work);
            if (!new File(work, "systemdata").mkdirs()) throw new IOException("Cannot create " + work);
        }

        /** Whether an NCA whose first 0xC00 bytes are these is a system data archive the import keeps (an IOException: the keys do not open it) */
        boolean wanted(byte[] header) throws IOException {
            RetailNsp.Nca n = RetailNsp.nca("header", new RetailNsp.Mem(header), keys, new java.util.HashMap<>());
            return n.programId >= FIRST && n.programId <= LAST && n.contentType != 1;
        }

        /**
         * One NCA of a firmware folder (its source, which this closes): looked at by its header, unpacked when it is system data. An NCA the keys do not open
         * is a note; keys that open none (the header key is wrong) end the import
         */
        void nca(String name, Nup.Source s) throws IOException {
            try (Nup.Source src = s) {
                if (stop) throw new java.io.InterruptedIOException("stopped");
                seen++;
                if (src.size < 0xC00) return;
                RetailNsp.Part whole = new RetailNsp.Part(src, 0, src.size);
                boolean want;
                try { want = wanted(Nx.NxNca.read(whole, null, 0, 0xC00)); } catch (Nsp.Refused r) { throw r; } catch (IOException x) { notes.add(name + ": " + x.getMessage()); return; }
                if (want) add(name, whole);
            }
        }

        /** Unpacks a system data NCA's RomFS (nothing for any other NCA); name is for messages */
        void add(String name, Nx.NxNca.Storage file) throws IOException {
            read++;
            RetailNsp.Nca n = RetailNsp.nca(name, file, keys, new java.util.HashMap<>());
            if (n.programId < FIRST || n.programId > LAST || n.contentType == 1) return;
            String id = String.format(Locale.ROOT, "%016x", n.programId);
            File out = new File(new File(work, "systemdata"), id);
            if (out.exists()) { notes.add(name + ": a second NCA of " + id + "; the first is kept"); return; }
            int s = n.first(0);
            if (s < 0) return;
            NupWriter.Dir root = RetailNsp.romfs(RetailNsp.data(n, s, null), "", name + " (RomFS)");
            File tmp = new File(new File(work, "systemdata"), id + ".part");
            delete(tmp);
            unpack(root, tmp, new long[] {0});
            if (!tmp.renameTo(out)) throw new IOException("Cannot rename " + tmp);
            kept++;
            if (n.programId == SYSTEM_VERSION) {
                byte[] v = RetailNsp.file(root, "file", 0x1000);
                if (v != null && v.length >= 0x80) {
                    int e = 0x68;
                    while (e < 0x80 && v[e] != 0) e++;
                    String d = new String(v, 0x68, e - 0x68, StandardCharsets.UTF_8).trim();
                    version = d.matches("[0-9A-Za-z.\\- ]{1,24}") ? d : (v[0] & 0xff) + "." + (v[1] & 0xff) + "." + (v[2] & 0xff);
                }
            }
        }

        private static void unpack(NupWriter.Dir d, File to, long[] total) throws IOException {
            if (!to.isDirectory() && !to.mkdirs()) throw new IOException("Cannot create " + to);
            byte[] buf = new byte[1 << 20];
            for (NupWriter.FileEnt f : d.files) {
                total[0] += f.size;
                if (total[0] > (1L << 30)) throw new IOException("a system data archive of over 1 GiB");
                try (OutputStream o = new FileOutputStream(new File(to, new String(f.name, StandardCharsets.UTF_8)))) {
                    for (long at = 0; at < f.size; ) {
                        int k = (int) Math.min(buf.length, f.size - at);
                        f.data.read(at, buf, 0, k);
                        o.write(buf, 0, k);
                        at += k;
                    }
                }
            }
            for (NupWriter.Dir c : d.dirs) unpack(c, new File(to, new String(c.name, StandardCharsets.UTF_8)), total);
        }

        /** The fonts from the font archives (which are then removed: the fonts folder is what the host reads), the version; replaces the imported firmware */
        void finish() throws IOException {
            if (kept == 0) throw new IOException("No system data was found in these files: they hold no firmware NCAs that your keys open.");
            File fonts = new File(work, "fonts");
            if (!fonts.mkdirs()) throw new IOException("Cannot create " + fonts);
            int made = 0;
            for (String[] f : FONTS) {
                File a = new File(new File(work, "systemdata"), f[0].toLowerCase(Locale.ROOT));
                File[] l = a.listFiles((dir, nm) -> nm.endsWith(".bfttf"));
                if (l == null || l.length == 0) continue;
                java.util.Arrays.sort(l);
                File pick = l[0];
                for (File x : l) if (x.getName().contains(f[2]) && !x.getName().contains("ext2")) { pick = x; break; }
                try {
                    Files.write(new File(fonts, f[1]).toPath(), ttf(Files.readAllBytes(pick.toPath())));
                    made++;
                    delete(a);
                } catch (IOException e) {
                    notes.add(pick.getName() + ": " + e.getMessage());
                }
            }
            if (made == 0) delete(fonts);
            if (version != null) Files.write(new File(work, "version.txt").toPath(), version.getBytes(StandardCharsets.UTF_8));
            File dest = dir(filesDir);
            delete(dest);
            if (!work.renameTo(dest)) throw new IOException("Cannot rename " + work + " to " + dest);
        }

        void abandon() { delete(work); }

        /**
         * The NCAs of a firmware .zip, read as a stream: each entry named *.nca whose header is a system data archive is copied to tmp (a file of the app's
         * cache) and added from there, the others are skipped unread. Returns how many NCAs it looked at
         */
        int zip(java.io.InputStream in, File tmp) throws IOException {
            int seen = 0;
            byte[] buf = new byte[1 << 20];
            try (java.util.zip.ZipInputStream z = new java.util.zip.ZipInputStream(in)) {
                for (java.util.zip.ZipEntry e; (e = z.getNextEntry()) != null; ) {
                    if (stop) throw new java.io.InterruptedIOException("stopped");
                    String name = e.getName();
                    if (e.isDirectory() || !name.toLowerCase(Locale.ROOT).endsWith(".nca")) continue;
                    String base = name.substring(name.lastIndexOf('/') + 1);
                    seen++;
                    this.seen = seen;
                    byte[] h = new byte[0xC00];
                    int got = 0;
                    for (int k; got < h.length && (k = z.read(h, got, h.length - got)) > 0; ) got += k;
                    if (got < h.length) continue;
                    boolean want;
                    try { want = wanted(h); } catch (Nsp.Refused r) { throw r; } catch (IOException x) { notes.add(base + ": " + x.getMessage()); continue; }
                    if (!want) continue;
                    try (OutputStream o = new FileOutputStream(tmp)) {
                        o.write(h);
                        long total = h.length;
                        for (int k; (k = z.read(buf)) > 0; ) {
                            o.write(buf, 0, k);
                            if ((total += k) > (1L << 30)) throw new IOException(base + ": an NCA of over 1 GiB in a firmware .zip");
                        }
                    }
                    try (java.io.RandomAccessFile f = new java.io.RandomAccessFile(tmp, "r")) {
                        Nup.Source s = new Nup.Source(f.getChannel(), f.length(), tmp.getPath(), null);
                        add(base, new RetailNsp.Part(s, 0, f.length()));
                    } finally {
                        tmp.delete();
                    }
                }
            }
            return seen;
        }
    }
}
