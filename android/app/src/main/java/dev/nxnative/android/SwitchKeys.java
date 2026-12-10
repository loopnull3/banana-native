package dev.nxnative.android;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/**
 * The player's own Switch keys (android/README.md "Keys and firmware"): a prod.keys and a title.keys as the player's own console tools write them
 * ("name = hex", one per line), imported in Settings › Keys and firmware and kept in the app's private storage (files/keys, never shared, never sent anywhere).
 * The app ships no key, and nothing in it says where to get one. Keys the file leaves out are made from the master keys and their sources, as the console
 * does: titlekek_NN, key_area_key_{application,ocean,system}_NN and header_key. Used to read encrypted (retail) NCAs: {@link RetailNsp} for an NSP, {@link
 * Firmware} for the system's fonts and data. No Android classes: RetailJvmTest runs it.
 */
final class SwitchKeys {
    static final String PROD = "prod.keys", TITLE = "title.keys";

    /** Named keys, lower-case names (header_key, master_key_00, titlekek_0a ...) */
    final Map<String, byte[]> keys = new TreeMap<>();
    /** Rights ID (32 lower-case hex digits) → its title key, encrypted with the titlekek of its key generation (a common ticket's form) */
    final Map<String, byte[]> titleKeys = new HashMap<>();
    /** Lines of the files that were not a key (for the import's summary) */
    int skipped;

    /** A key file's entries: "name = hex" (or "name=hex", "name,hex"); comments (; # //) and blank lines are skipped, other lines counted in skipped[0] */
    static Map<String, byte[]> parse(String text, int[] skipped) {
        Map<String, byte[]> out = new TreeMap<>();
        if (text.startsWith("﻿")) text = text.substring(1);
        for (String raw : text.split("\r?\n|\r")) {
            String l = raw.trim();
            if (l.isEmpty() || l.startsWith(";") || l.startsWith("#") || l.startsWith("//") || l.startsWith("[")) continue;
            int eq = l.indexOf('=');
            if (eq < 0) eq = l.indexOf(',');
            if (eq <= 0) { if (skipped != null) skipped[0]++; continue; }
            String name = l.substring(0, eq).trim().toLowerCase(Locale.ROOT), hex = l.substring(eq + 1).trim();
            int c = hex.indexOf(';');
            if (c >= 0) hex = hex.substring(0, c).trim();
            byte[] v = hex(hex);
            if (!name.matches("[a-z0-9_]+") || v == null || v.length == 0) { if (skipped != null) skipped[0]++; continue; }
            out.put(name, v);
        }
        return out;
    }

