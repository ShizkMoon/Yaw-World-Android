/* libfix.so - LD_PRELOAD shim for libndk_translation-based hosts.
 *
 * The app's umeng/uc.crashsdk installs a guest (arm64) signal action from a
 * background thread.  On this x86_64 emulator that guest call goes through
 * libndk_translation's GuestSignalAction::Change(), which calls
 * LOG(FATAL) -> __android_log_assert() with
 *   "Unknown x86_64 sa_restorer in host sigaction!"
 * and aborts the whole process.  We replace the noreturn assert with a
 * logging no-op so the guest call fails softly instead of killing the app.
 *
 * Built freestanding (no NDK): only references symbols the host libc provides.
 */
extern int write(int fd, const void *buf, unsigned long n);
extern void abort(void);

static unsigned long slen(const char *s) { unsigned long n = 0; while (s[n]) n++; return n; }
static void say(const char *s) { write(2, s, slen(s)); }

/* variadic, matches bionic's __android_log_assert(cond, tag, fmt, ...) */
int __android_log_assert(const char *cond, const char *tag, const char *fmt, ...) {
    say("[libfix] __android_log_assert suppressed\n");
    return 0;
}
