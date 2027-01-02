/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui;

import android.content.Context;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.StateListDrawable;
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
import com.xperia64.timidityae.util.MidiTitleLoader;
import com.xperia64.timidityae.util.MusicDocument;
import com.xperia64.timidityae.util.SafPathResolver;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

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
		final TextView midiTitle;
		final ImageView grip;

		VH(View row) {
			super(row);
			text = row.findViewById(R.id.menuRowText);
			midiTitle = row.findViewById(R.id.libMidiTitle);
			grip = row.findViewById(R.id.dragHandle);
		}
	}

	private final Context context;
	private final Listener listener;
	private final boolean currentQueue;
	private int playingIndex = -1;
	private boolean paused;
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

	public PlaylistAdapter(Context context, List<String> items, boolean currentQueue,
			boolean showHandle, Listener listener) {
		this.context = context;
		this.all = items != null ? items : new ArrayList<>();
		this.currentQueue = currentQueue;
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
		if (clean.startsWith("content://")) {
			int q = clean.indexOf('?');
			if (q >= 0) clean = clean.substring(0, q);
			int hash = clean.indexOf('#');
			if (hash >= 0) clean = clean.substring(0, hash);
			int doc = clean.lastIndexOf("/document/");
			String tail = doc >= 0 ? clean.substring(doc + "/document/".length()) : clean.substring(clean.lastIndexOf('/') + 1);
			String decoded = percentDecode(tail);
			int slash = decoded.lastIndexOf('/');
			if (slash >= 0) return decoded.substring(slash + 1);
			int colon = decoded.indexOf(':');
			return colon >= 0 && colon + 1 < decoded.length() ? decoded.substring(colon + 1) : decoded;
		}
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

	// Queue positions already reflect shuffle. Saved lists and history may have
	// a different order, so match full paths, never just titles.
	static int playbackIndex(List<String> rows, boolean currentQueue, String song, int position) {
		return playbackIndex(null, rows, currentQueue, song, position);
	}

	static int playbackIndex(Context context, List<String> rows, boolean currentQueue,
			String song, int position) {
		String cleanSong = normalizePlaylistPath(song);
		if (cleanSong.isEmpty() || rows == null || rows.isEmpty()) return -1;
		String songKey = playbackPathKey(context, cleanSong);
		if (position >= 0 && position < rows.size()
				&& (currentQueue || samePlaybackPath(context, cleanSong, songKey, rows.get(position)))) {
			return position;
		}
		for (int i = 0; i < rows.size(); i++) {
			if (samePlaybackPath(context, cleanSong, songKey, rows.get(i))) return i;
		}
		return -1;
	}

	private static String normalizePlaylistPath(String raw) {
		if (raw == null) return "";
		String clean = Globals.stripUuidSuffix(raw.trim());
		return clean == null ? "" : clean;
	}

	private static boolean samePlaybackPath(Context context, String cleanSong, String songKey, String row) {
		String cleanRow = normalizePlaylistPath(row);
		if (cleanRow.isEmpty()) return false;
		if (cleanSong.equals(cleanRow)) return true;
		String rowKey = playbackPathKey(context, cleanRow);
		return rowKey != null && rowKey.equals(songKey);
	}

	/**
	 * Canonical identity for the path spellings that reach a playlist row. A SAF
	 * song is staged below the app cache while the saved row keeps the original
	 * /sdcard path, so both need to resolve to the same document identity.
	 */
	public static String playbackPathKey(Context context, String raw) {
		String clean = normalizePlaylistPath(raw);
		if (clean.isEmpty()) return null;
		if (clean.startsWith("content://")) return contentUriKey(clean);
		String external = externalPathKey(clean);
		if (external != null) return external;
		if (context != null) {
			android.net.Uri source = MusicDocument.source(context, clean);
			if (source != null) {
				String sourceKey = contentUriKey(source.toString());
				if (sourceKey != null) return sourceKey;
			}
		}
		return "path:" + normalizeLocalPath(clean);
	}

	static String externalPathKey(String raw) {
		SafPathResolver.VolumePath vp = SafPathResolver.parseExternalPath(raw);
		if (vp == null) return null;
		return "ext:" + vp.volumeId.toLowerCase(Locale.ROOT) + ":" + vp.relativePath.toLowerCase(Locale.ROOT);
	}

	static String contentUriKey(String rawUri) {
		if (rawUri == null) return null;
		String s = rawUri.trim();
		int query = s.indexOf('?');
		if (query >= 0) s = s.substring(0, query);
		int fragment = s.indexOf('#');
		if (fragment >= 0) s = s.substring(0, fragment);
		if (!s.startsWith("content://")) return null;
		String rest = s.substring("content://".length());
		int slash = rest.indexOf('/');
		String authority = slash < 0 ? rest : rest.substring(0, slash);
		if (authority.isEmpty()) return null;
		String path = slash < 0 ? "" : rest.substring(slash);
		int document = path.lastIndexOf("/document/");
		if (document >= 0) {
			String documentId = percentDecode(path.substring(document + "/document/".length()));
			if ("com.android.externalstorage.documents".equals(authority)) {
				String external = externalDocIdKey(documentId);
				if (external != null) return external;
			}
			return "doc:" + authority + "|" + documentId;
		}
		return "uri:" + authority + normalizeLocalPath(path);
	}

	private static String externalDocIdKey(String documentId) {
		if (documentId == null) return null;
		int colon = documentId.indexOf(':');
		if (colon <= 0) return null;
		String volume = documentId.substring(0, colon).trim();
		if (volume.isEmpty()) return null;
		String relative = normalizeLocalPath("/" + documentId.substring(colon + 1).replace('\\', '/'));
		while (relative.startsWith("/")) relative = relative.substring(1);
		return "ext:" + volume.toLowerCase(Locale.ROOT) + ":" + relative.toLowerCase(Locale.ROOT);
	}

	private static String normalizeLocalPath(String raw) {
		if (raw == null) return "";
		String path = raw.replace('\\', '/');
		boolean absolute = path.startsWith("/");
		String[] parts = path.split("/", -1);
		ArrayList<String> kept = new ArrayList<>(parts.length);
		for (String part : parts) {
			if (part.isEmpty() || ".".equals(part)) continue;
			if ("..".equals(part)) {
				if (!kept.isEmpty() && !"..".equals(kept.get(kept.size() - 1))) {
					kept.remove(kept.size() - 1);
				} else if (!absolute) {
					kept.add(part);
				}
			} else {
				kept.add(part);
			}
		}
		StringBuilder out = new StringBuilder();
		if (absolute) out.append('/');
		for (int i = 0; i < kept.size(); i++) {
			if (i > 0) out.append('/');
			out.append(kept.get(i));
		}
		return out.length() == 0 && absolute ? "/" : out.toString();
	}

	private static String percentDecode(String value) {
		if (value == null || value.indexOf('%') < 0) return value == null ? "" : value;
		ByteArrayOutputStream out = new ByteArrayOutputStream(value.length());
		for (int i = 0; i < value.length(); ) {
			char c = value.charAt(i);
			if (c == '%' && i + 2 < value.length()) {
				int high = Character.digit(value.charAt(i + 1), 16);
				int low = Character.digit(value.charAt(i + 2), 16);
				if (high >= 0 && low >= 0) {
					out.write((high << 4) | low);
					i += 3;
					continue;
				}
			}
			int codePoint = value.codePointAt(i);
			byte[] encoded = new String(Character.toChars(codePoint)).getBytes(StandardCharsets.UTF_8);
			out.write(encoded, 0, encoded.length);
			i += Character.charCount(codePoint);
		}
		return new String(out.toByteArray(), StandardCharsets.UTF_8);
	}

	public void setPlayback(String song, int position, boolean paused) {
		int next = tracks ? playbackIndex(context, all, currentQueue, song, position) : -1;
		int old = playingIndex;
		if (old == next && this.paused == paused) return;
		playingIndex = next;
		this.paused = paused;
		if (old != next) refreshRow(old);
		refreshRow(next);
	}

	private void refreshRow(int index) {
		if (index < 0) return;
		int visible = isFiltering() ? realPositions.indexOf(index) : index;
		if (visible >= 0 && visible < shown.size()) notifyItemChanged(visible, Boolean.TRUE);
	}

	/** Moves one row; the caller's list is mutated in place. */
	public void moveItem(int from, int to) {
		if (isFiltering() || from == to || from < 0 || to < 0 || from >= all.size() || to >= all.size()) return;
		all.add(to, all.remove(from));
		if (playingIndex == from) playingIndex = to;
		else if (playingIndex > from && playingIndex <= to) playingIndex--;
		else if (playingIndex < from && playingIndex >= to) playingIndex++;
		rebuild();
		notifyItemMoved(from, to); notifyItemRangeChanged(Math.min(from, to), Math.abs(from - to) + 1, Boolean.TRUE);
	}

	@NonNull
	@Override
	public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
		View row = LayoutInflater.from(context).inflate(R.layout.library_row, parent, false);
		int activeBg = com.google.android.material.color.MaterialColors.getColor(
				row, com.google.android.material.R.attr.colorPrimaryContainer, 0xFF0B57D0);
		StateListDrawable background = new StateListDrawable();
		background.addState(new int[]{android.R.attr.state_activated}, new ColorDrawable(activeBg));
		background.addState(android.util.StateSet.WILD_CARD, new ColorDrawable(android.graphics.Color.TRANSPARENT));
		android.graphics.drawable.Drawable ripple = row.getBackground();
		row.setBackground(background);
		row.setForeground(ripple);
		return new VH(row);
	}

	@Override
	public void onBindViewHolder(@NonNull VH holder, int position) {
		String item = shown.get(position);
		String mainText = formatRowTitle(item, tracks);
		holder.text.setText(mainText);
		holder.text.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP,
				com.xperia64.timidityae.util.SettingsStorage.getListFontSizeSp(context));
		holder.grip.setVisibility(showHandle && !editing && !isFiltering() ? View.VISIBLE : View.GONE);
		int index=currentToReal(position);
		boolean active = tracks && index == playingIndex;
		int activeFg = com.google.android.material.color.MaterialColors.getColor(
				holder.itemView, com.google.android.material.R.attr.colorOnPrimaryContainer, 0xFFFFFFFF);
		int normalFg = com.google.android.material.color.MaterialColors.getColor(
				holder.itemView, com.google.android.material.R.attr.colorOnSurface, 0xFFFFFFFF);
		int subFg = com.google.android.material.color.MaterialColors.getColor(
				holder.itemView, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFFB0BEC5);
		int primaryFg = com.google.android.material.color.MaterialColors.getColor(
				holder.itemView, com.google.android.material.R.attr.colorPrimary, 0xFF00BFA5);
		holder.text.setTextColor(active ? activeFg : normalFg);
		android.widget.ImageView icon=holder.itemView.findViewById(R.id.libIcon);
		icon.setImageResource(active ? (paused ? R.drawable.ic_studio_pause : R.drawable.ic_studio_play)
				: tracks ? R.drawable.ic_nav_player : R.drawable.ic_nav_playlists);
		icon.setImageTintList(android.content.res.ColorStateList.valueOf(active ? activeFg : primaryFg));
		icon.setVisibility(editing ? View.GONE : View.VISIBLE);
		android.widget.CheckBox check=holder.itemView.findViewById(R.id.libCheck);
		check.setVisibility(editing ? View.VISIBLE : View.GONE);
		check.setChecked(selected.contains(index));
		TextView sub=holder.itemView.findViewById(R.id.libSub);
		sub.setVisibility(tracks ? View.VISIBLE : View.GONE);
		sub.setTextColor(active ? activeFg : subFg);
		String songPath = tracks ? stripLegacySuffix(item) : null;
		String folderName = tracks ? MusicDocument.folderName(context, songPath) : "";
		String folder = folderName.isEmpty() ? "" : "   ·   " + folderName;
		String state = active ? context.getString(paused ? R.string.plist_paused : R.string.plist_playing) : "";
		sub.setEllipsize(active ? android.text.TextUtils.TruncateAt.END : android.text.TextUtils.TruncateAt.START);
		String details = (active ? state + "   ·   " : "") + (index+1)+" / "+all.size()+folder;
		sub.setText(details);
		if (tracks) {
			MidiTitleLoader.bindRow(holder.midiTitle, context, songPath, mainText);
			holder.midiTitle.setTextColor(active ? activeFg : normalFg);
		} else {
			MidiTitleLoader.clear(holder.midiTitle);
		}
		View more=holder.itemView.findViewById(R.id.libMore);
		more.setVisibility(editing ? View.GONE : View.VISIBLE);
		more.setOnClickListener(v->{
			int p=holder.getBindingAdapterPosition();
			if(p!=RecyclerView.NO_POSITION) listener.onRowMenu(p);
		});
		holder.itemView.setActivated(active);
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
		holder.grip.setOnTouchListener((v, ev) -> {
			if (ev.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
				int p = holder.getBindingAdapterPosition();
				if (p != RecyclerView.NO_POSITION) {
					v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
					v.performClick();
					listener.onGripLongPress(holder);
					return true;
				}
			}
			return false;
		});
		holder.grip.setOnLongClickListener(null);
	}

	@Override
	public int getItemCount() {
		return shown.size();
	}
}

