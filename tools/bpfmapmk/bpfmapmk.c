// SPDX-License-Identifier: AGPL-3.0-only
/* bpfmapmk: create + pin a BPF map with explicit attributes (what netbpfload does for one map), or
 * print a pinned map's attributes. Built static for aarch64. BOOX.os Android 17 port, 2026-09-13.
 *   bpfmapmk boox-netd-maps        create the nine API-gated netd maps the loader skips at level 3500 (idempotent)
 *   bpfmapmk info <pin-path>
 *   bpfmapmk create <final-pin> <tmp-pin> <type> <key> <value> <max> <flags> <uid> <gid> <octal-mode> [name]
 * The map is pinned at <tmp-pin> first (bpffs labels the pin from its directory, which is how the stock
 * loader gives netd_shared maps a net_shared or netd_readonly label), chowned/chmodded, then renamed. */
#define _GNU_SOURCE
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <errno.h>
#include <fcntl.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <linux/bpf.h>

static long xbpf(int cmd, union bpf_attr *a, unsigned n) { return syscall(__NR_bpf, cmd, a, n); }

/* init's `file /dev/kmsg w` hands us an fd in ANDROID_FILE__dev_kmsg; log there when present. */
static int logfd = 2;
static void logln(const char *msg) {
    char buf[300]; int n = snprintf(buf, sizeof buf, "bpfmapmk: %s\n", msg);
    if (n > 0) { ssize_t r = write(logfd, buf, (size_t)n); (void)r; }
}

struct spec { const char *name, *tmp; unsigned type, key, value, max, flags, uid, gid, mode; };
/* The netd.o maps that the stock loader skips at platform level 3500 (bpfloader_min_ver 3600/3700 in
 * .android_maps) but that the module's Java side (BpfNetMaps, SDK 37) opens unconditionally. Attributes
 * copied verbatim from netd.o's .android_maps table (type/key/value/max/flags/uid/gid/mode/tmp path).
 * Kernel minimum for all nine is 4.9 (hash/array/LRU_HASH/LPM_TRIE); this reader runs 4.19.
 * LPM tries need BPF_F_NO_PREALLOC (flags 1). */
static const struct spec BOOX_NETD_MAPS[] = {
    {"/sys/fs/bpf/netd_shared/map_netd_local_net_access_map",              "/sys/fs/bpf/net_shared/tmp", 11, 28, 1, 1000, 1, 0, 3007, 0060},
    {"/sys/fs/bpf/netd_shared/map_netd_local_net_blocked_uid_map",         "/sys/fs/bpf/net_shared/tmp",  1,  4, 1, 1000, 1, 0, 3007, 0060},
    {"/sys/fs/bpf/netd_shared/map_netd_local_net_uid_host_allowlist_map",  "/sys/fs/bpf/net_shared/tmp", 11, 28, 1, 1000, 1, 0, 3007, 0060},
    {"/sys/fs/bpf/netd_shared/map_netd_local_net_note_op_enabled_map",     "/sys/fs/bpf/net_shared/tmp",  2,  4, 1,    1, 0, 0, 3007, 0060},
    {"/sys/fs/bpf/netd_shared/map_netd_local_net_cache_generation_id_map", "/sys/fs/bpf/net_shared/tmp",  2,  4, 8,    1, 0, 0, 3007, 0060},
    {"/sys/fs/bpf/netd_shared/map_netd_l4s_accecn_enabled_map",            "/sys/fs/bpf/net_shared/tmp",  2,  4, 1,    1, 0, 0, 3007, 0060},
    {"/sys/fs/bpf/netd_shared/map_netd_local_net_note_op_cache_map",       "/sys/fs/bpf/net_shared/tmp",  9,  4, 4,  100, 0, 0, 3007, 0060},
    {"/sys/fs/bpf/netd_shared/map_netd_loopback_access_cache_map",         "/sys/fs/bpf/net_shared/tmp",  9, 12, 8,  100, 0, 0, 3007, 0060},
    {"/sys/fs/bpf/netd_shared/map_netd_l4s_conn_counter",                  "/sys/fs/bpf/net_shared/tmp",  2,  4, 4,    1, 0, 0, 3007, 0060},
};
/* NOT creatable here, and deliberately absent: netd.o also defines three BPF_MAP_TYPE_RINGBUF maps
 * (local_net_note_op_ringbuf, loopback_access_ringbuf, packet_trace_ringbuf). Ring buffers are a
 * Linux 5.8 feature and this reader runs 4.19, so BPF_MAP_CREATE returns EINVAL for them (verified on
 * the device). Their consumers are switched off in the framework instead: see the two dex patches to
 * service-connectivity.jar in patch-aosp17.py (getLocalNetEventListener -> null, isAtLeast25Q4 -> false). */

