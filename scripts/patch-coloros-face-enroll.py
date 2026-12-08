#!/usr/bin/env python3
"""ColorOS face enrolment on a Galaxy's face hardware: Samsung's own hints do not count as failed frames (0.5.57).

ColorOS's guest face unlock enrols through the phone's Samsung face HAL (guest-only, guest_face_own.py). Samsung's
HAL sends its own enrolment hints while the user turns their head (acquired VENDOR 1012/1014/1050/1051, which
Settings sees as help codes 2012, 2014, 2050, 2051). ColorOS's ScreenLockFaceEnrollController.handleEnrollmentHelp
counts every hint that is not a repeat of the last one as a failed frame (FaceEnrollController.failedCountIncrease)
and fails the whole enrolment at 5: Samsung's hints alternate, so the ring stopped at 20-60 % and the attempt ended
after ~10 s (A36 ColorOS 12-02: remaining 100 -> 40, then "enrollComplete -- success = false"; owner: "it was a
battle, have to be super precise").

The patch: handleEnrollmentHelp returns at once for a help code of 1000 or more (vendor hints: ColorOS's own codes
are below 200). Settings then shows no hint for them (it has no text for Samsung's codes anyway) and the enrolment
runs until the HAL reaches 100 %.

Applies to the image's Settings.apk: only the dex holding ScreenLockFaceEnrollController is rebuilt, every other
entry and the signer block are kept (as patch-coloros-fp-wave.py).

usage: APKTOOL=apktool.jar patch-coloros-face-enroll.py INPUT_Settings.apk OUTPUT.apk
"""
import importlib.util
import os
import re
import struct
import subprocess
import sys
import tempfile
import zipfile
import zlib
from pathlib import Path

HERE = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location('panoramic', HERE / 'make-coloros-panoramic-aod.py')
pano = importlib.util.module_from_spec(spec)
spec.loader.exec_module(pano)

CLS = 'Lcom/oplus/settings/feature/face/ScreenLockFaceEnrollController;'
CLASS = CLS.encode()
SMALI = 'smali/com/oplus/settings/feature/face/ScreenLockFaceEnrollController.smali'
MARK = 'OneOS face enrol'
HEAD = re.compile(r'^(\.method [^\n]*handleEnrollmentHelp\(ILjava/lang/CharSequence;\)V\n)(\s*\.(?:locals|registers) (\d+)\n)',
                  re.M)


def patch_smali(text):
    if MARK in text:
        raise ValueError('handleEnrollmentHelp already patched')
    m = HEAD.search(text)
    if not m or len(HEAD.findall(text)) != 1:
        raise ValueError('handleEnrollmentHelp(ILjava/lang/CharSequence;)V not found once')
    kind = re.search(r'\.(locals|registers)', m.group(2)).group(1)
    if kind != 'locals' or int(m.group(3)) < 1:
        raise ValueError('unexpected handleEnrollmentHelp frame')
    block = ('    # ' + MARK + ': Samsung\'s face HAL hints (help code >= 1000) are not failed frames\n'
             '    # (scripts/patch-coloros-face-enroll.py).\n'
             '    const/16 v0, 0x3e8\n\n'
             '    if-lt p1, v0, :oneos_face_enroll_help\n\n'
             '    return-void\n\n'
             '    :oneos_face_enroll_help\n')
    return text[:m.end()] + block + text[m.end():]


def main():
    if len(sys.argv) != 3:
        sys.exit('patch-coloros-face-enroll: usage: APKTOOL=apktool.jar patch-coloros-face-enroll.py INPUT_Settings.apk OUTPUT.apk')
    original, output = Path(sys.argv[1]), Path(sys.argv[2])
    sdk = Path(os.environ.get('ANDROID_HOME', '/opt/android-sdk'))
    bt = sdk / 'build-tools' / os.environ.get('ONEOS_BUILD_TOOLS', '37.0.0')
    apktool = os.environ['APKTOOL']
    if not apktool:
        raise ValueError('APKTOOL env var is empty')
    with zipfile.ZipFile(original) as z:
        dexes = [n for n in z.namelist() if re.fullmatch(r'classes\d*\.dex', n)]
        names = []
        for n in dexes:
            raw = z.read(n)
            if CLASS in raw and pano.defines(raw, CLASS):
                names.append(n)
    if len(names) != 1:
        raise ValueError(f'{CLS} defined in {len(names)} dex files')
    with tempfile.TemporaryDirectory(dir=output.parent, prefix='.faceenroll-') as tmp:
        w = Path(tmp)
        one = w / 'one.apk'
        with zipfile.ZipFile(original) as src, zipfile.ZipFile(one, 'w') as dst:
            dst.writestr('classes.dex', src.read(names[0]))
            for n in ('AndroidManifest.xml', 'resources.arsc'):
                if n in src.namelist():
                    dst.writestr(src.getinfo(n), src.read(n))
        pano.run('java', '-jar', apktool, 'd', '-f', '-r', '-o', w / 'd', one)
        f = w / 'd' / SMALI
        f.write_text(patch_smali(f.read_text()))
        pano.run('java', '-jar', apktool, 'b', '-q', '-o', w / 'rebuilt.apk', w / 'd')
        with zipfile.ZipFile(w / 'rebuilt.apk') as z:
            new = {names[0]: z.read('classes.dex')}
        pano.repack(original, new, output, bt / 'zipalign')
    print(f'{output}: {names[0]} rebuilt (Samsung face hints are not failed frames)')


if __name__ == '__main__':
    try:
        main()
    except (ValueError, KeyError, IndexError, struct.error, OSError, EOFError, zipfile.BadZipFile, zlib.error, subprocess.CalledProcessError) as exc:
        sys.exit(f'patch-coloros-face-enroll: {exc}')
