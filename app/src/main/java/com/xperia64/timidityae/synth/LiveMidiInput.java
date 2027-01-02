/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.synth;

import android.content.Context;
import android.media.midi.MidiDevice;
import android.media.midi.MidiDeviceInfo;
import android.media.midi.MidiManager;
import android.media.midi.MidiOutputPort;
import android.media.midi.MidiReceiver;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;

/**
 * One live MIDI input stream: receives MIDI from a USB keyboard or BLE MIDI
 * controller (which exposes a {@code TYPE_OUTPUT} port to send events into
 * Android) and feeds {@link MidiEventParser} -> active {@link SynthesisEngine}.
 */
public final class LiveMidiInput {

	public interface Listener {
		void onChannelMessage(int status, int data1, int data2);
	}

	public interface OpenCallback {
		void onOpened(LiveMidiInput input, boolean ok);
	}

	private static final String TAG = "LiveMidi";
	private static volatile LiveMidiInput current;

	private final HandlerThread thread;
	private final String deviceName;
	private final MidiReceiver receiver;
	private final MidiManager manager;
	private final int deviceId;
	private final java.util.concurrent.atomic.AtomicBoolean closedFlag;
	private volatile MidiDevice device;
	private volatile MidiOutputPort port;
	private volatile SynthesisEngine openedEngine;
	private volatile MidiManager.DeviceCallback deviceCallback;
	private volatile boolean closed;

	private LiveMidiInput(HandlerThread thread, String deviceName, MidiReceiver receiver,
						  MidiManager manager, int deviceId,
						  java.util.concurrent.atomic.AtomicBoolean closedFlag) {
		this.thread = thread;
		this.deviceName = deviceName;
		this.receiver = receiver;
		this.manager = manager;
		this.deviceId = deviceId;
		this.closedFlag = closedFlag;
	}

	public String deviceName() {
		return deviceName;
	}

	public static LiveMidiInput current() {
		return current;
	}

	public static List<MidiDeviceInfo> devices(Context context) {
		List<MidiDeviceInfo> out = new ArrayList<>();
		if (context == null) return out;
		MidiManager manager = (MidiManager) context.getSystemService(Context.MIDI_SERVICE);
		if (manager == null) return out;
		try {
			MidiDeviceInfo[] found = manager.getDevices();
			if (found != null) {
				boolean canBt = canScanBluetooth(context);
				for (MidiDeviceInfo info : found) {
					if (!canBt && info.getType() == MidiDeviceInfo.TYPE_BLUETOOTH) continue;
					if (findSourcePort(info) != null) out.add(info);
				}
			}
		} catch (SecurityException e) {
			Log.w(TAG, "MIDI device scan denied", e);
			throw e;
		}
		return out;
	}

	/** In Android's MIDI API, a controller sending notes to our app exposes TYPE_OUTPUT. */
	private static MidiDeviceInfo.PortInfo findSourcePort(MidiDeviceInfo info) {
		if (info == null) return null;
		MidiDeviceInfo.PortInfo[] ports = info.getPorts();
		if (ports == null) return null;
		for (MidiDeviceInfo.PortInfo p : ports) {
			if (p.getType() == MidiDeviceInfo.PortInfo.TYPE_OUTPUT) {
				return p;
			}
		}
		return null;
	}

	public static boolean canScanBluetooth(Context context) {
		if (context == null) return false;
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true;
		return context.checkSelfPermission("android.permission.BLUETOOTH_CONNECT")
				== android.content.pm.PackageManager.PERMISSION_GRANTED;
	}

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

