// SPDX-License-Identifier: AGPL-3.0-only
/* coord.h: the refresh coordinator's pure core (2026-10-26). No I/O, no globals: the daemon owns one of each struct and
   feeds it times, rectangles and frame counts. Host-tested by test/coord_host_test.c.

   Facts this is built on (docs/refresh-engine/CAPABILITIES.md, tools/epdbridge/cleanbuild/epdbridge.c):
   - The driver gives no per-update completion. A full-mode pass shows epdctask_status 11 while it drives; a partial runs
     with status 0. The only other signal is the panel's global frame counter (status node, one read = 12..30 kernel log
     lines), so completion is either confirmed from that counter or assumed at a conservative deadline.
   - The driver starts an update 40..200 ms after the ioctl; a frame is ~12.04 ms; GC16 29 frames, DU 16, A2 8.
   - An update landing on an area that is still being driven abandons the first one mid-pass (13 of 29 frames measured).
   - The driver copies the framebuffer at the ioctl, so a later send always carries the newest picture: coalescing to the
     latest frame needs no queue of old frames, only "this area is dirty, send it when the panel is free". */
#ifndef COORD_H
#define COORD_H
#include <stdint.h>
#include <string.h>

/* ------------------------------------------------------------------ rectangles */
struct crect { int l, t, r, b; };   /* [l,r) x [t,b) */
static int crect_empty(struct crect a) { return a.r <= a.l || a.b <= a.t; }
static struct crect crect_make(int l, int t, int w, int h) { struct crect c = { l, t, l + w, t + h }; return c; }
static int crect_overlap(struct crect a, struct crect b) { return !crect_empty(a) && !crect_empty(b) && a.l < b.r && b.l < a.r && a.t < b.b && b.t < a.b; }
static struct crect crect_union(struct crect a, struct crect b) {
    if (crect_empty(a)) return b; if (crect_empty(b)) return a;
    struct crect c = { a.l < b.l ? a.l : b.l, a.t < b.t ? a.t : b.t, a.r > b.r ? a.r : b.r, a.b > b.b ? a.b : b.b }; return c;
}
static struct crect crect_clip_y(struct crect a, int y0, int y1) { if (a.t < y0) a.t = y0; if (a.b > y1) a.b = y1; return a; }
/* the region the controller may actually touch: 8 px aligned and padded; a full-mode pass may be widened by the driver to
   the whole panel (CAPABILITIES 1), so it is taken as the whole panel unless confined (flag 0x8000 on a partial) */
static struct crect crect_effective(struct crect a, int full, int W, int H) {
    if (full) { struct crect s = { 0, 0, W, H }; return s; }
    a.l = (a.l - 8) & ~7; a.t = (a.t - 8) & ~7; a.r = (a.r + 15) & ~7; a.b = (a.b + 15) & ~7;
    if (a.l < 0) a.l = 0; if (a.t < 0) a.t = 0; if (a.r > W) a.r = W; if (a.b > H) a.b = H;
    return a;
}

