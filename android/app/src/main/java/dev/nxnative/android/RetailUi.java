package dev.nxnative.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Settings › Keys and firmware, and the encrypted NSPs they open. The player imports their own console's prod.keys and title.keys (SwitchKeys, kept in
 * files/keys) and its firmware (Firmware: the shared fonts and the system data the host mounts, kept in files/firmware); NSPs that need the keys (a base game,
 * its update, its DLC) become one .nup (RetailNsp → NupWriter) in a place the player picks, which is then added as any picked .nup. The app ships no keys and
 * no firmware and says nothing of where to get them.
 */
final class RetailUi {
    private RetailUi() {}

    static final int PICK_PROD = 80, PICK_TITLE = 81, PICK_FW_DIR = 82, PICK_FW_ZIP = 83, PICK_NSP = 84, SAVE_NUP = 85, PICK_MORE = 86;

    private static final long KEY_FILE_MAX = 4 << 20;

    static SwitchKeys keys(Context c) { return SwitchKeys.load(SwitchKeys.dir(c.getFilesDir())); }

    static boolean haveKeys(Context c) { SwitchKeys k = keys(c); return k != null && k.headerKey() != null; }

    /** The settings row's value: whether keys and firmware are imported */
    static String summary(Context c) {
        String v = Firmware.version(c.getFilesDir());
        return Tx.s(haveKeys(c) ? R.string.keys_state_yes : R.string.keys_state_no) + " · "
                + (v == null ? Tx.s(R.string.fw_state_no) : Tx.s(R.string.fw_state_yes, v.isEmpty() ? "?" : v));
    }

    // ---- The sheet ----

    static void sheet(MainActivity a) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        AlertDialog[] d = new AlertDialog[1];
        File files = a.getFilesDir();
        SwitchKeys k = keys(a);
        boolean prod = k != null && k.headerKey() != null;
        Ui.add(box, Ui.small(a, Tx.s(R.string.keys_intro)), 4);

        LinearLayout c = Ui.inner(a, R.color.bn_tint);
        c.addView(Ui.text(a, Tx.s(R.string.keys_card_title), 16, R.color.bn_text, 700));
        Ui.add(c, Ui.small(a, prod ? Tx.s(R.string.keys_prod_have, Math.max(0, k.highestRevision() + 1)) : Tx.s(R.string.keys_prod_none)), 4);
        Ui.add(c, Ui.small(a, Tx.s(R.string.keys_title_have, k == null ? 0 : k.titleKeys.size())), 2);
        Ui.add(c, Ui.button(a, Tx.s(R.string.keys_import_prod), Ui.Kind.PRIMARY, x -> { d[0].dismiss(); pick(a, PICK_PROD, false); }), 10);
        Ui.add(c, Ui.button(a, Tx.s(R.string.keys_import_title), Ui.Kind.SOFT, x -> { d[0].dismiss(); pick(a, PICK_TITLE, false); }), 8);
        if (k != null) Ui.add(c, Ui.button(a, Tx.s(R.string.keys_remove), Ui.Kind.QUIET, x -> {
            d[0].dismiss();
            Ui.confirmDanger(a, Tx.s(R.string.keys_remove), Tx.s(R.string.keys_remove_ask), Tx.s(R.string.common_remove), () -> {
                SwitchKeys.remove(SwitchKeys.dir(files));
                Toast.makeText(a, Tx.s(R.string.keys_removed), Toast.LENGTH_LONG).show();
                a.refreshSettings();
                sheet(a);
            });
        }), 8);
        Ui.add(box, c, 12);

