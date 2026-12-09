package dev.nxnative.android;

/**
 * DeviceTune on the JVM, driven by dm/tools/tests/test_android_devicetune.py. Commands, one per run:
 * <pre>
 * model &lt;Build.MODEL&gt;                          → "model &lt;true|false&gt;" (a Galaxy Z Flip5)
 * on &lt;nxDevice or -&gt; &lt;model&gt;                    → "on &lt;true|false&gt;"
 * window &lt;on&gt; &lt;built-in&gt;                       → "window &lt;size&gt;"
 * ram &lt;on&gt; &lt;MemTotal bytes&gt;                     → "ram &lt;RAM saver default&gt;"
 * fg &lt;on&gt; &lt;dll&gt; &lt;built-in&gt;                   → "fg &lt;frame generation default&gt;"
 * fgtarget &lt;on&gt; &lt;built-in&gt;                     → "fgtarget &lt;frame generation target default&gt;"
 * env &lt;on&gt; &lt;MemTotal bytes&gt;                     → "env &lt;lines, space-separated, or -&gt;"
 * driver &lt;on&gt; &lt;mesa:time&gt;...                    → "driver &lt;index or -1&gt;" (each installed driver as 1 or 0, a colon and its folder's time)
 * note &lt;on&gt; &lt;nxDevice or -&gt; &lt;model&gt; &lt;bytes&gt;     → "note &lt;the log line, or null&gt;"
 * </pre>
 */
public final class DeviceTuneJvmTest {
    private static String dev(String s) { return "-".equals(s) ? "" : s; }

    public static void main(String[] a) {
        switch (a[0]) {
            case "model": System.out.println("model " + DeviceTune.zflip5Model(a[1])); break;
            case "on": System.out.println("on " + DeviceTune.on(dev(a[1]), a[2])); break;
            case "window": System.out.println("window " + DeviceTune.window(Boolean.parseBoolean(a[1]), a[2])); break;
            case "ram": System.out.println("ram " + DeviceTune.ramSaver(Boolean.parseBoolean(a[1]), Long.parseLong(a[2]))); break;
            case "fg": System.out.println("fg " + DeviceTune.frameGen(Boolean.parseBoolean(a[1]), Boolean.parseBoolean(a[2]), Boolean.parseBoolean(a[3]))); break;
            case "fgtarget": System.out.println("fgtarget " + DeviceTune.frameGenTarget(Boolean.parseBoolean(a[1]), Integer.parseInt(a[2]))); break;
            case "env": {
                java.util.List<String> e = DeviceTune.env(Boolean.parseBoolean(a[1]), Long.parseLong(a[2]));
                System.out.println("env " + (e.isEmpty() ? "-" : String.join(" ", e)));
                break;
            }
            case "driver": {
                int n = a.length - 2;
                boolean[] mesa = new boolean[n]; long[] at = new long[n];
                for (int k = 0; k < n; k++) { String[] f = a[k + 2].split(":"); mesa[k] = "1".equals(f[0]); at[k] = Long.parseLong(f[1]); }
                System.out.println("driver " + DeviceTune.driver(Boolean.parseBoolean(a[1]), mesa, at));
                break;
            }
            case "note": System.out.println("note " + DeviceTune.note(Boolean.parseBoolean(a[1]), dev(a[2]), a[3], Long.parseLong(a[4]))); break;
            default: throw new IllegalArgumentException(a[0]);
        }
    }
}
