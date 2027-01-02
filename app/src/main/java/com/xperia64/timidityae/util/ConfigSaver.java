/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.util;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.DialogInterface;
import android.content.Intent;

import android.text.InputFilter;
import android.text.InputType;
import android.widget.EditText;
import android.widget.Toast;

import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.TimidityActivity;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Locale;

public class ConfigSaver implements TimidityActivity.SpecialAction {

	private Activity context;
	private String currSongName;
	private AlertDialog alerty;
	private volatile boolean localfinished;
	private volatile boolean saveError;
	private volatile boolean cancelled;

	public ConfigSaver(Activity context, String currSongName) {
		this.context = context;
		this.currSongName = currSongName;
	}

	public void promptSaveCfg() {
		localfinished = false;
		if (context == null || context.isFinishing() || context.isDestroyed() || currSongName == null) return;
		if (Globals.isMidi(currSongName) && JNIHandler.isActive()) {
			AlertDialog.Builder saveMidiConfigDialog = new AlertDialog.Builder(context);

			saveMidiConfigDialog.setTitle("Save Cfg");
			saveMidiConfigDialog.setMessage("Save a MIDI configuration file");

			// Set an EditText view to get user input
			final EditText input = new EditText(context);
			input.setInputType(InputType.TYPE_CLASS_TEXT);
			input.setFilters(new InputFilter[]{Globals.fileNameInputFilter});
			saveMidiConfigDialog.setView(input);

			saveMidiConfigDialog.setPositiveButton("Ok", new DialogInterface.OnClickListener() {
				public void onClick(DialogInterface dialog, int whichButton) {
					beginConfigFileSave(input.getText().toString());
				}
			});

			saveMidiConfigDialog.setNegativeButton("Cancel", new DialogInterface.OnClickListener() {
				public void onClick(DialogInterface dialog, int whichButton) {
					// Canceled.
				}
			});

			alerty = saveMidiConfigDialog.show();
		}
	}

	private void beginConfigFileSave(String configFileName) {
		if (context == null || context.isFinishing() || context.isDestroyed() || currSongName == null || configFileName == null || configFileName.trim().isEmpty()) return;
		if (!configFileName.toLowerCase(Locale.US).endsWith(SettingsStorage.compressCfg ? ".tzf" : ".tcf")) {
			configFileName += (SettingsStorage.compressCfg ? ".tzf" : ".tcf");
		}
		int lastSlash = currSongName.lastIndexOf('/');
		String parent = lastSlash >= 0 ? currSongName.substring(0, lastSlash + 1) : "";
		boolean isStagedDoc = MusicDocument.source(context, currSongName) != null
				|| currSongName.contains("/music-documents/");
		boolean canReallyWrite = !isStagedDoc;
		String needRename = null;
		String probablyTheRoot = "";
		String probablyTheDirectory;

		if (canReallyWrite) {
			// Probe directory writability via a temp sibling file so we never touch an existing preset's mtime.
			File probe = new File(parent, ".synthdeck_write_test_" + System.nanoTime());
			try {
				new FileOutputStream(probe, false).close();
			} catch (IOException | SecurityException e) {
				canReallyWrite = false;
			} finally {
				probe.delete();
			}
		}
		if (isStagedDoc) {
			configFileName = SettingsStorage.normalizeDir(SettingsStorage.dataFolder) + configFileName;
			canReallyWrite = true;
		} else if (canReallyWrite && new File(parent).canWrite()) {
			configFileName = parent + configFileName;
		} else if (DocumentFileUtils.docFileDevice != null) {
			// TODO
			// Write the file to getExternalFilesDir, then move it
			// with the Uri
			// We need to tell JNIHandler that movement is needed.

			String[] tmp = DocumentFileUtils.getExternalFilePaths(context, parent);
			probablyTheDirectory = (tmp != null && tmp.length >= 1 && tmp[0] != null) ? tmp[0] : "";
			probablyTheRoot = (tmp != null && tmp.length >= 2 && tmp[1] != null) ? tmp[1] : "";
			int rootIdx = !probablyTheRoot.isEmpty() ? parent.indexOf(probablyTheRoot) : -1;
			if (probablyTheDirectory.length() > 1 && rootIdx >= 0) {
				probablyTheRoot = parent.substring(0, rootIdx + probablyTheRoot.length());
				needRename = parent.substring(rootIdx + probablyTheRoot.length()) + configFileName;
				configFileName = probablyTheDirectory + '/' + configFileName;
			} else {
				configFileName = SettingsStorage.normalizeDir(SettingsStorage.dataFolder) + configFileName; canReallyWrite = true;
			}
		} else {
			configFileName = SettingsStorage.normalizeDir(SettingsStorage.dataFolder) + configFileName; canReallyWrite = true;
		}
		final String finalval = configFileName;
		final boolean canWrite = canReallyWrite;
		final String needToRename = needRename;
		final String probRoot = probablyTheRoot;
		if (new File(finalval).exists() || (needToRename != null && new File(probRoot + needToRename).exists())) {
			AlertDialog deletionDialog = new AlertDialog.Builder(context).create();
			deletionDialog.setTitle("Warning");
			deletionDialog.setMessage("Overwrite config file?");
			deletionDialog.setCancelable(false);
			deletionDialog.setButton(DialogInterface.BUTTON_POSITIVE, context.getResources().getString(android.R.string.yes), new DialogInterface.OnClickListener() {
				public void onClick(DialogInterface dialog, int buttonId) {
					writeConfig(finalval, needToRename, !canWrite ? probRoot : null);
				}
			});
			deletionDialog.setButton(DialogInterface.BUTTON_NEGATIVE, context.getResources().getString(android.R.string.no), new DialogInterface.OnClickListener() {
				public void onClick(DialogInterface dialog, int buttonId) {
				}
			});
			deletionDialog.show();
		} else {
			writeConfig(finalval, needToRename, null);
		}
	}

