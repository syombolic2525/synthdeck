using System.Buffers.Binary;
using System.IO;

namespace CfgStudio;

// Deterministic General MIDI mix used only to compare a CFG's overall loudness.
// It exercises common melodic, bass, pad, and drum sounds without an external asset.
static class ReferenceMix {
    static readonly int[] Programs = [24, 32, 50, 80, 10, 59, 4];
    const int Kick = 36, Snare = 38, Hat = 42, Crash = 49;
    public static bool Uses(Address a) => a.Bank == 0 &&
        (a.Drum ? a.Number is Kick or Snare or Hat or Crash : Programs.Contains(a.Number));

    public static void WriteMidi(string path) {
        const int ppq = 480;
        var events = new List<(int Tick, int Order, byte[] Data)>();
        void Add(int tick, int order, params byte[] data) => events.Add((tick, order, data));
        void Note(double beat, int channel, int note, int velocity, double length) {
            int tick = (int)Math.Round(beat * ppq);
            int end = (int)Math.Round((beat + length) * ppq);
            Add(tick, 2, (byte)(0x90 | channel), (byte)note, (byte)velocity);
            Add(end, 1, (byte)(0x80 | channel), (byte)note, 0);
        }

        Add(0, 0, 0xff, 0x51, 0x03, 0x07, 0xa1, 0x20); // 120 BPM
        Add(0, 0, 0xff, 0x58, 0x04, 0x04, 0x02, 0x18, 0x08);
        for (int channel = 0; channel < Programs.Length; channel++) {
            Add(0, 1, (byte)(0xc0 | channel), (byte)Programs[channel]);
            Add(0, 1, (byte)(0xb0 | channel), 7, 105);
            Add(0, 1, (byte)(0xb0 | channel), 11, 127);
            Add(0, 1, (byte)(0xb0 | channel), 10, 64);
        }
        Add(0, 1, 0xb9, 7, 105);
        Add(0, 1, 0xb9, 11, 127);

        int[][] chords =
        [
            [60, 64, 67], [55, 59, 62], [57, 60, 64], [53, 57, 60]
        ];
        int[] roots = [48, 43, 45, 41];
        int[] melody = [76, 76, 79, 76, 74, 72, 71, 74, 74, 74, 77, 74, 72, 71, 69, 72,
                        72, 72, 76, 72, 71, 69, 67, 71, 69, 71, 72, 74, 76, 79, 81, 79];
        for (int bar = 0; bar < 8; bar++) {
            int baseBeat = bar * 4;
            int chord = bar % 4;
            for (int step = 0; step < 8; step++)
                Note(baseBeat + step * 0.5, 0, chords[chord][step % 3] + 12, 72, 0.4);
            int root = roots[chord];
            Note(baseBeat, 1, root, 100, 0.9);
            Note(baseBeat + 0.5, 1, root, 82, 0.4);
            Note(baseBeat + 1, 1, root + 7, 88, 0.6);
            Note(baseBeat + 2, 1, root, 96, 0.9);
            Note(baseBeat + 2.5, 1, root, 80, 0.4);
            Note(baseBeat + 3, 1, root + 7, 88, 0.8);
            foreach (int note in chords[chord]) {
                Note(baseBeat, 2, note + 12, 76, 3.8);
                Note(baseBeat, 6, note, 58, 0.55);
            }
            for (int step = 0; step < 8; step++) {
                if (step is 3 or 7) continue;
                Note(baseBeat + step * 0.5, 3, melody[(bar % 4) * 8 + step], 88, 0.42);
                Note(baseBeat + step * 0.5, 4, melody[(bar % 4) * 8 + step] + 12, 66, 0.42);
            }
            Note(baseBeat, 5, chords[chord][0] + 12, 86, 0.8);
            Note(baseBeat + 2, 5, chords[chord][2] + 12, 84, 0.7);
            Note(baseBeat, 9, Kick, 110, 0.2);
            Note(baseBeat + 2, 9, Kick, 105, 0.2);
            Note(baseBeat + 1, 9, Snare, 100, 0.2);
            Note(baseBeat + 3, 9, Snare, 100, 0.2);
            for (int step = 0; step < 8; step++) Note(baseBeat + step * 0.5, 9, Hat, 72, 0.15);
            if (bar is 0 or 4) Note(baseBeat, 9, Crash, 92, 0.9);
        }
        Add(8 * 4 * ppq, 99, 0xff, 0x2f, 0x00);
        events.Sort((a, b) => a.Tick != b.Tick ? a.Tick.CompareTo(b.Tick) : a.Order.CompareTo(b.Order));

        using var track = new MemoryStream();
        void V(int value) {
            int buffer = value & 127;
            while ((value >>= 7) > 0) buffer = (buffer << 8) | ((value & 127) | 128);
            while (true) {
                track.WriteByte((byte)buffer);
                if ((buffer & 128) == 0) break;
                buffer >>= 8;
            }
        }
        int previous = 0;
        foreach (var item in events) {
            V(item.Tick - previous);
            previous = item.Tick;
            track.Write(item.Data, 0, item.Data.Length);
        }
        using var output = File.Create(path);
        output.Write("MThd"u8);
        output.Write(new byte[] { 0, 0, 0, 6 });
        Span<byte> header = stackalloc byte[6];
        BinaryPrimitives.WriteInt16BigEndian(header[0..2], 0);
        BinaryPrimitives.WriteInt16BigEndian(header[2..4], 1);
        BinaryPrimitives.WriteInt16BigEndian(header[4..6], ppq);
        output.Write(header);
        output.Write("MTrk"u8);
        Span<byte> length = stackalloc byte[4];
        BinaryPrimitives.WriteInt32BigEndian(length, (int)track.Length);
        output.Write(length);
        track.Position = 0;
        track.CopyTo(output);
    }
}
