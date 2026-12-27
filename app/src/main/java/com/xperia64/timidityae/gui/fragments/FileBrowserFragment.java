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
import com.xperia64.timidityae.util.MidiTitleLoader;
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
	private final SafRetryController safRetry = new SafRetryController();
	private ActionFileBackListener mCallback;
	private Activity mActivity;
	private android.widget.EditText searchBox;
	private View searchClearBtn;
	private View folderSwitchBtn;
	private View safEmptyState;
	private View safPickBtn;
	private View safSetupBtn;
	private String searchQuery = "";
	private final android.os.Handler searchHandler = new android.os.Handler(android.os.Looper.getMainLooper());
	private Runnable pendingSearch;
	private Runnable safRetryTask;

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

	private String pendingSafTreeUri;
	private ArrayList<String> pendingSafDocIdStack;
	private ArrayList<String> pendingSafNameStack;

	@Override
	public void onCreate(Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);
		if (savedInstanceState != null) {
			currPath = savedInstanceState.getString(Constants.currFoldKey);
			pendingSafTreeUri = savedInstanceState.getString("saf_tree_uri");
			pendingSafDocIdStack = savedInstanceState.getStringArrayList("saf_doc_id_stack");
			pendingSafNameStack = savedInstanceState.getStringArrayList("saf_name_stack");
		}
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
		safSetupBtn = view.findViewById(R.id.fbSafSetupBtn);
		safMode = com.xperia64.timidityae.util.SafPathResolver.shouldUseSafMode() || com.xperia64.timidityae.util.MidiFolderVault.hasFolder(mActivity);
		if (folderSwitchBtn != null) {
			folderSwitchBtn.setVisibility(safMode ? View.VISIBLE : View.GONE);
			folderSwitchBtn.setOnClickListener(v -> pickMidiFolder());
		}
		if (safPickBtn != null) {
			safPickBtn.setOnClickListener(v -> pickMidiFolder());
		}
		if (safSetupBtn != null) {
			safSetupBtn.setOnClickListener(v -> {
				if (mActivity == null) return;
				com.xperia64.timidityae.util.SynthDeckFolderSetup.launchSetupPicker(mActivity, result -> {
					if (result != null && result.success) onMidiFolderPicked();
				});
			});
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

	public boolean exitSelectionMode() {
		if (!choosing) return false;
		finishSelection();
		return true;
	}

	public void refreshPlaybackHighlight() {
		if (!isAdded() || getView() == null) return;
		if (getListAdapter() instanceof android.widget.BaseAdapter) {
			((android.widget.BaseAdapter) getListAdapter()).notifyDataSetChanged();
		}
	}

	public boolean navigateUp() {
		if (safMode) {
			if (safRetry.consumeNavigateUpFromPrompt()) {
				cancelSafRetry();
				loadSafCurrentDir(false);
				return true;
			}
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
		if (!searchQuery.isEmpty() && currPath != null) {
			clearSearchBox();
			getDirInternal(currPath, false);
			return true;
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

	private void cancelSafRetry() {
		if (safRetryTask != null) {
			searchHandler.removeCallbacks(safRetryTask);
			safRetryTask = null;
		}
	}

	private void clearSafRetryState() {
		cancelSafRetry();
		safRetry.clearAll();
	}

	private void showSafPrompt(String breadcrumb, boolean hasParent, int messageRes) {
		View root = getView();
		if (root == null) return;
		showSafEmptyPrompt(true);
		android.widget.TextView pathView = root.findViewById(R.id.path);
		if (pathView != null) pathView.setText(breadcrumb);
		android.widget.TextView emptyText = root.findViewById(R.id.fbSafEmptyText);
		if (emptyText != null) emptyText.setText(messageRes);
		if (mCallback != null) mCallback.needFileBackCallback(hasParent);
	}

	private void scheduleSafRetry(final int generation, long delayMs) {
		cancelSafRetry();
		safRetryTask = () -> {
			safRetryTask = null;
			if (!isAdded() || !isResumed() || mActivity == null || getView() == null) return;
			if (generation != safRetry.currentGeneration()) return;
			ArrayList<String> docs = safRetry.getPendingDocIdStack();
			ArrayList<String> names = safRetry.getPendingNameStack();
			loadSafCurrentDir(false, docs, names);
		};
		searchHandler.postDelayed(safRetryTask, delayMs);
	}

	private void initSafBrowser() {
		if (mActivity == null) return;
		cancelSafRetry();
		safRetry.beginReset();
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
		if (pendingSafTreeUri != null && pendingSafTreeUri.equals(safTreeUri.toString())
				&& pendingSafDocIdStack != null && !pendingSafDocIdStack.isEmpty()
				&& pendingSafNameStack != null && pendingSafNameStack.size() == pendingSafDocIdStack.size()) {
			safDocIdStack.addAll(pendingSafDocIdStack);
			safNameStack.addAll(pendingSafNameStack);
		} else {
			String rootDocId = android.provider.DocumentsContract.getTreeDocumentId(safTreeUri);
			String rootLabel = com.xperia64.timidityae.util.MidiFolderVault.getLabel(mActivity);
			safDocIdStack.add(rootDocId);
			safNameStack.add(rootLabel == null || rootLabel.isEmpty() ? "MIDI" : rootLabel);
		}
		pendingSafTreeUri = null;
		pendingSafDocIdStack = null;
		pendingSafNameStack = null;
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
		cancelSafRetry();
		final android.net.Uri tree = safTreeUri;
		final ArrayList<String> docStackCopy = new ArrayList<>(docStack);
		final ArrayList<String> nameStackCopy = new ArrayList<>(nameStack);
		final String docId = docStackCopy.get(docStackCopy.size() - 1);
		final boolean hasParent = docStackCopy.size() > 1;
		final String breadcrumb = buildSafBreadcrumb(nameStackCopy);
		final int generation = safRetry.beginLoad(docStackCopy, nameStackCopy);
		final Context appCtx = activity.getApplicationContext();
		new Thread(() -> {
			final List<MidiFolderVault.SafItem> items = MidiFolderVault.tryListChildren(
					appCtx, tree, docId, SettingsStorage.showHiddenFiles, null);
			final int treeHealth = (items == null || items.isEmpty())
					? MidiFolderVault.checkTreeHealth(appCtx, tree)
					: MidiFolderVault.TREE_HEALTHY;
			final Listing out;
			if (items != null && (!items.isEmpty() || treeHealth == MidiFolderVault.TREE_HEALTHY)) {
				out = new Listing();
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
			} else {
				out = null;
			}
			activity.runOnUiThread(() -> {
				if (!isAdded() || mActivity == null || getView() == null) return;
				SafRetryController.Outcome outcome = safRetry.onLoadResult(
						generation, items == null, items == null || items.isEmpty(),
						treeHealth, docStackCopy, nameStackCopy);
				if (outcome.action == SafRetryController.Action.STALE) return;
				if (outcome.action == SafRetryController.Action.SCHEDULE_RETRY) {
					showSafPrompt(breadcrumb, hasParent, R.string.fb_storage_retrying);
					scheduleSafRetry(outcome.generation, outcome.delayMs);
					return;
				}
				if (outcome.action == SafRetryController.Action.RETRY_CAPPED
						|| outcome.action == SafRetryController.Action.FAILED) {
					cancelSafRetry();
					showSafPrompt(breadcrumb, hasParent, R.string.fb_read_failed);
					return;
				}
				cancelSafRetry();
				showSafEmptyPrompt(false);
				applyListing(out, breadcrumb);
				if (targetDocIdStack != null && targetNameStack != null) {
					safDocIdStack.clear();
					safDocIdStack.addAll(targetDocIdStack);
					safNameStack.clear();
					safNameStack.addAll(targetNameStack);
				}
			});
		}, "timidity-saf-browser").start();
	}

	private void searchSafSubtree(final String query) {
		final Activity activity = mActivity;
		if (activity == null || safTreeUri == null || safDocIdStack.isEmpty()) return;
		final android.net.Uri tree = safTreeUri;
		final String docId = safDocIdStack.get(safDocIdStack.size() - 1);
		final String breadcrumb = buildSafBreadcrumb();
		cancelSafRetry();
		final String needle = query.toLowerCase(Locale.ROOT);
		final int generation = safRetry.beginSearch();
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
				if (generation != safRetry.currentGeneration()) return;
				if (!isAdded() || mActivity == null || getView() == null) return;
				showSafEmptyPrompt(false);
				applyListing(out, breadcrumb);
			});
		}, "timidity-saf-search").start();
	}

	static String baseFileName(String name) {
		if (name == null) return "track.mid";
		int slash = name.lastIndexOf('/');
		return slash >= 0 ? name.substring(slash + 1) : name;
	}

	private boolean syncSafMode() {
		boolean nextSaf = com.xperia64.timidityae.util.SafPathResolver.shouldUseSafMode()
				|| (mActivity != null && com.xperia64.timidityae.util.MidiFolderVault.hasFolder(mActivity));
		boolean changed = (nextSaf != safMode);
		safMode = nextSaf;
		if (folderSwitchBtn != null) {
			folderSwitchBtn.setVisibility(safMode ? View.VISIBLE : View.GONE);
		}
		return changed;
	}

	@Override
	public void onResume() {
		super.onResume();
		// A folder can also be changed in Settings or while the Activity is recreated.
		boolean modeChanged = syncSafMode();
		boolean treeChanged = safMode && !java.util.Objects.equals(safTreeUri, MidiFolderVault.getTreeUri(mActivity));
		if (safMode && (modeChanged || treeChanged)) {
			initSafBrowser();
		} else if (safMode) {
			SafRetryController.TargetStack resumeTarget = safRetry.resolveResumeTarget();
			if (resumeTarget != null) {
				loadSafCurrentDir(false, resumeTarget.docIds, resumeTarget.names);
			}
		} else if (modeChanged) {
			getDirInternal(currPath, false);
		}
		if (getListAdapter() instanceof android.widget.BaseAdapter) {
			((android.widget.BaseAdapter) getListAdapter()).notifyDataSetChanged();
		}
	}

	@Override
	public void onPause() {
		cancelSafRetry();
		super.onPause();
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
		clearSafRetryState();
		mActivity = null;
		mCallback = null;
		super.onDetach();
	}

	@Override
	public void onDestroy() {
		clearSafRetryState();
		mActivity = null;
		mCallback = null;
		super.onDestroy();
	}

	public void refresh() {
		boolean modeChanged = syncSafMode();
		if (safMode) {
			if (modeChanged) {
				initSafBrowser();
				return;
			}
			android.net.Uri current = mActivity != null
					? com.xperia64.timidityae.util.MidiFolderVault.getTreeUri(mActivity) : null;
			if (current == null || !current.equals(safTreeUri)) {
				initSafBrowser();
				return;
			}
			if (!searchQuery.isEmpty()) {
				searchSafSubtree(searchQuery);
			} else {
				SafRetryController.TargetStack refreshTarget = safRetry.resolveRefreshTarget(safDocIdStack, safNameStack);
				if (refreshTarget != null) {
					loadSafCurrentDir(false, refreshTarget.docIds, refreshTarget.names);
				} else {
					loadSafCurrentDir(false);
				}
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
		final int generation = safRetry.nextGeneration();
		new Thread(new Runnable() {
			@Override
			public void run() {
				final Listing listing = scanDir(requested);
				activity.runOnUiThread(new Runnable() {
					@Override
					public void run() {
						if (generation != safRetry.currentGeneration()) return;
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
		final int generation = safRetry.nextGeneration();
		final String needle = query.toLowerCase(Locale.ROOT);
		new Thread(new Runnable() {
			@Override
			public void run() {
				final Listing listing = scanSubtree(baseDir, needle);
				activity.runOnUiThread(new Runnable() {
					@Override
					public void run() {
						if (generation != safRetry.currentGeneration()) return;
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
        final int generation = safRetry.currentGeneration();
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
                        List<MidiFolderVault.SafItem> children = MidiFolderVault.tryListChildren(app,tree,id,hidden,extensions);
                        if (children == null) {
                            if (id.equals(root)) throw new java.io.IOException("Unreadable SAF folder");
                            return;
                        }
                        for (MidiFolderVault.SafItem item : children) {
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
                                if (ext != null && extensions.contains("*"+ext+"*") && file.isFile() && file.canRead() && file.length() > 0)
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
        if (!isResumed() || getView() == null || generation != safRetry.currentGeneration()) return;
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
    private androidx.appcompat.app.AlertDialog reviewDialog;

    public void beginSelection(File target) {
        destination = target;
        choosing = true;
        updateTools();
    }

    private void updateTools() {
        if (!isAdded() || getView()==null) return;
        android.widget.LinearLayout bar = getView().findViewById(R.id.libBar);
        if (path==null) return;
        getView().findViewById(R.id.fbPlayTree).setVisibility(!choosing && searchQuery.isEmpty()
                && (!safMode || !safDocIdStack.isEmpty()) ? View.VISIBLE : View.GONE);
        if (!choosing) {
            bar.removeAllViews();
            LibraryActions.label(bar,getString(R.string.lib_songs,java.util.Collections.frequency(isDir,false)));
            LibraryActions.button(bar,R.string.lib_sort,false,()->LibraryActions.menu(requireContext(),
                getString(R.string.lib_sort),new int[]{R.string.lib_original,R.string.lib_asc,R.string.lib_desc},
                id->{sortMode=id; showFiles();}));
            LibraryActions.button(bar,R.string.fb_pick_songs,true,()->beginSelection(null));
        } else {
            if (bar.findViewById(R.id.fbSelectionCount) == null) {
                bar.removeAllViews();
                LayoutInflater.from(bar.getContext()).inflate(R.layout.file_selection, bar, true);
                bar.findViewById(R.id.fbCancelSelection).setOnClickListener(v -> finishSelection());
                bar.findViewById(R.id.fbPickAll).setOnClickListener(v -> {
                    selectAllSelectable(safMode, path, isDir, safDisplayNames, picked);
                    updateTools();
                });
                bar.findViewById(R.id.fbReviewSelection).setOnClickListener(v -> reviewSelection());
                bar.findViewById(R.id.fbPlaySelection).setOnClickListener(v -> useSelection(true));
                bar.findViewById(R.id.fbAddSelection).setOnClickListener(v -> useSelection(false));
            }
            boolean hasSongs = !picked.isEmpty();
            android.widget.TextView count = bar.findViewById(R.id.fbSelectionCount);
            count.setText(hasSongs ? getString(R.string.fb_picked_count, picked.size())
                    : getString(R.string.fb_pick_hint));
            android.widget.TextView target = bar.findViewById(R.id.fbSelectionTarget);
            target.setVisibility(destination == null ? View.GONE : View.VISIBLE);
            if (destination != null) target.setText(getString(R.string.fb_pick_target, LibraryActions.title(destination)));
            bar.findViewById(R.id.fbPickAll).setEnabled(isDir.contains(false));
            bar.findViewById(R.id.fbReviewSelection).setEnabled(hasSongs);
            bar.findViewById(R.id.fbPlaySelection).setEnabled(hasSongs);
            bar.findViewById(R.id.fbAddSelection).setEnabled(hasSongs);
        }
        if(getListAdapter()!=null) ((android.widget.BaseAdapter)getListAdapter()).notifyDataSetChanged();
    }

    private void finishSelection() {
        choosing=false;
        destination=null;
        picked.clear();
        updateTools();
    }

    private void reviewSelection() {
        if (!isAdded() || picked.isEmpty()) return;
        if (reviewDialog != null) {
            reviewDialog.dismiss();
            reviewDialog = null;
        }
        ArrayList<String> keys = new ArrayList<>(picked.keySet());
        boolean[] checked = new boolean[keys.size()];
        java.util.Arrays.fill(checked, true);
        reviewDialog = new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.lib_review)
            .setMultiChoiceItems(picked.values().toArray(new String[0]), checked, (d,i,b) -> checked[i] = b)
            .setPositiveButton(android.R.string.ok, (d,n) -> {
                if (!isAdded() || getView() == null) return;
                for (int i = 0; i < keys.size(); i++) if (!checked[i]) picked.remove(keys.get(i));
                updateTools();
            })
            .setNeutralButton(R.string.fb_clear_picks, (d,n) -> {
                if (!isAdded() || getView() == null) return;
                picked.clear();
                updateTools();
            })
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener(d -> { if (reviewDialog == d) reviewDialog = null; })
            .show();
    }

    private void useSelection(boolean play) {
        if (!isAdded() || picked.isEmpty() || !(getActivity() instanceof TimidityActivity)) return;
        Context c = requireContext().getApplicationContext();
        android.content.SharedPreferences.Editor ed = com.xperia64.timidityae.util.MusicDocument.sources(c).edit();
        ArrayList<String> songs = new ArrayList<>();
        for (String key : picked.keySet()) {
            songs.add(key.startsWith("content://") ?
                    com.xperia64.timidityae.util.MusicDocument.register(c, ed, android.net.Uri.parse(key),
                            baseFileName(picked.get(key))) : key);
        }
        ed.apply();
        if (play) {
            ((TimidityActivity) requireActivity()).selectedSong(songs, 0, true, false, true);
            return;
        }
        LibraryActions.choose(requireContext(), songs, destination, () -> {
            if (!isAdded() || !(getActivity() instanceof TimidityActivity)) return;
            finishSelection();
            ((TimidityActivity) requireActivity()).libraryChanged();
        });
    }

    static boolean isSelectableEntry(boolean safMode, boolean isDirectory, String key, String displayName) {
        if (isDirectory || key == null || key.isEmpty()) return false;
        if (safMode) {
            return displayName != null
                    && !displayName.endsWith("/")
                    && !displayName.endsWith(File.separator)
                    && Globals.hasSupportedExtension(baseFileName(displayName));
        }
        return Globals.isPlayablePlaylistEntry(key);
    }

    static void selectAllSelectable(boolean safMode, List<String> paths, List<Boolean> dirs,
                                    List<String> displayNames, java.util.Map<String, String> picked) {
        if (paths == null || dirs == null || displayNames == null || picked == null) return;
        int n = Math.min(paths.size(), Math.min(dirs.size(), displayNames.size()));
        for (int i = 0; i < n; i++) {
            String key = paths.get(i);
            String dispName = displayNames.get(i);
            if (!isSelectableEntry(safMode, Boolean.TRUE.equals(dirs.get(i)), key, dispName)) continue;
            picked.put(key, dispName);
        }
    }

    static boolean toggleSelectable(int i, boolean safMode, List<String> paths, List<Boolean> dirs,
                                    List<String> displayNames, java.util.Map<String, String> picked) {
        if (paths == null || dirs == null || displayNames == null || picked == null) return false;
        if (i < 0 || i >= paths.size() || i >= dirs.size() || i >= displayNames.size()) return false;
        String key = paths.get(i);
        String dispName = displayNames.get(i);
        if (!isSelectableEntry(safMode, Boolean.TRUE.equals(dirs.get(i)), key, dispName)) return false;
        if (picked.remove(key) == null) picked.put(key, dispName);
        return true;
    }

    static int collectTappedPlayList(List<String> paths, List<Boolean> dirs, List<String> displayNames,
                                     int position, java.util.function.BiFunction<String, String, String> mapper,
                                     List<String> outFiles) {
        if (paths == null || dirs == null || outFiles == null) return -1;
        int clickedIdx = -1;
        for (int i = 0; i < paths.size(); i++) {
            if (i < dirs.size() && !Boolean.TRUE.equals(dirs.get(i))) {
                String key = paths.get(i);
                String dispName = (displayNames != null && i < displayNames.size()) ? displayNames.get(i) : key;
                if (i == position) clickedIdx = outFiles.size();
                outFiles.add(mapper.apply(key, dispName));
            }
        }
        return clickedIdx;
    }

    private void toggleFile(int i) {
        if (!toggleSelectable(i, safMode, path, isDir, safDisplayNames, picked)) return;
        choosing=true;
        updateTools();
    }

    static Listing sortListing(Listing source, int sortMode) {
        ArrayList<Integer> order=new ArrayList<>();
        for(int i=0;i<source.names.size();i++) order.add(i);
        if(sortMode==R.string.lib_asc || sortMode==R.string.lib_desc) order.sort((x,y)->{
            if(source.dirs.get(x)) return source.dirs.get(y)?0:-1;
            if(source.dirs.get(y)) return 1;
            return (sortMode==R.string.lib_desc?-1:1)*baseFileName(source.names.get(x)).compareToIgnoreCase(baseFileName(source.names.get(y)));
        });
        Listing listing=new Listing();
        listing.resolvedPath=source.resolvedPath;
        listing.updateBack=source.updateBack;
        listing.back=source.back;
        for(int i:order) {
            listing.names.add(source.names.get(i));
            listing.paths.add(source.paths.get(i));
            listing.dirs.add(source.dirs.get(i));
            listing.docIds.add(i<source.docIds.size()?source.docIds.get(i):null);
        }
        return listing;
    }

    private void showFiles() {
        Listing source=currentListing;
        if(source==null || getView()==null || mActivity==null || !isAdded()) return;
        Listing listing=sortListing(source, sortMode);
        path=listing.paths;
        isDir=listing.dirs;
        safDocIds=listing.docIds;
        safDisplayNames=listing.names;
        final int activeBg = com.google.android.material.color.MaterialColors.getColor(
                getView(), com.google.android.material.R.attr.colorPrimaryContainer, 0xFF134940);
        final int activeFg = com.google.android.material.color.MaterialColors.getColor(
                getView(), com.google.android.material.R.attr.colorOnPrimaryContainer, 0xFFFFFFFF);
        final int normalFg = com.google.android.material.color.MaterialColors.getColor(
                getView(), com.google.android.material.R.attr.colorOnSurface, 0xFFFFFFFF);
        final int subFg = com.google.android.material.color.MaterialColors.getColor(
                getView(), com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFFB0BEC5);
        final int primaryFg = com.google.android.material.color.MaterialColors.getColor(
                getView(), com.google.android.material.R.attr.colorPrimary, 0xFF00BFA5);
        final String currentPlayKey = com.xperia64.timidityae.gui.PlaylistAdapter.playbackPathKey(
                mActivity, com.xperia64.timidityae.JNIHandler.currentSongPath);
        final boolean isPlayingPaused = com.xperia64.timidityae.JNIHandler.state == com.xperia64.timidityae.JNIHandler.PlaybackState.STATE_PAUSED;

        ArrayAdapter<String> fileList = new ArrayAdapter<String>(mActivity,R.layout.library_row,listing.names) {
            @Override public View getView(int i, View recycled, ViewGroup parent) {
                View row = recycled;
                RowHolder h;
                if (row != null && row.getTag(R.id.libIcon) instanceof RowHolder) {
                    h = (RowHolder) row.getTag(R.id.libIcon);
                } else {
                    row = LayoutInflater.from(getContext()).inflate(R.layout.library_row, parent, false);
                    h = new RowHolder(row);
                    row.setTag(R.id.libIcon, h);
                    ((ViewGroup) row).setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                }
                boolean dir=listing.dirs.get(i);
                String raw=listing.names.get(i);
                String entryPath=listing.paths.get(i);
                boolean active = !dir && currentPlayKey != null && !currentPlayKey.isEmpty() && com.xperia64.timidityae.JNIHandler.isActive()
                        && currentPlayKey.equals(com.xperia64.timidityae.gui.PlaylistAdapter.playbackPathKey(getContext(), entryPath));
                String mainText=dir?raw:baseFileName(raw);
                h.title.setText(mainText);
                h.title.setTextSize(SettingsStorage.getListFontSizeSp(getContext()));
                h.title.setTextColor(active ? activeFg : normalFg);
                if(dir) {
                    MidiTitleLoader.clear(h.midiTitle);
                } else {
                    MidiTitleLoader.bindRow(h.midiTitle,getContext(),entryPath,mainText);
                    h.midiTitle.setTextColor(active ? activeFg : normalFg);
                }
                h.sub.setVisibility(dir?View.GONE:View.VISIBLE);
                h.sub.setTextColor(active ? activeFg : subFg);
                String ext=Globals.getFileExtension(raw);
                h.sub.setText(raw.lastIndexOf('/')>0?raw.substring(0,raw.lastIndexOf('/')):
                    (ext==null?"":ext.substring(1).toUpperCase(Locale.ROOT)));
                h.icon.setImageResource(dir?R.drawable.ic_nav_files:(active
                        ? (isPlayingPaused ? R.drawable.ic_studio_pause : R.drawable.ic_studio_play)
                        : R.drawable.ic_nav_player));
                h.icon.setImageTintList(android.content.res.ColorStateList.valueOf(active ? activeFg : primaryFg));
                h.icon.setVisibility(choosing&&!dir?View.GONE:View.VISIBLE);
                h.check.setVisibility(choosing&&!dir?View.VISIBLE:View.GONE);
                h.check.setChecked(picked.containsKey(entryPath));
                h.more.setVisibility(dir||choosing?View.GONE:View.VISIBLE);
                h.more.setImageResource(R.drawable.ic_menu_add);
                h.more.setContentDescription(getContext().getString(R.string.lib_pick)+" "+h.title.getText());
                h.more.setOnClickListener(v->toggleFile(i));
                h.more.setFocusable(false);
                row.setBackgroundColor(active ? activeBg : android.graphics.Color.TRANSPARENT);
                return row;
            }
        };
        android.widget.TextView emptyView = getView().findViewById(android.R.id.empty);
        if (emptyView != null) {
            emptyView.setText(searchQuery.isEmpty() ? R.string.fb_empty : R.string.fb_search_no_match);
        }
        getListView().setFastScrollEnabled(true);
		getListView().setOnItemLongClickListener(longClick);
		setListAdapter(fileList);
        updateTools();
		if (listing.updateBack && mCallback != null) {
			mCallback.needFileBackCallback(listing.back);
		}
	}

	private static final class RowHolder {
		final android.widget.TextView title;
		final android.widget.TextView midiTitle;
		final android.widget.TextView sub;
		final android.widget.ImageView icon;
		final android.widget.CheckBox check;
		final android.widget.ImageButton more;

		RowHolder(View row) {
			title = row.findViewById(R.id.menuRowText);
			midiTitle = row.findViewById(R.id.libMidiTitle);
			sub = row.findViewById(R.id.libSub);
			icon = row.findViewById(R.id.libIcon);
			check = row.findViewById(R.id.libCheck);
			more = row.findViewById(R.id.libMore);
		}
	}

	static final class Listing {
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
			out.updateBack = true;
			out.back = true;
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
				int clickedIdx = collectTappedPlayList(path, isDir, safDisplayNames, position,
						(uriStr, dispName) -> com.xperia64.timidityae.util.MusicDocument.register(
								appCtx, ed, android.net.Uri.parse(uriStr), baseFileName(dispName)),
						files);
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
			int clickedIdx = collectTappedPlayList(path, isDir, safDisplayNames, position,
					(filePath, dispName) -> filePath, files);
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
		safRetry.nextGeneration();
		cancelSafRetry();
        cancelTree();
		if (reviewDialog != null) {
			reviewDialog.dismiss();
			reviewDialog = null;
		}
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
		safSetupBtn = null;
		super.onDestroyView();
	}

	@Override
	public void onSaveInstanceState(Bundle outState) {
		super.onSaveInstanceState(outState);
		outState.putString(Constants.currFoldKey, currPath);
		if (safTreeUri != null && !safDocIdStack.isEmpty() && safNameStack.size() == safDocIdStack.size()) {
			outState.putString("saf_tree_uri", safTreeUri.toString());
			outState.putStringArrayList("saf_doc_id_stack", new ArrayList<>(safDocIdStack));
			outState.putStringArrayList("saf_name_stack", new ArrayList<>(safNameStack));
		}
	}
}
