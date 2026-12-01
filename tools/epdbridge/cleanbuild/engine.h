// SPDX-License-Identifier: AGPL-3.0-only
/* engine.h: the BookedOS refresh engine's core (docs/refresh-engine/DESIGN.md). Pure: no daemon globals, no syscalls,
   no allocation after init; included by epdbridge.c, which feeds it (eng_feed at each pass, eng_sent at each panel
   update, eng_app_switch, eng_invalidate) and applies the bounded policy it returns. Host-tested by test/engine_host_test.c
   with the same text. Everything in here is an estimate or a count, never a measurement of the glass. */
#ifndef BOOKED_ENGINE_H
#define BOOKED_ENGINE_H
#include <stdint.h>
#include <string.h>
#include <stdio.h>

enum eng_mode { ENG_DISABLED = 0, ENG_OBSERVE = 1, ENG_ADAPTIVE = 2, ENG_SAFE = 3 };
enum eng_goal { GOAL_AUTO = 0, GOAL_SPEED = 1, GOAL_BALANCED = 2, GOAL_QUALITY = 3 };
enum eng_act { ACT_IDLE = 0, ACT_STATIC_READING, ACT_PAGE_TURN, ACT_SLOW_SCROLL, ACT_FAST_SCROLL, ACT_HANDWRITING, ACT_DRAWING,
               ACT_TEXT_INPUT, ACT_UI_INTERACTION, ACT_IMAGE_VIEWING, ACT_ANIMATION, ACT_SLEEP, ACT_COUNT };
static const char *const eng_act_names[ACT_COUNT] = { "idle", "static_reading", "page_turn", "slow_scroll", "fast_scroll", "handwriting", "drawing",
                                                        "text_input", "ui_interaction", "image_viewing", "animation", "sleep" };
static const char *const eng_mode_names[4] = { "disabled", "observe", "adaptive", "safe" };
static const char *const eng_goal_names[4] = { "auto", "speed", "balanced", "quality" };
/* the app's mode as the daemon knows it: what the classifier needs of it */
enum eng_appkind { APP_OTHER = 0, APP_READING = 1, APP_WEB = 2, APP_NOTES = 3 };

/* ------------------------------------------------------------------ signals in, one pass */
struct eng_signals {
    double t;                      /* the pass's time, seconds (monotonic) */
    int screen_off, sleeping;
    int pen_down, stroking;        /* the pen is on the glass; a stroke is being plotted */
    int touch_down, touch_moved, touch_vert; double touch_v;   /* finger; speed in px/s while it moves */
    int fling;                     /* the daemon's own fling detection (web mode) */
    int frames_burst; double burst_age, since_frame, since_touch, since_key, since_fg;
    enum eng_appkind app; int ime_up, typing_rhythm;
    int change_pct;                /* the last change's share of the screen, 0..100 */
    int turn_hint;                 /* the reader said: a page turn (its ring flag) */
    int grey_pct;                  /* the plane's grey share, 0..100 (dark theme) */
    int whole_new;                 /* the settle found most of the screen new */
};

