"""Keep NR capability in RILUtils.convertHalRadioCapability when Samsung's rild omits it.

Samsung Exynos rild (libsec-ril.so) omits RadioAccessFamily.NR (0x100000) from
IRadioModem.getRadioCapability (returning raf=0x3FFFE -> rat=0x1D387), even when
the modem supports 5G (IRadioConfig.getPhoneCapability reports NSA+SA).
Phone.updateAllowedNetworkTypes() then intersects getEffectiveAllowedNetworkTypes()
with getRadioAccessFamily(), masking NR bit 19 (0x80000) out of every
SET_ALLOWED_NETWORK_TYPES_BITMAP and locking the modem to 4G-only.

Patching both HIDL and AIDL RILUtils.convertHalRadioCapability overloads to OR
NETWORK_TYPE_BITMASK_NR (0x80000) into non-zero converted bitmasks keeps NR
eligible while leaving convertHalNetworkTypeBitMask untouched (so selecting
4G-only in settings still clears NR cleanly).

Usage: guest_radio_cap_nr.py <smali root dir>
Prints the smali_* directories (dex files) it changed, one per line.
"""
import os
import re
import sys

CLASS = "com/android/internal/telephony/RILUtils.smali"
METHODS = (
    re.compile(
        r"^\.method public static (?:\S+ )?convertHalRadioCapability\("
        r"Landroid/hardware/radio/V1_0/RadioCapability;"
        r"Lcom/android/internal/telephony/RIL;\)"
        r"Lcom/android/internal/telephony/RadioCapability;$"
    ),
    re.compile(
        r"^\.method public static (?:\S+ )?convertHalRadioCapability\("
        r"Landroid/hardware/radio/modem/RadioCapability;"
        r"Lcom/android/internal/telephony/RIL;\)"
        r"Lcom/android/internal/telephony/RadioCapability;$"
    ),
)
CONV_CALL = "    invoke-static {v0}, Lcom/android/internal/telephony/RILUtils;->convertHalNetworkTypeBitMask(I)I"
MARK = "oneos_rc_nr"


def patch_method(lines: list[str], start: int, end: int, tag_id: int) -> bool:
    body = lines[start:end]
    # Look for convertHalNetworkTypeBitMask followed (ignoring blank/.line) by move-result vR
    call_idxs = [k for k in range(start, end) if lines[k] == CONV_CALL]
    if len(call_idxs) != 1:
        sys.exit(f"RILUtils: expected 1 convertHalNetworkTypeBitMask call in convertHalRadioCapability#{tag_id}")
    k = call_idxs[0] + 1
    while k < end and (lines[k].strip() == "" or lines[k].strip().startswith(".")):
        k += 1
    m = re.match(r"^\s*move-result ([vp]\d+)$", lines[k])
    if not m:
        sys.exit(f"RILUtils: expected move-result after convertHalNetworkTypeBitMask in #{tag_id}")
    rat_reg = m.group(1)

    # Also verify v0 is safe to use as scratch right after move-result (v0 held raw raf and
    # is immediately overwritten by either log StringBuilder or new-instance v0, RadioCapability).
    if rat_reg == "v0":
        sys.exit(f"RILUtils: unexpected rat register v0 in #{tag_id}")
    _ = body
    label = f"{MARK}_{tag_id}"
    inject = [
        "",
        "    # OneOS: Samsung Exynos rild omits NR from GET_RADIO_CAPABILITY (guest_radio_cap_nr.py).",
        f"    if-eqz {rat_reg}, :{label}",
        "",
        "    const/high16 v0, 0x80000",
        "",
        f"    or-int/2addr {rat_reg}, v0",
        "",
        f"    :{label}",
    ]
    lines[k + 1:k + 1] = inject
    return True


def main(root: str) -> None:
    changed: set[str] = set()
    for d in sorted(os.listdir(root)):
        path = os.path.join(root, d, CLASS)
        if not (d.startswith("smali") and os.path.isfile(path)):
            continue
        text = open(path, encoding="utf-8").read()
        if MARK in text:
            sys.exit(f"{d}/{CLASS}: already patched")
        lines = text.split("\n")
        patched_here = 0
        for tag_id, header_re in enumerate(METHODS):
            heads = [k for k, l in enumerate(lines) if header_re.match(l)]
            if not heads:
                continue
            if len(heads) != 1:
                sys.exit(f"{d}/{CLASS}: convertHalRadioCapability overload {tag_id} found {len(heads)} times")
            i = heads[0]
            end = next(k for k in range(i, len(lines)) if lines[k] == ".end method")
            if patch_method(lines, i, end, tag_id):
                patched_here += 1
        if patched_here:
            if patched_here != len(METHODS):
                sys.exit(f"{d}/{CLASS}: expected {len(METHODS)} overloads, patched {patched_here}")
            with open(path, "w", encoding="utf-8", newline="\n") as f:
                f.write("\n".join(lines))
            changed.add(d)
            print(f"{d}/{CLASS}: convertHalRadioCapability keeps NR bitmask (0x80000)", file=sys.stderr)
    if not changed:
        sys.exit("RILUtils not found")
    for d in sorted(changed):
        print(d)


if __name__ == "__main__":
    main(sys.argv[1])
