"""ColorOS: the fingerprint enrolment total is 20 where OPPO's vendor command gets no answer (0.5.57).

ColorOS 17's Settings asks OplusFingerprintManager for the total enrolment steps before it shows progress
(FingerprintServiceExtImpl.getEnrollmentTotalTimes -> FingerprintServiceProviderExtImpl, vendor command 0x3f2 to OPPO's
fingerprint HAL). A Galaxy's HAL does not know that command and the answer is -1; Settings then took every
onEnrollmentProgress as "remaining invalid" and never moved the ring, so no fingerprint could be added (A36,
colorosfp2, 2026-12-01: "startEnrollment total -1", progress 100, 74, 65 ... each rejected). A Galaxy's sensor counts
an enrolment down from 100, which coloros_fp_enroll_steps.py turns into ColorOS's 20 steps, so a total that is not
positive becomes 20 (OPPO's sensors count about 20 touches; Settings' rings hold 21 inner steps); a real answer is kept.
In oplus-services.jar. A jar without the method, or already patched, is left alone.

Usage: coloros_fp_enroll_total.py <smali root dir>
Prints the smali_* directories it changed, one per line.
"""
import glob
import os
import sys

REL = os.path.join("com", "android", "server", "biometrics", "sensors", "fingerprint", "aidl",
                   "FingerprintServiceProviderExtImpl.smali")
CALL = ("invoke-direct {p0, v1, v0}, Lcom/android/server/biometrics/sensors/fingerprint/aidl/"
        "FingerprintServiceProviderExtImpl;->sendFingerprintCmdAndMonitor(I[B)I")
MARK = ":oneos_fp_total_ok"


def main(root):
    hits = glob.glob(os.path.join(root, "smali*", REL))
    if len(hits) != 1:
        print("coloros_fp_enroll_total: no FingerprintServiceProviderExtImpl; left alone", file=sys.stderr)
        return
    path = hits[0]
    text = open(path, encoding="utf-8").read()
    if MARK in text:
        print("coloros_fp_enroll_total: already patched", file=sys.stderr)
        return
    start = text.find(".method public getEnrollmentTotalTimes(I)I")
    end = text.find(".end method", start)
    if start < 0 or end < 0:
        print("coloros_fp_enroll_total: no getEnrollmentTotalTimes; left alone", file=sys.stderr)
        return
    body = text[start:end]
    i = body.find(CALL)
    j = body.find("move-result v0", i)
    k = body.find("return v0", j)
    if i < 0 or j < 0 or k < 0 or "const/16 v1, 0x3f2" not in body:
        sys.exit("coloros_fp_enroll_total: getEnrollmentTotalTimes has another shape")
    insert = ("    # OneOS: a Galaxy's HAL does not answer OPPO's 0x3f2; its enrolment is 20 steps "
              "(coloros_fp_enroll_total.py, coloros_fp_enroll_steps.py).\n"
              f"    if-gtz v0, {MARK}\n\n    const/16 v0, 0x14\n\n    {MARK}\n")
    body = body[:k] + insert + "    " + body[k:].lstrip()
    open(path, "w", encoding="utf-8").write(text[:start] + body + text[end:])
    print("coloros_fp_enroll_total: enrolment total 20 where the vendor command gets no answer", file=sys.stderr)
    print(os.path.relpath(path, root).split(os.sep)[0])


if __name__ == "__main__":
    main(sys.argv[1])
