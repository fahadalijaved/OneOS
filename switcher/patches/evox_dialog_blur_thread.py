"""Evolution X's dialog blur may not take system_server down from a settings change (0.5.59).

Evolution X 17's AxDialogBlurController registers a settings observer on the main thread; its onChange calls
updateSettings, which invalidates a dialog's views. A dialog system_server shows from its android.ui thread then
throws CalledFromWrongThreadException on main, a fatal exception in the system process (S22 Ultra on One UI 8,
0.5.58-evoxtest3 3f7f4c2c: black screen after the boot logo, back to One UI 70 s in). The call in onChange is
wrapped: a RuntimeException there skips that blur update (logged) instead of ending the system.

Patches framework_patched*.jar (scripts/patch-built-jar.sh). Prints the smali_* directories it changed.
"""
import os
import re
import sys

REL = os.path.join("com", "android", "internal", "policy", "AxDialogBlurController$2.smali")
CALL = re.compile(r"^(\s*)invoke-static \{([^}]*)\}, Lcom/android/internal/policy/AxDialogBlurController;->-\$\$Nest\$mupdateSettings\([^)]*\)V$", re.M)
MARK = "oneos_blur_thread"


def main(root):
    hits = [os.path.join(d, f) for d, _, fs in os.walk(root) for f in fs if os.path.join(d, f).endswith(os.sep + REL)]
    if not hits:
        print("evox_dialog_blur_thread: no AxDialogBlurController$2; left alone", file=sys.stderr)
        return
    if len(hits) != 1:
        sys.exit("evox_dialog_blur_thread: AxDialogBlurController$2 found %d times" % len(hits))
    text = open(hits[0], encoding="utf-8").read()
    if MARK in text or "Lcom/android/internal/policy/OneOSBlurSkip" in text:
        print("evox_dialog_blur_thread: already patched", file=sys.stderr)
        return
    calls = list(CALL.finditer(text))
    if len(calls) != 1:
        sys.exit("evox_dialog_blur_thread: %d updateSettings calls in onChange (want 1)" % len(calls))
    m = calls[0]
    ind = m.group(1)
    new = (ind + ":try_start_" + MARK + "\n" + m.group(0).lstrip("\n") + "\n" + ind + ":try_end_" + MARK + "\n"
           + ind + ".catch Ljava/lang/RuntimeException; {:try_start_" + MARK + " .. :try_end_" + MARK + "} :catch_" + MARK + "\n")
    text = text[:m.start()] + new + text[m.end():]
    end = text.find(".end method", m.start())
    text = (text[:end] + "    :catch_" + MARK + "\n    move-exception v0\n\n"
            "    const-string v1, \"OneOS\"\n\n"
            "    const-string v2, \"AxDialogBlurController: blur update skipped (not the dialog's thread)\"\n\n"
            "    invoke-static {v1, v2, v0}, Landroid/util/Log;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I\n\n"
            "    return-void\n" + text[end:])
    # three locals for the catch (onChange(Z) has one)
    head = text.rfind(".method ", 0, m.start())
    loc = re.compile(r"\.locals (\d+)").search(text, head)
    if not loc or loc.start() > m.start():
        sys.exit("evox_dialog_blur_thread: onChange has no .locals line")
    if int(loc.group(1)) < 3:
        text = text[:loc.start()] + ".locals 3" + text[loc.end():]
    open(hits[0], "w", encoding="utf-8").write(text)
    print("evox_dialog_blur_thread: a blur update from the wrong thread is skipped, not fatal", file=sys.stderr)
    print(os.path.relpath(hits[0], root).split(os.sep)[0])


if __name__ == "__main__":
    main(sys.argv[1])
