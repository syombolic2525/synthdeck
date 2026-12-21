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
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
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
		SoundfontAdapter.Listener, DefaultLifecycleObserver {

	private ArrayList<String> sfList;
	private ArrayList<String> tmpList = new ArrayList<>();
	private final java.util.concurrent.atomic.AtomicBoolean addingBuiltIn = new java.util.concurrent.atomic.AtomicBoolean(false);
	private Context context;
	private Activity activity;
	private LifecycleOwner lifecycleOwner;
	private RecyclerView mList;
	private SoundfontAdapter sfAdapter;
	private ItemTouchHelper dragHelper;
	private SoundfontDialogListener mCallback;
	private AlertDialog dialog;
	private AlertDialog childDialog;
	private ProgressDialog scanDialog;

	public interface SoundfontDialogListener {
		void writeSoundfonts(ArrayList<String> l);
	}

	public void create(ArrayList<String> currList, SoundfontDialogListener sl, final Activity c,
					   final LayoutInflater f, final String path) {
		if (c == null || c.isFinishing() || c.isDestroyed() || f == null) return;
		sfList = new ArrayList<>(currList == null ? 0 : currList.size());
		if (currList != null) sfList.addAll(currList);
		context = c;
		activity = c;
		mCallback = sl;
		AlertDialog.Builder b = new AlertDialog.Builder(context);
		LinearLayout mLayout = (LinearLayout) f.inflate(R.layout.sf_list, null);
		mList = (RecyclerView) mLayout.findViewById(R.id.sfRecycler);
		sfEmptyView = mLayout.findViewById(R.id.sfEmptyText);
		sfOrderHint = mLayout.findViewById(R.id.sfOrderHint);
		mList.setLayoutManager(new LinearLayoutManager(context));
		final boolean isLand = context.getResources().getConfiguration().orientation
				== android.content.res.Configuration.ORIENTATION_LANDSCAPE;
		if (isLand && mList.getLayoutParams() != null) {
			android.util.DisplayMetrics dm = context.getResources().getDisplayMetrics();
			int h = Math.max(Math.round(140 * dm.density),
					Math.min(Math.round(220 * dm.density), Math.round(dm.heightPixels * 0.45f)));
			mList.getLayoutParams().height = h;
		}
		sfAdapter = new SoundfontAdapter(context, sfList, this);
		mList.setAdapter(sfAdapter);
		syncEmptyState();
		sfAdapter.registerAdapterDataObserver(new RecyclerView.AdapterDataObserver() {
			@Override public void onChanged() { syncEmptyState(); }
			@Override public void onItemRangeInserted(int positionStart, int itemCount) { syncEmptyState(); }
			@Override public void onItemRangeRemoved(int positionStart, int itemCount) { syncEmptyState(); }
		});
		dragHelper = new ItemTouchHelper(new DragCallback());
		dragHelper.attachToRecyclerView(mList);
		b.setView(mLayout);
		b.setCancelable(false);
		View title = f.inflate(R.layout.sf_manager_title, null);
		b.setCustomTitle(title);
		title.findViewById(R.id.openCfgStudio).setOnClickListener(v -> {
			if (c.isFinishing() || c.isDestroyed() || dialog == null || !dialog.isShowing()) return;
			if (c instanceof androidx.appcompat.app.AppCompatActivity) {
				v.setEnabled(false);
				v.postDelayed(() -> v.setEnabled(true), 500);
				new CfgStudioDialog((androidx.appcompat.app.AppCompatActivity)c,
						new ArrayList<>(sfList), this::addStudioResult).show();
			}
		});
		b.setPositiveButton(c.getResources().getString(R.string.done), new DialogInterface.OnClickListener() {
			@Override
			public void onClick(DialogInterface dialog, int which) {
				if (mCallback != null) mCallback.writeSoundfonts(new ArrayList<>(sfList));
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
		if (c instanceof LifecycleOwner) {
			lifecycleOwner = (LifecycleOwner) c;
			lifecycleOwner.getLifecycle().addObserver(this);
		}
		dialog.setOnDismissListener(d -> {
			dismissScanDialog();
			dismissChildDialog();
			if (lifecycleOwner != null) {
				lifecycleOwner.getLifecycle().removeObserver(this);
				lifecycleOwner = null;
			}
		});
		dialog.show();
		if (isLand && dialog.getWindow() != null) {
			android.util.DisplayMetrics dm = context.getResources().getDisplayMetrics();
			int targetW = Math.min(Math.round(dm.widthPixels * 0.88f), Math.round(600 * dm.density));
			dialog.getWindow().setLayout(targetW, android.view.WindowManager.LayoutParams.WRAP_CONTENT);
		}
		Button theButton = dialog.getButton(DialogInterface.BUTTON_NEUTRAL);
		theButton.setOnClickListener(new View.OnClickListener() {
			@Override
			public void onClick(View v) {
				showAddChooser();
			}
		});
	}

	@Override
	public void onDestroy(@NonNull LifecycleOwner owner) {
		dismissScanDialog();
		dismissChildDialog();
		if (dialog != null) {
			try {
				if (dialog.isShowing()) dialog.dismiss();
			} catch (Exception ignored) {
			}
		}
	}

	private void dismissChildDialog() {
		if (childDialog != null) {
			try {
				if (childDialog.isShowing()) childDialog.dismiss();
			} catch (Exception ignored) {
			}
			childDialog = null;
		}
	}

	private void showChildDialog(AlertDialog d) {
		dismissChildDialog();
		childDialog = d;
		d.setOnDismissListener(x -> {
			if (childDialog == d) childDialog = null;
		});
		d.show();
	}

	private void refreshList() {
		if (sfAdapter != null) sfAdapter.notifyDataSetChanged();
	}

	private void addStudioResult(String uri, boolean use) {
		if (dialog == null || !dialog.isShowing()) return;
		if (use) {
			ArrayList<String> updated = QuickSoundfontPickerDialog.buildSingleActiveList(sfList, uri);
			sfList.clear();
			sfList.addAll(updated);
		} else if (findEntryIndex(uri) < 0) {
			sfList.add("#" + uri);
		}
		refreshList();
		int index = findEntryIndex(uri);
		if (index >= 0 && mList != null) mList.scrollToPosition(index);
		Toast.makeText(context, R.string.cfg_studio_confirm, Toast.LENGTH_LONG).show();
	}

	private void showAddChooser() {
		if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
		final String[] items = new String[]{
				context.getString(R.string.sf_library),
				context.getString(R.string.sf_browse_files),
				context.getString(R.string.sf_factory_choice)
		};
		AlertDialog chooser = new AlertDialog.Builder(context)
				.setTitle(context.getString(R.string.addcon))
				.setItems(items, new DialogInterface.OnClickListener() {
					@Override
					public void onClick(DialogInterface d, int which) {
						if (which == 0) {
							pickFromLibrary();
						} else if (which == 1) {
							browseFiles();
						} else {
							addBuiltIn();
						}
					}
				})
				.setNegativeButton(android.R.string.cancel, null)
				.create();
		showChildDialog(chooser);
	}

	private void addBuiltIn() {
		String path = Globals.getDefaultSoundfontFile(context).getAbsolutePath();
		if (findEntryIndex(path) >= 0 || !addingBuiltIn.compareAndSet(false, true)) return;
		new Thread(() -> {
			boolean ok = false;
			try {
				ok = Globals.installDefaultSoundfont(context).isSuccess();
			} finally {
				addingBuiltIn.set(false);
			}
			final boolean installed = ok;
			activity.runOnUiThread(() -> {
				if (activity.isFinishing() || activity.isDestroyed() || dialog == null || !dialog.isShowing()) return;
				if (installed && findEntryIndex(path) < 0) {
					sfList.add(path);
					refreshList();
				} else if (!installed) {
					Toast.makeText(context, R.string.sett_resf_err, Toast.LENGTH_LONG).show();
				}
			});
		}, "add-built-in-soundfont").start();
	}

	private void addExternal(String path) {
		if (sfList.size() == 1 && Globals.getDefaultSoundfontFile(context).getAbsolutePath().equals(sfList.get(0))) {
			sfList.clear();
		}
		sfList.add(path);
	}

	private void browseFiles() {
		if (com.xperia64.timidityae.util.SafPathResolver.shouldUseSafMode()) {
			SoundfontVault.launchFilePicker(activity, uris -> {
				if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
				if (dialog == null || !dialog.isShowing()) return;
				final boolean isFluid = EngineManager.ID_FLUIDSYNTH.equals(EngineManager.active(context).id());
				boolean warnedSf3 = false;
				boolean warnedUnsupported = false;
				boolean warnedCfg = false;
				boolean addedAny = false;
				for (Uri uri : uris) {
					if (uri == null) continue;
					String name = SoundfontVault.displayName(context, uri);
					String lower = name == null ? "" : name.toLowerCase(Locale.US);
					if (lower.endsWith(".sfz") || lower.endsWith(".dls")) {
						warnedUnsupported = true;
						continue;
					}
					if (lower.endsWith(".sf3") && !isFluid) {
						warnedSf3 = true;
						continue;
					}
					if (!lower.endsWith(".sf2") && !lower.endsWith(".sf3") && !lower.endsWith(".cfg")) {
						warnedUnsupported = true;
						continue;
					}
					if (lower.endsWith(".cfg") && !SoundfontVault.hasLibrary(context)) {
						warnedCfg = true;
					}
					String uriStr = uri.toString();
					if (findEntryIndex(uriStr) < 0) {
						addExternal(uriStr);
						addedAny = true;
					}
				}
				if (warnedSf3) {
					Toast.makeText(context, R.string.sf_sf3_needs_fluidsynth, Toast.LENGTH_LONG).show();
				} else if (warnedUnsupported) {
					Toast.makeText(context, R.string.sf_unsupported_format, Toast.LENGTH_LONG).show();
				} else if (warnedCfg) {
					Toast.makeText(context, R.string.sf_cfg_folder_hint, Toast.LENGTH_LONG).show();
				}
				if (addedAny) {
					refreshList();
				}
			});
			return;
		}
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

	private void dismissScanDialog() {
		if (scanDialog != null) {
			try {
				if (scanDialog.isShowing()) scanDialog.dismiss();
			} catch (Exception ignored) {
			}
			scanDialog = null;
		}
	}

	private void showLibraryContents() {
		if (activity == null || activity.isFinishing() || activity.isDestroyed()
				|| dialog == null || !dialog.isShowing()) return;
		dismissScanDialog();
		final java.util.concurrent.atomic.AtomicBoolean scanCancelled = new java.util.concurrent.atomic.AtomicBoolean(false);
		final ProgressDialog pd = new ProgressDialog(context);
		pd.setTitle(context.getString(R.string.sf_library));
		pd.setMessage(context.getString(R.string.sf_scanning));
		pd.setCancelable(true);
		pd.setIndeterminate(true);
		pd.setOnCancelListener(d -> {
			scanCancelled.set(true);
			if (scanDialog == pd) scanDialog = null;
		});
		scanDialog = pd;
		pd.show();
		final Context appContext = context.getApplicationContext();
		new Thread(new Runnable() {
			@Override
			public void run() {
				List<SoundfontVault.Entry> scanned;
				try {
					scanned = SoundfontVault.listLibrary(appContext);
				} catch (RuntimeException e) {
					scanned = new ArrayList<>();
				}
				final List<SoundfontVault.Entry> entries = scanned;
				if (activity.isDestroyed()) return;
				activity.runOnUiThread(new Runnable() {
					@Override
					public void run() {
						if (scanDialog == pd) scanDialog = null;
						try {
							if (pd.isShowing()) pd.dismiss();
						} catch (Exception ignored) {
						}
						if (scanCancelled.get() || activity.isFinishing() || activity.isDestroyed()) return;
						if (dialog != null && !dialog.isShowing()) return;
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
		AlertDialog chooser = new AlertDialog.Builder(context)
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
								if (lower.endsWith(".sfz") || lower.endsWith(".dls")) {
									Toast.makeText(context, context.getString(R.string.sf_unsupported_format),
											Toast.LENGTH_LONG).show();
									continue;
								}
								if (lower.endsWith(".sf3") && !isFluid) {
									if (idx < 0) warnedSf3 = true;
									continue;
								}
								if (idx < 0) {
									addExternal(uri);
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
				.create();
		showChildDialog(chooser);
	}

	@Override
	public void setItem(final String path, int type) {
		if (path == null || activity == null || activity.isFinishing() || activity.isDestroyed()) {
			return;
		}
		String lower = path.toLowerCase(Locale.US);
		if (lower.endsWith(".sf3")
				&& !EngineManager.ID_FLUIDSYNTH.equals(EngineManager.active(context).id())) {
			// SF3 is an SF2 container with Ogg Vorbis samples. Only the
			// FluidSynth backend decodes it, so refuse it while TiMidity++ is
			// selected instead of adding an entry that can never load.
			Toast.makeText(context, context.getString(R.string.sf_sf3_needs_fluidsynth),
					Toast.LENGTH_LONG).show();
		} else if (lower.endsWith(".sfz") || lower.endsWith(".dls")) {
			// Neither bundled engine reads SFZ or DLS; say so instead of
			// adding an entry that can never load.
			Toast.makeText(context, context.getString(R.string.sf_unsupported_format),
					Toast.LENGTH_LONG).show();
		} else {
			if (tmpList == null) tmpList = new ArrayList<>();
			tmpList.add(path);
		}
	}

	@Override
	public void write() {
		if (tmpList == null) tmpList = new ArrayList<>();
		ArrayList<String> added = tmpList;
		tmpList = new ArrayList<>();
		for (String s : added) {
			if (s != null && findEntryIndex(s) < 0) addExternal(s);
		}
		refreshList();
	}

	@Override
	public void ignore() {
		tmpList = new ArrayList<>();
	}

	@Override
	public void onRowLongPress(final int position) {
		if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
		if (position < 0 || position >= sfList.size()) return;
		final String targetEntry = sfList.get(position);
		final String name = SoundfontVault.prettyName(context, targetEntry);
		AlertDialog confirm = new AlertDialog.Builder(context)
				.setIcon(R.mipmap.ic_launcher)
				.setTitle(R.string.sf_rem)
				.setMessage(context.getString(R.string.sf_com, name))
				.setPositiveButton(R.string.sf_rem2, new DialogInterface.OnClickListener() {
					@Override
					public void onClick(DialogInterface d, int which) {
						int idx = (position >= 0 && position < sfList.size() && java.util.Objects.equals(sfList.get(position), targetEntry))
								? position : sfList.indexOf(targetEntry);
						if (idx >= 0) {
							sfList.remove(idx);
							refreshList();
						}
					}
				})
				.setNegativeButton(android.R.string.cancel, null)
				.create();
		showChildDialog(confirm);
	}

	@Override
	public void onEnabledChanged(int position, boolean enabled) {
		setSFEnabled(position, enabled);
	}

	@Override
	public void onGripTouch(SoundfontAdapter.VH holder) {
		if (dragHelper != null) dragHelper.startDrag(holder);
	}

	private class DragCallback extends ItemTouchHelper.SimpleCallback {
		DragCallback() {
			super(ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0);
		}

		@Override
		public boolean isLongPressDragEnabled() {
			// Only the right-side grip starts a drag; long pressing the row opens the
			// Delete / Enable-Disable menu.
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
			if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && viewHolder != null) {
				viewHolder.itemView.setAlpha(0.92f);
				viewHolder.itemView.setScaleX(1.02f);
				viewHolder.itemView.setScaleY(1.02f);
			}
		}

		@Override
		public void clearView(@NonNull RecyclerView rv, @NonNull RecyclerView.ViewHolder viewHolder) {
			super.clearView(rv, viewHolder);
			viewHolder.itemView.setAlpha(1f);
			viewHolder.itemView.setScaleX(1f);
			viewHolder.itemView.setScaleY(1f);
		}
	}

	@Override
	public void onRemoveClicked(int position) {
		if (position < 0 || position >= sfList.size()) return;
		sfList.remove(position);
		if (sfAdapter != null) sfAdapter.notifyItemRemoved(position);
		syncEmptyState();
	}

	private View sfEmptyView;
	private View sfOrderHint;

	private void syncEmptyState() {
		boolean empty = sfList == null || sfList.isEmpty();
		if (sfEmptyView != null) sfEmptyView.setVisibility(empty ? View.VISIBLE : View.GONE);
		if (sfOrderHint != null) sfOrderHint.setVisibility(empty ? View.GONE : View.VISIBLE);
		if (mList != null) mList.setVisibility(empty ? View.GONE : View.VISIBLE);
	}

	private void setSFEnabled(int position, boolean enable) {
		if (position < 0 || position >= sfList.size()) return;
		String pos = sfList.get(position);
		if (pos == null) return;
		if (pos.startsWith("#") && enable) {
			sfList.set(position, pos.substring(1));
		} else if (!pos.startsWith("#") && !enable) {
			sfList.set(position, "#" + pos);
		}
	}
}

