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
		final ImageView menu;
		final ImageView grip;

		VH(View row) {
			super(row);
			text = row.findViewById(R.id.menuRowText);
			menu = row.findViewById(R.id.menuRowButton);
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

	public PlaylistAdapter(Context context, List<String> items, boolean highlight,
			boolean showHandle, Listener listener) {
		this.context = context;
		this.all = items;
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
		if (raw == null) return "";
		int end = raw.lastIndexOf('*');
		if (end < 0) end = raw.length();
		int slash = raw.lastIndexOf('/');
		return raw.substring(slash + 1, end);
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
		Pattern p;
		try {
			String s = query.toLowerCase(Locale.ROOT);
			if (!s.endsWith("$") && !s.startsWith("^")) s = "^.*" + s + ".*$";
			p = Pattern.compile(s, Pattern.CASE_INSENSITIVE);
		} catch (java.util.regex.PatternSyntaxException e) {
			p = Pattern.compile("^.*" + Pattern.quote(query.toLowerCase(Locale.ROOT)) + ".*$",
					Pattern.CASE_INSENSITIVE);
		}
		for (int i = 0; i < all.size(); i++) {
			String name = displayName(all.get(i));
			if (p.matcher(name.toLowerCase(Locale.ROOT)).matches()) {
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
		if (from == to || from < 0 || to < 0 || from >= all.size() || to >= all.size()) return;
		all.add(to, all.remove(from));
		rebuild();
		notifyItemMoved(from, to);
	}

	@NonNull
	@Override
	public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
		View row = LayoutInflater.from(context).inflate(R.layout.row_menu, parent, false);
		return new VH(row);
	}

	@Override
	public void onBindViewHolder(@NonNull VH holder, int position) {
		holder.text.setText(displayName(shown.get(position)));
		holder.menu.setVisibility(highlight ? View.GONE : View.VISIBLE);
		holder.grip.setVisibility(showHandle ? View.VISIBLE : View.GONE);
		if (highlight) {
			int realPos = currentToReal(position);
			int normalBg = com.google.android.material.color.MaterialColors.getColor(
					holder.itemView, com.google.android.material.R.attr.colorSurface, android.graphics.Color.TRANSPARENT);
			int activeBg = com.google.android.material.color.MaterialColors.getColor(
					holder.itemView, com.google.android.material.R.attr.colorPrimaryContainer, 0xFF0B57D0);
			holder.itemView.setBackgroundColor(realPos == Globals.highlightMe ? activeBg : normalBg);
		}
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
				listener.onRowMenu(p);
				return true;
			}
		});
		holder.menu.setOnClickListener(new View.OnClickListener() {
			@Override
			public void onClick(View v) {
				int p = holder.getBindingAdapterPosition();
				if (p != RecyclerView.NO_POSITION) listener.onRowMenu(p);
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

