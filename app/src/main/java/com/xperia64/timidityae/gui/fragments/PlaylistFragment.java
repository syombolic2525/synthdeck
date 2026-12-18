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
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.Toast;

import androidx.activity.result.ActivityResultCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.xperia64.timidityae.R;
import com.xperia64.timidityae.TimidityActivity;
import com.xperia64.timidityae.gui.PlaylistAdapter;
import com.xperia64.timidityae.gui.dialogs.FileBrowserDialog;
import com.xperia64.timidityae.gui.dialogs.FileBrowserDialog.FileBrowserDialogListener;
import com.xperia64.timidityae.util.Constants;
import com.xperia64.timidityae.util.DocumentFileUtils;
import com.xperia64.timidityae.util.FileComparator;
import com.xperia64.timidityae.util.Globals;
import com.xperia64.timidityae.util.SettingsStorage;

import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;

public class PlaylistFragment extends Fragment implements FileBrowserDialogListener {

	private String playlistDir;
	private boolean gotPlaylists = false;
	private ActionPlaylistBackListener mCallback;
	private ArrayList<String> path;
	private ArrayList<String> fname;
	public ArrayList<String> currPlist;
	private ArrayList<String> vola;
	public String plistName;
	private String tmpName;
	private int loki = -1;
	public boolean isPlaylist = false;
	private boolean copyPlist = true;

	private boolean refreshAfterWrite = true;

	private int scrollPosition = -1;

	private EditText searchTxt;
	private View actionBar;
	private View newBtn;
	private View importBtn;
	private String oldSearchTxt = "";
	private PlaylistAdapter ada;
	private RecyclerView recycler;
	private ItemTouchHelper dragHelper;
	private boolean dragMoved = false;
	private int playlistLoadGeneration;

	private final ActivityResultLauncher<String[]> importLauncher = registerForActivityResult(
			new ActivityResultContracts.OpenMultipleDocuments(),
			new ActivityResultCallback<java.util.List<Uri>>() {
				@Override
				public void onActivityResult(java.util.List<Uri> uris) {
					if (uris != null && !uris.isEmpty()) importPlaylists(uris);
				}
			});

	boolean shouldUseDragNDrop() {
		return SettingsStorage.enableDragNDrop;
	}

	public interface ActionPlaylistBackListener {
		void needPlaylistBackCallback(boolean yes, boolean current);
	}


	public static PlaylistFragment create(String fold) {
		Bundle args = new Bundle();
		args.putString(Constants.currPlistDirectory, fold);
		PlaylistFragment fragment = new PlaylistFragment();
		fragment.setArguments(args);
		return fragment;
	}

