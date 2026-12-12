"""Telecom's resources APK outside its module, for Android 17 guests on One UI 8 phones (0.5.59).

Android 17 keeps Telecom's resources APK (com.android.server.telecom.resources, TelecomServiceResources) in the
com.android.telephonycore module, and TelecomResourceId.getTelecomContext keeps only a resolver match whose
sourceDir starts with "/apex/com.android.telephonycore/". One UI 8 has no telephonycore module, so its apexd never
lists it and the guest's package manager never installs the module's apps; guest_prepare.sh puts them in
system/priv-app instead (Telecom apps). Their sourceDir is then /system/priv-app/..., the filter dropped the match,
every resource id came out 0 and system_server died binding TelecomService (S22 Ultra Evolution X 48fc918a on
0.5.58-evoxtest2: "Resources$NotFoundException: String resource ID #0x0"). The filter's prefix becomes "/": the one
APK that answers the resources intent is taken wherever it is (a phone with the module installs only that copy).

Patches service-telecom.jar (scripts/patch-built-jar.sh). Prints the smali_* directories it changed.
"""
import os
import re
import sys

# Any register: Evolution X's build loads the prefix into v1, Infinity-X/LineageOS/PixelOS's into v0 (0.5.71).
OLD = re.compile(r'^(    const-string [vp]\d+, )"/apex/com\.android\.telephonycore/"$', re.M)
NEW = re.compile(r'^    const-string [vp]\d+, "/"$', re.M)


def main(root):
    hits = [os.path.join(d, f) for d, _, fs in os.walk(root) for f in fs
            if os.path.join(d, f).endswith(os.path.join("com", "android", "server", "telecom", "TelecomResourceId.smali"))]
    if len(hits) != 1:
        sys.exit("a16_telecom_resources: TelecomResourceId.smali found %d times" % len(hits))
    text = open(hits[0], encoding="utf-8").read()
    head = text.find(" synthetic lambda$getTelecomContext$0(Landroid/content/pm/ResolveInfo;)Z")
    if head < 0:
        sys.exit("a16_telecom_resources: lambda$getTelecomContext$0 not found")
    end = text.find(".end method", head)
    body = text[head:end]
    if NEW.search(body) and not OLD.search(body):
        print("a16_telecom_resources: already patched", file=sys.stderr)
        return
    if len(OLD.findall(body)) != 1:
        sys.exit("a16_telecom_resources: the module prefix is not in the filter as expected")
    text = text[:head] + OLD.sub(r'\1"/"', body, count=1) + text[end:]
    open(hits[0], "w", encoding="utf-8").write(text)
    print("a16_telecom_resources: Telecom's resources APK is taken wherever it is installed", file=sys.stderr)
    print(os.path.relpath(hits[0], root).split(os.sep)[0])


if __name__ == "__main__":
    main(sys.argv[1])
