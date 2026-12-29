/*******************************************************************************
 * Copyright (C) 2026 SynthDeck contributors
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.synth;

import android.content.Context;
import android.content.SharedPreferences;

import com.xperia64.timidityae.JNIHandler;
import com.xperia64.timidityae.util.SettingsStorage;

/**
 * State holder, SharedPreferences persistence, and native bridge for
 * Natural Polish (2-slider TiMidity++ articulation &amp; stereo stage refinement)
 * backed by {@code jni/timidity/timidity/sdx_engine.c}.
 */
public final class SdxLabState {
	public static final int SCOPE_SMART = 0;
	public static final int SCOPE_DRUMS = 1;
	public static final int SCOPE_ALL = 2;

	public static final int PRESET_OFF = 0;
	public static final int PRESET_NATURAL = 1;
	public static final int PRESET_CUSTOM = 5;

	public static final int DEFAULT_NUANCE_PCT = 60;
	public static final int DEFAULT_STAGE_PCT = 60;

	private static final String KEY_ENABLED = "sdx_lab_enabled";
	private static final String KEY_NUANCE = "sdx_lab_nuance";
	private static final String KEY_STAGE = "sdx_lab_stage";
	private static final String KEY_FATIGUE = "sdx_lab_fatigue";
	private static final String KEY_SCHEMA = "sdx_lab_schema";
	private static final int CURRENT_SCHEMA = 5;

	public static final class Config {
		public final boolean enabled;
		public final int presetId;
		public final int scope;
		public final int nuancePct;
		public final int stagePct;
		public final int fatiguePct;
		public final int handAltPct;
		public final int groovePct;
		public final int dynamicsPct;
		public final int densityPct;
		public final boolean leadProtect;

		public Config(boolean enabled, int presetId, int scope,
				int nuancePct, int stagePct, int fatiguePct, int handAltPct, int groovePct,
				int dynamicsPct, int densityPct, boolean leadProtect) {
			this.enabled = enabled;
			this.presetId = clamp(presetId, PRESET_OFF, PRESET_CUSTOM);
			this.scope = clamp(scope, SCOPE_SMART, SCOPE_ALL);
			this.nuancePct = clamp(nuancePct, 0, 100);
			this.stagePct = clamp(stagePct, 0, 100);
			this.fatiguePct = clamp(fatiguePct, 0, 100);
			this.handAltPct = clamp(handAltPct, 0, 100);
			this.groovePct = clamp(groovePct, 0, 100);
			this.dynamicsPct = clamp(dynamicsPct, 0, 100);
			this.densityPct = clamp(densityPct, 0, 100);
			this.leadProtect = leadProtect;
		}
	}

	private static volatile Config current = fromNaturalPolish(false, DEFAULT_NUANCE_PCT, DEFAULT_STAGE_PCT);
	private static volatile boolean restored = false;

	private SdxLabState() {}

	private static int clamp(int v, int lo, int hi) {
		return Math.max(lo, Math.min(hi, v));
	}

	/**
	 * Maps the 2 user-facing sliders ({@code nuancePct}, {@code stagePct}) to balanced,
	 * treble-safe and mix-balance-preserving native parameters with auto lead and
	 * bass/kick center lock always enabled.
	 */
	public static Config fromNaturalPolish(boolean enabled, int nuancePct, int stagePct) {
		int n = clamp(nuancePct, 0, 100);
		int s = clamp(stagePct, 0, 100);
		int fatigue = n;
		int handAlt = Math.min(100, (n * 115 + 50) / 100);
		int groove = n;
		int dynamics = Math.min(100, (n * 108 + 50) / 100);
		int density = n;
		int presetId = enabled ? PRESET_CUSTOM : PRESET_OFF;
		return new Config(enabled, presetId, SCOPE_SMART,
				n, s, fatigue, handAlt, groove, dynamics, density, true);
	}

	public static Config defaultConfig(boolean enabled) {
		return fromNaturalPolish(enabled, DEFAULT_NUANCE_PCT, DEFAULT_STAGE_PCT);
	}

	public static boolean isActive(Config cfg) {
		return cfg != null && cfg.enabled && (cfg.nuancePct > 0 || cfg.stagePct > 0);
	}

	public static Config get() {
		return current;
	}

	public static synchronized void restore(Context context) {
		if (context != null && !restored) {
			SharedPreferences p = SettingsStorage.prefs(context);
			int schema = p.getInt(KEY_SCHEMA, 0);
			boolean en = p.getBoolean(KEY_ENABLED, false);
			if (schema < CURRENT_SCHEMA) {
				int nuance = DEFAULT_NUANCE_PCT;
				int stage = DEFAULT_STAGE_PCT;
				if (en) {
					int prevFatigue = p.getInt(KEY_FATIGUE, DEFAULT_NUANCE_PCT);
					int prevStage = p.getInt(KEY_STAGE, DEFAULT_STAGE_PCT);
					if (prevFatigue > 0 || prevStage > 0) {
						nuance = prevFatigue;
						stage = prevStage;
					}
				}
				current = fromNaturalPolish(en, nuance, stage);
				restored = true;
				apply(context, current);
				return;
			}
			int nuance = p.getInt(KEY_NUANCE, DEFAULT_NUANCE_PCT);
			int stage = p.getInt(KEY_STAGE, DEFAULT_STAGE_PCT);
			current = fromNaturalPolish(en, nuance, stage);
			restored = true;
		}
		pushToNative(current);
	}

	public static synchronized void apply(Context context, Config cfg) {
		if (cfg == null) {
			cfg = defaultConfig(false);
		}
		current = cfg;
		restored = true;
		if (context != null) {
			SettingsStorage.prefs(context).edit()
					.putInt(KEY_SCHEMA, CURRENT_SCHEMA)
					.putBoolean(KEY_ENABLED, cfg.enabled)
					.putInt(KEY_NUANCE, cfg.nuancePct)
					.putInt(KEY_STAGE, cfg.stagePct)
					.apply();
		}
		pushToNative(cfg);
	}

	public static void pushToNative(Config cfg) {
		if (cfg == null) return;
		boolean active = isActive(cfg);
		JNIHandler.setSdxLive(
				active, active ? PRESET_CUSTOM : PRESET_OFF, cfg.scope,
				cfg.stagePct, cfg.fatiguePct, cfg.handAltPct, cfg.groovePct,
				cfg.dynamicsPct, cfg.densityPct, cfg.leadProtect);
	}

	public static String scopeToken(int scope) {
		switch (scope) {
			case SCOPE_DRUMS: return "drums";
			case SCOPE_ALL: return "all";
			default: return "smart";
		}
	}

	public static String formatCfgSnippet(Config cfg) {
		if (!isActive(cfg)) {
			return "#sdx preset off";
		}
		StringBuilder def = new StringBuilder("#sdx default");
		def.append(" scope=").append(scopeToken(cfg.scope));
		if (cfg.stagePct > 0) def.append(" stage=").append(cfg.stagePct);
		if (cfg.fatiguePct > 0) def.append(" fatigue=").append(cfg.fatiguePct);
		if (cfg.handAltPct > 0) def.append(" hand=").append(cfg.handAltPct);
		if (cfg.groovePct > 0) def.append(" groove=").append(cfg.groovePct);
		if (cfg.dynamicsPct > 0) def.append(" dynamics=").append(cfg.dynamicsPct);
		if (cfg.densityPct > 0) def.append(" density=").append(cfg.densityPct);
		if (!cfg.leadProtect) def.append(" lead_protect=0");
		return def.toString();
	}
}
