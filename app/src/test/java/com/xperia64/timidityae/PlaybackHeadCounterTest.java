package com.xperia64.timidityae;

import static org.junit.Assert.assertEquals;
import org.junit.Test;

public class PlaybackHeadCounterTest {
    @Test public void tracksUnsignedWrapsAcrossSignedBoundary() {
        PlaybackHeadCounter head = new PlaybackHeadCounter();
        assertEquals(0x80000001L, head.update(0x80000001));
        assertEquals(0xfffffffeL, head.update(-2));
        assertEquals(0x100000005L, head.update(5));
        assertEquals(0x100000005L, head.last());
        head.reset();
        assertEquals(0L, head.last());
    }
    @Test public void shortBackwardJumpStartsNewCounter() {
        PlaybackHeadCounter head = new PlaybackHeadCounter();
        head.update(9000);
        assertEquals(3L, head.update(3));
        assertEquals(72L, head.update(72));
    }
}
