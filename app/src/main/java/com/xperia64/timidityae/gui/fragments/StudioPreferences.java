package com.xperia64.timidityae.gui.fragments;

import android.annotation.SuppressLint;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.appcompat.content.res.AppCompatResources;
import androidx.core.graphics.drawable.DrawableCompat;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceGroup;
import androidx.preference.PreferenceGroupAdapter;
import androidx.preference.PreferenceScreen;
import androidx.preference.PreferenceViewHolder;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.color.MaterialColors;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.SettingsActivity;

public abstract class StudioPreferences extends PreferenceFragmentCompat {
    private String pendingKey;

    @SuppressLint("RestrictedApi")
    @Override
    @NonNull
    protected RecyclerView.Adapter onCreateAdapter(@NonNull PreferenceScreen preferenceScreen) {
        return new PreferenceGroupAdapter(preferenceScreen) {
            @Override
            public void onBindViewHolder(@NonNull PreferenceViewHolder holder, int position) {
                super.onBindViewHolder(holder, position);
                applyStudioRowStyle(holder, position, this);
            }
        };
    }

    @SuppressLint("RestrictedApi")
    private void applyStudioRowStyle(PreferenceViewHolder holder, int position, PreferenceGroupAdapter adapter) {
        Preference item = adapter.getItem(position);
        View row = holder.itemView;
        float dp = row.getResources().getDisplayMetrics().density;
        holder.setDividerAllowedAbove(false);
        holder.setDividerAllowedBelow(false);

        ViewGroup.LayoutParams rawLp = row.getLayoutParams();
        ViewGroup.MarginLayoutParams lp = rawLp instanceof ViewGroup.MarginLayoutParams
                ? (ViewGroup.MarginLayoutParams) rawLp
                : new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);

        if (item instanceof PreferenceCategory) {
            row.setBackground(null);
            lp.setMargins(0, 0, 0, 0);
            row.setLayoutParams(lp);
            int padH = Math.round(20 * dp);
            int padTop = Math.round((position == 0 ? 12 : 20) * dp);
            int padBot = Math.round(6 * dp);
            row.setPaddingRelative(padH, padTop, padH, padBot);
            View titleView = holder.findViewById(android.R.id.title);
            if (titleView instanceof TextView) {
                TextView tv = (TextView) titleView;
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                tv.setLetterSpacing(0.03f);
                tv.setTextColor(MaterialColors.getColor(tv, com.google.android.material.R.attr.colorPrimary, tv.getCurrentTextColor()));
            }
            return;
        }

        boolean prevIsPref = position > 0 && !(adapter.getItem(position - 1) instanceof PreferenceCategory);
        boolean nextIsPref = position + 1 < adapter.getItemCount()
                && !(adapter.getItem(position + 1) instanceof PreferenceCategory);

        float outer = 16f * dp;
        float inner = 4f * dp;
        float topR = prevIsPref ? inner : outer;
        float botR = nextIsPref ? inner : outer;
        float[] radii = {topR, topR, topR, topR, botR, botR, botR, botR};

        int cardBg = MaterialColors.getColor(row, com.google.android.material.R.attr.colorSurfaceContainerLow, 0xFF141C27);
        int outline = MaterialColors.getColor(row, com.google.android.material.R.attr.colorOutlineVariant, 0x228899AA);
        int subtleStroke = (outline & 0x00FFFFFF) | 0x38000000;
        int rippleColor = MaterialColors.getColor(row, android.R.attr.colorControlHighlight, 0x22808080);

