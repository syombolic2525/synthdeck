package com.xperia64.timidityae.util;

import org.junit.Test;
import java.util.Arrays;
import java.util.List;
import static org.junit.Assert.*;

public class RegisteredSoundfontTest {
    @Test public void legacyAndDisabledEntriesRemainInManagerOrder() {
        List<SoundfontCatalog.SourceItem> rows=SoundfontCatalog.configuredRows(Arrays.asList(
                "#/sdcard/TimidityAE/soundfont/old.cfg", "content://example/1", "#bank.sf3",
                "#bundled.dls", "  ", "#"), ref -> ref.startsWith("content:") ? "font.sf2" :
                        ref.substring(ref.lastIndexOf('/')+1));
        assertEquals(4,rows.size());
        assertTrue(rows.get(0).isCfg);
        assertFalse(rows.get(0).activeInConfig);
        assertEquals("/sdcard/TimidityAE/soundfont/old.cfg",rows.get(0).ref);
        assertTrue(rows.get(1).activeInConfig);
        assertTrue(rows.get(2).isSf3);
        assertEquals("bundled.dls",rows.get(3).displayName);
    }

    @Test public void identicalRefDeduplicatesButDifferentSourcesWithSameNameRemain() {
        List<SoundfontCatalog.SourceItem> rows=SoundfontCatalog.configuredRows(
                Arrays.asList("#content://example/A", "content://example/B", "content://example/A"), ref -> "gm.sf2");
        assertEquals(2,rows.size());
        assertTrue(rows.get(0).activeInConfig);
        assertEquals("content://example/B",rows.get(1).ref);
    }

    @Test public void ambiguousMovedFileIsNotGuessed() {
        SoundfontVault.Entry a = new SoundfontVault.Entry("content://1","A/gm.sf2","gm.sf2",42);
        SoundfontVault.Entry b = new SoundfontVault.Entry("content://2","B/gm.sf2","gm.sf2",43);
        assertNull(SoundfontVault.matchRegisteredFile("/old/gm.sf2",Arrays.asList(b,a)));
        assertSame(a,SoundfontVault.matchRegisteredFile("/old/A/gm.sf2",Arrays.asList(b,a)));
        assertSame(b,SoundfontVault.matchRegisteredFile("B/gm.sf2",Arrays.asList(a,b)));
        assertSame(a,SoundfontVault.matchRegisteredFile("/old/gm.SF2",Arrays.asList(a)));
        assertNull(SoundfontVault.matchRegisteredFile("missing.cfg",Arrays.asList(a,b)));
    }

    @Test public void configuredRowsUsesSizeResolverFallbackForContentUrisAndLegacyCfgs() {
        String contentCfg = "content://com.android.externalstorage.documents/tree/primary/document/S23_4fonts.cfg";
        String legacyCfg = "/nonexistent/legacy/timidity.cfg";
        List<SoundfontCatalog.SourceItem> rows = SoundfontCatalog.configuredRows(
                Arrays.asList("#" + contentCfg, legacyCfg, "content://example/unknown.cfg"),
                ref -> ref.substring(ref.lastIndexOf('/') + 1),
                ref -> contentCfg.equals(ref) ? 76L : (legacyCfg.equals(ref) ? 2048L : -1L));
        assertEquals(3, rows.size());
        assertTrue(rows.get(0).isCfg);
        assertEquals(76L, rows.get(0).sizeHint);
        assertTrue(rows.get(1).isCfg);
        assertEquals(2048L, rows.get(1).sizeHint);
        assertTrue(rows.get(2).isCfg);
        assertEquals(-1L, rows.get(2).sizeHint);
    }
}
