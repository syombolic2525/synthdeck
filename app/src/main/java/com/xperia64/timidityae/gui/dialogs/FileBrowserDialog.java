/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui.dialogs;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.os.Environment;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.AdapterView;
import android.widget.AdapterView.OnItemClickListener;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Toast;

import com.xperia64.timidityae.R;
import com.xperia64.timidityae.util.FileComparator;
import com.xperia64.timidityae.util.Globals;
import com.xperia64.timidityae.util.SettingsStorage;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;

public class FileBrowserDialog implements OnItemClickListener {

	private ListView fbdList;
	private String currPath;
	private ArrayList<String> fname;
	private ArrayList<String> path;
	private ArrayList<Boolean> safIsDir;
	private ArrayList<String> safDocIds;
	private boolean safMode = false;
	private android.net.Uri safTreeUri;
	private final ArrayList<String> safDocIdStack = new ArrayList<>();
	private String extensions;
	private Activity context;
	private int type;
	private String msg;
	private FileBrowserDialogListener onSelectedCallback;
	private AlertDialog ddd;

	public interface FileBrowserDialogListener {
		void setItem(String path, int type);

		void write();

		void ignore();
	}

	private boolean closeImmediately; // Should the dialog be closed immediately after selecting the file?

	@SuppressLint("InflateParams")
	public AlertDialog create(int type, String extensions, FileBrowserDialogListener onSelectedCallback, Activity context, LayoutInflater layoutInflater, boolean closeImmediately, String path, String msg) {
		if (context == null || context.isFinishing() || context.isDestroyed() || layoutInflater == null) return null;
		this.onSelectedCallback = onSelectedCallback;
		this.msg = msg;
		this.context = context;
		this.extensions = extensions;
		this.type = type; // A command for later reference. 0 is files, otherwise
		// folders
		this.closeImmediately = closeImmediately; // Close immediately after selecting a file/folder
		AlertDialog.Builder b = new AlertDialog.Builder(context);
		LinearLayout fbdLayout = (LinearLayout) layoutInflater.inflate(R.layout.list, null);
		fbdList = (ListView) fbdLayout.findViewById(android.R.id.list);
		fbdList.setOnItemClickListener(this);
		b.setView(fbdLayout);
		b.setCancelable(false);
		b.setTitle(this.context.getResources().getString((type == 0) ? R.string.fb_chfi : R.string.fb_chfo));
		if (!closeImmediately) {
			b.setPositiveButton(this.context.getResources().getString(R.string.done), new DialogInterface.OnClickListener() {
				@Override
				public void onClick(DialogInterface dialog, int which) {
					FileBrowserDialog.this.onSelectedCallback.write();
				}
			});
		}
		b.setNegativeButton(context.getResources().getString(android.R.string.cancel), new DialogInterface.OnClickListener() {
			@Override
			public void onClick(DialogInterface dialog, int which) {
				FileBrowserDialog.this.onSelectedCallback.ignore();
			}
		});
		if (type != 0) {
			b.setNeutralButton(this.context.getResources().getString(R.string.fb_fold), new DialogInterface.OnClickListener() {
				@Override
				public void onClick(DialogInterface dialog, int which) {
				}
			});
		}
		if (type == 0 && Globals.getSupportedExtensions().equals(extensions)
				&& com.xperia64.timidityae.util.SafPathResolver.shouldUseSafMode()
				&& com.xperia64.timidityae.util.MidiFolderVault.hasFolder(context)) {
			safTreeUri = com.xperia64.timidityae.util.MidiFolderVault.getTreeUri(context);
			String treeDocId = null;
			if (safTreeUri != null) {
				try {
					treeDocId = android.provider.DocumentsContract.getTreeDocumentId(safTreeUri);
				} catch (IllegalArgumentException ignored) {
				}
			}
			if (safTreeUri != null && treeDocId != null) {
				safMode = true;
				safDocIdStack.clear();
				safDocIdStack.add(treeDocId);
				getSafDir();
			} else {
				safMode = false;
				safTreeUri = null;
				safDocIdStack.clear();
				if (path == null || !new java.io.File(path).exists())
					path = Environment.getExternalStorageDirectory().getAbsolutePath();
				getDir(path);
			}
		} else {
			safMode = false;
			if (path == null)
				path = Environment.getExternalStorageDirectory().getAbsolutePath();
			else if (!new File(path).exists())
				path = Environment.getExternalStorageDirectory().getAbsolutePath();
			getDir(path);
		}
		ddd = b.create();
		ddd.show();
		Button theButton = ddd.getButton(DialogInterface.BUTTON_NEUTRAL);
		if (theButton != null)
			theButton.setOnClickListener(new View.OnClickListener() {
				@Override
				public void onClick(View v) {
					FileBrowserDialog.this.onSelectedCallback.setItem(currPath, FileBrowserDialog.this.type);
					if (FileBrowserDialog.this.closeImmediately) {
						ddd.dismiss();
					}
				}
			});
		return ddd;
	}

