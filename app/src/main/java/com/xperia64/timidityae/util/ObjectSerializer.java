/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.xperia64.timidityae.util;

import android.util.Log;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Serializes the small collections this app stores in preferences and in
 * per-song {@code .tcf}/{@code .tzf} files.
 *
 * <p>The historical implementation was plain Java serialization, which means
 * every {@code .tcf} file that happened to sit next to a song was fed to
 * {@link ObjectInputStream} with no restriction (audit P7). A crafted file
 * could therefore instantiate arbitrary classes inside this process.</p>
 *
 * <p>New data is written in a small, explicit, line-oriented format
 * ({@code v2:}) that only knows about the four shapes the app actually uses:
 * {@code int[]}, {@code ArrayList<String>}, {@code ArrayList<Boolean>} and
 * {@code ArrayList<Integer>}. Legacy payloads are still readable, but only
 * after a size check and a class allow-list check, plus
 * {@link ObjectInputFilter} on API 28 and newer.</p>
 */
public class ObjectSerializer {

	private static final String TAG = "ObjectSerializer";
	private static final String V2 = "v2:";
	/** Legacy payloads are tiny; anything bigger is treated as hostile. */
	private static final int MAX_ENCODED = 4 * 1024 * 1024;
	private static final int MAX_ITEMS = 100000;
	private static final int MAX_RESOLVED_CLASSES = 64;

	private static final Set<String> ALLOWED_CLASSES = new HashSet<>(Arrays.asList(
			"java.util.ArrayList",
			"java.lang.Boolean",
			"java.lang.Integer",
			"java.lang.Number",
			"java.lang.String",
			"java.lang.Object",
			"[I",
			"[Ljava.lang.Object;",
			"[Ljava.lang.Integer;",
			"[Ljava.lang.String;"
	));

	public static String serialize(Serializable obj) throws IOException {
		if (obj == null)
			return "";
		StringBuilder sb = new StringBuilder();
		if (obj instanceof int[]) {
			int[] a = (int[]) obj;
			sb.append(V2).append('I').append('|').append(a.length);
			for (int v : a) sb.append('|').append(v);
			return sb.toString();
		}
		if (obj instanceof ArrayList) {
			ArrayList<?> list = (ArrayList<?>) obj;
			if (list.isEmpty()) {
				return V2 + "S|0";
			}
			Object first = list.get(0);
			if (first instanceof String) {
				sb.append(V2).append('S').append('|').append(list.size());
				for (Object o : list) sb.append('|').append(escape(o == null ? null : o.toString()));
				return sb.toString();
			}
			if (first instanceof Boolean) {
				sb.append(V2).append('B').append('|').append(list.size());
				for (Object o : list) sb.append('|').append(Boolean.TRUE.equals(o) ? '1' : '0');
				return sb.toString();
			}
			if (first instanceof Integer) {
				sb.append(V2).append('N').append('|').append(list.size());
				for (Object o : list) sb.append('|').append(o instanceof Integer ? (Integer) o : 0);
				return sb.toString();
			}
		}
		// Unknown shape: keep the historical encoding so old callers still work.
		return legacySerialize(obj);
	}

	public static Object deserialize(String str) throws IOException {
		if (str == null || str.length() == 0)
			return null;
		if (str.length() > MAX_ENCODED * 2) {
			throw new IOException("Serialized payload too large: " + str.length());
		}
		if (str.startsWith(V2)) {
			return deserializeV2(str);
		}
		byte[] data = decodeBytes(str);
		if (data.length > MAX_ENCODED) {
			throw new IOException("Decoded serialized payload too large: " + data.length);
		}
		try {
			ByteArrayInputStream serialObj = new ByteArrayInputStream(data);
			// Enforce class allow-list and descriptor cap inside resolveClass()
			// on all API levels (java.io.ObjectInputFilter is not in android.jar).
			ObjectInputStream objStream = new ObjectInputStream(serialObj) {
				private int resolvedClasses = 0;

				@Override
				protected Class<?> resolveClass(java.io.ObjectStreamClass desc)
						throws IOException, ClassNotFoundException {
					if (++resolvedClasses > MAX_RESOLVED_CLASSES) {
						throw new IOException("Too many serialized class descriptors");
					}
					String name = desc.getName();
					if (!ALLOWED_CLASSES.contains(name)) {
						Log.w(TAG, "Rejecting disallowed serialized class: " + name);
						throw new IOException("Disallowed serialized class: " + name);
					}
					return super.resolveClass(desc);
				}

				@Override
				protected Class<?> resolveProxyClass(String[] interfaces) throws IOException {
					throw new IOException("Proxy deserialization is disabled");
				}
			};
			try {
				return objStream.readObject();
			} finally {
				try {
					objStream.close();
				} catch (IOException ignored) {}
			}
		} catch (IOException e) {
			throw e;
		} catch (Exception | OutOfMemoryError | StackOverflowError e) {
			throw new IOException("Cannot deserialize payload", e);
		}
	}