	@Override
	public void onCreate(Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);
		if (getArguments() != null) {
			playlistDir = getArguments().getString(Constants.currPlistDirectory);
		}
		if (playlistDir == null) {
			playlistDir = SettingsStorage.dataFolder + "/playlists/";
		}
		if (savedInstanceState != null) {
			isPlaylist = savedInstanceState.getBoolean("state_is_playlist", false);
			plistName = savedInstanceState.getString("state_plist_name", null);
		}
	}

	@Override
	public void onSaveInstanceState(@NonNull Bundle outState) {
		super.onSaveInstanceState(outState);
		outState.putBoolean("state_is_playlist", isPlaylist);
		outState.putString("state_plist_name", plistName);
	}

	public synchronized void updateFilter(CharSequence cs) {
		if (ada != null) ada.filter(cs);
		oldSearchTxt = cs.toString();
        tools();
	}

	@Override
	public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
		View root = inflater.inflate(R.layout.plist, container, false);
		actionBar = root.findViewById(R.id.plistActionBar);
		newBtn = root.findViewById(R.id.plistNewBtn);
		importBtn = root.findViewById(R.id.plistImportBtn);
		if (newBtn != null) {
			newBtn.setOnClickListener(new View.OnClickListener() {
				@Override
				public void onClick(View v) {
					add();
				}
			});
		}
		if (importBtn != null) {
			importBtn.setOnClickListener(new View.OnClickListener() {
				@Override
				public void onClick(View v) {
					launchPlaylistImport();
				}
			});
		}
		searchTxt = root.findViewById(R.id.searchText);
		if (!isPlaylist) {
			searchTxt.setVisibility(View.GONE);
		}
		recycler = root.findViewById(R.id.plistRecycler);
		recycler.setLayoutManager(new LinearLayoutManager(getActivity()));
		dragHelper = new ItemTouchHelper(new DragCallback());
		dragHelper.attachToRecyclerView(recycler);
		searchTxt.addTextChangedListener(new TextWatcher() {
			@Override
			public void onTextChanged(CharSequence cs, int arg1, int arg2, int arg3) {
				// When user changed the Text
				if (ada != null) {
					if (oldSearchTxt.equals(cs.toString())) {
						// Sometimes this will fire the previous filter and the new filter at the same time.
						// This branch is to prevent that.
					} else {
						updateFilter(cs);
					}
				}
			}

			@Override
			public void beforeTextChanged(CharSequence arg0, int arg1, int arg2, int arg3) {}

			@Override
			public void afterTextChanged(Editable arg0) {}
		});

		return root;
	}

	@Override
	public void onViewCreated(@NonNull View view, Bundle savedInstanceState) {
		super.onViewCreated(view, savedInstanceState);
		if (!gotPlaylists) {
			gotPlaylists = true;
			getPlaylists(isPlaylist ? plistName : null);
		}
	}

	@Override
	public void onResume() {
		super.onResume();
		if (isPlaylist && "HISTORY".equals(plistName)) {
			getPlaylists("HISTORY");
		} else if (ada != null) {
			ada.notifyDataSetChanged();
		}
	}

	@Override
	public void onAttach(@NonNull Context activity) {
		super.onAttach(activity);
		try {
			mCallback = (ActionPlaylistBackListener) activity;
		} catch (ClassCastException e) {
			throw new ClassCastException(activity.toString() + " must implement ActionPlaylistBackListener");
		}
		if (currPlist == null || currPlist.isEmpty()
				|| (Globals.shouldRestore && (Globals.plist == null || Globals.plist.isEmpty()))) {
			Intent new_intent = new Intent();
			new_intent.setAction(Constants.msrv_rec);
			new_intent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_get_plist);
			AppBroadcast.send(getActivity(), new_intent);
		}
	}

	@Override
	public void onDetach() {
		mCallback = null;
		super.onDetach();
	}

	boolean getplaylisthreadrunning = false;

	public void getPlaylists(final String which) {

		if (getplaylisthreadrunning)
			return;

		getplaylisthreadrunning = true;
		try {
			if (which == null) {
				if (searchTxt != null) {
					searchTxt.setVisibility(View.GONE);
					searchTxt.getText().clear();
				}
			} else if (searchTxt != null) {
				searchTxt.setVisibility(View.VISIBLE);
			}
			if (actionBar != null) {
				actionBar.setVisibility(which == null ? View.VISIBLE : View.GONE);
			}
			loadPlaylists(which);
		} finally {
			getplaylisthreadrunning = false;
		}
	}

	/**
	 * Builds the backing arrays for the requested level and installs them in a
	 * fresh adapter. The root level lists the playlist directory, so that scan
	 * runs on a worker thread and only the adapter swap returns to the UI
	 * thread; a generation counter drops results for a level the user already
	 * left.
	 */
	private void loadPlaylists(final String which) {
		final int generation = ++playlistLoadGeneration;
		final boolean root = which == null;
		if (root) // Root playlist dir.
		{
			// isPlaylist / plistName updated after scan completes on UI thread
			// deferred plistName reset

			if (mCallback != null) mCallback.needPlaylistBackCallback(false, false);
			final ArrayList<String> names = new ArrayList<>();
			final ArrayList<String> paths = new ArrayList<>();
			final String dir = playlistDir;
			names.add("[ " + getResources().getString(R.string.plist_curr) + " ]");
			paths.add("CURRENT");
			names.add("[ " + getResources().getString(R.string.plist_history) + " ]");
			paths.add("HISTORY");
			new Thread(new Runnable() {
				@Override
				public void run() {
					File f = new File(dir);
					if (f.exists()) {
						File[] files = f.listFiles();
						if (files != null && files.length > 0) {
							Arrays.sort(files, new FileComparator());
							for (File file : files) {
								if (file.isFile()) {
									String extension = Globals.getFileExtension(file);
									if (extension != null && Globals.playlistFiles.contains("*" + extension + "*")) {
										names.add(file.getName().substring(0, file.getName().lastIndexOf('.')));
										paths.add(file.getAbsolutePath());
									}
								}
							}
						}
					}
					final androidx.fragment.app.FragmentActivity act = getActivity();
					if (act == null) return;
					act.runOnUiThread(new Runnable() {
						@Override
						public void run() {
							if (generation != playlistLoadGeneration || !isAdded() || getActivity() == null || recycler == null) return; isPlaylist = false; plistName = null;
							fname = names;
							path = paths;
							installAdapter(names, false, false);
						}
					});
				}
			}, "timidity-playlist-scan").start();
			return;
		} else { // An actual playlist
			boolean isVirtual = which.equals("CURRENT") || which.equals("HISTORY");
			if (mCallback != null) mCallback.needPlaylistBackCallback(true, isVirtual);
			isPlaylist = true;
			path = new ArrayList<>();
			fname = new ArrayList<>();
			if (which.equals("CURRENT")) // current playlist
			{
				if (currPlist != null) {
					if (currPlist.size() > 0) {
						copyPlist = false;
						for (String xx : currPlist) {
							path.add(xx);
							fname.add(xx.substring(xx.lastIndexOf('/') + 1, xx.length()));
						}
					}
				}
			} else if (which.equals("HISTORY")) {
				copyPlist = true;
				ArrayList<String> recent = com.xperia64.timidityae.util.PlayHistoryStore.list(getContext());
				for (String xx : recent) {
					path.add(xx);
					fname.add(xx.substring(xx.lastIndexOf('/') + 1));
				}
			} else { // Another playlist
				copyPlist = true;
				vola = path = parsePlist(which);
				for (String name : path) {
					fname.add(name.substring(name.lastIndexOf('/') + 1));
				}
			}
			// The "*%08x" marker only exists to give the drag adapter a stable
			// id. Without drag support the rows keep plain paths, exactly as
			// the pre-ICS code path did.
			if (shouldUseDragNDrop())
				path = Globals.normalToUuid(path);
		}

		final boolean highlight = !root && which.equals("CURRENT");
		final boolean draggable = !root && !which.equals("CURRENT") && !which.equals("HISTORY") && shouldUseDragNDrop();
		final ArrayList<String> items = root ? fname : path;
		installAdapter(items, highlight, draggable);
	}

	private void installAdapter(final ArrayList<String> items, final boolean highlight,
			final boolean showHandle) {
		final androidx.fragment.app.FragmentActivity act = getActivity();
		if (act == null)
			return;
		act.runOnUiThread(new Runnable() {
			@Override
			public void run() {
				if (recycler == null || getActivity() == null)
					return;
				ada = new PlaylistAdapter(getActivity(), items, highlight, showHandle, rowListener);
				ada.tracks=isPlaylist;
				tools();
				recycler.setAdapter(ada);
				if (scrollPosition >= 0) {
					int count = ada.getItemCount();
					if (count > 0)
						recycler.scrollToPosition(Math.min(scrollPosition, count - 1));
					scrollPosition = -1;
				}
				if (searchTxt != null) {
					if (searchTxt.getText().length() > 0)
						ada.filter(searchTxt.getText());
					oldSearchTxt = searchTxt.getText().toString();
                    tools();
				}
			}
		});
	}

	@Override public void onDestroyView() {
        playlistLoadGeneration++;
        gotPlaylists=false;
        if(dragHelper!=null) dragHelper.attachToRecyclerView(null);
        dragHelper=null;
        newBtn=null;
        importBtn=null;
        recycler=null;
        ada=null;
        searchTxt=null;
        actionBar=null;
        super.onDestroyView();
    }

    private boolean savedList() {
        return isPlaylist && plistName!=null && !"CURRENT".equals(plistName) && !"HISTORY".equals(plistName);
    }

    private void tools() {
        if (getView()==null || ada==null) return;
        android.widget.LinearLayout bar=getView().findViewById(R.id.libBar);
        bar.removeAllViews();
        if(!isPlaylist) {
            LibraryActions.label(bar,getString(R.string.lib_library)+"  ·  "+Math.max(0,ada.getItemCount()-2));
            LibraryActions.button(bar,R.string.lib_browse,false,this::browse);
            return;
        }
        int count=ada.getItemCount();
        String name=savedList()?LibraryActions.title(new File(plistName)):
                getString("CURRENT".equals(plistName)?R.string.plist_curr:R.string.plist_history);
        if(!ada.editing) {
            LibraryActions.button(bar,R.string.lib_back,false,()->getPlaylists(null));
            LibraryActions.label(bar,count==0?getString(ada.isFiltering()?R.string.lib_none:R.string.lib_empty):
                    name+" · "+count);
            if(savedList()) LibraryActions.button(bar,R.string.lib_add,true,this::browse);
            if(path!=null && !path.isEmpty()) LibraryActions.button(bar,R.string.lib_edit,false,()->{
                ada.editing=true;
                ada.notifyDataSetChanged();
                tools();
            });
        } else {
            LibraryActions.button(bar,R.string.lib_done,false,()->{
                ada.selected.clear();
                ada.editing=false;
                ada.notifyDataSetChanged();
                tools();
            });
            LibraryActions.label(bar,getString(R.string.lib_selected,ada.selected.size()));
            LibraryActions.button(bar,R.string.lib_all,false,()->{
                for(int i=0;i<ada.getItemCount();i++) ada.selected.add(ada.currentToReal(i));
                ada.notifyDataSetChanged();
                tools();
            });
            if(!ada.selected.isEmpty()) LibraryActions.button(bar,R.string.lib_more,true,this::batch);
        }
    }

    private void browse() {
        ((TimidityActivity)requireActivity()).chooseLibrarySongs(savedList()?new File(plistName):null);
    }

    private void batch() {
        if (ada == null || path == null) return; PlaylistAdapter adapter=ada;
        ArrayList<String> before=shouldUseDragNDrop()?Globals.uuidToNormal(path):new ArrayList<>(path);
        ArrayList<String> chosen=new ArrayList<>(),rest=new ArrayList<>();
        for(int i=0;i<before.size();i++) (ada.selected.contains(i)?chosen:rest).add(before.get(i));
        int[] actions=savedList()?new int[]{R.string.lib_play,R.string.lib_save,R.string.lib_top,
                R.string.lib_end,R.string.lib_remove}:new int[]{R.string.lib_play,R.string.lib_save};
        LibraryActions.menu(requireContext(),getString(R.string.lib_selected,chosen.size()),actions,id->{
            if(!isAdded() || getView()==null || adapter!=ada) return;
            if(id==R.string.lib_play) {
                ((TimidityActivity)requireActivity()).selectedSong(chosen,0,true,true,true);
            } else if(id==R.string.lib_save) {
                LibraryActions.choose(requireContext(),chosen,null,()->{
                    if(isAdded() && getView()!=null) getPlaylists(plistName);
                });
            } else {
                File target=new File(plistName);
                if(id==R.string.lib_top) rest.addAll(0,chosen);
                if(id==R.string.lib_end) rest.addAll(chosen);
                LibraryActions.save(requireContext(),target,before,rest,()->{
                    if(!isAdded() || getView()==null) return;
                    if(searchTxt!=null) searchTxt.setText("");
                    getPlaylists(target.getAbsolutePath());
                    com.google.android.material.snackbar.Snackbar.make(requireView(),R.string.lib_changed,
                            com.google.android.material.snackbar.Snackbar.LENGTH_LONG)
                        .setAction(R.string.lib_undo,v->{
                            if(!isAdded() || getView()==null) return;
                            LibraryActions.save(requireContext(),target,rest,before,()->{
                                if(isAdded() && getView()!=null && target.getAbsolutePath().equals(plistName)) getPlaylists(plistName);
                            });
                        }).show();
                });
            }
        });
    }

    private final PlaylistAdapter.Listener rowListener = new PlaylistAdapter.Listener() {
		@Override
		public void onRowClick(int position) {
			if (ada == null)
				return;
			int real = ada.currentToReal(position);
			if (ada.editing) {
				if(!ada.selected.remove(real)) ada.selected.add(real);
				ada.notifyItemChanged(position);
				tools();
				return;
			}
			if (isPlaylist) {
				ArrayList<String> paths = (shouldUseDragNDrop() ? Globals.uuidToNormal(path) : path);
				if (paths == null || real < 0 || real >= paths.size() || !(getActivity() instanceof TimidityActivity))
					return;
				((TimidityActivity) getActivity()).selectedSong(paths, real, true, true, copyPlist);
			} else {
				if (path == null || real < 0 || real >= path.size())
					return;
				getPlaylists(plistName = path.get(real));
			}
		}

		@Override
		public void onRowMenu(int position) {
			if (ada == null) return; if(ada.editing) onRowClick(position); else openMenu(position);
		}

		@Override
		public void onGripLongPress(PlaylistAdapter.VH holder) {
			if (ada == null || dragHelper == null)
				return;
			if (ada.isFiltering()) {
				Toast.makeText(getActivity(), R.string.err_reorder_search, Toast.LENGTH_SHORT).show();
				return;
			}
			dragHelper.startDrag(holder);
		}
	};

	private class DragCallback extends ItemTouchHelper.SimpleCallback {
		DragCallback() {
			super(ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0);
		}

		@Override
		public boolean isLongPressDragEnabled() {
			// Reordering starts from the grip only; a long press on the rest of
			// the row must open the row menu (audit G5).
			return false;
		}

		@Override
		public boolean isItemViewSwipeEnabled() {
			return false;
		}

		@Override
		public boolean canDropOver(@NonNull RecyclerView rv, @NonNull RecyclerView.ViewHolder current,
				@NonNull RecyclerView.ViewHolder target) {
			return ada != null && !ada.isFiltering();
		}

		@Override
		public boolean onMove(@NonNull RecyclerView rv, @NonNull RecyclerView.ViewHolder viewHolder,
				@NonNull RecyclerView.ViewHolder target) {
			if (ada == null)
				return false;
			int from = viewHolder.getBindingAdapterPosition();
			int to = target.getBindingAdapterPosition();
			if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION)
				return false;
			ada.moveItem(from, to);
			dragMoved = true;
			return true;
		}

		@Override
		public void onSwiped(@NonNull RecyclerView.ViewHolder viewHolder, int direction) {
		}

		@Override
		public void onSelectedChanged(RecyclerView.ViewHolder viewHolder, int actionState) {
			super.onSelectedChanged(viewHolder, actionState);
			if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && viewHolder != null)
				viewHolder.itemView.setAlpha(0.85f);
		}

		@Override
		public void clearView(@NonNull RecyclerView rv, @NonNull RecyclerView.ViewHolder viewHolder) {
			super.clearView(rv, viewHolder);
			viewHolder.itemView.setAlpha(1f);
			if (!dragMoved)
				return;
			dragMoved = false;
			final String targetPlist = plistName; final PlaylistAdapter targetAda = ada; // Leave the touch callback before touching the .tpl.
			rv.post(new Runnable() {
				@Override
				public void run() {
					if (!isAdded() || getView() == null || ada != targetAda || !savedList() || targetPlist == null || !targetPlist.equals(plistName)) return;
					saveReordering();
				}
			});
		}
	}

	public int getListPosition() {
		if (recycler == null)
			return 0;
		RecyclerView.LayoutManager lm = recycler.getLayoutManager();
		if (lm instanceof LinearLayoutManager)
			return ((LinearLayoutManager) lm).findFirstVisibleItemPosition();
		return 0;
	}

	public void setListPosition(int position) {
		if (recycler != null && position >= 0)
			recycler.scrollToPosition(position);
	}

	public ArrayList<String> parsePlist(String path) {
		ArrayList<String> plist = new ArrayList<>();
		try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(path), StandardCharsets.UTF_8))) {
			String strLine;
			while ((strLine = br.readLine()) != null) {
				if (!strLine.isEmpty())
					plist.add(strLine);
			}
		} catch (Exception e) {
			System.err.println("Error: " + e.getMessage());
		}
		return plist;
	}

	public void launchPlaylistImport() {
		try {
			importLauncher.launch(new String[]{"*/*"});
		} catch (Exception e) {
			if (getActivity() != null) {
				Toast.makeText(getActivity(), R.string.plist_import_failed, Toast.LENGTH_SHORT).show();
			}
		}
	}

	private void importPlaylists(java.util.List<Uri> uris) {
		if (getActivity() == null || uris == null || uris.isEmpty()) return;
		int imported = 0;
		for (Uri uri : uris) {
			if (uri != null && importPlaylistFromUri(uri, false)) {
				imported++;
			}
		}
		if (imported > 0) {
			getPlaylists(isPlaylist ? plistName : null);
		}
	}

	private boolean importPlaylistFromUri(Uri uri, boolean refreshNow) {
		if (getActivity() == null || uri == null) return false;
		String displayName = "imported";
		try (Cursor cursor = getActivity().getContentResolver().query(
				uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
			if (cursor != null && cursor.moveToFirst()) {
				String n = cursor.getString(0);
				if (n != null && !n.trim().isEmpty()) displayName = n.trim();
			}
		} catch (Exception ignored) {}
		int dot = displayName.lastIndexOf('.');
		if (dot > 0) displayName = displayName.substring(0, dot);
		String safe = sanitizePlaylistName(displayName);
		if (safe == null) safe = "imported";
		ArrayList<String> lines = new ArrayList<>();
		try (BufferedReader br = new BufferedReader(new InputStreamReader(
				getActivity().getContentResolver().openInputStream(uri), StandardCharsets.UTF_8))) {
			String line;
			while ((line = br.readLine()) != null) {
				String trimmed = line.trim();
				if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
				lines.add(trimmed);
			}
		} catch (Exception e) {
			Toast.makeText(getActivity(), R.string.plist_import_failed, Toast.LENGTH_SHORT).show();
			return false;
		}
		if (lines.isEmpty()) {
			Toast.makeText(getActivity(), R.string.plist_import_empty, Toast.LENGTH_SHORT).show();
			return false;
		}
		File dir = new File(playlistDir);
		if (!dir.exists()) dir.mkdirs();
		File target = new File(dir, safe + ".tpl");
		int suffix = 2;
		while (target.exists() && suffix < 100) {
			target = new File(dir, safe + "_" + suffix++ + ".tpl");
		}
		tmpName = target.getAbsolutePath();
		vola = lines;
		refreshAfterWrite = refreshNow;
		write();
		refreshAfterWrite = true;
		Toast.makeText(getActivity(), getString(R.string.plist_import_done, target.getName(), lines.size()), Toast.LENGTH_SHORT).show();
		return true;
	}

	@Override
	public void setItem(String path, int type) {
		if (vola == null) vola = new ArrayList<>();
		if (loki < 0) loki = 0;
		if (loki > vola.size()) loki = vola.size();
		switch (type) {
			case -1:
				if (loki >= 0 && loki < vola.size()) vola.remove(loki);
				break;
			case 0:
				if (path != null) vola.add(loki++, path);
				break;
			case 1:
				if (path == null) break;
				File f = new File(path);
				if (f.exists() && f.isDirectory()) {
					File[] files = f.listFiles();
					if (files == null) break;
					Arrays.sort(files, new FileComparator());
					for (File ff : files) {
						if (ff != null && ff.isFile() && Globals.hasSupportedExtension(ff)) {
							vola.add(loki++, ff.getAbsolutePath());
						}
					}
				}
				break;
			case 2:
				if (path == null) break;
				ArrayList<File> fff = recurseFolder(new File(path));
				if (fff == null) break;
				for (File foo : fff) {
					if (foo != null && foo.isFile() && Globals.hasSupportedExtension(foo)) {
						vola.add(loki++, foo.getAbsolutePath());
					}
				}
				break;
		}
	}

	public void add() {
		if (getActivity() == null) return;
		if (isPlaylist) {
			if ("CURRENT".equals(plistName) || "HISTORY".equals(plistName) || plistName == null) return;
			scrollPosition = (ada == null ? 0 : ada.getItemCount());
			vola = parsePlist(tmpName = plistName);
			MaterialAlertDialogBuilder builderSingle = new MaterialAlertDialogBuilder(getActivity());
			loki = vola.size();

			builderSingle.setIcon(R.mipmap.ic_launcher);
			builderSingle.setTitle(getResources().getString(R.string.plist_addto));
			final ArrayAdapter<String> arrayAdapter = new ArrayAdapter<>(getActivity(), R.layout.dialog_menu_item);
			arrayAdapter.add(getResources().getString(R.string.plist_addcs));
			arrayAdapter.add(getResources().getString(R.string.plist_adds));
			arrayAdapter.add(getResources().getString(R.string.plist_addf));
			arrayAdapter.add(getResources().getString(R.string.plist_addft));
			builderSingle.setNegativeButton(android.R.string.cancel, new DialogInterface.OnClickListener() {

				@Override
				public void onClick(DialogInterface dialog, int which) {
					dialog.dismiss();
				}
			});

			builderSingle.setAdapter(arrayAdapter, new DialogInterface.OnClickListener() {

				@Override
				public void onClick(DialogInterface dialog, int which) {
					if (!isAdded() || getActivity() == null) return; vola = parsePlist(plistName);
					switch (which) {
						case 0:
							if (getActivity() instanceof TimidityActivity && ((TimidityActivity) getActivity()).currSongName != null) {
								setItem(((TimidityActivity) getActivity()).currSongName, 0);
								write();
							}
							break;
						case 1:
							new FileBrowserDialog().create(0, Globals.getSupportedExtensions(), PlaylistFragment.this, getActivity(), getActivity().getLayoutInflater(), false, SettingsStorage.homeFolder, getActivity().getResources().getString(R.string.fb_add));
							break;
						case 2:
							new FileBrowserDialog().create(1, null, PlaylistFragment.this, getActivity(), getActivity().getLayoutInflater(), false, SettingsStorage.homeFolder, getActivity().getResources().getString(R.string.fb_add));
							break;
						case 3:
							new FileBrowserDialog().create(2, null, PlaylistFragment.this, getActivity(), getActivity().getLayoutInflater(), false, SettingsStorage.homeFolder, getActivity().getResources().getString(R.string.fb_add));
							break;
					}
				}
			});
			builderSingle.show();
		} else {
			MaterialAlertDialogBuilder alert = new MaterialAlertDialogBuilder(getActivity());

			alert.setTitle(getResources().getString(R.string.plist_crea));

			final EditText input = new EditText(getActivity());
			input.setInputType(InputType.TYPE_CLASS_TEXT);
			alert.setView(input);

			alert.setNegativeButton(android.R.string.cancel, new DialogInterface.OnClickListener() {

				@Override
				public void onClick(DialogInterface dialog, int which) {

				}
			});
			alert.setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
				public void onClick(DialogInterface dialog, int whichButton) {
					if (!isAdded() || getActivity() == null) return; String value = sanitizePlaylistName(input.getText().toString());
					if (value == null) {
						Toast.makeText(getActivity(), R.string.plist_bad_name, Toast.LENGTH_SHORT).show();
						return;
					}
					File pDir = new File(playlistDir);
					if (!pDir.exists()) pDir.mkdirs();
					File f = new File(pDir, value + ".tpl");

					if (!f.exists()) {
						String[] needLol = null;
						try {
							new FileOutputStream(playlistDir + value + ".tpl").close();
						} catch (FileNotFoundException e) {
							needLol = DocumentFileUtils.getExternalFilePaths(getActivity(), playlistDir);
						} catch (IOException e) {
							e.printStackTrace();
						}
						if (needLol != null) {
							DocumentFileUtils.tryToCreateFile(getActivity(), playlistDir + value + ".tpl", "timidityae/tpl");
						} else {
							new File(playlistDir + value + ".tpl").delete();
							try {
								f.createNewFile();
							} catch (IOException e) {
								e.printStackTrace();
							}
						}
					}

					getPlaylists(null);
					dialog.dismiss();
				}

			});
			alert.show();
		}
	}

	public ArrayList<File> recurseFolder(File fill) {
		return recurseFolderBounded(fill, new java.util.HashSet<String>(), 0);
	}

	private ArrayList<File> recurseFolderBounded(File fill, java.util.Set<String> visited, int depth) {
		if (fill == null || depth > 16 || !fill.canRead()) return null;
		String canon;
		try { canon = fill.getCanonicalPath(); } catch (IOException e) { canon = fill.getAbsolutePath(); }
		if (!visited.add(canon)) return null;
		File[] files = fill.listFiles();
		if (files != null) {
			Arrays.sort(files, new FileComparator());
			ArrayList<File> filez = new ArrayList<>();
			for (File file : files) {
				if (file.isDirectory()) {
					ArrayList<File> test = recurseFolderBounded(file, visited, depth + 1);
					if (test != null)
						filez.addAll(test);
				} else {
					filez.add(file);
				}
			}
			return filez;
		}
		return null;
	}

	public void ignore() {
		vola = parsePlist(plistName);
		loki = vola.size();
	}

	public void write() {
		if (vola == null || tmpName == null) return;
		StringBuilder body = new StringBuilder();
		for (String str : vola) {
			body.append(str).append('\n');
		}
		String content = body.toString();

		// Always replace the playlist through a sibling .part + rename. 3.0.5
		// first probed writability by appending to the live file; when that
		// failed for any reason it deleted the playlist and rebuilt it through
		// the legacy secondary-storage helper, which on modern Android writes
		// into the wrong directory and silently loses the playlist. A write
		// failure must leave the previous playlist intact.
		{
			// Write a sibling .part file, fsync it and rename it over the old
			// playlist. rename() is atomic on one filesystem, so the target is
			// always either the previous playlist or the complete new one.
			File parentDir = new File(tmpName).getParentFile(); if (parentDir != null && !parentDir.exists()) parentDir.mkdirs(); String partName = tmpName + ".part";
			FileOutputStream fos = null;
			OutputStreamWriter out = null;
			IOException failure = null;
			try {
				fos = new FileOutputStream(partName, false);
				out = new OutputStreamWriter(fos, StandardCharsets.UTF_8);
				out.write(content);
				out.flush();
				fos.getFD().sync();
				out.close();
				out = null;
				fos = null;
			} catch (IOException e) {
				failure = e;
				e.printStackTrace();
			} finally {
				try {
					if (out != null)
						out.close();
				} catch (IOException ignored) {
				}
				try {
					if (fos != null)
						fos.close();
				} catch (IOException ignored) {
				}
			}
			if (failure == null) {
				File part = new File(partName);
				if (!part.renameTo(new File(tmpName))) {
					// Same-directory rename should always work; keep a fallback for
					// FAT/SDCardFS setups that refuse it.
					try {
						FileOutputStream direct = new FileOutputStream(tmpName, false);
						try {
							direct.write(content.getBytes(StandardCharsets.UTF_8));
							direct.getFD().sync();
						} finally {
							direct.close();
						}
					} catch (IOException e) {
						e.printStackTrace();
						if (getActivity() != null) {
							Toast.makeText(getActivity(), R.string.plist_save_failed, Toast.LENGTH_SHORT).show();
						}
					}
					if (!part.delete())
						part.deleteOnExit();
				}
			} else if (getActivity() != null) {
				Toast.makeText(getActivity(), R.string.plist_save_failed, Toast.LENGTH_SHORT).show();
			}
		}

		if (refreshAfterWrite) {
			getPlaylists(isPlaylist ? plistName : null);
		} else {
			refreshAfterWrite = true;
		}
	}

	/**
	 * A playlist name turns into a file name. Reject separators and dot names so
	 * a typed name cannot walk out of the playlist folder (audit G13).
	 */
	static String sanitizePlaylistName(String raw) {
		if (raw == null)
			return null;
		String name = raw.trim();
		if (name.isEmpty() || name.equals(".") || name.equals(".."))
			return null;
		if (name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || name.indexOf('\0') >= 0)
			return null;
		if (name.length() > 100)
			name = name.substring(0, 100);
		return name;
	}

	public ArrayList<String> getArrayList() {
		return path;
	}

	public void saveReordering() {
		if (!savedList()) return; vola = Globals.uuidToNormal(path);
		tmpName = plistName;
		refreshAfterWrite = false;
		write();
	}

	private void showAddToSavedPlaylistDialog(final String songPath) {
		if (getActivity() == null || songPath == null || songPath.isEmpty()) return;
		File dir = new File(playlistDir);
		final ArrayList<String> names = new ArrayList<>();
		final ArrayList<String> paths = new ArrayList<>();
		if (dir.exists()) {
			File[] files = dir.listFiles();
			if (files != null && files.length > 0) {
				Arrays.sort(files, new FileComparator());
				for (File file : files) {
					if (file.isFile()) {
						String ext = Globals.getFileExtension(file);
						if (ext != null && Globals.playlistFiles.contains("*" + ext + "*")) {
							int dot = file.getName().lastIndexOf('.');
							names.add(dot > 0 ? file.getName().substring(0, dot) : file.getName());
							paths.add(file.getAbsolutePath());
						}
					}
				}
			}
		}
		if (names.isEmpty()) {
			Toast.makeText(getActivity(), R.string.plist_no_saved, Toast.LENGTH_SHORT).show();
			return;
		}
		final ArrayAdapter<String> picker = new ArrayAdapter<>(getActivity(), R.layout.dialog_menu_item, names);
		new MaterialAlertDialogBuilder(getActivity())
				.setTitle(R.string.plist_add_to_saved)
				.setAdapter(picker, new DialogInterface.OnClickListener() {
					@Override
					public void onClick(DialogInterface dialog, int which) {
						if (!isAdded() || getActivity() == null) return; if (which < 0 || which >= paths.size()) return;
						String destPath = paths.get(which);
						String destName = names.get(which);
						vola = parsePlist(destPath);
						vola.add(songPath);
						tmpName = destPath;
						refreshAfterWrite = false;
						write();
						refreshAfterWrite = true;
						if (getActivity() != null) {
							Toast.makeText(getActivity(), getString(R.string.plist_added_to, destName), Toast.LENGTH_SHORT).show();
						}
					}
				})
				.setNegativeButton(android.R.string.cancel, null)
				.show();
	}

	private void showSaveCurrentPlaylistDialog() {
		if (getActivity() == null) return;
		final EditText input = new EditText(getActivity());
		input.setInputType(InputType.TYPE_CLASS_TEXT);
		new MaterialAlertDialogBuilder(getActivity())
				.setTitle(R.string.plist_save2)
				.setView(input)
				.setNegativeButton(android.R.string.cancel, null)
				.setPositiveButton(R.string.plist_save, new DialogInterface.OnClickListener() {
					@Override
					public void onClick(DialogInterface dialog, int which) {
						if (!isAdded() || getActivity() == null) return; String value = sanitizePlaylistName(input.getText().toString());
						if (value == null) {
							Toast.makeText(getActivity(), R.string.plist_bad_name, Toast.LENGTH_SHORT).show();
							return;
						}
						tmpName = playlistDir + File.separator + value + ".tpl";
						vola = currPlist;
						write();
					}
				})
				.show();
	}

	public void openMenu(final int position) {
		if (getActivity() == null) return;
		int pos = position;
		if (isPlaylist && ada != null) {
			// Row positions are filtered positions; the menus index the full list.
			pos = ada.currentToReal(pos);
		}
		if (!isPlaylist) {
			MaterialAlertDialogBuilder builderSingle = new MaterialAlertDialogBuilder(getActivity());
			builderSingle.setIcon(R.mipmap.ic_launcher);
			if (path != null && pos >= 0 && pos < path.size() && "HISTORY".equals(path.get(pos))) {
				builderSingle.setTitle(R.string.plist_history);
				builderSingle.setNegativeButton(android.R.string.cancel, (dialog, which) -> dialog.dismiss());
				builderSingle.setNeutralButton(R.string.plist_history_clear, (dialog, which) -> {
					if (!isAdded() || getActivity() == null) return; com.xperia64.timidityae.util.PlayHistoryStore.clear(getContext());
					Toast.makeText(getActivity(), R.string.plist_history_cleared, Toast.LENGTH_SHORT).show();
					dialog.dismiss();
				});
				builderSingle.show();
				return;
			}
			builderSingle.setTitle(getActivity().getResources().getString((pos == 0) ? R.string.plist_save2 : R.string.plist_mod));
			builderSingle.setNegativeButton(android.R.string.cancel, new DialogInterface.OnClickListener() {

				@Override
				public void onClick(DialogInterface dialog, int which) {
					dialog.dismiss();

				}
			});
			if (pos != 0) {
				if (fname == null || path == null || pos < 0 || pos >= fname.size() || pos >= path.size()) return; final String targetPath = path.get(pos); final String targetName = fname.get(pos);
				final int menuPos = pos;
				builderSingle.setNeutralButton(getResources().getString(R.string.plist_del), new DialogInterface.OnClickListener() {

					@Override
					public void onClick(DialogInterface dialog, int which) {
						if (!isAdded() || getActivity() == null) return; MaterialAlertDialogBuilder builderDouble = new MaterialAlertDialogBuilder(getActivity()).setIcon(R.mipmap.ic_launcher).setTitle(String.format(getActivity().getResources().getString(R.string.plist_del2), targetName));
						builderDouble.setPositiveButton(android.R.string.yes, new DialogInterface.OnClickListener() {

							@Override
							public void onClick(DialogInterface dialog, int which) {
								if (!isAdded() || getActivity() == null) return; File f = new File(targetPath);
								if (f.exists()) {
									String[] x = null;
									try {
										new FileOutputStream(targetPath, true).close();
									} catch (FileNotFoundException e) {
										x = DocumentFileUtils.getExternalFilePaths(getActivity(), f.getAbsolutePath());
									} catch (IOException e) {
										e.printStackTrace();
									}

									if (x != null) {
										DocumentFileUtils.tryToDeleteFile(getActivity(), targetPath);
									} else {
										f.delete();
									}
								}
								getPlaylists(null);
								dialog.dismiss();
							}
						});
						builderDouble.setNegativeButton(android.R.string.no, new DialogInterface.OnClickListener() {

							@Override
							public void onClick(DialogInterface dialog, int which) {
								dialog.dismiss();
							}
						});
						builderDouble.show();
					}
				});
				builderSingle.setPositiveButton(getResources().getString(R.string.plist_ren), new DialogInterface.OnClickListener() {

					@Override
					public void onClick(DialogInterface dialog, int which) {
						if (!isAdded() || getActivity() == null) return;
						MaterialAlertDialogBuilder alert = new MaterialAlertDialogBuilder(getActivity());

						alert.setTitle(String.format(getResources().getString(R.string.plist_ren2), targetName));

						final EditText input = new EditText(getActivity());
						input.setInputType(InputType.TYPE_CLASS_TEXT);
						if (targetName != null) {
							input.setText(targetName);
							input.setSelection(input.getText().length());
						}
						alert.setView(input);

						alert.setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
							public void onClick(DialogInterface dialog, int whichButton) {
								if (!isAdded() || getActivity() == null) return;
								if (!isAdded() || getActivity() == null) return; String value = sanitizePlaylistName(input.getText().toString());
								if (value == null) {
									Toast.makeText(getActivity(), R.string.plist_bad_name, Toast.LENGTH_SHORT).show();
									return;
								}
								File f = new File(targetPath);
								File f2 = new File(targetPath.substring(0, targetPath.lastIndexOf(File.separator) + 1) + value + ".tpl");
								if (f.exists()) {
									if (f2.exists()) {
										Toast.makeText(getActivity(), getResources().getString(R.string.plist_ex), Toast.LENGTH_SHORT).show();
									} else {
										String[] x = null;
										try {
											new FileOutputStream(f.getAbsolutePath(), true).close();
										} catch (FileNotFoundException e) {
											x = DocumentFileUtils.getExternalFilePaths(getActivity(), f.getAbsolutePath());
										} catch (IOException e) {
											e.printStackTrace();
										}

										if (x != null) {
											DocumentFileUtils.renameDocumentFile(getActivity(), f.getAbsolutePath(), f2.getAbsolutePath().substring(f2.getAbsolutePath().indexOf(x[1]) + x[1].length()));
										} else {
											f.renameTo(f2);
										}

									}
								} else
									Toast.makeText(getActivity(), getResources().getString(R.string.plist_pnf), Toast.LENGTH_SHORT).show();
								getPlaylists(null);
								dialog.dismiss();
							}

						});

						alert.setNegativeButton(android.R.string.cancel, new DialogInterface.OnClickListener() {
							public void onClick(DialogInterface dialog, int whichButton) {
								dialog.dismiss();
							}
						});

						alert.show();
					}
				});
			} else {

				final EditText input2 = new EditText(getActivity());
				input2.setInputType(InputType.TYPE_CLASS_TEXT);
				builderSingle.setView(input2);
				builderSingle.setPositiveButton(getResources().getString(R.string.plist_save), new DialogInterface.OnClickListener() {

					@Override
					public void onClick(DialogInterface dialog, int which) {
						if (!isAdded() || getActivity() == null) return; String value = sanitizePlaylistName(input2.getText().toString());
						if (value == null) {
							Toast.makeText(getActivity(), R.string.plist_bad_name, Toast.LENGTH_SHORT).show();
							return;
						}
						tmpName = playlistDir + File.separator + value + ".tpl";
						vola = currPlist;
						write();
					}
				});
			}
			builderSingle.show();
		} else if ("HISTORY".equals(plistName)) {
			ArrayList<String> normalPaths = (shouldUseDragNDrop() ? Globals.uuidToNormal(path) : path);
			if (normalPaths == null || pos < 0 || pos >= normalPaths.size()) return;
			final String targetPath = normalPaths.get(pos);
			new MaterialAlertDialogBuilder(getActivity())
					.setIcon(R.mipmap.ic_launcher)
					.setTitle(PlaylistAdapter.displayName(targetPath))
					.setPositiveButton(R.string.plist_history_remove, (dialog, which) -> {
						if (!isAdded() || getActivity() == null) return; com.xperia64.timidityae.util.PlayHistoryStore.remove(getContext(), targetPath);
						getPlaylists("HISTORY");
					})
					.setNeutralButton(R.string.plist_add_to_saved, (dialog, which) -> { if (!isAdded() || getActivity() == null) return; showAddToSavedPlaylistDialog(targetPath); })
					.setNegativeButton(android.R.string.cancel, (dialog, which) -> dialog.dismiss())
					.show();
		} else if ("CURRENT".equals(plistName)) {
			ArrayList<String> normalPaths = (shouldUseDragNDrop() ? Globals.uuidToNormal(path) : path);
			if (normalPaths == null || pos < 0 || pos >= normalPaths.size()) return;
			scrollPosition = pos;
			final int menuPos = pos;
			final String targetPath = normalPaths.get(pos);
			final ArrayAdapter<String> arrayAdapter = new ArrayAdapter<>(getActivity(), R.layout.dialog_menu_item);
			arrayAdapter.add(getResources().getString(R.string.plist_ds));
			arrayAdapter.add(getResources().getString(R.string.plist_add_to_saved));
			arrayAdapter.add(getResources().getString(R.string.plist_save2));
			new MaterialAlertDialogBuilder(getActivity())
					.setIcon(R.mipmap.ic_launcher)
					.setTitle(PlaylistAdapter.displayName(targetPath))
					.setNegativeButton(android.R.string.cancel, (dialog, which) -> dialog.dismiss())
					.setAdapter(arrayAdapter, new DialogInterface.OnClickListener() {
						@Override
						public void onClick(DialogInterface dialog, int which) {
							if (!isAdded() || getActivity() == null) return; switch (which) {
								case 0:
									Intent removeIntent = new Intent();
									removeIntent.setAction(Constants.msrv_rec);
									removeIntent.putExtra(Constants.msrv_cmd, Constants.msrv_cmd_remove_plist_item);
									removeIntent.putExtra(Constants.msrv_songnum, menuPos);
									AppBroadcast.send(getActivity(), removeIntent);
									break;
								case 1:
									showAddToSavedPlaylistDialog(targetPath);
									break;
								case 2:
									showSaveCurrentPlaylistDialog();
									break;
							}
						}
					})
					.show();
		} else if (plistName != null) {
			scrollPosition = pos;
			final int menuPos = pos;
			String itemTitle = getResources().getString(R.string.plist_modit);
			ArrayList<String> normalPaths = (shouldUseDragNDrop() ? Globals.uuidToNormal(path) : path);
			if (normalPaths != null && menuPos >= 0 && menuPos < normalPaths.size()) {
				String dn = PlaylistAdapter.displayName(normalPaths.get(menuPos));
				if (!dn.isEmpty()) itemTitle = dn;
			}
			MaterialAlertDialogBuilder builderSingle = new MaterialAlertDialogBuilder(getActivity());

			builderSingle.setIcon(R.mipmap.ic_launcher);
			builderSingle.setTitle(itemTitle);
			final ArrayAdapter<String> arrayAdapter = new ArrayAdapter<>(getActivity(), R.layout.dialog_menu_item);
			arrayAdapter.add(getResources().getString(R.string.plist_ds));
			arrayAdapter.add(getResources().getString(R.string.plist_addcsh));
			arrayAdapter.add(getResources().getString(R.string.plist_addsh));
			arrayAdapter.add(getResources().getString(R.string.plist_addfh));
			arrayAdapter.add(getResources().getString(R.string.plist_addfth));
			builderSingle.setNegativeButton(android.R.string.cancel, new DialogInterface.OnClickListener() {

				@Override
				public void onClick(DialogInterface dialog, int which) {
					dialog.dismiss();
				}
			});

			builderSingle.setAdapter(arrayAdapter, new DialogInterface.OnClickListener() {

				@Override
				public void onClick(DialogInterface dialog, int which) {
					if (!isAdded() || getActivity() == null) return; vola = parsePlist(tmpName = plistName);
					loki = menuPos;
					switch (which) {
						case 0:
							setItem(null, -1);
							write();
							break;
						case 1:
							if (getActivity() instanceof TimidityActivity && ((TimidityActivity) getActivity()).currSongName != null) {
								setItem(((TimidityActivity) getActivity()).currSongName, 0);
								write();
							}
							break;
						case 2:
							new FileBrowserDialog().create(0, Globals.getSupportedExtensions(), PlaylistFragment.this, getActivity(), getActivity().getLayoutInflater(), false, SettingsStorage.homeFolder, getActivity().getResources().getString(R.string.fb_add));
							break;
						case 3:
							new FileBrowserDialog().create(1, null, PlaylistFragment.this, getActivity(), getActivity().getLayoutInflater(), false, SettingsStorage.homeFolder, getActivity().getResources().getString(R.string.fb_add));
							break;
						case 4:
							new FileBrowserDialog().create(2, null, PlaylistFragment.this, getActivity(), getActivity().getLayoutInflater(), false, SettingsStorage.homeFolder, getActivity().getResources().getString(R.string.fb_add));
							break;
					}
				}
			});
			builderSingle.show();
		}
	}
}

