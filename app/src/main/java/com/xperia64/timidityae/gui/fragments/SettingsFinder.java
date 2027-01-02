package com.xperia64.timidityae.gui.fragments;

import android.content.res.XmlResourceParser;
import android.os.Build;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import androidx.fragment.app.FragmentManager;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.xperia64.timidityae.BuildConfig;
import com.xperia64.timidityae.R;
import com.xperia64.timidityae.SettingsActivity;
import com.xperia64.timidityae.util.SafPathResolver;
import java.util.*;
import org.xmlpull.v1.XmlPullParser;

/** Index the localized XML labels without constructing preferences or changing defaults. */
public final class SettingsFinder {
    private final SettingsActivity host;
    private final List<Entry> entries=new ArrayList<>();
    private static final String NS="http://schemas.android.com/apk/res/android";
    private static class Entry {
        int page;
        String title,key,group,terms;
    }
    public SettingsFinder(SettingsActivity host) { this.host=host; }

    private String attr(XmlResourceParser xml,String name) {
        int res=xml.getAttributeResourceValue(NS,name,0);
        if(res!=0) return host.getString(res);
        String text=xml.getAttributeValue(NS,name);
        return text==null?"":text;
    }

    private void read(int page, int label) {
        String group="";
        try (XmlResourceParser xml=host.getResources().getXml(page)) {
            for(int event=xml.next();event!=XmlPullParser.END_DOCUMENT;event=xml.next()) {
                if(event!=XmlPullParser.START_TAG) continue;
                String title=attr(xml,"title");
                if("PreferenceCategory".equals(xml.getName())) { group=title; continue; }
                String key=attr(xml,"key");
                if(key.isEmpty() || title.isEmpty()) continue;
                if("tplusKey".equals(key) || "effectsKey".equals(key) || "dsKey".equals(key) || "playbackKey".equals(key)) continue;
                if("sfAllFiles".equals(key) && (BuildConfig.PUBLIC_RELEASE || !BuildConfig.DEBUG || Build.VERSION.SDK_INT < Build.VERSION_CODES.R)) continue;
                if("dynColor".equals(key) && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) continue;
                if("defaultPath".equals(key) && SafPathResolver.shouldUseSafMode()) continue;
                Entry e=new Entry();
                e.page=page;
                e.key=key;
                e.title=title;
                e.group=host.getString(label)+"  ›  "+group;
                String aliases="";
                if(key.startsWith("dspReverb") || key.startsWith("freeverb")) aliases="残響 reverb リバーブ";
                if(key.startsWith("dspExt")) aliases="GS XG DSP EQ ディレイ インサーション ドラム TVA エンベロープ";
                if(key.startsWith("sox") || key.contains("Sox") || key.equals("nativeMediaSwitch")) aliases="sox 音声 オーディオ エフェクト";
                if(key.startsWith("bt")) aliases="Bluetooth 遅延 同期 イヤホン";
                if(key.startsWith("sf")) aliases="音源 sf2 cfg soundfont サウンドフォント";
                if(key.startsWith("studio") || key.startsWith("fft")) aliases="ビジュアライザ visualizer ピアノロール モーション ベンド ビブラート サステイン ペダル ポルタメント 鍵盤";
                if(key.equals("fbTheme") || key.equals("dynColor") || key.equals("amoledTheme") || key.equals("appFontScale") || key.equals("listFontSizeSp")) aliases="テーマ ダーク ライト 文字 フォント サイズ";
                if(key.equals("appLanguage")) aliases+=" 言語 language 日本語 english";
                if(key.equals("synthEngine")) aliases+=" エンジン engine timidity fluidsynth 音源";
                if(key.equals("liveMidi")) aliases+=" midi キーボード usb bluetooth ライブ 演奏";
                if(key.equals("dspPolyphony")) aliases+=" 同時発音 polyphony ボイス voices";
                if(key.equals("tplusRate") || key.equals("tplusBuff") || key.equals("tplusVol") || key.equals("tplusResamp")) aliases+=" 音質 サンプリング レート バッファ 音量 リサンプリング";
                if(key.equals("reShuffle")) aliases+=" シャッフル shuffle ランダム";
                if(key.equals("keepPartialWave")) aliases+=" wav 書き出し 中断 変換";
                if(key.startsWith("dspDelay")) aliases+=" ディレイ delay 遅延";
                if(key.startsWith("dspChorus")) aliases+=" コーラス chorus";
                if(key.equals("manualConfig")) aliases+=" 手動 timidity.cfg 設定ファイル";
                if(key.equals("defaultPlayerView")) aliases+=" デフォルト 初期画面 ピアノロール ビジュアライザ";
                if(key.equals("playbackEq")) aliases+=" equalizer eq イコライザー イコライザ バンド 周波数 音質";
                if(key.equals("naturalPolish")) aliases+=" natural polish ナチュラル補正 ニュアンス ステージ 音質";
                if(key.equals("setupGuide")) aliases+=" setup guide getting started はじめかた 初期設定 フォルダ 導入";
                if(key.equals("aboutSynthDeck")) aliases+=" about version バージョン アプリ情報 概要";
                if(key.equals("releaseNotices")) aliases+=" license copyright notice ライセンス 著作権";
                if(key.equals("clearSongOverrides")) aliases+=" clear reset override 曲別 音色設定 リセット 消去 初期化";
                if(key.equals("tplusUnload")) aliases+=" unload instrument memory 音色 アンロード メモリ 解放";
                if(key.equals("tplusSilKey")) aliases+=" silence skip intro 無音 曲頭 スキップ";
                if(key.equals("compressCfg")) aliases+=" compress config tzf tcf 圧縮 設定ファイル";
                if(key.equals("confirmUnsavedMix")) aliases+=" unsaved mix confirm prompt 未保存 変更 確認";
                e.terms=normalize(title+" "+key+" "+e.group+" "+attr(xml,"summary")+" "+aliases);
                entries.add(e);
            }
        } catch(java.io.IOException | org.xmlpull.v1.XmlPullParserException ex) {
            android.util.Log.w("SettingsFinder","Could not index preference file",ex);
        }
    }

