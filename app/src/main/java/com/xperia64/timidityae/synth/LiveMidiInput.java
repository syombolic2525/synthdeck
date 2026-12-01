/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.synth;

import android.content.Context;
import android.media.midi.MidiDeviceInfo;
import android.media.midi.MidiDevice;
import android.media.midi.MidiInputPort;
import android.media.midi.MidiManager;
import android.media.midi.MidiReceiver;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;

/**
 * One live MIDI input stream (5B-1): a class-compliant USB keyboard or a BLE
 * MIDI controller feeding the active synthesis engine.
 *
 * <p>The framework delivers raw bytes on a binder thread, so the stream is fed
 * through {@link MidiEventParser} (running status, sysex, realtime) before any
 * engine call. Only one device is open at a time: a second controller would
 * fight the first for the same 16 channels, and this app has no routing UI.</p>
 *
 * <p>Playback does not need to be running. FluidSynth keeps its synth alive
 * between songs, so notes played while the transport is stopped still sound;
 * that is the expected behaviour of a live keyboard.</p>
 */
public final class LiveMidiInput {

	public interface Listener {
		void onChannelMessage(int status, int data1, int data2);
	}

	/** Tells the caller whether the framework actually opened the port. */
	public interface OpenCallback {
		void onOpened(LiveMidiInput input, boolean ok);
	}

	private static final String TAG = "LiveMidi";
	private static LiveMidiInput current;

	private final HandlerThread thread;
	private final String deviceName;
	private volatile MidiDevice device;
	private volatile MidiInputPort port;
	private volatile boolean closed;

	private LiveMidiInput(HandlerThread thread, String deviceName) {
		this.thread = thread;
		this.deviceName = deviceName;
	}

	public String deviceName() {
		return deviceName;
	}

	public static LiveMidiInput current() {
		return current;
	}

	/** @return every MIDI device the framework reports, USB and Bluetooth. */
	public static List<MidiDeviceInfo> devices(Context context) {
		List<MidiDeviceInfo> out = new ArrayList<>();
		MidiManager manager = (MidiManager) context.getSystemService(Context.MIDI_SERVICE);
		if (manager == null) return out;
		try {
			MidiDeviceInfo[] found = manager.getDevices();
			if (found != null) {
				for (MidiDeviceInfo info : found) out.add(info);
			}
		} catch (SecurityException e) {
			// Bluetooth MIDI needs BLUETOOTH_CONNECT on 12+; the caller turns
			// this into a permission prompt instead of an empty list message.
			Log.w(TAG, "MIDI device scan denied", e);
			throw e;
		}
		return out;
	}

	/** True when Bluetooth MIDI may be scanned on this OS version/permission. */
	public static boolean canScanBluetooth(Context context) {
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true;
		return context.checkSelfPermission("android.permission.BLUETOOTH_CONNECT")
				== android.content.pm.PackageManager.PERMISSION_GRANTED;
	}

	/** Human name plus transport, for the device picker. */
	public static String describe(MidiDeviceInfo info) {
		if (info == null) return "?";
		String name = null;
		if (info.getProperties() != null) {
			name = info.getProperties().getString(MidiDeviceInfo.PROPERTY_NAME);
		}
		if (name == null || name.isEmpty()) {
			name = info.getProperties() == null ? null
					: info.getProperties().getString(MidiDeviceInfo.PROPERTY_MANUFACTURER);
		}
		if (name == null || name.isEmpty()) name = "MIDI #" + info.getId();
		String transport;
		switch (info.getType()) {
			case MidiDeviceInfo.TYPE_USB:
				transport = "USB";
				break;
			case MidiDeviceInfo.TYPE_BLUETOOTH:
				transport = "Bluetooth";
				break;
			default:
				transport = "MIDI";
				break;
		}
		return name + " (" + transport + ")";
	}

	/**
	 * Opens the first input port of {@code info}. Any previously opened stream
	 * is closed first, so this doubles as the device switch.
	 *
	 * @return the stream, or null when the device has no input port or the
	 * framework refused to open it.
	 */
	public static LiveMidiInput open(Context context, MidiDeviceInfo info, final Listener listener,
									 final OpenCallback callback) {
		closeCurrent();
		if (info == null) return null;
		MidiManager manager = (MidiManager) context.getSystemService(Context.MIDI_SERVICE);
		if (manager == null) return null;
		MidiDeviceInfo.PortInfo input = null;
		for (MidiDeviceInfo.PortInfo p : info.getPorts()) {
			if (p.getType() == MidiDeviceInfo.PortInfo.TYPE_INPUT) {
				input = p;
				break;
			}
		}
		if (input == null) {
			Log.w(TAG, "no input port on " + describe(info));
			return null;
		}
		final int portNumber = input.getPortNumber();
		HandlerThread thread = new HandlerThread("live-midi");
		thread.start();
		final MidiEventParser parser = new MidiEventParser(new MidiEventParser.Sink() {
			@Override
			public void onChannelMessage(int status, int data1, int data2) {
				if (listener != null) listener.onChannelMessage(status, data1, data2);
			}
		});
		MidiReceiver receiver = new MidiReceiver() {
			@Override
			public void onSend(byte[] data, int offset, int count, long timestamp) {
				parser.feed(data, offset, count);
			}
		};
		final LiveMidiInput stream = new LiveMidiInput(thread, describe(info));
		Handler handler = new Handler(thread.getLooper());
		try {
			manager.openDevice(info, new MidiManager.OnDeviceOpenedListener() {
				@Override
				public void onDeviceOpened(MidiDevice opened) {
					if (opened == null) {
						Log.w(TAG, "framework refused " + stream.deviceName);
						if (callback != null) callback.onOpened(stream, false);
						return;
					}
					MidiInputPort openedPort;
					try {
						openedPort = opened.openInputPort(portNumber);
					} catch (Throwable t) {
						Log.w(TAG, "cannot open port on " + stream.deviceName, t);
						openedPort = null;
					}
					if (openedPort == null) {
						try {
							opened.close();
						} catch (Exception ignored) {
						}
						if (callback != null) callback.onOpened(stream, false);
						return;
					}
					try {
						openedPort.flush();
					} catch (Exception ignored) {
					}
					stream.device = opened;
					stream.port = openedPort;
					Log.i(TAG, "listening on " + stream.deviceName);
					if (callback != null) callback.onOpened(stream, true);
				}
			}, handler);
		} catch (Throwable t) {
			Log.w(TAG, "cannot open " + describe(info), t);
			thread.quitSafely();
			return null;
		}
		current = stream;
		return stream;
	}

	public static void closeCurrent() {
		LiveMidiInput old = current;
		current = null;
		if (old != null) old.close();
	}

	public void close() {
		if (closed) return;
		closed = true;
		try {
			MidiInputPort p = port;
			if (p != null) p.close();
		} catch (Exception e) {
			Log.w(TAG, "port close failed", e);
		}
		try {
			MidiDevice d = device;
			if (d != null) d.close();
		} catch (Exception e) {
			Log.w(TAG, "device close failed", e);
		}
		thread.quitSafely();
	}
}
