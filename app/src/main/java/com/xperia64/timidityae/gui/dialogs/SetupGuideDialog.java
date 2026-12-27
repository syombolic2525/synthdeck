/*******************************************************************************
 * Copyright (C) 2026 SynthDeck contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui.dialogs;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.util.Globals;
import com.xperia64.timidityae.util.MidiFolderVault;
import com.xperia64.timidityae.util.SettingsStorage;
import com.xperia64.timidityae.util.SoundfontVault;
import com.xperia64.timidityae.util.SynthDeckFolderSetup;

import java.util.ArrayList;

/**
 * First-run and on-demand setup guide covering:
 * <ol>
 *   <li>Creating/registering {@code SynthDeck/{midi,soundfonts,playlists}} via SAF</li>
 *   <li>Registering external SoundFonts (.sf2 / .sf3 / .cfg)</li>
 *   <li>Acquiring CFG Studio reference data ({@code data030403.zip} and optional {@code Sc88pro.imd})</li>
 * </ol>
 */
public final class SetupGuideDialog {
	public interface HostCallbacks {
		void onFolderChanged();
		void onOpenSoundfonts();
		void onCfgStudioSaved(String uri, boolean use);
	}

	private SetupGuideDialog() {
	}

	public static AlertDialog show(AppCompatActivity host, HostCallbacks callbacks) {
		if (host == null || host.isFinishing() || host.isDestroyed()) return null;
		SynthDeckFolderSetup.markGuideShown(host);

		View root = host.getLayoutInflater().inflate(R.layout.setup_guide_dialog, null);
		TextView folderStatus = root.findViewById(R.id.setupFolderStatus);
		TextView sfStatus = root.findViewById(R.id.setupSfStatus);
		Button createFolders = root.findViewById(R.id.setupCreateFolders);
		Button pickExistingMidi = root.findViewById(R.id.setupPickExistingMidi);
		Button openSfManager = root.findViewById(R.id.setupOpenSfManager);
		Button cfgSite = root.findViewById(R.id.setupCfgSite);
		Button openCfgStudio = root.findViewById(R.id.setupOpenCfgStudio);

		AlertDialog dialog = new MaterialAlertDialogBuilder(host)
				.setTitle(R.string.setup_guide_title)
				.setView(root)
				.setPositiveButton(R.string.setup_guide_close, null)
				.create();

		Runnable refreshStatus = () -> {
			if (host.isFinishing() || host.isDestroyed() || !dialog.isShowing()) return;
			if (MidiFolderVault.hasFolder(host)) {
				String label = MidiFolderVault.getLabel(host);
				folderStatus.setText(host.getString(R.string.setup_guide_folder_set, label));
			} else {
				folderStatus.setText(R.string.setup_guide_folder_unset);
			}

			int externalCount = countExternalSoundfonts(host);
			if (externalCount > 0) {
				sfStatus.setText(host.getString(R.string.setup_guide_sf_count, externalCount));
			} else if (SoundfontVault.hasLibrary(host)) {
				sfStatus.setText(R.string.setup_guide_sf_library_ready);
			} else {
				sfStatus.setText(R.string.setup_guide_sf_builtin_only);
			}
		};

		createFolders.setOnClickListener(v -> SynthDeckFolderSetup.launchSetupPicker(host, result -> {
			if (result != null && result.success && callbacks != null) {
				callbacks.onFolderChanged();
			}
			refreshStatus.run();
		}));

		pickExistingMidi.setOnClickListener(v -> MidiFolderVault.launchFolderPicker(host, () -> {
			if (callbacks != null) callbacks.onFolderChanged();
			refreshStatus.run();
		}));

		openSfManager.setOnClickListener(v -> {
			if (callbacks != null) {
				dialog.dismiss();
				callbacks.onOpenSoundfonts();
			}
		});

		cfgSite.setOnClickListener(v -> openExternalUrl(host, CfgStudioDialog.VOLUME_DATA_PAGE_URL));

		openCfgStudio.setOnClickListener(v -> {
			if (host.isFinishing() || host.isDestroyed()) return;
			v.setEnabled(false);
			v.postDelayed(() -> v.setEnabled(true), 500);
			ArrayList<String> current = new ArrayList<>(SettingsStorage.getSoundfontList(host));
			new CfgStudioDialog(host, current, (uri, use) -> {
				if (callbacks != null) {
					callbacks.onCfgStudioSaved(uri, use);
				}
				refreshStatus.run();
			}).show();
		});

		dialog.setOnShowListener(d -> refreshStatus.run());
		dialog.show();
		return dialog;
	}

	private static int countExternalSoundfonts(AppCompatActivity host) {
		ArrayList<String> list = SettingsStorage.getSoundfontList(host);
		if (list == null || list.isEmpty()) return 0;
		String builtIn = Globals.getDefaultSoundfontFile(host).getAbsolutePath();
		int count = 0;
		for (String raw : list) {
			if (raw == null) continue;
			String ref = raw.startsWith("#") ? raw.substring(1) : raw;
			if (!ref.trim().isEmpty() && !ref.equals(builtIn)) {
				count++;
			}
		}
		return count;
	}

	static void openExternalUrl(AppCompatActivity host, String url) {
		String safe = ReleaseInfoDialogs.safeHttpsUrl(url);
		if (safe == null) return;
		Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(safe));
		intent.addCategory(Intent.CATEGORY_BROWSABLE);
		try {
			host.startActivity(intent);
		} catch (ActivityNotFoundException | SecurityException e) {
			Toast.makeText(host, R.string.fb_no_picker, Toast.LENGTH_LONG).show();
		}
	}
}
