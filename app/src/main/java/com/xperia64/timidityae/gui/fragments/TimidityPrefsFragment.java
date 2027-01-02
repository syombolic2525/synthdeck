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
import android.app.ProgressDialog;
import android.content.DialogInterface;
import android.media.AudioTrack;
import android.media.midi.MidiDeviceInfo;
import android.os.Build;
import android.os.AsyncTask;
import android.os.Bundle;
import android.os.Environment;
import androidx.preference.EditTextPreference;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.SeekBarPreference;
import androidx.preference.TwoStatePreference;
import android.util.SparseIntArray;
import android.widget.BaseAdapter;
import android.widget.Toast;

import com.xperia64.timidityae.BuildConfig;
import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.SettingsActivity;
import com.xperia64.timidityae.gui.dialogs.FileBrowserDialog;
import com.xperia64.timidityae.gui.dialogs.SoundfontDialog;
import com.xperia64.timidityae.synth.EngineManager;
import com.xperia64.timidityae.synth.LiveMidiInput;
import com.xperia64.timidityae.synth.SynthesisEngine;
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.DefaultSoundfontInstaller;
import com.xperia64.timidityae.util.Globals;
import com.xperia64.timidityae.util.SettingsStorage;

import java.util.List;

/**
 * Created by xperia64 on 1/2/17.
 */

public class TimidityPrefsFragment extends StudioPreferences {
	private volatile SettingsActivity s;

	// TiMidity++ Settings
	private TwoStatePreference manTcfg; // Use manual timidity.cfg?
	private Preference sfPref; // Open soundfont manager
	private TwoStatePreference psilence; // Preserve silence and beginning of midi
	private TwoStatePreference unload; // Unload instruments
	private ListPreference resampMode; // Default resampling algorithm
	private ListPreference stereoMode; // Synth Mono, Downmixed Mono, or Stereo
	private ListPreference rates; // Audio rates
	private EditTextPreference volume; // Amplification. Default 70, max 800
	private EditTextPreference bufferSize; // Buffer size, in something. I use 192000 by default.
	private ListPreference verbosity;
	private Preference.SummaryProvider<EditTextPreference> defaultBuffSummaryProvider;
	private Preference.SummaryProvider<ListPreference> defaultVerbSummaryProvider;
	private ListPreference synthEngine; // TiMidity++ or FluidSynth (5B seam)
	private Preference liveMidiPref; // USB/BT MIDI keyboard (5B-1)
	private SeekBarPreference dspPolyphony;

	// Timidity AE Data Settings
	private Preference reinstallSoundfont;
	private AlertDialog reinstallDialog;
	private AlertDialog clearOverridesDialog;
	private boolean btMidiPromptedOnce;
	private Preference clearSongOverridesPref;
	private Preference dataFoldPreference;
	private EditTextPreference manDataFolder;
	private ProgressDialog extractDialog;

	@Override
	public void onCreate(Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);
		if (!(getActivity() instanceof SettingsActivity)) return;
		s = (SettingsActivity) getActivity();
		// Load the preferences from an XML resource
		addPreferencesFromResource(R.xml.settings_tim);

