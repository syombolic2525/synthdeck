/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui.dialogs;

import android.annotation.SuppressLint;
import android.os.Handler;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.View.OnClickListener;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.AdapterView.OnItemSelectedListener;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.SeekBar;
import android.widget.SeekBar.OnSeekBarChangeListener;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.FragmentManager;
import androidx.media3.common.util.UnstableApi;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.TimidityActivity;
import com.xperia64.timidityae.synth.EngineManager;
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.DocumentFileUtils;
import com.xperia64.timidityae.util.Globals;
import com.xperia64.timidityae.util.SettingsStorage;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Controller for the live MIDI options dialog (tempo, pitch, resampling, DSP shortcuts,
 * and per-song CFG persistence), extracted from {@code PlayerFragment}.
 */
@UnstableApi
public final class MidiOptionsDialog {

	public interface Host {
		boolean isHostActive();
		boolean isStateSaved();
		FragmentManager getChildFragmentManager();
		TimidityActivity getHostActivity();
		Handler getUiHandler();
		void onSeekUpdate();
		void onRefreshChrome();
		void onDialogChanged(AlertDialog dialog);
	}

	private final Host host;
	private AlertDialog dialog;
	private AlertDialog cfgConfirmDialog;
	private TextView tempo;
	private TextView pitch;
	private SeekBar tempoSeek;
	private SeekBar pitchSeek;
	private boolean firstSelection;

	public MidiOptionsDialog(Host host) {
		this.host = host;
	}

	/**
	 * Real BPM for the MIDI options dialog. The engine reports
	 * playbackTempo == 0 until the song's first tempo event (audit G11).
	 */
	public static int displayBpm() {
		return displayBpm(JNIHandler.playbackPercentage);
	}

	/** BPM for an arbitrary playback percentage (slider preview). */
	public static int displayBpm(int percentage) {
		final double usPerQuarter = JNIHandler.playbackTempo > 0 ? JNIHandler.playbackTempo : 500000.0; // 120 BPM default
		return (int) (500000.0 / usPerQuarter * 120.0 * percentage / 100.0 + 0.5);
	}

