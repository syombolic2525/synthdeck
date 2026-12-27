/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.MenuItem;
import android.view.View;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.RequiresApi;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.OnApplyWindowInsetsListener;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;
import androidx.preference.EditTextPreference;
import androidx.preference.PreferenceScreen;

import com.google.android.material.appbar.MaterialToolbar;
import com.xperia64.timidityae.gui.dialogs.FileBrowserDialog.FileBrowserDialogListener;
import com.xperia64.timidityae.gui.dialogs.SoundfontDialog.SoundfontDialogListener;
import com.xperia64.timidityae.gui.fragments.RootPrefsFragment;
import com.xperia64.timidityae.util.AppBroadcast;
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.DocumentFileUtils;
import com.xperia64.timidityae.util.ObjectSerializer;
import com.xperia64.timidityae.util.SettingsStorage;
import com.xperia64.timidityae.util.SoundfontVault;
import com.xperia64.timidityae.util.ThemeController;

import java.io.IOException;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@SuppressLint("CommitPrefEdits")
public class SettingsActivity extends AppCompatActivity implements FileBrowserDialogListener, SoundfontDialogListener {

	private static final ExecutorService CFG_EXECUTOR = Executors.newSingleThreadExecutor();

	public ArrayList<String> tmpSounds;
	public boolean tmpSoundsDirty = false;

	public boolean needRestart = false;
	public boolean needUpdateSf = false;
	public boolean needBackendSwitch = false;
	private boolean flushedOnExit = false;

	public SharedPreferences prefs;
	public FragmentManager mFragmentManager;

	public EditTextPreference tmpItemEdit;
	public PreferenceScreen tmpItemScreen;

	public static String ROOT_PREFS = "RootPreferences";
	public static String DISP_PREFS = "DispPreferences";
	public static String TIM_PREFS = "TimPreferences";
	public static String SOX_PREFS = "SoXPreferences";

	public boolean loadDispSettings = false; private androidx.appcompat.app.AlertDialog settingsFinderDialog;

	@Override
	protected void attachBaseContext(Context newBase) {
		super.attachBaseContext(SettingsStorage.wrapFontScaleContext(newBase));
	}

	/** Minimal key-value abstraction backed by Bundle/Intent in production and in-memory maps in JVM tests. */
	interface StateStore {
		boolean contains(String key);
		String getString(String key, String def);
		boolean getBoolean(String key, boolean def);
		ArrayList<String> getStringArrayList(String key);
		void putString(String key, String value);
		void putBoolean(String key, boolean value);
		void putStringArrayList(String key, ArrayList<String> value);
	}

	static StateStore wrapBundle(final Bundle b) {
		return new StateStore() {
			@Override public boolean contains(String key) { return b != null && b.containsKey(key); }
			@Override public String getString(String key, String def) { return b != null ? b.getString(key, def) : def; }
			@Override public boolean getBoolean(String key, boolean def) { return b != null ? b.getBoolean(key, def) : def; }
			@Override public ArrayList<String> getStringArrayList(String key) { return b != null ? b.getStringArrayList(key) : null; }
			@Override public void putString(String key, String value) { if (b != null) b.putString(key, value); }
			@Override public void putBoolean(String key, boolean value) { if (b != null) b.putBoolean(key, value); }
			@Override public void putStringArrayList(String key, ArrayList<String> value) { if (b != null) b.putStringArrayList(key, value); }
		};
	}

	static StateStore wrapIntent(final Intent i) {
		return new StateStore() {
			@Override public boolean contains(String key) { return i != null && i.hasExtra(key); }
			@Override public String getString(String key, String def) {
				if (i == null || !i.hasExtra(key)) return def;
				return i.getStringExtra(key);
			}
			@Override public boolean getBoolean(String key, boolean def) { return i != null ? i.getBooleanExtra(key, def) : def; }
			@Override public ArrayList<String> getStringArrayList(String key) { return i != null ? i.getStringArrayListExtra(key) : null; }
			@Override public void putString(String key, String value) { if (i != null) i.putExtra(key, value); }
			@Override public void putBoolean(String key, boolean value) { if (i != null) i.putExtra(key, value); }
			@Override public void putStringArrayList(String key, ArrayList<String> value) { if (i != null) i.putStringArrayListExtra(key, value); }
		};
	}