		manTcfg = findPreference("manualConfig");
		sfPref = findPreference("sfConfig");
		bindSoundfontLibraryPrefs();
		psilence = findPreference("tplusSilKey");
		unload = findPreference("tplusUnload");
		resampMode = (ListPreference) findPreference("tplusResamp");
		stereoMode = (ListPreference) findPreference("sdlChanValue");
		rates = (ListPreference) findPreference("tplusRate");
		volume = (EditTextPreference) findPreference("tplusVol");
		bufferSize = (EditTextPreference) findPreference("tplusBuff");
		if (volume != null) {
			volume.setOnBindEditTextListener(et -> { et.setSingleLine(true); et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER); });
		}
		if (bufferSize != null) {
			bufferSize.setOnBindEditTextListener(et -> { et.setSingleLine(true); et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER); });
			defaultBuffSummaryProvider = bufferSize.getSummaryProvider();
		}
		verbosity = (ListPreference) findPreference("timidityVerbosity");
		if (verbosity != null) {
			defaultVerbSummaryProvider = verbosity.getSummaryProvider();
		}

		reinstallSoundfont = findPreference("reSF");
		clearSongOverridesPref = findPreference("clearSongOverrides");
		bindClearSongOverridesPref();
		dataFoldPreference = findPreference("defData");
		manDataFolder = (EditTextPreference) findPreference("dataDir");
		if (manDataFolder != null) {
			manDataFolder.setOnBindEditTextListener(et -> et.setSingleLine(true));
		}

		bindSynthEnginePref();
		bindLiveMidiPref();

		SettingsStorage.updateBuffers(SettingsStorage.updateRates());
		int[] values = SettingsStorage.updateRates();
		if (values != null) {
			CharSequence[] hz = new CharSequence[values.length];
			CharSequence[] hzItems = new CharSequence[values.length];
			for (int i = 0; i < values.length; i++) {
				hz[i] = Integer.toString(values[i]) + "Hz";
				hzItems[i] = Integer.toString(values[i]);
			}
			rates.setEntries(hz);
			rates.setEntryValues(hzItems);
			String nativeRate = Integer.toString(AudioTrack.getNativeOutputSampleRate(android.media.AudioManager.STREAM_MUSIC));
			rates.setDefaultValue(nativeRate);
			rates.setValue(s.prefs.getString("tplusRate", nativeRate));
		}

		sfPref.setEnabled(!manTcfg.isChecked());
		manTcfg.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
			@Override
			public boolean onPreferenceChange(Preference arg0, Object arg1) {
				boolean manual = (Boolean) arg1;
				sfPref.setEnabled(!manual);
				s.needRestart = true;
				s.needUpdateSf = !manual;
				return true;
			}
		});

		sfPref.setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {

			@Override
			public boolean onPreferenceClick(Preference preference) {
				s.tmpSounds = SettingsStorage.getSoundfontList(s); new SoundfontDialog().create(s.tmpSounds, s, s, s.getLayoutInflater(), s.prefs.getString("defaultPath", Environment.getExternalStorageDirectory().getPath()));
				return true;
			}

		});

		psilence.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {

			@Override
			public boolean onPreferenceChange(Preference arg0, Object arg1) {
				s.needRestart = true;
				return true;
			}

		});

		unload.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {

			@Override
			public boolean onPreferenceChange(Preference arg0, Object arg1) {
				s.needRestart = true;
				return true;
			}

		});

		resampMode.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
			@Override
			public boolean onPreferenceChange(Preference preference, Object newValue) {
				if (!String.valueOf(resampMode.getValue()).equals(String.valueOf(newValue))) {
					s.needRestart = true;
				}
				return true;
			}
		});

		stereoMode.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
			@Override
			public boolean onPreferenceChange(Preference preference, Object newValue) {
				if (!String.valueOf(stereoMode.getValue()).equals(String.valueOf(newValue))) {
					s.needRestart = true;
					String stereo = (String) newValue;
					boolean sb = stereo == null || stereo.equals("2");
					SparseIntArray mmm = SettingsStorage.validBuffers(SettingsStorage.validRates(sb, true), sb, true);
					if (mmm != null) {
						int minBuff = mmm.get(parseIntOr(rates.getValue(), 0));
						int buff = parseIntOr(bufferSize.getText(), 0);
						if (buff < minBuff) {
							s.prefs.edit().putString("tplusBuff", Integer.toString(minBuff)).apply();
							bufferSize.setText(Integer.toString(minBuff));
							Toast.makeText(s, getResources().getString(R.string.invalidbuff), Toast.LENGTH_SHORT).show();
						}
					}
				}
				return true;
			}
		});

		rates.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
			@Override
			public boolean onPreferenceChange(Preference preference, Object newValue) {
				if (!String.valueOf(rates.getValue()).equals(String.valueOf(newValue))) {
					s.needRestart = true;
					String stereo = stereoMode.getValue();
					boolean sb = stereo == null || stereo.equals("2");
					SparseIntArray mmm = SettingsStorage.validBuffers(SettingsStorage.validRates(sb, true), sb, true);
					if (mmm != null) {
						int minBuff = mmm.get(parseIntOr((String) newValue, 0));
						int buff = parseIntOr(bufferSize.getText(), 0);
						if (buff < minBuff) {
							s.prefs.edit().putString("tplusBuff", Integer.toString(minBuff)).apply();
							bufferSize.setText(Integer.toString(minBuff));
							Toast.makeText(s, getResources().getString(R.string.invalidbuff), Toast.LENGTH_SHORT).show();
						}
					}
				}
				return true;
			}
		});

		volume.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
			@Override
			public boolean onPreferenceChange(Preference preference, Object newValue) {
				if (!String.valueOf(volume.getText()).equals(String.valueOf(newValue))) {
					String txt = (String) newValue;
					if (txt != null && !txt.isEmpty()) {
						int vol = parseIntOr(txt, -1);
						if (vol < 0 || vol > 800) {
							Toast.makeText(s, R.string.sett_vol_invalid, Toast.LENGTH_SHORT).show();
							return false;
						}
						s.needRestart = true;
						return true;
					}
					Toast.makeText(s, R.string.sett_vol_invalid, Toast.LENGTH_SHORT).show();
					return false;
				}
				return true;
			}
		});

		bufferSize.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
			@Override
			public boolean onPreferenceChange(Preference preference, final Object newValue) {
				if (!String.valueOf(bufferSize.getText()).equals(String.valueOf(newValue))) {
					String txt = newValue instanceof String ? (String) newValue : null;
					if (txt != null) {
						if (!txt.isEmpty()) {
							String stereo = stereoMode.getValue();
							String sixteen = "16"; // s.bitMode.getValue();
							boolean sb = stereo == null || stereo.equals("2");
							boolean sxb = sixteen.equals("16");
							SparseIntArray mmm = SettingsStorage.validBuffers(SettingsStorage.validRates(sb, sxb), sb, sxb);
							if (mmm != null) {
								int minBuff = mmm.get(parseIntOr(rates.getValue(), 0));

								int buff = parseIntOr(txt, 0);
								if (buff < minBuff) {
									s.needRestart = true;
									s.prefs.edit().putString("tplusBuff", Integer.toString(minBuff)).apply();
									((EditTextPreference) preference).setText(Integer.toString(minBuff));
									Toast.makeText(s, getResources().getString(R.string.invalidbuff), Toast.LENGTH_SHORT).show();
									return false;
								}
							}
							s.needRestart = true;
							return true;
						}
					}
					Toast.makeText(s, R.string.invalidbuff, Toast.LENGTH_SHORT).show();
					return false;
				}
				return true;
			}

		});

		verbosity.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {

			@Override
			public boolean onPreferenceChange(Preference arg0, Object arg1) {
				s.needRestart = true;
				return true;
			}

		});

		reinstallSoundfont.setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
			@Override
			public boolean onPreferenceClick(Preference arg0) {
				if (getActivity() == null) return true;
				AlertDialog dialog = new AlertDialog.Builder(getActivity()).create();
				dialog.setTitle(getResources().getString(R.string.sett_resf_q));
				dialog.setMessage(getResources().getString(R.string.sett_resf_q_sum));
				dialog.setCancelable(true);
				dialog.setButton(DialogInterface.BUTTON_POSITIVE, getResources().getString(android.R.string.ok), new DialogInterface.OnClickListener() {
					public void onClick(DialogInterface dialog, int buttonId) {
						if (s == null) return;
						final ProgressDialog pd = new ProgressDialog(s);
						pd.setTitle(getResources().getString(R.string.extract));
						pd.setMessage(getResources().getString(R.string.extract_sum));
						pd.setCancelable(false);
						pd.setIndeterminate(true);
						if (extractDialog != null && extractDialog.isShowing()) { try { extractDialog.dismiss(); } catch (Exception ignored) {} }
						extractDialog = pd;
						pd.show();
						arg0.setEnabled(false);
						final android.content.Context app = s.getApplicationContext();
						DefaultSoundfontInstaller.installAsync(app.getFilesDir(), app.getAssets()::open, s::runOnUiThread, res -> {
							try { pd.dismiss(); } catch (IllegalArgumentException ignored) {}
							if (extractDialog == pd) extractDialog = null;
							if (!isAdded() || s == null || s.isFinishing() || s.isDestroyed()) return;
							arg0.setEnabled(true);
							if (!res.isSuccess()) {
								Toast.makeText(s, getResources().getString(R.string.sett_resf_err), Toast.LENGTH_SHORT).show();
							} else {
								s.needRestart = true;
								s.needUpdateSf = !SettingsStorage.manualConfig;
								Toast.makeText(s, getResources().getString(R.string.extract_def), Toast.LENGTH_LONG).show();
							}
						});
					}
				});
				dialog.setButton(DialogInterface.BUTTON_NEGATIVE, getResources().getString(android.R.string.cancel), new DialogInterface.OnClickListener() {
					public void onClick(DialogInterface dialog, int buttonId) {}
				});
				if (reinstallDialog != null && reinstallDialog.isShowing()) {
					try { reinstallDialog.dismiss(); } catch (Exception ignored) {}
				}
				reinstallDialog = dialog;
				dialog.setOnDismissListener(d -> {
					if (reinstallDialog == dialog) reinstallDialog = null;
				});
				dialog.show();
				return true;
			}
		});

		dataFoldPreference.setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
			public boolean onPreferenceClick(Preference preference) {
				s.tmpItemEdit = manDataFolder;
				s.tmpItemScreen = getPreferenceScreen();
				new FileBrowserDialog().create(4, null, s, s, s.getLayoutInflater(), true, s.prefs.getString("dataDir", Environment.getExternalStorageDirectory().getAbsolutePath()), getResources().getString(R.string.fb_add));
				return true;
			}
		});

		manDataFolder.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
			@Override
			public boolean onPreferenceChange(Preference preference, Object newValue) {
				String nextDir = newValue != null ? String.valueOf(newValue).trim() : ""; if (nextDir.isEmpty()) { Toast.makeText(s, getResources().getString(R.string.invalidfold), Toast.LENGTH_SHORT).show(); return false; } if (!String.valueOf(manDataFolder.getText()).equals(nextDir)) { if (!SettingsStorage.manualConfig) s.needUpdateSf = true;
					s.needRestart = true;
				}
				return true;
			}
		});

		setupPolyphonyPref();
		updateEngineDependentPrefs(synthEngine != null ? synthEngine.getValue() : EngineManager.ID_TIMIDITY);
	}

	private void updateEngineDependentPrefs(String engineId) {
		if (!isAdded()) return;
		boolean isTimidity = EngineManager.ID_TIMIDITY.equals(engineId);
		if (psilence != null) {
			psilence.setEnabled(isTimidity);
			psilence.setSummary(isTimidity ? R.string.sett_sil_sum : R.string.dsp_extended_timidity_only);
		}
		if (unload != null) {
			unload.setEnabled(isTimidity);
			unload.setSummary(isTimidity ? R.string.sett_unload_sum : R.string.dsp_extended_timidity_only);
		}
		if (bufferSize != null) {
			bufferSize.setEnabled(isTimidity);
			if (isTimidity) {
				bufferSize.setSummaryProvider(defaultBuffSummaryProvider);
			} else {
				bufferSize.setSummaryProvider(pref -> getString(R.string.dsp_extended_timidity_only));
			}
		}
		if (verbosity != null) {
			verbosity.setEnabled(isTimidity);
			if (isTimidity) {
				verbosity.setSummaryProvider(defaultVerbSummaryProvider);
			} else {
				verbosity.setSummaryProvider(pref -> getString(R.string.dsp_extended_timidity_only));
			}
		}
	}

	private void setupPolyphonyPref() {
		dspPolyphony = findPreference(Constants.sett_dsp_polyphony);
		if (dspPolyphony == null) return;
		updatePolyphonySummary(dspPolyphony.getValue());
		dspPolyphony.setOnPreferenceChangeListener((preference, newValue) -> {
			s.needRestart = true;
			s.needUpdateSf = true;
			int val = newValue instanceof Number ? ((Number) newValue).intValue() : 0;
			updatePolyphonySummary(val);
			return true;
		});
	}

	private void updatePolyphonySummary(int polyVal) {
		updatePolyphonySummary(polyVal, synthEngine != null ? synthEngine.getValue() : null);
	}

	private void updatePolyphonySummary(int polyVal, String engineId) {
		if (!isAdded() || dspPolyphony == null) return;
		if (polyVal <= 0) {
			dspPolyphony.setSummary(R.string.dsp_polyphony_auto);
		} else {
			int min = EngineManager.ID_FLUIDSYNTH.equals(engineId) ? 16 : 8;
			dspPolyphony.setSummary(getString(R.string.dsp_polyphony_fixed, Math.max(min, polyVal)));
		}
	}

	/** Wires the "SoundFont folder" and optional all-files entries. */
	private void bindSoundfontLibraryPrefs() {
		final Preference lib = findPreference("sfLibrary");
		if (lib != null) {
			updateLibrarySummary(lib);
			lib.setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
				@Override
				public boolean onPreferenceClick(Preference preference) {
					com.xperia64.timidityae.util.SoundfontVault.launchLibraryPicker(s, new Runnable() {
						@Override
						public void run() {
							// The vault saved the grant before this runs.
							if (!isAdded() || s == null) return;
							s.needRestart = true;
							s.needUpdateSf = true;
							updateLibrarySummary(lib);
						}
					});
					return true;
				}
			});
		}
		final Preference allFiles = findPreference("sfAllFiles");
		if (allFiles != null) {
			if (BuildConfig.PUBLIC_RELEASE || !BuildConfig.DEBUG) {
				allFiles.setVisible(false);
			} else {
				updateAllFilesSummary(allFiles);
				allFiles.setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
					@Override
					public boolean onPreferenceClick(Preference preference) {
						requestAllFilesAccess();
						return true;
					}
				});
			}
		}
	}

	/**
	 * Engine seam (master plan 5B): the list shows every registered synthesis
	 * engine, but selection is refused while an engine reports itself as not
	 * built in, so the pref can never point at a backend that would fail at
	 * play time.
	 */
	private void bindSynthEnginePref() {
		synthEngine = (ListPreference) findPreference(Constants.sett_synth_engine);
		if (synthEngine == null) return;
		updateSynthEngineSummary(synthEngine.getValue());
		synthEngine.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
			@Override
			public boolean onPreferenceChange(Preference pref, Object value) {
				if (s == null || !isAdded()) return false;
				SynthesisEngine engine = EngineManager.byId(String.valueOf(value));
				if (engine == null || !engine.isAvailable()) {
					Toast.makeText(s, R.string.synth_engine_unavailable, Toast.LENGTH_SHORT).show();
					return false;
				}
				if (!engine.supportsLiveMidi()) {
					LiveMidiInput.closeCurrent();
					updateLiveMidiSummary();
				}
				updateSynthEngineSummary(String.valueOf(value));
				updateEngineDependentPrefs(String.valueOf(value));
				if (dspPolyphony != null) updatePolyphonySummary(dspPolyphony.getValue(), String.valueOf(value));
				s.needRestart = true;
				return true;
			}
		});
	}

	private void updateSynthEngineSummary(String id) {
		if (synthEngine == null) return;
		SynthesisEngine engine = EngineManager.byId(id);
		synthEngine.setSummary(engine != null ? engine.displayName()
				: getString(R.string.synth_engine_sum));
	}

	private static final int REQ_BT_MIDI = 0x4D49;

	/** Live MIDI is a 5B-1 feature: device list, one open stream, engine feed. */
	private void bindLiveMidiPref() {
		liveMidiPref = findPreference("liveMidi");
		if (liveMidiPref == null) return;
		updateLiveMidiSummary();
		liveMidiPref.setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
			@Override
			public boolean onPreferenceClick(Preference preference) {
				showLiveMidiPicker();
				return true;
			}
		});
	}

	private void updateLiveMidiSummary() {
		if (liveMidiPref == null || !isAdded()) return;
		LiveMidiInput live = LiveMidiInput.current();
		liveMidiPref.setSummary(live == null ? getString(R.string.live_midi_sum)
				: getString(R.string.live_midi_listening, live.deviceName()));
	}

	private void showLiveMidiPicker() {
		showLiveMidiPicker(false);
	}

	private void showLiveMidiPicker(boolean skipBtPrompt) {
		if (s == null || !isAdded()) return;
		SynthesisEngine active = EngineManager.active(s);
		if (active == null || !active.supportsLiveMidi()) {
			Toast.makeText(s, R.string.live_midi_needs_fluidsynth, Toast.LENGTH_LONG).show();
			return;
		}
		final List<MidiDeviceInfo> devices;
		try {
			devices = LiveMidiInput.devices(s);
		} catch (SecurityException e) {
			if (!skipBtPrompt && !LiveMidiInput.canScanBluetooth(s) && !btMidiPromptedOnce) {
				btMidiPromptedOnce = true;
				requestPermissions(new String[]{"android.permission.BLUETOOTH_CONNECT"}, REQ_BT_MIDI);
				return;
			}
			Toast.makeText(s, R.string.live_midi_bt_denied, Toast.LENGTH_LONG).show();
			return;
		}
		if (devices.isEmpty() && LiveMidiInput.current() == null
				&& !skipBtPrompt && !LiveMidiInput.canScanBluetooth(s) && !btMidiPromptedOnce) {
			btMidiPromptedOnce = true;
			requestPermissions(new String[]{"android.permission.BLUETOOTH_CONNECT"}, REQ_BT_MIDI);
			return;
		}
		final LiveMidiInput live = LiveMidiInput.current();
		final String[] items = new String[devices.size() + (live != null ? 1 : 0)];
		int i = 0;
		if (live != null) items[i++] = getString(R.string.live_midi_stop);
		for (MidiDeviceInfo info : devices) items[i++] = LiveMidiInput.describe(info);
		if (items.length == 0) {
			Toast.makeText(s, R.string.live_midi_none, Toast.LENGTH_LONG).show();
			return;
		}
		AlertDialog.Builder b = new AlertDialog.Builder(s);
		b.setTitle(R.string.live_midi);
		b.setItems(items, new DialogInterface.OnClickListener() {
			@Override
			public void onClick(DialogInterface dialog, int which) {
				if (live != null) {
					if (which == 0) {
						LiveMidiInput.closeCurrent();
						updateLiveMidiSummary();
						return;
					}
					which--;
				}
				if (s == null || which < 0 || which >= devices.size()) return;
				final SynthesisEngine target = EngineManager.active(s);
				if (target == null) return;
				LiveMidiInput opened = LiveMidiInput.open(s, devices.get(which),
						new LiveMidiInput.Listener() {
							@Override
							public void onChannelMessage(int status, int data1, int data2) {
								target.feedLiveMidi(status, data1, data2);
							}
						}, new LiveMidiInput.OpenCallback() {
							@Override
							public void onOpened(final LiveMidiInput input, final boolean ok) {
								final SettingsActivity host = s; if (host == null || host.isFinishing() || host.isDestroyed()) return; host.runOnUiThread(new Runnable() {
									@Override
									public void run() {
										if (!isAdded() || s == null) return;
										Toast.makeText(s, ok
												? getString(R.string.live_midi_listening, input.deviceName())
												: getString(R.string.live_midi_failed),
												Toast.LENGTH_SHORT).show();
										updateLiveMidiSummary();
									}
								});
							}
						});
				if (opened == null) {
					Toast.makeText(s, R.string.live_midi_failed, Toast.LENGTH_LONG).show();
				}
			}
		});
		if (liveMidiDialog != null && liveMidiDialog.isShowing()) { try { liveMidiDialog.dismiss(); } catch (Exception ignored) {} }
		liveMidiDialog = b.show();
	}

	private AlertDialog liveMidiDialog;

	@Override
	public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
		super.onRequestPermissionsResult(code, permissions, results);
		if (code == REQ_BT_MIDI && isAdded() && s != null) {
			if (results != null && results.length > 0
					&& results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
				showLiveMidiPicker(true);
			} else {
				Toast.makeText(s, R.string.live_midi_bt_denied, Toast.LENGTH_LONG).show();
				showLiveMidiPicker(true);
			}
		}
	}

	@Override
	public void onResume() {
		super.onResume();
		if (!isAdded()) return;
		Preference lib = findPreference("sfLibrary");
		if (lib != null) updateLibrarySummary(lib);
		Preference allFiles = findPreference("sfAllFiles");
		if (allFiles != null) updateAllFilesSummary(allFiles);
		updateClearSongOverridesSummary();
		if (dspPolyphony != null) updatePolyphonySummary(dspPolyphony.getValue());
		updateEngineDependentPrefs(synthEngine != null ? synthEngine.getValue() : EngineManager.ID_TIMIDITY);
	}

	private void bindClearSongOverridesPref() {
		if (clearSongOverridesPref == null) return;
		updateClearSongOverridesSummary();
		clearSongOverridesPref.setOnPreferenceClickListener(preference -> {
			if (!isAdded() || s == null) return true;
			final android.content.Context appCtx = s.getApplicationContext();
			new Thread(() -> {
				final int count = com.xperia64.timidityae.util.SongMixPresetStore.countSavedSongs(appCtx);
				final SettingsActivity host = s; if (host == null || host.isFinishing() || host.isDestroyed()) return; host.runOnUiThread(() -> {
					if (!isAdded() || s == null || s.isFinishing() || s.isDestroyed()) return;
					if (count <= 0) {
						applyClearSongOverridesCount(0);
						return;
					}
					AlertDialog confirm = new AlertDialog.Builder(s)
							.setTitle(R.string.sett_clear_song_overrides_confirm_title)
							.setMessage(getString(R.string.sett_clear_song_overrides_confirm_msg, count))
							.setPositiveButton(android.R.string.ok, (d, which) -> {
								if (s == null) return;
								new Thread(() -> {
									com.xperia64.timidityae.util.SongMixPresetStore.deleteAll(appCtx);
									final SettingsActivity host2 = s; if (host2 == null || host2.isFinishing() || host2.isDestroyed()) return; host2.runOnUiThread(() -> {
										if (!isAdded() || s == null) return;
										if (com.xperia64.timidityae.JNIHandler.isActive()
												&& com.xperia64.timidityae.JNIHandler.mediaBackendFormat == com.xperia64.timidityae.JNIHandler.MediaFormat.FMT_TIMIDITY) {
											com.xperia64.timidityae.JNIHandler.resetAllChannelOverrides();
											android.content.Intent mixerIntent = new android.content.Intent(Constants.ta_rec);
											mixerIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_mixer_state_changed);
											com.xperia64.timidityae.util.AppBroadcast.send(appCtx, mixerIntent);
										}
										applyClearSongOverridesCount(0);
										Toast.makeText(s, R.string.sett_clear_song_overrides_done, Toast.LENGTH_SHORT).show();
									});
								}, "clear-song-overrides").start();
							})
							.setNegativeButton(android.R.string.cancel, null)
							.create();
					if (clearOverridesDialog != null && clearOverridesDialog.isShowing()) {
						try { clearOverridesDialog.dismiss(); } catch (Exception ignored) {}
					}
					clearOverridesDialog = confirm;
					confirm.setOnDismissListener(d -> {
						if (clearOverridesDialog == confirm) clearOverridesDialog = null;
					});
					confirm.show();
				});
			}, "count-song-overrides").start();
			return true;
		});
	}

	private void updateClearSongOverridesSummary() {
		if (clearSongOverridesPref == null || !isAdded() || getContext() == null) return;
		final android.content.Context appCtx = requireContext().getApplicationContext();
		new Thread(() -> {
			final int count = com.xperia64.timidityae.util.SongMixPresetStore.countSavedSongs(appCtx);
			final SettingsActivity host = s; if (host == null || host.isFinishing() || host.isDestroyed()) return; host.runOnUiThread(() -> applyClearSongOverridesCount(count));
		}, "count-song-overrides").start();
	}

	private void applyClearSongOverridesCount(int count) {
		if (clearSongOverridesPref == null || !isAdded() || getContext() == null) return;
		clearSongOverridesPref.setEnabled(count > 0);
		clearSongOverridesPref.setSummary(count > 0
				? getString(R.string.sett_clear_song_overrides_sum, count)
				: getString(R.string.sett_clear_song_overrides_empty));
	}

	private void updateLibrarySummary(Preference p) {
		if (!isAdded() || getContext() == null) return;
		String label = com.xperia64.timidityae.util.SoundfontVault.getLibraryLabel(requireContext());
		p.setSummary(label == null || label.isEmpty()
				? getString(R.string.sf_library_sum)
				: getString(R.string.sf_library) + ": " + label);
	}

	private void updateAllFilesSummary(Preference p) {
		if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) {
			p.setVisible(false);
			return;
		}
		boolean granted = Environment.isExternalStorageManager();
		p.setSummary(getString(granted ? R.string.sf_allfiles_on : R.string.sf_allfiles_off));
	}

	@Override
	public void onDestroyView() {
		if (extractDialog != null) {
			try { if (extractDialog.isShowing()) extractDialog.dismiss(); } catch (Exception ignored) {}
			extractDialog = null;
		}
		if (reinstallDialog != null && reinstallDialog.isShowing()) {
			try { reinstallDialog.dismiss(); } catch (Exception ignored) {}
		}
		reinstallDialog = null;
		if (clearOverridesDialog != null && clearOverridesDialog.isShowing()) {
			try { clearOverridesDialog.dismiss(); } catch (Exception ignored) {}
		}
		clearOverridesDialog = null;
		if (liveMidiDialog != null) {
			try { if (liveMidiDialog.isShowing()) liveMidiDialog.dismiss(); } catch (Exception ignored) {}
			liveMidiDialog = null;
		}
		if (s != null) {
			s.tmpItemScreen = null;
			s.tmpItemEdit = null;
		}
		super.onDestroyView();
	}

	@Override
	public void onDetach() {
		s = null;
		super.onDetach();
	}

	private void requestAllFilesAccess() {
		if (s == null || android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return;
		android.content.Intent i = new android.content.Intent(
				android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
				android.net.Uri.parse("package:" + s.getPackageName()));
		try {
			s.startActivity(i);
		} catch (Exception e) {
			try {
				s.startActivity(new android.content.Intent(
						android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
			} catch (Exception ignored) {
			}
		}
	}

	@Override
	public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {

	}

	/**
	 * Lenient parse for text preferences: a user can type anything into an
	 * EditTextPreference (audit G9). Invalid input falls back instead of
	 * throwing NumberFormatException on the preference callback.
	 */
	private static int parseIntOr(String value, int fallback) {
		if (value == null) return fallback;
		try {
			return Integer.parseInt(value.trim());
		} catch (NumberFormatException e) {
			return fallback;
		}
	}
}