    private static String normalize(String s) {
        return java.text.Normalizer.normalize(s,java.text.Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).trim();
    }

    public androidx.appcompat.app.AlertDialog show() {
        entries.clear();
        read(R.xml.settings_root,R.string.action_settings);
        read(R.xml.settings_tim,R.string.settings_audio);
        read(R.xml.settings_effects,R.string.settings_effects);
        read(R.xml.settings_disp,R.string.settings_appearance);
        read(R.xml.settings_playback,R.string.settings_playback);
        LinearLayout body=new LinearLayout(host);
        body.setOrientation(LinearLayout.VERTICAL);
        int gap=Math.round(host.getResources().getDisplayMetrics().density*16);
        body.setPadding(gap,gap,gap,0);
        LinearLayout searchRow = new LinearLayout(host);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        EditText input=new EditText(host);
        input.setSingleLine();
        input.setHint(R.string.settings_find);
        input.setBackgroundResource(R.drawable.bg_studio_search);
        input.setMinHeight(Math.round(host.getResources().getDisplayMetrics().density * 44));
        input.setPadding(gap, Math.round(host.getResources().getDisplayMetrics().density * 8), gap, Math.round(host.getResources().getDisplayMetrics().density * 8));
        searchRow.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        android.widget.ImageButton clearBtn = new android.widget.ImageButton(host);
        int clearSz = Math.round(host.getResources().getDisplayMetrics().density * 40);
        clearBtn.setLayoutParams(new LinearLayout.LayoutParams(clearSz, clearSz));
        clearBtn.setBackgroundResource(android.R.color.transparent);
        clearBtn.setImageResource(R.drawable.ic_studio_close);
        clearBtn.setColorFilter(com.google.android.material.color.MaterialColors.getColor(
                body, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFF90A4AE));
        clearBtn.setContentDescription(host.getString(R.string.sett_search_clear));
        clearBtn.setVisibility(View.GONE);
        clearBtn.setOnClickListener(v -> input.setText(""));
        searchRow.addView(clearBtn);
        body.addView(searchRow, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        ListView list=new ListView(host);
        list.setDivider(null);
        body.addView(list,new LinearLayout.LayoutParams(-1,0,1));
        TextView empty=new TextView(host);
        empty.setText(R.string.settings_empty);
        empty.setGravity(android.view.Gravity.CENTER);
        body.addView(empty,new LinearLayout.LayoutParams(-1,0,1));
        list.setEmptyView(empty);
        ArrayList<Entry> shown=new ArrayList<>(entries);
        ArrayAdapter<Entry> adapter=new ArrayAdapter<Entry>(host,android.R.layout.simple_list_item_2,android.R.id.text1,shown) {
            @Override public View getView(int i,View row,ViewGroup parent) {
                if(row==null) row=host.getLayoutInflater().inflate(android.R.layout.simple_list_item_2,parent,false);
                ((TextView)row.findViewById(android.R.id.text1)).setText(shown.get(i).title);
                ((TextView)row.findViewById(android.R.id.text2)).setText(shown.get(i).group);
                return row;
            }
        };
        list.setAdapter(adapter);
        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(Editable s) {
                clearBtn.setVisibility(s != null && s.length() > 0 ? View.VISIBLE : View.GONE);
                String[] words=normalize(s.toString()).split("\\s+");
                shown.clear();
                outer: for(Entry e:entries) {
                    for(String word:words) if(!e.terms.contains(word)) continue outer;
                    shown.add(e);
                }
                adapter.notifyDataSetChanged();
                list.setSelection(0);
            }
        });
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(host)
            .setView(body).setNegativeButton(android.R.string.cancel,null).create();
        list.setOnItemClickListener((parent,v,i,id)->{
            if (i < 0 || i >= shown.size()) return;
            Entry e=shown.get(i);
            dialog.dismiss();
            open(e);
        });
        dialog.show();
        input.requestFocus();
        if (dialog.getWindow() != null) dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                | android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE); return dialog;
    }

    private void open(Entry e) {
        FragmentManager fm=host.getSupportFragmentManager();
        if(fm.isStateSaved()) return;
        Class<? extends StudioPreferences> type = e.page == R.xml.settings_disp ? DisplayPrefsFragment.class
                : e.page == R.xml.settings_tim ? TimidityPrefsFragment.class
                : e.page == R.xml.settings_effects ? EffectsPrefsFragment.class
                : e.page == R.xml.settings_playback ? PlaybackPrefsFragment.class
                : RootPrefsFragment.class;
        androidx.fragment.app.Fragment current=fm.findFragmentById(R.id.settings_container);
        if(!type.isInstance(current) && fm.getBackStackEntryCount()>0) {
            fm.popBackStackImmediate(null, FragmentManager.POP_BACK_STACK_INCLUSIVE);
            current=fm.findFragmentById(R.id.settings_container);
        }
        if(type.isInstance(current)) {
            ((StudioPreferences)current).focusSetting(e.key);
        } else {
            StudioPreferences next = e.page == R.xml.settings_disp ? new DisplayPrefsFragment()
                    : e.page == R.xml.settings_tim ? new TimidityPrefsFragment()
                    : e.page == R.xml.settings_effects ? new EffectsPrefsFragment()
                    : e.page == R.xml.settings_playback ? new PlaybackPrefsFragment()
                    : new RootPrefsFragment();
            next.focusSetting(e.key);
            fm.beginTransaction().replace(R.id.settings_container,next)
                    .addToBackStack(SettingsActivity.ROOT_PREFS).commit();
        }
    }
}