	/** Snapshot of pending reload/rollback flags consumed when SettingsActivity flushes changes. */
	static final class FlushPlan {
		final boolean doWrite;
		final boolean doRestart;
		final boolean doBackendSwitch;
		final boolean attachRollback;
		final String initialSoundfontsRaw;
		final boolean initialManualConfig;

		FlushPlan(boolean doWrite, boolean doRestart, boolean doBackendSwitch,
				  boolean attachRollback, String initialSoundfontsRaw, boolean initialManualConfig) {
			this.doWrite = doWrite;
			this.doRestart = doRestart;
			this.doBackendSwitch = doBackendSwitch;
			this.attachRollback = attachRollback;
			this.initialSoundfontsRaw = initialSoundfontsRaw;
			this.initialManualConfig = initialManualConfig;
		}
	}

	private String initialSoundfontsRaw;
	private boolean initialManualConfig;
	private boolean soundfontsModified = false;

	static boolean shouldSendRollbackExtras(boolean doRestart, boolean doWrite, boolean soundfontsModified, String initialSoundfontsRaw) {
		return doRestart && (doWrite || soundfontsModified) && initialSoundfontsRaw != null;
	}

	void restoreFromSavedState(StateStore savedState, String prefSoundfonts, boolean prefManualConfig) {
		initialSoundfontsRaw = savedState.getString("initialSoundfontsRaw", prefSoundfonts);
		initialManualConfig = savedState.getBoolean("initialManualConfig", prefManualConfig);
		soundfontsModified = savedState.getBoolean("soundfontsModified", false);
		needRestart = savedState.getBoolean("needRestart", false);
		needUpdateSf = savedState.getBoolean("needUpdateSf", false);
		needBackendSwitch = savedState.getBoolean("needBackendSwitch", false);
		flushedOnExit = savedState.getBoolean("flushedOnExit", false);
		tmpSoundsDirty = savedState.getBoolean("tmpSoundsDirty", false);
		ArrayList<String> savedSounds = savedState.getStringArrayList("tmpSounds");
		if (savedSounds != null) {
			tmpSounds = savedSounds;
		}
		loadDispSettings = false;
	}

	void restoreFromLaunchIntent(StateStore launchExtras, String prefSoundfonts, boolean prefManualConfig) {
		initialSoundfontsRaw = launchExtras.contains("initialSoundfontsRaw")
				? launchExtras.getString("initialSoundfontsRaw", prefSoundfonts)
				: prefSoundfonts;
		initialManualConfig = launchExtras.contains("initialManualConfig")
				? launchExtras.getBoolean("initialManualConfig", false)
				: prefManualConfig;
		soundfontsModified = launchExtras.getBoolean("soundfontsModified", false);
		tmpSounds = launchExtras.getStringArrayList("pendingSounds");
		tmpSoundsDirty = launchExtras.getBoolean("tmpSoundsDirty", false);
		needRestart = launchExtras.getBoolean("needRestart", false);
		needUpdateSf = launchExtras.getBoolean("needUpdateSf", false);
		needBackendSwitch = launchExtras.getBoolean("needBackendSwitch", false);
		loadDispSettings = launchExtras.getBoolean("returnToDisp", false);
	}

	void saveToInstanceState(StateStore outState) {
		outState.putString("initialSoundfontsRaw", initialSoundfontsRaw);
		outState.putBoolean("initialManualConfig", initialManualConfig);
		outState.putBoolean("soundfontsModified", soundfontsModified);
		outState.putBoolean("needRestart", needRestart);
		outState.putBoolean("needUpdateSf", needUpdateSf);
		outState.putBoolean("needBackendSwitch", needBackendSwitch);
		outState.putBoolean("flushedOnExit", flushedOnExit);
		outState.putBoolean("tmpSoundsDirty", tmpSoundsDirty);
		if (tmpSounds != null) {
			outState.putStringArrayList("tmpSounds", new ArrayList<>(tmpSounds));
		}
	}

