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
        int[] counts = new int[CHANNELS];
        for (byte channel : notes.channel) {
            int ch = channel & 0xFF;
            if (ch < CHANNELS) counts[ch]++;
        }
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
    public static final class Part {
        private final int[] times, programsAt, programValue;
        private final byte[] velocity, key, strikes, attackKey;
        private final int[] pressed, lastHit;
        private final float[] envelope;
        private final int length;
        private static final int ON = 1 << 30;
        Part(MidiNoteTimeline n, int ch, int count, int offset, Programs programs) {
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
            TreeSet<Integer> held = new TreeSet<>((a, b) -> {
                int v = Byte.compare(n.velocity[b], n.velocity[a]);
                return v != 0 ? v : Integer.compare(b, a);
            });
            int steps = 0, hit = -1;
            for (int i = 0; i < events.length;) {
                int ms = (int) (events[i] >> 32);
                int attack = 0;
                do {
                    int e = (int) events[i++], id = e & ~ON;
                    if ((e & ON) == 0)
                        held.remove(id);
                    else {
                        held.add(id);
                        if (n.velocity[id] >= attack) {
                            attack = n.velocity[id];
                            attackKey[steps] = n.note[id];
                        }
                    }
                } while (i < events.length && events[i] >> 32 == ms);
                times[steps] = ms;
                envelope[steps] = steps == 0 ? 0 : level(steps - 1, ms);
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
        public float level(int i, int ms) {
            int limit = length > 0 ? length : times.length;
            if (i < 0 || i >= limit)
                return 0;
            float target = velocity[i] / 127f;
            float tau = target > envelope[i] ? 18 : 145;
            return target + (envelope[i] - target) * (float) Math.exp(-Math.max(0, ms - times[i]) / tau);
        }
    }
}
