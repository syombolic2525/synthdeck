/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui;

import java.util.Arrays;

/** PCM already accepted by the AudioTrack, indexed in the same frame domain as its playback head. */
public final class AudioTap {
    public static final int FFT_SIZE = 2048;
    public static final int LONG_FFT_SIZE = 32768;
    private static int[] stereo = new int[1 << 17];
    private static long first, end, lastTaken;
    private static int generation;
    private static final int HISTORY = 512;
    private static final long[] voiceFrames = new long[HISTORY];
    private static final byte[][] voices = new byte[HISTORY][32];
    private static int head, used;
    private static boolean enabled = true;
    private static volatile int activeConsumers = 0;

    private AudioTap() {}

    public static void acquireConsumer() {
        synchronized (AudioTap.class) {
            activeConsumers++;
        }
    }

    public static void releaseConsumer() {
        synchronized (AudioTap.class) {
            if (activeConsumers > 0) activeConsumers--;
        }
    }

    public static boolean hasConsumers() {
        return activeConsumers > 0;
    }

    public static synchronized void configure(int rate, int channels, int bufferBytes) {
        // Cover the whole output queue, up to 1.2 s of route latency and trim, and the long analysis window.
        long needed = (long) bufferBytes / (2 * Math.max(1, channels)) + (rate * 12L / 10) + LONG_FFT_SIZE + FFT_SIZE;
        int size = 1 << 15;
        while (size < needed && size < (1 << 22)) size <<= 1;
        if (stereo.length != size)
            stereo = new int[size];
        reset(0);
    }

    public static synchronized void reset(long base) {
        first = end = lastTaken = base;
        head = used = 0;
        generation++;
    }

    public static synchronized int generation() {
        return generation;
    }
    public static synchronized long written() {
        return end;
    }
    public static synchronized boolean needsVoices(int rate) {
        return used == 0 || end - voiceFrames[(head - 1) & (HISTORY - 1)] >= rate / 60;
    }
    public static synchronized void recordVoices(int[] counts) {
        if (counts == null) return;
        voiceFrames[head] = end;
        int n = Math.min(32, counts.length);
        for (int i = 0; i < n; i++) voices[head][i] = (byte) Math.min(127, Math.max(0, counts[i]));
        for (int i = n; i < 32; i++) voices[head][i] = 0;
        head = (head + 1) & (HISTORY - 1);
        used = Math.min(HISTORY, used + 1);
    }
    public static synchronized void voicesAt(long frame, byte[] out) {
        if (out == null || out.length == 0) return;
        int n = Math.min(32, out.length);
        for (int i = 0; i < used; i++) {
            int slot = (head - 1 - i) & (HISTORY - 1);
            if (voiceFrames[slot] <= frame) {
                System.arraycopy(voices[slot], 0, out, 0, n);
                if (n < out.length) Arrays.fill(out, n, out.length, (byte) 0);
                return;
            }
        }
        Arrays.fill(out, (byte) 0);
    }
    public static synchronized long audibleFrame(long played, int rate, int delayMs) {
        return Math.min(end, played - Math.round(delayMs * (double) rate / 1000));
    }
    public static synchronized boolean isEnabled() {
        return enabled;
    }
    public static synchronized void setEnabled(boolean on) {
        enabled = on;
        reset(0);
    }

    public static void feed(byte[] data, int length) {
        feed(data, length, false);
    }
    public static void feed(byte[] data, int length, boolean mono) {
        if (data != null)
            append(data, 0, Math.min(length, data.length), mono ? 1 : 2);
    }

    public static synchronized void appendIfObserved(byte[] data, int offset, int bytes, int channels) {
        if (data == null || bytes <= 0 || offset < 0 || offset >= data.length) return;
        int avail = Math.min(bytes, data.length - offset);
        int stride = Math.max(1, channels) * 2;
        if (activeConsumers <= 0) {
            int frames = avail / stride;
            if (frames > 0) {
                end += frames;
                first = end;
            }
            return;
        }
        append(data, offset, avail, channels);
    }

    public static synchronized void appendIfObserved(short[] data, int offset, int samples, int channels) {
        if (data == null || samples <= 0 || offset < 0 || offset >= data.length) return;
        int avail = Math.min(samples, data.length - offset);
        int ch = Math.max(1, channels);
        if (activeConsumers <= 0) {
            int frames = avail / ch;
            if (frames > 0) {
                end += frames;
                first = end;
            }
            return;
        }
        append(data, offset, avail, channels);
    }

    public static synchronized void appendIfObserved(float[] data, int offset, int samples, int channels) {
        if (data == null || samples <= 0 || offset < 0 || offset >= data.length) return;
        int avail = Math.min(samples, data.length - offset);
        int ch = Math.max(1, channels);
        if (activeConsumers <= 0) {
            int frames = avail / ch;
            if (frames > 0) {
                end += frames;
                first = end;
            }
            return;
        }
        append(data, offset, avail, channels);
    }

    public static synchronized void append(byte[] data, int offset, int bytes, int channels) {
        if (data == null || bytes <= 0 || offset < 0) return;
        int endPos = Math.min(data.length, offset + bytes);
        int ch = Math.max(1, channels);
        int mask = stereo.length - 1;
        int stride = ch * 2;
        for (int pos = offset; pos + stride <= endPos; pos += stride) {
            int left = (data[pos] & 255) | (data[pos + 1] << 8);
            int right = ch == 1 ? left : (data[pos + 2] & 255) | (data[pos + 3] << 8);
            stereo[(int) end++ & mask] = (left & 65535) | (right << 16);
        }
        first = Math.max(first, end - stereo.length);
    }

