/*
 * Copyright 2026 J2ME-Loader Classics Fork Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package javax.microedition.lcdui.keyboard;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;

import javax.microedition.lcdui.Canvas;

/**
 * Gson-serializable per-game configuration for {@link ClassicsKeyboard}.
 */
public class ClassicsProfile {
	public static final int SCHEMA_VERSION = 1;

	public static final String MODE_GAMEPAD = "gamepad";
	public static final String MODE_TOUCH = "touch";
	public static final String MODE_CLASSIC_VK = "classic_vk";

	public static final String DPAD_ARROWS = "arrows";
	public static final String DPAD_NUMPAD = "numpad";
	public static final String DPAD_BOTH = "both";

	public static final String BTN_L = "L";
	public static final String BTN_PAUSE = "PAUSE";
	public static final String BTN_R = "R";
	public static final String BTN_A = "A";
	public static final String BTN_B = "B";
	public static final String BTN_X = "X";
	public static final String BTN_Y = "Y";

	public static final String LONG_PRESS_MENU = "menu";

	public int schemaVersion = SCHEMA_VERSION;
	public Match match = new Match();
	public String mode = MODE_GAMEPAD;
	public Dpad dpad = new Dpad();
	public Theme theme = new Theme();
	public Map<String, ButtonConfig> buttons = new LinkedHashMap<>();

	public ClassicsProfile() {
	}

	@NonNull
	public static ClassicsProfile createDefault() {
		ClassicsProfile profile = new ClassicsProfile();
		profile.ensureDefaults();
		return profile;
	}

	/**
	 * Populates any null sub-objects or missing button definitions after Gson deserialization.
	 */
	public void ensureDefaults() {
		if (schemaVersion <= 0) {
			schemaVersion = SCHEMA_VERSION;
		}
		if (match == null) {
			match = new Match();
		}
		if (mode == null || mode.isEmpty()) {
			mode = MODE_GAMEPAD;
		}
		if (dpad == null) {
			dpad = new Dpad();
		}
		dpad.ensureDefaults();
		if (theme == null) {
			theme = new Theme();
		}
		theme.ensureDefaults();
		if (buttons == null) {
			buttons = new LinkedHashMap<>();
		}

		putDefaultButton(BTN_L, true, "L", new int[]{Canvas.KEY_SOFT_LEFT}, null);
		putDefaultButton(BTN_PAUSE, true, "II", new int[0], LONG_PRESS_MENU);
		putDefaultButton(BTN_R, true, "R", new int[]{Canvas.KEY_SOFT_RIGHT}, null);
		putDefaultButton(BTN_A, true, "A", new int[]{Canvas.KEY_FIRE}, null);
		putDefaultButton(BTN_B, true, "B", new int[]{Canvas.KEY_NUM5}, null);
		putDefaultButton(BTN_X, true, "X", new int[]{Canvas.KEY_STAR}, null);
		putDefaultButton(BTN_Y, true, "Y", new int[]{Canvas.KEY_POUND}, null);
	}

	private void putDefaultButton(String id, boolean visible, String label, int[] keys, @Nullable String longPress) {
		ButtonConfig existing = buttons.get(id);
		if (existing == null) {
			buttons.put(id, new ButtonConfig(visible, label, keys, longPress));
		} else {
			if (existing.label == null) {
				existing.label = label;
			}
			if (existing.keys == null) {
				existing.keys = new int[0];
			}
		}
	}

	@NonNull
	public ButtonConfig getButton(String id) {
		ensureDefaults();
		ButtonConfig cfg = buttons.get(id);
		if (cfg == null) {
			cfg = new ButtonConfig(false, id, new int[0], null);
			buttons.put(id, cfg);
		}
		return cfg;
	}

	@NonNull
	public static ClassicsProfile createTouchDefault() {
		ClassicsProfile profile = createDefault();
		profile.mode = MODE_TOUCH;
		return profile;
	}

	public boolean isGamepadMode() {
		return MODE_GAMEPAD.equals(mode);
	}

	public boolean isTouchMode() {
		return MODE_TOUCH.equals(mode);
	}

	public boolean isClassicVkMode() {
		return MODE_CLASSIC_VK.equals(mode);
	}

	public static class Match {
		public String midletName = "";
		public String vendor = "";
		public String sha1 = "";
	}

	public static class Dpad {
		public String mode = DPAD_ARROWS;
		public boolean diagonals = true;
		public DiagonalKeyCodes diagonalKeyCodes = new DiagonalKeyCodes();

		void ensureDefaults() {
			if (mode == null || mode.isEmpty()) {
				mode = DPAD_ARROWS;
			}
			if (diagonalKeyCodes == null) {
				diagonalKeyCodes = new DiagonalKeyCodes();
			}
		}
	}

	public static class DiagonalKeyCodes {
		public int ul = Canvas.KEY_NUM1; // 49
		public int ur = Canvas.KEY_NUM3; // 51
		public int dl = Canvas.KEY_NUM7; // 55
		public int dr = Canvas.KEY_NUM9; // 57
	}

	public static class Theme {
		public String bgTop = "#1E2235";
		public String bgBottom = "#141625";
		public String frameColor = "#8E35A8";
		public String accentColor = "#9C27B0";
		public String bgImage = "";

		void ensureDefaults() {
			if (bgTop == null || bgTop.isEmpty()) bgTop = "#1E2235";
			if (bgBottom == null || bgBottom.isEmpty()) bgBottom = "#141625";
			if (frameColor == null || frameColor.isEmpty()) frameColor = "#8E35A8";
			if (accentColor == null || accentColor.isEmpty()) accentColor = "#9C27B0";
			if (bgImage == null) bgImage = "";
		}
	}

	public static class ButtonConfig {
		public boolean visible = true;
		public String label = "";
		public int[] keys = new int[0];
		@Nullable
		public String longPress;

		public ButtonConfig() {
		}

		public ButtonConfig(boolean visible, String label, int[] keys, @Nullable String longPress) {
			this.visible = visible;
			this.label = label;
			this.keys = keys != null ? keys : new int[0];
			this.longPress = longPress;
		}
	}
}
