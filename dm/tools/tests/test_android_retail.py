"""Encrypted (retail) NSPs and firmware read with the player's own keys (android/README.md "Keys and firmware"): the launcher's SwitchKeys, RetailNsp, NupWriter and
Firmware on the JVM (android/app/src/jvmtest RetailJvmTest). The fixtures are written here, with the cryptography module, from made-up keys (none is a console's):
a base game, its update (an AES-CTR-EX section with a BKTR patch over the base), a DLC in two versions with a ticket, another game's NSP, an update without its
ticket, and a firmware folder and .zip. This writer follows the formats as documented (switchbrew, Atmosphère's fssystem), not the Java reader, so the two check
each other. The JVM test decrypts them into .nup files and a firmware folder; this side then reads each .nup with dm/tools/nup.py (every file's SHA-256 checked) and
compares every file with the plaintext it was made from. Skipped without a JDK or the cryptography module."""
import hashlib
import os
import random
import shutil
import struct
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

REPO = Path(__file__).resolve().parents[3]
SRC = REPO / 'android/app/src/main/java/dev/nxnative/android'
TEST = REPO / 'android/app/src/jvmtest/java/dev/nxnative/android/RetailJvmTest.java'
sys.path.insert(0, str(REPO / 'dm/tools'))

try:
    from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes
except ImportError:
    Cipher = None

APP = 0x0100ABCD00010000
OTHER = 0x0100DCBA00020000
DLC = APP + 0x1001


def ecb(key, data, enc=False):
    c = Cipher(algorithms.AES(key), modes.ECB())
    x = c.encryptor() if enc else c.decryptor()
    return x.update(data) + x.finalize()


def ctr(key, iv, data):
    x = Cipher(algorithms.AES(key), modes.CTR(iv)).encryptor()
    return x.update(data) + x.finalize()


