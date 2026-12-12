package com.xperia64.timidityae;

import com.xperia64.timidityae.gui.PianoRollClockSmoother;
import com.xperia64.timidityae.synth.EngineManager;
import com.xperia64.timidityae.synth.MidiEventParser;
import com.xperia64.timidityae.synth.SynthesisEngine;
import com.xperia64.timidityae.util.ObjectSerializer;
import com.xperia64.timidityae.util.PlaybackQueueSnapshot;
import com.xperia64.timidityae.util.SongMixPresetStore;
import com.xperia64.timidityae.util.WavWriter;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Regression tests for Round 3 hardening fixes across parser, serialization,
 * WAV export, queue snapshot, mix presets, clock smoother, and engine fallback.
 */
public class Round3HardeningTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void midiEventParser_guardsBoundsAndIntegerOverflow() {
        List<int[]> events = new ArrayList<>();
        MidiEventParser parser = new MidiEventParser((st, d1, d2) -> events.add(new int[]{st, d1, d2}));
        byte[] packet = new byte[]{(byte) 0x90, 60, 100};

        parser.feed(null, 0, 3);
        parser.feed(packet, -1, 3);
        parser.feed(packet, packet.length, 3);
        parser.feed(packet, 0, 0);
        assertTrue(events.isEmpty());

        // offset + Integer.MAX_VALUE would overflow signed 32-bit int without subtraction clamping
        byte[] shifted = new byte[]{0x00, (byte) 0x90, 64, 90};
        parser.feed(shifted, 1, Integer.MAX_VALUE);
        assertEquals(1, events.size());
        assertEquals(0x90, events.get(0)[0]);
        assertEquals(64, events.get(0)[1]);
        assertEquals(90, events.get(0)[2]);
    }

    @Test
    public void objectSerializer_handlesMixedListsAndMalformedV2() throws Exception {
        ArrayList<Object> mixedStrings = new ArrayList<>();
        mixedStrings.add("alpha");
        mixedStrings.add(42);
        mixedStrings.add(null);
        String encoded = ObjectSerializer.serialize(mixedStrings);
        Object decoded = ObjectSerializer.deserialize(encoded);
        assertTrue(decoded instanceof ArrayList);
        @SuppressWarnings("unchecked")
        ArrayList<String> out = (ArrayList<String>) decoded;
        assertEquals(3, out.size());
        assertEquals("alpha", out.get(0));
        assertEquals("42", out.get(1));
        assertEquals("", out.get(2));

        String[] malformed = new String[]{
                "v2:|0",
                "v2:I|2|1|not_an_int",
                "v2:N|1|xyz"
        };
        for (String bad : malformed) {
            try {
                ObjectSerializer.deserialize(bad);
                fail("Expected IOException for malformed payload: " + bad);
            } catch (IOException expected) {
                // expected
            }
        }
    }

    @Test
    public void wavWriter_guardsInvalidArgsAndBufferBounds() throws Exception {
        WavWriter writer = new WavWriter();
        assertFalse(writer.setupOutputFile((String) null, false, 44100));
        assertTrue(writer.finishedWriting);
        assertFalse(writer.setupOutputFile("", false, 44100));

        File out = tmp.newFile("test_out.wav");
        assertFalse(writer.setupOutputFile(out.getAbsolutePath(), false, 0));
        assertFalse(writer.setupOutputFile(out.getAbsolutePath(), false, -44100));

        assertTrue(writer.setupOutputFile(out.getAbsolutePath(), false, 44100));
        byte[] pcm = new byte[8];
        assertThrowsIO(() -> writer.write(null, 0, 4));
        assertThrowsIO(() -> writer.write(pcm, -1, 4));
        assertThrowsIO(() -> writer.write(pcm, 0, -1));
        assertThrowsIO(() -> writer.write(pcm, 4, 8));
        assertThrowsIO(() -> writer.write(pcm, 2, Integer.MAX_VALUE));

        writer.write(pcm, 0, 0);
        writer.write(pcm, 0, pcm.length);
        writer.finishOutput();
        assertTrue(writer.finishedWriting);
        assertEquals(44L + pcm.length, out.length());
    }

    @Test
    public void playbackQueueSnapshot_filtersBlankEntriesAndAdjustsIndices() {
        PlaybackQueueSnapshot.State state = new PlaybackQueueSnapshot.State(
                Arrays.asList(null, "", "/a.mid", "", "/b.mid", "/c.mid"),
                4, 5, 0, 0, "/", "b");
        assertTrue(state.isValid());
        assertEquals(Arrays.asList("/a.mid", "/b.mid", "/c.mid"), state.playList);
        assertEquals(1, state.currSongNumber);
        assertEquals(2, state.realSongNumber);

        PlaybackQueueSnapshot.State empty = new PlaybackQueueSnapshot.State(
                Arrays.asList(null, ""), 0, 0, 0, 0, "/", "");
        assertFalse(empty.isValid());
        assertTrue(empty.playList.isEmpty());
        assertEquals(-1, empty.currSongNumber);
        assertEquals(-1, empty.realSongNumber);
    }

    @Test
    public void channelOverride_normalizesInvalidInstrumentModes() {
        SongMixPresetStore.ChannelOverride badGm = new SongMixPresetStore.ChannelOverride(
                0, SongMixPresetStore.InstrumentMode.GM_PROGRAM, -1, null, -1);
        assertEquals(SongMixPresetStore.InstrumentMode.NONE, badGm.instMode);
        assertTrue(badGm.isDefault());

        SongMixPresetStore.ChannelOverride badExt = new SongMixPresetStore.ChannelOverride(
                1, SongMixPresetStore.InstrumentMode.EXTERNAL_SF2, -1, null, -1);
        assertEquals(SongMixPresetStore.InstrumentMode.NONE, badExt.instMode);
        assertTrue(badExt.isDefault());

        SongMixPresetStore.ChannelOverride badDrumWithVol = new SongMixPresetStore.ChannelOverride(
                9, SongMixPresetStore.InstrumentMode.EXTERNAL_CFG_DRUMSET, -1, null, 100);
        assertEquals(SongMixPresetStore.InstrumentMode.NONE, badDrumWithVol.instMode);
        assertEquals(100, badDrumWithVol.volume);
        assertFalse(badDrumWithVol.isDefault());
    }

    @Test
    public void pianoRollClockSmoother_guardsNonFiniteSpeed() {
        PianoRollClockSmoother smoother = new PianoRollClockSmoother();
        double t0 = smoother.update(1000L, 1, true, Double.NaN, 16L, 50);
        assertTrue(Double.isFinite(t0));
        assertEquals(950.0, t0, 0.01);

        double t1 = smoother.update(1016L, 1, true, Double.POSITIVE_INFINITY, 16L, 50);
        assertTrue(Double.isFinite(t1));
        assertTrue(t1 >= t0);
    }

    @Test
    public void engineManager_activeWithNullContextFallsBackToTimidity() {
        SynthesisEngine engine = EngineManager.active(null);
        assertNotNull(engine);
        assertEquals(EngineManager.ID_TIMIDITY, engine.id());
    }

    private interface IoRunnable {
        void run() throws IOException;
    }

    private static void assertThrowsIO(IoRunnable r) {
        try {
            r.run();
            fail("Expected IOException");
        } catch (IOException expected) {
            // expected
        }
    }
}
