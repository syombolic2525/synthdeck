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
import android.system.ErrnoException;
import android.system.Os;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.xperia64.timidityae.JNIHandler;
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
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

public class PlaylistFragment extends Fragment implements FileBrowserDialogListener {

	private String playlistDir;
	private boolean gotPlaylists = false;
	private ActionPlaylistBackListener mCallback;
	private ArrayList<String> path;
	private ArrayList<String> fname;
	private ArrayList<String> currPlist;
	private boolean queueChangedDuringEdit;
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
	private View importBtn;
	private String oldSearchTxt = "";
	private PlaylistAdapter ada;
	private RecyclerView recycler;
	private ItemTouchHelper dragHelper;
	private boolean dragMoved = false;
	private ArrayList<String> dragSnapshot;
	private int playlistLoadGeneration;
	private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "timidity-playlist-io");
		t.setDaemon(true);
		return t;
	});

	private void runIo(Runnable task) {
		if (ioExecutor.isShutdown()) return;
		try {
			ioExecutor.execute(task);
		} catch (RejectedExecutionException ignored) {
		}
	}

	private void postUi(Runnable task) {
		final androidx.fragment.app.FragmentActivity act = getActivity();
		if (act == null || !isAdded()) return;
		act.runOnUiThread(() -> {
			if (!isAdded() || getActivity() == null) return;
			task.run();
		});
	}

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
		importBtn = root.findViewById(R.id.plistImportBtn);
		if (importBtn != null) {
			importBtn.setOnClickListener(new View.OnClickListener() {
				@Override
				public void onClick(View v) {
					launchPlaylistImport();
				}
			});
		}
		searchTxt = root.findViewById(R.id.searchText);
		final View searchClear = root.findViewById(R.id.plistSearchClear);
		if (searchClear != null) {
			searchClear.setOnClickListener(v -> {
				if (searchTxt != null) searchTxt.setText("");
			});
		}
		if (!isPlaylist) {
			searchTxt.setVisibility(View.GONE);
			if (searchClear != null) searchClear.setVisibility(View.GONE);
		}
		recycler = root.findViewById(R.id.plistRecycler);
		recycler.setLayoutManager(new LinearLayoutManager(getActivity()));
		dragHelper = new ItemTouchHelper(new DragCallback());
		dragHelper.attachToRecyclerView(recycler);
		searchTxt.addTextChangedListener(new TextWatcher() {
			@Override
			public void onTextChanged(CharSequence cs, int arg1, int arg2, int arg3) {
				if (searchClear != null) {
					searchClear.setVisibility(isPlaylist && cs != null && cs.length() > 0 ? View.VISIBLE : View.GONE);
				}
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
			refreshPlayback();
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
		if (!isAdded() || getContext() == null)
			return;
		if (getplaylisthreadrunning)
			return;

		getplaylisthreadrunning = true;
		try {
			if (which == null) {
				if (searchTxt != null) {
					searchTxt.setVisibility(View.GONE);
					View clearBtn = getView() != null ? getView().findViewById(R.id.plistSearchClear) : null;
					if (clearBtn != null) clearBtn.setVisibility(View.GONE);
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
			isPlaylist = false;
			plistName = null;
			if (mCallback != null) mCallback.needPlaylistBackCallback(false, false);
			final ArrayList<String> names = new ArrayList<>();
			final ArrayList<String> paths = new ArrayList<>();
			final String dir = playlistDir;
			names.add("[ " + getResources().getString(R.string.plist_curr) + " ]");
			paths.add("CURRENT");
			names.add("[ " + getResources().getString(R.string.plist_history) + " ]");
			paths.add("HISTORY");
			runIo(new Runnable() {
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
					postUi(new Runnable() {
						@Override
						public void run() {
							if (generation != playlistLoadGeneration || recycler == null) return;
							isPlaylist = false;
							plistName = null;
							fname = names;
							path = paths;
							installAdapter(names, false, false);
						}
					});
				}
			});
			return;
		} else { // An actual playlist
			boolean isVirtual = which.equals("CURRENT") || which.equals("HISTORY");
			if (mCallback != null) mCallback.needPlaylistBackCallback(true, isVirtual);
			isPlaylist = true;
			if (which.equals("CURRENT")) // current playlist
			{
				path = new ArrayList<>();
				fname = new ArrayList<>();
				if (currPlist != null && currPlist.size() > 0) {
					copyPlist = false;
					for (String xx : currPlist) {
						path.add(xx);
						fname.add(xx.substring(xx.lastIndexOf('/') + 1, xx.length()));
					}
				}
				if (shouldUseDragNDrop())
					path = Globals.normalToUuid(path);
			} else if (which.equals("HISTORY")) {
				copyPlist = true;
				final Context appCtx = requireContext().getApplicationContext();
				final boolean useDnd = shouldUseDragNDrop();
				runIo(() -> {
					final ArrayList<String> recent = com.xperia64.timidityae.util.PlayHistoryStore.list(appCtx);
					final ArrayList<String> loadedNames = new ArrayList<>(recent.size());
					for (String xx : recent) {
						loadedNames.add(xx.substring(xx.lastIndexOf('/') + 1));
					}
					final ArrayList<String> adapterPaths = useDnd ? Globals.normalToUuid(recent) : recent;
					postUi(() -> {
						if (generation != playlistLoadGeneration || recycler == null) return;
						path = adapterPaths;
						fname = loadedNames;
						installAdapter(adapterPaths, false, false);
					});
				});
				return;
			} else { // Another playlist
				copyPlist = true;
				final boolean useDnd = shouldUseDragNDrop();
				runIo(() -> {
					final ArrayList<String> parsed = parsePlist(which);
					final ArrayList<String> loadedNames = new ArrayList<>(parsed.size());
					for (String name : parsed) {
						loadedNames.add(name.substring(name.lastIndexOf('/') + 1));
					}
					final ArrayList<String> adapterPaths = useDnd ? Globals.normalToUuid(parsed) : parsed;
					postUi(() -> {
						if (generation != playlistLoadGeneration || recycler == null) return;
						vola = new ArrayList<>(parsed);
						path = adapterPaths;
						fname = loadedNames;
						installAdapter(adapterPaths, false, useDnd);
					});
				});
				return;
			}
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
				queueChangedDuringEdit = false;
				refreshPlayback();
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
        importBtn=null;
        recycler=null;
        ada=null;
        searchTxt=null;
        actionBar=null;
        super.onDestroyView();
    }

	@Override
	public void onDestroy() {
		ioExecutor.shutdownNow();
		super.onDestroy();
	}

    private boolean savedList() {
        return isPlaylist && plistName!=null && !"CURRENT".equals(plistName) && !"HISTORY".equals(plistName);
    }

    public boolean canUseAddAction() {
        return !isPlaylist || savedList();
    }

    public boolean exitEditMode() {
        if (ada == null || !ada.editing) return false;
        ada.selected.clear();
        ada.editing = false;
        if (queueChangedDuringEdit) {
            reloadQueueRows();
            return true;
        }
        ada.notifyDataSetChanged();
        tools();
        return true;
    }

    private void tools() {
        if (getView()==null || ada==null) return;
        android.widget.LinearLayout bar=getView().findViewById(R.id.libBar);
        bar.removeAllViews();
        TextView emptyView = getView().findViewById(R.id.plistEmpty);
        if(!isPlaylist) {
            LibraryActions.label(bar,getString(R.string.lib_library)+"  ·  "+Math.max(0,ada.getItemCount()-2));
            LibraryActions.button(bar,R.string.lib_browse,false,this::browse);
            if (emptyView != null) emptyView.setVisibility(View.GONE);
            return;
        }
        int count=ada.getItemCount();
        if (emptyView != null) {
            if (count == 0) {
                emptyView.setText(ada.isFiltering() ? R.string.plist_empty_search : R.string.lib_empty);
                emptyView.setVisibility(View.VISIBLE);
            } else {
                emptyView.setVisibility(View.GONE);
            }
        }
        String name=savedList()?LibraryActions.title(new File(plistName)):
                getString("CURRENT".equals(plistName)?R.string.plist_curr:R.string.plist_history);
        if(!ada.editing) {
            LibraryActions.button(bar,R.string.lib_back,false,()->getPlaylists(null));
            LibraryActions.label(bar,count==0?getString(ada.isFiltering()?R.string.lib_none:R.string.lib_empty):
                    name+" · "+count);
            if (savedList()) {
                LibraryActions.button(bar, R.string.lib_add, false, this::browse);
            }
            if(path!=null && !path.isEmpty()) LibraryActions.button(bar,R.string.lib_pick,false,()->{
                ada.editing=true;
                ada.notifyDataSetChanged();
                tools();
            });
        } else {
            LibraryActions.button(bar,R.string.lib_done,false,()->{
                ada.selected.clear();
                ada.editing=false;
                if (queueChangedDuringEdit) {
                    reloadQueueRows();
                    return;
                }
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
        int[] actions=savedList()?new int[]{R.string.lib_save,R.string.lib_play,R.string.lib_top,
                R.string.lib_end,R.string.lib_remove}:new int[]{R.string.lib_save,R.string.lib_play};
        LibraryActions.menu(requireContext(),getString(R.string.lib_selected,chosen.size()),actions,id->{
            if(!isAdded() || getView()==null || adapter!=ada) return;
            if(id==R.string.lib_play) {
                ((TimidityActivity)requireActivity()).selectedSong(chosen,0,true,true,true);
            } else if(id==R.string.lib_save) {
                LibraryActions.choose(requireContext(),chosen,savedList()?new File(plistName):null,()->{
                    if(isAdded() && getView()!=null) getPlaylists(plistName);
                });
            } else {
                File target=new File(plistName);
                if(id==R.string.lib_top) rest.addAll(0,chosen);
                if(id==R.string.lib_end) rest.addAll(chosen);
                LibraryActions.save(requireContext(),target,before,rest,()->{
                    if(!isAdded() || getView()==null) return;
                    if(target.getAbsolutePath().equals(plistName)) {
                        if(searchTxt!=null) searchTxt.setText("");
                        getPlaylists(target.getAbsolutePath());
                    }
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
			if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && viewHolder != null) {
				if (dragSnapshot == null && path != null) {
					dragSnapshot = new ArrayList<>(path);
				}
				viewHolder.itemView.setAlpha(0.94f);
				viewHolder.itemView.setElevation(8f * viewHolder.itemView.getResources().getDisplayMetrics().density);
			}
		}

		@Override
		public void clearView(@NonNull RecyclerView rv, @NonNull RecyclerView.ViewHolder viewHolder) {
			super.clearView(rv, viewHolder);
			viewHolder.itemView.setAlpha(1f);
			viewHolder.itemView.setElevation(0f);
			final ArrayList<String> rollbackOrder = dragSnapshot;
			dragSnapshot = null;
			if (!dragMoved)
				return;
			dragMoved = false;
			final String targetPlist = plistName; final PlaylistAdapter targetAda = ada; // Leave the touch callback before touching the .tpl.
			rv.post(new Runnable() {
				@Override
				public void run() {
					if (!isAdded() || getView() == null || ada != targetAda || !savedList() || targetPlist == null || !targetPlist.equals(plistName)) return;
					saveReordering(rollbackOrder);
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

	public void updateQueue(ArrayList<String> queue) {
		boolean changed = !java.util.Objects.equals(currPlist, queue);
		currPlist = queue;
		if (changed && isPlaylist && "CURRENT".equals(plistName) && ada != null) {
			if (!ada.editing) {
				reloadQueueRows();
				return;
			}
			queueChangedDuringEdit = true;
		}
		refreshPlayback();
	}

	private void reloadQueueRows() {
		int first = getListPosition();
		getPlaylists(plistName);
		setListPosition(first);
	}

	public void refreshPlayback() {
		showPlayback(JNIHandler.isActive(), JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSED
				|| JNIHandler.state == JNIHandler.PlaybackState.STATE_PAUSING);
	}

	public void showPlayback(boolean active, boolean paused) {
		if (ada == null || !ada.tracks) return;
		String song = active && !JNIHandler.isExportingWav()
				? playbackSongForQueue(JNIHandler.currentSongPath, currPlist, Globals.highlightMe, queueChangedDuringEdit)
				: null;
		ada.setPlayback(song, queueChangedDuringEdit ? -1 : Globals.highlightMe, paused);
	}

	/**
	 * The queue keeps the original playlist entry (raw /sdcard path, SAF URI or
	 * registered cache path). JNIHandler.currentSongPath may be a different
	 * staging path after MusicService resolves it.
	 */
	static String playbackSongForQueue(String fallback, ArrayList<String> queue, int highlight,
			boolean queueChangedDuringEdit) {
		if (!queueChangedDuringEdit && queue != null && highlight >= 0 && highlight < queue.size()) {
			String entry = queue.get(highlight);
			if (entry != null && !entry.isEmpty()) return entry;
		}
		return fallback;
	}

	public ArrayList<String> parsePlist(String path) {
		ArrayList<String> plist = new ArrayList<>();
		try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(path), StandardCharsets.UTF_8))) {
			String strLine;
			while ((strLine = br.readLine()) != null) {
				String trimmed = com.xperia64.timidityae.util.TextDecoder.stripBom(strLine).trim();
				if (Globals.isStoredPlaylistEntry(trimmed))
					plist.add(trimmed);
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
		final Context appCtx = getActivity().getApplicationContext();
		final String destDir = playlistDir;
		final List<Uri> uriSnapshot = new ArrayList<>(uris);
		runIo(() -> {
			int imported = 0;
			int skipped = 0;
			for (Uri uri : uriSnapshot) {
				if (uri != null && importPlaylistFromUri(appCtx, destDir, uri)) {
					imported++;
				} else {
					skipped++;
				}
			}
			final int importedCount = imported;
			final int skippedCount = skipped;
			postUi(() -> {
				Toast.makeText(getActivity(),
						getString(R.string.plist_import_summary, importedCount, skippedCount),
						Toast.LENGTH_LONG).show();
				if (importedCount > 0) {
					getPlaylists(isPlaylist ? plistName : null);
				}
			});
		});
	}

	private boolean importPlaylistFromUri(Context appCtx, String destDir, Uri uri) {
		if (appCtx == null || uri == null) return false;
		String displayName = "imported";
		try (Cursor cursor = appCtx.getContentResolver().query(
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
				appCtx.getContentResolver().openInputStream(uri), StandardCharsets.UTF_8))) {
			String line;
			while ((line = br.readLine()) != null) {
				String trimmed = com.xperia64.timidityae.util.TextDecoder.stripBom(line).trim();
				if (!Globals.isStoredPlaylistEntry(trimmed)) continue;
				lines.add(trimmed);
			}
		} catch (Exception e) {
			return false;
		}
		if (lines.isEmpty()) {
			return false;
		}
		File dir = new File(destDir);
		if (!dir.exists() && !dir.mkdirs()) return false;
		File target = new File(dir, safe + ".tpl");
		int suffix = 2;
		while (target.exists() && suffix < 100) {
			target = new File(dir, safe + "_" + suffix++ + ".tpl");
		}
		if (target.exists()) {
			return false;
		}
		return writeLinesAtomically(target.getAbsolutePath(), lines);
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
				if (Globals.isPlayablePlaylistEntry(path)) vola.add(loki++, path);
				break;
			case 1:
				if (path == null) break;
				File f = new File(path);
				if (f.exists() && f.isDirectory()) {
					File[] files = f.listFiles();
					if (files == null) break;
					Arrays.sort(files, new FileComparator());
					for (File ff : files) {
						if (ff != null && Globals.isPlayablePlaylistEntry(ff.getAbsolutePath())) {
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
						if (foo != null && Globals.isPlayablePlaylistEntry(foo.getAbsolutePath())) {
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
			final String targetPlist = plistName;
			runIo(() -> {
				final ArrayList<String> loaded = parsePlist(targetPlist);
				postUi(() -> {
					if (!targetPlist.equals(plistName)) return;
					vola = loaded;
					tmpName = targetPlist;
					loki = vola.size();
					MaterialAlertDialogBuilder builderSingle = new MaterialAlertDialogBuilder(getActivity());
					builderSingle.setIcon(R.mipmap.ic_launcher);
					builderSingle.setTitle(getResources().getString(R.string.plist_addto));
					final ArrayAdapter<String> arrayAdapter = new ArrayAdapter<>(getActivity(), R.layout.dialog_menu_item);
					arrayAdapter.add(getResources().getString(R.string.plist_addcs));
					arrayAdapter.add(getResources().getString(R.string.plist_adds));
					arrayAdapter.add(getResources().getString(R.string.plist_addf));
					arrayAdapter.add(getResources().getString(R.string.plist_addft));
					arrayAdapter.add(getResources().getString(R.string.plist_add_from_existing));
					builderSingle.setNegativeButton(android.R.string.cancel, new DialogInterface.OnClickListener() {

						@Override
						public void onClick(DialogInterface dialog, int which) {
							dialog.dismiss();
						}
					});

					builderSingle.setAdapter(arrayAdapter, new DialogInterface.OnClickListener() {

						@Override
						public void onClick(DialogInterface dialog, int which) {
							if (!isAdded() || getActivity() == null) return;
							runIo(() -> {
								final ArrayList<String> fresh = parsePlist(targetPlist);
								postUi(() -> {
									vola = fresh;
									tmpName = targetPlist;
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
										case 4:
											showAddFromExistingPlaylist();
											break;
									}
								});
							});
						}
					});
					builderSingle.show();
				});
			});
		} else {
			MaterialAlertDialogBuilder alert = new MaterialAlertDialogBuilder(getActivity());
			alert.setTitle(getResources().getString(R.string.plist_crea));
			final EditText input = new EditText(getActivity());
			input.setInputType(InputType.TYPE_CLASS_TEXT);
			alert.setView(input);
			alert.setNegativeButton(android.R.string.cancel, null);
			alert.setPositiveButton(android.R.string.ok, (dialog, whichButton) -> {
				if (!isAdded() || getActivity() == null) return;
				String value = sanitizePlaylistName(input.getText().toString());
				if (value == null) {
					Toast.makeText(getActivity(), R.string.plist_bad_name, Toast.LENGTH_SHORT).show();
					return;
				}
				showNewPlaylistOptions(value);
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
		final String targetPlist = plistName;
		if (targetPlist == null) {
			vola = new ArrayList<>();
			loki = 0;
			return;
		}
		runIo(() -> {
			final ArrayList<String> loaded = parsePlist(targetPlist);
			postUi(() -> {
				vola = loaded;
				loki = vola.size();
			});
		});
	}

	private void writeListTo(final String destPath, final ArrayList<String> list, final boolean refresh) {
		if (destPath == null || list == null) return;
		final ArrayList<String> snapshot = new ArrayList<>(list);
		runIo(() -> {
			final boolean ok = writeLinesAtomically(destPath, snapshot);
			postUi(() -> {
				if (!ok) {
					Toast.makeText(getActivity(), R.string.plist_save_failed, Toast.LENGTH_SHORT).show();
				}
				if (refresh) {
					getPlaylists(isPlaylist ? plistName : null);
				}
			});
		});
	}

	public void write() {
		writeInternal();
	}

	private void writeInternal() {
		if (vola == null || tmpName == null) return;
		final String destPath = tmpName;
		final ArrayList<String> snapshot = new ArrayList<>(vola);
		final boolean refresh = refreshAfterWrite;
		refreshAfterWrite = true;
		runIo(() -> {
			final boolean ok = writeLinesAtomically(destPath, snapshot);
			postUi(() -> {
				if (!ok) {
					Toast.makeText(getActivity(), R.string.plist_save_failed, Toast.LENGTH_SHORT).show();
				}
				if (refresh) {
					getPlaylists(isPlaylist ? plistName : null);
				}
			});
		});
	}

	private static boolean writeLinesAtomically(String destPath, List<String> lines) {
		if (lines == null || destPath == null) return false;
		StringBuilder body = new StringBuilder();
		for (String str : lines) {
			if (str == null || str.indexOf('\n') >= 0 || str.indexOf('\r') >= 0) {
				return false;
			}
			body.append(str).append('\n');
		}
		byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
		File dst = new File(destPath);
		File parentDir = dst.getParentFile();
		if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs() && !parentDir.isDirectory()) {
			return false;
		}
		File part = null;
		boolean written = false;
		try {
			part = (parentDir != null)
					? File.createTempFile(".plist-", ".part", parentDir)
					: new File(destPath + ".part");
			try (FileOutputStream fos = new FileOutputStream(part, false)) {
				fos.write(bytes);
				fos.flush();
				fos.getFD().sync();
			}
			try {
				Os.rename(part.getAbsolutePath(), dst.getAbsolutePath());
				written = true;
			} catch (ErrnoException | RuntimeException e) {
				if (part.renameTo(dst)) {
					written = true;
				} else {
					// Same-directory rename should always work; keep a fallback for
					// FAT/SDCardFS setups that refuse it.
					try (FileOutputStream direct = new FileOutputStream(dst, false)) {
						direct.write(bytes);
						direct.flush();
						direct.getFD().sync();
						written = true;
					}
				}
			}
		} catch (IOException | SecurityException e) {
			android.util.Log.w("PlaylistFragment", "Failed saving playlist " + destPath, e);
			written = false;
		} finally {
			if (part != null && part.exists() && !part.delete()) {
				part.deleteOnExit();
			}
		}
		return written;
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
		for (int i = 0; i < name.length(); i++) {
			char c = name.charAt(i);
			if (c <= 0x1F || c == '/' || c == '\\' || c == '*' || c == '|' || c == '?'
					|| c == ':' || c == '<' || c == '>' || c == '"') {
				return null;
			}
		}
		// Cap UTF-8 byte length <= 240 so name + ".tpl" stays within 255-byte NAME_MAX without splitting code points.
		byte[] utf8 = name.getBytes(StandardCharsets.UTF_8);
		if (utf8.length > 240) {
			StringBuilder sb = new StringBuilder();
			int bytes = 0;
			for (int i = 0; i < name.length(); ) {
				int cp = name.codePointAt(i);
				int charCount = Character.charCount(cp);
				int cpBytes = cp <= 0x7F ? 1 : (cp <= 0x7FF ? 2 : (cp <= 0xFFFF ? 3 : 4));
				if (bytes + cpBytes > 240) break;
				sb.appendCodePoint(cp);
				bytes += cpBytes;
				i += charCount;
			}
			name = sb.toString().trim();
			if (name.isEmpty() || name.equals(".") || name.equals("..")) return null;
		}
		return name;
	}

	public ArrayList<String> getArrayList() {
		return path;
	}

	public void saveReordering() {
		saveReordering(null);
	}

	private void saveReordering(final ArrayList<String> rollbackOrder) {
		if (!savedList()) return;
		final String targetPlist = plistName;
		final PlaylistAdapter targetAda = ada;
		final ArrayList<String> normalized = Globals.uuidToNormal(path);
		vola = normalized;
		final ArrayList<String> snapshot = new ArrayList<>(normalized);
		runIo(() -> {
			final boolean ok = writeLinesAtomically(targetPlist, snapshot);
			if (!ok) {
				postUi(() -> {
					Toast.makeText(getActivity(), R.string.plist_save_failed, Toast.LENGTH_SHORT).show();
					if (targetPlist != null && targetPlist.equals(plistName) && ada == targetAda) {
						if (rollbackOrder != null) {
							path = new ArrayList<>(rollbackOrder);
							vola = Globals.uuidToNormal(path);
							installAdapter(path, false, shouldUseDragNDrop());
						} else {
							getPlaylists(targetPlist);
						}
					}
				});
			}
		});
	}

	private interface SongSelectionHandler {
		void onSongsSelected(ArrayList<String> songs);
	}

	private boolean ensurePlaylistFile(File target) {
		if (target == null || getActivity() == null) return false;
		if (target.exists()) return true;
		File parent = target.getParentFile();
		if (parent != null && !parent.exists() && !parent.mkdirs()) return false;
		try {
			new FileOutputStream(target).close();
			return true;
		} catch (FileNotFoundException e) {
			String[] needLol = DocumentFileUtils.getExternalFilePaths(getActivity(), playlistDir);
			if (needLol != null) {
				return DocumentFileUtils.tryToCreateFile(getActivity(), target.getAbsolutePath(), "timidityae/tpl");
			}
			try {
				return target.createNewFile();
			} catch (IOException ex) {
				return false;
			}
		} catch (IOException e) {
			return false;
		}
	}

	private void showNewPlaylistOptions(final String name) {
		if (!isAdded() || getActivity() == null) return;
		final File target = new File(playlistDir, name + ".tpl");
		if (target.exists()) {
			Toast.makeText(getActivity(), R.string.plist_ex, Toast.LENGTH_SHORT).show();
			return;
		}
		String[] options = new String[]{
				getString(R.string.plist_create_empty),
				getString(R.string.plist_create_existing)
		};
		new MaterialAlertDialogBuilder(requireActivity())
				.setTitle(R.string.plist_crea_method)
				.setItems(options, (dialog, which) -> {
					if (!isAdded() || getActivity() == null) return;
					if (which == 0) {
						runIo(() -> {
							final boolean created = ensurePlaylistFile(target);
							postUi(() -> {
								if (!created) {
									Toast.makeText(getActivity(), R.string.plist_save_failed, Toast.LENGTH_SHORT).show();
									return;
								}
								plistName = target.getAbsolutePath();
								getPlaylists(plistName);
							});
						});
					} else {
						createNewPlaylistFromExisting(name);
					}
				})
				.setNegativeButton(android.R.string.cancel, null)
				.show();
	}

	private void createNewPlaylistFromExisting(final String name) {
		if (!isAdded() || getActivity() == null) return;
		final File target = new File(playlistDir, name + ".tpl");
		if (target.exists()) {
			Toast.makeText(getActivity(), R.string.plist_ex, Toast.LENGTH_SHORT).show();
			return;
		}
		pickSongsFromPlaylist(false, R.string.plist_choose_source, songs ->
			LibraryActions.save(requireContext(), target, null, songs, () -> {
				if (!isAdded() || getActivity() == null) return;
				LibraryActions.toast(requireContext(), getString(R.string.lib_saved, name, songs.size()));
				plistName = target.getAbsolutePath();
				getPlaylists(plistName);
			}));
	}

	private void showAddFromExistingPlaylist() {
		showAddFromExistingPlaylist(-1);
	}

	private void showAddFromExistingPlaylist(final int insertAt) {
		if (!savedList() || getActivity() == null) return;
		final File target = new File(plistName);
		pickSongsFromPlaylist(true, insertAt >= 0 ? R.string.plist_add_from_existing_here : R.string.plist_add_from_existing,
			songs -> {
				if (!isAdded() || getView() == null) return;
				if (insertAt >= 0) {
					insertSongsIntoCurrentPlaylist(insertAt, songs);
				} else {
					LibraryActions.append(requireContext(), target, songs, () -> {
						if (isAdded() && getView() != null && target.getAbsolutePath().equals(plistName)) getPlaylists(plistName);
					});
				}
			});
	}

	private void insertSongsIntoCurrentPlaylist(final int position, final ArrayList<String> songs) {
		if (!savedList() || getActivity() == null) return;
		final File target = new File(plistName);
		final Context appCtx = requireContext().getApplicationContext();
		final ArrayList<String> toInsert = new ArrayList<>(songs);
		runIo(() -> {
			try {
				ArrayList<String> before = LibraryActions.read(target);
				int at = Math.max(0, Math.min(position, before.size()));
				ArrayList<String> after = new ArrayList<>(before);
				after.addAll(at, toInsert);
				postUi(() -> {
					if (getView() == null) return;
					LibraryActions.save(appCtx, target, before, after, () -> {
						if (isAdded() && getView() != null && target.getAbsolutePath().equals(plistName))
							getPlaylists(plistName);
					});
				});
			} catch (IOException e) {
				postUi(() -> Toast.makeText(getActivity(), R.string.plist_save_failed, Toast.LENGTH_SHORT).show());
			}
		});
	}

	private ArrayList<String> readPlaylistSongs(String ref) {
		ArrayList<String> out = new ArrayList<>();
		if ("CURRENT".equals(ref)) {
			if (currPlist != null) for (String song : currPlist) if (Globals.isStoredPlaylistEntry(song)) out.add(song);
			return out;
		}
		if ("HISTORY".equals(ref)) {
			for (String song : com.xperia64.timidityae.util.PlayHistoryStore.list(requireContext()))
				if (Globals.isStoredPlaylistEntry(song)) out.add(song);
			return out;
		}
		try {
			return LibraryActions.read(new File(ref));
		} catch (IOException e) {
			return new ArrayList<>();
		}
	}

	private void pickSongsFromPlaylist(final boolean excludeCurrent, final int dialogTitleRes,
			final SongSelectionHandler handler) {
		if (!isAdded() || getActivity() == null) return;
		final String dirPath = playlistDir;
		final String currentPlist = plistName;
		final String currLabel = "[ " + getString(R.string.plist_curr) + " ]";
		final String histLabel = "[ " + getString(R.string.plist_history) + " ]";
		runIo(() -> {
			final ArrayList<String> labels = new ArrayList<>();
			final ArrayList<String> refs = new ArrayList<>();
			labels.add(currLabel);
			refs.add("CURRENT");
			labels.add(histLabel);
			refs.add("HISTORY");
			File[] files = new File(dirPath).listFiles(f -> f.isFile()
					&& f.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".tpl"));
			if (files != null) {
				Arrays.sort(files, new FileComparator());
				for (File file : files) {
					if (excludeCurrent && currentPlist != null && file.getAbsolutePath().equals(currentPlist)) continue;
					labels.add(LibraryActions.title(file));
					refs.add(file.getAbsolutePath());
				}
			}
			postUi(() -> new MaterialAlertDialogBuilder(requireActivity())
					.setTitle(dialogTitleRes)
					.setItems(labels.toArray(new String[0]), (dialog, which) -> {
						if (!isAdded() || getActivity() == null) return;
						final String chosenLabel = labels.get(which);
						final String chosenRef = refs.get(which);
						runIo(() -> {
							final ArrayList<String> songs = readPlaylistSongs(chosenRef);
							postUi(() -> showPickSongsDialog(chosenLabel, songs, handler));
						});
					})
					.setNegativeButton(android.R.string.cancel, null)
					.show());
		});
	}

	private void showPickSongsDialog(final String sourceName, final ArrayList<String> songs,
			final SongSelectionHandler handler) {
		if (!isAdded() || getActivity() == null) return;
		if (songs == null || songs.isEmpty()) {
			Toast.makeText(getActivity(), R.string.lib_empty, Toast.LENGTH_SHORT).show();
			return;
		}
		final String[] labels = new String[songs.size()];
		java.util.HashMap<String, Integer> nameCounts = new java.util.HashMap<>();
		for (int i = 0; i < songs.size(); i++) {
			String base = PlaylistAdapter.displayName(songs.get(i));
			labels[i] = base;
			nameCounts.put(base, nameCounts.getOrDefault(base, 0) + 1);
		}
		for (int i = 0; i < songs.size(); i++) {
			if (nameCounts.getOrDefault(labels[i], 0) > 1) {
				labels[i] = labels[i] + " (#" + (i + 1) + ")";
			}
		}
		final boolean[] checked = new boolean[songs.size()];
		final android.app.Activity activity = getActivity(); if (activity == null) return;
		final int dp = Math.round(activity.getResources().getDisplayMetrics().density);
		final ArrayAdapter<String> adapter = new ArrayAdapter<String>(activity, 0, labels) {
			@NonNull
			@Override
			public View getView(int position, View convertView, @NonNull ViewGroup parent) {
				LinearLayout row; CheckBox box; TextView text; if (convertView instanceof LinearLayout && ((LinearLayout) convertView).getChildCount() >= 2 && ((LinearLayout) convertView).getChildAt(0) instanceof CheckBox && ((LinearLayout) convertView).getChildAt(1) instanceof TextView) { row = (LinearLayout) convertView; box = (CheckBox) row.getChildAt(0); text = (TextView) row.getChildAt(1); box.setChecked(checked[position]); text.setText(labels[position]); return row; } row = new LinearLayout(activity);
				row.setOrientation(LinearLayout.HORIZONTAL);
				row.setGravity(android.view.Gravity.CENTER_VERTICAL);
				row.setPadding(dp * 20, dp * 8, dp * 20, dp * 8);
				box = new CheckBox(activity);
				box.setChecked(checked[position]);
				box.setFocusable(false);
				box.setClickable(false);
				row.addView(box);
				text = new TextView(activity);
				text.setText(labels[position]);
				text.setTextSize(16);
				text.setSingleLine(true);
				text.setEllipsize(android.text.TextUtils.TruncateAt.END);
				row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
				return row;
			}
		};
		LinearLayout content = new LinearLayout(activity);
		content.setOrientation(LinearLayout.VERTICAL);
		LinearLayout controls = new LinearLayout(activity);
		controls.setGravity(android.view.Gravity.END);
		controls.setPadding(0, dp * 4, 0, 0);
		Button checkAll = new Button(activity);
		checkAll.setText(R.string.plist_select_all);
		Button clear = new Button(activity);
		clear.setText(R.string.plist_clear_checks);
		controls.addView(checkAll);
		controls.addView(clear);
		content.addView(controls);
		ListView list = new ListView(activity);
		list.setAdapter(adapter);
		int rows = Math.min(songs.size(), 7);
		content.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp * (rows * 52 + 8)));
		final androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
				.setTitle(getString(R.string.plist_choose_songs, sourceName))
				.setView(content)
				.setPositiveButton(android.R.string.ok, null)
				.setNegativeButton(android.R.string.cancel, null)
				.create();
		final Runnable updateOk = () -> {
			boolean any = false;
			for (boolean value : checked) if (value) {
				any = true;
				break;
			}
			Button ok = dialog.getButton(DialogInterface.BUTTON_POSITIVE);
			if (ok != null) ok.setEnabled(any);
		};
		list.setOnItemClickListener((parent, view, position, id) -> {
			checked[position] = !checked[position];
			adapter.notifyDataSetChanged();
			updateOk.run();
		});
		checkAll.setOnClickListener(v -> {
			Arrays.fill(checked, true);
			adapter.notifyDataSetChanged();
			updateOk.run();
		});
		clear.setOnClickListener(v -> {
			Arrays.fill(checked, false);
			adapter.notifyDataSetChanged();
			updateOk.run();
		});
		dialog.setOnShowListener(d -> {
			Button ok = dialog.getButton(DialogInterface.BUTTON_POSITIVE);
			if (ok != null) {
				ok.setOnClickListener(v -> {
					if (!isAdded() || getActivity() == null) return;
					ArrayList<String> chosen = new ArrayList<>();
					for (int i = 0; i < songs.size(); i++) if (checked[i]) chosen.add(songs.get(i));
					if (!chosen.isEmpty()) {
						dialog.dismiss();
						handler.onSongsSelected(chosen);
					}
				});
			}
			updateOk.run();
		});
		dialog.show();
	}

	private void showAddToSavedPlaylistDialog(final String songPath) {
		if (getActivity() == null || songPath == null || songPath.isEmpty()) return;
		final String dirPath = playlistDir;
		runIo(() -> {
			File dir = new File(dirPath);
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
			postUi(() -> {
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
								if (!isAdded() || getActivity() == null) return;
								if (which < 0 || which >= paths.size()) return;
								final String destPath = paths.get(which);
								final String destName = names.get(which);
								runIo(() -> {
									ArrayList<String> updated = parsePlist(destPath);
									updated.add(songPath);
									final boolean saved = writeLinesAtomically(destPath, updated);
									postUi(() -> Toast.makeText(getActivity(),
											saved ? getString(R.string.plist_added_to, destName) : getString(R.string.plist_save_failed),
											Toast.LENGTH_SHORT).show());
								});
							}
						})
						.setNegativeButton(android.R.string.cancel, null)
						.show();
			});
		});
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
						if (currPlist == null || currPlist.isEmpty()) {
							Toast.makeText(getActivity(), R.string.lib_empty, Toast.LENGTH_SHORT).show();
							return;
						}
						File target = new File(playlistDir, value + ".tpl");
						if (target.exists()) {
							Toast.makeText(getActivity(), R.string.plist_ex, Toast.LENGTH_SHORT).show();
							return;
						}
						writeListTo(target.getAbsolutePath(), currPlist, true);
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
								if (!isAdded() || getActivity() == null) return;
								final Context appCtx = getActivity().getApplicationContext();
								runIo(() -> {
									File f = new File(targetPath);
									if (f.exists()) {
										String[] x = null;
										try {
											new FileOutputStream(targetPath, true).close();
										} catch (FileNotFoundException e) {
											x = DocumentFileUtils.getExternalFilePaths(appCtx, f.getAbsolutePath());
										} catch (IOException e) {
											android.util.Log.w("PlaylistFragment", "Probe failed before delete", e);
										}

										if (x != null) {
											DocumentFileUtils.tryToDeleteFile(appCtx, targetPath);
										} else {
											f.delete();
										}
									}
									postUi(() -> getPlaylists(null));
								});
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
								final String value = sanitizePlaylistName(input.getText().toString());
								if (value == null) {
									Toast.makeText(getActivity(), R.string.plist_bad_name, Toast.LENGTH_SHORT).show();
									return;
								}
								final Context appCtx = getActivity().getApplicationContext();
								runIo(() -> {
									File f = new File(targetPath);
									File f2 = new File(targetPath.substring(0, targetPath.lastIndexOf(File.separator) + 1) + value + ".tpl");
									int errorRes = 0;
									if (f.exists()) {
										if (f2.exists()) {
											errorRes = R.string.plist_ex;
										} else {
											String[] x = null;
											try {
												new FileOutputStream(f.getAbsolutePath(), true).close();
											} catch (FileNotFoundException e) {
												x = DocumentFileUtils.getExternalFilePaths(appCtx, f.getAbsolutePath());
											} catch (IOException e) {
												android.util.Log.w("PlaylistFragment", "Probe failed before rename", e);
											}

											if (x != null) {
												DocumentFileUtils.renameDocumentFile(appCtx, f.getAbsolutePath(), f2.getAbsolutePath().substring(f2.getAbsolutePath().indexOf(x[1]) + x[1].length()));
											} else {
												f.renameTo(f2);
											}
										}
									} else {
										errorRes = R.string.plist_pnf;
									}
									final int finalErrorRes = errorRes;
									postUi(() -> {
										if (finalErrorRes != 0) {
											Toast.makeText(getActivity(), finalErrorRes, Toast.LENGTH_SHORT).show();
										}
										getPlaylists(null);
									});
								});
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
						if (currPlist == null || currPlist.isEmpty()) {
							Toast.makeText(getActivity(), R.string.lib_empty, Toast.LENGTH_SHORT).show();
							return;
						}
						File target = new File(playlistDir, value + ".tpl");
						if (target.exists()) {
							Toast.makeText(getActivity(), R.string.plist_ex, Toast.LENGTH_SHORT).show();
							return;
						}
						writeListTo(target.getAbsolutePath(), currPlist, true);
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
			arrayAdapter.add(getResources().getString(R.string.plist_add_from_existing_here));
			builderSingle.setNegativeButton(android.R.string.cancel, new DialogInterface.OnClickListener() {

				@Override
				public void onClick(DialogInterface dialog, int which) {
					dialog.dismiss();
				}
			});

			builderSingle.setAdapter(arrayAdapter, new DialogInterface.OnClickListener() {

				@Override
				public void onClick(DialogInterface dialog, int which) {
					if (!isAdded() || getActivity() == null) return;
					final String targetPlist = plistName;
					runIo(() -> {
						final ArrayList<String> loaded = parsePlist(targetPlist);
						postUi(() -> {
							vola = loaded;
							tmpName = targetPlist;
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
								case 5:
									showAddFromExistingPlaylist(menuPos);
									break;
							}
						});
					});
				}
			});
			builderSingle.show();
		}
	}
}