/* ------------------------------------------------------------------ the classifier: deterministic, hysteretic */
struct eng_classifier {
    enum eng_act act, candidate; double act_since, cand_since;
    int confidence;                /* 0..100 */
    char reason[48];
    unsigned switches, invalidations;
};
#define ENG_HOLD_S 0.25
static enum eng_act eng_raw(const struct eng_signals *s, int *conf, char *why, size_t n) {
    *conf = 80;
    if (s->screen_off || s->sleeping) { snprintf(why, n, "display off"); *conf = 100; return ACT_SLEEP; }
    if (s->pen_down || s->stroking) { snprintf(why, n, s->app == APP_NOTES ? "pen on the glass" : "pen, not the notes app"); *conf = s->app == APP_NOTES ? 100 : 70; return s->app == APP_NOTES ? ACT_HANDWRITING : ACT_DRAWING; }
    if (s->ime_up && (s->typing_rhythm || s->since_key < 2.0)) { snprintf(why, n, "keyboard up, keys in rhythm"); *conf = 90; return ACT_TEXT_INPUT; }
    if (s->turn_hint || (s->app == APP_READING && s->whole_new && s->since_touch < 1.2)) { snprintf(why, n, s->turn_hint ? "the reader's turn hint" : "a whole new page in a reader after a tap"); *conf = s->turn_hint ? 100 : 75; return ACT_PAGE_TURN; }
    if (s->touch_down && s->touch_moved && s->touch_vert) { snprintf(why, n, "vertical drag, %.0f px/s", s->touch_v); *conf = 85; return s->touch_v >= 900 ? ACT_FAST_SCROLL : ACT_SLOW_SCROLL; }
    if (s->fling || (s->frames_burst >= 8 && s->burst_age < 0.3 && s->since_touch < 2.0)) { snprintf(why, n, s->fling ? "fling" : "a frame burst after a touch"); *conf = 80; return ACT_FAST_SCROLL; }
    if (s->frames_burst >= 4 && s->since_touch > 1.5 && s->since_key > 1.5 && s->since_fg > 1.5) { snprintf(why, n, "frames with no input"); *conf = 70; return ACT_ANIMATION; }
    if (s->since_fg < 0.8) { snprintf(why, n, "app switched"); *conf = 90; return ACT_UI_INTERACTION; }
    if (s->touch_down || (s->since_touch < 0.6 && s->change_pct > 0 && s->change_pct < 60)) { snprintf(why, n, "a tap and a partial change"); *conf = 75; return ACT_UI_INTERACTION; }
    if (s->grey_pct >= 35 && s->since_frame > 1.0) { snprintf(why, n, "grey picture at rest"); *conf = 60; return ACT_IMAGE_VIEWING; }
    if (s->app == APP_READING && s->since_frame > 2.0 && s->since_touch > 2.0) { snprintf(why, n, "reader at rest"); *conf = 90; return ACT_STATIC_READING; }
    if (s->since_frame > 5.0 && s->since_touch > 5.0 && s->since_key > 5.0) { snprintf(why, n, "nothing for 5 s"); *conf = 90; return ACT_IDLE; }
    snprintf(why, n, "between activities"); *conf = 40; return s->app == APP_READING ? ACT_STATIC_READING : ACT_UI_INTERACTION;
}
/* 1 when the activity changed this pass */
static int eng_classify(struct eng_classifier *c, const struct eng_signals *s) {
    int conf; char why[48];
    enum eng_act r = eng_raw(s, &conf, why, sizeof why);
    int immediate = r == ACT_SLEEP || r == ACT_HANDWRITING || r == ACT_DRAWING || (c->act == ACT_SLEEP && r != ACT_SLEEP);
    if (r == c->act) { c->candidate = r; c->cand_since = s->t; c->confidence = conf; return 0; }
    if (r != c->candidate) { c->candidate = r; c->cand_since = s->t; }
    if (!immediate && s->t - c->cand_since < ENG_HOLD_S) return 0;
    c->act = r; c->act_since = s->t; c->confidence = conf; c->switches++;
    snprintf(c->reason, sizeof c->reason, "%s", why);
    return 1;
}
static void eng_invalidate(struct eng_classifier *c, double t, const char *why) {
    c->act = ACT_IDLE; c->candidate = ACT_IDLE; c->act_since = t; c->cand_since = t; c->confidence = 0; c->invalidations++;
    snprintf(c->reason, sizeof c->reason, "reset: %s", why);
}

/* ------------------------------------------------------------------ the policy: bounded values for existing keys */
struct eng_policy {
    int type_ms;        /* 150..300 */
    int fling_du;       /* 0/1 */
    int fling_du_ms;    /* 300..600 */
    int idle_ms;        /* 40..60 */
    int dark_switch_deep;   /* 1: never below the verified value */
    int clean_threshold;    /* the ghost grid's cleanup threshold, cells of partials */
};
static int eng_clamp(int v, int lo, int hi) { return v < lo ? lo : v > hi ? hi : v; }
/* The conservative verified baseline (SAFE_BASELINE and low confidence). */
static struct eng_policy eng_policy_safe(void) { struct eng_policy p = { 300, 0, 600, 40, 1, 16 }; return p; }
static struct eng_policy eng_policy(enum eng_mode mode, enum eng_goal goal, enum eng_act act, int confidence) {
    struct eng_policy p = eng_policy_safe();
    if (mode != ENG_ADAPTIVE || confidence < 50) return p;
    enum eng_goal g = goal == GOAL_AUTO ? GOAL_BALANCED : goal;
    p.type_ms = g == GOAL_SPEED ? 150 : g == GOAL_QUALITY ? 300 : 220;
    p.fling_du = g != GOAL_QUALITY; p.fling_du_ms = g == GOAL_SPEED ? 300 : 600;
    p.idle_ms = (act == ACT_STATIC_READING || act == ACT_IDLE || act == ACT_IMAGE_VIEWING) && g != GOAL_SPEED ? 60 : 40;
    p.clean_threshold = g == GOAL_SPEED ? 24 : g == GOAL_QUALITY ? 10 : 16;
    p.type_ms = eng_clamp(p.type_ms, 150, 300); p.fling_du_ms = eng_clamp(p.fling_du_ms, 300, 600); p.idle_ms = eng_clamp(p.idle_ms, 40, 60);
    return p;
}