	public void dismiss() {
		if (ddd != null) {
			try {
				if (ddd.isShowing()) ddd.dismiss();
			} catch (IllegalArgumentException ignored) {
			}
		}
	}

	private void getDir(String dirPath) {
		currPath = dirPath;
		fname = new ArrayList<>();
		path = new ArrayList<>();
		if (currPath != null) {
			File f = new File(currPath);
			if (f.exists()) {
				File[] files = f.listFiles();
				if (files != null && files.length > 0) {
					Arrays.sort(files, new FileComparator());
					if (!currPath.matches(Globals.repeatedSeparatorString) && !(currPath.equals(File.separator + "storage" + File.separator) && !(new File(File.separator).canRead()))) {
						fname.add(Globals.parentString);
						// Thank you Marshmallow.
						// Disallowing access to /storage/emulated has now prevent billions of hacking attempts daily.
						if (f.getParent() != null && new File(f.getParent()).canRead()) {
							path.add(f.getParent() + File.separator);
						} else if (new File(File.separator).canRead()) { // N seems to block reading /
							path.add(File.separator);
						} else {
							path.add(File.separator + "storage" + File.separator);
						}
					}
					for (File file : files) {
						if ((!file.getName().startsWith(".") && !SettingsStorage.showHiddenFiles) || SettingsStorage.showHiddenFiles) {
							if (file.isFile() && type == 0) {
								String extension = Globals.getFileExtension(file);
								if (extension != null) {
									if (extensions != null && extensions.contains("*" + extension + "*")) {
										path.add(file.getAbsolutePath());
										fname.add(file.getName());
									}
								} else if (file.getName().endsWith(File.separator)) {
									path.add(file.getAbsolutePath() + File.separator);
									fname.add(file.getName() + File.separator);
								}
							} else if (file.isDirectory()) {
								path.add(file.getAbsolutePath() + File.separator);
								fname.add(file.getName() + File.separator);
							}
						}
					}
				} else {
					if (!currPath.matches(Globals.repeatedSeparatorString) && !(currPath.equals(File.separator + "storage" + File.separator) && !(new File(File.separator).canRead()))) {
						fname.add(Globals.parentString);
						// Thank you Marshmallow.
						// Disallowing access to /storage/emulated has now prevent billions of hacking attempts daily.
						if (f.getParent() != null && new File(f.getParent()).canRead()) {
							path.add(f.getParent() + File.separator);
						} else if (new File(File.separator).canRead()) { // N seems to block reading /
							path.add(File.separator);
						} else {
							path.add(File.separator + "storage" + File.separator);
						}

					}
				}

				ArrayAdapter<String> fileList = new ArrayAdapter<String>(context, R.layout.row, fname) {
					@Override
					public View getView(int position, View convertView, android.view.ViewGroup parent) {
						View rowView = super.getView(position, convertView, parent);
						if (rowView instanceof android.widget.TextView) {
							((android.widget.TextView) rowView).setTextSize(
									android.util.TypedValue.COMPLEX_UNIT_SP,
									SettingsStorage.getListFontSizeSp(context));
						}
						return rowView;
					}
				};
				fbdList.setFastScrollEnabled(true);
				fbdList.setAdapter(fileList);
			}
		}
	}

	private int safLoadGen = 0;

