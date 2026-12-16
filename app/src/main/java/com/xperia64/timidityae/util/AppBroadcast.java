/*******************************************************************************
 * Copyright (C) 2017 xperia64 <xperiancedapps@gmail.com>
 * <p>
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the GNU Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.gnu.org/licenses/gpl.html
 ******************************************************************************/
package com.xperia64.timidityae.util;

import android.content.Context;
import android.content.Intent;

/**
 * Every command broadcast in this app is produced and consumed by the app
 * itself. The receivers are registered with RECEIVER_NOT_EXPORTED (audit P2),
 * and Android 14 refuses to deliver an internally sent broadcast to a
 * not-exported receiver unless the intent is addressed at a package
 * (the broadcast is otherwise treated as an implicit, cross-app one and is
 * dropped before dispatch - verified on the API 34 emulator: no play, no
 * error, nothing in the broadcast log).
 *
 * Package-scoping every send keeps the receivers unexported, keeps the
 * commands inside our uid, and makes delivery work again.
 */
public final class AppBroadcast {

	private AppBroadcast() {
	}

	/** Addresses an internal broadcast at this app only. */
	public static Intent prepare(Context context, Intent intent) {
		if (context != null && intent != null) {
			intent.setPackage(context.getPackageName());
		}
		return intent;
	}

	/** Sends an internal, package-scoped broadcast. */
	public static void send(Context context, Intent intent) {
		if (context == null || intent == null) return;
		context.sendBroadcast(prepare(context, intent));
	}
}
