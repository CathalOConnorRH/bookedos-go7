// SPDX-License-Identifier: AGPL-3.0-only
// Freestanding AArch64 Linux init wrapper for the Go Color 7 diagnostic ramdisk.
static long call(long number, long a, long b, long c, long d)
{
    register long x0 __asm__("x0") = a;
    register long x1 __asm__("x1") = b;
    register long x2 __asm__("x2") = c;
    register long x3 __asm__("x3") = d;
    register long x8 __asm__("x8") = number;
    __asm__ volatile("svc 0" : "+r"(x0) : "r"(x1), "r"(x2), "r"(x3), "r"(x8) : "memory");
    return x0;
}

static char log_buffer[128 * 1024];

// AArch64 overrides these flags from asm-generic/fcntl.h.
enum {
    ARM64_O_DIRECTORY = 040000,
    ARM64_O_NOFOLLOW = 0100000,
    OPEN_LOG_FOR_WRITE = 01101, // O_WRONLY | O_CREAT | O_TRUNC
};

static long checkpoint(const char *message, long length)
{
    long fd = call(56, -100, (long)"/dev/kmsg", 1, 0);
    if (fd < 0)
        return fd;
    long result = call(64, fd, (long)message, length, 0);
    call(57, fd, 0, 0, 0);
    return result;
}

static int persist_log(long directory, const char *temporary, const char *destination, long length)
{
    long fd = call(56, directory, (long)temporary, OPEN_LOG_FOR_WRITE | ARM64_O_NOFOLLOW, 0600);
    if (fd < 0)
        return 5;
    long written = 0;
    while (written < length) {
        long n = call(64, fd, (long)(log_buffer + written), length - written, 0);
        if (n <= 0)
            break;
        written += n;
    }
    int status = 6;
    if (written == length && call(82, fd, 0, 0, 0) == 0 &&
        call(38, directory, (long)temporary, directory, (long)destination) == 0 &&
        call(82, directory, 0, 0, 0) == 0)
        status = 0;
    call(57, fd, 0, 0, 0);
    return status;
}

static int snapshot(const char *path, const char *temporary, const char *destination)
{
    long filesystem[32];
    long directory = call(56, -100, (long)path, ARM64_O_DIRECTORY, 0);
    if (directory < 0)
        return 2;
    int status = 3;
    if (call(44, directory, (long)filesystem, 0, 0) == 0 && filesystem[0] == 0xef53) {
        long length = call(116, 3, (long)log_buffer, sizeof(log_buffer), 0);
        status = length > 0 ? persist_log(directory, temporary, destination, length) : 4;
    }
    call(57, directory, 0, 0, 0);
    return status;
}

#if defined(COLOR7_SIGILL_LOG)
struct directory_entry {
    unsigned long inode;
    long offset;
    unsigned short size;
    unsigned char type;
    char name[];
};

static int contains(const char *buffer, long length, const char *needle)
{
    for (long i = 0; i < length; ++i) {
        long j = 0;
        while (needle[j] && i + j < length && buffer[i + j] == needle[j])
            ++j;
        if (!needle[j])
            return 1;
    }
    return 0;
}

static void save_sigill_tombstones(void)
{
    static unsigned long seen[100];
    static int baseline;
    const char prefix[] = "tombstone_";
    long source = call(56, -100, (long)"/data/tombstones", ARM64_O_DIRECTORY | ARM64_O_NOFOLLOW, 0);
    if (source < 0)
        return;
    long destination = call(56, -100, (long)"/metadata/apex", ARM64_O_DIRECTORY | ARM64_O_NOFOLLOW, 0);
    if (destination < 0) {
        call(57, source, 0, 0, 0);
        return;
    }
    long filesystem[32];
    if (call(44, destination, (long)filesystem, 0, 0) != 0 || filesystem[0] != 0xef53)
        goto close_directories;

    _Alignas(8) char entries[4096];
    long count;
    while ((count = call(61, source, (long)entries, sizeof(entries), 0)) > 0) {
        for (long offset = 0; offset < count;) {
            const struct directory_entry *entry = (const struct directory_entry *)(entries + offset);
            offset += entry->size;
            const char *name = entry->name;
            if (entry->type != 8 || entry->size < 32)
                continue;
            unsigned i = 0;
            while (prefix[i] && name[i] == prefix[i])
                ++i;
            if (prefix[i] || name[10] < '0' || name[10] > '9' || name[11] < '0' ||
                name[11] > '9' || name[12])
                continue;
            unsigned index = (name[10] - '0') * 10 + name[11] - '0';
            if (seen[index] == entry->inode)
                continue;
            if (!baseline) {
                seen[index] = entry->inode;
                continue;
            }
            long fd = call(56, source, (long)name, ARM64_O_NOFOLLOW, 0);
            if (fd < 0)
                continue;
            long length = 0;
            while (length < sizeof(log_buffer)) {
                long n = call(63, fd, (long)(log_buffer + length), sizeof(log_buffer) - length, 0);
                if (n <= 0)
                    break;
                length += n;
            }
            call(57, fd, 0, 0, 0);
            if (length <= 0)
                continue;
            const char *report = 0;
            if (contains(log_buffer, length, "signal 4 (SIGILL)")) {
                if (contains(log_buffer, length, "/bin/netbpfload <<<"))
                    report = "gocolor7-sigill-bpfloader.log";
                else if (contains(log_buffer, length, "/bin/netd oneshot <<<"))
                    report = "gocolor7-sigill-netd1shot.log";
                else if (contains(log_buffer, length, "/bin/netd <<<"))
                    report = "gocolor7-sigill-netd.log";
                else if (contains(log_buffer, length, "/bin/mediaserver <<<"))
                    report = "gocolor7-sigill-media.log";
            }
            if (!report || persist_log(destination, ".gocolor7-sigill.tmp", report, length) == 0)
                seen[index] = entry->inode;
        }
    }
    if (count == 0)
        baseline = 1;
close_directories:
    call(57, destination, 0, 0, 0);
    call(57, source, 0, 0, 0);
}
#endif

