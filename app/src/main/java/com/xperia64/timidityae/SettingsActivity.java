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
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.MenuItem;
import android.view.View;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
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

@SuppressLint("CommitPrefEdits")
public class SettingsActivity extends AppCompatActivity implements FileBrowserDialogListener, SoundfontDialogListener {

	public ArrayList<String> tmpSounds;

	public boolean needRestart = false;
	public boolean needUpdateSf = false;
	private boolean flushedOnExit = false;

	public SharedPreferences prefs;
	public FragmentManager mFragmentManager;

	public EditTextPreference tmpItemEdit;
	public PreferenceScreen tmpItemScreen;

	public static String ROOT_PREFS = "RootPreferences";
	public static String DISP_PREFS = "DispPreferences";
	public static String TIM_PREFS = "TimPreferences";
	public static String SOX_PREFS = "SoXPreferences";

	public boolean loadDispSettings = false;

	@Override
	protected void onCreate(Bundle savedInstanceState) {
		ThemeController.applyActivityTheme(this);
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

		prefs = SettingsStorage.prefs(this);
		mFragmentManager = getSupportFragmentManager();
		needRestart = getIntent().getBooleanExtra("needRestart", false);
		needUpdateSf = getIntent().getBooleanExtra("needUpdateSf", false);
		loadDispSettings = getIntent().getBooleanExtra("returnToDisp", false);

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
	public boolean onOptionsItemSelected(MenuItem item) {
		if (item.getItemId() == android.R.id.home) {
			handleBackNavigation();
			return true;
		}
		return super.onOptionsItemSelected(item);
	}

	@Override
	protected void onPause() {
		super.onPause();
		if (!isChangingConfigurations() && !flushedOnExit && (needUpdateSf || needRestart)) {
			flushPendingChanges();
		}
	}

	public void handleBackNavigation() {
		if (mFragmentManager.getBackStackEntryCount() > 0) {
			mFragmentManager.popBackStack();
			return;
		}
		flushPendingChanges();
		flushedOnExit = true;
		setResult(3, new Intent());
		finish();
	}

	public void flushPendingChanges() {
		if (tmpSounds != null) {
			try {
				prefs.edit().putString("tplusSoundfonts", ObjectSerializer.serialize(tmpSounds)).commit();
			} catch (IOException e) {
				e.printStackTrace();
			}
		}
		SettingsStorage.reloadSettings(this, this.getAssets());
		if (needUpdateSf && tmpSounds != null) {
			SettingsStorage.writeCfg(SettingsActivity.this, SettingsStorage.dataFolder + "/timidity/timidity.cfg", tmpSounds);
			needUpdateSf = false;
		}
		if (needRestart) {
			needRestart = false;
			Intent new_intent = new Intent();
			new_intent.setAction(Constants.msrv_rec);
			new_intent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_reload_libs);
			AppBroadcast.send(SettingsActivity.this, new_intent);
		}
	}

	@Override
	public void setItem(String path, int type) {
		if (path != null && !path.isEmpty()) {
			switch (type) {
				case 3:
					prefs.edit().putString("defaultPath", path).commit();
					if (tmpItemEdit != null) tmpItemEdit.setText(path);
					SettingsStorage.homeFolder = path;
					break;
				case 4:
					prefs.edit().putString("dataDir", path).commit();
					if (tmpItemEdit != null) tmpItemEdit.setText(path);
					break;
				case 5:
					break;
			}
			return;
		}
		Toast.makeText(this, getResources().getString(R.string.invalidfold), Toast.LENGTH_SHORT).show();
	}

	@RequiresApi(api = Build.VERSION_CODES.KITKAT)
	@Override
	protected void onActivityResult(int requestCode, int resultCode, Intent data) {
		super.onActivityResult(requestCode, resultCode, data);
		if (SoundfontVault.handleActivityResult(this, requestCode, resultCode, data)) {
			return;
		}
		if (requestCode == 42) {
			if (resultCode == RESULT_OK && data != null && data.getData() != null) {
				Uri treeUri = data.getData();
				getContentResolver().takePersistableUriPermission(treeUri,
						Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
				DocumentFileUtils.docFileDevice = treeUri;
			} else {
				DocumentFileUtils.docFileDevice = null;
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
		if (l.size() == tmpSounds.size()) {
			for (int i = 0; i < l.size(); i++) {
				if (!l.get(i).equals(tmpSounds.get(i))) {
					needRestart = true;
					needUpdateSf = true;
					break;
				}
			}
		} else {
			needRestart = true;
			needUpdateSf = true;
		}
		if (needUpdateSf) {
			tmpSounds.clear();
			tmpSounds.addAll(l);
			try {
				prefs.edit().putString("tplusSoundfonts", ObjectSerializer.serialize(tmpSounds)).commit();
			} catch (IOException e) {
				e.printStackTrace();
			}
			SettingsStorage.writeCfg(SettingsActivity.this,
					SettingsStorage.dataFolder + "/timidity/timidity.cfg", tmpSounds);
		}
	}
}
