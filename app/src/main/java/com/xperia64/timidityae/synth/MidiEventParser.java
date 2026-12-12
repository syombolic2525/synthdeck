/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.synth;

/**
 * Running-status parser for the byte streams {@code MidiReceiver} delivers.
 *
 * <p>Android hands over raw MIDI bytes, not framed messages: a USB keyboard
 * may send one message per callback, a BLE stack may batch several, and the
 * stream may rely on running status (status byte omitted for repeated note
 * messages). The parser keeps the last status and the partially received data
 * bytes so both shapes produce the same events.</p>
 *
 * <p>System realtime bytes (0xF8..0xFF) may appear between any two bytes and
 * are skipped here: the synth clocks itself. Sysex and system common messages
 * are consumed so a stray 0xF0 cannot desynchronise the stream.</p>
 */
public final class MidiEventParser {

	/** Receives one complete channel message. */
	public interface Sink {
		void onChannelMessage(int status, int data1, int data2);
	}

	private final Sink sink;
	private int status;
	private int data1 = -1;
	private boolean inSysex;

	public MidiEventParser(Sink sink) {
		this.sink = sink;
	}

	public void feed(byte[] data, int offset, int count) {
		if (data == null || count <= 0 || offset < 0 || offset >= data.length) return;
		int end = offset + Math.min(count, data.length - offset);
		for (int i = offset; i < end; i++) {
			feedByte(data[i] & 0xFF);
		}
	}

	public void reset() {
		status = 0;
		data1 = -1;
		inSysex = false;
	}

	private void feedByte(int b) {
		if (b >= 0xF8) {
			// System realtime: allowed inside any message, never carries data.
			return;
		}
		if (inSysex) {
			if (b == 0xF7) {
				inSysex = false;
				return;
			}
			if (b < 0x80) {
				return;
			}
			// MIDI 1.0: any non-realtime status byte aborts an unterminated SysEx
			// and must be processed as the start of the new message.
			inSysex = false;
		}
		if (b >= 0xF0) {
			// System common or sysex start. They have no meaning for the synth
			// here, and keeping them as running status would misframe notes.
			if (b == 0xF0) inSysex = true;
			status = 0;
			data1 = -1;
			return;
		}
		if (b >= 0x80) {
			status = b;
			data1 = -1;
			return;
		}
		if (status == 0) return; // data before any status: cannot frame it
		if (data1 < 0) {
			data1 = b;
			if (needsOneDataByte(status)) {
				emit(status, data1, 0);
				data1 = -1;
			}
			return;
		}
		emit(status, data1, b);
		data1 = -1;
	}

	private void emit(int st, int d1, int d2) {
		if (sink != null) sink.onChannelMessage(st, d1, d2);
	}

	private static boolean needsOneDataByte(int st) {
		int type = st & 0xF0;
		return type == 0xC0 || type == 0xD0;
	}
}
