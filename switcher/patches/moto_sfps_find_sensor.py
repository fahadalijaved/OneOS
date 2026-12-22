#!/usr/bin/env python3
"""Side fingerprint FindSensor enrolment fix in Motorola's Settings (SettingsMoto, Hello UI 17).

On side-mounted fingerprint sensors (SFPS, e.g. Galaxy Z Fold8 Ultra), FingerprintEnrollFindSensor
uses a non-Lottie view for the sensor hint. After the first touch succeeds (onEnrollmentProgressChange
sets mFoundSensor = true and cancels the FindSensor sidecar), onEnrollmentError(5, CANCELED) calls
showSuccessAnimation(0.0f) and returns, expecting mSuccessAnimationListener.onAnimationEnd() to call
proceedToEnrolling(false). Because mAnimationView is null or not a LottieAnimationView,
showSuccessAnimation() silently returns without ever calling proceedToEnrolling(false), leaving the
user stuck on the FindSensor screen forever.

When mAnimationView is absent or not a LottieAnimationView, showSuccessAnimation(F)V now calls
proceedToEnrolling(false) directly; devices with a LottieAnimationView keep the original animation
and listener untouched.

Usage: moto_sfps_find_sensor.py <smali root dir>
Prints the smali_* directory (dex file) it changed.
"""
import os
import re
import sys

REL = os.path.join(
    "com", "android", "settings", "biometrics", "fingerprint", "FingerprintEnrollFindSensor.smali"
)
CLS = "Lcom/android/settings/biometrics/fingerprint/FingerprintEnrollFindSensor;"
MARK = "# OneOS: moto_sfps_find_sensor"
HEAD = ".method private showSuccessAnimation(F)V"


def find(root):
    hits = [
        os.path.join(root, d, REL)
        for d in sorted(os.listdir(root))
        if d.startswith("smali") and os.path.isfile(os.path.join(root, d, REL))
    ]
    if len(hits) != 1:
        sys.exit(f"moto_sfps_find_sensor: FingerprintEnrollFindSensor found {len(hits)} times (1 expected)")
    return hits[0]


def main(root):
    if not os.path.isdir(root):
        sys.exit(__doc__)
    path = find(root)
    text = open(path, encoding="utf-8").read()
    if MARK in text:
        sys.exit("moto_sfps_find_sensor: already patched")
    if text.count(HEAD) != 1:
        sys.exit("moto_sfps_find_sensor: showSuccessAnimation(F)V not found once")
    start = text.index(HEAD)
    end = text.index(".end method", start)
    body = text[start:end]

    if f"{CLS}->proceedToEnrolling(Z)V" in body:
        sys.exit("moto_sfps_find_sensor: showSuccessAnimation already calls proceedToEnrolling")

    # Match the LottieAnimationView branch ending in resumeAnimation() followed by the skip label
    # and return-void (register names preserved, label matched dynamically).
    pat = re.compile(
        r"(    invoke-virtual \{v\d+\}, Lcom/airbnb/lottie/LottieAnimationView;->resumeAnimation\(\)V\n"
        r"\n"
        r")(    :cond_\d+\n"
        r"    return-void\n)$"
    )
    if (
        f"{CLS}->mAnimationView:Landroid/widget/ImageView;" not in body
        or "Lcom/airbnb/lottie/LottieAnimationView;" not in body
        or not pat.search(body)
    ):
        sys.exit("moto_sfps_find_sensor: showSuccessAnimation is not in the expected shape")

    # Verify .locals >= 2 so v1 is available for const/4 v1, 0x0 in the fallback branch.
    loc = re.search(r"^\s+\.locals\s+(\d+)\s*$", body, re.MULTILINE)
    if not loc or int(loc.group(1)) < 2:
        sys.exit("moto_sfps_find_sensor: showSuccessAnimation needs .locals >= 2")

    new_body = pat.sub(
        r"\1"
        r"    return-void\n\n"
        r"\2",
        body,
        count=1,
    )
    # Replace the final return-void right after the skip label with proceedToEnrolling(false).
    tail = "    return-void\n"
    if not new_body.endswith(tail):
        sys.exit("moto_sfps_find_sensor: unexpected method tail")
    new_body = (
        new_body[: -len(tail)]
        + f"    {MARK}: SFPS layouts have no LottieAnimationView, so proceed directly to enrolling\n"
        + "    const/4 v1, 0x0\n\n"
        + f"    invoke-direct {{p0, v1}}, {CLS}->proceedToEnrolling(Z)V\n\n"
        + "    return-void\n"
    )

    text = text[:start] + new_body + text[end:]
    open(path, "w", encoding="utf-8", newline="\n").write(text)
    print(
        "moto_sfps_find_sensor: FingerprintEnrollFindSensor.showSuccessAnimation proceeds when LottieAnimationView is absent",
        file=sys.stderr,
    )
    print(os.path.relpath(path, root).split(os.sep)[0])


if __name__ == "__main__":
    main(*sys.argv[1:2] or [""])
