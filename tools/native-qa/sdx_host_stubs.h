#ifndef SDX_HOST_STUBS_H
#define SDX_HOST_STUBS_H
#include "sdx_engine.h"
typedef struct {
    SdxPatchSpec sdx;
} ToneBankElement;
typedef struct {
    ToneBankElement tone[128];
} ToneBank;
#endif
