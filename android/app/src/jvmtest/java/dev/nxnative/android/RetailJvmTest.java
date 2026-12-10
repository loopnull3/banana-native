package dev.nxnative.android;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * SwitchKeys, RetailNsp, NupWriter and Firmware on the JVM (dm/tools/tests/test_android_retail.py writes the fixtures with made-up keys and checks the .nup files
 * this writes). Run: java RetailJvmTest &lt;fixture folder&gt; &lt;output folder&gt;; prints "ok N" when every check passed.
 */
public final class RetailJvmTest {
    private static int ok, bad;

    private static void check(boolean c, String what) {
        if (c) ok++;
        else { bad++; System.out.println("FAIL " + what); }
    }

    private static String text(File f) throws IOException { return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8); }

    private static RetailNsp.Input in(File f) throws IOException {
        RandomAccessFile r = new RandomAccessFile(f, "r");
        return new RetailNsp.Input(f.getName(), new Nup.Source(r.getChannel(), r.length(), f.getPath(), r));
    }

    private static List<RetailNsp.Input> ins(File dir, String... names) throws IOException {
        List<RetailNsp.Input> out = new ArrayList<>();
        for (String n : names) out.add(in(new File(dir, n)));
        return out;
    }

    private static void close(List<RetailNsp.Input> ins) { for (RetailNsp.Input i : ins) try { i.close(); } catch (IOException e) { /* closed */ } }

    private static String refusal(SwitchKeys k, File dir, boolean write, String... names) {
        List<RetailNsp.Input> ins = null;
        try {
            ins = ins(dir, names);
            RetailNsp.Plan p = RetailNsp.plan(ins, k);
            if (write) for (NupWriter.Pkg g : RetailNsp.packages(p, "en-US")) readAll(g.root);
            return null;
        } catch (Nsp.Refused e) {
            return e.plain;
        } catch (IOException e) {
            return "IOException " + e.getMessage();
        } finally {
            if (ins != null) close(ins);
        }
    }

    private static void readAll(NupWriter.Dir d) throws IOException {
        for (NupWriter.FileEnt f : d.files) { byte[] b = new byte[(int) Math.min(f.size, 1 << 16)]; f.data.read(0, b, 0, b.length); }
        for (NupWriter.Dir c : d.dirs) readAll(c);
    }

    private static void write(RetailNsp.Plan p, File out) throws IOException {
        List<NupWriter.Pkg> pk = RetailNsp.packages(p, "en-US");
        NupWriter.Layout l = NupWriter.plan(pk);
        long[] last = {0};
        try (FileChannel ch = FileChannel.open(out.toPath(), StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            NupWriter.write(ch, l, (done, total) -> { check(done >= last[0] && done <= total, "progress in order"); last[0] = done; });
        }
        check(last[0] == l.data, "progress reaches the total");
        check(out.length() == l.size, "the .nup is as large as planned");
    }

    public static void main(String[] a) throws Exception {
        File fx = new File(a[0]), out = new File(a[1]);
        Map<String, String> ex = new HashMap<>();
        for (String l : text(new File(fx, "expect.txt")).split("\n")) if (l.contains("=")) ex.put(l.substring(0, l.indexOf('=')), l.substring(l.indexOf('=') + 1).trim());

        // ---- XTS: IEEE 1619 vectors 1 and 2 (32-byte data units), decrypted ----
        Object[][] vec = {
            {"00000000000000000000000000000000" + "00000000000000000000000000000000", "00000000000000000000000000000000",
             "917cf69ebd68b2ec9b9fe9a3eadda692cd43d2f59598ed858c02c2652fbf922e", "0000000000000000000000000000000000000000000000000000000000000000"},
            {"11111111111111111111111111111111" + "22222222222222222222222222222222", "33333333330000000000000000000000",
             "c454185e6a16936e39334038acef838bfb186fff7480adc4289382ecd6d394f0", "4444444444444444444444444444444444444444444444444444444444444444"},
        };
        for (Object[] v : vec) {
            byte[] key = SwitchKeys.hex((String) v[0]), buf = SwitchKeys.hex((String) v[2]);
            javax.crypto.Cipher d = javax.crypto.Cipher.getInstance("AES/ECB/NoPadding"), t = javax.crypto.Cipher.getInstance("AES/ECB/NoPadding");
            d.init(javax.crypto.Cipher.DECRYPT_MODE, new javax.crypto.spec.SecretKeySpec(key, 0, 16, "AES"));
            t.init(javax.crypto.Cipher.ENCRYPT_MODE, new javax.crypto.spec.SecretKeySpec(key, 16, 16, "AES"));
            SwitchKeys.xtsUnit(d, t, SwitchKeys.hex((String) v[1]), buf, 0, buf.length);
            check(SwitchKeys.hex(buf).equals(v[3]), "XTS vector " + v[2]);
        }

        // ---- Keys ----
        String prod = text(new File(fx, "prod.keys")), derived = text(new File(fx, "prod_derived.keys")), titles = text(new File(fx, "title.keys"));
        SwitchKeys k = SwitchKeys.of(prod, null);
        check(k.headerKey() != null && SwitchKeys.hex(k.headerKey()).equals(ex.get("header_key")), "header_key derived");
        for (int r = 0; r < 3; r++) {
            check(k.keyAreaKey(0, r) != null && SwitchKeys.hex(k.keyAreaKey(0, r)).equals(ex.get("key_area_key_application_0" + r)), "key area key application " + r);
            check(k.keyAreaKey(2, r) != null && SwitchKeys.hex(k.keyAreaKey(2, r)).equals(ex.get("key_area_key_system_0" + r)), "key area key system " + r);
            check(k.titleKek(r) != null && SwitchKeys.hex(k.titleKek(r)).equals(ex.get("titlekek_0" + r)), "titlekek " + r);
        }
        check(k.highestRevision() == 2, "highest revision 2");
        SwitchKeys kd = SwitchKeys.of(derived, null);
        check(kd.headerKey() != null && SwitchKeys.hex(kd.headerKey()).equals(ex.get("header_key")), "header_key given");
        check(kd.titleKek(1) != null && kd.keyAreaKey(0, 1) != null, "given keys used as they are");
        SwitchKeys messy = SwitchKeys.of("﻿; a comment\r\n# another\r\nheader_key = " + ex.get("header_key") + " ; trailing\r\nnot a key line\r\nmaster_key_00=zz\r\n", null);
        check(messy.headerKey() != null && messy.skipped == 2, "BOM, CRLF, comments, bad lines counted (" + messy.skipped + ")");
        SwitchKeys kt = SwitchKeys.of(prod, titles);
        check(kt.titleKeys.size() == 2 && kt.titleKeys.containsKey(ex.get("update_rights")), "title.keys read");
        File kdir = new File(out, "keys");
        try { SwitchKeys.keep(kdir, "nothing = 00\n".getBytes(StandardCharsets.UTF_8), true); check(false, "a file with no header key is refused"); } catch (IOException e) { check(e.getMessage().contains("not a usable prod.keys"), "refused: " + e.getMessage()); }
        check(!new File(kdir, SwitchKeys.PROD).exists(), "a refused file is not kept");
        try { SwitchKeys.keep(kdir, prod.getBytes(StandardCharsets.UTF_8), false); check(false, "a prod.keys as title.keys is refused"); } catch (IOException e) { check(true, "refused"); }
        SwitchKeys kept = SwitchKeys.keep(kdir, prod.getBytes(StandardCharsets.UTF_8), true);
        check(kept.headerKey() != null && SwitchKeys.load(kdir) != null, "kept and loaded");
        SwitchKeys.keep(kdir, titles.getBytes(StandardCharsets.UTF_8), false);
        check(SwitchKeys.load(kdir).titleKeys.size() == 2, "title.keys kept");
        SwitchKeys.remove(kdir);
        check(SwitchKeys.load(kdir) == null, "removed");

        // ---- A game: base, update (BKTR patch, title key from its ticket), DLC; the update NSP first ----
        List<RetailNsp.Input> all = ins(fx, "update.nsp", "base.nsp", "dlc.nsp", "other.nsp");
        RetailNsp.Plan p = RetailNsp.plan(all, k);
        check(p.appId == Long.parseUnsignedLong(ex.get("app"), 16), "the application");
        check(p.versions.size() == 2 && p.versions.get(0).kind == NupWriter.BASE && p.versions.get(1).version == 65536, "two versions " + p.versions);
        check(p.chosen == p.versions.get(1), "the newest is chosen");
        check(p.addons.size() == 1 && p.addons.get(0).meta.version == 65536, "the DLC's newest version only");
        check(p.versions.get(0).buildId != null && p.versions.get(0).buildId.equals(ex.get("base_build")), "base build ID " + p.versions.get(0).buildId);
        check(p.versions.get(1).buildId != null && p.versions.get(1).buildId.equals(ex.get("update_build")), "update build ID");
        boolean otherNoted = false;
        for (String n : p.notes) otherNoted |= n.contains("another game");
        check(otherNoted, "another game's NSP is noted " + p.notes);
        check(RetailNsp.fileName("Retail: Test?", p).equals("Retail Test [" + ex.get("app").toUpperCase() + "] [v65536].nup"), "file name " + RetailNsp.fileName("Retail: Test?", p));
        write(p, new File(out, "game.nup"));
        RetailNsp.choose(p, v -> v.buildId != null && v.buildId.startsWith(ex.get("base_build").substring(0, 16)));
        check(p.chosen.kind == NupWriter.BASE, "a wanted build is chosen over the newest");
        write(p, new File(out, "base.nup"));
        close(all);

        // the launcher's own reader on the result
        Nup n = Nup.open(new File(out, "game.nup"));
        check(n.packages.size() == 2 && n.packages.get(0).kind == Nup.UPDATE && n.packages.get(0).version == 65536 && n.packages.get(0).flags == 1, "update package, base-less");
        check(n.packages.get(1).kind == Nup.ADDON && n.packages.get(1).titleId == Long.parseUnsignedLong(ex.get("dlc"), 16), "add-on package");
        Nup.Meta m = n.gameMeta();
        check("Retail Test".equals(m.title) && "Test Publisher".equals(m.publisher) && "1.0.3".equals(m.version), "meta block " + m.title + " / " + m.publisher + " / " + m.version);
        check(m.icon != null && (m.icon[0] & 0xff) == 0xFF, "icon");
        Nup.Node main = n.lookup(n.packages.get(0), "exefs/main");
        check(main != null && SwitchKeys.hex(java.util.Arrays.copyOfRange(n.read(main, -1), 0x40, 0x60)).equals(ex.get("update_build")), "the update's main");
        Nup.Node changed = n.lookup(n.packages.get(0), "romfs/data/changed.bin");
        check(changed != null && new String(n.read(changed, -1), StandardCharsets.UTF_8).startsWith("version 2"), "a patched file");
        Nup b = Nup.open(new File(out, "base.nup"));
        check(b.packages.get(0).kind == Nup.BASE && b.base() != null, "base package");
        Nup.Node changed0 = b.lookup(b.base(), "romfs/data/changed.bin");
        check(changed0 != null && new String(b.read(changed0, -1), StandardCharsets.UTF_8).startsWith("version 1"), "the base's file");

        // ---- Refusals: what the player is told ----
        String r = refusal(k, fx, false, "update.nsp");
        check(RetailNsp.NEEDS_BASE.equals(r), "an update alone: " + r);
        r = refusal(k, fx, false, "dlc.nsp");
        check(RetailNsp.DLC_ONLY.equals(r), "DLC alone: " + r);
        r = refusal(null, fx, false, "base.nsp");
        check(RetailNsp.NO_KEYS.equals(r), "no keys: " + r);
        r = refusal(SwitchKeys.of(prod.replaceAll("(?m)^master_key_0[12].*$", ""), null), fx, false, "base.nsp", "update.nsp");
        check(r != null && r.startsWith("This content needs newer keys") && r.contains("2"), "older keys: " + r);
        r = refusal(k, fx, true, "base.nsp", "update_noticket.nsp");
        check(RetailNsp.NO_TITLE_KEY.equals(r), "no ticket: " + r);
        r = refusal(kt, fx, true, "base.nsp", "update_noticket.nsp");
        check(r == null, "no ticket, title.keys: " + r);
        r = refusal(SwitchKeys.of(prod + "\nheader_key = " + "ab".repeat(32) + "\n", null), fx, false, "base.nsp");
        check(RetailNsp.BAD_KEY.equals(r), "another header key: " + r);
        r = refusal(k, fx, false, "notnsp.nsp");
        check(RetailNsp.NOT_NSP.equals(r), "not an NSP: " + r);

        // ---- Firmware: a folder of NCAs, then the same as a .zip ----
        File files = new File(out, "files");
        Firmware.Import imp = new Firmware.Import(files, k);
        File[] ncas = new File(fx, "fw").listFiles();
        java.util.Arrays.sort(ncas);
        for (File f : ncas) {
            RandomAccessFile raf = new RandomAccessFile(f, "r");
            imp.nca(f.getName(), new Nup.Source(raf.getChannel(), raf.length(), f.getPath(), raf));
        }
        check(imp.kept == 4, "four system data archives kept, " + imp.kept);
        check(imp.seen == ncas.length, "every NCA looked at, " + imp.seen);
        imp.finish();
        checkFirmware(files, fx, ex);
        Firmware.remove(files);
        check(Firmware.version(files) == null && Firmware.fonts(files) == null, "firmware removed");
        Firmware.Import zi = new Firmware.Import(files, k);
        int seen;
        try (FileInputStream s = new FileInputStream(new File(fx, "fw.zip"))) { seen = zi.zip(s, new File(out, "fw.tmp")); }
        check(seen == ncas.length, "every NCA of the .zip looked at (" + seen + ")");
        zi.finish();
        checkFirmware(files, fx, ex);
        check(!new File(out, "fw.tmp").exists(), "the temporary file is gone");
        try {
            new Firmware.Import(files, SwitchKeys.of(prod + "\nheader_key = " + "ab".repeat(32) + "\n", null)).zip(new FileInputStream(new File(fx, "fw.zip")), new File(out, "fw.tmp"));
            check(false, "other keys refused");
        } catch (Nsp.Refused e) { check(RetailNsp.BAD_KEY.equals(e.plain), "firmware with other keys: " + e.plain); }
        try { Firmware.ttf(new byte[16]); check(false, "a bad BFTTF"); } catch (IOException e) { check(true, "a bad BFTTF is refused"); }

        System.out.println(bad == 0 ? "ok " + ok : "FAILED " + bad + " of " + (ok + bad));
        System.exit(bad == 0 ? 0 : 1);
    }

    private static void checkFirmware(File files, File fx, Map<String, String> ex) throws IOException {
        check("99.1.0".equals(Firmware.version(files)), "version " + Firmware.version(files));
        File fonts = Firmware.fonts(files);
        check(fonts != null, "fonts folder");
        if (fonts == null) return;
        check(java.util.Arrays.equals(Files.readAllBytes(new File(fonts, "standard.ttf").toPath()), Files.readAllBytes(new File(fx, "std.ttf").toPath())), "standard.ttf decoded");
        check(java.util.Arrays.equals(Files.readAllBytes(new File(fonts, "nintendo_ext.ttf").toPath()), Files.readAllBytes(new File(fx, "ext.ttf").toPath())), "nintendo_ext.ttf: the ext, not ext2");
        check(!new File(fonts, "cjk_kr.ttf").exists(), "no Korean font in this firmware");
        File sd = Firmware.systemData(files);
        check(sd != null && new File(sd, "0100000000000802/sub/mii.dat").isFile(), "Mii model unpacked");
        check(sd != null && !new File(sd, "0100000000000811").exists() && !new File(sd, "0100000000000810").exists(), "font archives removed after decoding");
        check(sd != null && new File(sd, "0100000000000809/file").isFile(), "system version kept");
        check(Firmware.archives(files) == 2, "two archives left, " + Firmware.archives(files));
        check(!new File(files, "firmware.part").exists(), "the work folder is gone");
    }
}