	public static synchronized LiveMidiInput open(Context context, MidiDeviceInfo info, final Listener listener,
									 final OpenCallback callback) {
		closeCurrent();
		if (context == null || info == null) return null;
		final Context appCtx = context.getApplicationContext();
		MidiManager manager = (MidiManager) appCtx.getSystemService(Context.MIDI_SERVICE);
		if (manager == null) return null;
		MidiDeviceInfo.PortInfo output = findSourcePort(info);
		if (output == null) {
			Log.w(TAG, "no MIDI output (source) port on " + describe(info));
			return null;
		}
		final int portNumber = output.getPortNumber();
		HandlerThread thread = new HandlerThread("live-midi");
		thread.start();
		final MidiEventParser parser = new MidiEventParser(new MidiEventParser.Sink() {
			@Override
			public void onChannelMessage(int status, int data1, int data2) {
				if (listener != null) listener.onChannelMessage(status, data1, data2);
			}
		});
		final java.util.concurrent.atomic.AtomicBoolean closedFlag =
				new java.util.concurrent.atomic.AtomicBoolean(false);
		final MidiReceiver receiver = new MidiReceiver() {
			@Override
			public void onSend(byte[] data, int offset, int count, long timestamp) {
				if (closedFlag.get()) return;
				parser.feed(data, offset, count);
			}
		};
		final LiveMidiInput stream = new LiveMidiInput(
				thread, describe(info), receiver, manager, info.getId(), closedFlag);
		current = stream;
		Handler handler = new Handler(thread.getLooper());
		MidiManager.DeviceCallback devCb = new MidiManager.DeviceCallback() {
			@Override
			public void onDeviceRemoved(MidiDeviceInfo removed) {
				if (removed != null && removed.getId() == stream.deviceId) {
					Log.i(TAG, "MIDI device removed: " + stream.deviceName);
					stream.close();
				}
			}
		};
		stream.deviceCallback = devCb;
		try {
			manager.registerDeviceCallback(devCb, handler);
		} catch (Throwable t) {
			stream.deviceCallback = null;
			Log.w(TAG, "registerDeviceCallback failed", t);
		}
		try {
			manager.openDevice(info, new MidiManager.OnDeviceOpenedListener() {
				@Override
				public void onDeviceOpened(MidiDevice opened) {
					if (opened == null) {
						Log.w(TAG, "framework refused " + stream.deviceName);
						stream.close();
						if (callback != null) callback.onOpened(stream, false);
						return;
					}
					if (stream.closed) {
						try {
							opened.close();
						} catch (Exception ignored) {}
						return;
					}
					MidiOutputPort openedPort;
					try {
						openedPort = opened.openOutputPort(portNumber);
					} catch (Throwable t) {
						Log.w(TAG, "cannot open output port on " + stream.deviceName, t);
						openedPort = null;
					}
					if (openedPort == null) {
						try {
							opened.close();
						} catch (Exception ignored) {}
						stream.close();
						if (callback != null) callback.onOpened(stream, false);
						return;
					}
					SynthesisEngine active = EngineManager.active(appCtx);
					try {
						synchronized (stream) {
							if (stream.closed) {
								try { openedPort.close(); } catch (Exception ignored) {}
								try { opened.close(); } catch (Exception ignored) {}
								return;
							}
							stream.device = opened;
							stream.port = openedPort;
							openedPort.connect(receiver);
							if (active != null && active.supportsLiveMidi()) {
								stream.openedEngine = active;
								active.setLiveMidiActive(true);
							}
						}
					} catch (Throwable t) {
						Log.w(TAG, "failed to attach receiver on " + stream.deviceName, t);
						stream.close();
						if (callback != null) callback.onOpened(stream, false);
						return;
					}
					Log.i(TAG, "listening on " + stream.deviceName);
					if (callback != null) callback.onOpened(stream, true);
				}
			}, handler);
		} catch (Throwable t) {
			Log.w(TAG, "cannot open " + describe(info), t);
			stream.close();
			return null;
		}
		return stream;
	}

	public static synchronized void closeCurrent() {
		LiveMidiInput old = current;
		current = null;
		if (old != null) old.close();
	}

	public void close() {
		MidiOutputPort p;
		MidiDevice d;
		SynthesisEngine eng;
		MidiManager.DeviceCallback cb;
		synchronized (this) {
			if (closed) return;
			closed = true;
			closedFlag.set(true);
			p = port;
			port = null;
			d = device;
			device = null;
			eng = openedEngine;
			openedEngine = null;
			cb = deviceCallback;
			deviceCallback = null;
		}
		synchronized (LiveMidiInput.class) {
			if (current == this) current = null;
		}
		if (cb != null && manager != null) {
			try {
				manager.unregisterDeviceCallback(cb);
			} catch (Exception ignored) {}
		}
		if (p != null) {
			try {
				p.disconnect(receiver);
			} catch (Exception e) {
				Log.w(TAG, "port disconnect failed", e);
			}
			try {
				p.close();
			} catch (Exception e) {
				Log.w(TAG, "port close failed", e);
			}
		}
		try {
			if (d != null) d.close();
		} catch (Exception e) {
			Log.w(TAG, "device close failed", e);
		}
		boolean shouldDeactivate = false;
		if (eng != null && eng.supportsLiveMidi()) {
			synchronized (LiveMidiInput.class) {
				shouldDeactivate = (current == null);
			}
		}
		if (shouldDeactivate) {
			eng.setLiveMidiActive(false);
		}
		thread.quitSafely();
	}
}