        GradientDrawable content = new GradientDrawable();
        content.setShape(GradientDrawable.RECTANGLE);
        content.setColor(cardBg);
        content.setStroke(Math.max(1, Math.round(0.75f * dp)), subtleStroke);
        content.setCornerRadii(radii);

        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.RECTANGLE);
        mask.setColor(0xFFFFFFFF);
        mask.setCornerRadii(radii);

        row.setBackground(new RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask));

        int marginH = Math.round(12 * dp);
        int marginTop = prevIsPref ? Math.round(2 * dp) : 0;
        int marginBot = nextIsPref ? 0 : Math.round(4 * dp);
        lp.setMargins(marginH, marginTop, marginH, marginBot);
        row.setLayoutParams(lp);

        int padH = Math.round(16 * dp);
        int padV = Math.round(11 * dp);
        row.setPaddingRelative(padH, padV, padH, padV);
    }

    @Override
    public void onViewCreated(@NonNull View view, Bundle state) {
        super.onViewCreated(view, state);
        setDivider(null);
        float dp = getResources().getDisplayMetrics().density;
        int iconTint = MaterialColors.getColor(view, com.google.android.material.R.attr.colorOnSurfaceVariant,
                MaterialColors.getColor(view, com.google.android.material.R.attr.colorOnSurface, 0xFF9FB2C2));
        PreferenceGroup screen = getPreferenceScreen();
        for (int i = 0; i < screen.getPreferenceCount(); i++) {
            Preference child = screen.getPreference(i);
            if (!(child instanceof PreferenceCategory)) continue;
            PreferenceCategory group = (PreferenceCategory) child;
            group.setIconSpaceReserved(false);
            for (int k = 0; k < group.getPreferenceCount(); k++) {
                Preference p = group.getPreference(k);
                p.setIconSpaceReserved(false);
                if ("tplusKey".equals(p.getKey())) p.setIcon(tintedIcon(R.drawable.ic_studio_soundfont, iconTint));
                if ("effectsKey".equals(p.getKey())) p.setIcon(tintedIcon(R.drawable.ic_studio_tune, iconTint));
                if ("dsKey".equals(p.getKey())) p.setIcon(tintedIcon(R.drawable.ic_studio_palette, iconTint));
                if ("playbackKey".equals(p.getKey())) p.setIcon(tintedIcon(R.drawable.ic_nav_player, iconTint));
            }
        }
        RecyclerView rv = getListView();
        rv.setClipToPadding(false);
        rv.setPadding(0, Math.round(4 * dp), 0, Math.round(24 * dp));
        rv.setItemAnimator(null);
        rv.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                if (isResumed()) markSection();
            }
        });
    }

    private Drawable tintedIcon(int resId, int tint) {
        Drawable d = AppCompatResources.getDrawable(requireContext(), resId);
        if (d == null) return null;
        Drawable wrapped = DrawableCompat.wrap(d.mutate());
        DrawableCompat.setTint(wrapped, tint);
        return wrapped;
    }

    @Override
    public void onResume() {
        super.onResume();
        if (!(getActivity() instanceof SettingsActivity)) return;
        SettingsActivity host = (SettingsActivity) getActivity();
        int title;
        if (this instanceof RootPrefsFragment) title = R.string.action_settings;
        else if (this instanceof DisplayPrefsFragment) title = R.string.settings_appearance;
        else if (this instanceof EffectsPrefsFragment) title = R.string.settings_effects;
        else if (this instanceof PlaybackPrefsFragment) title = R.string.settings_playback;
        else title = R.string.settings_audio;
        if (host.getSupportActionBar() != null) host.getSupportActionBar().setTitle(title);

        HorizontalScrollView scroll = host.findViewById(R.id.sectionScroll);
        LinearLayout bar = host.findViewById(R.id.sections);
        if (bar != null) bar.removeAllViews();
        PreferenceGroup screen = getPreferenceScreen();
        boolean showSectionBar = bar != null && !(this instanceof RootPrefsFragment) && screen != null && screen.getPreferenceCount() >= 2;
        if (scroll != null) {
            scroll.setVisibility(showSectionBar ? View.VISIBLE : View.GONE);
        }
        if (showSectionBar) {
            int dp = Math.round(getResources().getDisplayMetrics().density * 4);
            for (int i = 0; i < screen.getPreferenceCount(); i++) {
                Preference section = screen.getPreference(i);
                TextView chip = new TextView(host);
                chip.setText(section.getTitle());
                chip.setTextSize(13);
                chip.setGravity(android.view.Gravity.CENTER);
                chip.setBackgroundResource(R.drawable.bg_studio_chip);
                chip.setPaddingRelative(3 * dp, 0, 3 * dp, 0);
                chip.setTag(section);
                chip.setFocusable(true);
                chip.setOnClickListener(v -> jump(section));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, 9 * dp);
                lp.setMargins(0, 2 * dp, 2 * dp, 2 * dp);
                bar.addView(chip, lp);
            }
        }
        getListView().post(() -> {
            if (!isResumed() || getView() == null) return;
            if (showSectionBar) markSection();
            if (pendingKey != null) {
                String key = pendingKey;
                pendingKey = null;
                focusSetting(key);
            }
        });
    }

    private int position(Preference p) {
        if (!isAdded() || getView() == null || getListView() == null) return -1;
        RecyclerView.Adapter<?> a = getListView().getAdapter();
        if (a instanceof PreferenceGroup.PreferencePositionCallback)
            return ((PreferenceGroup.PreferencePositionCallback) a).getPreferenceAdapterPosition(p);
        return -1;
    }

    private void jump(Preference p) {
        if (!isAdded() || getView() == null || getListView() == null) return;
        int index = position(p);
        if (index < 0) return;
        RecyclerView rv = getListView();
        rv.stopScroll();
        RecyclerView.LayoutManager lm = rv.getLayoutManager();
        if (lm instanceof LinearLayoutManager) ((LinearLayoutManager) lm).scrollToPositionWithOffset(index, 0);
    }

    void focusSetting(String key) {
        if (!isResumed() || getView() == null) { pendingKey = key; return; }
        Preference p = findPreference(key);
        if (p == null || !p.isVisible() || position(p) < 0) {
            android.widget.Toast.makeText(requireContext(), R.string.settings_unavailable, android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        jump(p);
        RecyclerView rv = getListView();
        rv.postDelayed(() -> {
            if (!isResumed() || getView() == null || rv != getListView()) return;
            RecyclerView.ViewHolder holder = rv.findViewHolderForAdapterPosition(position(p));
            if (holder != null) {
                View row = holder.itemView;
                row.setPressed(true);
                row.postDelayed(() -> row.setPressed(false), 550);
                row.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED);
            }
        }, 100);
    }

    private void markSection() {
        if (!isAdded() || getView() == null) return;
        RecyclerView rv = getListView();
        if (rv == null || !(rv.getLayoutManager() instanceof LinearLayoutManager)) return;
        LinearLayout bar = requireActivity().findViewById(R.id.sections);
        if (bar == null || bar.getChildCount() == 0) return;
        int first = ((LinearLayoutManager) rv.getLayoutManager()).findFirstVisibleItemPosition();
        int active = 0;
        for (int i = 0; i < bar.getChildCount(); i++) {
            int pos = position((Preference) bar.getChildAt(i).getTag());
            if (pos >= 0 && pos <= first) active = i;
        }
        if (!rv.canScrollVertically(1) && rv.canScrollVertically(-1)) active = bar.getChildCount() - 1;
        for (int i = 0; i < bar.getChildCount(); i++) {
            TextView chip = (TextView) bar.getChildAt(i);
            boolean selected = i == active;
            if (chip.isSelected() == selected && chip.getTag(R.id.sections) != null) continue;
            chip.setTag(R.id.sections, Boolean.TRUE);
            chip.setSelected(selected);
            chip.setTextColor(MaterialColors.getColor(chip,
                    selected ? com.google.android.material.R.attr.colorOnPrimaryContainer
                            : com.google.android.material.R.attr.colorOnSurfaceVariant));
            if (selected) {
                HorizontalScrollView scroll = requireActivity().findViewById(R.id.sectionScroll);
                if (scroll != null) {
                    scroll.smoothScrollTo(chip.getLeft() - (scroll.getWidth() - chip.getWidth()) / 2, 0);
                }
            }
        }
    }
}