	@SuppressLint("InflateParams")
	public void show() {
		final TimidityActivity activity = host.getHostActivity();
		if (activity == null || activity.isFinishing() || activity.isDestroyed() || !host.isHostActive()) return;
		dismissDialogOnly();
		MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(activity);
		View midiDialogView = activity.getLayoutInflater().inflate(R.layout.midi_options, null);
		Button speedUp = (Button) midiDialogView.findViewById(R.id.speedUp);
		Button slowDown = (Button) midiDialogView.findViewById(R.id.slowDown);
		Button keyUp = (Button) midiDialogView.findViewById(R.id.keyUp);
		Button keyDown = (Button) midiDialogView.findViewById(R.id.keyDown);
		Button freeverbBtn = (Button) midiDialogView.findViewById(R.id.freeverbButton);
		if (freeverbBtn != null) {
			boolean showFreeverb = Globals.libLoaded
					&& (EngineManager.ID_TIMIDITY.equals(EngineManager.active(activity).id())
							|| EngineManager.ID_FLUIDSYNTH.equals(EngineManager.active(activity).id()));
			freeverbBtn.setVisibility(showFreeverb ? View.VISIBLE : View.GONE);
			freeverbBtn.setOnClickListener(v -> {
				if (dialog != null && dialog.isShowing()) dialog.dismiss();
				if (host.isHostActive() && !host.isStateSaved()
						&& host.getChildFragmentManager().findFragmentByTag("freeverb") == null) {
					new FreeverbDialog().show(host.getChildFragmentManager(), "freeverb");
				}
			});
		}
		Button eqBtn = (Button) midiDialogView.findViewById(R.id.equalizerButton);
		if (eqBtn != null) {
			eqBtn.setOnClickListener(v -> {
				if (dialog != null && dialog.isShowing()) dialog.dismiss();
				if (host.isHostActive() && !host.isStateSaved()
						&& host.getChildFragmentManager().findFragmentByTag("equalizer") == null) {
					new EqualizerDialog().show(host.getChildFragmentManager(), "equalizer");
				}
			});
		}
		Button sdxBtn = (Button) midiDialogView.findViewById(R.id.sdxLabButton);
		if (sdxBtn != null) {
			sdxBtn.setOnClickListener(v -> {
				if (dialog != null && dialog.isShowing()) dialog.dismiss();
				if (host.isHostActive() && !host.isStateSaved()
						&& host.getChildFragmentManager().findFragmentByTag("sdx_lab") == null) {
					new SdxLabDialog().show(host.getChildFragmentManager(), "sdx_lab");
				}
			});
		}
		Button export = (Button) midiDialogView.findViewById(R.id.exportButton);
		if (freeverbBtn != null && freeverbBtn.getVisibility() == View.GONE
				&& eqBtn != null && eqBtn.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
			((ViewGroup.MarginLayoutParams) eqBtn.getLayoutParams()).setMarginStart(0);
		}
		Button saveCfg = (Button) midiDialogView.findViewById(R.id.saveCfg);
		Button loadCfg = (Button) midiDialogView.findViewById(R.id.loadCfg);
		Button savedefCfg = (Button) midiDialogView.findViewById(R.id.savedefCfg);
		final Button deldefCfg = (Button) midiDialogView.findViewById(R.id.deldefCfg);
		deldefCfg.setEnabled(activity.currSongName != null
				&& (new File(activity.currSongName + ".def.tcf").exists()
						|| new File(activity.currSongName + ".def.tzf").exists()));
		tempo = (TextView) midiDialogView.findViewById(R.id.tempoText);
		pitch = (TextView) midiDialogView.findViewById(R.id.pitchText);

		tempo.setText(String.format(activity.getResources().getString(R.string.mop_tempo),
				JNIHandler.playbackPercentage, displayBpm()));
		pitch.setText(String.format(activity.getResources().getString(R.string.mop_pitch),
				((JNIHandler.keyOffset > 0) ? "+" : "") + Integer.toString(JNIHandler.keyOffset)));
		tempoSeek = (SeekBar) midiDialogView.findViewById(R.id.tempoSeek);
		pitchSeek = (SeekBar) midiDialogView.findViewById(R.id.pitchSeek);
		tempoSeek.setProgress(Math.max(0, Math.min(150, JNIHandler.playbackPercentage - 50)));
		pitchSeek.setProgress(Math.max(0, Math.min(24, JNIHandler.keyOffset + 12)));
		tempoSeek.setOnSeekBarChangeListener(new OnSeekBarChangeListener() {
			@Override
			public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
				if (!fromUser || !host.isHostActive()) return;
				TimidityActivity act = host.getHostActivity();
				if (act == null || tempo == null) return;
				int target = progress + 50;
				tempo.setText(String.format(act.getResources().getString(R.string.mop_tempo),
						target, displayBpm(target)));
			}

			@Override
			public void onStartTrackingTouch(SeekBar seekBar) {
			}

			@Override
			public void onStopTrackingTouch(SeekBar seekBar) {
				applyTempoTarget(seekBar.getProgress() + 50);
			}
		});
		pitchSeek.setOnSeekBarChangeListener(new OnSeekBarChangeListener() {
			@Override
			public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
				if (!fromUser || !host.isHostActive()) return;
				TimidityActivity act = host.getHostActivity();
				if (act == null || pitch == null) return;
				int semitones = progress - 12;
				pitch.setText(String.format(act.getResources().getString(R.string.mop_pitch),
						(semitones > 0 ? "+" : "") + semitones));
			}

			@Override
			public void onStartTrackingTouch(SeekBar seekBar) {
			}

			@Override
			public void onStopTrackingTouch(SeekBar seekBar) {
				applyPitchTarget(seekBar.getProgress() - 12);
			}
		});
		final Handler uiHandler = host.getUiHandler();
		final Runnable refreshMidiLabels = () -> {
			if (!host.isHostActive()) return;
			TimidityActivity act = host.getHostActivity();
			if (act == null) return;
			int pct = JNIHandler.playbackPercentage > 0 ? JNIHandler.playbackPercentage : 100;
			if (tempo != null) {
				tempo.setText(String.format(act.getResources().getString(R.string.mop_tempo),
						pct, displayBpm(pct)));
			}
			if (pitch != null) {
				pitch.setText(String.format(act.getResources().getString(R.string.mop_pitch),
						((JNIHandler.keyOffset > 0) ? "+" : "") + Integer.toString(JNIHandler.keyOffset)));
			}
			if (tempoSeek != null && !tempoSeek.isPressed()) {
				tempoSeek.setProgress(Math.max(0, Math.min(150, pct - 50)));
			}
			if (pitchSeek != null && !pitchSeek.isPressed()) {
				pitchSeek.setProgress(Math.max(0, Math.min(24, JNIHandler.keyOffset + 12)));
			}
			host.onRefreshChrome();
		};
		View tempoReset = midiDialogView.findViewById(R.id.tempoReset);
		if (tempoReset != null) {
			tempoReset.setOnClickListener(v -> {
				v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
				applyTempoTarget(100);
				uiHandler.postDelayed(refreshMidiLabels, 80L);
				refreshMidiLabels.run();
			});
		}
		View pitchReset = midiDialogView.findViewById(R.id.pitchReset);
		if (pitchReset != null) {
			pitchReset.setOnClickListener(v -> {
				v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
				applyPitchTarget(0);
				uiHandler.postDelayed(refreshMidiLabels, 80L);
				refreshMidiLabels.run();
			});
		}
		speedUp.setOnClickListener(new OnClickListener() {
			@Override
			public void onClick(View arg0) {
				arg0.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
				JNIHandler.controlTimidity(Constants.jni_tim_speedup, 1);
				JNIHandler.tempoCount++;
				host.onSeekUpdate();
				uiHandler.postDelayed(refreshMidiLabels, 80L);
			}
		});
		slowDown.setOnClickListener(new OnClickListener() {
			@Override
			public void onClick(View arg0) {
				arg0.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
				JNIHandler.controlTimidity(Constants.jni_tim_speeddown, 1);
				JNIHandler.tempoCount--;
				host.onSeekUpdate();
				uiHandler.postDelayed(refreshMidiLabels, 80L);
			}
		});
		keyUp.setOnClickListener(new OnClickListener() {
			@Override
			public void onClick(View arg0) {
				arg0.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
				JNIHandler.controlTimidity(Constants.jni_tim_keyup, 1);
				uiHandler.postDelayed(refreshMidiLabels, 80L);
			}
		});
		keyDown.setOnClickListener(new OnClickListener() {
			@Override
			public void onClick(View arg0) {
				arg0.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
				JNIHandler.controlTimidity(Constants.jni_tim_keydown, -1);
				uiHandler.postDelayed(refreshMidiLabels, 80L);
			}
		});
		export.setOnClickListener(new OnClickListener() {
			@Override
			public void onClick(View arg0) {
				TimidityActivity act = host.getHostActivity();
				if (act != null) act.dynExport(true);
			}
		});
		saveCfg.setOnClickListener(new OnClickListener() {
			@Override
			public void onClick(View arg0) {
				TimidityActivity act = host.getHostActivity();
				if (act != null) act.saveCfg();
			}
		});
		loadCfg.setOnClickListener(new OnClickListener() {
			@Override
			public void onClick(View arg0) {
				TimidityActivity act = host.getHostActivity();
				if (act != null) act.loadCfg();
			}
		});
		savedefCfg.setOnClickListener(new OnClickListener() {
			@Override
			public void onClick(View arg0) {
				TimidityActivity act = host.getHostActivity();
				if (act == null || act.isFinishing() || act.isDestroyed() || act.currSongName == null) return;
				String value1;
				String value2;
				boolean alreadyExists = (new File(act.currSongName + ".def.tcf").exists()
						|| new File(act.currSongName + ".def.tzf").exists());
				boolean aWrite = true;
				String needRename1 = null;
				String needRename2 = null;
				String probablyTheRoot = "";
				String probablyTheDirectory;
				try {
					if (SettingsStorage.compressCfg)
						new FileOutputStream(act.currSongName + ".def.tzf", true).close();
					else
						new FileOutputStream(act.currSongName + ".def.tcf", true).close();
				} catch (FileNotFoundException e) {
					aWrite = false;
				} catch (IOException e) {
					e.printStackTrace();
				}
				final boolean canWrite = aWrite;
				if (!alreadyExists && canWrite) {
					new File(act.currSongName + ".def.tcf").delete();
					new File(act.currSongName + ".def.tzf").delete();
				}

				if (canWrite && new File(act.currSongName).canWrite()) {
					value1 = act.currSongName + (SettingsStorage.compressCfg ? ".def.tzf" : ".def.tcf");
					value2 = act.currSongName + (SettingsStorage.compressCfg ? ".def.tcf" : ".def.tzf");
				} else if (DocumentFileUtils.docFileDevice != null) {
					String[] tmp = DocumentFileUtils.getExternalFilePaths(act, act.currSongName);
					if (tmp == null || tmp.length < 2) {
						Toast.makeText(act, "Could not write config file.", Toast.LENGTH_SHORT).show();
						return;
					}
					probablyTheDirectory = tmp[0];
					probablyTheRoot = tmp[1];
					int rootIdx = (probablyTheRoot != null) ? act.currSongName.indexOf(probablyTheRoot) : -1;
					int slashIdx = act.currSongName.lastIndexOf('/');
					if (probablyTheDirectory.length() > 1 && rootIdx >= 0 && slashIdx >= 0) {
						String relSong = act.currSongName.substring(rootIdx + probablyTheRoot.length());
						String leafSong = act.currSongName.substring(slashIdx);
						needRename1 = relSong + (SettingsStorage.compressCfg ? ".def.tzf" : ".def.tcf");
						needRename2 = relSong + (SettingsStorage.compressCfg ? ".def.tcf" : ".def.tzf");
						value1 = probablyTheDirectory + leafSong + (SettingsStorage.compressCfg ? ".def.tzf" : ".def.tcf");
						value2 = probablyTheDirectory + leafSong + (SettingsStorage.compressCfg ? ".def.tcf" : ".def.tzf");
					} else {
						Toast.makeText(act, "Could not write config file. Did you give Timidity write access to the root of your external sd card?", Toast.LENGTH_SHORT).show();
						return;
					}
				} else {
					Toast.makeText(act, "Could not write config file. Did you give Timidity write access to the root of your external sd card?", Toast.LENGTH_SHORT).show();
					return;
				}
				final String finalval1 = value1;
				final String finalval2 = value2;
				final String needToRename1 = needRename1;
				final String needToRename2 = needRename2;
				final String probRoot = probablyTheRoot;
				if (alreadyExists) {
					dismissCfgConfirm();
					AlertDialog confirm = new MaterialAlertDialogBuilder(act)
							.setTitle(R.string.mop_warning_title)
							.setMessage(R.string.mop_overwrite_default_msg)
							.setPositiveButton(android.R.string.ok, (d, buttonId) -> {
								TimidityActivity hostAct = host.getHostActivity();
								if (!host.isHostActive() || hostAct == null || hostAct.currSongName == null) return;
								if (!canWrite) {
									DocumentFileUtils.tryToDeleteFile(hostAct, probRoot + needToRename1);
									DocumentFileUtils.tryToDeleteFile(hostAct, finalval1);
									DocumentFileUtils.tryToDeleteFile(hostAct, probRoot + needToRename2);
									DocumentFileUtils.tryToDeleteFile(hostAct, finalval2);
								} else {
									new File(hostAct.currSongName + ".def.tcf").delete();
									new File(hostAct.currSongName + ".def.tzf").delete();
								}
								hostAct.setLocalFinished(false);
								hostAct.saveCfgPart2(finalval1, needToRename1);
								deldefCfg.setEnabled(true);
							})
							.setNegativeButton(android.R.string.cancel, null)
							.create();
					cfgConfirmDialog = confirm;
					confirm.setOnDismissListener(d -> {
						if (cfgConfirmDialog == confirm) cfgConfirmDialog = null;
					});
					confirm.show();
				} else {
					act.setLocalFinished(false);
					act.saveCfgPart2(finalval1, needToRename1);
					deldefCfg.setEnabled(true);
				}
			}
		});

		deldefCfg.setOnClickListener(new OnClickListener() {
			@Override
			public void onClick(View arg0) {
				TimidityActivity act = host.getHostActivity();
				if (act != null && !act.isFinishing() && !act.isDestroyed() && act.currSongName != null
						&& (new File(act.currSongName + ".def.tcf").exists()
								|| new File(act.currSongName + ".def.tzf").exists())) {
					File tcf = new File(act.currSongName + ".def.tcf");
					File tzf = new File(act.currSongName + ".def.tzf");
					File existing = tzf.exists() ? tzf : tcf;
					File parent = existing.getParentFile();
					final boolean canWrite = existing.canWrite() && (parent == null || parent.canWrite());
					dismissCfgConfirm();
					AlertDialog confirm = new MaterialAlertDialogBuilder(act)
							.setTitle(R.string.mop_warning_title)
							.setMessage(R.string.mop_delete_default_msg)
							.setPositiveButton(android.R.string.ok, (d, buttonId) -> {
								TimidityActivity hostAct = host.getHostActivity();
								if (!host.isHostActive() || hostAct == null || hostAct.currSongName == null) return;
								if (!canWrite) {
									DocumentFileUtils.tryToDeleteFile(hostAct, hostAct.currSongName + ".def.tzf");
									DocumentFileUtils.tryToDeleteFile(hostAct, hostAct.currSongName + ".def.tcf");
								} else {
									new File(hostAct.currSongName + ".def.tcf").delete();
									new File(hostAct.currSongName + ".def.tzf").delete();
								}
								deldefCfg.setEnabled(false);
							})
							.setNegativeButton(android.R.string.cancel, null)
							.create();
					cfgConfirmDialog = confirm;
					confirm.setOnDismissListener(d -> {
						if (cfgConfirmDialog == confirm) cfgConfirmDialog = null;
					});
					confirm.show();
				}
			}
		});

		final Spinner x = (Spinner) midiDialogView.findViewById(R.id.resampSpinner);
		List<String> arrayAdapter = new ArrayList<>();
		Collections.addAll(arrayAdapter, Globals.sampls);
		ArrayAdapter<String> dataAdapter = new ArrayAdapter<>(activity, android.R.layout.simple_spinner_item, arrayAdapter);
		dataAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
		x.setAdapter(dataAdapter);
		firstSelection = true;
		x.setOnItemSelectedListener(new OnItemSelectedListener() {
			@Override
			public void onItemSelected(AdapterView<?> arg0, View arg1, int pos, long id) {
				if (firstSelection)
					firstSelection = false;
				else {
					JNIHandler.setResampleTimidity(JNIHandler.currsamp = pos);
					JNIHandler.seekTo(JNIHandler.currTime);
				}
			}

			@Override
			public void onNothingSelected(AdapterView<?> arg0) {
			}
		});
		x.setSelection(Math.max(0, Math.min(Globals.sampls.length - 1, JNIHandler.currsamp)));
		builder.setView(midiDialogView);
		builder.setPositiveButton(android.R.string.ok, null);
		builder.setTitle(activity.getResources().getString(R.string.mop));
		final AlertDialog created = builder.create();
		dialog = created;
		host.onDialogChanged(created);
		created.setOnDismissListener(d -> {
			if (dialog == created) {
				tempo = null;
				pitch = null;
				tempoSeek = null;
				pitchSeek = null;
				dialog = null;
				host.onDialogChanged(null);
			}
		});
		created.show();
	}

	public void updateLiveFields() {
		if (dialog == null || !dialog.isShowing() || !host.isHostActive()) return;
		TimidityActivity act = host.getHostActivity();
		if (act == null) return;
		if (tempo != null && (tempoSeek == null || !tempoSeek.isPressed())) {
			tempo.setText(String.format(act.getResources().getString(R.string.mop_tempo),
					JNIHandler.playbackPercentage, displayBpm()));
		}
		if (pitch != null && (pitchSeek == null || !pitchSeek.isPressed())) {
			pitch.setText(String.format(act.getResources().getString(R.string.mop_pitch),
					((JNIHandler.keyOffset > 0) ? "+" : "") + Integer.toString(JNIHandler.keyOffset)));
		}
		if (tempoSeek != null && !tempoSeek.isPressed()) {
			tempoSeek.setProgress(Math.max(0, Math.min(150, JNIHandler.playbackPercentage - 50)));
		}
		if (pitchSeek != null && !pitchSeek.isPressed()) {
			pitchSeek.setProgress(Math.max(0, Math.min(24, JNIHandler.keyOffset + 12)));
		}
	}

	public void dismiss() {
		dismissDialogOnly();
		dismissCfgConfirm();
	}

	private void dismissDialogOnly() {
		AlertDialog current = dialog;
		dialog = null;
		tempo = null;
		pitch = null;
		tempoSeek = null;
		pitchSeek = null;
		if (current != null) {
			try { if (current.isShowing()) current.dismiss(); } catch (Exception ignored) {}
		}
		host.onDialogChanged(null);
	}

	private void dismissCfgConfirm() {
		AlertDialog current = cfgConfirmDialog;
		cfgConfirmDialog = null;
		if (current != null) {
			try { if (current.isShowing()) current.dismiss(); } catch (Exception ignored) {}
		}
	}

	/**
	 * The engine applies one 2^(1/24) step per RC_SPEEDUP/DOWN unit, so a
	 * percentage target becomes the number of steps that reaches it.
	 */
	private static void applyTempoTarget(int targetPercent) {
		if (targetPercent == 100 && JNIHandler.tempoCount != 0) {
			int steps = -JNIHandler.tempoCount;
			if (steps > 0) JNIHandler.controlTimidity(Constants.jni_tim_speedup, steps);
			else if (steps < 0) JNIHandler.controlTimidity(Constants.jni_tim_speeddown, -steps);
			JNIHandler.tempoCount = 0;
			return;
		}
		int current = Math.max(1, JNIHandler.playbackPercentage);
		int steps = (int) Math.round(Math.log((double) targetPercent / current) / Math.log(2.0) * 24.0);
		if (steps > 0) {
			JNIHandler.controlTimidity(Constants.jni_tim_speedup, steps);
			JNIHandler.tempoCount += steps;
		} else if (steps < 0) {
			JNIHandler.controlTimidity(Constants.jni_tim_speeddown, -steps);
			JNIHandler.tempoCount += steps;
		}
	}

	/** RC_KEYUP/DOWN add their argument, so one call moves the whole delta. */
	private static void applyPitchTarget(int targetSemitones) {
		int delta = targetSemitones - JNIHandler.keyOffset;
		if (delta > 0) JNIHandler.controlTimidity(Constants.jni_tim_keyup, delta);
		else if (delta < 0) JNIHandler.controlTimidity(Constants.jni_tim_keydown, delta);
	}
}
