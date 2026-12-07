#!/usr/bin/env python3
"""Double tap to sleep for the bar Pixel images (0.4.59): their own SystemUIGoogle with two hooks.

The Fold build (../fold8-pixel/build-systemui.py) swaps whole smali files that also carry the
hinge and quick settings work; a bar phone needs only double tap to sleep, so this one inserts
the two calls the Fold's NotificationShadeWindowView has, by pattern, into the image's own (Pixel
18: Google's own lock screen double tap turned on instead of the touch call, see NATIVE):
  - dispatchTouchEvent: OneOSDt2s.shadeTouch(view, event) first (the lock screen, and a wake on AOD);
  - onAttachedToWindow: OneOSDt2s.register(view) first (the receiver for the launcher's
    "double tap on the home screen" broadcast).
The helpers (../fold8-pixel/dt2s/smali, from dt2s/src by dt2s/build.sh) go into a new
classes4.dex: the Pixel 9 Pro XL's classes2.dex already has 65535 field ids. Only classes2.dex is
replaced and classes4.dex added; every other entry and the donor's signature block stay byte for
byte (its platform certificate, which android.uid.systemui needs: never use the Fold's APK, built
from yogi's donor, on these images). Pixel 18 (Android 18) ships one classes.dex that is a version
041 dex container holding three dex files (apktool decodes them as smali, smali_classes2,
smali_classes3): there the container is replaced by the four rebuilt classes*.dex.

Usage: build-systemui-bar.py <SystemUIGoogle.apk> --zipalign <zipalign> --output <apk>
"""
import argparse, copy, hashlib, pathlib, re, shutil, struct, subprocess, sys, tempfile, zipfile

ROOT = pathlib.Path(__file__).resolve().parent
REPO = ROOT.parents[2]
APKTOOL = ['apktool'] if shutil.which('apktool') else ['java', '-jar', str(sorted((REPO / 'mysticgsi/tools/apktool').glob('*.jar'))[0])]
DT2S = REPO / 'switcher/patches/fold8-pixel/dt2s/smali'
DONORS = {'db35d92ce22e7afcafde19877c4d5f60ec94cf7389bcb140b22902a4ca3e53ec': 'kodiak',
          'e2072d91e7fe553256de6b6bfdbce00691e67a0b99fb90db3afb3dff9285c91b': 'komodo',
          '860106d483fd3fd0113013a6f2e55a1276608dd4e2f52f208fe4e41830857185': 'pixel18'}
VIEW = 'smali_classes2/com/android/systemui/shade/NotificationShadeWindowView.smali'
TOUCH = (re.compile(r'^(\.method public final dispatchTouchEvent\(Landroid/view/MotionEvent;\)Z\n    \.locals \d+\n)', re.M),
         '\n    invoke-static/range {p0 .. p1}, Loneos/sysui/OneOSDt2s;->shadeTouch(Landroid/view/View;Landroid/view/MotionEvent;)V\n')
ATTACH = (re.compile(r'^(\.method (?:public |protected )?(?:final )?onAttachedToWindow\(\)V\n    \.locals \d+\n)', re.M),
          '\n    invoke-static {p0}, Loneos/sysui/OneOSDt2s;->register(Landroid/view/View;)V\n')
# Pixel 18 (Android 18) draws its lock screen in the scene framework: its touches no longer pass
# through NotificationShadeWindowView (owner: no lock screen double tap), which still attaches
# (the home screen's receiver works there). It has Google's own lock screen double tap to sleep
# (KeyguardTouchHandlingInteractor.onDoubleTap: empty lock screen space only, sleep reason
# DOUBLE_TAP, which locks at once), built off: isDoubleTapHandlingEnabled = flowOf(false). It is
# turned on (NATIVE) instead of our touch hook, which cannot see the Compose controls there.
TOUCH_INTERACTOR = 'smali_classes2/com/android/systemui/keyguard/domain/interactor/KeyguardTouchHandlingInteractor.smali'
NATIVE = (re.compile(r'(->isLongPressHandlingEnabled:Lkotlinx/coroutines/flow/ReadonlyStateFlow;\n)'
                     r'((?:\s*\.line \d+\n)?\s*invoke-static \{v2\}, Lkotlinx/coroutines/flow/FlowKt__BuildersKt;->flowOf\(Ljava/lang/Object;\)[^\n]*\n'
                     r'(?:[^\n]*\n){1,12}?\s*invoke-static \{v0, p2, v3, v2\}, Lkotlinx/coroutines/flow/FlowKt__ShareKt;->stateIn[^\n]*\n'
                     r'\s*move-result-object v0\n(?:\s*\.line \d+\n)?'
                     r'\s*iput-object v0, p0, Lcom/android/systemui/keyguard/domain/interactor/KeyguardTouchHandlingInteractor;->isDoubleTapHandlingEnabled:Lkotlinx/coroutines/flow/ReadonlyStateFlow;\n)'),
          lambda m: m.group(1) + '\n    # OneOS: Google\'s lock screen double tap to sleep on (it is built off).\n'
                    '    sget-object v2, Ljava/lang/Boolean;->TRUE:Ljava/lang/Boolean;\n'
                    + m.group(2) + '\n    sget-object v2, Ljava/lang/Boolean;->FALSE:Ljava/lang/Boolean;\n')
