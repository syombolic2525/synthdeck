package com.xperia64.timidityae.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.xperia64.timidityae.JNIHandler;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** Unit tests for Native MIDI / Native MediaPlayer / SoX routing and supported extensions. */
public class NativeMidiAndSettingsRoutingTest {

	private boolean prevNativeMidi;
	private boolean prevOnlyNative;
	private boolean prevNativeMedia;
	private boolean prevShowVideos;

	@Before
	public void setUp() {
		prevNativeMidi = SettingsStorage.nativeMidi;
		prevOnlyNative = SettingsStorage.onlyNative;
		prevNativeMedia = SettingsStorage.nativeMedia;
		prevShowVideos = SettingsStorage.showVideos;
		SettingsStorage.nativeMidi = false;
		SettingsStorage.onlyNative = false;
		SettingsStorage.nativeMedia = true;
		SettingsStorage.showVideos = true;
	}

	@After
	public void tearDown() {
		SettingsStorage.nativeMidi = prevNativeMidi;
		SettingsStorage.onlyNative = prevOnlyNative;
		SettingsStorage.nativeMedia = prevNativeMedia;
		SettingsStorage.showVideos = prevShowVideos;
	}

	@Test
	public void nativeMidiRoutesMidiFilesToMediaPlayerAndKeepsTrackersOnTimidity() {
		SettingsStorage.nativeMidi = false;
		assertEquals(JNIHandler.MediaFormat.FMT_TIMIDITY, Globals.determineFormat("/music/song.mid"));
		assertEquals(JNIHandler.MediaFormat.FMT_TIMIDITY, Globals.determineFormat("/music/song.midi"));
		assertEquals(JNIHandler.MediaFormat.FMT_TIMIDITY, Globals.determineFormat("/music/song.kar"));
		assertEquals(JNIHandler.MediaFormat.FMT_TIMIDITY, Globals.determineFormat("/music/track.xm"));

		SettingsStorage.nativeMidi = true;
		assertEquals(JNIHandler.MediaFormat.FMT_MEDIAPLAYER, Globals.determineFormat("/music/song.mid"));
		assertEquals(JNIHandler.MediaFormat.FMT_MEDIAPLAYER, Globals.determineFormat("/music/song.MIDI"));
		assertEquals(JNIHandler.MediaFormat.FMT_MEDIAPLAYER, Globals.determineFormat("/music/song.smf"));
		assertEquals(JNIHandler.MediaFormat.FMT_MEDIAPLAYER, Globals.determineFormat("/music/song.kar"));
		// Android MediaPlayer cannot play tracker modules; keep them on TiMidity++ unless onlyNative.
		assertEquals(JNIHandler.MediaFormat.FMT_TIMIDITY, Globals.determineFormat("/music/track.mod"));
		assertEquals(JNIHandler.MediaFormat.FMT_TIMIDITY, Globals.determineFormat("/music/track.xm"));
		assertTrue(Globals.isTimidityRenderable("/music/song.mid"));
	}

	@Test
	public void onlyNativeDisablesTimidityEvenForTrackersAndKeepsMidiExtensionSupported() {
		SettingsStorage.onlyNative = true;
		SettingsStorage.nativeMidi = true;
		assertEquals(JNIHandler.MediaFormat.FMT_MEDIAPLAYER, Globals.determineFormat("/music/song.mid"));
		assertEquals(JNIHandler.MediaFormat.FMT_MEDIAPLAYER, Globals.determineFormat("/music/song.midi"));
		assertEquals(JNIHandler.MediaFormat.FMT_MEDIAPLAYER, Globals.determineFormat("/music/track.mod"));
		assertTrue(Globals.hasSupportedExtension("/music/song.midi"));
		assertTrue(Globals.hasSupportedExtension("/music/song.mid"));
		assertFalse(Globals.hasSupportedExtension("/music/track.mod"));
	}

	@Test
	public void nativeMediaSwitchControlsSoxRoutingAndExtensions() {
		SettingsStorage.nativeMedia = true;
		assertEquals(JNIHandler.MediaFormat.FMT_MEDIAPLAYER, Globals.determineFormat("/music/track.mp3"));
		assertEquals(JNIHandler.MediaFormat.FMT_MEDIAPLAYER, Globals.determineFormat("/music/track.flac"));
		assertFalse(Globals.hasSupportedExtension("/music/track.wv"));

		SettingsStorage.nativeMedia = false;
		assertEquals(JNIHandler.MediaFormat.FMT_SOX, Globals.determineFormat("/music/track.mp3"));
		assertEquals(JNIHandler.MediaFormat.FMT_SOX, Globals.determineFormat("/music/track.flac"));
		assertEquals(JNIHandler.MediaFormat.FMT_SOX, Globals.determineFormat("/music/track.wv"));
		assertTrue(Globals.hasSupportedExtension("/music/track.wv"));
	}

	@Test
	public void showVideosToggleControlsVideoExtensions() {
		SettingsStorage.nativeMedia = true;
		SettingsStorage.showVideos = true;
		assertTrue(Globals.hasSupportedExtension("/music/clip.mp4"));
		assertTrue(Globals.hasSupportedExtension("/music/clip.3gp"));

		SettingsStorage.showVideos = false;
		assertFalse(Globals.hasSupportedExtension("/music/clip.mp4"));
		assertFalse(Globals.hasSupportedExtension("/music/clip.3gp"));
	}
}
