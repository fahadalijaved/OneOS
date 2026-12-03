FoldOneUI95SystemUIChips.apk: a static RRO for One UI 9.5's SystemUI on the Fold8 / F8U inner screen (sw600dp): the
status bar chips (Dynamic Island player, ongoing activity chip) about 25% larger; the S26 Ultra build has no
large-screen sizes for them. guest_prepare.sh mounts it with the Fold8 framework RRO (product/overlay).
Build: aapt2 compile + link against the image's SystemUI (-I), zipalign -p 4, apksigner (any key: a static product RRO).
