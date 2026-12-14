package com.xperia64.timidityae.gui.fragments;

import android.os.Bundle;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceGroup;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.SettingsActivity;

public abstract class StudioPreferences extends PreferenceFragmentCompat {
    private String pendingKey;

    @Override public void onViewCreated(@NonNull View view, Bundle state) {
        super.onViewCreated(view,state);
        setDivider(null);
        PreferenceGroup screen = getPreferenceScreen();
        for (int i=0;i<screen.getPreferenceCount();i++) {
            PreferenceCategory group = (PreferenceCategory)screen.getPreference(i);
            group.setIconSpaceReserved(false);
            for (int k=0;k<group.getPreferenceCount();k++) {
                Preference p=group.getPreference(k);
                p.setIconSpaceReserved(false);
                if ("dsKey".equals(p.getKey())) p.setIcon(R.drawable.ic_studio_tune);
                if ("tplusKey".equals(p.getKey())) p.setIcon(R.drawable.ic_studio_soundfont);
                if ("soxKey".equals(p.getKey())) p.setIcon(R.drawable.ic_nav_player);
            }
        }
        getListView().setItemAnimator(null);
        getListView().addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrolled(@NonNull RecyclerView rv,int dx,int dy) {
                if(isResumed()) markSection();
            }
        });
    }

    @Override public void onResume() {
        super.onResume();
        SettingsActivity host=(SettingsActivity)requireActivity();
        int title=this instanceof RootPrefsFragment ? R.string.action_settings :
            this instanceof DisplayPrefsFragment ? R.string.settings_appearance : R.string.settings_audio;
        if(host.getSupportActionBar()!=null) host.getSupportActionBar().setTitle(title);
        LinearLayout bar=host.findViewById(R.id.sections);
        bar.removeAllViews();
        int dp=Math.round(getResources().getDisplayMetrics().density*4);
        PreferenceGroup screen=getPreferenceScreen();
        for(int i=0;i<screen.getPreferenceCount();i++) {
            Preference section=screen.getPreference(i);
            TextView chip=new TextView(host);
            chip.setText(section.getTitle());
            chip.setTextSize(13);
            chip.setGravity(android.view.Gravity.CENTER);
            chip.setBackgroundResource(R.drawable.bg_studio_chip);
            chip.setPaddingRelative(3*dp,0,3*dp,0);
            chip.setTag(section);
            chip.setFocusable(true);
            chip.setOnClickListener(v->jump(section));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,10*dp);
            lp.setMargins(0,dp,2*dp,dp);
            bar.addView(chip,lp);
        }
        getListView().post(()->{
            if(!isResumed() || getView()==null) return;
            markSection();
            if(pendingKey!=null) {
                String key=pendingKey;
                pendingKey=null;
                focusSetting(key);
            }
        });
    }

    private int position(Preference p) {
        RecyclerView.Adapter<?> a=getListView().getAdapter();
        if(a instanceof PreferenceGroup.PreferencePositionCallback)
            return ((PreferenceGroup.PreferencePositionCallback)a).getPreferenceAdapterPosition(p);
        return -1;
    }

    private void jump(Preference p) {
        int index=position(p);
        if(index<0) return;
        RecyclerView rv=getListView();
        rv.stopScroll();
        ((LinearLayoutManager)rv.getLayoutManager()).scrollToPositionWithOffset(index,0);
    }

    void focusSetting(String key) {
        if(!isResumed() || getView()==null) { pendingKey=key; return; }
        Preference p=findPreference(key);
        if(p==null || !p.isVisible() || position(p)<0) {
            android.widget.Toast.makeText(requireContext(),R.string.settings_unavailable,android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        jump(p);
        RecyclerView rv=getListView();
        rv.postDelayed(()->{
            if(!isResumed() || getView()==null || rv!=getListView()) return;
            RecyclerView.ViewHolder holder=rv.findViewHolderForAdapterPosition(position(p));
            if(holder!=null) {
                View row=holder.itemView;
                row.setPressed(true);
                row.postDelayed(()->row.setPressed(false),550);
                row.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED);
            }
        },100);
    }

    private void markSection() {
        RecyclerView rv=getListView();
        LinearLayout bar=requireActivity().findViewById(R.id.sections);
        int first=((LinearLayoutManager)rv.getLayoutManager()).findFirstVisibleItemPosition();
        int active=0;
        for(int i=0;i<bar.getChildCount();i++) {
            int pos=position((Preference)bar.getChildAt(i).getTag());
            if(pos>=0 && pos<=first) active=i;
        }
        if(!rv.canScrollVertically(1) && rv.canScrollVertically(-1)) active=bar.getChildCount()-1;
        for(int i=0;i<bar.getChildCount();i++) {
            TextView chip=(TextView)bar.getChildAt(i);
            boolean selected=i==active;
            if(chip.isSelected()==selected && chip.getTag(R.id.sections)!=null) continue;
            chip.setTag(R.id.sections,Boolean.TRUE);
            chip.setSelected(selected);
            chip.setTextColor(com.google.android.material.color.MaterialColors.getColor(chip,
                selected?com.google.android.material.R.attr.colorOnPrimaryContainer:
                com.google.android.material.R.attr.colorOnSurfaceVariant));
            if(selected) {
                HorizontalScrollView scroll=requireActivity().findViewById(R.id.sectionScroll);
                scroll.smoothScrollTo(chip.getLeft()-(scroll.getWidth()-chip.getWidth())/2,0);
            }
        }
    }
}
