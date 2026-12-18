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

	@Override
	protected void onCreate(Bundle savedInstanceState) {
		ThemeController.applyActivityTheme(this);
		prefs = SettingsStorage.prefs(this); SettingsStorage.reloadSettings(this, getAssets());
		mFragmentManager = getSupportFragmentManager();
		if (savedInstanceState != null) {
			needRestart = savedInstanceState.getBoolean("needRestart", false);
			needUpdateSf = savedInstanceState.getBoolean("needUpdateSf", false);
			needBackendSwitch = savedInstanceState.getBoolean("needBackendSwitch", false);
			flushedOnExit = savedInstanceState.getBoolean("flushedOnExit", false);
			tmpSoundsDirty = savedInstanceState.getBoolean("tmpSoundsDirty", false);
			ArrayList<String> savedSounds = savedInstanceState.getStringArrayList("tmpSounds");
			if (savedSounds != null) {
				tmpSounds = savedSounds;
			}
			loadDispSettings = false;
		} else {
			tmpSounds = getIntent().getStringArrayListExtra("pendingSounds");
			tmpSoundsDirty = getIntent().getBooleanExtra("tmpSoundsDirty", false);
			needRestart = getIntent().getBooleanExtra("needRestart", false);
			needUpdateSf = getIntent().getBooleanExtra("needUpdateSf", false);
			needBackendSwitch = getIntent().getBooleanExtra("needBackendSwitch", false);
			loadDispSettings = getIntent().getBooleanExtra("returnToDisp", false);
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
		ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.settings_root), new OnApplyWindowInsetsListener() {
			@Override
			public WindowInsetsCompat onApplyWindowInsets(View v, WindowInsetsCompat insets) {
				Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()
						| WindowInsetsCompat.Type.displayCutout());
				toolbar.setPadding(bars.left, bars.top, bars.right, 0);
				container.setPadding(bars.left, 0, bars.right, bars.bottom);
				return insets;
			}
		});

		// prefs, mFragmentManager and saved state were initialized before super.onCreate()

		if (savedInstanceState == null) {
			FragmentTransaction tx = mFragmentManager.beginTransaction();
			tx.replace(R.id.settings_container, new RootPrefsFragment());
			tx.commit();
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
		outState.putBoolean("needRestart", needRestart);
		outState.putBoolean("needUpdateSf", needUpdateSf);
		outState.putBoolean("needBackendSwitch", needBackendSwitch);
		outState.putBoolean("flushedOnExit", flushedOnExit);
		outState.putBoolean("tmpSoundsDirty", tmpSoundsDirty);
		if (tmpSounds != null) {
			outState.putStringArrayList("tmpSounds", tmpSounds);
		}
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

	@Override protected void onDestroy() { if (settingsFinderDialog != null && settingsFinderDialog.isShowing()) { try { settingsFinderDialog.dismiss(); } catch (Exception ignored) {} } settingsFinderDialog = null; super.onDestroy(); } public void handleBackNavigation() {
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
		if (tmpSounds != null) next.putStringArrayListExtra("pendingSounds", new ArrayList<>(tmpSounds));
		next.putExtra("tmpSoundsDirty", tmpSoundsDirty);
		next.putExtra("needRestart", needRestart);
		next.putExtra("needUpdateSf", needUpdateSf);
		next.putExtra("needBackendSwitch", needBackendSwitch);
		flushedOnExit = true;
	}

	public void flushPendingChanges() {
		if (tmpSounds != null && tmpSoundsDirty) {
			try {
				prefs.edit().putString("tplusSoundfonts", ObjectSerializer.serialize(tmpSounds)).apply();
				tmpSoundsDirty = false;
			} catch (IOException e) {
				e.printStackTrace();
			}
		}
		SettingsStorage.reloadSettings(this, this.getAssets());
		final boolean doWrite = needUpdateSf;
		final boolean doRestart = needRestart;
		final boolean doBackendSwitch = needBackendSwitch;
		needUpdateSf = false;
		needRestart = false;
		needBackendSwitch = false;
		if (doWrite || doRestart) {
			final Context appCtx = getApplicationContext();
			final ArrayList<String> fontsSnapshot = tmpSounds != null
					? new ArrayList<>(tmpSounds)
					: SettingsStorage.getSoundfontList(appCtx);
			final String cfgPath = SettingsStorage.normalizeDir(SettingsStorage.dataFolder) + "timidity/timidity.cfg";
			CFG_EXECUTOR.execute(new Runnable() {
				@Override
				public void run() {
					if (doWrite && fontsSnapshot != null) {
						SettingsStorage.writeCfg(appCtx, cfgPath, fontsSnapshot);
					}
					if (doRestart) {
						Intent new_intent = new Intent();
						new_intent.setAction(Constants.msrv_rec);
						new_intent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_reload_libs);
						AppBroadcast.send(appCtx, new_intent);
					} else if (doBackendSwitch) {
						Intent switchIntent = new Intent();
						switchIntent.setAction(Constants.msrv_rec);
						switchIntent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_switch_backend);
						AppBroadcast.send(appCtx, switchIntent);
					}
				}
			});
		} else if (doBackendSwitch) {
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
		if (requestCode == 42) {
			if (resultCode == RESULT_OK && data != null && data.getData() != null) {
				Uri treeUri = data.getData();
				try {
					getContentResolver().takePersistableUriPermission(treeUri,
							Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
				} catch (SecurityException ignored) {
				}
				DocumentFileUtils.docFileDevice = treeUri;
				if (prefs != null) {
					prefs.edit().putString("doc_file_device_uri", treeUri.toString()).apply();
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
		if (l == null) return;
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
			tmpSoundsDirty = true;
			tmpSounds.clear();
			tmpSounds.addAll(l);
			try {
				prefs.edit().putString("tplusSoundfonts", ObjectSerializer.serialize(tmpSounds)).apply();
				tmpSoundsDirty = false;
			} catch (IOException e) {
				e.printStackTrace();
			}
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
