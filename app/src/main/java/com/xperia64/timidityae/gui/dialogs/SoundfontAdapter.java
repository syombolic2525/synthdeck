/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui.dialogs;

import android.annotation.SuppressLint;
import android.content.Context;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.materialswitch.MaterialSwitch;

import com.xperia64.timidityae.R;
import com.xperia64.timidityae.util.SoundfontVault;

import java.util.List;

/**
 * RecyclerView row adapter for the SoundFont manager. The switch toggles an
 * entry, a long press on the row opens the entry menu and a long press on the
 * grip starts a drag - the same split the playlist uses.
 */
class SoundfontAdapter extends RecyclerView.Adapter<SoundfontAdapter.VH> {

	interface Listener {
		void onRowLongPress(int position);

		void onEnabledChanged(int position, boolean enabled);

		void onGripTouch(VH holder);

		void onRemoveClicked(int position);
	}

	static class VH extends RecyclerView.ViewHolder {
		final TextView name;
		final MaterialSwitch toggle;
		final ImageView grip;
		final View removeBtn;

		VH(View row) {
			super(row);
			name = row.findViewById(R.id.checkText);
			toggle = row.findViewById(R.id.sfSwitch);
			grip = row.findViewById(R.id.sfDragHandle);
			removeBtn = row.findViewById(R.id.sfRemoveBtn);
		}
	}

	private final Context context;
	private final List<String> items;
	private final Listener listener;

	SoundfontAdapter(Context context, List<String> items, Listener listener) {
		this.context = context;
		this.items = items;
		this.listener = listener;
	}

	@NonNull
	@Override
	public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
		return new VH(LayoutInflater.from(context).inflate(R.layout.row_check, parent, false));
	}

	@SuppressLint("ClickableViewAccessibility")
	@Override
	public void onBindViewHolder(@NonNull final VH holder, int position) {
		String item = items.get(position);
		// Entries may be SAF document URIs, so ask the vault for a friendly
		// display name instead of cutting at the last path separator.
		holder.name.setText(item == null ? "" : SoundfontVault.prettyName(context, item));
		holder.name.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP,
				com.xperia64.timidityae.util.SettingsStorage.getListFontSizeSp(context));
		holder.toggle.setOnCheckedChangeListener(null);
		holder.toggle.setChecked(item != null && !item.startsWith("#"));
		holder.toggle.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
			@Override
			public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
				int p = holder.getBindingAdapterPosition();
				if (p != RecyclerView.NO_POSITION) listener.onEnabledChanged(p, isChecked);
			}
		});
		holder.itemView.setOnLongClickListener(new View.OnLongClickListener() {
			@Override
			public boolean onLongClick(View v) {
				int p = holder.getBindingAdapterPosition();
				if (p == RecyclerView.NO_POSITION) return false;
				listener.onRowLongPress(p);
				return true;
			}
		});
		if (holder.removeBtn != null) {
			holder.removeBtn.setOnClickListener(v -> {
				int p = holder.getBindingAdapterPosition();
				if (p != RecyclerView.NO_POSITION) {
					v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
					listener.onRemoveClicked(p);
				}
			});
		}
		holder.grip.setOnTouchListener((v, ev) -> {
			if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
				int p = holder.getBindingAdapterPosition();
				if (p != RecyclerView.NO_POSITION) {
					v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
					listener.onGripTouch(holder);
					return true;
				}
			}
			return false;
		});
		holder.grip.setOnLongClickListener(null);
	}

	/** Moves one entry; the caller's list is mutated in place. */
	void moveItem(int from, int to) {
		if (from == to || from < 0 || to < 0 || from >= items.size() || to >= items.size()) return;
		items.add(to, items.remove(from));
		notifyItemMoved(from, to);
	}

	@Override
	public int getItemCount() {
		return items.size();
	}
}

