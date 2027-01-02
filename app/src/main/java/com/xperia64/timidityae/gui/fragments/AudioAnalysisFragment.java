package com.xperia64.timidityae.gui.fragments;

import android.os.Bundle;
import android.view.View;
import androidx.fragment.app.Fragment;
import com.xperia64.timidityae.gui.PlaybackAnalysisView;

/** Fragment replacement, backgrounding, and screen-off all stop the analyzer's redraw loop. */
public abstract class AudioAnalysisFragment extends Fragment {
    private final int viewId;
    private PlaybackAnalysisView analyzer;
    protected AudioAnalysisFragment(int layout, int viewId) {
        super(layout);
        this.viewId = viewId;
    }
    @Override
    public void onViewCreated(View view, Bundle state) {
        analyzer = view.findViewById(viewId);
    }
    protected boolean shouldRunBaseAnalyzer() {
        return true;
    }
    @Override
    public void onResume() {
        super.onResume();
        if (analyzer != null && shouldRunBaseAnalyzer()) analyzer.setRunning(true);
    }
    @Override
    public void onPause() {
        if (analyzer != null) analyzer.setRunning(false);
        super.onPause();
    }
    public void wakeAnalyzer() {
        if (analyzer != null) analyzer.invalidate();
    }
    @Override
    public void onDestroyView() {
        analyzer = null;
        super.onDestroyView();
    }
}
