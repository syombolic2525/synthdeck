/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.util;

@SuppressWarnings({"WeakerAccess", "unused"})
public class Constants {

	public static final String pkg_name = "com.xperia64.timidityae";
	// MusicService Broadcast Arguments
	private static final String msrv_PRFX = ".MusicService";
	private static final String msrv = pkg_name + msrv_PRFX;
	public static final String msrv_rec = msrv + "_RECEIVER";
	public static final String msrv_cmd = msrv + "_CMD";
	public static final String msrv_songnum = msrv + "_SONGNUM";
	public static final String msrv_currfold = msrv + "_CURRFOLD";
	public static final String msrv_begin = msrv + "_Begin";
	public static final String msrv_loopmode = msrv + "_LoopMode";
	public static final String msrv_shufmode = msrv + "_ShuffleMode";
	public static final String msrv_seektime = msrv + "_SeekTime";
	public static final String msrv_infile = msrv + "_InputFile";
	public static final String msrv_outfile = msrv + "_OutputFile";
	/** SAF document the WAV is written to; takes precedence over msrv_outfile. */
	public static final String msrv_outuri = msrv + "_OutputUri";
	public static final String msrv_reset = msrv + "_Reset";
	public static final String msrv_cpplist = msrv + "_CopyPlist";
	public static final String msrv_prev_soundfonts = msrv + "_PrevSoundfonts";
	public static final String msrv_prev_manual_cfg = msrv + "_PrevManualCfg";
	public static final String msrv_soundfont_label = msrv + "_SoundfontLabel";

	public static final String msrv_plist_token = msrv + "_PlistToken";
	public static final String msrv_fg = msrv + "_FG";
	public static final String msrv_eof_proceed = msrv + "_EofProceed";
	public static final String msrv_force_prev_track = msrv + "_ForcePrevTrack";
	public static final String msrv_quit_service = msrv + "_QuitService";
	public static final String msrv_hard_stop = msrv + "_HardStop";

	// MusicService Broadcast Commands
	public static final int msrv_cmd_error = -5;
	public static final int msrv_cmd_load_plist_play = 0;
	public static final int msrv_cmd_play = 1;
	public static final int msrv_cmd_pause = 2;
	public static final int msrv_cmd_next = 3;
	public static final int msrv_cmd_prev = 4;
	public static final int msrv_cmd_stop = 5;
	public static final int msrv_cmd_loop_mode = 6;
	public static final int msrv_cmd_shuf_mode = 7;
	// public static final int msrv_cmd_req_time = 8; // Unused
	public static final int msrv_cmd_seek = 9;
	public static final int msrv_cmd_get_fold = 10;
	public static final int msrv_cmd_get_info = 11;
	public static final int msrv_cmd_get_plist = 12;
	public static final int msrv_cmd_play_or_pause = 13; // TODO: Used with the Widget
	public static final int msrv_cmd_write_new = 14;
	public static final int msrv_cmd_write_curr = 15;
	public static final int msrv_cmd_save_cfg = 16;
	public static final int msrv_cmd_load_cfg = 17;
	public static final int msrv_cmd_reload_libs = 18;
	public static final int msrv_cmd_init_finished = 19;
	public static final int msrv_cmd_ab_marker = 20;
	public static final int msrv_cmd_remove_plist_item = 21;
	public static final int msrv_cmd_switch_backend = 22;
	public static final int msrv_cmd_eof_confirm_result = 23;
	public static final int msrv_cmd_eof_save_pending = 24;

	// TimidityActivity Broadcast Arguments
	private static final String ta_PRFX = ".TimidityActivity";
	private static final String ta = pkg_name + ta_PRFX;
	public static final String ta_rec = ta + "_RECEIVER";
	public static final String ta_cmd = ta + "_CMD";
	public static final String ta_filename = ta + "_FileName";
	public static final String ta_startt = ta + "_StartTime";
	public static final String ta_songttl = ta + "_SongTitle";
	public static final String ta_currpath = ta + "_CurrPath";
	public static final String ta_shufmode = ta + "_ShuffleMode";
	public static final String ta_loopmode = ta + "_LoopMode";
	public static final String ta_pause = ta + "_Pause";
	public static final String ta_pausea = ta + "_PauseArg";
	public static final String ta_highlight = ta + "_Highlight";
	public static final String ta_en_play = ta+"_EnablePlay";
	public static final String ta_eof_action = ta + "_EofAction";
	public static final String ta_override_count = ta + "_OverrideCount";
	public static final String ta_save_error = ta + "_SaveError";
	public static final String ta_hard_stop = ta + "_HardStop";

	// TimidityActivity Broadcast Commands
	public static final int ta_cmd_error = -5;
	public static final int ta_cmd_gui_play = 0;
	public static final int ta_cmd_refresh_filebrowser = 1;
	public static final int ta_cmd_load_filebrowser = 2;
	public static final int ta_cmd_gui_play_full = 3;
	public static final String ta_plist_token = ta + "_PlistToken";
	public static final int ta_cmd_copy_plist = 4;
	public static final int ta_cmd_pause_stop = 5;
	public static final int ta_cmd_update_art = 6;
	// public static final int ta_cmd_unused_7 = 7;
	public static final int ta_cmd_special_notification_finished = 8;
	public static final int ta_cmd_service_started = 9;
	public static final int ta_cmd_sox_dialog = 10;
	public static final int ta_cmd_soundfont_changed = 11;
	public static final int ta_cmd_mixer_state_changed = 12;
	public static final int ta_cmd_seek_synced = 13;
	public static final int ta_cmd_confirm_unsaved_eof = 14;

