/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui.fragments;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.fragment.app.Fragment;

import com.google.android.material.color.MaterialColors;
import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.util.Constants;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 32 channel MIDI mixer.
 *
 * <p>Every row shows the channel, its current program (or drum kit), the bank
 * the program came from, the channel volume and a live "is this channel
 * sounding" indicator. M and S toggle mute and solo, which are implemented
 * with the engine's channel bitmask so ringing notes stop immediately.</p>
 *
 * <p>The 3.0.5 screen only offered a text list; the drum channels additionally
 * opened a spinner filled with drum <em>notes</em> instead of kits, so picking
 * an entry changed the kit to an unrelated number (audit G7).</p>
 */
public class TrackFragment extends Fragment {

	private static final String[] EMPTY = new String[0];

	private MixerAdapter adapter;
	private ListView trackList;
	private AlertDialog ddd;

	private String[] instNames = EMPTY;
	private String[] kitNames = EMPTY;

	private final int[] voices = new int[64];
	private final boolean[] active = new boolean[64];
	private int lastSignature = Integer.MIN_VALUE;

	@Override
	public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
		return inflater.inflate(R.layout.track_fragment, container, false);
	}

	@Override
	public void onViewCreated(View view, Bundle savedInstanceState) {
		instNames = getResources().getStringArray(R.array.midi_instruments);
		kitNames = getResources().getStringArray(R.array.midi_drum_kits);

		trackList = view.findViewById(R.id.trackList);
		adapter = new MixerAdapter();
		trackList.setAdapter(adapter);
		trackList.setOnItemClickListener(new AdapterView.OnItemClickListener() {
			@Override
			public void onItemClick(AdapterView<?> parent, View v, int position, long id) {
				showChannelDialog(position);
			}
		});
		view.findViewById(R.id.trackUnmuteAll).setOnClickListener(new View.OnClickListener() {
			@Override
			public void onClick(View v) {
				JNIHandler.clearChannelMutes();
				adapter.notifyDataSetChanged();
			}
		});
		reset();
	}

	@Override
	public void onDestroyView() {
		if (ddd != null && ddd.isShowing()) {
			ddd.dismiss();
		}
		ddd = null;
		trackList = null;
		super.onDestroyView();
	}

	public void reset() {
		if (ddd != null && ddd.isShowing()) {
			ddd.dismiss();
			ddd = null;
		}
		lastSignature = Integer.MIN_VALUE;
		if (adapter != null) {
			adapter.notifyDataSetChanged();
		}
	}

	/**
	 * Called from the player's seek updater. Cheap unless something actually
	 * changed: the row text only depends on programs/volumes/banks and on the
	 * set of channels that are currently sounding.
	 */
	public void updateList() {
		if (adapter == null || trackList == null || !isAdded()) return;
		if (JNIHandler.mediaBackendFormat != JNIHandler.MediaFormat.FMT_TIMIDITY) return;

		try {
			JNIHandler.fetchChannelActivity(voices);
		} catch (Throwable ignored) {
			java.util.Arrays.fill(voices, 0);
		}
		for (int i = 0; i < active.length; i++) {
			active[i] = voices[i] > 0;
		}

		int sig = 1;
		for (int i = 0; i < channelCount(); i++) {
			sig = sig * 31 + valueAt(JNIHandler.programs, i);
			sig = sig * 31 + valueAt(JNIHandler.volumes, i);
			sig = sig * 31 + valueAt(JNIHandler.banks, i);
			sig = sig * 31 + (isDrum(i) ? 1 : 0);
			sig = sig * 31 + (JNIHandler.isChannelMuted(i) ? 1 : 0);
		}
		if (sig != lastSignature) {
			lastSignature = sig;
			adapter.notifyDataSetChanged();
		} else {
			/* Redrawing the rows is enough for the activity dots. A
			 * notifyDataSetChanged() several times a second would reset the
			 * list's touch mode and swallow every tap on a row. */
			refreshIndicators();
		}
	}

	private static int channelCount() { return JNIHandler.isUsingFluidSynth() ? 16 : Math.min(64, JNIHandler.MAX_CHANNELS); }

	private static int valueAt(ArrayList<Integer> list, int index) {
		synchronized (JNIHandler.channelStateLock) {
			return index >= 0 && index < list.size() ? list.get(index) : 0;
		}
	}

	private boolean isDrum(int ch) {
		synchronized (JNIHandler.channelStateLock) {
			return ch >= 0 && ch < JNIHandler.drums.size() && JNIHandler.drums.get(ch);
		}
	}

	private int programOf(int ch) {
		return valueAt(JNIHandler.programs, ch);
	}

	private int volumeOf(int ch) {
		return valueAt(JNIHandler.volumes, ch);
	}

	private int bankOf(int ch) {
		return valueAt(JNIHandler.banks, ch);
	}

	private String programLabel(int ch) {
		int prog = programOf(ch);
		if (isDrum(ch)) {
			if (prog >= 0 && prog < kitNames.length) {
				return kitNames[prog];
			}
			return getString(R.string.trk_kit, prog);
		}
		if (prog >= 0 && prog < instNames.length) {
			return instNames[prog];
		}
		return Integer.toString(prog);
	}

	private String secondLine(int position) {
		StringBuilder second = new StringBuilder(getString(R.string.trk_bank, bankOf(position)));
		if (isDrum(position)) {
			second.insert(0, getString(R.string.trk_ch_drum) + " · ");
		}
		if (position < voices.length && voices[position] > 0) {
			second.append(" · ").append(getString(R.string.trk_voices, voices[position]));
		}
		return second.toString();
	}

	/**
	 * Updates just the activity dot and the voice counter of the rows that are
	 * on screen. Deliberately avoids notifyDataSetChanged(): while a song is
	 * playing the set of sounding channels changes constantly, and a relayout
	 * at that rate cancels the pressed state of every tap on the list.
	 */
	private void refreshIndicators() {
		if (trackList == null) return;
		int first = trackList.getFirstVisiblePosition();
		for (int i = 0; i < trackList.getChildCount(); i++) {
			View child = trackList.getChildAt(i);
			Object tag = child.getTag();
			if (!(tag instanceof ViewHolder)) continue;
			ViewHolder holder = (ViewHolder) tag;
			int position = first + i;
			if (position < 0 || position >= active.length) continue;
			float want = active[position] ? 1f : 0.12f;
			if (holder.dot.getAlpha() != want) {
				holder.dot.setAlpha(want);
			}
			String line = secondLine(position);
			if (!line.contentEquals(holder.bank.getText())) {
				holder.bank.setText(line);
			}
		}
	}

	private static boolean isChannelSoloed(int ch) {
		if (JNIHandler.isChannelMuted(ch)) return false;
		boolean anyOtherMuted = false;
		for (int i = 0; i < channelCount(); i++) {
			if (i == ch) continue;
			if (!JNIHandler.isChannelMuted(i)) return false;
			anyOtherMuted = true;
		}
		return anyOtherMuted;
	}

	private void showChannelDialog(final int ch) {
		if (getActivity() == null || !isAdded()) return;
		if (ddd != null && ddd.isShowing()) {
			ddd.dismiss();
			ddd = null;
		}
		final boolean drum = isDrum(ch);
		AlertDialog.Builder b = new AlertDialog.Builder(getActivity());
		View v = getActivity().getLayoutInflater().inflate(R.layout.track_dialog, null);
		TextView label = v.findViewById(R.id.instTxt);
		if (label != null) {
			label.setText(drum ? R.string.trk_dkit : R.string.trk_inst);
		}

		final Spinner instSpin = v.findViewById(R.id.instSpin);
		final boolean canPick = isOverride(JNIHandler.custInst, ch);
		instSpin.setEnabled(canPick);
		List<String> items = new ArrayList<>();
		if (drum) {
			Collections.addAll(items, kitNames);
		} else {
			Collections.addAll(items, instNames);
		}
		android.widget.ArrayAdapter<String> dataAdapter = new android.widget.ArrayAdapter<>(
				getActivity(), android.R.layout.simple_spinner_item, items);
		dataAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
		instSpin.setAdapter(dataAdapter);
		int prog = programOf(ch);
		if (prog >= 0 && prog < items.size()) {
			instSpin.setSelection(prog);
		}

		final EditText txtVol = v.findViewById(R.id.txtVol);
		final SeekBar volSeek = v.findViewById(R.id.volSeek);
		final boolean canVol = isOverride(JNIHandler.custVol, ch);
		final int startVol = volumeOf(ch);
		txtVol.setText(getString(R.string.number_format, startVol));
		txtVol.setEnabled(canVol);
		volSeek.setEnabled(canVol);
		volSeek.setMax(127);
		volSeek.setProgress(Math.max(0, Math.min(127, startVol)));

		final boolean[] ignore = new boolean[1];
		volSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
			@Override
			public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
				if (fromUser && !ignore[0]) {
					ignore[0] = true;
					txtVol.setText(getString(R.string.number_format, progress));
					ignore[0] = false;
				}
			}

			@Override
			public void onStartTrackingTouch(SeekBar seekBar) {
			}

			@Override
			public void onStopTrackingTouch(SeekBar seekBar) {
			}
		});
		txtVol.addTextChangedListener(new TextWatcher() {
			@Override
			public void beforeTextChanged(CharSequence s, int start, int count, int after) {
			}

			@Override
			public void onTextChanged(CharSequence s, int start, int before, int count) {
			}

			@Override
			public void afterTextChanged(Editable s) {
				if (ignore[0]) return;
				int value;
				try {
					value = Integer.parseInt(s.toString());
				} catch (NumberFormatException e) {
					return;
				}
				if (value > 127) value = 127;
				if (value < 0) value = 0;
				ignore[0] = true;
				volSeek.setProgress(value);
				ignore[0] = false;
			}
		});

		final CheckBox inst = v.findViewById(R.id.defInstr);
		inst.setChecked(!canPick);
		inst.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
			@Override
			public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
				instSpin.setEnabled(!isChecked);
			}
		});

		final CheckBox vol = v.findViewById(R.id.defVol);
		vol.setChecked(!canVol);
		vol.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
			@Override
			public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
				volSeek.setEnabled(!isChecked);
				txtVol.setEnabled(!isChecked);
			}
		});

		b.setView(v);
		b.setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
			@Override
			public void onClick(DialogInterface dialog, int which) {
				boolean customInst = !inst.isChecked();
				boolean customVol = !vol.isChecked();
				synchronized (JNIHandler.channelStateLock) {
					ensureSize(JNIHandler.custInst, ch + 1, false);
					ensureSize(JNIHandler.custVol, ch + 1, false);
					JNIHandler.custInst.set(ch, customInst);
					JNIHandler.custVol.set(ch, customVol);
				}
				int selectedProg = instSpin.getSelectedItemPosition();
				if (selectedProg < 0) selectedProg = programOf(ch);
				JNIHandler.setChannelVolumeTimidity(ch | (customVol ? Constants.jni_tim_holdmask : Constants.jni_tim_unholdmask), volSeek.getProgress());
				JNIHandler.setChannelTimidity(ch | (customInst ? Constants.jni_tim_holdmask : Constants.jni_tim_unholdmask), selectedProg);
				if (JNIHandler.state == JNIHandler.PlaybackState.STATE_PLAYING) {
					JNIHandler.seekTo(JNIHandler.currTime);
				}
				if (adapter != null) adapter.notifyDataSetChanged();
			}
		});
		b.setNegativeButton(android.R.string.cancel, null);
		b.setTitle(getString(R.string.trk_form2, ch + 1));
		ddd = b.create();
		ddd.show();
	}

	private static boolean isOverride(ArrayList<Boolean> list, int ch) {
		synchronized (JNIHandler.channelStateLock) {
			return ch >= 0 && ch < list.size() && list.get(ch);
		}
	}

	private static void ensureSize(ArrayList<Boolean> list, int size, boolean value) {
		while (list.size() < size) {
			list.add(value);
		}
	}

	private final class MixerAdapter extends BaseAdapter {

		private final LayoutInflater inflater = LayoutInflater.from(getActivity());
		private final int activeColor = MaterialColors.getColor(
				requireContext(), com.google.android.material.R.attr.colorPrimary, 0);

		@Override
		public int getCount() {
			return channelCount();
		}

		@Override
		public Object getItem(int position) {
			return position;
		}

		@Override
		public long getItemId(int position) {
			return position;
		}

		@Override
		public View getView(final int position, View convertView, ViewGroup parent) {
			ViewHolder holder;
			if (convertView == null) {
				convertView = inflater.inflate(R.layout.track_row, parent, false);
				holder = new ViewHolder();
				holder.dot = convertView.findViewById(R.id.actDot);
				androidx.core.view.ViewCompat.setBackgroundTintList(holder.dot, android.content.res.ColorStateList.valueOf(activeColor));
				holder.ch = convertView.findViewById(R.id.chText);
				holder.prog = convertView.findViewById(R.id.progText);
				holder.bank = convertView.findViewById(R.id.bankText);
				holder.vol = convertView.findViewById(R.id.volText);
				holder.mute = convertView.findViewById(R.id.muteBtn);
				holder.solo = convertView.findViewById(R.id.soloBtn);
				convertView.setTag(holder);
			} else {
				holder = (ViewHolder) convertView.getTag();
			}

			holder.ch.setText(getString(R.string.trk_ch, position + 1));
			holder.prog.setText(programLabel(position));
			holder.bank.setText(secondLine(position));
			holder.vol.setText(getString(R.string.number_format, volumeOf(position)));
			holder.dot.setAlpha(position < active.length && active[position] ? 1f : 0.14f);

			boolean muted = JNIHandler.isChannelMuted(position);
			boolean soloed = isChannelSoloed(position);
			convertView.setOnClickListener(new View.OnClickListener() {
				@Override
				public void onClick(View v) {
					showChannelDialog(position);
				}
			});
			holder.mute.setActivated(muted);
			holder.mute.setOnClickListener(new View.OnClickListener() {
				@Override
				public void onClick(View v) {
					JNIHandler.setChannelMuted(position, !JNIHandler.isChannelMuted(position));
					notifyDataSetChanged();
				}
			});
			holder.solo.setActivated(soloed);
			holder.solo.setOnClickListener(new View.OnClickListener() {
				@Override
				public void onClick(View v) {
					if (isChannelSoloed(position)) {
						JNIHandler.clearChannelMutes();
					} else {
						for (int i = 0; i < channelCount(); i++) {
							JNIHandler.setChannelMuted(i, i != position);
						}
					}
					notifyDataSetChanged();
				}
			});
			return convertView;
		}
	}

	private static final class ViewHolder {
		View dot;
		TextView ch;
		TextView prog;
		TextView bank;
		TextView vol;
		TextView mute;
		TextView solo;
	}
}
