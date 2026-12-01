/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui.fragments;

import com.xperia64.timidityae.util.AppBroadcast;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.widget.Toast;
import android.content.Intent;
import android.os.Bundle;
import android.os.Environment;
import androidx.fragment.app.ListFragment;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.AdapterView.OnItemLongClickListener;
import android.widget.ArrayAdapter;
import android.widget.ListView;

import com.xperia64.timidityae.R;
import com.xperia64.timidityae.TimidityActivity;
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.FileComparator;
import com.xperia64.timidityae.util.Globals;
import com.xperia64.timidityae.util.SettingsStorage;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public class FileBrowserFragment extends ListFragment {
	public String currPath;

	private List<String> path;
	private List<Boolean> isDir;
	private boolean gotDir = false;
	private int loadGeneration = 0;
	private ActionFileBackListener mCallback;
	private Activity mActivity;

	private final OnItemLongClickListener longClick = new OnItemLongClickListener() {

		@Override
		public boolean onItemLongClick(AdapterView<?> l, View v, final int position, long id) {
			if (path == null || isDir == null || position < 0
					|| position >= path.size() || position >= isDir.size()) return false;
			String pressed = path.get(position);
			if (!isDir.get(position) && Globals.isMidi(pressed)) {
				((TimidityActivity) mActivity).dynExport(pressed, false);
				return true;
			}
			return false;
		}

	};

	public interface ActionFileBackListener {
		void needFileBackCallback(boolean yes);
	}

	public static FileBrowserFragment create(String fold) {
		Bundle args = new Bundle();
		args.putString(Constants.currFoldKey, fold);
		FileBrowserFragment fragment = new FileBrowserFragment();
		fragment.setArguments(args);
		return fragment;
	}

	@Override
	public void onCreate(Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);
		if (getArguments() != null)
			currPath = getArguments().getString(Constants.currFoldKey);
		if (currPath == null)
			currPath = Environment.getExternalStorageDirectory().getAbsolutePath();
		// Existence and readability are probed by the worker scan (scanDir);
		// doing it here was a disk stat on the main thread per fragment.
	}

	@Override
	public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
		return inflater.inflate(R.layout.list, container, false);
	}

	@Override
	public void onViewCreated(View view, Bundle savedInstanceState) {
		super.onViewCreated(view, savedInstanceState);
		if (!gotDir) {
			gotDir = true;
			getDir(currPath);
		}
	}

	@Override
	public void onAttach(Context activity) {
		super.onAttach(activity);
		if (activity instanceof Activity) {
			mActivity = (Activity) activity;
		}
		try {
			mCallback = (ActionFileBackListener) activity;
		} catch (ClassCastException e) {
			throw new ClassCastException(activity.toString() + " must implement ActionFileBackListener");
		}
		if (Globals.shouldRestore) {
			Intent new_intent = new Intent();
			new_intent.setAction(Constants.msrv_rec);
			new_intent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_get_fold);
			AppBroadcast.send(mActivity, new_intent);
		}
	}

	@Override
	public void onDetach() {
		mActivity = null;
		mCallback = null;
		super.onDetach();
	}

	@Override
	public void onDestroy() {
		mActivity = null;
		mCallback = null;
		super.onDestroy();
	}

	public void refresh() {
		getDir(currPath);
	}

	/**
	 * Listing a folder is disk I/O: a few thousand entries used to be read,
	 * sorted and pushed into an ArrayAdapter on the UI thread. The scan now
	 * runs on a worker thread and only the adapter swap happens on main; a
	 * generation counter drops results from a folder the user already left.
	 */
	public void getDir(String dirPath) {
		if (dirPath == null) return;
		final String requested = dirPath;
		final Activity activity = mActivity;
		if (activity == null) return;
		final int generation = ++loadGeneration;
		new Thread(new Runnable() {
			@Override
			public void run() {
				final Listing listing = scanDir(requested);
				activity.runOnUiThread(new Runnable() {
					@Override
					public void run() {
						if (generation != loadGeneration) return;
						if (!isAdded() || mActivity == null || getView() == null) return;
						applyListing(listing, requested);
					}
				});
			}
		}, "timidity-file-browser").start();
	}

	private void applyListing(Listing listing, String requested) {
		if (listing == null) {
			warnUnreadable(new File(requested));
			return;
		}
		currPath = requested;
		View root = getView();
		if (root != null) {
			android.widget.TextView pathView = root.findViewById(R.id.path);
			if (pathView != null) pathView.setText(currPath);
			View homeBtn = root.findViewById(R.id.fbHomeBtn);
			if (homeBtn != null) {
				homeBtn.setOnClickListener(new View.OnClickListener() {
					@Override
					public void onClick(View v) {
						getDir(SettingsStorage.homeFolder);
					}
				});
			}
			View refreshBtn = root.findViewById(R.id.fbRefreshBtn);
			if (refreshBtn != null) {
				refreshBtn.setOnClickListener(new View.OnClickListener() {
					@Override
					public void onClick(View v) {
						refresh();
					}
				});
			}
		}
		path = listing.paths;
		isDir = listing.dirs;
		ArrayAdapter<String> fileList = new ArrayAdapter<>(mActivity, R.layout.row, listing.names);
		getListView().setFastScrollEnabled(true);
		getListView().setOnItemLongClickListener(longClick);
		setListAdapter(fileList);
		if (listing.updateBack && mCallback != null) {
			mCallback.needFileBackCallback(listing.back);
		}
	}

	private static final class Listing {
		final List<String> names = new ArrayList<>();
		final List<String> paths = new ArrayList<>();
		final List<Boolean> dirs = new ArrayList<>();
		boolean updateBack;
		boolean back;
	}

	private static Listing scanDir(String currPath) {
		File f = new File(currPath);
		if (!f.exists()) return null;
		if (!f.canRead()) {
			// /storage/emulated is not listable on modern Android; its parent is.
			if (currPath.toLowerCase(Locale.US).equals("/storage/emulated")
					|| currPath.toLowerCase(Locale.US).equals("/storage/emulated/")) {
				String parentPath = f.getParent();
				if (parentPath != null) return scanDir(parentPath);
			}
			return null;
		}
		Listing out = new Listing();
		File[] files = f.listFiles();
		if (files != null && files.length > 0) {
			Arrays.sort(files, new FileComparator());
			if (!currPath.matches(Globals.repeatedSeparatorString) && !((currPath.equals(File.separator + "storage" + File.separator) || currPath.equals(File.separator + "storage")) && !(new File(File.separator).canRead()))) {
				out.names.add(Globals.parentString);
				out.dirs.add(true);
				// Thank you Marshmallow.
				// Disallowing access to /storage/emulated has now
				// prevent billions of hacking attempts daily.
				if (new File(f.getParent()).canRead()) {
					out.paths.add(f.getParent() + File.separator);
				} else if (new File(File.separator).canRead()) {
					out.paths.add(File.separator);
				} else {
					out.paths.add(File.separator + "storage" + File.separator);
				}
				out.updateBack = true;
				out.back = true;
			} else {
				out.updateBack = true;
				out.back = false;
			}
			for (File file : files) {
				if ((!file.getName().startsWith(".") && !SettingsStorage.showHiddenFiles) || SettingsStorage.showHiddenFiles) {
					if (file.isFile()) {
						String extension = Globals.getFileExtension(file);
						if (extension != null) {
							if (Globals.getSupportedExtensions().contains("*" + extension + "*")) {
								out.paths.add(file.getAbsolutePath());
								out.names.add(file.getName());
								out.dirs.add(false);
							}
						} else if (file.getName().endsWith(File.separator)) {
							out.paths.add(file.getAbsolutePath() + File.separator);
							out.names.add(file.getName() + File.separator);
							out.dirs.add(false);
						}
					} else {
						out.paths.add(file.getAbsolutePath() + File.separator);
						out.names.add(file.getName() + File.separator);
						out.dirs.add(true);
					}
				}
			}
		} else if (!currPath.matches(Globals.repeatedSeparatorString) && !(currPath.equals(File.separator + "storage" + File.separator) && !(new File(File.separator).canRead()))) {
			out.names.add(Globals.parentString);
			out.dirs.add(true);
			// Thank you Marshmallow.
			// Disallowing access to /storage/emulated has now prevent billions of hacking attempts daily.
			if (new File(f.getParent()).canRead()) {
				out.paths.add(f.getParent() + File.separator);
			} else if (new File(File.separator).canRead()) { // N seems to block reading /
				out.paths.add(File.separator);
			} else {
				out.paths.add(File.separator + "storage" + File.separator);
			}
		}
		return out;
	}

	public void fixLongClick()
	{
		if(getListView()!=null)
		{
			getListView().setOnItemLongClickListener(longClick);
		}
	}

	@Override
	public void onListItemClick(ListView l, View v, int position, long id) {
		if (path == null || isDir == null || position < 0
				|| position >= path.size() || position >= isDir.size()) return;
		String clicked = path.get(position);
		if (isDir.get(position)) {
			if (clicked.equals("/storage/emulated") || clicked.equals("/storage/emulated/")) {
				if (new File("/storage/emulated/0").exists() && new File("/storage/emulated/0").canRead()) {
					getDir("/storage/emulated/0");
				} else if (new File("/storage/emulated/legacy").exists() && new File("/storage/emulated/legacy").canRead()) {
					getDir("/storage/emulated/legacy");
				} else {
					getDir("/storage/self/primary");
				}
			} else {
				getDir(clicked);
			}
		} else {
			ArrayList<String> files = new ArrayList<>();
			int firstFile = -1;
			for (int i = 0; i < path.size(); i++) {
				if (i < isDir.size() && !isDir.get(i)) {
					files.add(path.get(i));
					if (firstFile == -1) {
						firstFile = i;
					}
				}
			}
			((TimidityActivity) mActivity).selectedSong(files, position - firstFile, true, false, true);
		}
		fixLongClick();
	}

	/**
	 * The legacy roots (/storage, /sdcard) are unreadable by design once
	 * Scoped Storage is enforced. A modal dialog on every tap was noise next to
	 * a working SAF bookmark, so it is only shown as a short toast, and not at
	 * all when the app already holds persisted folder grants.
	 */
	private void warnUnreadable(File file) {
		if (mActivity == null) return;
		boolean hasSafFolder = !mActivity.getContentResolver().getPersistedUriPermissions().isEmpty();
		if (hasSafFolder) return;
		Toast.makeText(mActivity, String.format("[%1$s] %2$s", file.getName(),
				mActivity.getResources().getString(R.string.fb_cread)), Toast.LENGTH_SHORT).show();
	}

	@Override
	public void onSaveInstanceState(Bundle outState) {
		super.onSaveInstanceState(outState);
		outState.putString(Constants.currFoldKey, currPath);
	}
}
