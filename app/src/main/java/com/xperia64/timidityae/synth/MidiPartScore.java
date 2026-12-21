package com.xperia64.timidityae.synth;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.TreeSet;

/** Note transitions in original song milliseconds, shared by the history strip and the live readout. */
public final class MidiPartScore {
    public static final int CHANNELS = 32;
    public final Part[] parts = new Part[CHANNELS];
    public final int usedMask;
    public final int lowestNote, highestNote;
    private final MidiNoteTimeline noteTimeline;
    private final int sourceOffsetMs;

    static final class Program {
        final long tick;
        final int ch, value;
        int ms;
        Program(long time, int channel, int program) {
            tick = time;
            ch = channel;
            value = program;
        }
    }
    static final class Programs {
        final ArrayList<Program> changes = new ArrayList<>();
        void add(long tick, int ch, int value) {
            if (changes.size() < 200000)
                changes.add(new Program(tick, ch, value));
        }
    }
    MidiPartScore(MidiNoteTimeline notes, Programs programs, boolean trim) {
        int offset = trim ? notes.firstNoteMs : 0;
        noteTimeline = notes;
        sourceOffsetMs = offset;
        int[] counts = new int[CHANNELS];
        int low = 127, high = 0;
        for (int i = 0; i < notes.count; i++) {
            int ch = notes.channel[i] & 0xFF;
            if (ch >= CHANNELS) continue;
            counts[ch]++;
            int key = notes.note[i] & 0x7f;
            low = Math.min(low, key);
            high = Math.max(high, key);
        }
        lowestNote = low;
        highestNote = high;
        int mask = 0;
        programs.changes.sort(Comparator.comparingInt(p -> p.ms));
        for (int ch = 0; ch < CHANNELS; ch++) {
            if (counts[ch] == 0)
                continue;
            mask |= 1 << ch;
            parts[ch] = new Part(notes, ch, counts[ch], offset, programs);
        }
        usedMask = mask;
    }