	private void getSafDir() {
		if (!safMode) return;
		if (safTreeUri == null || safDocIdStack.isEmpty()) return;
		final int gen = ++safLoadGen;
		final android.net.Uri tree = safTreeUri;
		final String currDocId = safDocIdStack.get(safDocIdStack.size() - 1);
		final boolean hasParent = safDocIdStack.size() > 1;
		final boolean showHidden = SettingsStorage.showHiddenFiles;
		final String extFilter = extensions;
		final android.content.Context appCtx = context.getApplicationContext();
		new Thread(() -> {
			java.util.List<com.xperia64.timidityae.util.MidiFolderVault.SafItem> items =
					com.xperia64.timidityae.util.MidiFolderVault.listChildren(
							appCtx, tree, currDocId, showHidden, extFilter);
			final ArrayList<String> newFname = new ArrayList<>();
			final ArrayList<String> newPath = new ArrayList<>();
			final ArrayList<Boolean> newIsDir = new ArrayList<>();
			final ArrayList<String> newDocIds = new ArrayList<>();
			if (hasParent) {
				newFname.add(Globals.parentString);
				newPath.add(Globals.parentString);
				newIsDir.add(true);
				newDocIds.add(null);
			}
			for (com.xperia64.timidityae.util.MidiFolderVault.SafItem item : items) {
				newFname.add(item.isDir ? (item.name + File.separator) : item.name);
				newPath.add(item.uri.toString());
				newIsDir.add(item.isDir);
				newDocIds.add(item.documentId);
			}
			context.runOnUiThread(() -> {
				if (gen != safLoadGen || ddd == null || !ddd.isShowing() || fbdList == null) return;
				fname = newFname;
				path = newPath;
				safIsDir = newIsDir;
				safDocIds = newDocIds;
				ArrayAdapter<String> fileList = new ArrayAdapter<String>(context, R.layout.row, fname) {
					@Override
					public View getView(int position, View convertView, android.view.ViewGroup parent) {
						View rowView = super.getView(position, convertView, parent);
						if (rowView instanceof android.widget.TextView) {
							((android.widget.TextView) rowView).setTextSize(
									android.util.TypedValue.COMPLEX_UNIT_SP,
									SettingsStorage.getListFontSizeSp(context));
						}
						return rowView;
					}
				};
				fbdList.setFastScrollEnabled(true);
				fbdList.setAdapter(fileList);
			});
		}, "timidity-fbd-saf").start();
	}

	@Override
	public void onItemClick(AdapterView<?> arg0, View arg1, int arg2, long arg3) {

		if (path == null || fname == null || arg2 < 0 || arg2 >= path.size() || arg2 >= fname.size()) return;
		if (safMode) {
			if (safIsDir != null && arg2 < safIsDir.size() && safIsDir.get(arg2)) {
				if (Globals.parentString.equals(path.get(arg2))) {
					if (safDocIdStack.size() > 1) {
						safDocIdStack.remove(safDocIdStack.size() - 1);
						getSafDir();
					}
				} else if (safDocIds != null && arg2 < safDocIds.size() && safDocIds.get(arg2) != null) {
					safDocIdStack.add(safDocIds.get(arg2));
					getSafDir();
				}
			} else {
				String uriStr = path.get(arg2);
				String displayName = fname.get(arg2);
				android.content.SharedPreferences.Editor ed = com.xperia64.timidityae.util.MusicDocument.sources(context).edit();
				String virtualPath = com.xperia64.timidityae.util.MusicDocument.register(
						context, ed, android.net.Uri.parse(uriStr), displayName);
				ed.apply();
				Toast.makeText(context, String.format("%1$s '%2$s'", msg, displayName), Toast.LENGTH_SHORT).show();
				onSelectedCallback.setItem(virtualPath, type);
				if (closeImmediately) ddd.dismiss();
			}
			return;
		}
		File file = new File(path.get(arg2));
		if (file.isDirectory()) {
			if (file.canRead()) {
				getDir(path.get(arg2));
			} else if (file.getAbsolutePath().equals("/storage/emulated") &&
					((new File("/storage/emulated/0").exists() && new File("/storage/emulated/0").canRead()) ||
							(new File("/storage/emulated/legacy").exists() && new File("/storage/emulated/legacy").canRead()) ||
							(new File("/storage/self/primary").exists() && new File("/storage/self/primary").canRead()))) {
				if (new File("/storage/emulated/0").exists() && new File("/storage/emulated/0").canRead()) {
					getDir("/storage/emulated/0");
				} else if ((new File("/storage/emulated/legacy").exists() && new File("/storage/emulated/legacy").canRead())) {
					getDir("/storage/emulated/legacy");
				} else {
					getDir("/storage/self/primary");
				}
			} else {
				if (context.getContentResolver().getPersistedUriPermissions().isEmpty()) {
					Toast.makeText(context, String.format("[%1$s] %2$s", file.getName(),
							context.getResources().getString(R.string.fb_cread)), Toast.LENGTH_SHORT).show();
				}
			}
		} else {
			if (file.canRead()) {
				Toast.makeText(context, String.format("%1$s '%2$s'", msg, fname.get(arg2)), Toast.LENGTH_SHORT).show();
				onSelectedCallback.setItem(file.getAbsolutePath(), type);
				if (closeImmediately)
					ddd.dismiss();
			}
		}

	}

}
