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
 *  - each rect at least 14 pixels from every edge of the panel (PrivacyRegionManager::AreaModeBounds: the
 *    offsets of /vendor/etc/display/privacy_regions_offsets.xml, -1 -1 +2 +2, and its DimmingWidth of 12
 *    around the area); a rect nearer an edge is removed whole. EDGE below keeps 16;
 *  - index 1 or 2 (vendor.display.enable_privacy_layers=2): the panel has two privacy areas, and all the
 *    rects of one index, over all layers, become one area (their bounding box, the smallest radius).
 *  - with a region set, the panel is private inside the areas only, also while its whole-screen mode
 *    (screen_mode "1 x") is on (S26 Ultra, 2026-11-29: a full-screen chosen app kept readable edges);
 *  - only for layers the display hardware composes: a private layer that the GPU composes (a floating
 *    window with round corners) gets nothing from its own regions.
 * Here: index 1 = the privacy shield units of a layer (notifications), index 2 = a whole private layer
 * (privacyShieldType 1, or 0x65: what LayerSnapshotBuilder gives the layers under a task leash of type 1).
 * Each layer written to the composer carries the private areas of ALL the output's layers, cut to its own
 * display frame, so a layer below a GPU-composed private window (the launcher, the wallpaper) delivers
 * that window's area.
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
int open(const char *path, int flags, ...);
long read(int fd, void *buf, unsigned long count);
int close(int fd);
int __android_log_print(int prio, const char *tag, const char *fmt, ...);

#define FE_TRANSFORM 0x40    /* LayerFECompositionState::geomLayerTransform */
#define FE_BUFFER 0x270      /* LayerFECompositionState::buffer */
#define FE_TYPE 0x5bc        /* privacyShieldType: 1 whole layer, 0x65 under one, 3 units */
#define FE_RADII 0x5d0        /* gui::CornerRadii: four corners, 16 bytes apart, each float x, y */
#define FE_UNITS 0x608       /* vector<Unit> */
#define OL_DISPLAY_FRAME 0x27c /* OutputLayerCompositionState::displayFrame */
#define OL_HWC_LAYER 0x440
#define OUT_CONTENT 0x18     /* OutputCompositionState: the layer stack space's content Rect */
#define OUT_TRANSFORM 0x80   /* OutputCompositionState::transform */
#define EDGE 16              /* pixels kept free at every edge of the panel */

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
static int cut(Rect *r, const Rect *by) { /* r = r within by; 0 if nothing is left */
    if (r->l < by->l) r->l = by->l;
    if (r->t < by->t) r->t = by->t;
    if (r->r > by->r) r->r = by->r;
    if (r->b > by->b) r->b = by->b;
    return r->r > r->l && r->b > r->t;
}
static void join(Rect *r, const Rect *with) {
    if (with->l < r->l) r->l = with->l;
    if (with->t < r->t) r->t = with->t;
    if (with->r > r->r) r->r = with->r;
    if (with->b > r->b) r->b = with->b;
}

/* The corner radius of a layer in display pixels: the smallest of its four corners (a region must not be
 * rounder than the window), by the layer's and the display's scale. 0 if it has none. */
static float corner(const char *fe, const char *os) {
    float r = *(const float *)(fe + FE_RADII);
    for (int i = 1; i < 4; i++) {
        float c = *(const float *)(fe + FE_RADII + 16 * i);
        if (c < r) r = c;
    }
    if (!(r > 0.0f) || !usable(r)) return 0.0f;
    FloatRect unit = { 0.0f, 0.0f, 100.0f, 100.0f };
    FloatRect s = transformFloatRect(fe + FE_TRANSFORM, &unit);
    FloatRect d = transformFloatRect(os + OUT_TRANSFORM, &s);
    float w = d.r - d.l;
    if (w < 0.0f) w = -w;
    if (!usable(w)) return 0.0f;
    return r * w / 100.0f;
}

/* compositionengine::OutputLayer and Output virtual calls (slots read from PrivacyShieldOverrider::apply
 * and OutputLayer::calculateOutputDisplayFrame). */
#define VCALL(obj, slot) ((void *(*)(void *))(*(void ***)(obj))[(slot) / 8])(obj)
#define OL_GET_OUTPUT 0x18
#define OL_GET_LAYER_FE 0x20
#define OL_GET_STATE 0x28
#define OUT_GET_STATE 0x118
#define OUT_LAYER_COUNT 0x160
#define OUT_LAYER_AT 0x168
#define FE_GET_STATE 0x0