# Its onDoubleTap sleeps with GO_TO_SLEEP_REASON_DOUBLE_TAP (0x11), whose sleep animation (the
# double tap light reveal) leaves the A36's lock screen black on every wake afterwards, until
# SystemUI restarts (owner, 12-06: home screen double taps fine, black from the first lock
# screen one on). The power key's reason (4) instead: it locks at once too.
NATIVE_REASON = (re.compile(r'(const/16 p0, 0x11\n(?:\s*\.line \d+\n|\s*\n)*?\s*const/4 p2, 0x0\n(?:\s*\.line \d+\n|\s*\n)*?'
                            r'\s*invoke-virtual \{p1, v0, v1, p0, p2\}, Landroid/os/PowerManager;->goToSleep\(JII\)V\n)'),
                 lambda m: '# OneOS: the power key\'s sleep reason, not DOUBLE_TAP (its reveal leaves the lock screen black).\n'
                           '    ' + m.group(1).replace('const/16 p0, 0x11', 'const/4 p0, 0x4', 1))
# Now Playing's song line (Pixel 18): Google's lock screen hangs it under the fingerprint icon; under
# the A36's low sensor circle it ran off the screen (owner, 12-06). OneOSDt2s.fitAmbient lifts it to
# just above the lock screen text line once laid out.
AMBIENT = 'smali_classes3/com/google/android/systemui/ambientmusic/AmbientIndicationContainer.smali'
AMBIENT_ATTACH = (ATTACH[0], '\n    invoke-static {p0}, Loneos/sysui/OneOSDt2s;->fitAmbient(Landroid/view/View;)V\n')
# Google's binder sets the line's translation for its AOD burn-in shift and undid a plain lift (test14, owner:
# still off the bottom): the container gets its own setTranslationY, which adds the lift to Google's value.
AMBIENT_TY = (re.compile(r'^(\.method (?:public |protected )?(?:final )?onAttachedToWindow\(\)V\n)', re.M),
              lambda m: '.method public setTranslationY(F)V\n    .locals 0\n\n'
                        '    # OneOS: Google\'s offset plus the lift above the fingerprint circle (OneOSDt2s.ambientY).\n'
                        '    invoke-static {p0, p1}, Loneos/sysui/OneOSDt2s;->ambientY(Landroid/view/View;F)F\n\n'
                        '    move-result p1\n\n'
                        '    invoke-super {p0, p1}, Lcom/android/systemui/AutoReinflateContainer;->setTranslationY(F)V\n\n'
                        '    return-void\n.end method\n\n' + m.group(1))
# AOD and the lock screen lift it differently (OneOSDt2s.lift): re-applied when the line goes in or out of AOD.
AMBIENT_DOZE = (re.compile(r'^(\.method public (?:final )?onDozingChanged\(Z\)V\n    \.locals \d+\n)', re.M),
                '\n    invoke-static {p0, p1}, Loneos/sysui/OneOSDt2s;->ambientDoze(Landroid/view/View;Z)V\n')
# Per image: (smali file, hook).
HOOKS = {'kodiak': [(VIEW, TOUCH), (VIEW, ATTACH)], 'komodo': [(VIEW, TOUCH), (VIEW, ATTACH)],
         'pixel18': [(TOUCH_INTERACTOR, NATIVE), (TOUCH_INTERACTOR, NATIVE_REASON), (VIEW, ATTACH), (AMBIENT, AMBIENT_ATTACH), (AMBIENT, AMBIENT_TY), (AMBIENT, AMBIENT_DOZE)]}