	void writeForwardedExtras(StateStore next) {
		if (tmpSounds != null) next.putStringArrayList("pendingSounds", new ArrayList<>(tmpSounds));
		next.putString("initialSoundfontsRaw", initialSoundfontsRaw);
		next.putBoolean("initialManualConfig", initialManualConfig);
		next.putBoolean("soundfontsModified", soundfontsModified);
		next.putBoolean("tmpSoundsDirty", tmpSoundsDirty);
		next.putBoolean("needRestart", needRestart);
		next.putBoolean("needUpdateSf", needUpdateSf);
		next.putBoolean("needBackendSwitch", needBackendSwitch);
		flushedOnExit = true;
	}

	boolean applySoundfontListChange(ArrayList<String> l, SharedPreferences targetPrefs) {
		if (l == null) return false;
		if (tmpSounds == null) tmpSounds = new ArrayList<>();
		boolean changed = false;
		if (l.size() == tmpSounds.size()) {
			for (int i = 0; i < l.size(); i++) {
				if (!l.get(i).equals(tmpSounds.get(i))) {
					changed = true;
					break;
				}
			}
		} else {
			changed = true;
		}
		if (changed) {
			needRestart = true;
			needUpdateSf = false;
			soundfontsModified = true;
			tmpSoundsDirty = true;
			tmpSounds.clear();
			tmpSounds.addAll(l);
			if (targetPrefs != null) {
				try {
					targetPrefs.edit().putString(Constants.sett_soundfonts, ObjectSerializer.serialize(tmpSounds)).apply();
					tmpSoundsDirty = false;
				} catch (IOException e) {
					e.printStackTrace();
				}
			}
		}
		return changed;
	}

	FlushPlan consumePendingChangesForFlush(SharedPreferences targetPrefs) {
		if (tmpSounds != null && tmpSoundsDirty && targetPrefs != null) {
			try {
				targetPrefs.edit().putString(Constants.sett_soundfonts, ObjectSerializer.serialize(tmpSounds)).apply();
				tmpSoundsDirty = false;
			} catch (IOException e) {
				e.printStackTrace();
			}
		}
		final boolean doWrite = needUpdateSf;
		final boolean doRollback = doWrite || soundfontsModified;
		final boolean doRestart = needRestart;
		final boolean doBackendSwitch = needBackendSwitch;
		final boolean attachRollback = shouldSendRollbackExtras(doRestart, doWrite, doRollback && !doWrite, initialSoundfontsRaw);
		needUpdateSf = false;
		soundfontsModified = false;
		needRestart = false;
		needBackendSwitch = false;
		return new FlushPlan(doWrite, doRestart, doBackendSwitch, attachRollback, initialSoundfontsRaw, initialManualConfig);
	}

	static void populateReloadIntentExtras(StateStore outIntent, FlushPlan plan) {
		if (plan.attachRollback) {
			outIntent.putString(Constants.msrv_prev_soundfonts, plan.initialSoundfontsRaw);
			outIntent.putBoolean(Constants.msrv_prev_manual_cfg, plan.initialManualConfig);
		}
	}

