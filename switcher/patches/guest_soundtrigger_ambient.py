"""Pixel's Now Playing without Pixel's audio DSP: the fake sound-trigger module for ASI (12-06).

Android System Intelligence loads Google's music detector (9f6ad62a-1f0b-11e7-87c5-40a8f03d3f15) into
the first module SoundTriggerService lists, after SoundTriggerManager (in the app) has dropped every
module of model arch "injection". On a Galaxy the one left is Qualcomm's sound-trigger HAL, which
refuses it (LOAD_MODEL: INTERNAL_ERROR; Pixel 18 on the A36), so Now Playing never hears a song. The
framework always has a second, fake module (FakeSoundTriggerHal, arch "injection") whose recognitions an
injection client reports: OneOSAmbientTrigger (switcher/patches/now-playing/src/oneos/
OneOSAmbientTrigger.java) is that client, and ASI records and matches the song itself once told.

SoundTriggerService.listUnderlyingModuleProperties(Identity) now passes its list through
OneOSSoundTriggerOrder.order(list, identity) (now-playing/OneOSSoundTriggerOrder.smali, copied next to
it): for com.google.android.as and com.google.android.apps.pixel.nowplaying, and only while
oneos.ambient_st is 1 (OneOS sets it when it starts the helper), the fake module comes first under the
arch "oneos-injection". Both the list the app is given and the attach check (newSoundTriggerHelper)
read it there, so they agree. Everyone else, and these apps without the helper, get the list as it was.

The fake module itself (FakeSoundTriggerHal.unloadSoundModel, a test HAL) never drops a session the
framework unloads: after maxSoundModels (8) load/unload rounds every LOAD_MODEL failed with
RESOURCE_CONTENTION and ASI stopped listening (owner, A36, 12-06: "stopped listening" after a few
minutes). The session now leaves the module's map there.

Its forced recognition (FakeSoundTriggerHal$ModelSession.forceRecognitionForModel, what a model state
request gets) reports the recognition as over (recognitionStillActive false): ASI asks for the state when
the screen wakes, read "Model started: false" and stopped listening for good (owner, A36 12-06, test14).
A real DSP keeps listening after a forced event; the event now says so (generic models: the music detector).

A services.jar without that method, or of another shape, is left alone: a warning on stderr, nothing on
stdout, exit 0.

Usage: guest_soundtrigger_ambient.py <smali root dir> <helper smali>
Prints the smali_* directory (dex) it changed.
"""
import os
import re
import shutil
import sys

CLS = os.path.join("com", "android", "server", "soundtrigger", "SoundTriggerService.smali")
FAKE = os.path.join("com", "android", "server", "soundtrigger_middleware", "FakeSoundTriggerHal.smali")
FAKE_HEAD = ".method public unloadSoundModel(I)V"
FAKE_AT = re.compile(r"\n(\s*)check-cast p1, Lcom/android/server/soundtrigger_middleware/FakeSoundTriggerHal\$ModelSession;\n"
                     r"(?:\s*\.line \d+\n|\s*\n)*\s*if-nez p1, :(cond_\d+)\n")
FAKE_DROP = ("{0}# OneOS: the session leaves the fake module (guest_soundtrigger_ambient.py): never dropped, the 9th\n"
             "{0}# load was refused (RESOURCE_CONTENTION) and Now Playing stopped listening.\n"
             "{0}iget-object v2, p0, Lcom/android/server/soundtrigger_middleware/FakeSoundTriggerHal;->mModelSessionMap:Ljava/util/Map;\n\n"
             "{0}invoke-interface {{v2}}, Ljava/util/Map;->values()Ljava/util/Collection;\n\n"
             "{0}move-result-object v2\n\n"
             "{0}invoke-interface {{v2, p1}}, Ljava/util/Collection;->remove(Ljava/lang/Object;)Z\n")
SESSION = os.path.join("com", "android", "server", "soundtrigger_middleware", "FakeSoundTriggerHal$ModelSession.smali")
SESSION_HEAD = ".method public final forceRecognitionForModel()V"
SESSION_AT = re.compile(r"(\n(\s*)invoke-static \{v2\}, Lcom/android/server/soundtrigger_middleware/FakeSoundTriggerHal;->"
                        r"-\$\$Nest\$smcreateDefaultEvent\(I\)Landroid/media/soundtrigger/RecognitionEvent;\n\s*move-result-object v1\n)")
SESSION_ACTIVE = ("\n{0}# OneOS: still listening after a forced event, as a DSP is (guest_soundtrigger_ambient.py).\n"
                  "{0}const/4 v2, 0x1\n\n"
                  "{0}iput-boolean v2, v1, Landroid/media/soundtrigger/RecognitionEvent;->recognitionStillActive:Z\n")
