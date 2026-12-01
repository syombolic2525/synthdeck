# FluidSynth backend (Phase 5B-2 groundwork)

Nothing in this directory is compiled today. jni/Android.mk does
'include $(call all-subdir-makefiles)', so a real Android.mk dropped here
would be picked up automatically; that is why the template is named
Android.mk.example instead of Android.mk.

## Why FluidSynth

The master plan keeps TiMidity++ as the general engine (MOD/XM/S3M/IT/RCP/GUS)
and adds FluidSynth 2.x for high-fidelity SF2/SF3 rendering and low-latency
live MIDI. TiMidity++ has no note-on entry point, which is why live MIDI
(5B-1) ultimately needs a second engine.

## Drop-in layout

    jni/fluidsynth/
      CMakeLists.txt or Android.mk     <- from the FluidSynth release
      include/fluidsynth.h
      src/...
      Android.mk                       <- copy of Android.mk.example, adjusted

Steps when the backend is actually implemented:

1. Fetch FluidSynth 2.x sources (LGPL-2.1; keep the license file and add the
   attribution note to the About screen like the other bundled libraries).
2. Build a static library module plus a JNI wrapper module that exposes
   nativeInit/nativeNoteOn/...
3. Add it to APP_MODULES in jni/Application.mk only after the module
   compiles for all four ABIs.
4. Implement FluidSynthSynthesisEngine against the wrapper and flip
   isAvailable() to true.

## Current Java side

com.xperia64.timidityae.synth.SynthesisEngine is the seam:

- TimiditySynthesisEngine delegates to the existing JNIHandler.
- FluidSynthSynthesisEngine is inert and reports isAvailable() == false.
- EngineManager persists the choice under the synthEngine preference and
  falls back to TiMidity++ whenever the stored engine is missing or
  unavailable, so a stale preference cannot break playback.

The settings entry is live now (Synthesis engine); choosing FluidSynth is
refused with a toast until the native module exists.