def xts(key32, data, sector):
    """Nintendo's AES-128-XTS: 0x200-byte sectors, the sector number big-endian as the tweak"""
    out = b''
    for i in range(0, len(data), 0x200):
        x = Cipher(algorithms.AES(key32), modes.XTS((sector + i // 0x200).to_bytes(16, 'big'))).encryptor()
        out += x.update(data[i:i + 0x200]) + x.finalize()
    return out


def kek(src, master, kek_seed, key_seed):
    return ecb(ecb(ecb(master, kek_seed), src), key_seed)


def pad(b, n): return b + b'\0' * (-len(b) % n)


def upper(gen, secure): return struct.pack('>II', secure, gen)   # FS header 0x140: generation, secure value (u32 LE each), read as one u64 big-endian


def ctr_crypt(key, up, at, data):
    assert at % 16 == 0
    return ctr(key, up + (at >> 4).to_bytes(8, 'big'), data)


def pfs0(files):
    names = b''.join(n.encode() + b'\0' for n, _ in files)
    st = pad(names, 0x20) if names else b'\0' * 0x20
    out = struct.pack('<4sIII', b'PFS0', len(files), len(st), 0)
    off = noff = 0
    for n, d in files:
        out += struct.pack('<QQII', off, len(d), noff, 0)
        off += len(d); noff += len(n.encode()) + 1
    return out + st + b''.join(d for _, d in files)


def romfs(tree):
    """A RomFS image (header, file data from 0x200, then the tables) of {name: bytes or dict}"""
    dirs, files = [], []   # dirs: [name, parent idx, children names]; files: [name, parent idx, data]
    def add(d, name, parent):
        me = len(dirs); dirs.append([name, parent, []])
        for k in sorted(d, key=lambda s: s.encode()):
            if isinstance(d[k], dict): dirs[me][2].append(('d', add(d[k], k, me)))
            else: files.append([k, me, d[k]]); dirs[me][2].append(('f', len(files) - 1))
        return me
    add(tree, '', 0)
    data, foff = b'', []
    for f in files:
        data = pad(data, 16); foff.append(len(data)); data += f[2]
    def ent_len(name, base): return base + len(pad(name.encode(), 4))
    doff, o = [], 0
    for d in dirs: doff.append(o); o += ent_len(d[0], 0x18)
    fo, o = [], 0
    for f in files: fo.append(o); o += ent_len(f[0], 0x20)
    NIL = 0xFFFFFFFF
    dt = b''
    for i, d in enumerate(dirs):
        kids_d = [c for t, c in d[2] if t == 'd']; kids_f = [c for t, c in d[2] if t == 'f']
        sib = NIL
        if i:
            par = dirs[d[1]]; ds = [c for t, c in par[2] if t == 'd']; j = ds.index(i)
            sib = doff[ds[j + 1]] if j + 1 < len(ds) else NIL
        dt += struct.pack('<IIIIII', doff[d[1]], sib, doff[kids_d[0]] if kids_d else NIL, fo[kids_f[0]] if kids_f else NIL, NIL, len(d[0].encode())) + pad(d[0].encode(), 4)
    ft = b''
    for i, f in enumerate(files):
        par = dirs[f[1]]; fs = [c for t, c in par[2] if t == 'f']; j = fs.index(i)
        sib = fo[fs[j + 1]] if j + 1 < len(fs) else NIL
        ft += struct.pack('<IIQQII', doff[f[1]], sib, foff[i], len(f[2]), NIL, len(f[0].encode())) + pad(f[0].encode(), 4)
    data_off = 0x200
    tables = (data_off + len(data) + 3) & ~3
    dh = struct.pack('<I', NIL); fh = struct.pack('<I', NIL)
    o_dh = tables; o_dt = o_dh + len(dh); o_fh = o_dt + len(dt); o_ft = o_fh + len(fh)
    hdr = struct.pack('<QQQQQQQQQQ', 0x50, o_dh, len(dh), o_dt, len(dt), o_fh, len(fh), o_ft, len(ft), data_off)
    img = pad(hdr, 0x200) + data
    return pad(img, 4) + dh + dt + fh + ft


def ivfc(data_size):
    hd = bytearray(0xF8)
    struct.pack_into('<4sIII', hd, 0, b'IVFC', 0x20000, 0x20, 7)
    for i in range(5): struct.pack_into('<QQII', hd, 0x10 + 24 * i, 0x200 * i, 0x200, 9, 0)
    struct.pack_into('<QQII', hd, 0x10 + 24 * 5, 0x4000, data_size, 14, 0)
    return bytes(hd)


def sha_layers(pfs_size):
    hd = bytearray(0xF8)
    struct.pack_into('<II', hd, 0x20, 0x1000, 2)
    struct.pack_into('<QQQQ', hd, 0x28, 0, 0x200, 0x200, pfs_size)
    return bytes(hd)


def fs_header(fs_type, hash_type, enc, hash_data, gen, secure, patch=b''):
    fh = bytearray(0x200)
    struct.pack_into('<HBBB', fh, 0, 2, fs_type, hash_type, enc)
    fh[8:8 + len(hash_data)] = hash_data
    fh[0x100:0x100 + len(patch)] = patch
    struct.pack_into('<II', fh, 0x140, gen, secure)
    return bytes(fh)


class Sec:
    """A section: its plaintext and how it is encrypted at its NCA offset"""
    def __init__(self, fs_type, plain, hash_data, enc=3, gen=0, secure=0, build=None):
        self.fs_type, self.plain, self.hash_data, self.enc, self.gen, self.secure, self.build = fs_type, plain, hash_data, enc, gen, secure, build

    def make(self, at, key):
        if self.build: return self.build(at, key)
        fh = fs_header(self.fs_type, 3 if self.fs_type == 0 else 2, self.enc, self.hash_data, self.gen, self.secure)
        body = pad(self.plain, 0x200)
        return fh, body if self.enc == 1 else ctr_crypt(key, upper(self.gen, self.secure), at, body)


def exefs_sec(files, **kw):
    p = pfs0(files)
    return Sec(1, b'\0' * 0x200 + p, sha_layers(len(p)), **kw)


def romfs_sec(tree, **kw):
    r = romfs(tree)
    return Sec(0, b'\0' * 0x4000 + r, ivfc(len(r)), **kw)


def nca(K, ctype, pid, secs, keygen, kaek=0, rights=None, title_key=None):
    key = title_key if rights else bytes(random.getrandbits(8) for _ in range(16))
    at, parts, fhs, table = 0xC00, [], [], []
    for s in secs:
        fh, raw = s.make(at, key)
        table.append((at // 0x200, (at + len(raw)) // 0x200)); fhs.append(fh); parts.append(raw); at += len(raw)
    h = bytearray(0xC00)
    h[0x200:0x204] = b'NCA3'
    h[0x205] = ctype; h[0x206] = min(keygen, 2); h[0x207] = kaek; h[0x220] = keygen
    struct.pack_into('<QQII', h, 0x208, at, pid, 0, 0x000C0000)
    rev = max(keygen - 1, 0)
    if rights: h[0x230:0x240] = rights
    else:
        area = bytes(0x20) + key + bytes(0x10)
        h[0x300:0x340] = ecb(K[('key_area_key_system' if kaek == 2 else 'key_area_key_application', rev)], area, enc=True)
    for i, (st, en) in enumerate(table): struct.pack_into('<IIII', h, 0x240 + 16 * i, st, en, 1, 0)
    for i, fh in enumerate(fhs):
        h[0x280 + 0x20 * i:0x2A0 + 0x20 * i] = hashlib.sha256(fh).digest()
        h[0x400 + 0x200 * i:0x600 + 0x200 * i] = fh
    return xts(K['header_key'], bytes(h), 0) + b''.join(parts)


def cnmt(tid, version, mtype, ext, records):
    body = struct.pack('<QIBBHHHBBBBI4x', tid, version, mtype, 0, len(ext), len(records), 0, 0, 0, 0, 0, 0) + ext
    for cid, size, rtype, idoff in records:
        body += hashlib.sha256(cid).digest() + cid + struct.pack('<IHBB', size & 0xFFFFFFFF, size >> 32, rtype, idoff)
    return body + bytes(0x20)


def meta_nca(K, name, tid, version, mtype, ext, records, keygen):
    return nca(K, 1, tid, [exefs_sec([(name, cnmt(tid, version, mtype, ext, records))])], keygen)


def ticket(rights, enc_title_key, rev):
    t = bytearray(0x2C0)
    struct.pack_into('<I', t, 0, 0x10004)
    t[0x140:0x140 + 26] = b'Root-CA00000003-XS00000020'
    t[0x180:0x190] = enc_title_key
    t[0x280] = 2; t[0x281] = 0; t[0x285] = rev
    t[0x2A0:0x2B0] = rights
    return bytes(t)


def bucket(entries, width, end):
    per = (0x4000 - 0x10) // width
    sets = [entries[i:i + per] for i in range(0, len(entries), per)]
    node = bytearray(0x4000)
    struct.pack_into('<IIQ', node, 0, 0, len(sets), end)
    for i, s in enumerate(sets): struct.pack_into('<Q', node, 0x10 + 8 * i, struct.unpack_from('<Q', s[0])[0])
    out = bytes(node)
    for i, s in enumerate(sets):
        es = bytearray(0x4000)
        set_end = struct.unpack_from('<Q', sets[i + 1][0])[0] if i + 1 < len(sets) else end
        struct.pack_into('<IIQ', es, 0, i, len(s), set_end)
        for j, e in enumerate(s): es[0x10 + width * j:0x10 + width * (j + 1)] = e
        out += bytes(es)
    return out


def patch_sec(base_plain, new_tree, gen, secure):
    """An update's RomFS section: a BKTR patch over the base section's plaintext base_plain, its data and tables encrypted with AES-CTR-EX"""
    new_plain = pad(b'\0' * 0x4000 + romfs(new_tree), 0x200)
    ents, data = [], b''
    for v in range(0, len(new_plain), 0x1000):
        chunk = new_plain[v:v + 0x1000]
        if base_plain[v:v + len(chunk)] == chunk: st, ph = 0, v
        else: st, ph = 1, len(data); data += chunk
        if ents and ents[-1][2] == st and ents[-1][1] + (v - ents[-1][0]) == ph: continue
        ents.append((v, ph, st))
    assert any(e[2] == 0 for e in ents) and any(e[2] == 1 for e in ents) and len(ents) >= 3, ents
    data = pad(data, 0x200)
    ind_off = len(data)
    ind = bucket([struct.pack('<QQI', *e) for e in ents], 0x14, len(new_plain))
    ce_off = ind_off + len(ind)
    mid = (ind_off // 2) & ~0x1FF
    gens = [(0, 3), (mid, 7), (ind_off, gen)] if mid else [(0, 3), (ind_off, gen)]
    ce = bucket([struct.pack('<QB3xI', o, 0, g) for o, g in gens], 0x10, ce_off)
    rome = romfs(new_tree)

    def build(at, key):
        plain = data + ind
        enc = b''
        for i, (o, g) in enumerate(gens):
            end = gens[i + 1][0] if i + 1 < len(gens) else ce_off
            enc += ctr_crypt(key, upper(g, secure), at + o, plain[o:end])
        enc += ctr_crypt(key, upper(gen, secure), at + ce_off, ce)
        patch = struct.pack('<QQ4sII4x', ind_off, len(ind), b'BKTR', 1, len(ents)) + struct.pack('<QQ4sII4x', ce_off, len(ce), b'BKTR', 1, len(gens))
        hd = ivfc(len(rome))
        return fs_header(0, 3, 4, hd, gen, secure, patch), pad(enc, 0x200)
    return Sec(0, None, None, build=build), ents


def nso(build_id, filler):
    h = bytearray(0x100)
    h[0:4] = b'NSO0'
    h[0x40:0x60] = build_id
    return bytes(h) + filler


def nacp(title, publisher, version):
    b = bytearray(0x4000)
    b[0:len(title)] = title.encode()
    b[0x200:0x200 + len(publisher)] = publisher.encode()
    b[0x3060:0x3060 + len(version)] = version.encode()
    return bytes(b)


def bfttf(ttf):
    key = 0x36F81A1E ^ 0x7F9A0218
    t = pad(ttf, 4)
    out = struct.pack('<I', 0x36F81A1E) + struct.pack('<I', int.from_bytes(struct.pack('>I', len(ttf) ^ key), 'little'))
    for i in range(0, len(t), 4): out += struct.pack('<I', struct.unpack('>I', t[i:i + 4])[0] ^ key)
    return out


def cid(): return bytes(random.getrandbits(8) for _ in range(16))


def write_fixtures(d):
    random.seed(20261210)
    R = lambda n: bytes(random.getrandbits(8) for _ in range(n))
    src = {n: R(16) for n in ('aes_kek_generation_source', 'aes_key_generation_source', 'header_kek_source', 'key_area_key_application_source',
                               'key_area_key_system_source', 'titlekek_source')}
    src['header_key_source'] = R(32)
    mk = [R(16) for _ in range(3)]
    K = {'header_key': ecb(kek(src['header_kek_source'], mk[0], src['aes_kek_generation_source'], src['aes_key_generation_source']), src['header_key_source'])}
    for r in range(3):
        K[('key_area_key_application', r)] = kek(src['key_area_key_application_source'], mk[r], src['aes_kek_generation_source'], src['aes_key_generation_source'])
        K[('key_area_key_system', r)] = kek(src['key_area_key_system_source'], mk[r], src['aes_kek_generation_source'], src['aes_key_generation_source'])
        K[('titlekek', r)] = ecb(mk[r], src['titlekek_source'])
    prod = '\n'.join([f'master_key_{r:02x} = {mk[r].hex()}' for r in range(3)] + [f'{n} = {v.hex()}' for n, v in sorted(src.items())]) + '\n'
    (d / 'prod.keys').write_text(prod)
    der = [f'header_key = {K["header_key"].hex()}'] + [f'{n}_{r:02x} = {K[(n, r)].hex()}' for r in range(3) for n in ('key_area_key_application', 'key_area_key_system', 'titlekek')]
    (d / 'prod_derived.keys').write_text('\n'.join(der) + '\n')

    expect = {'header_key': K['header_key'].hex(), 'app': f'{APP:016x}', 'dlc': f'{DLC:016x}'}
    for r in range(3):
        for n in ('key_area_key_application', 'key_area_key_system', 'titlekek'): expect[f'{n}_0{r}'] = K[(n, r)].hex()
    trees = {}

    # the base game: key area (generation 0), ExeFS, RomFS, control
    big = R(3 * 1024 * 1024 + 123)
    base_tree = {'big.bin': big, 'data': {'changed.bin': b'version 1 of this file\n' * 50, 'same.txt': b'unchanged\n' * 300, 'empty.dat': b''},
                 'z_dir': {'deep': {'nested.bin': R(70000), 'テスト.txt': 'Unicode name\n'.encode()}}}
    base_build = R(32)
    base_exefs = [('main', nso(base_build, R(5000))), ('main.npdm', b'META' + bytes(0x6C) + b'ACI0' + bytes(12) + struct.pack('<Q', APP) + R(100)), ('rtld', R(3000))]
    expect['base_build'] = base_build.hex()
    rs = romfs_sec(base_tree)
    base_plain = pad(rs.plain, 0x200)
    prog = nca(K, 0, APP, [exefs_sec(base_exefs), rs], 0)
    ctl = nca(K, 2, APP, [romfs_sec({'control.nacp': nacp('Retail Test', 'Test Publisher', '1.0.2'), 'icon_AmericanEnglish.dat': b'\xff\xd8\xff\xe0' + R(500)})], 0)
    pc, cc, mc = cid(), cid(), cid()
    meta = meta_nca(K, f'Application_{APP:016x}.cnmt', APP, 0, 0x80, struct.pack('<QII', APP | 0x800, 0, 0), [(pc, len(prog), 1, 0), (cc, len(ctl), 3, 0)], 0)
    (d / 'base.nsp').write_bytes(pfs0([(pc.hex() + '.nca', prog), (cc.hex() + '.nca', ctl), (mc.hex() + '.cnmt.nca', meta)]))
    trees['base'] = {'exefs': dict(base_exefs), 'romfs': base_tree}

    # the update 65536: a title key (rights ID, generation 2: master key 01) from its ticket; its RomFS a BKTR patch over the base's
    upd_tree = {'big.bin': big, 'data': {'changed.bin': b'version 2 of this file, longer\n' * 70, 'same.txt': b'unchanged\n' * 300, 'empty.dat': b'', 'added.bin': R(9000)},
                'z_dir': base_tree['z_dir']}
    upd_build = R(32)
    upd_exefs = [('main', nso(upd_build, R(6000))), ('main.npdm', base_exefs[1][1]), ('rtld', base_exefs[2][1]), ('sdk', R(4000))]
    expect['update_build'] = upd_build.hex()
    rights = struct.pack('>Q', APP) + bytes(7) + b'\x02'
    tk = R(16)
    enc_tk = ecb(K[('titlekek', 1)], tk, enc=True)
    expect['update_rights'] = rights.hex()
    psec, ents = patch_sec(base_plain, upd_tree, gen=1, secure=0x5EC0DE)
    uprog = nca(K, 0, APP, [exefs_sec(upd_exefs, gen=1, secure=0x5EC0DE), psec], 2, rights=rights, title_key=tk)
    uctl = nca(K, 2, APP, [romfs_sec({'control.nacp': nacp('Retail Test', 'Test Publisher', '1.0.3'), 'icon_AmericanEnglish.dat': b'\xff\xd8\xff\xe0' + R(600)})], 2)
    upc, ucc, umc = cid(), cid(), cid()
    umeta = meta_nca(K, f'Patch_{APP | 0x800:016x}.cnmt', APP | 0x800, 65536, 0x81, struct.pack('<QIIQ', APP, 0, 0, 0), [(upc, len(uprog), 1, 0), (ucc, len(uctl), 3, 0)], 2)
    tik = ticket(rights, enc_tk, 1)
    files = [(upc.hex() + '.nca', uprog), (ucc.hex() + '.nca', uctl), (umc.hex() + '.cnmt.nca', umeta)]
    (d / 'update.nsp').write_bytes(pfs0(files + [(rights.hex() + '.tik', tik), (rights.hex() + '.cert', R(0x700))]))
    (d / 'update_noticket.nsp').write_bytes(pfs0(files))
    (d / 'title.keys').write_text(f'{rights.hex()} = {enc_tk.hex()}\n{"ab" * 16} = {"cd" * 16}\n')
    trees['update'] = {'exefs': dict(upd_exefs), 'romfs': upd_tree}

    # DLC: two versions in one NSP (the newer is written), key generation 1 with the system key area key
    dlc = {}
    for ver, txt in ((0, b'dlc v0'), (65536, b'dlc v1')):
        dt = {'dlc.txt': txt * 100, 'pack': {'a.bin': R(20000)}}
        dn = nca(K, 4, DLC, [romfs_sec(dt)], 1, kaek=2)
        dc, dm = cid(), cid()
        dmeta = meta_nca(K, f'AddOnContent_{DLC:016x}.cnmt', DLC, ver, 0x82, struct.pack('<QII', APP, 0, 0), [(dc, len(dn), 2, 0)], 1)
        dlc[ver] = ([(dc.hex() + '.nca', dn), (dm.hex() + '.cnmt.nca', dmeta)], dt)
    (d / 'dlc.nsp').write_bytes(pfs0(dlc[0][0] + dlc[65536][0]))
    trees['dlc'] = dlc[65536][1]

    # another game's base: noted, left out
    op = nca(K, 0, OTHER, [romfs_sec({'x': b'other'})], 0)
    oc, om = cid(), cid()
    ometa = meta_nca(K, f'Application_{OTHER:016x}.cnmt', OTHER, 0, 0x80, struct.pack('<QII', OTHER | 0x800, 0, 0), [(oc, len(op), 1, 0)], 0)
    (d / 'other.nsp').write_bytes(pfs0([(oc.hex() + '.nca', op), (om.hex() + '.cnmt.nca', ometa)]))
    (d / 'notnsp.nsp').write_bytes(b'not an NSP at all' * 10)

    # firmware: system data archives (key area: system), their meta NCAs, a program that is not system data
    fw = d / 'fw'
    fw.mkdir()
    std, ext, ext2 = b'\x00\x01\x00\x00' + R(9001), b'\x00\x01\x00\x00' + R(4000), b'\x00\x01\x00\x00' + R(3000)
    (d / 'std.ttf').write_bytes(std); (d / 'ext.ttf').write_bytes(ext)
    sysver = bytearray(0x100); sysver[0:3] = bytes([99, 1, 0]); sysver[0x68:0x6E] = b'99.1.0'
    archives = {0x0100000000000811: {'nintendo_udsg-r_std_003.bfttf': bfttf(std)},
                0x0100000000000810: {'nintendo_ext2_003.bfttf': bfttf(ext2), 'nintendo_ext_003.bfttf': bfttf(ext)},
                0x0100000000000809: {'file': bytes(sysver)},
                0x0100000000000802: {'sub': {'mii.dat': R(5000)}, 'top.bin': R(100)}}
    for tid, tree in archives.items():
        (fw / (cid().hex() + '.nca')).write_bytes(nca(K, 4, tid, [romfs_sec(tree)], 0, kaek=2))
        (fw / (cid().hex() + '.cnmt.nca')).write_bytes(meta_nca(K, f'SystemData_{tid:016x}.cnmt', tid, 0, 0x02, b'', [], 0))
    (fw / (cid().hex() + '.nca')).write_bytes(nca(K, 0, 0x0100000000001000, [romfs_sec({'p': b'program'})], 0))
    with zipfile.ZipFile(d / 'fw.zip', 'w', zipfile.ZIP_DEFLATED) as z:
        z.writestr('Firmware 99.1.0/', b'')
        for f in sorted(fw.iterdir()): z.write(f, 'Firmware 99.1.0/' + f.name)
    (d / 'expect.txt').write_text(''.join(f'{k}={v}\n' for k, v in expect.items()))
    return trees, ents


def compare(case, path, selector, tree):
    import nup
    n = nup.Nup(str(path))
    def walk(t, rel):
        for name, v in t.items():
            p = f'{rel}/{name}'
            if isinstance(v, dict): walk(v, p); continue
            k = n.node(f'{selector}{p}')
            case.assertEqual(n.read(k), v, f'{path.name}:{selector}{p}')
            case.assertTrue(n.verify(k), f'{path.name}:{selector}{p} SHA-256')
    for top, t in tree.items(): walk(t, '/' + top)
    return n


def count(t): return sum(count(v) if isinstance(v, dict) else 1 for v in t.values())


@unittest.skipUnless(shutil.which('javac') and shutil.which('java'), 'no JDK')
@unittest.skipUnless(Cipher is not None, 'no cryptography module')
class Retail(unittest.TestCase):
    def test_retail(self):
        t = Path(tempfile.mkdtemp(prefix='retail_'))
        try:
            fx, out = t / 'fx', t / 'out'
            fx.mkdir(); out.mkdir()
            trees, ents = write_fixtures(fx)
            sys.path.insert(0, str(REPO / 'dm/tools/tests'))
            import test_android_nx
            (t / 'BuildConfig.java').write_text(test_android_nx.STUB, encoding='utf-8')
            r = subprocess.run(['javac', '-encoding', 'UTF-8', '-d', str(t / 'classes')]
                               + [str(SRC / f'{c}.java') for c in ('Nx', 'NxGameMeta', 'Nacp', 'Nup', 'Nsp', 'Zstd', 'Pack', 'DumpLayout', 'BuildCheck', 'RomfsCheck', 'Profile',
                                                                  'ShaderLibs', 'PickedPath', 'CopyPlan', 'PackFind', 'GamesFolder', 'Words', 'SwitchKeys', 'NupWriter', 'RetailNsp', 'Firmware')]
                               + [str(TEST), str(t / 'BuildConfig.java')], capture_output=True, text=True, errors='replace')
            self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
            r = subprocess.run(['java', '-Dfile.encoding=UTF-8', '-Dsun.jnu.encoding=UTF-8', '-cp', str(t / 'classes'), 'dev.nxnative.android.RetailJvmTest', str(fx), str(out)],
                               capture_output=True, text=True, encoding='utf-8', errors='replace')
            self.assertEqual(r.returncode, 0, r.stdout[-4000:] + r.stderr[-4000:])
            self.assertRegex(r.stdout, r'ok \d+')
            n = compare(self, out / 'game.nup', 'update/65536', trees['update'])
            self.assertEqual([(p.kind, p.version, p.flags) for p in n.packages], [(1, 65536, 1), (2, 65536, 0)])
            compare(self, out / 'game.nup', f'addon/{DLC:016x}', {'romfs': trees['dlc']})
            b = compare(self, out / 'base.nup', 'base', trees['base'])
            self.assertEqual(b.packages[0].kind, 0)
            files = sum(len(f) for _, _, f in n.walk(n.node('update/65536/romfs')))
            self.assertEqual(files, count(trees['update']['romfs']))
            self.assertGreaterEqual(len(ents), 3)
        finally:
            shutil.rmtree(t, ignore_errors=True)


if __name__ == '__main__':
    unittest.main()