/* ------------------------------------------------------------------ the in-flight ledger */
#define COORD_N 16
#define COORD_FRAME_S 0.01204
#define COORD_START_MAX_S 0.20
#define COORD_MARGIN_S 0.03
enum coord_done { CD_INFLIGHT = 0, CD_FRAMES = 1, CD_DEADLINE = 2, CD_NOOP = 3, CD_RESET = 4 };
struct coord_upd {
    int used; uint32_t id, tag; int src, wave, full, frames; double done_t;
    struct crect req, eff;
    double sent, deadline; long mark; double mark_t;   /* mark: the frame counter seen first after the send, -1 none */
    int done;                                          /* enum coord_done */
};
struct coord {
    struct coord_upd u[COORD_N]; uint32_t next_id;
    int W, H, disjoint;                                /* disjoint: overlap-only exclusion (unproven: off by default) */
    long submits, conflicts_held, done_frames, done_deadline, done_noop, resets, evicted;
    double wait_s;                                     /* time requests spent held */
    long last_fr; double fr_changed_t;                 /* the panel counter, and when it last moved: stopped = the panel is idle */
    long done_idle, cohorts;
};
static void coord_init(struct coord *c, int W, int H) { memset(c, 0, sizeof *c); c->W = W; c->H = H; c->next_id = 1; c->last_fr = -1; }
static int coord_two_tone(int wave) { return wave == 1 || wave == 4; }
static double coord_deadline_s(int frames) { return COORD_START_MAX_S + frames * COORD_FRAME_S + COORD_MARGIN_S; }
/* record a submitted update; returns its id */
static uint32_t coord_submit_tag(struct coord *c, double t, int src, int wave, int full, int frames, struct crect req, uint32_t tag) {
    int slot = -1; double oldest = 1e18;
    for (int i = 0; i < COORD_N; i++) { if (!c->u[i].used || c->u[i].done) { slot = i; break; } if (c->u[i].sent < oldest) { oldest = c->u[i].sent; slot = i; } }
    if (c->u[slot].used && !c->u[slot].done) c->evicted++;
    struct coord_upd *u = &c->u[slot]; memset(u, 0, sizeof *u);
    u->used = 1; u->id = c->next_id++; u->src = src; u->wave = wave; u->full = full; u->frames = frames > 0 ? frames : 29;
    u->tag = tag; u->req = req; u->eff = crect_effective(req, full, c->W, c->H); u->sent = t; u->deadline = t + coord_deadline_s(u->frames); u->mark = -1; u->done = CD_INFLIGHT;
    c->submits++;
    return u->id;
}
static uint32_t coord_submit(struct coord *c, double t, int src, int wave, int full, int frames, struct crect req) { return coord_submit_tag(c, t, src, wave, full, frames, req, 0); }
static int coord_inflight_n(const struct coord *c) { int n = 0; for (int i = 0; i < COORD_N; i++) if (c->u[i].used && !c->u[i].done) n++; return n; }
/* advance completion with the time and, when known, the panel's frame counter (fr < 0: not read this time). Frames are
   attributed to an update only while it is the only one in flight (the counter is global). Returns how many finished. */
