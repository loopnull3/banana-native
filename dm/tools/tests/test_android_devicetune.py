"""The Samsung Galaxy Z Flip5 tuning (ZFLIP5.md; DeviceTune.java with android/app/src/jvmtest's DeviceTuneJvmTest): which phones and builds it applies to, its
defaults (Phone 1080p, Turnip, Keep GPU clock up, frame generation at 120 fps, RAM saver on 8 GB, the host switches), and that the launcher, Gradle and the switch tables are wired to it. The JVM part is skipped
without a JDK."""
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[3]
SRC = REPO / 'android/app/src/main/java/dev/nxnative/android'
TEST = REPO / 'android/app/src/jvmtest/java/dev/nxnative/android/DeviceTuneJvmTest.java'
GIB = 1 << 30
FLIP5 = int(7.3 * GIB)   # what Android reports on an 8 GB phone
PHONE12 = int(11 * GIB)


@unittest.skipUnless(shutil.which('javac') and shutil.which('java'), 'no JDK')
class Tune(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = Path(tempfile.mkdtemp(prefix='devicetune_'))
        subprocess.run(['javac', '-Xlint:all', '-Werror', '-encoding', 'UTF-8', '-d', str(cls.tmp / 'classes'), str(SRC / 'DeviceTune.java'), str(TEST)],
                       check=True, capture_output=True, text=True)

    @classmethod
    def tearDownClass(cls): shutil.rmtree(cls.tmp, ignore_errors=True)

    def java(self, *a):
        r = subprocess.run(['java', '-Dstdout.encoding=UTF-8', '-cp', str(self.tmp / 'classes'), 'dev.nxnative.android.DeviceTuneJvmTest', *map(str, a)],
                           capture_output=True, text=True, encoding='utf-8')
        self.assertEqual(r.returncode, 0, r.stderr)
        return r.stdout.rstrip('\n').split(' ', 1)[1]

    def test_models(self):
        for m in ('SM-F731N', 'SM-F731B', 'SM-F731U1', 'sm-f731w', 'SM-F7310', 'SCG23', 'SC-54D'):
            self.assertEqual(self.java('model', m), 'true', m)
        for m in ('SM-F721N', 'SM-F741N', 'SM-S918B', 'SM-F946B', 'Pixel 8', 'SCG22'):   # Flip4, Flip6, S23 Ultra, Fold5, others
            self.assertEqual(self.java('model', m), 'false', m)

    def test_on(self):
        self.assertEqual(self.java('on', 'zflip5', 'Pixel 8'), 'true')   # an APK built for it, on any phone
        self.assertEqual(self.java('on', '-', 'SM-F731N'), 'true')       # any build on a Z Flip5
        self.assertEqual(self.java('on', '-', 'SM-S918B'), 'false')

    def test_window(self):
        self.assertEqual(self.java('window', 'true', '1280x720'), '1920x1080')   # the panel's 1080 lines, whatever the built-in default
        self.assertEqual(self.java('window', 'false', '1280x720'), '1280x720')

    def test_ram_saver(self):
        self.assertEqual(self.java('ram', 'true', FLIP5), 'true')
        self.assertEqual(self.java('ram', 'true', PHONE12), 'false')   # 12 GB: the upstream default (off)
        self.assertEqual(self.java('ram', 'true', 0), 'false')         # unknown
        self.assertEqual(self.java('ram', 'false', FLIP5), 'false')

    def test_frame_generation(self):
        self.assertEqual(self.java('fg', 'true', 'true', 'false'), 'true')     # tuned, the player's Lossless.dll in the app
        self.assertEqual(self.java('fg', 'true', 'false', 'false'), 'false')   # no DLL: nothing to turn on
        self.assertEqual(self.java('fg', 'false', 'true', 'false'), 'false')   # upstream default
        self.assertEqual(self.java('fgtarget', 'true', '0'), '120')
        self.assertEqual(self.java('fgtarget', 'false', '0'), '0')

    def test_env(self):
        self.assertEqual(self.java('env', 'true', FLIP5), 'DM_VK_IMG_HOLD=1 DM_VK_IMG_UPDATE_MS=1000')   # the thermal cap keeps the host's default (severe)
        self.assertEqual(self.java('env', 'true', PHONE12), '-')
        self.assertEqual(self.java('env', 'false', FLIP5), '-')

    def test_driver(self):
        self.assertEqual(self.java('driver', 'true', '0:300', '1:100', '1:200', '0:400'), '2')   # the newest Mesa driver, not the newest driver
        self.assertEqual(self.java('driver', 'true', '0:300'), '-1')                           # only Qualcomm's: the system's
        self.assertEqual(self.java('driver', 'true'), '-1')
        self.assertEqual(self.java('driver', 'false', '1:100'), '-1')

    def test_note(self):
        n = self.java('note', 'true', 'zflip5', 'SM-F731N', FLIP5)
        self.assertTrue(n.startswith('[nxlaunch] device tune: Galaxy Z Flip5 (this build; model SM-F731N, MemTotal 7.3 GiB)'), n)
        self.assertIn('Game resolution default 1920x1080', n)
        self.assertIn('Keep GPU clock up default on, frame generation default on at 120 fps', n)
        self.assertIn('RAM saver default on (8 GB or less)', n)
        self.assertIn('host defaults DM_VK_IMG_HOLD=1 DM_VK_IMG_UPDATE_MS=1000', n)
        self.assertIn('host defaults none', self.java('note', 'true', 'zflip5', 'SM-F731N', PHONE12))
        self.assertEqual(self.java('note', 'false', '-', 'SM-S918B', PHONE12), 'null')


class Wiring(unittest.TestCase):
    def test_switches_are_known(self):
        """Every host switch the tuning passes is a row of docs/env_switches.tsv (the launcher's known switches, BuildConfig.NX_ENV_SWITCHES) and of the Advanced table"""
        env = (REPO / 'docs/env_switches.tsv').read_text(encoding='utf-8')
        adv = (REPO / 'docs/advanced_settings.tsv').read_text(encoding='utf-8')
        src = (SRC / 'DeviceTune.java').read_text(encoding='utf-8')
        for k in sorted(set(re.findall(r'"(DM_[A-Z0-9_]+)=', src))):
            self.assertIn('\n' + k + '\t', env, k)
            self.assertIn('\n' + k + '\t', adv, k)

    def test_host_reads_the_thermal_status(self):
        perf = (REPO / 'dm/gfx/vk_android/vka_perf.c').read_text(encoding='utf-8')
        self.assertIn('int dm_thermal_now(void) {', perf, 'the Android thermal state for hle_nvn.c thermal_capped')
        self.assertIn('VKA_ENV("DM_THERMAL_CAP_AT", 3)', perf)
        self.assertIn('int dm_thermal_capped(void) { return thermal_capped(); }', (REPO / 'dm/gfx/nvn/hle_nvn.c').read_text(encoding='utf-8'))
        fps = (REPO / 'dm/host/hle_fpslock.c').read_text(encoding='utf-8')
        self.assertIn('lim = limit_thermal(lim);', fps, 'the frame limiter of a game whose speed follows its frame rate')
        self.assertIn('return s ? s : limit_thermal(limit_raw());', fps)

    def test_launcher_uses_it(self):
        prefs = (SRC / 'Prefs.java').read_text(encoding='utf-8')
        self.assertIn('DeviceTune.on(BuildConfig.NX_DEVICE, android.os.Build.MODEL)', prefs)
        self.assertIn('DeviceTune.window(tuned(c), WINDOW_DEFAULT)', prefs)
        self.assertIn('ramSaverDefault(c)', prefs)
        self.assertIn('Recommend.bool(rec(c, titleId, Recommend.KEEP_GPU), tuned(c))', prefs, 'Keep GPU clock up: a recommendation, else the tuning')
        lsfg = (SRC / 'Lsfg.java').read_text(encoding='utf-8')
        self.assertIn('DeviceTune.frameGen(Prefs.tuned(c), privateCopy(c).isFile(), false)', lsfg)
        self.assertIn('DeviceTune.frameGenTarget(Prefs.tuned(c), 0)', lsfg)
        self.assertIn('DeviceTune.driver(true, mesa, at)', (SRC / 'GpuDriver.java').read_text(encoding='utf-8'))
        game = (SRC / 'GameActivity.java').read_text(encoding='utf-8')
        self.assertIn('env.addAll(DeviceTune.env(Prefs.tuned(this), Prefs.memTotal(this)));', game)
        self.assertLess(game.index('env.addAll(DeviceTune.env('), game.index('GpuDriver.env(this, id, env)'), 'first: every setting comes later and wins')
        self.assertIn('GameLoad.state(this, true);', game)
        self.assertIn('GameLoad.state(this, false);', game)

    def test_gradle(self):
        g = (REPO / 'android/app/build.gradle').read_text(encoding='utf-8')
        self.assertIn("buildConfigField 'String', 'NX_DEVICE'", g)
        self.assertIn("nxDevice in ['zflip5']", g)
        self.assertIn('\nnxDevice=zflip5\n', (REPO / 'android/app/gradle.properties').read_text(encoding='utf-8'))

    def test_game_mode_config(self):
        m = (REPO / 'android/app/src/main/AndroidManifest.xml').read_text(encoding='utf-8')
        self.assertIn('<meta-data android:name="android.game_mode_config" android:resource="@xml/game_mode_config" />', m)
        x = (REPO / 'android/app/src/main/res/xml/game_mode_config.xml').read_text(encoding='utf-8')
        self.assertIn('android:allowGameDownscaling="false"', x)
        self.assertIn('android:allowGameFpsOverride="false"', x)


if __name__ == '__main__':
    unittest.main()
