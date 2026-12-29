package com.xperia64.timidityae;

import com.xperia64.timidityae.synth.GusToneMap;
import com.xperia64.timidityae.synth.MidiEventParser;
import com.xperia64.timidityae.synth.MidiNoteTimeline;
import com.xperia64.timidityae.synth.MidiTextExtractor;
import com.xperia64.timidityae.util.BatchExportPlan;
import com.xperia64.timidityae.util.MidiTitleReader;
import com.xperia64.timidityae.util.MusicDocument;
import com.xperia64.timidityae.util.SoundfontInfo;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Deterministic fuzz and boundary-resilience tests for all file/stream parsers.
 * Ensures malformed, truncated, cyclic, or adversarial inputs never trigger
 * unhandled RuntimeExceptions, infinite loops, or stack overflows.
 */
public class ParserFuzzRegressionTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void midiParsers_surviveStructuredAndRandomFuzz() throws Exception {
        Random rng = new Random(0x5EED_4810L);

        // 1. Completely random byte arrays
        for (int i = 0; i < 120; i++) {
            int len = rng.nextInt(512);
            byte[] data = new byte[len];
            rng.nextBytes(data);
            exerciseAllMidiParsers(data);
        }

        // 2. Structured SMF mutations: valid MThd/MTrk tags with adversarial lengths, formats, varints, meta & SysEx
        int[] weirdFormats = {0, 1, 2, 3, 0xFFFF};
        int[] weirdDivisions = {0, 1, 480, 0x7FFF, 0x8000, 0xE728, 0xFFFF};
        for (int i = 0; i < 180; i++) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(new byte[]{'M', 'T', 'h', 'd'});
            int hdrLen = (i % 7 == 0) ? rng.nextInt(12) : 6;
            writeBe32(out, hdrLen);
            writeBe16(out, weirdFormats[rng.nextInt(weirdFormats.length)]);
            int tracks = rng.nextInt(6);
            writeBe16(out, tracks);
            writeBe16(out, weirdDivisions[rng.nextInt(weirdDivisions.length)]);
            for (int t = 0; t < Math.min(tracks, 3); t++) {
                out.write(new byte[]{'M', 'T', 'r', 'k'});
                int declaredLen = (i % 5 == 0) ? (0x7FFF_0000 | rng.nextInt(256)) : rng.nextInt(256);
                writeBe32(out, declaredLen);
                int actual = rng.nextInt(192);
                byte[] body = new byte[actual];
                rng.nextBytes(body);
                if (actual >= 8) {
                    // Inject extreme varints, meta events, and SysEx fragments
                    body[0] = (byte) 0xFF;
                    body[1] = (byte) rng.nextInt(256);
                    body[2] = (byte) (0x80 | rng.nextInt(128));
                    body[3] = (byte) 0xF0;
                    body[4] = (byte) 0x41;
                    body[5] = (byte) 0x10;
                    body[6] = (byte) 0x45;
                }
                out.write(body);
            }
            exerciseAllMidiParsers(out.toByteArray());
        }
    }

    private static void exerciseAllMidiParsers(byte[] data) throws IOException {
        MidiNoteTimeline.parse(new ByteArrayInputStream(data));
        MidiNoteTimeline.readParts(new ByteArrayInputStream(data), true);
        MidiTextExtractor.SongTextData text = MidiTextExtractor.parse(data);
        assertNotNull(text);
        text.buildLyricLines();
        text.collectEmbeddedNotes();
        MidiTitleReader.parse(data);
    }

    @Test
    public void liveMidiEventParser_emitsOnlyValidBoundedMessagesUnderRandomStream() {
        Random rng = new Random(0x11CE_CAFE);
        AtomicInteger emitted = new AtomicInteger();
        MidiEventParser parser = new MidiEventParser((status, data1, data2) -> {
            emitted.incrementAndGet();
            assertTrue("Status must be channel voice 0x80..0xEF: " + status,
                    status >= 0x80 && status <= 0xEF);
            assertTrue("data1 must be 0..127: " + data1, data1 >= 0 && data1 <= 127);
            assertTrue("data2 must be 0..127: " + data2, data2 >= 0 && data2 <= 127);
        });

        byte[] stream = new byte[4096];
        rng.nextBytes(stream);
        parser.feed(stream, 0, stream.length);
        // Feed explicit SysEx without terminator followed by real-time clock bytes
        byte[] sysex = new byte[]{(byte) 0xF0, 0x41, 0x10, (byte) 0xF8, (byte) 0xFA, 0x01, 0x02};
        parser.feed(sysex, 0, sysex.length);
        parser.reset();
        // Valid Note On after reset must still work
        byte[] noteOn = new byte[]{(byte) 0x90, 60, 100};
        parser.feed(noteOn, 0, noteOn.length);
        assertTrue("Expected at least one valid parsed channel message", emitted.get() > 0);
    }

    @Test
    public void soundfontInfo_survivesCorruptRiffAndPhdrChunks() throws Exception {
        Random rng = new Random(0x5F20_2026L);
        for (int i = 0; i < 150; i++) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(new byte[]{'R', 'I', 'F', 'F'});
            writeLe32(out, rng.nextInt());
            out.write(new byte[]{'s', 'f', 'b', 'k'});
            out.write(new byte[]{'L', 'I', 'S', 'T'});
            int listSize = (i % 4 == 0) ? 0x7FFF_FFFF : rng.nextInt(512);
            writeLe32(out, listSize);
            out.write(new byte[]{'p', 'd', 't', 'a'});
            out.write(new byte[]{'p', 'h', 'd', 'r'});
            int phdrSize = (i % 3 == 0) ? -1 : rng.nextInt(380);
            writeLe32(out, phdrSize);
            byte[] junk = new byte[rng.nextInt(256)];
            rng.nextBytes(junk);
            out.write(junk);

            byte[] sf = out.toByteArray();
            List<SoundfontInfo.PresetEntry> presets = SoundfontInfo.listSf2Presets(new ByteArrayInputStream(sf));
            assertNotNull(presets);
            int count = SoundfontInfo.countSf2Presets(new ByteArrayInputStream(sf));
            assertTrue("Preset count must be >= -1", count >= -1);
        }
    }

    @Test
    public void gusToneMap_survivesCyclicIncludesAndMalformedCfgLines() throws Exception {
        File dir = tmp.newFolder("cfg-fuzz");
        File cfgA = new File(dir, "a.cfg");
        File cfgB = new File(dir, "b.cfg");
        Files.write(cfgA.toPath(), (
                "dir .\n"
                + "source b.cfg\n"
                + "bank 0\n"
                + "0 %font \"missing.sf2\" 0 0 amp=999999 pan=-99999\n"
                + "1 %font \"unterminated\n"
                + "drumset -5\n"
                + "99999999999999999999 %font a.sf2 128 0\n"
                + "soundfont \"\"\n"
                + "#sdx default nuance=9999 stage=-50\n"
        ).getBytes(StandardCharsets.UTF_8));
        Files.write(cfgB.toPath(), (
                "source a.cfg\n"
                + "source a.cfg\n"
                + "bank 128\n"
                + "0 plain.pat amp=abc pan=left note=999\n"
        ).getBytes(StandardCharsets.UTF_8));

        GusToneMap map = GusToneMap.parse(cfgA);
        assertNotNull(map);

        // Random binary/text noise written as .cfg
        Random rng = new Random(0xC0F6_F00DL);
        for (int i = 0; i < 60; i++) {
            File f = new File(dir, "fuzz_" + i + ".cfg");
            byte[] bytes = new byte[rng.nextInt(1024)];
            rng.nextBytes(bytes);
            Files.write(f.toPath(), bytes);
            assertNotNull(GusToneMap.parse(f));
        }
    }

    @Test
    public void songPresetCodec_rejectsMalformedPlainAndGzipStreamsSafely() {
        Random rng = new Random(0x9AE5_E700L);
        for (int i = 0; i < 100; i++) {
            int len = rng.nextInt(256);
            byte[] data = new byte[len];
            rng.nextBytes(data);
            if (i % 3 == 0 && len >= 2) {
                // Force GZIP magic with corrupt body
                data[0] = 0x1f;
                data[1] = (byte) 0x8b;
            }
            try {
                SongPresetCodec.parseAndValidate(new ByteArrayInputStream(data), 32);
            } catch (IOException expected) {
                // IOException is acceptable for corrupt GZIP/stream; RuntimeException is not.
            }
        }
    }

    @Test
    public void fileNameSanitizers_preventPathTraversalAndByteOverflow() {
        String[] hostile = {
                "", ".", "..", "../../etc/passwd", "a\\b\\c.mid", "nul\0byte.mid",
                "🎵".repeat(100) + ".mid", "日本語の非常に長いファイル名".repeat(15) + ".midi"
        };
        for (String name : hostile) {
            String safe = MusicDocument.sanitizeStagedFileName(name);
            assertFalse("Must not be empty", safe.isEmpty());
            assertFalse("Must not contain slash: " + safe, safe.contains("/"));
            assertFalse("Must not contain backslash: " + safe, safe.contains("\\"));
            assertFalse("Must not contain NUL: " + safe, safe.contains("\0"));
            assertFalse("Must not be dot segment", ".".equals(safe) || "..".equals(safe));
            assertTrue("UTF-8 bytes must stay within Linux NAME_MAX bound (<=240)",
                    safe.getBytes(StandardCharsets.UTF_8).length <= 240);
        }

        List<String> batch = new ArrayList<>();
        for (int i = 0; i < 20; i++) batch.add("../dup.mid");
        List<String> planned = BatchExportPlan.wavNamesFor(batch, Collections.emptySet());
        assertEqualsUniqueSize(20, planned);
    }

    private static void assertEqualsUniqueSize(int expected, List<String> list) {
        assertTrue(list.size() == expected);
        assertTrue(new java.util.HashSet<>(list).size() == expected);
    }

    private static void writeBe16(ByteArrayOutputStream out, int v) {
        out.write((v >>> 8) & 0xFF);
        out.write(v & 0xFF);
    }

    private static void writeBe32(ByteArrayOutputStream out, int v) {
        out.write((v >>> 24) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write(v & 0xFF);
    }

    private static void writeLe32(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 24) & 0xFF);
    }
}
