#include <errno.h>
#include <stdarg.h>
#include <stdio.h>
#include "synthdeck_win_compat.h"
void andro_timidity_log_print(const char* tag, const char* fmt, ...) {
    (void)tag; (void)fmt;
}
int fork(void) { errno = ENOSYS; return -1; }