	@Override
	protected void onCreate(Bundle savedInstanceState) {
		ThemeController.applyActivityTheme(this);
		prefs = SettingsStorage.prefs(this); SettingsStorage.reloadSettings(this, getAssets());
		mFragmentManager = getSupportFragmentManager();
		String prefSf = prefs.getString(Constants.sett_soundfonts, "");
		boolean prefMan = prefs.getBoolean(Constants.sett_man_config, false);
		if (savedInstanceState != null) {
			restoreFromSavedState(wrapBundle(savedInstanceState), prefSf, prefMan);
		} else {
			restoreFromLaunchIntent(wrapIntent(getIntent()), prefSf, prefMan);
		}
		super.onCreate(savedInstanceState);
		WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
		setContentView(R.layout.activity_settings);

		final MaterialToolbar toolbar = findViewById(R.id.settings_toolbar);
		setSupportActionBar(toolbar);

		if (getSupportActionBar() != null) {
			getSupportActionBar().setDisplayHomeAsUpEnabled(true);
		}
		toolbar.setNavigationOnClickListener(new View.OnClickListener() {
			@Override
			public void onClick(View v) {
				handleBackNavigation();
			}
		});

		final View container = findViewById(R.id.settings_container);
		final View sectionScroll = findViewById(R.id.sectionScroll);
		ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.settings_root), new OnApplyWindowInsetsListener() {
			@Override
			public WindowInsetsCompat onApplyWindowInsets(View v, WindowInsetsCompat insets) {
				Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()
						| WindowInsetsCompat.Type.displayCutout());
				toolbar.setPadding(bars.left, bars.top, bars.right, 0);
				if (sectionScroll != null) {
					sectionScroll.setPadding(bars.left, 0, bars.right, 0);
				}
				container.setPadding(bars.left, 0, bars.right, bars.bottom);
				return insets;
			}
		});

		// prefs, mFragmentManager and saved state were initialized before super.onCreate()

		if (savedInstanceState == null) {
			FragmentTransaction tx = mFragmentManager.beginTransaction();
			tx.replace(R.id.settings_container, new RootPrefsFragment());
			tx.commit();
			if (getIntent() != null && getIntent().getBooleanExtra("open_effects_prefs", false)) {
				mFragmentManager.beginTransaction()
						.setTransition(FragmentTransaction.TRANSIT_FRAGMENT_FADE)
						.replace(R.id.settings_container, new com.xperia64.timidityae.gui.fragments.EffectsPrefsFragment())
						.addToBackStack(ROOT_PREFS)
						.commit();
			}
		}

		getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
			@Override
			public void handleOnBackPressed() {
				handleBackNavigation();
			}
		});
	}

	@Override
	protected void onSaveInstanceState(@NonNull Bundle outState) {
		super.onSaveInstanceState(outState);
		saveToInstanceState(wrapBundle(outState));
	}

	@Override
	public boolean onCreateOptionsMenu(android.view.Menu menu) {
        menu.add(R.string.settings_find).setIcon(R.drawable.ic_studio_find)
                .setOnMenuItemClickListener(item -> {
                    if (settingsFinderDialog != null && settingsFinderDialog.isShowing()) { try { settingsFinderDialog.dismiss(); } catch (Exception ignored) {} } settingsFinderDialog = new com.xperia64.timidityae.gui.fragments.SettingsFinder(this).show();
                    return true;
                }).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
		if (item.getItemId() == android.R.id.home) {
			handleBackNavigation();
			return true;
		}
		return super.onOptionsItemSelected(item);
	}

	@Override
	protected void onStop() {
		super.onStop();
		if (!isChangingConfigurations() && !flushedOnExit) {
			if (needUpdateSf || needRestart || needBackendSwitch) {
				flushPendingChanges();
			} else {
				SettingsStorage.reloadSettings(this, this.getAssets());
			}
		}
	}

	@Override protected void onDestroy() { if (settingsFinderDialog != null && settingsFinderDialog.isShowing()) { try { settingsFinderDialog.dismiss(); } catch (Exception ignored) {} } settingsFinderDialog = null; if (isFinishing()) { com.xperia64.timidityae.util.SynthDeckFolderSetup.clearPendingCallback(); com.xperia64.timidityae.util.MidiFolderVault.clearPendingCallback(); } super.onDestroy(); } public void handleBackNavigation() {
		if (mFragmentManager.getBackStackEntryCount() > 0) {
			mFragmentManager.popBackStack();
			return;
		}
		flushPendingChanges();
		flushedOnExit = true;
		setResult(3, new Intent());
		finish();
	}

	public void forwardPendingSettings(Intent next) {
		writeForwardedExtras(wrapIntent(next));
	}

	public void flushPendingChanges() {
		final FlushPlan plan = consumePendingChangesForFlush(prefs);
		SettingsStorage.reloadSettings(this, this.getAssets());
		if (plan.doWrite || plan.doRestart) {
			final Context appCtx = getApplicationContext();
			final ArrayList<String> fontsSnapshot = tmpSounds != null
					? new ArrayList<>(tmpSounds)
					: SettingsStorage.getSoundfontList(appCtx);
			final String cfgPath = SettingsStorage.normalizeDir(SettingsStorage.dataFolder) + "timidity/timidity.cfg";
			CFG_EXECUTOR.execute(new Runnable() {
				@Override
				public void run() {
					if (plan.doWrite && fontsSnapshot != null) {
						SettingsStorage.writeCfg(appCtx, cfgPath, fontsSnapshot);
					}
					if (plan.doRestart) {
						Intent new_intent = new Intent();
						new_intent.setAction(Constants.msrv_rec);
						new_intent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_reload_libs);
						populateReloadIntentExtras(wrapIntent(new_intent), plan);
						AppBroadcast.send(appCtx, new_intent);
					} else if (plan.doBackendSwitch) {
						Intent switchIntent = new Intent();
						switchIntent.setAction(Constants.msrv_rec);
						switchIntent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_switch_backend);
						AppBroadcast.send(appCtx, switchIntent);
					}
				}
			});
		} else if (plan.doBackendSwitch) {
			Intent switchIntent = new Intent();
			switchIntent.setAction(Constants.msrv_rec);
			switchIntent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_switch_backend);
			AppBroadcast.send(getApplicationContext(), switchIntent);
		}
	}

	@Override
	public void setItem(String path, int type) {
		if (path != null && !path.isEmpty()) {
			switch (type) {
				case 3:
					prefs.edit().putString("defaultPath", path).apply();
					if (tmpItemEdit != null) tmpItemEdit.setText(path);
					SettingsStorage.homeFolder = path;
					break;
				case 4:
					prefs.edit().putString("dataDir", path).apply(); SettingsStorage.dataFolder = SettingsStorage.normalizeDir(path);
					if (tmpItemEdit != null) tmpItemEdit.setText(path);
					needRestart = true;
					if (!SettingsStorage.manualConfig) needUpdateSf = true;
					break;
				case 5:
					break;
			}
			return;
		}
		Toast.makeText(this, getResources().getString(R.string.invalidfold), Toast.LENGTH_SHORT).show();
	}

	@Override
	protected void onActivityResult(int requestCode, int resultCode, Intent data) {
		super.onActivityResult(requestCode, resultCode, data);
		if (SoundfontVault.handleActivityResult(this, requestCode, resultCode, data)) {
			return;
		}
		if (com.xperia64.timidityae.util.MidiFolderVault.handleActivityResult(this, requestCode, resultCode, data)) {
			return;
		}
		if (com.xperia64.timidityae.util.SynthDeckFolderSetup.handleActivityResult(this, requestCode, resultCode, data)) {
			return;
		}
		if (requestCode == 42) {
			if (resultCode == RESULT_OK && data != null && data.getData() != null) {
				Uri treeUri = data.getData();
				try {
					getContentResolver().takePersistableUriPermission(treeUri,
							Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
					DocumentFileUtils.docFileDevice = treeUri;
					if (prefs != null) {
						prefs.edit().putString("doc_file_device_uri", treeUri.toString()).apply();
					}
				} catch (SecurityException e) {
					Toast.makeText(this, getResources().getString(R.string.invalidfold), Toast.LENGTH_SHORT).show();
				}
			} else {
				// Keep existing grant when picker is cancelled.
			}
		}
	}

	@Override
	public void write() {
	}

	@Override
	public void ignore() {
	}

	@Override
	public void writeSoundfonts(ArrayList<String> l) {
		if (applySoundfontListChange(l, prefs)) {
			final Context appCtx = getApplicationContext();
			final ArrayList<String> snapshot = new ArrayList<>(tmpSounds);
			final String cfgPath = SettingsStorage.normalizeDir(SettingsStorage.dataFolder) + "timidity/timidity.cfg";
			CFG_EXECUTOR.execute(new Runnable() {
				@Override
				public void run() {
					SettingsStorage.writeCfg(appCtx, cfgPath, snapshot);
				}
			});
		}
	}
}
