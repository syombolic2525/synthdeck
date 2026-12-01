# FluidSynth backend (Phase 5B-2)

FluidSynth 2.6.3, LGPL-2.1 (see LICENSE), built by ndk-build from this
directory. `jni/Android.mk` does `include $(call all-subdir-makefiles)`, so
`Android.mk` here is picked up automatically by the app build.

## Layout

    jni/fluidsynth/
      Android.mk              static libfluidsynth + shared libfluidsynth_jni
      config/                 generated files normally produced by CMake:
        config.h                feature switches (see the header for rationale)
        fluidsynth.h            from include/fluidsynth.cmake, BUILD_SHARED_LIBS 0
        fluidsynth/version.h    from include/fluidsynth/version.h.in
      gcem/                   gcem (Apache-2.0), header-only constexpr math
                              used to generate the DSP lookup tables at
                              compile time. FluidSynth's own CMake pins revision
                              012ae73c6d0a2cb09ffe86475f5c6fba3926e200; the same
                              revision is vendored here (sha256 of the release
                              zip: 28159274c54e9640354852e172d10d88eb159f4e
                              7f2fea42edbcd20105ed3526).
      include/, src/          upstream sources, unmodified
      jni/fluidsynth_jni.c    the JNI bridge

`config/` is on the include path ahead of `include/` and `src/`, so the
generated headers win over the `.in`/`.cmake` templates without touching the
vendored tree.

## What is compiled, and what is not

Only the synthesis core. No audio driver, no MIDI driver, no shell, no LADSPA,
no network, no libsndfile. TiMidity AE keeps owning the audio device through
AudioTrack and pulls interleaved 16-bit frames from `fluid_synth_write_s16()`.

That single call also advances `fluid_player`, because the player is driven by
the synth's sample timer. So one loop serves both live playback and file
export, and there is no second audio path to keep in sync.

Consequence: SF3 (Ogg Vorbis samples inside an SF2 container) is **not**
decoded by this build. Upstream implements that behind `LIBSNDFILE_SUPPORT`
and the app does not link libsndfile. Plain SF2 works fully.

## Why FluidSynth

The master plan keeps TiMidity++ as the general engine (MOD/XM/S3M/IT/RCP/GUS)
and adds FluidSynth for high-fidelity SF2 rendering and, later, low-latency live
MIDI. TiMidity++ has no note-on entry point, which is why live MIDI (5B-1)
needs a second engine.

## SoundFont access

The vault hands the engine a tiny ASCII stand-in containing `fd://<n>` instead
of copying a font into app storage. `nativeLoadSoundfont` and
`nativePlayerOpen` recognise that token and pass it through, and
`fluid_fopen()` wraps a `dup()` of the descriptor (see the marked TiMidity AE
patch in `src/utils/fluid_sys.c`). Opening `/proc/self/fd/<n>` instead was
tried first and is refused with `EACCES` by Android's FUSE storage daemon, so a
multi-gigabyte SF2 would never have loaded through it. Ordinary paths pass
through untouched.

A `.cfg` is resolved by loading every soundfont it references and letting
FluidSynth apply its standard bank mapping (melodic bank 0, drums bank 128).
TiMidity's exact per-element `%font` remapping stays a TiMidity++ feature; for
the common `N %font font.sf2 0 N` configs the two agree.

## Java side

`com.xperia64.timidityae.synth.SynthesisEngine` is the seam:

- `TimiditySynthesisEngine` delegates to the existing `JNIHandler`.
- `FluidSynthSynthesisEngine` drives the JNI bridge above.
- `EngineManager` persists the choice under the `synthEngine` preference and
  falls back to TiMidity++ whenever the stored engine is missing or
  unavailable, so a stale preference cannot break playback.

`FluidSynthJNI.isLoaded()` reports whether the shared library is in the APK;
`FluidSynthSynthesisEngine.isAvailable()` refuses the engine when it is not.
