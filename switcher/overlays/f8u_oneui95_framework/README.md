F8UOneUI95Framework.apk: Josh's Fold8 One UI 9.5 framework RRO (Fold8OneUI95Framework.apk, set oneui95-f8) with the
Z Fold F8U's own panel values, read on the owner's F8U (SM-F976B, F976BXXU3AZJ8, One UI 9.0) on 2026-12-02 from
/product/overlay/framework-res__q8qxxx__auto_generated_rro_product.apk and framework-res.apk:
inner camera cutout (UDC) circle at 192.67 dp, top 7.33, r 13.67; cover cutout 23.33 x 36 dp; status bar 113 px
portrait, 30 dp landscape (stock, no inner override); camera margins top 22 / side 18 / bottom 10 px; corner padding
36 px; nav bar bools at sw523dp (the F8U's); device states as the Fold8's (0 CLOSED, 1 TENT, 2 HALF_OPENED, 3 OPENED).
guest_prepare.sh mounts it instead of the Fold8 one on profile f8u.
Build: apktool b, zipalign -p 4, apksigner (any key: a static product RRO).
