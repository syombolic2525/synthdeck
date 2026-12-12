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
	private android.widget.EditText searchBox;
	private View searchClearBtn;
	private String searchQuery = "";
	private final android.os.Handler searchHandler = new android.os.Handler(android.os.Looper.getMainLooper());
	private Runnable pendingSearch;

	private final OnItemLongClickListener longClick = new OnItemLongClickListener() {

		@Override
		public boolean onItemLongClick(AdapterView<?> l, View v, final int position, long id) {
			if (path == null || isDir == null || position < 0
					|| position >= path.size() || position >= isDir.size()) return false;
			String pressed = path.get(position);
			if (!isDir.get(position) && Globals.isMidi(pressed) && mActivity instanceof TimidityActivity) {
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
		if (savedInstanceState != null)
			currPath = savedInstanceState.getString(Constants.currFoldKey);
		if (currPath == null && getArguments() != null)
			currPath = getArguments().getString(Constants.currFoldKey);
		if (currPath == null)
			currPath = Environment.getExternalStorageDirectory().getAbsolutePath();
		// Existence and readability are probed by the worker scan (scanDir);
		// doing it here was a disk stat on the main thread per fragment.
	}

	@Override
	public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
		return inflater.inflate(R.layout.filebrowser, container, false);
	}

	@Override
	public void onViewCreated(View view, Bundle savedInstanceState) {
		super.onViewCreated(view, savedInstanceState);
		searchBox = view.findViewById(R.id.fbSearchText);
		searchClearBtn = view.findViewById(R.id.fbSearchClear);
		if (searchClearBtn != null) {
			searchClearBtn.setOnClickListener(v -> {
				if (searchBox != null) searchBox.setText("");
			});
		}
		if (searchBox != null) {
			searchBox.addTextChangedListener(new android.text.TextWatcher() {
				@Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
				@Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
				@Override public void afterTextChanged(android.text.Editable s) {
					String q = s == null ? "" : s.toString().trim();
					if (searchClearBtn != null) {
						searchClearBtn.setVisibility(q.isEmpty() ? View.GONE : View.VISIBLE);
					}
					if (q.equals(searchQuery)) return;
					searchQuery = q;
					if (pendingSearch != null) searchHandler.removeCallbacks(pendingSearch);
					pendingSearch = () -> {
						if (searchQuery.isEmpty()) {
							getDirInternal(currPath, false);
						} else {
							searchSubtree(currPath, searchQuery);
						}
					};
					searchHandler.postDelayed(pendingSearch, q.isEmpty() ? 0 : 250);
				}
			});
		}
		if (!gotDir) {
			gotDir = true;
			getDir(currPath);
		}
	}

	@Override
	public void onResume() {
		super.onResume();
		if (getListAdapter() instanceof android.widget.BaseAdapter) {
			((android.widget.BaseAdapter) getListAdapter()).notifyDataSetChanged();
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
		if (!searchQuery.isEmpty()) {
			searchSubtree(currPath, searchQuery);
		} else {
			getDirInternal(currPath, false);
		}
	}

	public void getDir(String dirPath) {
		getDirInternal(dirPath, true);
	}

	private void getDirInternal(String dirPath, boolean clearSearch) {
		if (dirPath == null) return;
		if (clearSearch && !searchQuery.isEmpty()) {
			searchQuery = "";
			if (pendingSearch != null) searchHandler.removeCallbacks(pendingSearch);
			if (searchBox != null && searchBox.getText().length() > 0) searchBox.setText("");
			if (searchClearBtn != null) searchClearBtn.setVisibility(View.GONE);
		}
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

	private void searchSubtree(final String baseDir, final String query) {
		if (baseDir == null) return;
		final Activity activity = mActivity;
		if (activity == null) return;
		final int generation = ++loadGeneration;
		final String needle = query.toLowerCase(Locale.ROOT);
		new Thread(new Runnable() {
			@Override
			public void run() {
				final Listing listing = scanSubtree(baseDir, needle);
				activity.runOnUiThread(new Runnable() {
					@Override
					public void run() {
						if (generation != loadGeneration) return;
						if (!isAdded() || mActivity == null || getView() == null) return;
						applyListing(listing, baseDir);
					}
				});
			}
		}, "timidity-file-search").start();
	}

	private static Listing scanSubtree(String baseDir, String needle) {
		File root = new File(baseDir);
		if (!root.exists() || !root.canRead()) return null;
		Listing out = new Listing();
		java.util.HashSet<String> visited = new java.util.HashSet<>();
		String supported = Globals.getSupportedExtensions();
		searchRecursive(root, "", needle, supported, visited, out, 0);
		return out;
	}

	private static void searchRecursive(File dir, String relPrefix, String needle, String supported,
			java.util.HashSet<String> visited, Listing out, int depth) {
		if (depth > 16 || out.names.size() >= 500) return;
		try {
			if (!visited.add(dir.getCanonicalPath())) return;
		} catch (Exception e) {
			if (!visited.add(dir.getAbsolutePath())) return;
		}
		File[] files = dir.listFiles();
		if (files == null || files.length == 0) return;
		Arrays.sort(files, new FileComparator());
		for (File file : files) {
			if (out.names.size() >= 500) return;
			String name = file.getName();
			if (!SettingsStorage.showHiddenFiles && name.startsWith(".")) continue;
			if (file.isDirectory()) {
				searchRecursive(file, relPrefix.isEmpty() ? name : (relPrefix + "/" + name),
						needle, supported, visited, out, depth + 1);
			} else if (file.isFile()) {
				String ext = Globals.getFileExtension(file);
				if (ext != null && supported.contains("*" + ext + "*")
						&& name.toLowerCase(Locale.ROOT).contains(needle)) {
					out.paths.add(file.getAbsolutePath());
					out.names.add(relPrefix.isEmpty() ? name : (relPrefix + "/" + name));
					out.dirs.add(false);
				}
			}
		}
	}

	private void applyListing(Listing listing, String requested) {
		if (listing == null) {
			warnUnreadable(new File(requested));
			return;
		}
		currPath = listing.resolvedPath != null ? listing.resolvedPath : requested;
		View root = getView();
		if (root != null) {
			android.widget.TextView pathView = root.findViewById(R.id.path);
			if (pathView != null) pathView.setText(currPath);

		}
		path = listing.paths;
		isDir = listing.dirs;
		ArrayAdapter<String> fileList = new ArrayAdapter<String>(mActivity, R.layout.row, listing.names) {
			@Override
			public View getView(int position, View convertView, ViewGroup parent) {
				View rowView = super.getView(position, convertView, parent);
				if (rowView instanceof android.widget.TextView) {
					((android.widget.TextView) rowView).setTextSize(
							android.util.TypedValue.COMPLEX_UNIT_SP,
							SettingsStorage.getListFontSizeSp(getContext()));
				}
				return rowView;
			}
		};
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
		String resolvedPath;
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
		out.resolvedPath = currPath;
		File[] files = f.listFiles();
		if (files != null && files.length > 0) {
			Arrays.sort(files, new FileComparator());
			if (!currPath.matches(Globals.repeatedSeparatorString) && !((currPath.equals(File.separator + "storage" + File.separator) || currPath.equals(File.separator + "storage")) && !(new File(File.separator).canRead()))) {
				out.names.add(Globals.parentString);
				out.dirs.add(true);
				// Thank you Marshmallow.
				// Disallowing access to /storage/emulated has now
				// prevent billions of hacking attempts daily.
				if (f.getParent() != null && new File(f.getParent()).canRead()) {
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
			if (f.getParent() != null && new File(f.getParent()).canRead()) {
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
		if (getView() != null) {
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
			if (firstFile >= 0 && position >= firstFile && mActivity instanceof TimidityActivity) ((TimidityActivity) mActivity).selectedSong(files, position - firstFile, true, false, true);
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
	public void onDestroyView() {
		if (pendingSearch != null) {
			searchHandler.removeCallbacks(pendingSearch);
			pendingSearch = null;
		}
		gotDir = false;
		searchQuery = "";
		searchBox = null;
		searchClearBtn = null;
		super.onDestroyView();
	}

	@Override
	public void onSaveInstanceState(Bundle outState) {
		super.onSaveInstanceState(outState);
		outState.putString(Constants.currFoldKey, currPath);
	}
}