static int coord_tick(struct coord *c, double t, long fr) {
    /* a cohort: everything in flight was sent within 35 ms (a typing paint and its keyboard band, sent in one pass) and every
       mark is taken: they started together, so the counter's advance since each one's own mark is credited to each */
    int fin = 0, alone = coord_inflight_n(c) == 1;
    if (!alone && coord_inflight_n(c) > 1) {
        double lo = 1e18, hi = -1; int marked = 1;
        for (int i = 0; i < COORD_N; i++) { const struct coord_upd *u = &c->u[i]; if (!u->used || u->done) continue; if (u->sent < lo) lo = u->sent; if (u->sent > hi) hi = u->sent; if (u->mark < 0 || u->full || !coord_two_tone(u->wave)) marked = 0; }   /* two-tone partials only: the one measured concurrency case */
        if (marked && hi - lo <= 0.035) { alone = 1; c->cohorts++; }
    }
    if (fr >= 0 && fr != c->last_fr) { c->last_fr = fr; c->fr_changed_t = t; }
    /* the counter has not moved for 60 ms (five frames): nothing is driving. Every update sent at least 0.2 s ago (past the
       driver's longest start latency) that has seen frames since its mark is finished, however many were in flight. */
    int idle = fr >= 0 && c->fr_changed_t > 0 && t - c->fr_changed_t >= 0.06;
    for (int i = 0; i < COORD_N; i++) {
        struct coord_upd *u = &c->u[i]; if (!u->used || u->done) continue;
        if (fr >= 0 && u->mark < 0 && t - u->sent <= 0.035) { u->mark = fr; u->mark_t = t; }   /* before the driver can have started (>= 40 ms) */
        if (alone && fr >= 0 && u->mark >= 0) {
            long driven = fr - u->mark;
            if (driven >= u->frames) { u->done = CD_FRAMES; u->done_t = t; c->done_frames++; fin++; continue; }
        }
        if (idle && u->mark >= 0 && fr - u->mark >= 1 && t - u->sent >= 0.2) { u->done = CD_FRAMES; u->done_t = t; c->done_idle++; fin++; continue; }
        if (alone && fr >= 0 && u->mark >= 0) {
            long driven = fr - u->mark;
            /* a quality partial with nothing to drive: the driver skips equal pixels; no frame in 0.35 s = a no-op */
            if (!u->full && driven == 0 && u->frames >= 23 && t - u->sent > 0.35) { u->done = CD_NOOP; u->done_t = t; c->done_noop++; fin++; continue; }
        }
        if (t >= u->deadline) { u->done = CD_DEADLINE; u->done_t = t; c->done_deadline++; fin++; }
    }
    return fin;
}
/* 1 when a request for [req] (full or not) must wait: serialized, any update in flight; disjoint mode, an overlapping one */
static int coord_conflict(const struct coord *c, struct crect req, int full) {
    struct crect e = crect_effective(req, full, c->W, c->H);
    for (int i = 0; i < COORD_N; i++) {
        const struct coord_upd *u = &c->u[i]; if (!u->used || u->done) continue;
        if (!c->disjoint || crect_overlap(e, u->eff)) return 1;
    }
    return 0;
}
static int coord_busy(const struct coord *c) { return coord_inflight_n(c) > 0; }
/* the measured exception (CAPABILITIES 1, 2026-09-18: two-tone updates in separate regions drive concurrently, ~75/s):
   a two-tone partial may start while only two-tone partials are in flight and none overlaps it; anything else waits */
static int coord_conflict_wave(const struct coord *c, struct crect req, int full, int wave) {
    struct crect e = crect_effective(req, full, c->W, c->H);
    for (int i = 0; i < COORD_N; i++) {
        const struct coord_upd *u = &c->u[i]; if (!u->used || u->done) continue;
        if (!full && !u->full && coord_two_tone(wave) && coord_two_tone(u->wave) && !crect_overlap(e, u->eff)) continue;
        return 1;
    }
    return 0;
}
/* 1 when anything but two-tone partials is in flight: typing may not start at all */
static int coord_quality_inflight(const struct coord *c) {
    for (int i = 0; i < COORD_N; i++) { const struct coord_upd *u = &c->u[i]; if (u->used && !u->done && (u->full || !coord_two_tone(u->wave))) return 1; }
    return 0;
}
/* suspend, resume, a driver reset, a daemon restart: nothing in flight is known; the caller schedules its safe full redraw */
static void coord_reset(struct coord *c) { for (int i = 0; i < COORD_N; i++) if (c->u[i].used && !c->u[i].done) { c->u[i].done = CD_RESET; c->resets++; } }
static double coord_latest_deadline(const struct coord *c) { double d = 0; for (int i = 0; i < COORD_N; i++) if (c->u[i].used && !c->u[i].done && c->u[i].deadline > d) d = c->u[i].deadline; return d; }

/* ------------------------------------------------------------------ the editing lifecycle */
enum ed_state { ED_NOT_EDITING = 0, ED_ACTIVE, ED_QUIET, ED_COMMITTING, ED_CLEANUP };
static const char *const ed_names[5] = { "not_editing", "active", "quiet", "committing", "cleanup" };
struct editing {
    enum ed_state st; double since, last_key; long transitions;
    int bg_owed, line_owed;      /* the rest of the page / the typed line still owe their quality pass */
    double quiet_s;              /* keys stopped this long: the page may be committed (default 1.5 s) */
};
static void ed_init(struct editing *e, double quiet_s) { memset(e, 0, sizeof *e); e->quiet_s = quiet_s; }
static int ed_set(struct editing *e, enum ed_state s, double t) { if (e->st == s) return 0; e->st = s; e->since = t; e->transitions++; return 1; }
/* one step. kb: the keyboard is on screen; key: a key was pressed now; bg_busy: the page pass is in flight;
   returns 1 when the state changed */