        c = Ui.inner(a, R.color.bn_tint);
        c.addView(Ui.text(a, Tx.s(R.string.fw_card_title), 16, R.color.bn_text, 700));
        String v = Firmware.version(files);
        Ui.add(c, Ui.small(a, v == null ? Tx.s(R.string.fw_none) : Tx.s(R.string.fw_have, v.isEmpty() ? "?" : v, Firmware.archives(files))), 4);
        if (v != null && Firmware.fonts(files) != null) Ui.add(c, Ui.small(a, Tx.s(R.string.fw_fonts)), 2);
        if (!prod) Ui.add(c, Ui.small(a, Tx.s(R.string.keys_need_prod)), 4);
        Ui.add(c, Ui.button(a, Tx.s(R.string.fw_import_folder), Ui.Kind.PRIMARY, x -> {
            d[0].dismiss();
            if (!haveKeys(a)) { needKeys(a, null); return; }
            a.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK_FW_DIR);
        }), 10);
        Ui.add(c, Ui.button(a, Tx.s(R.string.fw_import_zip), Ui.Kind.SOFT, x -> {
            d[0].dismiss();
            if (!haveKeys(a)) { needKeys(a, null); return; }
            pick(a, PICK_FW_ZIP, false);
        }), 8);
        if (v != null) Ui.add(c, Ui.button(a, Tx.s(R.string.fw_remove), Ui.Kind.QUIET, x -> {
            d[0].dismiss();
            Ui.confirmDanger(a, Tx.s(R.string.fw_remove), Tx.s(R.string.fw_remove_ask), Tx.s(R.string.common_remove), () -> {
                Firmware.remove(files);
                Toast.makeText(a, Tx.s(R.string.fw_removed), Toast.LENGTH_LONG).show();
                a.refreshSettings();
                sheet(a);
            });
        }), 8);
        Ui.add(box, c, 12);

        c = Ui.inner(a, R.color.bn_tint);
        c.addView(Ui.text(a, Tx.s(R.string.nsp_card_title), 16, R.color.bn_text, 700));
        Ui.add(c, Ui.small(a, Tx.s(R.string.nsp_card_text)), 4);
        Ui.add(c, Ui.button(a, Tx.s(R.string.nsp_pick), Ui.Kind.PRIMARY, x -> {
            d[0].dismiss();
            if (!haveKeys(a)) { needKeys(a, null); return; }
            pick(a, PICK_NSP, true);
        }), 10);
        Ui.add(box, c, 12);
        d[0] = Ui.sheet(a, Tx.s(R.string.keys_and_firmware), box).setPositiveButton(Tx.s(R.string.common_done), null).show();
    }

    private static void pick(Activity a, int request, boolean many) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");   // key files, .zip and .nsp have no MIME type providers agree on
        if (many) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        a.startActivityForResult(i, request);
    }

    /** No prod.keys yet: says so, with a way to the sheet; then (when given) what was asked runs once they are imported, which is not tracked: the player starts it again */
    static void needKeys(MainActivity a, String detail) {
        AlertDialog.Builder b = new PadFocus.Builder(a).setTitle(Tx.s(R.string.keys_and_firmware)).setMessage(Tx.s(R.string.keys_need_prod) + (detail == null ? "" : "\n\n" + detail))
                .setPositiveButton(Tx.s(R.string.keys_import_prod), (x, w) -> pick(a, PICK_PROD, false))
                .setNegativeButton(Tx.s(R.string.common_cancel), null);
        b.show();
    }

    // ---- Results ----

    /** The picker results of this sheet (before MainActivity's own: a multiple pick has no getData) */
    static boolean activityResult(MainActivity a, int request, int result, Intent data) {
        if (request < PICK_PROD || request > PICK_MORE) return false;
        List<Uri> uris = new ArrayList<>();
        if (result == Activity.RESULT_OK && data != null) {
            if (data.getClipData() != null) for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
            else if (data.getData() != null) uris.add(data.getData());
        }
        if (uris.isEmpty()) {   // the picker was closed: a .nup that was being planned goes back to its plan
            if ((request == SAVE_NUP || request == PICK_MORE) && job != null) showPlan(a, job);
            return true;
        }
        switch (request) {
            case PICK_PROD: case PICK_TITLE: importKeys(a, uris.get(0), request == PICK_PROD); break;
            case PICK_FW_DIR: importFirmware(a, uris.get(0), true); break;
            case PICK_FW_ZIP: importFirmware(a, uris.get(0), false); break;
            case PICK_NSP: {
                List<Src> l = new ArrayList<>();
                for (Uri u : uris) l.add(new Src(u, null));
                decrypt(a, l);
                break;
            }
            case PICK_MORE: {
                Job j = job;
                if (j == null) break;
                for (Uri u : uris) {
                    boolean have = false;
                    for (Src s : j.srcs) have |= u.equals(s.uri);
                    if (!have) j.srcs.add(new Src(u, null));
                }
                planJob(a, j);
                break;
            }
            case SAVE_NUP: if (job != null) write(a, job, uris.get(0)); break;
            default: break;
        }
        return true;
    }

    private static String displayName(ContentResolver cr, Uri u) {
        try (Cursor c = cr.query(u, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getString(0);
        } catch (RuntimeException e) { /* a provider without the column: the URI's last part below */ }
        String s = u.getLastPathSegment();
        return s == null ? u.toString() : s.substring(s.lastIndexOf('/') + 1);
    }

    private static void importKeys(MainActivity a, Uri u, boolean prod) {
        ContentResolver cr = a.getContentResolver();
        File dir = SwitchKeys.dir(a.getFilesDir());
        new Thread(() -> {
            String err = null;
            SwitchKeys k = null;
            try (InputStream in = cr.openInputStream(u)) {
                if (in == null) throw new IOException("The file cannot be opened.");
                byte[] b = Streams.readUpTo(in, (int) KEY_FILE_MAX + 1);
                k = SwitchKeys.keep(dir, b, prod);
            } catch (IOException | RuntimeException e) {
                err = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            String fe = err;
            SwitchKeys fk = k;
            a.runOnUiThread(() -> {
                if (a.isDestroyed()) return;
                if (fe != null) { Ui.explain(a, Tx.s(R.string.keys_not_imported), fe, displayName(cr, u)).setPositiveButton(android.R.string.ok, null).show(); return; }
                Toast.makeText(a, prod ? Tx.s(R.string.keys_imported_prod, Math.max(0, fk.highestRevision() + 1)) : Tx.s(R.string.keys_imported_title, fk.titleKeys.size()), Toast.LENGTH_LONG).show();
                a.refreshSettings();
                sheet(a);
            });
        }, "nx-keys").start();
    }

    // ---- Firmware ----

    private static volatile boolean importing;

    private static void importFirmware(MainActivity a, Uri u, boolean tree) {
        SwitchKeys k = keys(a);
        if (k == null || k.headerKey() == null) { needKeys(a, null); return; }
        if (importing || writing) { a.error(Tx.s(R.string.nsp_busy)); return; }
        ContentResolver cr = a.getContentResolver();
        TextView t = Ui.small(a, Tx.s(R.string.fw_importing, 0));
        t.setTextSize(15);
        Firmware.Import[] imp = new Firmware.Import[1];
        boolean[] stopped = {false};
        AlertDialog d = Ui.sheet(a, Tx.s(R.string.fw_card_title), t).setNegativeButton(Tx.s(R.string.common_stop), (x, w) -> {
            stopped[0] = true;
            Firmware.Import i = imp[0];
            if (i != null) i.stop = true;
        }).setCancelable(false).show();
        a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        importing = true;
        File files = a.getFilesDir(), tmp = new File(a.getCacheDir(), "firmware-nca.tmp");
        android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        Runnable[] tick = new Runnable[1];
        tick[0] = () -> {
            Firmware.Import i = imp[0];
            if (i != null && d.isShowing()) t.setText(Tx.s(R.string.fw_importing, i.seen));
            if (importing) h.postDelayed(tick[0], 400);
        };
        h.post(tick[0]);
        new Thread(() -> {
            String err = null, version = null;
            Firmware.Import i = null;
            try {
                i = new Firmware.Import(files, k);
                imp[0] = i;
                if (stopped[0]) i.stop = true;
                if (tree) {
                    List<String[]> ncas = new ArrayList<>();
                    listNcas(cr, u, DocumentsContract.getTreeDocumentId(u), "", 0, ncas);
                    if (ncas.isEmpty()) throw new IOException(Tx.s(R.string.fw_no_ncas));
                    for (String[] n : ncas) i.nca(n[0], open(cr, DocumentsContract.buildDocumentUriUsingTree(u, n[1]), n[0]));
                } else {
                    try (InputStream in = cr.openInputStream(u)) {
                        if (in == null) throw new IOException("The file cannot be opened.");
                        if (i.zip(in, tmp) == 0) throw new IOException(Tx.s(R.string.fw_no_ncas));
                    }
                }
                i.finish();
                version = i.version;
                if (!i.notes.isEmpty()) android.util.Log.w("nxnative", "[RED] Firmware import: " + String.join("; ", i.notes));
            } catch (java.io.InterruptedIOException e) {
                err = "";
            } catch (Nsp.Refused e) {
                err = e.plain;
            } catch (IOException | RuntimeException e) {
                err = e.getMessage() == null ? e.toString() : e.getMessage();
            } finally {
                if (err != null && i != null) i.abandon();
                tmp.delete();
                importing = false;
            }
            String fe = err, fv = version;
            a.runOnUiThread(() -> {
                a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                if (a.isDestroyed()) return;
                d.dismiss();
                if (fe != null && fe.isEmpty()) { Toast.makeText(a, Tx.s(R.string.fw_stopped), Toast.LENGTH_LONG).show(); return; }
                if (fe != null) { Ui.explain(a, Tx.s(R.string.fw_not_imported), fe, null).setPositiveButton(android.R.string.ok, null).show(); return; }
                Toast.makeText(a, Tx.s(R.string.fw_imported, fv == null ? "?" : fv), Toast.LENGTH_LONG).show();
                a.refreshSettings();
                sheet(a);
            });
        }, "nx-firmware").start();
    }

    /** The NCAs of a picked folder and its subfolders (to depth 3): a file *.nca, or a folder *.nca holding one part "00" (the split form); {name, document ID} */
    private static void listNcas(ContentResolver cr, Uri tree, String doc, String rel, int depth, List<String[]> out) throws IOException {
        Uri kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, doc);
        String[] cols = {DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE};
        List<String[]> dirs = new ArrayList<>();
        try (Cursor c = cr.query(kids, cols, null, null, null)) {
            if (c == null) throw new IOException("The folder cannot be listed.");
            while (c.moveToNext()) {
                String id = c.getString(0), name = c.getString(1), mime = c.getString(2);
                if (id == null || name == null) continue;
                boolean dir = DocumentsContract.Document.MIME_TYPE_DIR.equals(mime);
                boolean nca = name.toLowerCase(Locale.ROOT).endsWith(".nca");
                if (!dir && nca) out.add(new String[] {rel + name, id});
                else if (dir && nca) {
                    try (Cursor p = cr.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), cols, null, null, null)) {
                        String part = null;
                        int parts = 0;
                        while (p != null && p.moveToNext()) {
                            parts++;
                            if ("00".equals(p.getString(1))) part = p.getString(0);
                        }
                        if (part != null && parts == 1) out.add(new String[] {rel + name, part});
                    }
                } else if (dir && depth < 3) dirs.add(new String[] {id, name});
            }
        }
        for (String[] dd : dirs) listNcas(cr, tree, dd[0], rel + dd[1] + "/", depth + 1, out);
    }

    /** A document opened for positioned reads (a local file's descriptor); a stream a provider makes (a cloud file) is refused: it would be read whole many times */
    private static Nup.Source open(ContentResolver cr, Uri u, String name) throws IOException {
        ParcelFileDescriptor pfd = cr.openFileDescriptor(u, "r");
        if (pfd == null) throw new IOException(name + ": the file cannot be opened.");
        long size = pfd.getStatSize();
        if (size < 0) { pfd.close(); throw new IOException(Tx.s(R.string.nsp_streamed, name)); }
        FileInputStream in = new FileInputStream(pfd.getFileDescriptor());
        FileChannel ch = in.getChannel();
        return new Nup.Source(ch, size, u.toString(), () -> { try { in.close(); } finally { pfd.close(); } });
    }

    // ---- Encrypted NSPs → a .nup ----

    /** An NSP to read: a picked document, or a file (Add game: by its path or a picked file's stand-in path, Nup.source) */
    static final class Src {
        final Uri uri;
        final File file;
        Src(Uri uri, File file) { this.uri = uri; this.file = file; }
    }

    /** One .nup being made: its NSPs (kept open from the plan to the write), the plan, its packages and their layout */
    private static final class Job {
        final List<Src> srcs = new ArrayList<>();
        List<RetailNsp.Input> ins = new ArrayList<>();
        RetailNsp.Plan plan;
        NupWriter.Layout layout;
        String fileName, id;
        Profile profile;
        boolean supported;

        void close() {
            for (RetailNsp.Input i : ins) try { i.close(); } catch (IOException e) { /* closed */ }
            ins = new ArrayList<>();
        }
    }

    private static Job job;
    private static volatile boolean writing;

    private static void drop(Job j) {
        j.close();
        if (job == j) job = null;
    }

    /** Add game's encrypted NSP: that NSP and the other NSPs in its folder (its update and DLC, when they are there; other games' are left out by the plan) */
    static void decryptPicked(MainActivity a, File nsp) {
        List<Src> l = new ArrayList<>();
        l.add(new Src(null, nsp));
        List<File> sib = Nup.picked(nsp) && Nup.opener != null ? Nup.opener.siblings(nsp) : null;
        if (sib == null && !Nup.picked(nsp) && nsp.getParentFile() != null) {
            File[] f = nsp.getParentFile().listFiles((d, n) -> n.toLowerCase(Locale.ROOT).endsWith(".nsp"));
            if (f != null) { java.util.Arrays.sort(f); sib = java.util.Arrays.asList(f); }
        }
        if (sib != null) for (File f : sib) {
            if (l.size() >= 64) break;
            if (!f.equals(nsp) && f.getName().toLowerCase(Locale.ROOT).endsWith(".nsp")) l.add(new Src(null, f));
        }
        decrypt(a, l);
    }

    static void decrypt(MainActivity a, List<Src> srcs) {
        if (writing || importing) { a.error(Tx.s(R.string.nsp_busy)); return; }
        if (!haveKeys(a)) { needKeys(a, null); return; }
        if (job != null) drop(job);
        Job j = new Job();
        j.srcs.addAll(srcs);
        job = j;
        planJob(a, j);
    }

    private static boolean supported(Profile p, RetailNsp.Version v) {
        if (p == null || v.buildId == null) return false;
        for (Map<String, String> m : p.buildMap().values()) {
            String b = m.get("main");
            if (b != null && !b.isEmpty() && v.buildId.startsWith(b)) return true;
        }
        return false;
    }

    private static void planJob(MainActivity a, Job j) {
        SwitchKeys k = keys(a);
        if (k == null || k.headerKey() == null) { drop(j); needKeys(a, null); return; }
        AlertDialog wait = new PadFocus.Builder(a).setMessage(Tx.s(R.string.nsp_reading)).setCancelable(false).show();
        ContentResolver cr = a.getContentResolver();
        String lang = a.getResources().getConfiguration().getLocales().get(0).toLanguageTag();
        new Thread(() -> {
            String err = null, detail = null;
            try {
                j.close();
                for (Src s : j.srcs) {
                    Nup.Source src = s.uri != null ? open(cr, s.uri, displayName(cr, s.uri)) : Nup.source(s.file);
                    try {
                        j.ins.add(new RetailNsp.Input(s.uri != null ? displayName(cr, s.uri) : s.file.getName(), src));
                    } catch (IOException | RuntimeException e) {
                        src.close();
                        throw e;
                    }
                }
                RetailNsp.Plan p = RetailNsp.plan(j.ins, k);
                j.id = String.format(Locale.ROOT, "%016X", p.appId);
                j.profile = Profile.of(j.id);
                RetailNsp.choose(p, v -> supported(j.profile, v));
                List<NupWriter.Pkg> pkgs = RetailNsp.packages(p, lang);
                j.layout = NupWriter.plan(pkgs);
                j.plan = p;
                j.supported = supported(j.profile, p.chosen);
                j.fileName = RetailNsp.fileName(p.title, p);
                android.util.Log.i("nxnative", "Encrypted NSPs: " + j.id + " " + p.chosen + " (" + p.chosen.buildId + "), " + p.addons.size() + " DLC, " + j.layout.size + " bytes"
                        + (p.notes.isEmpty() ? "" : "; left out: " + String.join("; ", p.notes)));
            } catch (Nsp.Refused e) {
                err = e.plain;
                detail = e.getMessage();
            } catch (IOException | RuntimeException e) {
                err = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            String fe = err, fd = detail;
            a.runOnUiThread(() -> {
                if (a.isDestroyed()) { drop(j); return; }
                wait.dismiss();
                if (fe != null) {
                    drop(j);
                    android.util.Log.w("nxnative", "[RED] Encrypted NSPs: " + fe + (fd == null ? "" : " (" + fd + ")"));
                    Ui.explain(a, Tx.s(R.string.nsp_not_read), fe, fd).setPositiveButton(android.R.string.ok, null).show();
                    return;
                }
                showPlan(a, j);
            });
        }, "nx-retail-plan").start();
    }

    private static void showPlan(MainActivity a, Job j) {
        RetailNsp.Plan p = j.plan;
        if (p == null) { drop(j); return; }
        StringBuilder m = new StringBuilder(j.id);
        String ver = (p.displayVersion != null && !p.displayVersion.isEmpty() ? p.displayVersion + " " : "") + "(v" + p.chosen.version + ")";
        m.append('\n').append(Tx.s(R.string.nsp_plan_version, ver));
        if (!p.addons.isEmpty()) m.append('\n').append(Tx.s(R.string.nsp_plan_dlc, p.addons.size()));
        m.append('\n').append(Tx.s(R.string.nsp_plan_size, StorageScan.bytes(j.layout.size)));
        if (j.profile == null) m.append("\n\n").append(Profile.missing(j.id, p.title));
        else if (!j.supported) m.append("\n\n").append(Tx.s(R.string.nsp_plan_other_build, j.profile.name));
        if (!p.notes.isEmpty()) m.append("\n\n").append(Tx.s(R.string.nsp_plan_left_out)).append('\n').append(String.join("\n", p.notes));
        new PadFocus.Builder(a).setTitle(p.title != null && !p.title.isEmpty() ? p.title : j.id).setMessage(m)
                .setPositiveButton(Tx.s(R.string.nsp_save), (x, w) -> {
                    Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream")
                            .putExtra(Intent.EXTRA_TITLE, j.fileName)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                    a.startActivityForResult(i, SAVE_NUP);
                })
                .setNeutralButton(Tx.s(R.string.nsp_add_more), (x, w) -> pick(a, PICK_MORE, true))
                .setNegativeButton(Tx.s(R.string.common_cancel), (x, w) -> drop(j))
                .setCancelable(false).show();
    }

    private static void write(MainActivity a, Job j, Uri out) {
        if (writing || importing) { a.error(Tx.s(R.string.nsp_busy)); return; }
        writing = true;
        ContentResolver cr = a.getContentResolver();
        TextView t = Ui.small(a, Tx.s(R.string.nsp_writing, 0) + "\n" + Tx.s(R.string.nsp_keep_open));
        t.setTextSize(15);
        boolean[] stopped = {false};
        Thread[] th = new Thread[1];
        AlertDialog d = Ui.sheet(a, j.plan.title != null ? j.plan.title : j.id, t).setNegativeButton(Tx.s(R.string.common_stop), (x, w) -> {
            stopped[0] = true;
            if (th[0] != null) th[0].interrupt();
        }).setCancelable(false).show();
        a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        th[0] = new Thread(() -> {
            String err = null;
            int[] shown = {-1};
            try (ParcelFileDescriptor pfd = cr.openFileDescriptor(out, "rw")) {
                if (pfd == null) throw new IOException("The new file cannot be opened.");
                try (FileOutputStream fo = new FileOutputStream(pfd.getFileDescriptor())) {
                    NupWriter.write(fo.getChannel(), j.layout, (done, total) -> {
                        int pc = (int) (total <= 0 ? 100 : Math.min(100, done * 100 / total));
                        if (pc == shown[0]) return;
                        shown[0] = pc;
                        a.runOnUiThread(() -> t.setText(Tx.s(R.string.nsp_writing, pc) + "\n" + Tx.s(R.string.nsp_keep_open)));
                    });
                }
            } catch (Nsp.Refused e) {
                err = e.plain + "\n\n" + e.getMessage();
            } catch (IOException | RuntimeException e) {
                err = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            if (stopped[0] && err == null) err = "";   // stopped after the last byte: still removed, as asked
            if (err != null) try { DocumentsContract.deleteDocument(cr, out); } catch (Exception e) { android.util.Log.w("nxnative", "Encrypted NSPs: the unfinished .nup is not removed: " + e); }
            drop(j);
            writing = false;
            String fe = stopped[0] ? "" : err;
            a.runOnUiThread(() -> {
                a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                if (a.isDestroyed()) return;
                d.dismiss();
                if (fe != null && fe.isEmpty()) { Toast.makeText(a, Tx.s(R.string.nsp_stopped), Toast.LENGTH_LONG).show(); return; }
                if (fe != null) {
                    android.util.Log.w("nxnative", "[RED] Encrypted NSPs: the .nup was not written: " + fe);
                    Ui.explain(a, Tx.s(R.string.nsp_not_written), fe, null).setPositiveButton(android.R.string.ok, null).show();
                    return;
                }
                Toast.makeText(a, Tx.s(R.string.nsp_done, j.fileName), Toast.LENGTH_LONG).show();
                a.addWritten(out);
            });
        }, "nx-retail-write");
        th[0].start();
    }
}