	// Settings names
	public static final String sett_first_run = "tplusFirstRun";
	public static final String sett_theme = "fbTheme";
	public static final String sett_default_player_view = "defaultPlayerView";
	public static final String sett_last_player_view = "lastPlayerView";
	public static final String sett_meter_keyboard_mode = "meterKeyboardMode";
	public static final String sett_keyboard_grid_columns_portrait = "keyboardGridColumnsPortrait";
	public static final String sett_keyboard_grid_columns_landscape = "keyboardGridColumnsLandscape";
	public static final String sett_show_hidden_files = "hiddenSwitch";
	public static final String sett_home_folder = "defaultPath";
	public static final String sett_data_folder = "dataDir";
	public static final String sett_man_config = "manualConfig";
	public static final String sett_default_resamp = "tplusResamp";
	public static final String sett_channel_mode = "sdlChanValue";
	public static final String sett_audio_rate = "tplusRate";
	public static final String sett_vol = "tplusVol";
	public static final String sett_buffer_size = "tplusBuff";
	public static final String sett_show_videos = "videoSwitch";
	public static final String sett_should_ext_storage_nag = "shouldLolNag";
	public static final String sett_keep_partal_wave = "keepPartialWave";
	public static final String sett_default_back_btn = "useDefBack";
	public static final String sett_compress_midi_cfg = "compressCfg";
	public static final String sett_reshuffle_plist = "reShuffle";
	public static final String sett_confirm_unsaved_mix = "confirmUnsavedMix";
	public static final String sett_free_insts = "tplusUnload";
	public static final String sett_preserve_silence = "tplusSilKey";
	public static final String sett_native_midi = "nativeMidiSwitch";
	public static final String sett_fancy_plist = "fpSwitch";
	public static final String sett_soundfonts = "tplusSoundfonts";

	public static final String sett_t_verbosity = "timidityVerbosity";

	// TiMidity++ DSP settings (rendered into timidity.cfg as #extension opt).
	public static final String sett_dsp_preset = "dspPreset";
	public static final String sett_dsp_reverb = "dspReverb";
	public static final String sett_freeverb_return = "freeverbReturnPercent";
	public static final String sett_dsp_reverb_level = "dspReverbLevel";
	public static final String sett_dsp_chorus = "dspChorus";
	public static final String sett_dsp_chorus_level = "dspChorusLevel";
	public static final String sett_dsp_delay = "dspDelay";
	public static final String sett_dsp_delay_ms = "dspDelayMs";
	public static final String sett_dsp_polyphony = "dspPolyphony";
	public static final String sett_dsp_extended = "dspExtended";
	public static final String sett_dsp_ext_delay = "dspExtDelay";
	public static final String sett_dsp_ext_eq = "dspExtEq";
	public static final String sett_dsp_ext_insertion = "dspExtInsertion";
	public static final String sett_dsp_ext_tva = "dspExtTva";

	/** Synthesis engine selection (TiMidity++ now, FluidSynth in 5B). */
	public static final String sett_synth_engine = "synthEngine";

	public static final String sett_native_media = "nativeMediaSwitch";

	public static final String sett_sox_speed = "soxSpeed";
	public static final String sett_sox_speed_val = "soxSpeedVal";
	public static final String sett_sox_tempo = "soxTempo";
	public static final String sett_sox_tempo_val = "soxTempoVal";
	public static final String sett_sox_pitch = "soxPitch";
	public static final String sett_sox_pitch_val = "soxPitchVal";
	public static final String sett_sox_delay = "soxDelay";
	public static final String sett_sox_delay_valL = "soxDelayValL";
	public static final String sett_sox_delay_valR = "soxDelayValR";
	public static final String sett_sox_mancmd = "soxManCmd";
	public static final String sett_sox_fullcmd = "soxFullCmd";
	public static final String sett_sox_unsafe = "unsafeSoxSwitch";


	// Fragment Keys
	public static final String currFoldKey = "CURRENT_FOLDER";
	public static final String currPlistDirectory = "CURRENT_PLIST_DIR";

	// controlTimidity commands
	public static final int jni_tim_jump = 6;
	public static final int jni_tim_pause = 9;
	public static final int jni_tim_continue = 10;
	public static final int jni_tim_keyup = 15;
	public static final int jni_tim_keydown = 16;
	public static final int jni_tim_speedup = 17;
	public static final int jni_tim_speeddown = 18;
	public static final int jni_tim_voiceincr = 19;
	public static final int jni_tim_voicedecr = 20;
	public static final int jni_tim_stop = 30;
	public static final int jni_tim_holdmask = 0x800;
	public static final int jni_tim_unholdmask = 0x8000;




	/*
	 * RESAMPLE_CSPLINE, 0
	 * RESAMPLE_LAGRANGE, 1
	 * RESAMPLE_GAUSS, 2
	 * RESAMPLE_NEWTON, 3
	 * RESAMPLE_LINEAR, 4
	 * RESAMPLE_NONE 5
	 */
}
