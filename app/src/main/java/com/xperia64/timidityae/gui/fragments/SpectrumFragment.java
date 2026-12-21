/*******************************************************************************
 * Copyright (C) 2026 TiMidity AE Reborn contributors
 * <p>
 * This program and the accompanying materials are made available under the
 * terms of the GNU Public License v2.0 which accompanies this distribution,
 * and is available at http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.gui.fragments;

import android.content.Context;
import android.os.Bundle;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.xperia64.timidityae.R;
import com.xperia64.timidityae.gui.SpectrumView;
import com.xperia64.timidityae.util.SettingsStorage;

public class SpectrumFragment extends AudioAnalysisFragment {

    private static final String[] PANELS = {"both", "bars", "water"};
    private static final String[] SCHEMES = {"studio", "fire", "neon", "emerald", "amber", "mono"};

    private TextView panelBtn;
    private TextView schemeBtn;

    public SpectrumFragment() {
        super(R.layout.spectrum_fragment, R.id.spectrumView);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        panelBtn = view.findViewById(R.id.fftPanelBtn);
        schemeBtn = view.findViewById(R.id.fftSchemeBtn);
        if (panelBtn != null) {
            panelBtn.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                cyclePanel();
            });
        }
        if (schemeBtn != null) {
            schemeBtn.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                cycleScheme();
            });
        }
        syncChips();
    }

    @Override
    public void onResume() {
        super.onResume();
        syncChips();
    }

    @Override
    public void onDestroyView() {
        panelBtn = null;
        schemeBtn = null;
        super.onDestroyView();
    }

    private void cyclePanel() {
        Context ctx = getContext();
        if (ctx == null) return;
        String current = SettingsStorage.prefs(ctx).getString("studioFftPanel", "both");
        int idx = 0;
        for (int i = 0; i < PANELS.length; i++) {
            if (PANELS[i].equals(current)) {
                idx = i;
                break;
            }
        }
        String next = PANELS[(idx + 1) % PANELS.length];
        SettingsStorage.prefs(ctx).edit().putString("studioFftPanel", next).apply();
        View v = getView();
        if (v != null) {
            View sv = v.findViewById(R.id.spectrumView);
            if (sv instanceof SpectrumView) ((SpectrumView) sv).reloadStyle();
        }
        syncChips();
    }

    private void cycleScheme() {
        Context ctx = getContext();
        if (ctx == null) return;
        String current = SettingsStorage.getFftColorScheme(ctx);
        int idx = 0;
        for (int i = 0; i < SCHEMES.length; i++) {
            if (SCHEMES[i].equals(current)) {
                idx = i;
                break;
            }
        }
        String next = SCHEMES[(idx + 1) % SCHEMES.length];
        SettingsStorage.prefs(ctx).edit().putString(SettingsStorage.PREF_FFT_COLOR_SCHEME, next).apply();
        View v = getView();
        if (v != null) {
            View sv = v.findViewById(R.id.spectrumView);
            if (sv instanceof SpectrumView) ((SpectrumView) sv).reloadStyle();
        }
        syncChips();
    }

    private void syncChips() {
        Context ctx = getContext();
        if (ctx == null || !isAdded()) return;
        if (panelBtn != null) {
            String panel = SettingsStorage.prefs(ctx).getString("studioFftPanel", "both");
            int res = "bars".equals(panel) ? R.string.fft_panel_chip_bars
                    : "water".equals(panel) ? R.string.fft_panel_chip_water
                    : R.string.fft_panel_chip_both;
            panelBtn.setText(res);
        }
        if (schemeBtn != null) {
            String scheme = SettingsStorage.getFftColorScheme(ctx);
            String[] items = getResources().getStringArray(R.array.fft_color_items);
            String[] vals = getResources().getStringArray(R.array.fft_color_values);
            String label = scheme;
            for (int i = 0; i < Math.min(items.length, vals.length); i++) {
                if (scheme.equals(vals[i])) {
                    label = items[i];
                    break;
                }
            }
            schemeBtn.setText(label);
        }
    }
}
