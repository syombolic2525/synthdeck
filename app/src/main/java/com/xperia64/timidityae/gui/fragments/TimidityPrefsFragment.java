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
import androidx.preference.CheckBoxPreference;
import androidx.preference.EditTextPreference;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.SeekBarPreference;
import android.util.SparseIntArray;
import android.widget.BaseAdapter;
import android.widget.Toast;

import com.xperia64.timidityae.R;
import com.xperia64.timidityae.SettingsActivity;
import com.xperia64.timidityae.gui.dialogs.FileBrowserDialog;
import com.xperia64.timidityae.gui.dialogs.SoundfontDialog;
import com.xperia64.timidityae.synth.EngineManager;
import com.xperia64.timidityae.synth.LiveMidiInput;
import com.xperia64.timidityae.synth.SynthesisEngine;
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.Globals;
import com.xperia64.timidityae.util.SettingsStorage;

import java.util.List;

/**
 * Created by xperia64 on 1/2/17.
 */

public class TimidityPrefsFragment extends PreferenceFragmentCompat {
	SettingsActivity s;

	// TiMidity++ Settings
	private CheckBoxPreference manTcfg; // Use manual timidity.cfg?
	private Preference sfPref; // Open soundfont manager
	private CheckBoxPreference psilence; // Preserve silence and beginning of midi
	private CheckBoxPreference unload; // Unload instruments
	private ListPreference resampMode; // Default resampling algorithm
	private ListPreference stereoMode; // Synth Mono, Downmixed Mono, or Stereo
	private ListPreference rates; // Audio rates
	private EditTextPreference volume; // Amplification. Default 70, max 800
	private EditTextPreference bufferSize; // Buffer size, in something. I use 192000 by default.
	private ListPreference verbosity;
	private ListPreference synthEngine; // TiMidity++ or FluidSynth (5B seam)
	private Preference liveMidiPref; // USB/BT MIDI keyboard (5B-1)

	// TiMidity++ DSP controls (rendered into timidity.cfg on the way back)
	private ListPreference dspPreset;
	private ListPreference dspReverb;
	private SeekBarPreference dspReverbLevel;
	private ListPreference dspChorus;
	private SeekBarPreference dspChorusLevel;
	private ListPreference dspDelay;
	private SeekBarPreference dspDelayMs;
	private SeekBarPreference dspPolyphony;
	private boolean applyingDspPreset = false;

	// Timidity AE Data Settings
	private Preference reinstallSoundfont;
	private Preference dataFoldPreference;
	private EditTextPreference manDataFolder;

	@Override
	public void onCreate(Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);
		s = (SettingsActivity) getActivity();
		// Load the preferences from an XML resource
		addPreferencesFromResource(R.xml.settings_tim);

		manTcfg = (CheckBoxPreference) findPreference("manualConfig");
		sfPref = findPreference("sfConfig");
		bindSoundfontLibraryPrefs();
		psilence = (CheckBoxPreference) findPreference("tplusSilKey");
		unload = (CheckBoxPreference) findPreference("tplusUnload");
		resampMode = (ListPreference) findPreference("tplusResamp");
		stereoMode = (ListPreference) findPreference("sdlChanValue");
		rates = (ListPreference) findPreference("tplusRate");
		volume = (EditTextPreference) findPreference("tplusVol");
		bufferSize = (EditTextPreference) findPreference("tplusBuff");
		verbosity = (ListPreference) findPreference("timidityVerbosity");

