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
 *
 * The notifications' area follows the cards frame by frame. A still area is the cards' own, with their
 * corner radius. While it moves, the area sent is that of this frame joined with those of the last
 * debug.oneos.pd.trail frames (1 if unset) and with where its edges will be in debug.oneos.pd.lead frames
 * (2 if unset) at the speed of the last three frames: it grows and shrinks evenly with the move, and 0
 * and 0 send the exact area. The composer got an exact rect with every frame of a swipe (SDM
 * PrivacyRegionMgr, S26 Ultra, 2026-12-03) and the owner still read the card from the side while it
 * moved; with lead 2 and trail 1 he called it better, and still a little behind a fast swipe (4 and 2
 * were tried live, not judged). These defaults are the build he kept. Everything below is optional, off
 * unless its property is set, and was either not liked or not judged on the phone.
 * With debug.oneos.pd.steady=1 (0 if unset) the area of a move does not slide: from the frame the
 * cards start to move it only grows, over every place they were in and the place they are heading for
 * (the lead), in steps of 32 pixels, and it is the cards' exact area again once they held still for two
 * frames. So the panel gets few changes of the area during a move, not one per frame, and the area is
 * never behind the cards (owner, 2026-12-03, of the sliding area: "it doesnt follow properly. not
 * instant follow"). It was the default for one build and the owner liked it less than the sliding area
 * ("i dont like this tracking ... so bad"), which is the default again. debug.oneos.pd.motion=1 (0 if
 * unset) is a coarse fallback instead:
 * while the area moves, a band over the panel's width at the cards' rows (a sideways move) or the whole
 * panel (any other).
 * Corners: an area has one radius, the cards' (also while they move and while the area is wider than
 * them). With debug.oneos.pd.corner=1 (0 if unset) the radius is 0 for an area whose cards the panel's
 * edge, the edge inset or a clip of the view really cut on some side, and for the coarse fallback's band:
 * with the cards' radius that area is round where a card half off the screen is cut straight, and the
 * text there could be read (owner, 2026-12-03: "it still curves at the end"). The rule ran in two builds
 * together with other changes the owner did not keep (a build that sent every moving area square: "cover
 * shape is too instant looks off"); in this form it has not run on the phone.
 * debug.oneos.pd_edge: the pixels kept free at the panel's edges (16 if unset, for the vendor's
 * privacy_regions_offsets.xml with DimmingWidth 12). With ONEOS_PD_EDGE=1 the session scripts bind a copy
 * with a smaller DimmingWidth and set this to that width + 2; off unless asked for.
 * These properties are read again every quarter second, so they can be set while a session runs.
 * The state for this is in OneOSState, in bytes the patch tool adds to the end of the library's .bss;
 * SurfaceFlinger writes layers to the composer on its main thread only.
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

/* What is kept between frames (zero at start: .bss). */
#define HIST 8
typedef struct {
    void *output;  /* the Output this is about: the first one seen (the phone's own display) */
    Rect last;     /* the notifications' area of the frame before */
    Rect anchor;   /* that area when it last held still */
    Rect send;     /* this frame: the area with its lead and trail */
    Rect grow;     /* steady: everything the area covered since it began to move */
    int valid;     /* last, anchor and send are set */
    int mode;      /* this frame, for the fallback: 0 the area, 1 a band over the panel's width, 2 the panel */
    int foreign;   /* frames of another Output since the last of output's */
    int lead, trail, coarse, corner, edge; /* debug.oneos.pd.lead, .trail, .motion, .corner, debug.oneos.pd_edge */
    int steady;    /* debug.oneos.pd.steady */
    int growing;   /* grow is set: the area is moving, or stopped less than two frames ago */
    int still;     /* frames the area has held still */
    int whole;     /* the panel's whole-screen privacy is on (screen_mode) */
    int read;      /* the properties and screen_mode were read once */
    int moved;     /* this frame's area is not the one of the frame before */
    int head, count; /* hist: where the next area goes, how many are in it */
    long long at;  /* when they were read (systemTime, ns) */
    Rect hist[HIST]; /* the areas of the frames before, a ring */
} OneOSState;
extern OneOSState oneos_pd_state; /* address from the build script */

/* The library's own functions (addresses from the build script). */
void writeCompositionTypeToHWC(void);                                  /* OutputLayer::, PLT */
FloatRect transformFloatRect(const void *transform, const FloatRect *); /* ui::Transform::transform, PLT */
int qtiSetPrivacyRegions(void *hwcLayer, const Vec *rects, const Vec *radii, const Vec *indices);
int __system_property_get(const char *name, char *value);
int open(const char *path, int flags, ...);
long read(int fd, void *buf, unsigned long count);
int close(int fd);
long long systemTime(int clock); /* libutils, PLT */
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
#define EDGE 16              /* pixels kept free at every edge of the panel, unless debug.oneos.pd_edge says */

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

