APP_ABI := arm64-v8a armeabi-v7a x86 x86_64
# Android 7.0. fseeko/ftello (used by opusfile) are only declared from
# API 24 onwards; minSdk 24 keeps 64-bit file offsets and removes the
# implicit-declaration errors that the API 21 build hit.
APP_PLATFORM := android-24
APP_OPTIM := release
# Android 15+ ships 16 KB page devices. NDK r29 already links with
# max-page-size=16384, this makes the intent explicit and survives
# toolchain default changes.
APP_LDFLAGS := -Wl,-z,max-page-size=16384
