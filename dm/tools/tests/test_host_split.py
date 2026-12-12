"""android/host/host_split.py: which host sources read the game profile. A source that reads none is compiled once for every game (nxhost_common), so a source that
does read it must never be called shared: through a header at any depth, through an include cycle, or through an include the script cannot follow."""
import pathlib
import re
import subprocess
import sys
import tempfile
import unittest

REPO = pathlib.Path(__file__).resolve().parents[3]
SPLIT = REPO / 'android/host/host_split.py'


class HostSplit(unittest.TestCase):
    def split(self, files):
        with tempfile.TemporaryDirectory() as d:
            d = pathlib.Path(d)
            for name, text in files.items():
                (d / name).parent.mkdir(parents=True, exist_ok=True)
                (d / name).write_text(text)
            srcs = [str(d / n) for n in files if n.endswith('.c')]
            subprocess.run([sys.executable, str(SPLIT), str(d / 'out.cmake'), '--include', str(d), '--sources', *srcs], check=True, capture_output=True)
            out = (d / 'out.cmake').read_text()
            names = lambda var: [pathlib.Path(p).name for p in re.findall(r'"([^"]+)"', re.search(rf'set\({var} ([^)]*)\)', out).group(1))]
            return set(names('HOST_COMMON')), set(names('HOST_PER_GAME')), set(names('HOST_SPLIT_READ'))

    def test_split(self):
        common, per_game, read = self.split({
            'plain.c': '#include "dm.h"\n#include <stdio.h>\nint f(void) { return 1; }\n',
            'direct.c': '#include "dm.h"\nconst char *g(void) { return DM_GAME_ID; }\n',
            'deep.c': '#include "inc/a.h"\n',                      # a.h -> b.h, which names a profile macro
            'inc/a.h': '#pragma once\n#include "b.h"\n',
            'inc/b.h': '#pragma once\n#if DM_GAME_FPS_TARGET\n#endif\n',
            'cycle1.c': '#include "c1.h"\n',                        # c1.h <-> c2.h, and c2.h names the macro
            'cycle2.c': '#include "c2.h"\n',
            'c1.h': '#pragma once\n#include "c2.h"\n',
            'c2.h': '#pragma once\n#include "c1.h"\nint x = DM_GAME_NMOD;\n',
            'missing.c': '#include "generated.h"\n',               # a quoted include found nowhere: maybe a per-game generated header
            'macro.c': '#define H "dm.h"\n#include H\n',             # an include the script cannot follow
            'seed.c': '#include "vk_prewarm_seed.h"\n',
            'multi.c': 'int p(void) { return dm_game_cur()->program; }\n',
            'angle.c': '#include <inc/a.h>\n',                     # found through the include directory
            'dm.h': '#pragma once\n#include "game_profile.h"\n',  # the profile itself is what varies: not a reason
        })
        self.assertEqual(common, {'plain.c'})
        self.assertEqual(per_game, {'direct.c', 'deep.c', 'cycle1.c', 'cycle2.c', 'missing.c', 'macro.c', 'seed.c', 'multi.c', 'angle.c'})
        self.assertTrue({'plain.c', 'dm.h', 'a.h', 'b.h', 'c1.h', 'c2.h'} <= read)   # CMake configures again when one of these changes

    def test_repository_split(self):
        """The real sources: the replay's own header and most of the host are shared, and the files that name profile macros are not"""
        H, G, TP = REPO / 'dm/host', REPO / 'dm/gfx', REPO / 'dm/third_party'
        srcs = [p for p in H.glob('*.c') if p.name != 'hle_movie_avc.c'] + [H / 'plat/plat_android.c'] + sorted(G.glob('*.c')) + sorted(G.glob('nvn/*.c')) + sorted(G.glob('vk_android/*.c'))
        with tempfile.TemporaryDirectory() as d:
            out = pathlib.Path(d) / 'out.cmake'
            subprocess.run([sys.executable, str(SPLIT), str(out), '--include', str(G / 'nvn/include'), str(TP / 'vulkan-headers/include'), str(H), '--sources', *map(str, srcs)],
                           check=True, capture_output=True)
            text = out.read_text()
        per_game = set(re.findall(r'/([^/"]+\.c)"', re.search(r'set\(HOST_PER_GAME ([^)]*)\)', text).group(1)))
        common = set(re.findall(r'/([^/"]+\.c)"', re.search(r'set\(HOST_COMMON ([^)]*)\)', text).group(1)))
        for f in ('main.c', 'hle_svc.c', 'vka_pso.c', 'vka_draw.c'):
            self.assertIn(f, per_game)
        self.assertIn('crash.c', common)
        self.assertGreater(len(common), len(per_game))


if __name__ == '__main__':
    unittest.main()
