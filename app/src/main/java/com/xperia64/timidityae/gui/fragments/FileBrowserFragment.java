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
import com.xperia64.timidityae.util.FolderQueue;
import com.xperia64.timidityae.util.MidiFolderVault;
import com.xperia64.timidityae.util.MusicDocument;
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
	private List<String> safDocIds;
	private List<String> safDisplayNames;
	private boolean safMode = false;
	private android.net.Uri safTreeUri;
	private final ArrayList<String> safDocIdStack = new ArrayList<>();
	private final ArrayList<String> safNameStack = new ArrayList<>();
	private boolean gotDir = false;
	private int loadGeneration = 0;
	private ActionFileBackListener mCallback;
	private Activity mActivity;
	private android.widget.EditText searchBox;
	private View searchClearBtn;
	private View folderSwitchBtn;
	private View safEmptyState;
	private View safPickBtn;
	private String searchQuery = "";
	private final android.os.Handler searchHandler = new android.os.Handler(android.os.Looper.getMainLooper());
	private Runnable pendingSearch;

	private final OnItemLongClickListener longClick = new OnItemLongClickListener() {

		@Override
		public boolean onItemLongClick(AdapterView<?> l, View v, final int position, long id) {
			if (path == null || isDir == null || position < 0
					|| position >= path.size() || position >= isDir.size()) return false;
			if (isDir.get(position) || !(mActivity instanceof TimidityActivity)) return false;
			String pressed = path.get(position);
			if (safMode && pressed != null && pressed.startsWith("content://")) {
				String dispName = (safDisplayNames != null && position < safDisplayNames.size())
						? safDisplayNames.get(position) : pressed;
				if (!Globals.isMidi(dispName)) return false;
				Context appCtx = mActivity.getApplicationContext();
				android.content.SharedPreferences.Editor ed = com.xperia64.timidityae.util.MusicDocument.sources(appCtx).edit();
				String virtualPath = com.xperia64.timidityae.util.MusicDocument.register(
						appCtx, ed, android.net.Uri.parse(pressed), baseFileName(dispName));
				ed.apply();
				((TimidityActivity) mActivity).dynExport(virtualPath, false);
				return true;
			}
			if (Globals.isMidi(pressed)) {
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
		view.findViewById(R.id.fbPlayTree).setOnClickListener(v -> playTree());
		searchBox = view.findViewById(R.id.fbSearchText);
		searchClearBtn = view.findViewById(R.id.fbSearchClear);
		folderSwitchBtn = view.findViewById(R.id.fbFolderBtn);
		safEmptyState = view.findViewById(R.id.fbSafEmptyState);
		safPickBtn = view.findViewById(R.id.fbSafPickBtn);
		safMode = com.xperia64.timidityae.util.SafPathResolver.shouldUseSafMode() || com.xperia64.timidityae.util.MidiFolderVault.hasFolder(mActivity);
		if (folderSwitchBtn != null) {
			folderSwitchBtn.setVisibility(safMode ? View.VISIBLE : View.GONE);
			folderSwitchBtn.setOnClickListener(v -> pickMidiFolder());
		}
		if (safPickBtn != null) {
			safPickBtn.setOnClickListener(v -> pickMidiFolder());
		}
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
						if (safMode) {
							if (searchQuery.isEmpty()) {
								loadSafCurrentDir(false);
							} else {
								searchSafSubtree(searchQuery);
							}
						} else if (searchQuery.isEmpty()) {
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
			if (safMode) {
				initSafBrowser();
			} else {
				getDir(currPath);
			}
		}
	}

	public void pickMidiFolder() {
		if (mActivity == null) return;
		com.xperia64.timidityae.util.MidiFolderVault.launchFolderPicker(mActivity, this::onMidiFolderPicked);
	}

	public void onMidiFolderPicked() {
		if (!isAdded() || mActivity == null) return;
		safMode = com.xperia64.timidityae.util.SafPathResolver.shouldUseSafMode()
				|| com.xperia64.timidityae.util.MidiFolderVault.hasFolder(mActivity);
		if (folderSwitchBtn != null) {
			folderSwitchBtn.setVisibility(safMode ? View.VISIBLE : View.GONE);
		}
		initSafBrowser();
	}

	public void goHome() {
		if (safMode) {
			initSafBrowser();
		} else {
			getDir(SettingsStorage.homeFolder);
		}
	}

	public boolean navigateUp() {
		if (safMode) {
			if (!searchQuery.isEmpty()) {
				clearSearchBox();
				loadSafCurrentDir(false);
				return true;
			}
			if (safDocIdStack.size() > 1) {
				safDocIdStack.remove(safDocIdStack.size() - 1);
				if (safNameStack.size() > 1) safNameStack.remove(safNameStack.size() - 1);
				loadSafCurrentDir(true);
				return true;
			}
			return false;
		}
		if (currPath != null && !currPath.matches(Globals.repeatedSeparatorString)) {
			String parent = new File(currPath).getParent();
			if (parent != null) {
				getDir(parent);
				return true;
			}
		}
		return false;
	}

	private void clearSearchBox() {
		searchQuery = "";
		if (pendingSearch != null) searchHandler.removeCallbacks(pendingSearch);
		if (searchBox != null && searchBox.getText().length() > 0) searchBox.setText("");
		if (searchClearBtn != null) searchClearBtn.setVisibility(View.GONE);
	}

	private void showSafEmptyPrompt(boolean show) {
		View root = getView();
		if (root == null) return;
		View list = root.findViewById(android.R.id.list);
		View empty = root.findViewById(android.R.id.empty);
		View searchRow = root.findViewById(R.id.fbSearchRow);
		if (safEmptyState != null) safEmptyState.setVisibility(show ? View.VISIBLE : View.GONE);
		root.findViewById(R.id.libBar).setVisibility(show ? View.GONE : View.VISIBLE);
		if (list != null) list.setVisibility(show ? View.GONE : View.VISIBLE);
		if (empty != null && show) empty.setVisibility(View.GONE);
		if (show) root.findViewById(R.id.fbPlayTree).setVisibility(View.GONE);
		if (searchRow != null) searchRow.setVisibility(show ? View.GONE : View.VISIBLE);
	}

	private void initSafBrowser() {
		if (mActivity == null) return;
		++loadGeneration;
		clearSearchBox();
		safTreeUri = com.xperia64.timidityae.util.MidiFolderVault.getTreeUri(mActivity);
		safDocIdStack.clear();
		safNameStack.clear();
		if (safTreeUri == null) {
			View root = getView();
			if (root != null) {
				android.widget.TextView pathView = root.findViewById(R.id.path);
				if (pathView != null) pathView.setText(R.string.fb_choose_folder);
			}
			showSafEmptyPrompt(true);
			if (root != null) ((android.widget.TextView) root.findViewById(R.id.fbSafEmptyText)).setText(R.string.fb_saf_empty_hint);
			if (mCallback != null) mCallback.needFileBackCallback(false);
			return;
		}
		showSafEmptyPrompt(false);
		String rootDocId = android.provider.DocumentsContract.getTreeDocumentId(safTreeUri);
		String rootLabel = com.xperia64.timidityae.util.MidiFolderVault.getLabel(mActivity);
		safDocIdStack.add(rootDocId);
		safNameStack.add(rootLabel == null || rootLabel.isEmpty() ? "MIDI" : rootLabel);
		loadSafCurrentDir(false);
	}

	private String buildSafBreadcrumb() { return buildSafBreadcrumb(safNameStack); } private static String buildSafBreadcrumb(List<String> nameStack) {
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < nameStack.size(); i++) {
			if (i > 0) sb.append('/');
			sb.append(nameStack.get(i));
		}
		return sb.toString();
	}

	private void loadSafCurrentDir(boolean clearSearch) { loadSafCurrentDir(clearSearch, null, null); } private void loadSafCurrentDir(boolean clearSearch, final ArrayList<String> targetDocIdStack, final ArrayList<String> targetNameStack) {
		if (clearSearch && !searchQuery.isEmpty()) clearSearchBox();
		final Activity activity = mActivity;
		if (activity == null) return;
		final List<String> docStack = targetDocIdStack != null ? targetDocIdStack : safDocIdStack; final List<String> nameStack = targetNameStack != null ? targetNameStack : safNameStack; if (safTreeUri == null || docStack.isEmpty()) {
			initSafBrowser();
			return;
		}
		final android.net.Uri tree = safTreeUri;
		final String docId = docStack.get(docStack.size() - 1);
		final boolean hasParent = docStack.size() > 1;
		final String breadcrumb = buildSafBreadcrumb(nameStack);
		final int generation = ++loadGeneration;
		final Context appCtx = activity.getApplicationContext();
		new Thread(() -> {
			List<MidiFolderVault.SafItem> items = MidiFolderVault.tryListChildren(
					appCtx, tree, docId, SettingsStorage.showHiddenFiles, null);
			if (items == null) {
				activity.runOnUiThread(() -> {
					if (generation != loadGeneration || !isAdded() || getView() == null) return;
					showSafEmptyPrompt(true);
					((android.widget.TextView) getView().findViewById(R.id.path)).setText(breadcrumb);
					((android.widget.TextView) getView().findViewById(R.id.fbSafEmptyText)).setText(R.string.fb_read_failed);
					if (mCallback != null) mCallback.needFileBackCallback(hasParent);
				});
				return;
			}
			Listing out = new Listing();
			out.resolvedPath = breadcrumb;
			out.updateBack = true;
			out.back = hasParent;
			if (hasParent) {
				out.names.add(Globals.parentString);
				out.paths.add(Globals.parentString);
				out.dirs.add(true);
				out.docIds.add(null);
			}
			for (com.xperia64.timidityae.util.MidiFolderVault.SafItem item : items) {
				out.names.add(item.isDir ? (item.name + File.separator) : item.name);
				out.paths.add(item.uri.toString());
				out.dirs.add(item.isDir);
				out.docIds.add(item.documentId);
			}
			activity.runOnUiThread(() -> {
				if (generation != loadGeneration) return;
				if (!isAdded() || mActivity == null || getView() == null) return;
				showSafEmptyPrompt(false);
				applyListing(out, breadcrumb);
				if (targetDocIdStack != null && targetNameStack != null) { safDocIdStack.clear(); safDocIdStack.addAll(targetDocIdStack); safNameStack.clear(); safNameStack.addAll(targetNameStack); }
			});
		}, "timidity-saf-browser").start();
	}

	private void searchSafSubtree(final String query) {
		final Activity activity = mActivity;
		if (activity == null || safTreeUri == null || safDocIdStack.isEmpty()) return;
		final android.net.Uri tree = safTreeUri;
		final String docId = safDocIdStack.get(safDocIdStack.size() - 1);
		final String breadcrumb = buildSafBreadcrumb();
		final String needle = query.toLowerCase(Locale.ROOT);
		final int generation = ++loadGeneration;
		final Context appCtx = activity.getApplicationContext();
		new Thread(() -> {
			List<com.xperia64.timidityae.util.MidiFolderVault.SafItem> items =
					com.xperia64.timidityae.util.MidiFolderVault.searchTree(
							appCtx, tree, docId, needle, SettingsStorage.showHiddenFiles, null, 10, 500);
			Listing out = new Listing();
			out.resolvedPath = breadcrumb;
			for (com.xperia64.timidityae.util.MidiFolderVault.SafItem item : items) {
				out.names.add(item.name);
				out.paths.add(item.uri.toString());
				out.dirs.add(false);
				out.docIds.add(item.documentId);
			}
			activity.runOnUiThread(() -> {
				if (generation != loadGeneration) return;
				if (!isAdded() || mActivity == null || getView() == null) return;
				showSafEmptyPrompt(false);
				applyListing(out, breadcrumb);
			});
		}, "timidity-saf-search").start();
	}

	private static String baseFileName(String name) {
		if (name == null) return "track.mid";
		int slash = name.lastIndexOf('/');
		return slash >= 0 ? name.substring(slash + 1) : name;
	}

	@Override
	public void onResume() {
		super.onResume();
		// A folder can also be changed in Settings or while the Activity is recreated.
		if (safMode && !java.util.Objects.equals(safTreeUri, MidiFolderVault.getTreeUri(mActivity))) {
			initSafBrowser();
		}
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
		if (safMode) {
			android.net.Uri current = mActivity != null
					? com.xperia64.timidityae.util.MidiFolderVault.getTreeUri(mActivity) : null;
			if (current == null || !current.equals(safTreeUri)) {
				initSafBrowser();
				return;
			}
			if (!searchQuery.isEmpty()) {
				searchSafSubtree(searchQuery);
			} else {
				loadSafCurrentDir(false);
			}
			return;
		}
		if (!searchQuery.isEmpty()) {
			searchSubtree(currPath, searchQuery);
		} else {
			getDirInternal(currPath, false);
		}
	}

	public void getDir(String dirPath) {
		// Legacy service callbacks carry raw filesystem paths, sometimes only
		// the displayed breadcrumb. Never replace a granted tree with that list.
		if (safMode) {
			refresh();
			return;
		}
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
		safDocIds = listing.docIds;
		safDisplayNames = listing.names;
		currentListing = listing;
        showFiles();
    }

    private Thread scanWorker;
    private androidx.appcompat.app.AlertDialog scanDialog;

    private void cancelTree() {
        if (scanWorker != null) scanWorker.interrupt();
        scanWorker = null;
        if (scanDialog != null) scanDialog.dismiss();
        scanDialog = null;
    }

    private void playTree() {
        if (scanWorker != null || !isResumed() || choosing || !searchQuery.isEmpty()) return;
        final android.net.Uri tree = safMode ? safTreeUri : null;
        if (safMode && (tree == null || safDocIdStack.isEmpty())) return;
        final String root = safMode ? safDocIdStack.get(safDocIdStack.size()-1) : currPath;
        if (root == null || root.isEmpty()) return;
        final Context app = requireContext().getApplicationContext();
        final boolean hidden = SettingsStorage.showHiddenFiles;
        final String extensions = Globals.getSupportedExtensions();
        final boolean descending = sortMode == R.string.lib_desc;
        final int generation = loadGeneration;
        scanDialog = new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.fb_tree_label)
                .setMessage(getString(R.string.fb_tree_progress,0))
                .setNegativeButton(android.R.string.cancel,(dialog,which) -> cancelTree())
                .setOnCancelListener(dialog -> cancelTree()).show();
        scanWorker = new Thread(() -> {
            Thread worker = Thread.currentThread();
            long[] reported = {0};
            try {
                android.content.SharedPreferences.Editor sources = tree == null ? null : MusicDocument.sources(app).edit();
                ArrayList<String> songs = FolderQueue.collect(root, (id, tracks, folders) -> {
                    int start = tracks.size();
                    if (tree != null) {
                        for (MidiFolderVault.SafItem item : MidiFolderVault.listChildren(app,tree,id,hidden,extensions)) {
                            if (worker.isInterrupted()) return;
                            if (item.isDir) folders.add(item.documentId);
                            else tracks.add(MusicDocument.register(app,sources,item.uri,item.name));
                        }
                    } else {
                        File parent = new File(id).getCanonicalFile();
                        File[] files = parent.listFiles();
                        if (files == null) {
                            if (id.equals(root)) throw new java.io.IOException("Unreadable folder");
                            return;
                        }
                        Arrays.sort(files,new FileComparator());
                        for (File file : files) {
                            if (worker.isInterrupted()) return;
                            if (!hidden && file.getName().startsWith(".")) continue;
                            if (file.isDirectory()) {
                                String canonical = file.getCanonicalPath();
                                if (canonical.equals(file.getAbsolutePath())) folders.add(canonical);
                            } else {
                                String ext = Globals.getFileExtension(file);
                                if (ext != null && extensions.contains("*"+ext+"*") && file.isFile() && file.canRead())
                                    tracks.add(file.getAbsolutePath());
                            }
                        }
                    }
                    if (descending) java.util.Collections.reverse(tracks.subList(start,tracks.size()));
                }, worker::isInterrupted, count -> {
                    long now = android.os.SystemClock.elapsedRealtime();
                    if (now - reported[0] < 200) return;
                    reported[0] = now;
                    searchHandler.post(() -> {
                        if (worker == scanWorker && scanDialog != null && isAdded())
                            scanDialog.setMessage(getString(R.string.fb_tree_progress,count));
                    });
                });
                if (songs == null || worker.isInterrupted()) return;
                if (sources != null && !songs.isEmpty() && !sources.commit())
                    throw new java.io.IOException("Cannot save track sources");
                searchHandler.post(() -> finishTree(worker,generation,songs));
            } catch (java.io.IOException | RuntimeException failure) {
                android.util.Log.w("FolderQueue","Folder playback scan failed",failure);
                searchHandler.post(() -> finishTree(worker,generation,null));
            }
        },"synthdeck-folder-queue");
        scanWorker.start();
    }

    private void finishTree(Thread worker,int generation,ArrayList<String> songs) {
        if (worker != scanWorker) return;
        scanWorker = null;
        if (scanDialog != null) scanDialog.dismiss();
        scanDialog = null;
        if (!isResumed() || getView() == null || generation != loadGeneration) return;
        if (songs == null || songs.isEmpty()) {
            Toast.makeText(requireContext(),songs == null ? R.string.fb_tree_error : R.string.fb_tree_empty,
                    Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(requireContext(),getString(R.string.fb_tree_ready,songs.size()),Toast.LENGTH_SHORT).show();
        ((TimidityActivity)requireActivity()).selectedSong(songs,0,true,false,true);
    }

    private Listing currentListing;
    private final java.util.LinkedHashMap<String,String> picked = new java.util.LinkedHashMap<>();
    private boolean choosing;
    private File destination;
    private int sortMode;

    public void beginSelection(File target) {
        destination = target;
        choosing = true;
        updateTools();
    }

    private void updateTools() {
        if (getView()==null) return;
        android.widget.LinearLayout bar = getView().findViewById(R.id.libBar);
        bar.removeAllViews();
        if (path==null) return;
        getView().findViewById(R.id.fbPlayTree).setVisibility(!choosing && searchQuery.isEmpty()
                && (!safMode || !safDocIdStack.isEmpty()) ? View.VISIBLE : View.GONE);
        if (!choosing) {
            LibraryActions.label(bar,getString(R.string.lib_songs,java.util.Collections.frequency(isDir,false)));
            LibraryActions.button(bar,R.string.lib_sort,false,()->LibraryActions.menu(requireContext(),
                getString(R.string.lib_sort),new int[]{R.string.lib_original,R.string.lib_asc,R.string.lib_desc},
                id->{sortMode=id; showFiles();}));
            LibraryActions.button(bar,R.string.lib_pick,true,()->beginSelection(null));
        } else {
            LibraryActions.button(bar,R.string.lib_done,false,this::finishSelection);
            LibraryActions.label(bar,getString(R.string.lib_selected,picked.size()));
            LibraryActions.button(bar,R.string.lib_all,false,()->{
                if (path == null || isDir == null || safDisplayNames == null) return; int n = Math.min(path.size(), Math.min(isDir.size(), safDisplayNames.size())); for(int i=0;i<n;i++) if(!isDir.get(i)) picked.put(path.get(i),safDisplayNames.get(i));
                updateTools();
            });
            if(!picked.isEmpty()) LibraryActions.button(bar,R.string.lib_more,true,this::selectionMenu);
        }
        if(getListAdapter()!=null) ((android.widget.BaseAdapter)getListAdapter()).notifyDataSetChanged();
    }

    private void finishSelection() {
        choosing=false;
        destination=null;
        picked.clear();
        updateTools();
    }

    private void selectionMenu() {
        LibraryActions.menu(requireContext(),getString(R.string.lib_selected,picked.size()),
            new int[]{R.string.lib_save,R.string.lib_review,R.string.lib_play},id->{
                if (!isAdded() || !(mActivity instanceof TimidityActivity)) return; if(id==R.string.lib_review) {
                    ArrayList<String> keys=new ArrayList<>(picked.keySet());
                    boolean[] checked=new boolean[keys.size()];
                    java.util.Arrays.fill(checked,true);
                    new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.lib_review).setMultiChoiceItems(picked.values().toArray(new String[0]),checked,
                            (d,i,b)->checked[i]=b)
                        .setPositiveButton(android.R.string.ok,(d,n)->{
                            if (!isAdded() || !(mActivity instanceof TimidityActivity)) return; for(int i=0;i<keys.size();i++) if(!checked[i]) picked.remove(keys.get(i));
                            updateTools();
                        }).setNegativeButton(android.R.string.cancel,null).show();
                    return;
                }
                Context c=requireContext().getApplicationContext();
                android.content.SharedPreferences.Editor ed=com.xperia64.timidityae.util.MusicDocument.sources(c).edit();
                ArrayList<String> songs=new ArrayList<>();
                for(String key:picked.keySet()) songs.add(key.startsWith("content://") ?
                    com.xperia64.timidityae.util.MusicDocument.register(c,ed,android.net.Uri.parse(key),baseFileName(picked.get(key))) : key);
                ed.apply();
                if(id==R.string.lib_play) ((TimidityActivity)requireActivity()).selectedSong(songs,0,true,false,true);
                else LibraryActions.choose(requireContext(),songs,destination,()->{
                    if (!isAdded() || !(mActivity instanceof TimidityActivity)) return; finishSelection();
                    if(isAdded()) ((TimidityActivity)requireActivity()).libraryChanged();
                });
            });
    }

    private void toggleFile(int i) {
        if (path == null || safDisplayNames == null || i < 0 || i >= path.size() || i >= safDisplayNames.size()) return; String key=path.get(i);
        if(picked.remove(key)==null) picked.put(key,safDisplayNames.get(i));
        choosing=true;
        updateTools();
    }

    private void showFiles() {
        Listing source=currentListing;
        if(source==null || getView()==null || mActivity==null || !isAdded()) return;
        ArrayList<Integer> order=new ArrayList<>();
        for(int i=0;i<source.names.size();i++) order.add(i);
        if(sortMode==R.string.lib_asc || sortMode==R.string.lib_desc) order.sort((x,y)->{
            if(source.dirs.get(x)) return source.dirs.get(y)?0:-1;
            if(source.dirs.get(y)) return 1;
            return (sortMode==R.string.lib_desc?-1:1)*baseFileName(source.names.get(x)).compareToIgnoreCase(baseFileName(source.names.get(y)));
        });
        Listing listing=new Listing();
        listing.updateBack=source.updateBack;
        listing.back=source.back;
        for(int i:order) {
            listing.names.add(source.names.get(i));
            listing.paths.add(source.paths.get(i));
            listing.dirs.add(source.dirs.get(i));
            listing.docIds.add(i<source.docIds.size()?source.docIds.get(i):null);
        }
        path=listing.paths;
        isDir=listing.dirs;
        safDocIds=listing.docIds;
        safDisplayNames=listing.names;
        ArrayAdapter<String> fileList = new ArrayAdapter<String>(mActivity,R.layout.library_row,listing.names) {
            @Override public View getView(int i, View recycled, ViewGroup parent) {
                View row=recycled!=null?recycled:LayoutInflater.from(getContext()).inflate(R.layout.library_row,parent,false);
                boolean dir=listing.dirs.get(i);
                String raw=listing.names.get(i);
                android.widget.TextView title=row.findViewById(R.id.menuRowText);
                title.setText(dir?raw:baseFileName(raw));
                title.setTextSize(SettingsStorage.getListFontSizeSp(getContext()));
                android.widget.TextView sub=row.findViewById(R.id.libSub);
                sub.setVisibility(dir?View.GONE:View.VISIBLE);
                String ext=Globals.getFileExtension(raw);
                sub.setText(raw.lastIndexOf('/')>0?raw.substring(0,raw.lastIndexOf('/')):
                    (ext==null?"":ext.substring(1).toUpperCase(Locale.ROOT)));
                android.widget.ImageView icon=row.findViewById(R.id.libIcon);
                icon.setImageResource(dir?R.drawable.ic_nav_files:R.drawable.ic_nav_player);
                icon.setVisibility(choosing&&!dir?View.GONE:View.VISIBLE);
                android.widget.CheckBox check=row.findViewById(R.id.libCheck);
                check.setVisibility(choosing&&!dir?View.VISIBLE:View.GONE);
                check.setChecked(picked.containsKey(listing.paths.get(i)));
                android.widget.ImageButton more=row.findViewById(R.id.libMore);
                more.setVisibility(dir||choosing?View.GONE:View.VISIBLE);
                more.setImageResource(R.drawable.ic_menu_add);
                more.setContentDescription(getContext().getString(R.string.lib_pick)+" "+title.getText());
                more.setOnClickListener(v->toggleFile(i));
                // A focusable child suppresses ListView item clicks on Android.
                // Keep the separate add action touchable without taking row focus.
                more.setFocusable(false);
                ((ViewGroup) row).setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                return row;
            }
        };
        getListView().setFastScrollEnabled(true);
		getListView().setOnItemLongClickListener(longClick);
		setListAdapter(fileList);
        updateTools();
		if (listing.updateBack && mCallback != null) {
			mCallback.needFileBackCallback(listing.back);
		}
	}

	private static final class Listing {
		final List<String> names = new ArrayList<>();
		final List<String> paths = new ArrayList<>();
		final List<Boolean> dirs = new ArrayList<>();
		final List<String> docIds = new ArrayList<>();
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
					} else if (file.isDirectory()) {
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
		if (choosing && !isDir.get(position)) { toggleFile(position); return; }
        if (safMode) {
			if (isDir.get(position)) {
				String clickedPath = path.get(position);
				if (Globals.parentString.equals(clickedPath)) {
					navigateUp();
				} else if (safDocIds != null && position < safDocIds.size() && safDocIds.get(position) != null) {
					String folderName = (safDisplayNames != null && position < safDisplayNames.size())
							? safDisplayNames.get(position) : "";
					if (folderName.endsWith(File.separator)) {
						folderName = folderName.substring(0, folderName.length() - 1);
					}
					ArrayList<String> targetDocIdStack = new ArrayList<>(safDocIdStack); ArrayList<String> targetNameStack = new ArrayList<>(safNameStack); targetDocIdStack.add(safDocIds.get(position));
					targetNameStack.add(folderName);
					loadSafCurrentDir(true, targetDocIdStack, targetNameStack);
				}
			} else if (mActivity instanceof TimidityActivity) {
				Context appCtx = mActivity.getApplicationContext();
				android.content.SharedPreferences.Editor ed = com.xperia64.timidityae.util.MusicDocument.sources(appCtx).edit();
				ArrayList<String> files = new ArrayList<>();
				int clickedIdx = -1;
				for (int i = 0; i < path.size(); i++) {
					if (i < isDir.size() && !isDir.get(i)) {
						String uriStr = path.get(i);
						String dispName = (safDisplayNames != null && i < safDisplayNames.size())
								? safDisplayNames.get(i) : uriStr;
						String virtualPath = com.xperia64.timidityae.util.MusicDocument.register(
								appCtx, ed, android.net.Uri.parse(uriStr), baseFileName(dispName));
						if (i == position) clickedIdx = files.size();
						files.add(virtualPath);
					}
				}
				ed.apply();
				if (clickedIdx >= 0) {
					((TimidityActivity) mActivity).selectedSong(files, clickedIdx, true, false, true);
				}
			}
			fixLongClick();
			return;
		}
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
			int clickedIdx = -1;
			for (int i = 0; i < path.size(); i++) {
				if (i < isDir.size() && !isDir.get(i)) {
					if (i == position) clickedIdx = files.size(); files.add(path.get(i));
					// clickedIdx tracked directly above
				}
			}
			if (clickedIdx >= 0 && mActivity instanceof TimidityActivity) ((TimidityActivity) mActivity).selectedSong(files, clickedIdx, true, false, true);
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
		if (com.xperia64.timidityae.util.MidiFolderVault.hasFolder(mActivity)) return;
		Toast.makeText(mActivity, String.format("[%1$s] %2$s", file.getName(),
				mActivity.getResources().getString(R.string.fb_cread)), Toast.LENGTH_SHORT).show();
	}

	@Override
	public void onDestroyView() {
		++loadGeneration;
        cancelTree();
		if (pendingSearch != null) {
			searchHandler.removeCallbacks(pendingSearch);
			pendingSearch = null;
		}
		gotDir = false;
		searchQuery = "";
		searchBox = null;
		searchClearBtn = null;
		folderSwitchBtn = null;
		safEmptyState = null;
		safPickBtn = null;
		super.onDestroyView();
	}

	@Override
	public void onSaveInstanceState(Bundle outState) {
		super.onSaveInstanceState(outState);
		outState.putString(Constants.currFoldKey, currPath);
	}
}
