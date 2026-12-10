"""The Banana 3DS screen link's wire format (azahar/README.md, How it works): azahar/tests/WireJvmTest.java with the link's Wire.java and Link.java, which use
no Android classes. Messages of every size survive the trip in transfers of at most 16 KiB, each ends on a short packet, and a reader finds the next message
after one cut off. Skipped without a JDK."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[3]
LINK = REPO / 'azahar/overlay/src/android/screenlink/common/java/dev/nxnative/screenlink'
TEST = REPO / 'azahar/tests/WireJvmTest.java'


@unittest.skipUnless(shutil.which('javac') and shutil.which('java'), 'no JDK')
class Wire(unittest.TestCase):
    def test_wire(self):
        with tempfile.TemporaryDirectory(prefix='wire_') as tmp:
            subprocess.run(['javac', '-Xlint:all', '-Werror', '-encoding', 'UTF-8', '-d', tmp, str(LINK / 'Wire.java'), str(LINK / 'Link.java'), str(TEST)],
                           check=True, capture_output=True, text=True)
            r = subprocess.run(['java', '-cp', tmp, 'dev.nxnative.screenlink.WireJvmTest'], capture_output=True, text=True)
            self.assertEqual(r.returncode, 0, r.stderr)
            self.assertTrue(r.stdout.startswith('ok '), r.stdout)


if __name__ == '__main__':
    unittest.main()
