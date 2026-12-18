#ifndef SYNTHDECK_WIN_COMPAT_H
#define SYNTHDECK_WIN_COMPAT_H
#ifndef __W32__
#define __W32__ 1
#endif
void andro_timidity_log_print(const char* tag, const char* fmt, ...);
int fork(void);
#endif