static int make_map(const struct spec *sp) {
    char msg[300];
    if (access(sp->name, F_OK) == 0) { snprintf(msg, sizeof msg, "exists   %s", sp->name); logln(msg); return 0; }
    union bpf_attr a; memset(&a, 0, sizeof a);
    a.map_type = sp->type; a.key_size = sp->key; a.value_size = sp->value; a.max_entries = sp->max; a.map_flags = sp->flags;
    const char *base = strrchr(sp->name, '/'); base = base ? base + 1 : sp->name;
    if (!strncmp(base, "map_netd_", 9)) base += 9;
    strncpy(a.map_name, base, sizeof(a.map_name) - 1);
    int fd = xbpf(BPF_MAP_CREATE, &a, sizeof a);
    if (fd < 0) { snprintf(msg, sizeof msg, "FAILED create %s: %s", sp->name, strerror(errno)); logln(msg); return 1; }
    union bpf_attr p; memset(&p, 0, sizeof p); p.bpf_fd = fd; p.pathname = (unsigned long)sp->tmp;
    unlink(sp->tmp);
    if (xbpf(BPF_OBJ_PIN, &p, sizeof p) < 0) { snprintf(msg, sizeof msg, "FAILED pin %s: %s", sp->tmp, strerror(errno)); logln(msg); close(fd); return 1; }
    close(fd);
    if (chown(sp->tmp, sp->uid, sp->gid) < 0) { snprintf(msg, sizeof msg, "chown %s: %s", sp->tmp, strerror(errno)); logln(msg); }
    if (chmod(sp->tmp, sp->mode) < 0) { snprintf(msg, sizeof msg, "chmod %s: %s", sp->tmp, strerror(errno)); logln(msg); }
    if (rename(sp->tmp, sp->name) < 0) { snprintf(msg, sizeof msg, "FAILED rename -> %s: %s", sp->name, strerror(errno)); logln(msg); unlink(sp->tmp); return 1; }
    snprintf(msg, sizeof msg, "created  %s type=%u key=%u value=%u max=%u flags=%u %u:%u %04o", sp->name, sp->type, sp->key, sp->value, sp->max, sp->flags, sp->uid, sp->gid, sp->mode);
    logln(msg); return 0;
}

int main(int argc, char **argv) {
    const char *k = getenv("ANDROID_FILE__dev_kmsg");
    if (k && atoi(k) > 2) logfd = atoi(k);
    if (argc >= 2 && !strcmp(argv[1], "boox-netd-maps")) {
        int bad = 0; unsigned i;
        for (i = 0; i < sizeof BOOX_NETD_MAPS / sizeof BOOX_NETD_MAPS[0]; i++) bad += make_map(&BOOX_NETD_MAPS[i]);
        logln(bad ? "boox-netd-maps: some maps FAILED (see above)" : "boox-netd-maps: all nine maps present");
        return bad ? 1 : 0;
    }
    if (argc >= 3 && !strcmp(argv[1], "info")) {
        union bpf_attr a; memset(&a, 0, sizeof a); a.pathname = (unsigned long)argv[2];
        int fd = xbpf(BPF_OBJ_GET, &a, sizeof a);
        if (fd < 0) { fprintf(stderr, "BPF_OBJ_GET %s: %s\n", argv[2], strerror(errno)); return 1; }
        char p[64]; snprintf(p, sizeof p, "/proc/self/fdinfo/%d", fd);
        FILE *f = fopen(p, "r"); char line[256];
        printf("%s:", argv[2]);
        while (f && fgets(line, sizeof line, f))
            if (strstr(line, "map_type") || strstr(line, "key_size") || strstr(line, "value_size") ||
                strstr(line, "max_entries") || strstr(line, "map_flags")) {
                char *nl = strchr(line, '\n'); if (nl) *nl = 0;
                char *t = line; while (*t == ' ' || *t == '\t') t++;
                printf(" %s", t);
            }
        printf("\n");
        return 0;
    }
    if (argc >= 12 && !strcmp(argv[1], "create")) {
        const char *final = argv[2], *tmp = argv[3];
        union bpf_attr a; memset(&a, 0, sizeof a);
        a.map_type = atoi(argv[4]); a.key_size = atoi(argv[5]); a.value_size = atoi(argv[6]);
        a.max_entries = atoi(argv[7]); a.map_flags = strtoul(argv[8], 0, 0);
        if (argc > 12) strncpy(a.map_name, argv[12], sizeof(a.map_name) - 1);
        uid_t uid = atoi(argv[9]); gid_t gid = atoi(argv[10]); mode_t mode = strtoul(argv[11], 0, 8);
        int fd = xbpf(BPF_MAP_CREATE, &a, sizeof a);
        if (fd < 0) { fprintf(stderr, "BPF_MAP_CREATE %s: %s\n", final, strerror(errno)); return 1; }
        union bpf_attr p; memset(&p, 0, sizeof p); p.bpf_fd = fd; p.pathname = (unsigned long)tmp;
        if (xbpf(BPF_OBJ_PIN, &p, sizeof p) < 0) { fprintf(stderr, "BPF_OBJ_PIN %s: %s\n", tmp, strerror(errno)); return 1; }
        if (chown(tmp, uid, gid) < 0) fprintf(stderr, "chown: %s\n", strerror(errno));
        if (chmod(tmp, mode) < 0) fprintf(stderr, "chmod: %s\n", strerror(errno));
        if (rename(tmp, final) < 0) { fprintf(stderr, "rename -> %s: %s\n", final, strerror(errno)); return 1; }
        printf("created %s type=%u key=%u value=%u max=%u flags=%u owner=%u:%u mode=%04o\n",
               final, a.map_type, a.key_size, a.value_size, a.max_entries, a.map_flags, uid, gid, mode);
        return 0;
    }
    fprintf(stderr, "usage: bpfmapmk boox-netd-maps | info <pin> | create <final> <tmp> <type> <key> <value> <max> <flags> <uid> <gid> <octal-mode> [name]\n");
    return 2;
}