    public static void feedShorts(short[] data, int samples, int channels) {
        if (data != null)
            append(data, 0, Math.min(samples, data.length), channels == 1 ? 1 : 2);
    }

    public static synchronized void append(short[] data, int offset, int samples, int channels) {
        if (data == null || samples <= 0 || offset < 0) return;
        int endPos = Math.min(data.length, offset + samples);
        int ch = Math.max(1, channels);
        int mask = stereo.length - 1;
        for (int pos = offset; pos + ch <= endPos; pos += ch) {
            int left = data[pos];
            int right = ch == 1 ? left : data[pos + 1];
            stereo[(int) end++ & mask] = (left & 65535) | (right << 16);
        }
        first = Math.max(first, end - stereo.length);
    }

    public static synchronized void append(float[] data, int offset, int samples, int channels) {
        if (data == null || samples <= 0 || offset < 0) return;
        int endPos = Math.min(data.length, offset + samples);
        int mask = stereo.length - 1;
        int ch = Math.max(1, channels);
        for (int pos = offset; pos + ch <= endPos; pos += ch) {
            float fl = Float.isFinite(data[pos]) ? data[pos] : 0f;
            float fr = ch == 1 ? fl : (Float.isFinite(data[pos + 1]) ? data[pos + 1] : 0f);
            int left = Math.max(-32768, Math.min(32767, Math.round(fl * 32767f)));
            int right = Math.max(-32768, Math.min(32767, Math.round(fr * 32767f)));
            stereo[(int) end++ & mask] = (left & 65535) | (right << 16);
        }
        first = Math.max(first, end - stereo.length);
    }

    /** Copy a window ending at the requested audible frame. Never substitute a newer window. */
    public static synchronized boolean read(long frame, float[] left, float[] right) {
        if (left == null || right == null || left.length == 0 || right.length == 0
                || frame <= first || frame > end)
            return false;
        int count = Math.min(left.length, right.length);
        int missing = (int) Math.max(0, first - (frame - count));
        Arrays.fill(left, 0, missing, 0);
        Arrays.fill(right, 0, missing, 0);
        int mask = stereo.length - 1;
        for (int i = missing; i < count; i++) {
            int pair = stereo[(int) (frame - count + i) & mask];
            left[i] = (short) pair / 32768f;
            right[i] = (short) (pair >>> 16) / 32768f;
        }
        return true;
    }

    /**
     * Reads and low-pass decimates a long stereo window ending at {@code frame} directly from
     * the ring buffer into {@code outLeft}/{@code outRight} without copying the full long window.
     *
     * @return number of valid source frames covered by the window (0 if {@code frame} is out of range).
     */
    public static int readDecimated(long frame, int decim, float[] fir, float[] outLeft, float[] outRight) {
        if (decim <= 0 || fir == null || fir.length == 0 || outLeft == null || outRight == null) {
            return 0;
        }
        final int[] buf;
        final long curFirst;
        final long curEnd;
        final int curGen;
        synchronized (AudioTap.class) {
            if (frame <= first || frame > end) {
                return 0;
            }
            buf = stereo;
            curFirst = first;
            curEnd = end;
            curGen = generation;
        }
        int count = Math.min(outLeft.length, outRight.length);
        long windowFrames = (long) count * decim;
        long validFrames = Math.max(0L, Math.min(windowFrames, frame - curFirst));
        if (validFrames < (long) decim * 16L) {
            return (int) validFrames;
        }
        int taps = fir.length;
        int half = taps >> 1;
        int mask = buf.length - 1;
        long windowStart = frame - windowFrames;
        for (int i = 0; i < count; i++) {
            long center = windowStart + (long) i * decim + (decim - 1);
            long baseIdx = center - half;
            float sumL = 0f;
            float sumR = 0f;
            if (baseIdx >= curFirst && baseIdx + taps <= curEnd) {
                for (int t = 0; t < taps; t++) {
                    int pair = buf[(int) (baseIdx + t) & mask];
                    float w = fir[t];
                    sumL += ((short) pair) * w;
                    sumR += ((short) (pair >>> 16)) * w;
                }
            } else {
                for (int t = 0; t < taps; t++) {
                    long idx = baseIdx + t;
                    if (idx < curFirst || idx >= curEnd) continue;
                    int pair = buf[(int) idx & mask];
                    float w = fir[t];
                    sumL += ((short) pair) * w;
                    sumR += ((short) (pair >>> 16)) * w;
                }
            }
            outLeft[i] = sumL / 32768f;
            outRight[i] = sumR / 32768f;
        }
        long oldestRead = Math.max(curFirst, windowStart + (decim - 1) - half);
        synchronized (AudioTap.class) {
            if (buf != stereo || curGen != generation || oldestRead < first) {
                return 0;
            }
        }
        return (int) validFrames;
    }

    /** Latest mono window used by the offline diagnostics. */
    public static synchronized boolean take(float[] out) {
        if (!enabled || out == null || out.length == 0 || end == lastTaken)
            return false;
        for (int i = 0; i < out.length; i++) {
            long index = end - out.length + i;
            int pair = index < first ? 0 : stereo[(int) index & (stereo.length - 1)];
            out[i] = ((short) pair + (short) (pair >>> 16)) / 65536f;
        }
        lastTaken = end;
        return true;
    }
}