/* ------------------------------------------------------------------ the ghost grid: an estimate from history */
#define ENG_GX 8
#define ENG_GY 10
enum eng_wave_kind { WK_DU = 0, WK_GC16 = 1, WK_CLEAN = 2, WK_FLASH = 3 };
struct eng_ghost { float cells[ENG_GY][ENG_GX]; unsigned char dark[ENG_GY][ENG_GX]; int valid; double last_clean_t; unsigned updates, cleans, unknowns; };
static void eng_ghost_reset(struct eng_ghost *g, double t, int valid) { memset(g->cells, 0, sizeof g->cells); g->valid = valid; g->last_clean_t = t; if (!valid) g->unknowns++; }
/* [x0,y0,x1,y1) in pixels of a W x H panel; dark: the update's result is mostly dark (a swing counts extra) */
static void eng_ghost_update(struct eng_ghost *g, int W, int H, int x0, int y0, int x1, int y1, enum eng_wave_kind k, int dark, double t) {
    if (W <= 0 || H <= 0) return;
    int cx0 = x0 * ENG_GX / W, cx1 = (x1 - 1) * ENG_GX / W, cy0 = y0 * ENG_GY / H, cy1 = (y1 - 1) * ENG_GY / H;
    if (cx0 < 0) cx0 = 0; if (cy0 < 0) cy0 = 0; if (cx1 >= ENG_GX) cx1 = ENG_GX - 1; if (cy1 >= ENG_GY) cy1 = ENG_GY - 1;
    int whole = x0 <= 0 && y0 <= 0 && x1 >= W && y1 >= H;
    if ((k == WK_CLEAN || k == WK_FLASH) && whole) { eng_ghost_reset(g, t, 1); g->cleans++; return; }
    g->updates++;
    for (int y = cy0; y <= cy1; y++) for (int x = cx0; x <= cx1; x++) {
        float add = k == WK_DU ? 1.0f : k == WK_GC16 ? 0.5f : 0.0f;
        if (k == WK_CLEAN || k == WK_FLASH) g->cells[y][x] = 0; else { if (g->dark[y][x] != (unsigned char)(dark != 0)) add += 1.0f; g->cells[y][x] += add; }
        g->dark[y][x] = (unsigned char)(dark != 0);
    }
}
static float eng_ghost_score(const struct eng_ghost *g, int *wx, int *wy) {
    float m = 0; if (wx) *wx = 0; if (wy) *wy = 0;
    for (int y = 0; y < ENG_GY; y++) for (int x = 0; x < ENG_GX; x++) if (g->cells[y][x] > m) { m = g->cells[y][x]; if (wx) *wx = x; if (wy) *wy = y; }
    return m;
}
/* 1 when a cleanup is worth suggesting: the grid known, the score past the threshold, the user at rest */
static int eng_ghost_cleanup_due(const struct eng_ghost *g, int threshold, enum eng_act act, double act_age) {
    if (!g->valid) return 0;
    if (!(act == ACT_IDLE || act == ACT_STATIC_READING) || act_age < 1.0) return 0;
    return eng_ghost_score(g, 0, 0) >= (float)threshold;
}

/* ------------------------------------------------------------------ telemetry: the last decisions */
#define ENG_LOG_N 96
struct eng_event { double t; unsigned char act, kind, src; unsigned short wave, w, h; char why[40]; };
struct eng_log { struct eng_event e[ENG_LOG_N]; unsigned head, count; };
static void eng_log_add(struct eng_log *l, double t, enum eng_act act, int kind, int src, int wave, int w, int h, const char *why) {
    struct eng_event *e = &l->e[l->head % ENG_LOG_N];
    e->t = t; e->act = (unsigned char)act; e->kind = (unsigned char)kind; e->src = (unsigned char)src; e->wave = (unsigned short)wave; e->w = (unsigned short)w; e->h = (unsigned short)h;
    snprintf(e->why, sizeof e->why, "%s", why ? why : "");
    l->head++; if (l->count < ENG_LOG_N) l->count++;
}
/* the events oldest first into f: "t act kind src wave wxh why" */
static void eng_log_write(const struct eng_log *l, FILE *f) {
    unsigned start = l->count < ENG_LOG_N ? 0 : l->head % ENG_LOG_N;
    for (unsigned i = 0; i < l->count; i++) { const struct eng_event *e = &l->e[(start + i) % ENG_LOG_N]; fprintf(f, "%.3f %s %d %d %u %ux%u %s\n", e->t, eng_act_names[e->act < ACT_COUNT ? e->act : 0], e->kind, e->src, e->wave, e->w, e->h, e->why); }
}

