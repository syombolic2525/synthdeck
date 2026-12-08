package com.xperia64.timidityae;

import android.content.Context;
import android.content.ContextWrapper;

import com.xperia64.timidityae.gui.dialogs.QuickSoundfontPickerDialog;
import com.xperia64.timidityae.synth.SynthesisEngine;
import com.xperia64.timidityae.util.SongMixPresetStore;
import com.xperia64.timidityae.util.SongMixPresetStore.ApplyReport;
import com.xperia64.timidityae.util.SongMixPresetStore.ChannelOverride;
import com.xperia64.timidityae.util.SongMixPresetStore.ExternalInstrumentSpec;
import com.xperia64.timidityae.util.SongMixPresetStore.InstrumentMode;
import com.xperia64.timidityae.util.SongMixPresetStore.SongMixPreset;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class NeonRecheckRegressionTest {

	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	private Context tempContext() {
		return new ContextWrapper(null) {
			@Override
			public Context getApplicationContext() {
				return this;
			}

			@Override
			public File getFilesDir() {
				return folder.getRoot();
			}
		};
	}

	@Test
	public void fluidGateSignalsServiceWhenAPresetIsWaiting() {
		JNIHandler.PlaybackState oldState = JNIHandler.state;
		SongMixPreset oldMix = JNIHandler.startupMixPreset;
		boolean oldGate = JNIHandler.shouldPlayNow;
		boolean oldSignal = JNIHandler.startupPresetReady;
		try {
			JNIHandler.state = JNIHandler.PlaybackState.STATE_PLAYING;
			ChannelOverride ch = new ChannelOverride(0, InstrumentMode.NONE, -1, null, 74);
			JNIHandler.startupMixPreset = new SongMixPreset(1, "qa", "QA", 0, Collections.singletonMap(0, ch));
			JNIHandler.shouldPlayNow = false;
			JNIHandler.startupPresetReady = false;
			assertFalse("FluidSynth waits for the preset", JNIHandler.isReadyToRenderSong());
			assertTrue("parked renderer must acknowledge it is ready for preset application", JNIHandler.startupPresetReady);
		} finally {
			JNIHandler.state = oldState;
			JNIHandler.startupMixPreset = oldMix;
			JNIHandler.shouldPlayNow = oldGate;
			JNIHandler.startupPresetReady = oldSignal;
		}
	}

	@Test
	public void selectingSecondFileAcrossSchemesPreservesBoth() {
		String path = "/storage/emulated/0/A/piano.sf2";
		String uri = "content://media-documents/files/B/piano.sf2";
		assertEquals(Arrays.asList("#" + path, uri),
				QuickSoundfontPickerDialog.buildSingleActiveList(Arrays.asList(path, "#" + uri), uri));
	}

	@Test
	public void externalInstrumentIsPreservedWhenOnlyVolumeRestores() throws Exception {
		Context c = tempContext();
		Field field = JNIHandler.class.getDeclaredField("fluidEngine");
		field.setAccessible(true);
		Object original = field.get(null);
		Object proxy = Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{SynthesisEngine.class}, (obj, m, args) -> {
			if (m.getReturnType() == boolean.class) return false;
			if (m.getReturnType() == int.class) return 0;
			return null;
		});
		field.set(null, proxy);
		try {
			JNIHandler.resetAllChannelOverrides();
			String path = folder.newFile("qa.mid").getPath();
			String key = SongMixPresetStore.resolveSongKey(c, path);
			String missing = new File(folder.getRoot(), "missing.sf2").getPath();
			ExternalInstrumentSpec ext = new ExternalInstrumentSpec(
					"external", missing, "", "", "", "", false, false, 0, 0, -1, 100, -1, -1, 0, "", 0, 0);
			ChannelOverride ch = new ChannelOverride(0, InstrumentMode.EXTERNAL_SF2, -1, ext, 77);
			SongMixPreset p = new SongMixPreset(1, key, "QA", 1, Collections.singletonMap(0, ch));
			assertTrue(SongMixPresetStore.save(c, p));
			ApplyReport report = SongMixPresetStore.applyToRuntime(c, p, () -> false);
			assertEquals("skipped instrument", 1, report.skippedExternalCount);
			assertTrue("applied volume", JNIHandler.isChannelVolOverridden(0));
			assertTrue("matchesRuntime tolerates skipped external inst with matching volume",
					SongMixPresetStore.matchesRuntime(p));
			JNIHandler.setChannelVolumeOverride(1, 80);
			CountDownLatch done = new CountDownLatch(1);
			AtomicBoolean saveOk = new AtomicBoolean(false);
			SongMixPresetStore.saveCurrentRuntimeAsync(c, path, null, (SongMixPresetStore.SaveCallback) (ok, s) -> {
				saveOk.set(ok);
				done.countDown();
			});
			assertTrue(done.await(5, TimeUnit.SECONDS));
			assertTrue(saveOk.get());
			SongMixPreset reloaded = SongMixPresetStore.load(c, path);
			assertNotNull(reloaded);
			assertEquals("saved channel instrument after editing another channel",
					InstrumentMode.EXTERNAL_SF2, reloaded.getChannel(0).instMode);
			assertEquals(77, reloaded.getChannel(0).volume);
			assertEquals(80, reloaded.getChannel(1).volume);
		} finally {
			JNIHandler.resetAllChannelOverrides();
			field.set(null, original);
		}
	}

	@Test
	public void sharedCacheTracksAsyncSaveAndDelete() throws Exception {
		Context c = tempContext();
		Field engine = JNIHandler.class.getDeclaredField("fluidEngine");
		engine.setAccessible(true);
		Object oldEngine = engine.get(null);
		Object sink = Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{SynthesisEngine.class}, (proxy, m, args) -> null);
		JNIHandler.MediaFormat format = JNIHandler.mediaBackendFormat;
		String oldPath = JNIHandler.currentSongPath;
		Method reset = JNIHandler.class.getDeclaredMethod("resetVars");
		reset.setAccessible(true);
		engine.set(null, sink);
		try {
			String a = folder.newFile("cacheA.mid").getPath();
			try (FileOutputStream fos = new FileOutputStream(a)) {
				fos.write(new byte[]{1, 2, 3});
			}
			JNIHandler.mediaBackendFormat = JNIHandler.MediaFormat.FMT_TIMIDITY;
			JNIHandler.currentSongPath = a;
			reset.invoke(null);
			JNIHandler.setChannelVolumeOverride(0, 82);

			CountDownLatch saveLatch = new CountDownLatch(1);
			AtomicBoolean saveOk = new AtomicBoolean(false);
			SongMixPresetStore.saveCurrentRuntimeAsync(c, a, "A", (SongMixPresetStore.SaveCallback) (ok, p) -> {
				saveOk.set(ok);
				saveLatch.countDown();
			});
			assertTrue(saveLatch.await(5, TimeUnit.SECONDS));
			assertTrue(saveOk.get());
			assertTrue(SongMixPresetStore.hasCachedState(a));
			assertNotNull(SongMixPresetStore.peekCachedPreset(a));
			assertTrue(SongMixPresetStore.matchesRuntime(SongMixPresetStore.peekCachedPreset(a)));

			CountDownLatch delLatch = new CountDownLatch(1);
			AtomicBoolean delOk = new AtomicBoolean(false);
			SongMixPresetStore.deleteAsync(c, a, (SongMixPresetStore.DeleteCallback) ok -> {
				delOk.set(ok);
				delLatch.countDown();
			});
			assertTrue(delLatch.await(5, TimeUnit.SECONDS));
			assertTrue(delOk.get());
			assertTrue(SongMixPresetStore.hasCachedState(a));
			assertNull(SongMixPresetStore.peekCachedPreset(a));
		} finally {
			JNIHandler.resetAllChannelOverrides();
			engine.set(null, oldEngine);
			JNIHandler.mediaBackendFormat = format;
			JNIHandler.currentSongPath = oldPath;
		}
	}

	@Test
	public void atomicReplacePreservesOriginalWhenSourceMissing() throws Exception {
		File dst = folder.newFile("orig.mix");
		try (FileOutputStream fos = new FileOutputStream(dst)) {
			fos.write("original-data".getBytes("UTF-8"));
		}
		File missingTmp = new File(folder.getRoot(), "does-not-exist.tmp");
		Method m = SongMixPresetStore.class.getDeclaredMethod("atomicReplace", File.class, File.class);
		m.setAccessible(true);
		boolean replaced = (Boolean) m.invoke(null, missingTmp, dst);
		assertFalse(replaced);
		assertTrue("original preset file must survive failed replace", dst.isFile());
		assertEquals("original-data".length(), dst.length());
	}

	@Test
	public void stopOnIdleAndErrorWithoutWorkerPreservesStateAndSkipsBackend() throws Exception {
		Field engineField = JNIHandler.class.getDeclaredField("fluidEngine");
		engineField.setAccessible(true);
		Field threadField = JNIHandler.class.getDeclaredField("playThread");
		threadField.setAccessible(true);
		Object oldEngine = engineField.get(null);
		Thread oldThread = (Thread) threadField.get(null);
		JNIHandler.PlaybackState oldState = JNIHandler.state;
		JNIHandler.MediaFormat oldFormat = JNIHandler.mediaBackendFormat;

		java.util.concurrent.atomic.AtomicInteger stopCalls = new java.util.concurrent.atomic.AtomicInteger();
		Object proxy = Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{SynthesisEngine.class}, (obj, m, args) -> {
			if ("stop".equals(m.getName())) {
				stopCalls.incrementAndGet();
			}
			if (m.getReturnType() == boolean.class) return false;
			if (m.getReturnType() == int.class) return 0;
			return null;
		});
		engineField.set(null, proxy);
		threadField.set(null, null);
		JNIHandler.mediaBackendFormat = JNIHandler.MediaFormat.FMT_TIMIDITY;
		try {
			JNIHandler.state = JNIHandler.PlaybackState.STATE_IDLE;
			JNIHandler.stop();
			JNIHandler.waitForStop();
			assertEquals(JNIHandler.PlaybackState.STATE_IDLE, JNIHandler.state);
			assertEquals(0, stopCalls.get());

			JNIHandler.state = JNIHandler.PlaybackState.STATE_ERROR;
			JNIHandler.stop();
			JNIHandler.waitForStop();
			assertEquals(JNIHandler.PlaybackState.STATE_ERROR, JNIHandler.state);
			assertEquals(0, stopCalls.get());

			JNIHandler.state = JNIHandler.PlaybackState.STATE_PLAYING;
			JNIHandler.stop();
			assertEquals(1, stopCalls.get());
			JNIHandler.waitForStop();
			assertEquals(JNIHandler.PlaybackState.STATE_IDLE, JNIHandler.state);
		} finally {
			JNIHandler.state = oldState;
			JNIHandler.mediaBackendFormat = oldFormat;
			engineField.set(null, oldEngine);
			threadField.set(null, oldThread);
		}
	}
}