void oneos_pd(void *outputLayer, const char *st, const char *fe) {
    void *hwcLayer = *(void *const *)(st + OL_HWC_LAYER);
    if (!hwcLayer) return;
    (void)fe;

    /* this OutputLayer's compositionengine::OutputLayer base, its Output */
    void *base = (char *)outputLayer + *(const long *)(*(const char *const *)outputLayer - 0x18);
    void *output = VCALL(base, OL_GET_OUTPUT);
    unsigned long count = (unsigned long)VCALL(output, OUT_LAYER_COUNT);
    if (count > 256) return;

    Rect frame = { 0, 0, 0, 0 }; /* this layer's display frame without the panel's edges, once needed */
    const char *os = 0;
    Rect rect[2];
    float radius[2];
    unsigned index[2];
    int have[2] = { 0, 0 }; /* [0]: shield units (index 1), [1]: whole layers (index 2) */
    float leash = 0.0f, window = 0.0f;

    for (unsigned long i = 0; i < count; i++) {
        void *other = ((void *(*)(void *, unsigned long))(*(void ***)output)[OUT_LAYER_AT / 8])(output, i);
        if (!other) continue;
        const char *ofe = VCALL(VCALL(other, OL_GET_LAYER_FE), FE_GET_STATE);
        if (!ofe) continue;
        int type = *(const int *)(ofe + FE_TYPE);
        if (type != 1 && type != 0x65 && type != 3) continue;
        if (!os) {
            /* Only where the composer takes privacy regions as two areas (the S26 Ultra). */
            char value[96];
            if (__system_property_get("vendor.display.enable_privacy_layers", value) != 1 || value[0] != '2') return;
            /* Not while the panel's whole-screen privacy is on (OneOSPrivacyPanel: HyperOS's global privacy,
             * a chosen app at full size): with a region the panel is private inside it only, and no region
             * can reach the panel's edges, so the edges of a full-screen app stayed readable. */
            int fd = open("/sys/class/lcd/panel/screen_mode", 0x80000 /* O_RDONLY | O_CLOEXEC */);
            if (fd >= 0) {
                char mode = 0;
                long got = read(fd, &mode, 1);
                close(fd);
                if (got == 1 && mode == '1') return;
            }
            os = VCALL(output, OUT_GET_STATE);
            const Rect *content = (const Rect *)(os + OUT_CONTENT);
            FloatRect c = { (float)content->l, (float)content->t, (float)content->r, (float)content->b };
            FloatRect p = transformFloatRect(os + OUT_TRANSFORM, &c);
            if (!usable(p.l) || !usable(p.t) || !usable(p.r) || !usable(p.b)) return;
            Rect panel = { ceili(p.l) + EDGE, ceili(p.t) + EDGE, floori(p.r) - EDGE, floori(p.b) - EDGE };
            frame = *(const Rect *)(st + OL_DISPLAY_FRAME);
            if (!cut(&frame, &panel)) return;
        }

        /* A whole private layer counts only with a buffer: the task leash itself (type 1) and the shadow or
         * dim layers under it have none, and their frames are larger than the window. The leash's corner
         * radius is the window's when the window's own layers carry none. */
        if (type != 3 && !*(void *const *)(ofe + FE_BUFFER)) {
            if (type == 1) {
                float lr = corner(ofe, os);
                if (lr > leash) leash = lr;
            }
            continue;
        }

        Rect area = *(const Rect *)((const char *)VCALL(other, OL_GET_STATE) + OL_DISPLAY_FRAME);
        if (!cut(&area, &frame)) continue;
        int k = 1;
        float r0 = 0.0f;
        if (type == 3) {
            const Unit *u = *(const Unit *const *)(ofe + FE_UNITS);
            const Unit *end = *(const Unit *const *)(ofe + FE_UNITS + 8);
            Rect units = { 0, 0, 0, 0 };
            int any = 0;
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
                FloatRect s = transformFloatRect(ofe + FE_TRANSFORM, &a); /* layer -> layer stack */
                FloatRect d = transformFloatRect(os + OUT_TRANSFORM, &s);  /* -> display */
                if (!usable(d.l) || !usable(d.t) || !usable(d.r) || !usable(d.b)) continue;
                Rect r = { floori(d.l), floori(d.t), ceili(d.r), ceili(d.b) };
                if (!cut(&r, &area)) continue;
                float ur = usable(u->radius) && u->radius > 0.0f ? u->radius : 0.0f;
                if (!any) {
                    units = r;
                    r0 = ur;
                    any = 1;
                } else {
                    join(&units, &r);
                    if (ur < r0) r0 = ur;
                }
            }
            if (!any) continue;
            area = units;
            k = 0;
        } else {
            float wr = corner(ofe, os);
            if (wr > window) window = wr;
        }
        if (!have[k]) {
            rect[k] = area;
            radius[k] = r0;
            have[k] = 1;
        } else {
            join(&rect[k], &area);
            if (r0 < radius[k]) radius[k] = r0;
        }
    }
    if (!have[0] && !have[1]) return;
    if (have[1]) radius[1] = window > 0.0f ? window : leash; /* one radius for the windows' area */

    int first = have[0] ? 0 : 1;
    int n = have[0] + have[1];
    index[0] = 1;
    index[1] = 2;
    Vec rects = { &rect[first], &rect[first] + n, &rect[first] + n };
    Vec radii = { &radius[first], &radius[first] + n, &radius[first] + n };
    Vec indices = { &index[first], &index[first] + n, &index[first] + n };
#ifdef OPD_LOG
    __android_log_print(4, "OneOSPD", "n=%d first index=%u rect=[%d,%d,%d,%d] radius=%d (window %d leash %d) frame=[%d,%d,%d,%d]",
                        n, index[first], rect[first].l, rect[first].t, rect[first].r, rect[first].b, (int)radius[first],
                        (int)window, (int)leash, frame.l, frame.t, frame.r, frame.b);
#endif
    qtiSetPrivacyRegions(hwcLayer, &rects, &radii, &indices);
}