static int ed_step(struct editing *e, double t, int kb, int key, int bg_busy) {
    if (key && kb) { e->last_key = t; return ed_set(e, ED_ACTIVE, t); }
    if (!kb) {   /* the keyboard went: what is owed is committed now, then nothing */
        if (e->bg_owed || bg_busy) return ed_set(e, ED_COMMITTING, t);
        if (e->line_owed) return ed_set(e, ED_CLEANUP, t);
        return ed_set(e, ED_NOT_EDITING, t);
    }
    if (e->st == ED_ACTIVE && t - e->last_key >= 0.5) return ed_set(e, ED_QUIET, t);
    if (e->st == ED_QUIET && e->bg_owed && t - e->last_key >= e->quiet_s) return ed_set(e, ED_COMMITTING, t);
    if (e->st == ED_COMMITTING && !e->bg_owed && !bg_busy) return ed_set(e, e->line_owed ? ED_CLEANUP : ED_QUIET, t);
    if (e->st == ED_CLEANUP && !e->line_owed) return ed_set(e, kb ? ED_QUIET : ED_NOT_EDITING, t);
    return 0;
}
/* may the deferred page go out now? never while keys come; at the quiet time or when the keyboard has gone */
static int ed_commit_due(const struct editing *e, double t, int kb) { return e->bg_owed && (!kb || t - e->last_key >= e->quiet_s); }

/* ------------------------------------------------------------------ the caret */
/* A caret blink is a thin tall box (w <= 48, h <= 160, h >= 2w) toggling at the same place. Two sightings at the same
   box within 1.5 s make it a blink; size alone never does. */
struct caret { struct crect last; double at; int reps; };
static int caret_shape(struct crect r) { int w = r.r - r.l, h = r.b - r.t; return w > 0 && w <= 48 && h <= 160 && h >= 2 * w; }
static int caret_seen(struct caret *c, struct crect r, double t) {
    if (!caret_shape(r)) return 0;
    int same = c->at > 0 && t - c->at < 1.5 && abs(r.l - c->last.l) <= 8 && abs(r.t - c->last.t) <= 8 && abs((r.r - r.l) - (c->last.r - c->last.l)) <= 8 && abs((r.b - r.t) - (c->last.b - c->last.t)) <= 8;
    c->reps = same ? c->reps + 1 : 0; c->last = r; c->at = t; return same;
}
/* the typed line: the caret's band, padded; empty when no caret was seen in 10 s */
static struct crect caret_line(const struct caret *c, double t, int W, int H) {
    struct crect z = { 0, 0, 0, 0 };
    if (c->at <= 0 || t - c->at > 10.0) return z;
    struct crect b = { 0, c->last.t - 16, W, c->last.b + 16 };
    b.t &= ~7; if (b.t < 0) b.t = 0; if (b.b > H) b.b = H; return b;
}

/* ------------------------------------------------------------------ the verify ladder */
enum resend { RS_NONE = 0, RS_QUALITY = 1, RS_FULL = 2, RS_BENIGN = 3 };
/* After a settled update: driven of expected frames, whether a frame landed during it, how many attempts so far, whether
   the area holds two-tone residue, and whether the box is a known blinking caret. A zero-frame pass over a blinking caret
   is the caret's own toggle, not a lost update: benign, never resent and never escalated to a flash. */
static enum resend resend_policy(long driven, int expected, int frame_during, int attempt, int residue, int caret_blink) {
    if (driven >= (long)expected * 7 / 10 || !frame_during) return RS_NONE;
    if (caret_blink && driven == 0) return RS_BENIGN;
    if (attempt >= (residue ? 1 : 3)) return RS_FULL;
    return RS_QUALITY;
}
#endif