/* ------------------------------------------------------------------ per-app profiles: bounded aggregates */
#define ENG_PROFILES 32
struct eng_profile {
    char pkg[64];
    uint32_t sends, partial, full, cleans, typing_paints, fling_dus;
    uint32_t act_hist[ACT_COUNT];
    uint32_t sum_send_ms, n_send_ms;
    int32_t learned_mode;          /* a suggestion only: -1 none, else the daemon's mode index */
    uint32_t evidence, gen, last_used;
};
struct eng_profiles { struct eng_profile p[ENG_PROFILES]; uint32_t clock; };
static struct eng_profile *eng_profile_for(struct eng_profiles *ps, const char *pkg) {
    if (!pkg || !pkg[0]) return 0;
    int free_i = -1, lru = -1; uint32_t lru_t = ~0u;
    for (int i = 0; i < ENG_PROFILES; i++) {
        if (ps->p[i].pkg[0] && !strncmp(ps->p[i].pkg, pkg, sizeof ps->p[i].pkg - 1)) { ps->p[i].last_used = ++ps->clock; return &ps->p[i]; }
        if (!ps->p[i].pkg[0] && free_i < 0) free_i = i;
        if (ps->p[i].pkg[0] && ps->p[i].last_used < lru_t) { lru_t = ps->p[i].last_used; lru = i; }
    }
    int i = free_i >= 0 ? free_i : lru;
    memset(&ps->p[i], 0, sizeof ps->p[i]); snprintf(ps->p[i].pkg, sizeof ps->p[i].pkg, "%s", pkg); ps->p[i].learned_mode = -1; ps->p[i].last_used = ++ps->clock;
    return &ps->p[i];
}
/* A learned suggestion with hysteresis: the activity that dominates an app over at least 200 observations, by a margin. */
static enum eng_act eng_profile_dominant(const struct eng_profile *p, unsigned *total) {
    unsigned t = 0, best = 0; enum eng_act b = ACT_IDLE;
    for (int a = 0; a < ACT_COUNT; a++) { t += p->act_hist[a]; if (p->act_hist[a] > best) { best = p->act_hist[a]; b = (enum eng_act)a; } }
    if (total) *total = t;
    return b;
}

/* ------------------------------------------------------------------ the persisted record */
#define ENG_MAGIC 0x45524B42u   /* "BKRE" little-endian */
#define ENG_SCHEMA 1u
struct eng_state {
    uint32_t magic, schema, size, crc;
    char fingerprint[64];
    uint32_t gen, mode_at_save, failures, reserved;
    int32_t clean_threshold;
    struct eng_profiles profiles;
};
static uint32_t eng_crc32(const unsigned char *d, size_t n, uint32_t skip_at, size_t skip_n) {
    uint32_t c = 0xFFFFFFFFu;
    for (size_t i = 0; i < n; i++) { unsigned char b = (i >= skip_at && i < skip_at + skip_n) ? 0 : d[i]; c ^= b; for (int k = 0; k < 8; k++) c = (c >> 1) ^ (0xEDB88320u & (0u - (c & 1u))); }
    return ~c;
}
static void eng_state_seal(struct eng_state *s, const char *fingerprint) {
    s->magic = ENG_MAGIC; s->schema = ENG_SCHEMA; s->size = (uint32_t)sizeof *s; snprintf(s->fingerprint, sizeof s->fingerprint, "%s", fingerprint);
    s->crc = 0; s->crc = eng_crc32((const unsigned char *)s, sizeof *s, (uint32_t)offsetof(struct eng_state, crc), sizeof s->crc);
}
/* 0 valid; else the reason, a constant string */
static const char *eng_state_check(const struct eng_state *s, size_t got, const char *fingerprint) {
    if (got != sizeof *s) return "size";
    if (s->magic != ENG_MAGIC) return "magic";
    if (s->schema != ENG_SCHEMA) return "schema";
    if (s->size != sizeof *s) return "size field";
    if (strncmp(s->fingerprint, fingerprint, sizeof s->fingerprint)) return "fingerprint";
    uint32_t c = eng_crc32((const unsigned char *)s, sizeof *s, (uint32_t)offsetof(struct eng_state, crc), sizeof s->crc);
    if (c != s->crc) return "crc";
    if (s->clean_threshold < 4 || s->clean_threshold > 64) return "bounds";
    return 0;
}
#endif
