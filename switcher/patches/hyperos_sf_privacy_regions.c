/*
 * OneOS: HyperOS's SurfaceFlinger sends its per-layer privacy state to the Qualcomm composer as
 * privacy regions (docs/hyperos-privacy-display.md). Source of the code cave that
 * switcher/patches/hyperos_sf_privacy_regions.py puts into libsurfaceflinger.so; built by
 * scripts/build-sf-privacy-cave.sh into hyperos_sf_privacy_regions.hex (edit this file, not the hex).
 *
 * Freestanding: no libc, no data, no relocations. It is linked at its final address in the library
 * (after .plt) and calls the library's own functions at the addresses the build script gives.
 * Every offset below was read from HyperOS OS4.0.5.0.XFRMIXM Global's libsurfaceflinger.so only.
 *
 * Xiaomi's OutputLayer::qtiWritePrivacyRegionsToHWC is an empty function and writeStateToHWC has no
 * call to it. The patch replaces writeStateToHWC's call of writeCompositionTypeToHWC with a call of
 * oneos_pd_tramp, which makes that call and then runs oneos_pd for the same layer.
 *
 * What Samsung's composer wants (read from the S26 Ultra's composer service, libsdmclient, libsdmcore):
 *  - regions every frame the layer is private; a frame without them clears them; an empty list is an error;
 *  - each rect in display pixels and inside the layer's display frame;
 *  - index 1 or 2 (vendor.display.enable_privacy_layers=2): the panel has two privacy areas, and all the
 *    rects of one index, over all layers, become one area (their bounding box, the smallest radius).
 * Here: index 1 = the privacy shield units of a layer (notifications), index 2 = a whole private layer.
 */

typedef struct { int l, t, r, b; } Rect;
typedef struct { float l, t, r, b; } FloatRect;
typedef struct { const void *begin, *end, *cap; } Vec; /* libc++ std::vector, read only by the callee */

/* A privacy shield unit in LayerFECompositionState (0x48 bytes). */
typedef struct {
    int type;            /* 1 = shield */
    float alpha;
    float privacyAlpha;
    FloatRect clip;      /* layer space */
    float radius;
    FloatRect draw;      /* layer space */
    void *outline[3];
} Unit;

/* The library's own functions (addresses from the build script). */
void writeCompositionTypeToHWC(void);                                  /* OutputLayer::, PLT */
FloatRect transformFloatRect(const void *transform, const FloatRect *); /* ui::Transform::transform, PLT */
int qtiSetPrivacyRegions(void *hwcLayer, const Vec *rects, const Vec *radii, const Vec *indices);
int __system_property_get(const char *name, char *value);
int __android_log_print(int prio, const char *tag, const char *fmt, ...);

#define FE_TRANSFORM 0x40    /* LayerFECompositionState::geomLayerTransform */
#define FE_TYPE 0x5bc        /* privacyShieldType: 1 whole layer, 3 units */
#define FE_UNITS 0x608       /* vector<Unit> */
#define OL_DISPLAY_FRAME 0x27c /* OutputLayerCompositionState::displayFrame */
#define OL_HWC_LAYER 0x440
#define OUT_TRANSFORM 0x80   /* OutputCompositionState::transform */

void oneos_pd(void *outputLayer, const char *st, const char *fe);

__attribute__((naked, section(".text.tramp"))) void oneos_pd_tramp(void) {
    __asm__("paciasp\n"
            "stp x29, x30, [sp, #-16]!\n"
            "mov x29, sp\n"
            "bl writeCompositionTypeToHWC\n" /* the replaced call, arguments as they came */
            "mov x0, x19\n"                  /* OutputLayer */
            "mov x1, x20\n"                  /* its OutputLayerCompositionState */
            "mov x2, x24\n"                  /* the layer's LayerFECompositionState */
            "ldp x29, x30, [sp], #16\n"
            "autiasp\n"
            "b oneos_pd\n");
}