	public void writeConfig(final String finalval, final String needToRename) {
		writeConfig(finalval, needToRename, null);
	}

	private void writeConfig(final String finalval, final String needToRename, final String overwriteRoot) {
		if (context == null || context.isFinishing() || context.isDestroyed() || finalval == null) return;
		localfinished = false;
		saveError = false;
		cancelled = false;
		Intent new_intent = new Intent();
		new_intent.setAction(Constants.msrv_rec);
		new_intent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_save_cfg);
		new_intent.putExtra(Constants.msrv_outfile, finalval);
		AppBroadcast.send(context, new_intent);
		final ProgressDialog prog;
		prog = new ProgressDialog(context);
		prog.setButton(DialogInterface.BUTTON_NEGATIVE, "Cancel", new DialogInterface.OnClickListener() {
			@Override
			public void onClick(DialogInterface dialog, int which) {
				cancelled = true;
				localfinished = true;
				dialog.dismiss();
				if (alerty == prog) alerty = null;
			}
		});
		prog.setTitle("Saving CFG");
		prog.setMessage("Saving...");
		prog.setIndeterminate(true);
		prog.setCancelable(false);
		prog.show();
		alerty = prog;
		new Thread(new Runnable() {
			@Override
			public void run() {
				long deadline = android.os.SystemClock.uptimeMillis() + 15000L; while (!localfinished && !context.isFinishing() && !context.isDestroyed() && android.os.SystemClock.uptimeMillis() < deadline) {
					try {

						Thread.sleep(25);
					} catch (InterruptedException ignored) {}
				}

				context.runOnUiThread(new Runnable() {
					public void run() {
						if (context.isFinishing() || context.isDestroyed() || cancelled || !localfinished) {
							try { if (prog.isShowing()) prog.dismiss(); } catch (IllegalArgumentException ignored) {}
							if (alerty == prog) alerty = null;
							if (!context.isFinishing() && !context.isDestroyed() && !cancelled && !localfinished) {
								Toast.makeText(context, "Failed to save config", Toast.LENGTH_SHORT).show();
							}
							return;
						}
						String trueName = finalval;
						boolean writeOk = !saveError;
						if (saveError && DocumentFileUtils.docFileDevice != null && needToRename != null) {
							DocumentFileUtils.tryToDeleteFile(context, finalval);
						} else if (writeOk && DocumentFileUtils.docFileDevice != null && needToRename != null) {
							String backupPath = null;
							if (overwriteRoot != null && new File(overwriteRoot + needToRename).exists()) {
								String backupName = needToRename + ".bak." + System.currentTimeMillis();
								if (DocumentFileUtils.renameDocumentFile(context, overwriteRoot + needToRename, backupName)) {
									backupPath = overwriteRoot + backupName;
								} else {
									writeOk = false;
									DocumentFileUtils.tryToDeleteFile(context, finalval);
								}
							}
							if (writeOk) {
								if (DocumentFileUtils.renameDocumentFile(context, finalval, needToRename)) {
									trueName = needToRename;
									if (backupPath != null) DocumentFileUtils.tryToDeleteFile(context, backupPath);
								} else {
									writeOk = false;
									if (backupPath != null) DocumentFileUtils.renameDocumentFile(context, backupPath, needToRename);
									DocumentFileUtils.tryToDeleteFile(context, finalval);
								}
							}
						}
						if (writeOk) {
							Toast.makeText(context, context.getString(R.string.saver_wrote, trueName), Toast.LENGTH_SHORT).show();
						} else {
							Toast.makeText(context, "Failed to save config", Toast.LENGTH_SHORT).show();
						}
						try { if (prog.isShowing()) prog.dismiss(); } catch (IllegalArgumentException ignored) {}
						if (alerty == prog) alerty = null;
						Intent outgoingIntent = new Intent();
						outgoingIntent.setAction(Constants.ta_rec);
						outgoingIntent.putExtra(Constants.ta_cmd, Constants.ta_cmd_refresh_filebrowser);
						AppBroadcast.send(context, outgoingIntent);
					}
				});

			}
		}).start();
	}

	@Override
	public AlertDialog getAlertDialog() {
		return alerty;
	}

	public void setSaveError(boolean saveError) {
		this.saveError = saveError;
	}

	@Override
	public void setLocalFinished(boolean localfinished) {
		this.localfinished = localfinished;
	}
}
