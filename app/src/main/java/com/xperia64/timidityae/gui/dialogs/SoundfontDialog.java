/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui.dialogs;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.net.Uri;
import android.os.AsyncTask;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.gui.dialogs.FileBrowserDialog.FileBrowserDialogListener;
import com.xperia64.timidityae.synth.EngineManager;
import com.xperia64.timidityae.util.Globals;
import com.xperia64.timidityae.util.SoundfontVault;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * SoundFont manager.
 *
 * <p>External libraries are the normal way this app is used, so the dialog
 * offers the bookmarked library folder first and only falls back to the
 * legacy file browser for odd cases. Entries may be absolute paths or SAF
 * document URIs; {@link SoundfontVault} turns both into something the engine
 * can open.</p>
 *
 * <p>Fixes over the 3.0.5 dialog (audit G6): the sfArk "delete the archive?"
 * dialog is actually shown, {@code tmpList} can no longer be null, the
 * {@code .sfark.exe} extension is no longer hidden by the file filter, and
 * entries can be reordered/enabled without a crash.</p>
 */
public class SoundfontDialog implements FileBrowserDialogListener,
		SoundfontAdapter.Listener {

	private ArrayList<String> sfList;
	private ArrayList<String> tmpList = new ArrayList<>();
	private Context context;
	private Activity activity;
	private RecyclerView mList;
	private SoundfontAdapter sfAdapter;
	private ItemTouchHelper dragHelper;
	private SoundfontDialogListener mCallback;
	private AlertDialog dialog;

	public interface SoundfontDialogListener {
		void writeSoundfonts(ArrayList<String> l);
	}

	public void create(ArrayList<String> currList, SoundfontDialogListener sl, final Activity c,
					   final LayoutInflater f, final String path) {
		sfList = new ArrayList<>(currList == null ? 0 : currList.size());
		if (currList != null) sfList.addAll(currList);
		context = c;
		activity = c;
		mCallback = sl;
		AlertDialog.Builder b = new AlertDialog.Builder(context);
		LinearLayout mLayout = (LinearLayout) f.inflate(R.layout.sf_list, null);
		mList = (RecyclerView) mLayout.findViewById(R.id.sfRecycler);
		mList.setLayoutManager(new LinearLayoutManager(context));
		sfAdapter = new SoundfontAdapter(context, sfList, this);
		mList.setAdapter(sfAdapter);
		dragHelper = new ItemTouchHelper(new DragCallback());
		dragHelper.attachToRecyclerView(mList);
		b.setView(mLayout);
		b.setCancelable(false);
		b.setTitle(c.getResources().getString(R.string.sf_man));
		b.setPositiveButton(c.getResources().getString(R.string.done), new DialogInterface.OnClickListener() {
			@Override
			public void onClick(DialogInterface dialog, int which) {
				mCallback.writeSoundfonts(sfList);
			}
		});
		b.setNeutralButton(c.getResources().getString(R.string.addcon), new DialogInterface.OnClickListener() {
			@Override
			public void onClick(DialogInterface dialog, int which) {
			}
		});
		b.setNegativeButton(c.getResources().getString(android.R.string.cancel), new DialogInterface.OnClickListener() {
			@Override
			public void onClick(DialogInterface dialog, int which) {
				dialog.dismiss();
			}
		});
		dialog = b.create();
		dialog.show();
		Button theButton = dialog.getButton(DialogInterface.BUTTON_NEUTRAL);
		theButton.setOnClickListener(new View.OnClickListener() {
			@Override
			public void onClick(View v) {
				showAddChooser();
			}
		});
	}

	private void refreshList() {
		if (sfAdapter != null) sfAdapter.notifyDataSetChanged();
	}

	private void showAddChooser() {
		final String[] items = new String[]{
				context.getString(R.string.sf_library),
				context.getString(R.string.sf_browse_files)
		};
		new AlertDialog.Builder(context)
				.setTitle(context.getString(R.string.addcon))
				.setItems(items, new DialogInterface.OnClickListener() {
					@Override
					public void onClick(DialogInterface d, int which) {
						if (which == 0) {
							pickFromLibrary();
						} else {
							browseFiles();
						}
					}
				})
				.setNegativeButton(android.R.string.cancel, null)
				.show();
	}

	private void browseFiles() {
		tmpList = new ArrayList<>();
		String start = com.xperia64.timidityae.util.SettingsStorage.prefs(activity)
				.getString("defaultPath", android.os.Environment.getExternalStorageDirectory().getPath());
		new FileBrowserDialog().create(0, Globals.fontFiles, SoundfontDialog.this, activity,
				activity.getLayoutInflater(), false, start,
				activity.getResources().getString(R.string.fb_add));
	}

	private void pickFromLibrary() {
		if (!SoundfontVault.hasLibrary(context)) {
			SoundfontVault.launchLibraryPicker(activity, new Runnable() {
				@Override
				public void run() {
					showLibraryContents();
				}
			});
			return;
		}
		showLibraryContents();
	}

	private void showLibraryContents() {
		final ProgressDialog pd = new ProgressDialog(context);
		pd.setTitle(context.getString(R.string.sf_library));
		pd.setMessage(context.getString(R.string.sf_scanning));
		pd.setCancelable(true);
		pd.setIndeterminate(true);
		pd.show();
		final Context appContext = context.getApplicationContext();
		new Thread(new Runnable() {
			@Override
			public void run() {
				final List<SoundfontVault.Entry> entries = SoundfontVault.listLibrary(appContext);
				if (activity.isFinishing() || activity.isDestroyed()) return;
				activity.runOnUiThread(new Runnable() {
					@Override
					public void run() {
						if (activity.isFinishing() || activity.isDestroyed()) return;
						try {
							pd.dismiss();
						} catch (Exception ignored) {
						}
						if (entries.isEmpty()) {
							Toast.makeText(context, context.getString(R.string.sf_library_empty),
									Toast.LENGTH_LONG).show();
							return;
						}
						showEntryChooser(entries);
					}
				});
			}
		}, "sf-library-scan").start();
	}

	private static String stripComment(String entry) {
		if (entry == null) return "";
		return entry.startsWith("#") ? entry.substring(1) : entry;
	}

	private int findEntryIndex(String rawPathOrUri) {
		String target = stripComment(rawPathOrUri);
		for (int i = 0; i < sfList.size(); i++) {
			if (stripComment(sfList.get(i)).equals(target)) return i;
		}
		return -1;
	}

	private void showEntryChooser(final List<SoundfontVault.Entry> entries) {
		final String[] labels = new String[entries.size()];
		final boolean[] checked = new boolean[entries.size()];
		final boolean isFluid = EngineManager.ID_FLUIDSYNTH.equals(EngineManager.active(context).id());
		for (int i = 0; i < entries.size(); i++) {
			SoundfontVault.Entry e = entries.get(i);
			StringBuilder extra = new StringBuilder();
			if (e.size > 0) {
				if (e.size < 1024L * 1024L) {
					extra.append(context.getString(R.string.sf_entry_size_kb,
						Math.max(1, e.size / 1024L)));
				} else {
					extra.append(context.getString(R.string.sf_entry_size, e.size / (1024.0 * 1024.0)));
				}
			}
			if (e.presets > 0) {
				if (extra.length() > 0) extra.append(", ");
				boolean cfg = e.name.toLowerCase(Locale.US).endsWith(".cfg");
				int id = cfg ? R.plurals.sf_entry_banks : R.plurals.sf_entry_presets;
				extra.append(context.getResources().getQuantityString(id, e.presets, e.presets));
			}
			labels[i] = extra.length() == 0 ? e.relativePath
					: context.getString(R.string.sf_entry_details, e.relativePath, extra.toString());
			checked[i] = findEntryIndex(e.uri) >= 0;
		}
		new AlertDialog.Builder(context)
				.setTitle(context.getString(R.string.sf_library))
				.setMultiChoiceItems(labels, checked, new DialogInterface.OnMultiChoiceClickListener() {
					@Override
					public void onClick(DialogInterface d, int which, boolean isChecked) {
						checked[which] = isChecked;
					}
				})
				.setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
					@Override
					public void onClick(DialogInterface d, int which) {
						boolean warnedSf3 = false;
						for (int i = 0; i < entries.size(); i++) {
							SoundfontVault.Entry entry = entries.get(i);
							String uri = entry.uri;
							int idx = findEntryIndex(uri);
							if (checked[i]) {
								String lower = entry.name.toLowerCase(Locale.US);
								if (lower.endsWith(".sf3") && !isFluid) {
									warnedSf3 = true;
									continue;
								}
								if (idx < 0) {
									sfList.add(uri);
								}
							} else if (idx >= 0) {
								sfList.remove(idx);
							}
						}
						if (warnedSf3) {
							Toast.makeText(context, context.getString(R.string.sf_sf3_needs_fluidsynth),
									Toast.LENGTH_LONG).show();
						}
						refreshList();
					}
				})
				.setNegativeButton(android.R.string.cancel, null)
				.show();
	}

	@Override
	public void setItem(final String path, int type) {
		if (path == null) {
			ignore();
			return;
		}
		String lower = path.toLowerCase(Locale.US);
		if (lower.endsWith(".sfark") || lower.endsWith(".sfark.exe")) {
			extractSfArk(path);
		} else if (lower.endsWith(".sf3")
				&& !EngineManager.ID_FLUIDSYNTH.equals(EngineManager.active(context).id())) {
			// SF3 is an SF2 container with Ogg Vorbis samples. Only the
			// FluidSynth backend decodes it, so refuse it while TiMidity++ is
			// selected instead of adding an entry that can never load.
			Toast.makeText(context, context.getString(R.string.sf_sf3_needs_fluidsynth),
					Toast.LENGTH_LONG).show();
			ignore();
		} else if (lower.endsWith(".sfz") || lower.endsWith(".dls")) {
			// Neither bundled engine reads SFZ or DLS; say so instead of
			// adding an entry that can never load.
			Toast.makeText(context, context.getString(R.string.sf_unsupported_format),
					Toast.LENGTH_LONG).show();
			ignore();
		} else {
			if (tmpList == null) tmpList = new ArrayList<>();
			tmpList.add(path);
		}
	}

	private void extractSfArk(final String path) {
		int dot = path.lastIndexOf('.');
		final String target = (dot > 0 ? path.substring(0, dot) : path) + ".sf2";
		String name = path.substring(path.lastIndexOf('/') + 1);
		AlertDialog.Builder be = new AlertDialog.Builder(context);
		be.setCancelable(false);
		be.setTitle(context.getString(R.string.sf_extract_title));
		be.setMessage(context.getString(R.string.sf_extract_msg, name,
				target.substring(target.lastIndexOf('/') + 1)));
		be.setNegativeButton(context.getResources().getString(android.R.string.cancel),
				new DialogInterface.OnClickListener() {
					@Override
					public void onClick(DialogInterface dialog, int which) {
						ignore();
					}
				});
		be.setPositiveButton(context.getResources().getString(android.R.string.ok),
				new DialogInterface.OnClickListener() {
					@Override
					public void onClick(DialogInterface dialog, int which) {
						runSfArkTask(path, target);
					}
				});
		be.show();
	}

	private void runSfArkTask(final String path, final String target) {
		AsyncTask<Void, Void, Boolean> task = new AsyncTask<Void, Void, Boolean>() {
			ProgressDialog pd;

			@Override
			protected void onPreExecute() {
				pd = new ProgressDialog(context);
				pd.setTitle(context.getResources().getString(R.string.extract));
				pd.setMessage(context.getString(R.string.extract));
				pd.setCancelable(false);
				pd.setIndeterminate(true);
				pd.show();
			}

			@Override
			protected Boolean doInBackground(Void... arg0) {
				try {
					// Absolute destination: the old code passed a bare file
					// name, which the native decoder resolved against the
					// process working directory ("/") and silently failed.
					return JNIHandler.decompressSFArk(path, target) == 0
							&& new File(target).exists();
				} catch (Throwable t) {
					return false;
				}
			}

			@Override
			protected void onPostExecute(Boolean ok) {
				if (pd != null && pd.isShowing()) {
					try {
						pd.dismiss();
					} catch (Exception ignored) {
					}
				}
				if (ok != null && ok) {
					if (tmpList == null) tmpList = new ArrayList<>();
					tmpList.add(target);
					askDeleteArchive(path);
				} else {
					Toast.makeText(context, context.getString(R.string.sf_extract_error), Toast.LENGTH_SHORT).show();
					ignore();
				}
			}
		};
		task.execute((Void[]) null);
	}

	private void askDeleteArchive(final String path) {
		AlertDialog.Builder bee = new AlertDialog.Builder(context);
		bee.setCancelable(false);
		bee.setTitle(context.getString(R.string.sf_delete_archive_title));
		bee.setMessage(context.getString(R.string.sf_delete_archive_msg, path.substring(path.lastIndexOf('/') + 1)));
		bee.setNegativeButton(context.getResources().getString(android.R.string.cancel), null);
		bee.setPositiveButton(context.getResources().getString(android.R.string.ok),
				new DialogInterface.OnClickListener() {
					@Override
					public void onClick(DialogInterface dialog, int which) {
						try {
							new File(path).delete();
						} catch (Exception ignored) {
						}
					}
				});
		// The 3.0.5 code built this dialog and never showed it (audit G6).
		bee.show();
	}

	@Override
	public void write() {
		if (tmpList == null) tmpList = new ArrayList<>();
		ArrayList<String> added = tmpList;
		tmpList = new ArrayList<>();
		for (String s : added) {
			if (s != null && findEntryIndex(s) < 0) sfList.add(s);
		}
		refreshList();
	}

	@Override
	public void ignore() {
		tmpList = new ArrayList<>();
	}

	@Override
	public void onRowLongPress(final int position) {
		if (position < 0 || position >= sfList.size()) return;
		final String[] options = new String[]{
				context.getString(R.string.sf_rem2),
				context.getString(R.string.sf_move_up),
				context.getString(R.string.sf_move_down),
				context.getString(R.string.sf_toggle)
		};
		new AlertDialog.Builder(context)
				.setIcon(R.drawable.ic_launcher)
				.setTitle(SoundfontVault.prettyName(context, sfList.get(position)))
				.setItems(options, new DialogInterface.OnClickListener() {
					@Override
					public void onClick(DialogInterface d, int which) {
						switch (which) {
							case 0:
								sfList.remove(position);
								break;
							case 1:
								if (position > 0) {
									String item = sfList.remove(position);
									sfList.add(position - 1, item);
								}
								break;
							case 2:
								if (position < sfList.size() - 1) {
									String item = sfList.remove(position);
									sfList.add(position + 1, item);
								}
								break;
							case 3:
								String cur = sfList.get(position);
								sfList.set(position, cur.startsWith("#") ? cur.substring(1) : "#" + cur);
								break;
						}
						refreshList();
					}
				})
				.setNegativeButton(android.R.string.cancel, null)
				.show();
	}

	@Override
	public void onEnabledChanged(int position, boolean enabled) {
		setSFEnabled(position, enabled);
	}

	@Override
	public void onGripLongPress(SoundfontAdapter.VH holder) {
		if (dragHelper != null) dragHelper.startDrag(holder);
	}

	private class DragCallback extends ItemTouchHelper.SimpleCallback {
		DragCallback() {
			super(ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0);
		}

		@Override
		public boolean isLongPressDragEnabled() {
			// Only the grip starts a drag; a long press on the row must still
			// open the entry menu.
			return false;
		}

		@Override
		public boolean isItemViewSwipeEnabled() {
			return false;
		}

		@Override
		public boolean onMove(@NonNull RecyclerView rv, @NonNull RecyclerView.ViewHolder viewHolder,
				@NonNull RecyclerView.ViewHolder target) {
			if (sfAdapter == null) return false;
			int from = viewHolder.getBindingAdapterPosition();
			int to = target.getBindingAdapterPosition();
			if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false;
			sfAdapter.moveItem(from, to);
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
		}
	}

	private void setSFEnabled(int position, boolean enable) {
		if (position < 0 || position >= sfList.size()) return;
		String pos = sfList.get(position);
		if (pos.startsWith("#") && enable) {
			sfList.set(position, pos.substring(1));
		} else if (!pos.startsWith("#") && !enable) {
			sfList.set(position, "#" + pos);
		}
	}
}