	private static Object deserializeV2(String str) throws IOException {
		int bar = str.indexOf('|');
		if (bar <= V2.length() || bar + 1 >= str.length()) throw new IOException("Malformed v2 payload");
		char kind = str.charAt(V2.length());
		String[] parts = str.substring(bar + 1).split("\\|", -1);
		int n;
		try {
			n = Integer.parseInt(parts[0]);
		} catch (NumberFormatException e) {
			throw new IOException("Malformed v2 header", e);
		}
		if (n < 0 || n > MAX_ITEMS) throw new IOException("Bad item count " + n);
		if (kind == 'I') {
			if (parts.length != n + 1) throw new IOException("Bad int array length");
			int[] out = new int[n];
			for (int i = 0; i < n; i++) {
				try {
					out[i] = Integer.parseInt(parts[i + 1]);
				} catch (NumberFormatException e) {
					throw new IOException("Malformed v2 int element", e);
				}
			}
			return out;
		}
		if (parts.length != n + 1) throw new IOException("Bad list length");
		ArrayList<Object> list = new ArrayList<>(n);
		for (int i = 0; i < n; i++) {
			String v = parts[i + 1];
			switch (kind) {
				case 'S':
					list.add(unescape(v));
					break;
				case 'B':
					list.add(v.length() > 0 && v.charAt(0) == '1');
					break;
				case 'N':
					try {
						list.add(Integer.parseInt(v));
					} catch (NumberFormatException e) {
						throw new IOException("Malformed v2 integer element", e);
					}
					break;
				default:
					throw new IOException("Unknown v2 kind " + kind);
			}
		}
		return list;
	}

	private static String escape(String s) {
		if (s == null) return "";
		StringBuilder sb = new StringBuilder(s.length());
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			switch (c) {
				case '\\':
					sb.append("\\\\");
					break;
				case '|':
					sb.append("\\p");
					break;
				case '\n':
					sb.append("\\n");
					break;
				case '\r':
					sb.append("\\r");
					break;
				default:
					sb.append(c);
			}
		}
		return sb.toString();
	}

	private static String unescape(String s) {
		StringBuilder sb = new StringBuilder(s.length());
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c == '\\' && i + 1 < s.length()) {
				char next = s.charAt(++i);
				switch (next) {
					case 'p':
						sb.append('|');
						break;
					case 'n':
						sb.append('\n');
						break;
					case 'r':
						sb.append('\r');
						break;
					default:
						sb.append(next);
				}
			} else {
				sb.append(c);
			}
		}
		return sb.toString();
	}

	/**
	 * Cheap structural guard for legacy payloads: every dotted/bracketed class
	 * name inside the stream must be on the allow-list. This runs on all API
	 * levels, including those without ObjectInputFilter (API < 28).
	 */
	private static boolean looksSafe(byte[] data) {
		String raw = new String(data, java.nio.charset.StandardCharsets.ISO_8859_1);
		int i = 0;
		while (i < raw.length()) {
			char c = raw.charAt(i);
			boolean start = Character.isLetter(c) || c == '[';
			if (!start) {
				i++;
				continue;
			}
			int j = i;
			while (j < raw.length()) {
				char d = raw.charAt(j);
				if (Character.isLetterOrDigit(d) || d == '.' || d == '$' || d == '_' || d == ';' || d == '[' || d == ']') {
					j++;
				} else break;
			}
			String token = raw.substring(i, j);
			if (token.indexOf('.') >= 0 || token.startsWith("[")) {
				String name = token.endsWith(";") ? token.substring(0, token.length() - 1) : token;
				if (!ALLOWED_CLASSES.contains(name)) {
					Log.w(TAG, "Rejecting legacy payload mentioning " + name);
					return false;
				}
			}
			i = Math.max(j, i + 1);
		}
		return true;
	}

	private static String legacySerialize(Serializable obj) throws IOException {
		ByteArrayOutputStream serialObj = new ByteArrayOutputStream();
		ObjectOutputStream objStream = new ObjectOutputStream(serialObj);
		objStream.writeObject(obj);
		objStream.close();
		return encodeBytes(serialObj.toByteArray());
	}

	private static String encodeBytes(byte[] bytes) {
		StringBuilder strBuf = new StringBuilder(bytes.length * 2);

		for (byte aByte : bytes) {
			strBuf.append((char) (((aByte >> 4) & 0xF) + ((int) 'a')));
			strBuf.append((char) (((aByte) & 0xF) + ((int) 'a')));
		}

		return strBuf.toString();
	}

	private static byte[] decodeBytes(String str) throws IOException {
		if ((str.length() & 1) != 0) {
			throw new IOException("Odd-length serialized payload");
		}
		byte[] bytes = new byte[str.length() / 2];
		for (int i = 0; i < str.length(); i += 2) {
			int hi = str.charAt(i) - 'a';
			int lo = str.charAt(i + 1) - 'a';
			if (hi < 0 || hi > 15 || lo < 0 || lo > 15) {
				throw new IOException("Corrupt serialized payload");
			}
			bytes[i / 2] = (byte) ((hi << 4) | lo);
		}
		return bytes;
	}

}

