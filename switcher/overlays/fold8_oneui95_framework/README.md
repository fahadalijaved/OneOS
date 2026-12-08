Fold8OneUI95Framework.apk (set oneui95-f8): the Galaxy Z Fold8's (SM-F971) framework RRO for One UI 9.5, first a binary
from the Fold8 One UI 9.5 pull request (r24), here as source: every value of that APK as aapt2 dumps it (cutouts:
inner camera circle at 243.05 dp, top 6.86, r 14.86; cover 26.67 x 39.62 dp; status bar 110 px, sw580dp 39 dp
portrait / 105 px landscape; camera margins top 23 (sw580dp 18) / side 16 / bottom 10 px; corner padding 32 px; nav
bar bools at sw568dp; device states 0 CLOSED, 1 TENT, 2 HALF_OPENED, 3 OPENED), plus
config_deviceStatesToReverseDefaultDisplayRotationAroundZAxis 2, 3: the inner panel is mounted at 270, as the F8U's
(switcher/overlays/f8u_oneui95_framework, r10), and opened the screen turned to the side opposite the phone's
(reports d89e341c918e91c7-95ec47cc and 08a69b15807f0554-b828825c).
guest_prepare.sh mounts it on profile f8 (the F8U gets F8UOneUI95Framework.apk).
Build: apktool b, zipalign -p 4, apksigner (any key: a static product RRO). Check with aapt2 dump resources that
the package is com.oneos.overlay.fold8.oneui95, the overlay targets android, is static, priority 99.
