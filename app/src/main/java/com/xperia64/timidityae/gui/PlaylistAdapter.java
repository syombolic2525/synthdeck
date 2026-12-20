/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui;

import android.content.Context;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.xperia64.timidityae.R;
import com.xperia64.timidityae.util.Globals;
import com.xperia64.timidityae.util.MusicDocument;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * RecyclerView replacement for the 3.0.5 DynamicListView row adapter. It keeps
 * the row menu, the reorder grip and the search filter semantics, but the drag
 * itself is owned by ItemTouchHelper in PlaylistFragment.
 */
public class PlaylistAdapter extends RecyclerView.Adapter<PlaylistAdapter.VH> {

	public interface Listener {
		void onRowClick(int position);

		void onRowMenu(int position);

		void onGripLongPress(VH holder);
	}

	public static class VH extends RecyclerView.ViewHolder {
		final TextView text;
		final ImageView grip;

		VH(View row) {
			super(row);
			text = row.findViewById(R.id.menuRowText);
			grip = row.findViewById(R.id.dragHandle);
		}
	}

	private final Context context;
	private final Listener listener;
	private final boolean highlight;
	private final boolean showHandle;
	/**
	 * Canonical, unfiltered order. Deliberately the caller's own list: playlist
	 * reordering writes the .tpl out of the very same ArrayLists.
	 */
	private final List<String> all;
	private final List<String> shown = new ArrayList<>();
	private final List<Integer> realPositions = new ArrayList<>();
	private String query = "";
    public boolean tracks;
    public boolean editing;
    public final java.util.Set<Integer> selected = new java.util.TreeSet<>();

	public PlaylistAdapter(Context context, List<String> items, boolean highlight,
			boolean showHandle, Listener listener) {
		this.context = context;
		this.all = items != null ? items : new ArrayList<>();
		this.highlight = highlight;
		this.showHandle = showHandle;
		this.listener = listener;
		rebuild();
	}

	/**
	 * Row label: 3.0.5 appended a "*%08x" marker to every playlist entry so a
	 * stable id survived duplicate paths; hide it here as the old adapter did.
	 */
	public static String displayName(String raw) {
		String clean = stripLegacySuffix(raw);
		int slash = clean.lastIndexOf('/');
		return clean.substring(slash + 1);
	}

	static String formatRowTitle(String item, boolean tracks) {
		if (item == null) return "";
		return tracks ? displayName(item) : item;
	}