HELPER = os.path.join("com", "android", "server", "soundtrigger", "OneOSSoundTriggerOrder.smali")
HEAD = ".method public final listUnderlyingModuleProperties(Landroid/media/permission/Identity;)Ljava/util/List;"
LOCALS = re.compile(r"\n(\s*)\.locals (\d+)\n")
# The list, collected and cast, right before the method returns it.
RET = re.compile(r"\n([ \t]*)check-cast p0, Ljava/util/List;\n(?:\s*:try_end_\d+\n\s*\.catch [^\n]+\n|\s*\n)*?\s*return-object p0\n")
CALL = ("{0}# OneOS: the fake sound-trigger module for Now Playing (guest_soundtrigger_ambient.py).\n"
        "{0}invoke-static {{p0, v{1}}}, Lcom/android/server/soundtrigger/OneOSSoundTriggerOrder;->"
        "order(Ljava/util/List;Landroid/media/permission/Identity;)Ljava/util/List;\n\n"
        "{0}move-result-object p0\n")


def main():
    root, helper = sys.argv[1], sys.argv[2]
    dirs = sorted(d for d in os.listdir(root) if d.startswith("smali") and os.path.isfile(os.path.join(root, d, CLS)))
    if len(dirs) != 1:
        print("guest_soundtrigger_ambient: no SoundTriggerService (%d): left alone" % len(dirs), file=sys.stderr)
        return
    path = os.path.join(root, dirs[0], CLS)
    text = open(path).read()
    if "OneOSSoundTriggerOrder" in text:
        print("guest_soundtrigger_ambient: already patched", file=sys.stderr)
        return
    i = text.find(HEAD)
    if i < 0:
        print("guest_soundtrigger_ambient: no listUnderlyingModuleProperties(Identity): left alone", file=sys.stderr)
        return
    j = text.index(".end method", i)
    body = text[i:j]
    lm = LOCALS.search(body)
    rets = list(RET.finditer(body))
    if not lm or len(rets) != 1 or body.count("return-object") != 1:
        print("guest_soundtrigger_ambient: listUnderlyingModuleProperties of another shape: left alone", file=sys.stderr)
        return
    ind, n = lm.group(1), int(lm.group(2))
    # One more local keeps the caller's Identity (p1 is reused for the stream's lambda).
    keep = "\n%s.locals %d\n\n%smove-object/from16 v%d, p1\n" % (ind, n + 1, ind, n) if n + 1 >= 16 else \
           "\n%s.locals %d\n\n%smove-object v%d, p1\n" % (ind, n + 1, ind, n)
    r = rets[0]
    cast_end = body.index("\n", r.start() + 1 + len(r.group(1)) + len("check-cast p0, Ljava/util/List;")) + 1
    body = body[:cast_end] + "\n" + CALL.format(r.group(1), n) + body[cast_end:]
    body = body[:lm.start()] + keep + body[lm.end():]
    fdirs = sorted(d for d in os.listdir(root) if d.startswith("smali") and os.path.isfile(os.path.join(root, d, FAKE)))
    fpath = os.path.join(root, fdirs[0], FAKE) if len(fdirs) == 1 else None
    ftext = open(fpath).read() if fpath else ""
    fi = ftext.find(FAKE_HEAD)
    fbody = ftext[fi:ftext.index(".end method", fi)] if fi >= 0 else ""
    fm = list(FAKE_AT.finditer(fbody))
    if len(fm) != 1 or ".locals 3\n" not in fbody or "\n    :%s\n" % fm[0].group(2) not in fbody:
        print("guest_soundtrigger_ambient: FakeSoundTriggerHal.unloadSoundModel of another shape: left alone", file=sys.stderr)
        return
    sdirs = sorted(d for d in os.listdir(root) if d.startswith("smali") and os.path.isfile(os.path.join(root, d, SESSION)))
    spath = os.path.join(root, sdirs[0], SESSION) if len(sdirs) == 1 else None
    stext = open(spath).read() if spath else ""
    si = stext.find(SESSION_HEAD)
    sbody = stext[si:stext.index(".end method", si)] if si >= 0 else ""
    sm = list(SESSION_AT.finditer(sbody))
    if len(sm) != 1 or ".locals 4\n" not in sbody:
        print("guest_soundtrigger_ambient: FakeSoundTriggerHal$ModelSession.forceRecognitionForModel of another shape: left alone",
              file=sys.stderr)
        return
    open(path, "w").write(text[:i] + body + text[j:])
    sbody = sbody[:sm[0].end()] + SESSION_ACTIVE.format(sm[0].group(2)) + sbody[sm[0].end():]
    open(spath, "w").write(stext[:si] + sbody + stext[si + len(stext[si:stext.index(".end method", si)]):])
    # Right after the null check's label: p1 is the session there, v2 free until the injection call.
    lab = "\n    :%s\n" % fm[0].group(2)
    k = fbody.index(lab, fm[0].end()) + len(lab)
    fbody = fbody[:k] + FAKE_DROP.format("    ") + fbody[k:]
    open(fpath, "w").write(ftext[:fi] + fbody + ftext[fi + len(ftext[fi:ftext.index(".end method", fi)]):])
    dest = os.path.join(root, dirs[0], HELPER)
    assert not os.path.exists(dest), dest
    shutil.copyfile(helper, dest)
    print(" ".join(sorted({dirs[0], fdirs[0], sdirs[0]})))


if __name__ == "__main__":
    main()