static int near(int a, int b) { int d = a - b; return d >= -2 && d <= 2; }

/* Where an edge at e will be in `lead` frames, when it was at `old` k frames ago. */
static int ahead(int e, int old, int lead, int k) {
    int d = (e - old) * lead / k;
    if (d > 600) d = 600;
    if (d < -600) d = -600;
    return e + d;
}

/* Once per frame (for the first layer of the output that goes to the composer): what to send for the
 * notifications' area `now` (0 = there is none in this frame). */
static void guard(OneOSState *s, void *output, const Rect *now, const Rect *panel) {
    if (!s->output) s->output = output;
    if (s->output != output) {
        /* Another display's frames (a screen recording) come between this one's; an Output that was
         * replaced never comes again, and then the new one is taken. */
        if (++s->foreign > 240) {
            s->output = output;
            s->foreign = 0;
            s->valid = 0;
            s->mode = 0;
            s->count = 0;
        }
        return;
    }
    s->foreign = 0;
    if (!now) {
        s->valid = 0;
        s->mode = 0;
        s->moved = 0;
        s->count = 0;
        s->growing = 0;
        return;
    }
    if (!s->valid) {
        s->count = 0;
        s->growing = 0;
        s->still = 2;
    }
    s->send = *now;
    int same = s->valid &&
               now->l == s->last.l && now->t == s->last.t && now->r == s->last.r && now->b == s->last.b;
    if (!s->valid || same) {
        if (s->still < 2) s->still++;
        if (!s->growing || s->still >= 2) {
            s->anchor = *now; /* new, or it held still */
            s->mode = 0;
            s->moved = 0;
            s->growing = 0;
        } else {
            s->send = s->grow; /* one still frame within a move: the grown area stays */
            s->moved = 1;
        }
    } else {
        s->still = 0;
        s->moved = 1;
        /* the frames to come: each edge at the speed of the last three frames, outwards only */
        int k = s->count < 3 ? s->count : 3;
        Rect to = *now;
        if (k > 0 && s->lead > 0) {
            const Rect *old = &s->hist[(s->head + HIST - k) % HIST];
            to.l = ahead(now->l, old->l, s->lead, k);
            to.t = ahead(now->t, old->t, s->lead, k);
            to.r = ahead(now->r, old->r, s->lead, k);
            to.b = ahead(now->b, old->b, s->lead, k);
        }
        if (s->steady) {
            if (!s->growing) {
                s->grow = s->last; /* where the cards stood */
                s->growing = 1;
            }
            join(&s->grow, now);
            join(&s->grow, &to);
            /* outwards to a 32 pixel grid: the area changes at every 32nd pixel of the move only */
            s->grow.l &= ~31;
            s->grow.t &= ~31;
            s->grow.r = (s->grow.r + 31) & ~31;
            s->grow.b = (s->grow.b + 31) & ~31;
            cut(&s->grow, panel);
            s->send = s->grow;
        } else {
            /* the frames before: the area is still where the picture of those frames has the cards */
            for (int i = 1; i <= s->trail && i <= s->count; i++) join(&s->send, &s->hist[(s->head + HIST - i) % HIST]);
            join(&s->send, &to);
            cut(&s->send, panel);
        }
        if (near(now->l, s->anchor.l) && near(now->t, s->anchor.t) && near(now->r, s->anchor.r) &&
            near(now->b, s->anchor.b)) {
            s->mode = 0;  /* within two pixels of where it stood */
        } else {
            s->mode = near(now->t, s->anchor.t) && near(now->b, s->anchor.b) ? 1 : 2;
        }
    }
    s->hist[s->head] = *now;
    s->head = (s->head + 1) % HIST;
    if (s->count < HIST) s->count++;
    s->last = *now;
    s->valid = 1;
}