static void save_log(void)
{
    const long delay[] = {0, 20000000};
    const char started[] = "<6>gocolor7-first-stage: logger running\n";
    const char saved[] = "<6>gocolor7-first-stage: metadata snapshot saved\n";
    int announced = 0;
    int captured = 0;
    for (int attempt = 0; attempt < 800; ++attempt) {
        if (!announced)
            announced = checkpoint(started, sizeof(started) - 1) > 0;
        int status = snapshot("/metadata", ".gocolor7-first-stage.tmp", "gocolor7-first-stage.log");
        if (status == 2 || status == 3)
            status = snapshot("/proc/1/root/metadata", ".gocolor7-first-stage.tmp", "gocolor7-first-stage.log");
        if (status == 0 && !captured) {
            checkpoint(saved, sizeof(saved) - 1);
            captured = 1;
        }
        // Poll quickly for the first mount and then limit filesystem writes.
        if (captured)
            for (int wait = 0; wait < 9; ++wait)
                call(101, (long)delay, 0, 0, 0);
        call(101, (long)delay, 0, 0, 0);
        if (captured && attempt > 80)
            break;
    }
    call(93, 0, 0, 0, 0);
}

__attribute__((used, noreturn)) static void start(long *stack)
{
    long argc = stack[0];
    char **argv = (char **)(stack + 1);
    char **env = argv + argc + 1;
    if (call(172, 0, 0, 0, 0) != 1) {
#if defined(COLOR7_LATE_BOOT_LOG)
        // Keep the most recent kernel ring available after an abrupt reset.
        const long interval[] = {0, 500000000};
        int status = 0;
        for (int attempt = 0; attempt < 240; ++attempt) {
            status = snapshot("/metadata/apex", ".gocolor7-late-boot.tmp", "gocolor7-late-boot.log");
#if defined(COLOR7_SIGILL_LOG)
            save_sigill_tombstones();
#endif
            call(101, (long)interval, 0, 0, 0);
        }
#elif defined(COLOR7_POST_FS_SNAPSHOT)
        const long delay[] = {8, 0};
        call(101, (long)delay, 0, 0, 0);
        int status = snapshot("/metadata/apex", ".gocolor7-post-fs.tmp", "gocolor7-post-fs.log");
#elif defined(COLOR7_APEX_SNAPSHOT)
        int status = snapshot("/metadata/apex", ".gocolor7-bootstrap.tmp", "gocolor7-bootstrap.log");
#else
        const char test[] = "<6>gocolor7-first-stage: Android control probe\n";
        checkpoint(test, sizeof(test) - 1);
        int status = snapshot("/metadata", ".gocolor7-first-stage-test.tmp", "gocolor7-first-stage-test.log");
#endif
        call(93, status, 0, 0, 0);
        __builtin_unreachable();
    }
    // SIGCHLD with no sharing gives the logger its own process.
    if (call(220, 17, 0, 0, 0) == 0)
        save_log();

    call(221, (long)"/init.gocolor7-stock", (long)argv, (long)env, 0);
    call(93, 127, 0, 0, 0);
    __builtin_unreachable();
}

__asm__(".global _start\n"
        "_start:\n"
        "mov x0, sp\n"
        "b start\n");