    /** Hex digits to bytes, null when it is not an even run of hex digits */
    static byte[] hex(String s) {
        if ((s.length() & 1) != 0) return null;
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) {
            int hi = Character.digit(s.charAt(2 * i), 16), lo = Character.digit(s.charAt(2 * i + 1), 16);
            if (hi < 0 || lo < 0) return null;
            b[i] = (byte) (hi << 4 | lo);
        }
        return b;
    }

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder(b.length * 2);
        for (byte x : b) s.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
        return s.toString();
    }

    /** Keys from a prod.keys text and a title.keys text (either may be null), with the derived ones added */
    static SwitchKeys of(String prod, String title) {
        SwitchKeys k = new SwitchKeys();
        int[] sk = {0};
        if (prod != null) k.keys.putAll(parse(prod, sk));
        if (title != null) k.addTitleKeys(parse(title, sk));
        k.skipped += sk[0];
        // a prod.keys that carries title keys too (some tools write one file): its 32-digit names are rights IDs
        Map<String, byte[]> rights = new TreeMap<>();
        for (Map.Entry<String, byte[]> e : k.keys.entrySet()) if (e.getKey().matches("[0-9a-f]{32}") && e.getValue().length == 16) rights.put(e.getKey(), e.getValue());
        for (String r : rights.keySet()) k.keys.remove(r);
        k.addTitleKeys(rights);
        k.derive();
        return k;
    }

    private void addTitleKeys(Map<String, byte[]> m) {
        for (Map.Entry<String, byte[]> e : m.entrySet())
            if (e.getKey().matches("[0-9a-f]{32}") && e.getValue().length == 16) titleKeys.put(e.getKey(), e.getValue());
            else skipped++;
    }

    private byte[] k16(String name) { byte[] b = keys.get(name); return b != null && b.length == 16 ? b : null; }

    static String rev(String prefix, int rev) { return String.format(Locale.ROOT, "%s_%02x", prefix, rev); }

    /** The console's key derivation (generate_kek): the master key unwraps the KEK seed, that unwraps the source, and that the key seed when there is one */
    static byte[] kek(byte[] src, byte[] master, byte[] kekSeed, byte[] keySeed) throws GeneralSecurityException {
        byte[] kek = ecb(master, kekSeed, false);
        byte[] srcKek = ecb(kek, src, false);
        return keySeed == null ? srcKek : ecb(srcKek, keySeed, false);
    }

    /** Adds what the file left out and the master keys and sources make */
    void derive() {
        try {
            byte[] kekSeed = k16("aes_kek_generation_source"), keySeed = k16("aes_key_generation_source");
            byte[] tkSrc = k16("titlekek_source");
            String[] areas = {"application", "ocean", "system"};
            for (int r = 0; r < 0x20; r++) {
                byte[] mk = k16(rev("master_key", r));
                if (mk == null) continue;
                if (tkSrc != null && k16(rev("titlekek", r)) == null) keys.put(rev("titlekek", r), ecb(mk, tkSrc, false));
                for (String a : areas) {
                    byte[] src = k16("key_area_key_" + a + "_source");
                    if (src != null && kekSeed != null && keySeed != null && k16(rev("key_area_key_" + a, r)) == null)
                        keys.put(rev("key_area_key_" + a, r), kek(src, mk, kekSeed, keySeed));
                }
            }
            byte[] hk = keys.get("header_key"), mk0 = k16("master_key_00"), hkSrc = keys.get("header_key_source"), hkekSrc = k16("header_kek_source");
            if ((hk == null || hk.length != 32) && mk0 != null && hkSrc != null && hkSrc.length == 32 && hkekSrc != null && kekSeed != null && keySeed != null)
                keys.put("header_key", ecb(kek(hkekSrc, mk0, kekSeed, keySeed), hkSrc, false));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The NCA header key (32 bytes: the XTS data key, then the tweak key), null when there is none */
    byte[] headerKey() { byte[] b = keys.get("header_key"); return b != null && b.length == 32 ? b : null; }

    /** A key area key: index 0 application, 1 ocean, 2 system; rev the master key revision */
    byte[] keyAreaKey(int index, int rev) {
        String[] a = {"application", "ocean", "system"};
        return index < 0 || index > 2 ? null : k16(rev("key_area_key_" + a[index], rev));
    }

    byte[] titleKek(int rev) { return k16(rev("titlekek", rev)); }

    /** The highest master key revision with a key area key or a titlekek, -1 when there is none */
    int highestRevision() {
        int hi = -1;
        for (int r = 0; r < 0x20; r++) if (keyAreaKey(0, r) != null || titleKek(r) != null) hi = r;
        return hi;
    }

    // ---- AES ----

    static byte[] ecb(byte[] key, byte[] data, boolean encrypt) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/ECB/NoPadding");
        c.init(encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"));
        return c.doFinal(data);
    }

    /** One XTS data unit (AES-128-XTS, IEEE 1619): buf[off, off + len) decrypted in place with key32 (data key, tweak key) and this unit's 16-byte tweak */
    static void xtsUnit(Cipher data, Cipher tweakCipher, byte[] tweak, byte[] buf, int off, int len) throws GeneralSecurityException {
        byte[] t = tweakCipher.doFinal(tweak), blk = new byte[16];
        for (int p = off; p + 16 <= off + len; p += 16) {
            for (int i = 0; i < 16; i++) blk[i] = (byte) (buf[p + i] ^ t[i]);
            data.doFinal(blk, 0, 16, blk, 0);
            for (int i = 0; i < 16; i++) buf[p + i] = (byte) (blk[i] ^ t[i]);
            int carry = (t[15] & 0x80) != 0 ? 0x87 : 0;   // t *= x in GF(2^128), little-endian bytes
            for (int i = 15; i > 0; i--) t[i] = (byte) ((t[i] << 1) | ((t[i - 1] & 0xff) >>> 7));
            t[0] = (byte) ((t[0] << 1) ^ carry);
        }
    }

    /**
     * The NCA header's XTS (decrypt): units of sectorSize bytes from sector number first; the tweak is the sector number big-endian (Nintendo's, where
     * IEEE 1619 has it little-endian)
     */
    static void xtsDecrypt(byte[] key32, byte[] buf, int off, int len, long first, int sectorSize) throws GeneralSecurityException {
        Cipher d = Cipher.getInstance("AES/ECB/NoPadding"), t = Cipher.getInstance("AES/ECB/NoPadding");
        d.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key32, 0, 16, "AES"));
        t.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key32, 16, 16, "AES"));
        long s = first;
        for (int p = off; p < off + len; p += sectorSize, s++) {
            byte[] tw = new byte[16];
            long x = s;
            for (int i = 15; i >= 8; i--) { tw[i] = (byte) x; x >>>= 8; }
            xtsUnit(d, t, tw, buf, p, Math.min(sectorSize, off + len - p));
        }
    }

    // ---- The app's copy ----

    /** files/keys */
    static File dir(File filesDir) { return new File(filesDir, "keys"); }

    private static String cachedStamp;
    private static SwitchKeys cached;

    /** The imported keys (cached until a file changes), null when none was imported */
    static synchronized SwitchKeys load(File dir) {
        File p = new File(dir, PROD), t = new File(dir, TITLE);
        if (!p.isFile() && !t.isFile()) return null;
        String stamp = p.length() + "|" + p.lastModified() + "|" + t.length() + "|" + t.lastModified();
        if (stamp.equals(cachedStamp) && cached != null) return cached;
        try {
            SwitchKeys k = of(p.isFile() ? read(p) : null, t.isFile() ? read(t) : null);
            cached = k;
            cachedStamp = stamp;
            return k;
        } catch (IOException e) {
            return null;
        }
    }

    private static String read(File f) throws IOException {
        if (f.length() > (4 << 20)) throw new IOException(f.getName() + " is larger than a key file");
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    /**
     * Keeps a key file the player picked (its bytes): checked first, so that a wrong file does not replace a good one. prod: a prod.keys (it must give the
     * header key, or the master key 00 and the sources that make it), else a title.keys (it must hold at least one rights ID). Returns the keys now in effect.
     * An IOException's message is a sentence for the player.
     */
    static SwitchKeys keep(File dir, byte[] data, boolean prod) throws IOException {
        if (data.length > (4 << 20)) throw new IOException("This file is too large for a key file.");
        String text = new String(data, StandardCharsets.UTF_8);
        SwitchKeys k = prod ? of(text, null) : of(null, text);
        if (prod && k.headerKey() == null)
            throw new IOException("This is not a usable prod.keys: it has no header_key, and no master_key_00 with the sources to make it.");
        if (prod && k.highestRevision() < 0)
            throw new IOException("This prod.keys has no master keys or key area keys, so no game content can be read with it.");
        if (!prod && k.titleKeys.isEmpty()) throw new IOException("This is not a title.keys: it has no lines of a rights ID and a title key.");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create " + dir);
        File f = new File(dir, prod ? PROD : TITLE), tmp = new File(dir, f.getName() + ".part");
        Files.write(tmp.toPath(), data);
        Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING);
        SwitchKeys now = load(dir);
        return now != null ? now : k;
    }

    /** Removes the imported keys */
    static void remove(File dir) {
        new File(dir, PROD).delete();
        new File(dir, TITLE).delete();
        synchronized (SwitchKeys.class) { cached = null; cachedStamp = null; }
    }
}