ADDED = {'oneos.sysui.OneOSDt2s', 'oneos.sysui.OneOSDt2s$1', 'oneos.sysui.OneOSDt2s$2'}


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('donor', type=pathlib.Path)
    ap.add_argument('--zipalign', type=pathlib.Path, required=True)
    ap.add_argument('--output', type=pathlib.Path, required=True)
    a = ap.parse_args()
    a.donor = a.donor.resolve(); a.output = a.output.resolve()
    image = DONORS.get(hashlib.sha256(a.donor.read_bytes()).hexdigest())
    assert image, 'not a bar Pixel SystemUIGoogle this was written against'
    with tempfile.TemporaryDirectory(prefix='oneos-pixel-bar-') as tmp:
        w = pathlib.Path(tmp); decoded = w / 'decoded'
        subprocess.run(APKTOOL + ['d', '-f', '-r', '-o', str(decoded), str(a.donor)], check=True)
        for name in sorted({f for f, _ in HOOKS[image]}):
            assert 'OneOSDt2s' not in (decoded / name).read_text(), 'already hooked'
        for name, (rx, call) in HOOKS[image]:
            path = decoded / name
            text = path.read_text()
            ms = list(rx.finditer(text))
            assert len(ms) == 1, (name, rx.pattern, len(ms))
            if callable(call):
                path.write_text(text[:ms[0].start()] + call(ms[0]) + text[ms[0].end():])
            else:
                path.write_text(text[:ms[0].end()] + call + text[ms[0].end():])
        own = decoded / 'smali_classes4'
        assert not own.exists()
        for helper in DT2S.rglob('*.smali'):
            dest = own / helper.relative_to(DT2S)
            dest.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(helper, dest)
        subprocess.run(APKTOOL + ['b', '-o', str(w / 'rebuilt.apk'), str(decoded)], check=True)
        built = {f.name: f.read_bytes() for f in sorted((decoded / 'build/apk').glob('classes*.dex'))}
        with zipfile.ZipFile(a.donor) as src:
            container = src.read('classes.dex')[4:7] == b'041'
        # Entries the rebuilt dex replace: the container, or classes2.dex (plus the new classes4.dex).
        swap = 'classes.dex' if container else 'classes2.dex'
        put = built if container else {'classes2.dex': built['classes2.dex'], 'classes4.dex': built['classes4.dex']}
        with a.donor.open('rb') as raw, zipfile.ZipFile(a.donor) as src, zipfile.ZipFile(w / 'raw.apk', 'w') as dst:
            assert 'classes4.dex' not in src.namelist()
            for info in src.infolist():
                if info.filename == swap:
                    for n in sorted(put, key=lambda n: (len(n), n)):
                        if n != 'classes4.dex' or container:
                            dst.writestr(n, put[n], compress_type=zipfile.ZIP_STORED)
                    continue
                raw.seek(info.header_offset); header = raw.read(30); assert header[:4] == b'PK\x03\x04'
                nl, el = struct.unpack_from('<HH', header, 26); body = raw.read(nl + el + info.compress_size); desc = b''
                if info.flag_bits & 8:
                    desc = raw.read(4); desc += raw.read(12 if desc == b'PK\x07\x08' else 8)
                entry = copy.copy(info); entry.header_offset = dst.fp.tell(); dst.fp.write(header + body + desc)
                dst.filelist.append(entry); dst.NameToInfo[entry.filename] = entry; dst.start_dir = dst.fp.tell(); dst._didModify = True
            if not container:
                dst.writestr('classes4.dex', put['classes4.dex'], compress_type=zipfile.ZIP_STORED)
        subprocess.run([str(a.zipalign), '-f', '-P', '16', '4', str(w / 'raw.apk'), str(w / 'aligned.apk')], check=True)
        # The donor's signature block, kept as the Fold build does (a trusted system-directory
        # replacement, not a content-valid signature).
        original = a.donor.read_bytes(); e = original.rfind(b'PK\x05\x06'); cd = struct.unpack_from('<I', original, e + 16)[0]
        assert original[cd - 16:cd] == b'APK Sig Block 42'
        size = struct.unpack_from('<Q', original, cd - 24)[0]; block = original[cd - size - 8:cd]
        assert struct.unpack_from('<Q', block)[0] == size
        result = (w / 'aligned.apk').read_bytes(); e = result.rfind(b'PK\x05\x06'); cd = struct.unpack_from('<I', result, e + 16)[0]
        result = bytearray(result[:cd] + block + result[cd:]); struct.pack_into('<I', result, e + len(block) + 16, cd + len(block))
        a.output.write_bytes(result)
    with zipfile.ZipFile(a.donor) as src, zipfile.ZipFile(a.output) as dst:
        container = src.read('classes.dex')[4:7] == b'041'
        assert set(dst.namelist()) - set(src.namelist()) == ({'classes2.dex', 'classes3.dex', 'classes4.dex'} if container else {'classes4.dex'})
        for name in src.namelist():
            if name != ('classes.dex' if container else 'classes2.dex'):
                assert src.read(name) == dst.read(name), name
    lister = REPO / 'switcher/patches/fold8-pixel/list_dex_classes.py'
    classes = lambda p: subprocess.check_output([sys.executable, str(lister), str(p), '.']).decode().splitlines()
    before, after = classes(a.donor), classes(a.output)
    assert len(after) == len(set(after)) and set(before).issubset(after)
    assert set(after) - set(before) == ADDED, set(after) - set(before)
    subprocess.run([sys.executable, str(REPO / 'scripts/check-dex.py'), str(a.output)], check=True)
    print(hashlib.sha256(a.output.read_bytes()).hexdigest(), image, a.output)


if __name__ == '__main__':
    main()