/* A small number from a system property; def if it is not set or not a number. */
static int number(const char *name, int def, int max) {
    char value[96];
    int n = __system_property_get(name, value);
    if (n < 1 || n > 2) return def;
    int v = 0;
    for (int i = 0; i < n; i++) {
        if (value[i] < '0' || value[i] > '9') return def;
        v = v * 10 + (value[i] - '0');
    }
    return v > max ? max : v;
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
    Rect panel = { 0, 0, 0, 0 }; /* the panel without its edges */
    OneOSState *state = &oneos_pd_state;
    int start = -1;              /* 1: this layer is the output's first that goes to the composer */
    const char *os = 0;
    Rect rect[2];
    float radius[2];
    unsigned index[2];
    int have[2] = { 0, 0 }; /* [0]: shield units (index 1), [1]: whole layers (index 2) */
    int clipped = 0;        /* a shield unit is cut: by its view's clip, the panel's edge or the edge inset */
    float leash = 0.0f, window = 0.0f;

    for (unsigned long i = 0; i < count; i++) {
        void *other = ((void *(*)(void *, unsigned long))(*(void ***)output)[OUT_LAYER_AT / 8])(output, i);
        if (!other) continue;
        if (start < 0) {
            const char *ost = VCALL(other, OL_GET_STATE);
            if (ost && *(void *const *)(ost + OL_HWC_LAYER)) start = ost == st;
        }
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
             * can reach the panel's edges, so the edges of a full-screen app stayed readable. The node and
             * the tuning properties are read at most every quarter second: the display driver logs every
             * read of the node, four lines a frame before (S26 Ultra, 2026-12-03). */
            long long t = systemTime(1 /* SYSTEM_TIME_MONOTONIC */);
            if (!state->read || t - state->at > 250000000LL || t < state->at) {
                int fd = open("/sys/class/lcd/panel/screen_mode", 0x80000 /* O_RDONLY | O_CLOEXEC */);
                state->whole = 0;
                if (fd >= 0) {
                    char mode = 0;
                    long got = read(fd, &mode, 1);
                    close(fd);
                    state->whole = got == 1 && mode == '1';
                }
                state->lead = number("debug.oneos.pd.lead", 2, 12);
                state->trail = number("debug.oneos.pd.trail", 1, HIST);
                state->coarse = number("debug.oneos.pd.motion", 0, 1);
                state->corner = number("debug.oneos.pd.corner", 0, 1);
                state->steady = number("debug.oneos.pd.steady", 0, 1);
                state->edge = number("debug.oneos.pd_edge", EDGE, 64);
                state->at = t;
                state->read = 1;
            }
            if (state->whole) {
                if (start == 1) guard(state, output, 0, &panel);
                return;
            }
            os = VCALL(output, OUT_GET_STATE);
            const Rect *content = (const Rect *)(os + OUT_CONTENT);
            FloatRect c = { (float)content->l, (float)content->t, (float)content->r, (float)content->b };
            FloatRect p = transformFloatRect(os + OUT_TRANSFORM, &c);
            if (!usable(p.l) || !usable(p.t) || !usable(p.r) || !usable(p.b)) return;
            panel.l = ceili(p.l) + state->edge;
            panel.t = ceili(p.t) + state->edge;
            panel.r = floori(p.r) - state->edge;
            panel.b = floori(p.b) - state->edge;
            frame = *(const Rect *)(st + OL_DISPLAY_FRAME);
            if (!cut(&frame, &panel)) frame.r = frame.l; /* nothing of this layer; the guard still runs */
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
        if (!cut(&area, type == 3 ? &panel : &frame)) continue;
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
                    /* half a pixel: the clip of a whole card is its own bounds, rounded */
                    if (u->clip.l > a.l + 0.5f || u->clip.t > a.t + 0.5f || u->clip.r < a.r - 0.5f ||
                        u->clip.b < a.b - 0.5f)
                        clipped = 1;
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
                if (r.l < area.l || r.t < area.t || r.r > area.r || r.b > area.b) clipped = 1;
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
    /* The notifications' area is the same in every layer's call of one frame (cut to the panel only). */
    if (start == 1) guard(state, output, have[0] ? &rect[0] : 0, &panel);
    if (have[0]) {
        if (state->output == output && state->valid) {
            if (state->coarse && state->mode) {
                clipped = 1; /* a band or the whole panel, not the cards' shape */
                rect[0].l = panel.l;
                rect[0].r = panel.r;
                if (state->mode == 2) {
                    rect[0].t = panel.t;
                    rect[0].b = panel.b;
                } else {
                    rect[0].t = state->anchor.t - 2;
                    rect[0].b = state->anchor.b + 2;
                    cut(&rect[0], &panel);
                }
            } else if (state->send.r > state->send.l && state->send.b > state->send.t) {
                join(&rect[0], &state->send);
            }
        }
        if (clipped && state->corner) radius[0] = 0.0f;
        if (!cut(&rect[0], &frame)) have[0] = 0;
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