	private static String stripLegacySuffix(String raw) {
		if (raw == null) return "";
		int slash = raw.lastIndexOf('/');
		int start = slash + 1;
		int star = raw.lastIndexOf('*');
		if (star > start && star + 9 == raw.length()) {
			boolean hex = true;
			for (int i = star + 1; i < raw.length(); i++) {
				char c = raw.charAt(i);
				if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))) {
					hex = false;
					break;
				}
			}
			if (hex) return raw.substring(0, star);
		}
		return raw;
	}

	private void rebuild() {
		shown.clear();
		realPositions.clear();
		if (query.isEmpty()) {
			for (int i = 0; i < all.size(); i++) {
				shown.add(all.get(i));
				realPositions.add(i);
			}
			return;
		}
		String needle = query.toLowerCase(Locale.ROOT);
		for (int i = 0; i < all.size(); i++) {
			String name = displayName(all.get(i));
			if (name.toLowerCase(Locale.ROOT).contains(needle)) {
				shown.add(all.get(i));
				realPositions.add(i);
			}
		}
	}

	public void filter(CharSequence cs) {
		query = cs == null ? "" : cs.toString();
		rebuild();
		notifyDataSetChanged();
	}

	public boolean isFiltering() {
		return !query.isEmpty();
	}

	public int currentToReal(int position) {
		if (position >= 0 && position < realPositions.size()) return realPositions.get(position);
		return position;
	}

	/** Moves one row; the caller's list is mutated in place. */
	public void moveItem(int from, int to) {
		if (isFiltering() || from == to || from < 0 || to < 0 || from >= all.size() || to >= all.size()) return;
		all.add(to, all.remove(from));
		rebuild();
		notifyItemMoved(from, to); notifyItemRangeChanged(Math.min(from, to), Math.abs(from - to) + 1, Boolean.TRUE);
	}

	@NonNull
	@Override
	public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
		View row = LayoutInflater.from(context).inflate(R.layout.library_row, parent, false);
		return new VH(row);
	}

	@Override
	public void onBindViewHolder(@NonNull VH holder, int position) {
		String item = shown.get(position);
		holder.text.setText(formatRowTitle(item, tracks));
		holder.text.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP,
				com.xperia64.timidityae.util.SettingsStorage.getListFontSizeSp(context));
		holder.grip.setVisibility(showHandle && !editing && !isFiltering() ? View.VISIBLE : View.GONE);
		int index=currentToReal(position);
		android.widget.ImageView icon=holder.itemView.findViewById(R.id.libIcon);
		icon.setImageResource(tracks ? R.drawable.ic_nav_player : R.drawable.ic_nav_playlists);
		icon.setVisibility(editing ? View.GONE : View.VISIBLE);
		android.widget.CheckBox check=holder.itemView.findViewById(R.id.libCheck);
		check.setVisibility(editing ? View.VISIBLE : View.GONE);
		check.setChecked(selected.contains(index));
		TextView sub=holder.itemView.findViewById(R.id.libSub);
		sub.setVisibility(tracks ? View.VISIBLE : View.GONE);
		String folderName = tracks ? MusicDocument.folderName(context, stripLegacySuffix(item)) : "";
		String folder = folderName.isEmpty() ? "" : "   ·   " + folderName;
		sub.setText((index+1)+" / "+all.size()+folder);
		View more=holder.itemView.findViewById(R.id.libMore);
		more.setVisibility(editing ? View.GONE : View.VISIBLE);
		more.setOnClickListener(v->{
			int p=holder.getBindingAdapterPosition();
			if(p!=RecyclerView.NO_POSITION) listener.onRowMenu(p);
		});
		if (highlight) {
			int realPos = currentToReal(position);
			if (realPos == Globals.highlightMe) {
				int activeBg = com.google.android.material.color.MaterialColors.getColor(
						holder.itemView, com.google.android.material.R.attr.colorPrimaryContainer, 0xFF0B57D0);
				holder.itemView.setBackgroundColor(activeBg);
			} else {
				android.util.TypedValue out = new android.util.TypedValue();
				if (context.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, out, true)) {
					holder.itemView.setBackgroundResource(out.resourceId);
				} else {
					holder.itemView.setBackgroundColor(android.graphics.Color.TRANSPARENT);
				}
			}
		}
		holder.itemView.setClickable(true);
		holder.itemView.setLongClickable(true);
		holder.itemView.setOnClickListener(new View.OnClickListener() {
			@Override
			public void onClick(View v) {
				int p = holder.getBindingAdapterPosition();
				if (p != RecyclerView.NO_POSITION) listener.onRowClick(p);
			}
		});
		holder.itemView.setOnLongClickListener(new View.OnLongClickListener() {
			@Override
			public boolean onLongClick(View v) {
				int p = holder.getBindingAdapterPosition();
				if (p == RecyclerView.NO_POSITION) return false;
				v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
				listener.onRowMenu(p);
				return true;
			}
		});
		holder.grip.setOnLongClickListener(new View.OnLongClickListener() {
			@Override
			public boolean onLongClick(View v) {
				int p = holder.getBindingAdapterPosition();
				if (p == RecyclerView.NO_POSITION) return false;
				v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
				listener.onGripLongPress(holder);
				return true;
			}
		});
	}

	@Override
	public int getItemCount() {
		return shown.size();
	}
}