    /** Fills 128-bit active-note masks per channel for the audible playback position. */
    public void fillActiveNoteMasks(int playbackMs, int[] outMasks) {
        if (outMasks != null) Arrays.fill(outMasks, 0);
        if (outMasks == null || noteTimeline == null || playbackMs < 0) return;
        int now = playbackMs + sourceOffsetMs;
        int channels = Math.min(CHANNELS, outMasks.length / 4);
        int first = noteTimeline.firstActiveAt(now);
        for (int i = first; i < noteTimeline.count; i++) {
            if (noteTimeline.startMs[i] > now) break;
            if (noteTimeline.endMs[i] <= now) continue;
            int ch = noteTimeline.channel[i] & 0xFF;
            if (ch >= channels) continue;
            int key = noteTimeline.note[i] & 0x7f;
            outMasks[ch * 4 + (key >> 5)] |= 1 << (key & 31);
        }
    }
    public static final class Part {
        private final int[] times, programsAt, programValue;
        private final byte[] velocity, key, strikes, attackKey;
        private final int[] pressed, lastHit;
        private final float[] envelope, amplitude;
        private final MidiNoteTimeline timeline;
        private final int channel, sourceOffsetMs;
        private final int length;
        private static final int ON = 1 << 30;
        Part(MidiNoteTimeline n, int ch, int count, int offset, Programs programs) {
            timeline = n;
            channel = ch;
            sourceOffsetMs = offset;
            long[] events = new long[2 * count];
            int j = 0;
            for (int i = 0; i < n.count; i++)
                if (n.channel[i] == ch) {
                    events[j++] = ((long) (n.startMs[i] - offset) << 32) | (ON + i);
                    events[j++] = ((long) (n.endMs[i] - offset) << 32) | i;
                }
            Arrays.sort(events);
            times = new int[j];
            velocity = new byte[j];
            key = new byte[j];
            strikes = new byte[j];
            attackKey = new byte[j];
            pressed = new int[j];
            lastHit = new int[j];
            envelope = new float[j];
            amplitude = new float[j];
            TreeSet<Integer> held = new TreeSet<>((a, b) -> {
                int v = Byte.compare(n.velocity[b], n.velocity[a]);
                return v != 0 ? v : Integer.compare(b, a);
            });
            int steps = 0, hit = -1;
            double heldPower = 0.0;
            for (int i = 0; i < events.length;) {
                int ms = (int) (events[i] >> 32);
                int attack = 0;
                do {
                    int e = (int) events[i++], id = e & ~ON;
                    if ((e & ON) == 0) {
                        if (held.remove(id)) {
                            float noteAmp = n.velocity[id] / 127f;
                            heldPower = Math.max(0.0, heldPower - noteAmp * noteAmp);
                        }
                    } else {
                        if (held.add(id)) {
                            float noteAmp = n.velocity[id] / 127f;
                            heldPower += noteAmp * noteAmp;
                        }
                        if (n.velocity[id] >= attack) {
                            attack = n.velocity[id];
                            attackKey[steps] = n.note[id];
                        }
                    }
                } while (i < events.length && events[i] >> 32 == ms);
                times[steps] = ms;
                envelope[steps] = steps == 0 ? 0 : envelopeAt(steps - 1, ms);
                amplitude[steps] = (float) Math.min(1.0, Math.sqrt(heldPower));
                if (!held.isEmpty()) {
                    int id = held.first();
                    velocity[steps] = n.velocity[id];
                    key[steps] = n.note[id];
                } else
                    key[steps] = -1;
                pressed[steps] = held.size();
                strikes[steps] = (byte) attack;
                if (attack > 0)
                    hit = steps;
                lastHit[steps] = hit;
                steps++;
            }
            length = steps;
            int size = 0;
            for (Program p : programs.changes)
                if (p.ch == ch)
                    size++;
            programsAt = new int[size];
            programValue = new int[size];
            j = 0;
            for (Program p : programs.changes)
                if (p.ch == ch) {
                    programsAt[j] = p.ms - offset;
                    programValue[j++] = p.value;
                }
        }
        private static int floor(int[] a, int n, int time) {
            int lo = 0, hi = n;
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (a[mid] <= time)
                    lo = mid + 1;
                else
                    hi = mid;
            }
            return lo - 1;
        }
        public int step(int ms) {
            return floor(times, length, ms);
        }
        public int program(int ms) {
            int i = floor(programsAt, programsAt.length, ms);
            return i < 0 ? 0 : programValue[i];
        }
        public int countAt(int i) {
            return (i < 0 || i >= length) ? 0 : pressed[i];
        }
        public int velocityAt(int i) {
            return (i < 0 || i >= length) ? 0 : velocity[i];
        }
        public int noteAt(int i) {
            return (i < 0 || i >= length) ? -1 : key[i];
        }
        public int lastAttack(int i) {
            return (i < 0 || i >= length) ? -1 : lastHit[i];
        }
        public int time(int i) {
            return (i < 0 || i >= length) ? 0 : times[i];
        }
        public int strike(int i) {
            return (i < 0 || i >= length) ? 0 : strikes[i];
        }
        public int strikeKey(int i) {
            return (i < 0 || i >= length) ? -1 : attackKey[i];
        }
        public int size() {
            return length;
        }
        /** Shared channel level at the audible timestamp, used by the bar and history graph. */
        public float level(int i, int ms) {
            return i < 0 || i >= length ? 0f : envelopeAt(i, ms);
        }
        /** Instantaneous level target for the responsive channel bar meter. */
        public float activeLevel(int i, int ms) {
            return i < 0 || i >= length ? 0f : targetLevel(i, ms);
        }
        /** Channel bar meter target preserving short percussion hits between UI frames. */
        public float meterTarget(int ms) {
            int i = step(ms);
            if (i < 0 || i >= length) return 0f;
            float target = Math.max(targetLevel(i, ms), envelopeAt(i, ms));
            int hit = lastAttack(i);
            if (hit >= 0) {
                int age = ms - times[hit];
                if (age >= 0 && age < 45) {
                    // A later CC7/CC11 increase must not amplify a past strike.
                    float dyn = Math.min(timeline.dynamicsAt(channel, times[hit] + sourceOffsetMs),
                            timeline.dynamicsAt(channel, ms + sourceOffsetMs));
                    if (Float.isFinite(dyn) && dyn > 0f) {
                        float strikeLvl = Math.min(1f, (strikes[hit] / 127f) * dyn) * (1f - age / 45f);
                        if (strikeLvl > target) target = strikeLvl;
                    }
                }
            }
            return target;
        }
        private float targetLevel(int i, int ms) {
            float dyn = timeline.dynamicsAt(channel, ms + sourceOffsetMs);
            if (!Float.isFinite(dyn) || dyn <= 0f) return 0f;
            return Math.min(1f, Math.max(0f, amplitude[i] * dyn));
        }
        private float envelopeAt(int i, int ms) {
            float target = targetLevel(i, ms);
            float tau = target > envelope[i] ? 18f : 145f;
            return target + (envelope[i] - target) * (float) Math.exp(-Math.max(0, ms - times[i]) / tau);
        }
    }
}