		reinstallSoundfont = findPreference("reSF");
		dataFoldPreference = findPreference("defData");
		manDataFolder = (EditTextPreference) findPreference("dataDir");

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
			rates.setDefaultValue(Integer.toString(AudioTrack.getNativeOutputSampleRate(AudioTrack.MODE_STREAM)));
			rates.setValue(s.prefs.getString("tplusRate", Integer.toString(AudioTrack.getNativeOutputSampleRate(AudioTrack.MODE_STREAM))));
		}

		manTcfg.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
			@Override
			public boolean onPreferenceChange(Preference arg0, Object arg1) {
				boolean manual = (Boolean) arg1;
				sfPref.setEnabled(!manual);
				s.needRestart = true;
				s.needUpdateSf = !manual;
				if (!manual) {
					s.needUpdateSf = true;
				}
				return true;
			}
		});

		sfPref.setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {

			@Override
			public boolean onPreferenceClick(Preference preference) {
				new SoundfontDialog().create(s.tmpSounds, s, s, s.getLayoutInflater(), s.prefs.getString("defaultPath", Environment.getExternalStorageDirectory().getPath()));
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
				if (!(resampMode.getValue()).equals(newValue)) {
					s.needRestart = true;
				}
				return true;
			}

		});

		stereoMode.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
			@Override
			public boolean onPreferenceChange(Preference preference, Object newValue) {
				if (!stereoMode.getValue().equals(newValue)) {
					s.needRestart = true;
					String stereo = (String) newValue;
					String sixteen = "16"; // s.bitMode.getValue();
					boolean sb = stereo == null || stereo.equals("2");
					boolean sxb = sixteen.equals("16");
					SparseIntArray mmm = SettingsStorage.validBuffers(SettingsStorage.validRates(sb, sxb), sb, sxb);
					if (mmm != null) {
						int minBuff = mmm.get(parseIntOr(rates.getValue(), 0));

						int buff = parseIntOr(bufferSize.getText(), 0);
						if (buff < minBuff) {
							s.prefs.edit().putString("tplusBuff", Integer.toString(minBuff)).commit();
							bufferSize.setText(Integer.toString(minBuff));
							Toast.makeText(s, getResources().getString(R.string.invalidbuff), Toast.LENGTH_SHORT).show();
							//((BaseAdapter) TimidityPrefsFragment.this.getPreferenceScreen().getRootAdapter()).notifyDataSetChanged();
							//((BaseAdapter) TimidityPrefsFragment.this.getPreferenceScreen().getRootAdapter()).notifyDataSetInvalidated();
						}
					}
				}
				return true;
			}
		});

		rates.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
			@Override
			public boolean onPreferenceChange(Preference preference, Object newValue) {
				if (!(rates.getValue()).equals(newValue)) {
					s.needRestart = true;
					String stereo = stereoMode.getValue();
					String sixteen = "16";// s.bitMode.getValue();
					boolean sb = stereo == null || stereo.equals("2");
					boolean sxb = sixteen.equals("16");
					SparseIntArray mmm = SettingsStorage.validBuffers(SettingsStorage.validRates(sb, sxb), sb, sxb);
					if (mmm != null) {
						int minBuff = mmm.get(parseIntOr((String) newValue, 0));

						int buff = parseIntOr(bufferSize.getText(), 0);
						if (buff < minBuff) {
							s.prefs.edit().putString("tplusBuff", Integer.toString(minBuff)).commit();
							bufferSize.setText(Integer.toString(minBuff));
							Toast.makeText(s, getResources().getString(R.string.invalidbuff), Toast.LENGTH_SHORT).show();
							//((BaseAdapter) TimidityPrefsFragment.this.getPreferenceScreen().getRootAdapter()).notifyDataSetChanged();
							//((BaseAdapter) TimidityPrefsFragment.this.getPreferenceScreen().getRootAdapter()).notifyDataSetInvalidated();
						}
					}
				}
				return true;
			}
		});

		volume.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
			@Override
			public boolean onPreferenceChange(Preference preference, Object newValue) {
				if (!volume.getText().equals(newValue)) {
					s.needRestart = true;
					String txt = (String) newValue;
					if (txt != null) {
						if (!txt.isEmpty()) {
							int volume = parseIntOr(txt, -1);
							if(volume < 0 || volume > 800)
							{
								Toast.makeText(s, "Invalid volume. Must be between 0 and 800", Toast.LENGTH_SHORT).show();
								return false;
							}
							return true;
						}
					}
					return false;
				}
				return true;
			}
		});

		bufferSize.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
			@Override
			public boolean onPreferenceChange(Preference preference, final Object newValue) {
				if (!bufferSize.getText().equals(newValue)) {
					s.needRestart = true;
					String txt = (String) newValue;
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
									s.prefs.edit().putString("tplusBuff", Integer.toString(minBuff)).commit();
									((EditTextPreference) preference).setText(Integer.toString(minBuff));
									Toast.makeText(s, getResources().getString(R.string.invalidbuff), Toast.LENGTH_SHORT).show();
									//((BaseAdapter) TimidityPrefsFragment.this.getPreferenceScreen().getRootAdapter()).notifyDataSetChanged();
									//((BaseAdapter) TimidityPrefsFragment.this.getPreferenceScreen().getRootAdapter()).notifyDataSetInvalidated();
									return false;
								}
							}
							return true;
						}
					}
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
				AlertDialog dialog = new AlertDialog.Builder(getActivity()).create();
				dialog.setTitle(getResources().getString(R.string.sett_resf_q));
				dialog.setMessage(getResources().getString(R.string.sett_resf_q_sum));
				dialog.setCancelable(true);
				dialog.setButton(DialogInterface.BUTTON_POSITIVE, getResources().getString(android.R.string.ok), new DialogInterface.OnClickListener() {
					public void onClick(DialogInterface dialog, int buttonId) {
						AsyncTask<Void, Void, Integer> task = new AsyncTask<Void, Void, Integer>() {
							ProgressDialog pd;
							@Override
							protected void onPreExecute() {
								pd = new ProgressDialog(s);
								pd.setTitle(getResources().getString(R.string.extract));
								pd.setMessage(getResources().getString(R.string.extract_sum));
								pd.setCancelable(false);
								pd.setIndeterminate(true);
								pd.show();
							}
							@Override
							protected Integer doInBackground(Void... arg0) {
								return Globals.extract8Rock(s);
							}
							@Override
							protected void onPostExecute(Integer result) {
								if (pd != null) {
									try {
										pd.dismiss();
									} catch (IllegalArgumentException ignored) {
										// The dialog's window is already gone (activity restarted).
									}
									if (result != 777) {
										Toast.makeText(s, getResources().getString(R.string.sett_resf_err), Toast.LENGTH_SHORT).show();
									} else {
										Toast.makeText(s, getResources().getString(R.string.extract_def), Toast.LENGTH_LONG).show();
									}
								}
							}
						};
						task.execute((Void[]) null);
					}
				});
				dialog.setButton(DialogInterface.BUTTON_NEGATIVE, getResources().getString(android.R.string.cancel), new DialogInterface.OnClickListener() {
					public void onClick(DialogInterface dialog, int buttonId) {}
				});
				dialog.show();
				return true;
			}
		});

		dataFoldPreference.setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
			public boolean onPreferenceClick(Preference preference) {
				s.needRestart = true;
				s.tmpItemEdit = manDataFolder;
				s.tmpItemScreen = getPreferenceScreen();
				new FileBrowserDialog().create(4, null, s, s, s.getLayoutInflater(), true, s.prefs.getString("dataDir", Environment.getExternalStorageDirectory().getAbsolutePath()), getResources().getString(R.string.fb_add));
				return true;
			}
		});

		manDataFolder.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
			@Override
			public boolean onPreferenceChange(Preference preference, Object newValue) {
				if (!(manDataFolder.getText()).equals(newValue)) {
					s.needRestart = true;
				}
				return true;
			}
		});

		setupDspPrefs();
	}

	/**
	 * Wires the DSP page. Each control is an ordinary preference; the values are
	 * written into the generated timidity.cfg (as "#extension opt --..." lines),
	 * so the engine applies them the next time it reloads its configuration.
	 */
	private void setupDspPrefs() {
		dspPreset = (ListPreference) findPreference(Constants.sett_dsp_preset);
		dspReverb = (ListPreference) findPreference(Constants.sett_dsp_reverb);
		dspReverbLevel = (SeekBarPreference) findPreference(Constants.sett_dsp_reverb_level);
		dspChorus = (ListPreference) findPreference(Constants.sett_dsp_chorus);
		dspChorusLevel = (SeekBarPreference) findPreference(Constants.sett_dsp_chorus_level);
		dspDelay = (ListPreference) findPreference(Constants.sett_dsp_delay);
		dspDelayMs = (SeekBarPreference) findPreference(Constants.sett_dsp_delay_ms);
		dspPolyphony = (SeekBarPreference) findPreference(Constants.sett_dsp_polyphony);
		if (dspPreset == null || dspReverb == null || dspReverbLevel == null
				|| dspChorus == null || dspChorusLevel == null || dspDelay == null
				|| dspDelayMs == null || dspPolyphony == null) {
			return;
		}

		Preference.OnPreferenceChangeListener markCustom = new Preference.OnPreferenceChangeListener() {
			@Override
			public boolean onPreferenceChange(Preference preference, Object newValue) {
				if (!applyingDspPreset) {
					dspPreset.setValue("5"); // Custom
				}
				s.needRestart = true;
				s.needUpdateSf = true;
				return true;
			}
		};
		dspReverb.setOnPreferenceChangeListener(markCustom);
		dspReverbLevel.setOnPreferenceChangeListener(markCustom);
		dspChorus.setOnPreferenceChangeListener(markCustom);
		dspChorusLevel.setOnPreferenceChangeListener(markCustom);
		dspDelay.setOnPreferenceChangeListener(markCustom);
		dspDelayMs.setOnPreferenceChangeListener(markCustom);
		dspPolyphony.setOnPreferenceChangeListener(markCustom);

		dspPreset.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
			@Override
			public boolean onPreferenceChange(Preference preference, Object newValue) {
				int kind;
				try {
					kind = Integer.parseInt((String) newValue);
				} catch (NumberFormatException e) {
					return true;
				}
				if (kind < 0 || kind > 4) {
					return true; // Custom: leave the sliders alone
				}
				// reverb, reverb level, chorus, chorus level, delay, delay ms, polyphony
				final int[][] presets = {
						{3, 0, 1, 0, 0, 12, 0},    // Engine default
						{0, 0, 0, 0, 0, 12, 0},    // Dry
						{3, 100, 1, 45, 0, 12, 0}, // Hall
						{3, 55, 1, 20, 0, 12, 0},  // Chamber
						{3, 80, 2, 60, 3, 12, 0},  // Wide
				};
				int[] v = presets[kind];
				applyingDspPreset = true;
				try {
					dspReverb.setValue(Integer.toString(v[0]));
					dspReverbLevel.setValue(v[1]);
					dspChorus.setValue(Integer.toString(v[2]));
					dspChorusLevel.setValue(v[3]);
					dspDelay.setValue(Integer.toString(v[4]));
					dspDelayMs.setValue(v[5]);
					dspPolyphony.setValue(v[6]);
				} finally {
					applyingDspPreset = false;
				}
				s.needRestart = true;
				s.needUpdateSf = true;
				return true;
			}
		});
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
				SynthesisEngine engine = EngineManager.byId(String.valueOf(value));
				if (engine == null || !engine.isAvailable()) {
					Toast.makeText(s, R.string.synth_engine_unavailable, Toast.LENGTH_SHORT).show();
					return false;
				}
				updateSynthEngineSummary(String.valueOf(value));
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
		if (liveMidiPref == null) return;
		LiveMidiInput live = LiveMidiInput.current();
		liveMidiPref.setSummary(live == null ? getString(R.string.live_midi_sum)
				: getString(R.string.live_midi_listening, live.deviceName()));
	}

	private void showLiveMidiPicker() {
		if (s == null) return;
		SynthesisEngine active = EngineManager.active(s);
		if (active == null || !active.supportsLiveMidi()) {
			Toast.makeText(s, R.string.live_midi_needs_fluidsynth, Toast.LENGTH_LONG).show();
			return;
		}
		if (!LiveMidiInput.canScanBluetooth(s)) {
			requestPermissions(new String[]{"android.permission.BLUETOOTH_CONNECT"}, REQ_BT_MIDI);
			return;
		}
		final List<MidiDeviceInfo> devices;
		try {
			devices = LiveMidiInput.devices(s);
		} catch (SecurityException e) {
			Toast.makeText(s, R.string.live_midi_bt_denied, Toast.LENGTH_LONG).show();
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
								if (s == null) return;
								s.runOnUiThread(new Runnable() {
									@Override
									public void run() {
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
		b.show();
	}

	@Override
	public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
		super.onRequestPermissionsResult(code, permissions, results);
		if (code == REQ_BT_MIDI) showLiveMidiPicker();
	}

	@Override
	public void onResume() {
		super.onResume();
		if (!isAdded()) return;
		Preference lib = findPreference("sfLibrary");
		if (lib != null) updateLibrarySummary(lib);
		Preference allFiles = findPreference("sfAllFiles");
		if (allFiles != null) updateAllFilesSummary(allFiles);
	}

	private void updateLibrarySummary(Preference p) {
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

	private void requestAllFilesAccess() {
		if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return;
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