static int usable(float f) { return f > -100000.0f && f < 100000.0f; } /* false for NaN too */
static int floori(float f) { int i = (int)f; return (float)i > f ? i - 1 : i; }
static int ceili(float f) { int i = (int)f; return (float)i < f ? i + 1 : i; }

void oneos_pd(void *outputLayer, const char *st, const char *fe) {
    void *hwcLayer = *(void *const *)(st + OL_HWC_LAYER);
    int type = *(const int *)(fe + FE_TYPE);
    if (!hwcLayer || (type != 1 && type != 3)) return;

    /* Only where the composer takes privacy regions as two areas (the S26 Ultra). */
    char value[96];
    if (__system_property_get("vendor.display.enable_privacy_layers", value) != 1 || value[0] != '2') return;

    Rect frame = *(const Rect *)(st + OL_DISPLAY_FRAME);
    if (frame.r <= frame.l || frame.b <= frame.t) return;

    Rect rect = frame;
    float radius = 0.0f;
    unsigned index = 2;
    if (type == 3) {
        const Unit *u = *(const Unit *const *)(fe + FE_UNITS);
        const Unit *end = *(const Unit *const *)(fe + FE_UNITS + 8);
        /* OutputLayer -> getOutput() (in the virtual base) -> getState() */
        void **base = (void **)((char *)outputLayer + *(const long *)(*(const char *const *)outputLayer - 0x18));
        void **output = ((void **(*)(void *))(*(void ***)base)[0x18 / 8])(base);
        const char *os = ((const char *(*)(void *))(*(void ***)output)[0x118 / 8])(output);
        int have = 0;
        index = 1;
        for (; u != end; u++) {
            if (u->type != 1) continue;
            FloatRect a = u->draw;
            if (u->clip.r > u->clip.l && u->clip.b > u->clip.t) {
                if (u->clip.l > a.l) a.l = u->clip.l;
                if (u->clip.t > a.t) a.t = u->clip.t;
                if (u->clip.r < a.r) a.r = u->clip.r;
                if (u->clip.b < a.b) a.b = u->clip.b;
            }
            if (!(a.r > a.l && a.b > a.t)) continue;
            FloatRect s = transformFloatRect(fe + FE_TRANSFORM, &a); /* layer -> layer stack */
            FloatRect d = transformFloatRect(os + OUT_TRANSFORM, &s); /* -> display */
            if (!usable(d.l) || !usable(d.t) || !usable(d.r) || !usable(d.b)) continue;
            Rect r = { floori(d.l), floori(d.t), ceili(d.r), ceili(d.b) };
            if (r.l < frame.l) r.l = frame.l;
            if (r.t < frame.t) r.t = frame.t;
            if (r.r > frame.r) r.r = frame.r;
            if (r.b > frame.b) r.b = frame.b;
            if (r.r <= r.l || r.b <= r.t) continue;
            float ur = usable(u->radius) && u->radius > 0.0f ? u->radius : 0.0f;
            if (!have) {
                rect = r;
                radius = ur;
                have = 1;
            } else {
                if (r.l < rect.l) rect.l = r.l;
                if (r.t < rect.t) rect.t = r.t;
                if (r.r > rect.r) rect.r = r.r;
                if (r.b > rect.b) rect.b = r.b;
                if (ur < radius) radius = ur;
            }
        }
        if (!have) return;
    }

    Vec rects = { &rect, &rect + 1, &rect + 1 };
    Vec radii = { &radius, &radius + 1, &radius + 1 };
    Vec indices = { &index, &index + 1, &index + 1 };
#ifdef OPD_LOG
    __android_log_print(4, "OneOSPD", "type=%d index=%u rect=[%d,%d,%d,%d] radius=%d frame=[%d,%d,%d,%d]", type, index,
                        rect.l, rect.t, rect.r, rect.b, (int)radius, frame.l, frame.t, frame.r, frame.b);
#endif
    qtiSetPrivacyRegions(hwcLayer, &rects, &radii, &indices);
}
