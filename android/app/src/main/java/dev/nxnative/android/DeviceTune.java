package dev.nxnative.android;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Defaults for the Samsung Galaxy Z Flip5, the phone this fork is tuned for (ZFLIP5.md), chosen for the highest frame rate at the panel's full resolution. What sets
 * it apart from the phones the project measures on (Snapdragon 8 Elite class, 12-16 GB): a Snapdragon 8 Gen 2 for Galaxy (Adreno 740 at 719 MHz, about half the GPU of
 * an Adreno 840), 8 GB of RAM (Android reports about 7.3 GiB, below the 12 GB the README asks for), a 6.7" 2640x1080 120 Hz panel, and a flip phone's small body,
 * which reaches its skin temperature limit within minutes of a heavy game.
 *
 * On in an APK built with -PnxDevice=zflip5 (this fork's default, gradle.properties: BuildConfig.NX_DEVICE) on any phone, and in any build on a Z Flip5 itself
 * (Build.MODEL SM-F731*, or the Japanese carriers' SCG23 and SC-54D). Every value here is a default under the player's own choices, in the launcher's order: a game's
 * own setting, then a recommendation for this phone (game.tsv recommend rows), then Settings, then these, then the built-in defaults; and the host switches it passes
 * come before every other line, so the launcher's settings, env.txt and a game's Extra environment win over them. What it sets:
 * <ul>
 * <li>Game resolution: Phone 1080p (WINDOW) when neither the game nor Settings has a choice and the game's profile has no android_window of its own (Prefs.window,
 *     Prefs.defaultWindow): the panel's own 1080 lines, the sharpest picture it can show (a larger window only renders pixels the panel cannot show). A game with
 *     dynamic resolution (Prefs.DRS, 40-100 % by default) steps below it only while a frame is too heavy. A game with Resolution presets keeps its own default preset
 *     (Prefs.resolutionChoice).</li>
 * <li>Keep GPU clock up (Game settings › Speed, DM_VK_ADPF_SPAN_ANY=1): on for a game the player did not set and no recommendation covers (Prefs.keepGpuUp). With
 *     Turnip on the Adreno 740 (a host-DCVS kernel) it is the KGSL floor at the highest clock, so the GPU does not idle down in a menu and stay low after it
 *     (docs/reference/frame-rate.md "The GPU stays at a low clock after a menu"); the cost is heat.</li>
 * <li>Frame generation (Settings › Frame generation): on, with the target the panel's 120 fps (LSFG_TARGET; the multiplier follows it), once the player's
 *     Lossless.dll is in the app (Lsfg.privateCopy); without it nothing changes. Generated frames between the game's: a 30 or 60 fps game shown at up to 120.</li>
 * <li>GPU driver: the newest installed Mesa driver (Turnip) while Settings › GPU driver was never set (GpuDriver.selected); picking System there keeps System.</li>
 * <li>RAM saver: on for a game the player did not set (Prefs.ramSaver) on a phone of 8 GB or less (SMALL_RAM): texture pools in a file on storage instead of
 *     compressed RAM, so Android's low memory killer does not end the game. A game Android still ends for memory goes to Strong for its next start
 *     (Prefs.ramSaverAuto: one level a low-memory end, on every phone).</li>
 * <li>Host switches (env), on 8 GB or less: DM_VK_IMG_HOLD=1 (the texture cache's limit does not rise while memory is short) and DM_VK_IMG_UPDATE_MS=1000 (the
 *     limit measured every second, not every 60 frames). The thermal cap (vka_perf.c dm_thermal_now, hle_nvn.c thermal_capped) keeps the host's default, 30 fps
 *     from the severe status only (DM_THERMAL_CAP_AT=3), so the frame rate stays up as long as the system lets it.</li>
 * </ul>
 * Pure (no Android classes): Prefs and GameActivity hand it the build's device, the model and MemTotal. DeviceTuneJvmTest, dm/tools/tests/test_android_devicetune.py
 */
final class DeviceTune {
    private DeviceTune() {}

    /** -PnxDevice=zflip5 (BuildConfig.NX_DEVICE) */
    static final String ZFLIP5 = "zflip5";
    /** The Game resolution default (one of Prefs.WINDOWS): Phone 1080p, the panel's 1080 lines */
    static final String WINDOW = "1920x1080";
    /** A phone of 8 GB: MemTotal at most this (an 8 GB phone reports about 7.3-7.6 GiB, a 12 GB one 10.5-11.5) */
    static final long SMALL_RAM = 9L << 30;
    /** Frame generation's target with the tuning, fps (Lsfg.target: clamped to what the panel offers, 60 / 90 / 120) */
    static final int LSFG_TARGET = 120;
    /** How often the texture cache's limit is measured on 8 GB, ms (DM_VK_IMG_UPDATE_MS; off by default: every 60 frames, seconds at a low frame rate) */
    static final int IMG_UPDATE_MS = 1000;

    /** A Galaxy Z Flip5's Build.MODEL: SM-F731 and a region letter (B, N, U, U1, W, 0...), SCG23 (au) or SC-54D (docomo) */
    static boolean zflip5Model(String model) {
        if (model == null) return false;
        String m = model.trim().toUpperCase(Locale.ROOT);
        return m.startsWith("SM-F731") || m.equals("SCG23") || m.equals("SC-54D");
    }

    /** Whether the tuning applies: an APK built for the Z Flip5 (nxDevice "zflip5") or a Z Flip5 itself (model) */
    static boolean on(String nxDevice, String model) { return ZFLIP5.equals(nxDevice) || zflip5Model(model); }

    /** A phone of 8 GB or less: MemTotal in bytes (ActivityManager.MemoryInfo.totalMem), 0 when unknown (not small) */
    static boolean smallRam(long memTotal) { return memTotal > 0 && memTotal <= SMALL_RAM; }

    /** The Game resolution default when neither the game nor Settings has one: WINDOW with the tuning, else the built-in one */
    static String window(boolean on, String builtIn) { return on ? WINDOW : builtIn; }

    /** RAM saver's default for a game the player did not set */
    static boolean ramSaver(boolean on, long memTotal) { return on && smallRam(memTotal); }

    /** Frame generation's default where the player chose nothing: on with the tuning once the Lossless.dll is in the app (dll), else the built-in one (off) */
    static boolean frameGen(boolean on, boolean dll, boolean builtIn) { return on && dll || builtIn; }

    /** Frame generation's target default (0 = the multiplier instead): LSFG_TARGET with the tuning */
    static int frameGenTarget(boolean on, int builtIn) { return on ? LSFG_TARGET : builtIn; }

    /** The host switches, before every other line of the start (later lines win) */
    static List<String> env(boolean on, long memTotal) {
        if (!on) return Collections.emptyList();
        List<String> out = new ArrayList<>();
        if (smallRam(memTotal)) { out.add("DM_VK_IMG_HOLD=1"); out.add("DM_VK_IMG_UPDATE_MS=" + IMG_UPDATE_MS); }
        return out;
    }

    /**
     * The driver Settings › GPU driver falls back to while it was never set: the newest installed Mesa driver (Turnip), by when it was installed; -1 for none (the
     * system's). mesa[i] is GpuDriver.isMesa of the i-th installed driver, installed[i] its folder's time
     */
    static int driver(boolean on, boolean[] mesa, long[] installed) {
        if (!on) return -1;
        int best = -1;
        for (int i = 0; i < mesa.length; i++) if (mesa[i] && (best < 0 || installed[i] > installed[best])) best = i;
        return best;
    }

    /** The log's line at a start: what the tuning set, null when it is off */
    static String note(boolean on, String nxDevice, String model, long memTotal) {
        if (!on) return null;
        List<String> env = env(true, memTotal);
        return String.format(Locale.ROOT, "[nxlaunch] device tune: Galaxy Z Flip5 (%s; model %s, MemTotal %.1f GiB): Game resolution default %s, GPU driver default Turnip when installed, "
                        + "Keep GPU clock up default on, frame generation default on at %d fps when Lossless.dll is in the app, RAM saver default %s, host defaults %s "
                        + "(each a default: the game's settings, a recommendation, Settings and env.txt win)",
                ZFLIP5.equals(nxDevice) ? "this build" : "this phone", model == null ? "?" : model, memTotal / (double) (1L << 30), WINDOW, LSFG_TARGET,
                ramSaver(true, memTotal) ? "on (8 GB or less)" : "off", env.isEmpty() ? "none" : String.join(" ", env));
    }
}
