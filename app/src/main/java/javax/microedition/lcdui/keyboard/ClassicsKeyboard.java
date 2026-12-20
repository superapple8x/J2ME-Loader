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

import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.SparseArray;
import android.util.SparseIntArray;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;

import javax.microedition.lcdui.Canvas;
import javax.microedition.lcdui.graphics.CanvasWrapper;
import javax.microedition.lcdui.overlay.Overlay;
import javax.microedition.shell.MicroActivity;
import javax.microedition.util.ContextHolder;

import ru.playsoftware.j2meloader.config.ProfileModel;

/**
 * Modular Gameloft Classics-style overlay controller:
 * - Portrait control deck docked below the J2ME game canvas (zero overlap)
 * - Compact semi-transparent overlay fallback in landscape
 * - L / II (Pause/Menu) / R pill softkey bar
 * - 8-way polar D-Pad supporting arrows, numpad (2/4/6/8 + 1/3/7/9), or both
 * - Diamond A/B/X/Y action buttons with multi-touch pointerId tracking
 */
public class ClassicsKeyboard implements Overlay {
	private static final long[] REPEAT_INTERVALS = {200, 400, 128, 128, 128, 128, 128};
	private static final int INITIAL_REPEAT_DELAY_MS = 400;
	private static final int LONG_PRESS_MENU_DELAY_MS = 500;
	private static final int SHORT_TAP_RELEASE_DELAY_MS = 60;
	private static final int FEEDBACK_DURATION_MS = 35;
	private static final int DPAD_TICK_FEEDBACK_MS = 18;

	private static final int DIR_NONE = 0;
	private static final int DIR_UP = 1;
	private static final int DIR_UP_RIGHT = 2;
	private static final int DIR_RIGHT = 3;
	private static final int DIR_DOWN_RIGHT = 4;
	private static final int DIR_DOWN = 5;
	private static final int DIR_DOWN_LEFT = 6;
	private static final int DIR_LEFT = 7;
	private static final int DIR_UP_LEFT = 8;

	private static final int[] EMPTY_KEYS = new int[0];

	private static final int COLOR_DPAD_BASE = 0xFF1F2233;
	private static final int COLOR_DPAD_CROSS = 0xFF2D3148;
	private static final int COLOR_DPAD_CROSS_STROKE = 0xFF454B6B;
	private static final int COLOR_DPAD_CHEVRON = 0xFFAAB2D5;
	private static final int COLOR_DPAD_CHEVRON_ACTIVE = 0xFFFFFFFF;
	private static final int COLOR_PILL_BG = 0xFF2A2E45;
	private static final int COLOR_PILL_STROKE = 0xFF4D547A;
	private static final int COLOR_PILL_PRESSED = 0xFF5D3FD3;

	private static final int COLOR_BTN_A = 0xFF2ECC71;
	private static final int COLOR_BTN_B = 0xFFE74C3C;
	private static final int COLOR_BTN_X = 0xFF3498DB;
	private static final int COLOR_BTN_Y = 0xFFF1C40F;

	private final ProfileModel settings;
	private final HandlerThread handlerThread;
	private final Handler handler;
	private final Object keyLock = new Object();
	private final SparseArray<PointerTarget> activePointers = new SparseArray<>();
	private final SparseIntArray pressedKeyCounts = new SparseIntArray();
	private final Map<String, ActionButton> buttons = new LinkedHashMap<>();

	private final RectF screen = new RectF();
	private final RectF virtualScreen = new RectF();
	private final RectF controlZone = new RectF();
	private final RectF dpadTempRect = new RectF();

	// Paints
	private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Path chevronPath = new Path();
	private final Path crossPath = new Path();

	private ClassicsProfile profile;
	private Canvas target;
	private View overlayView;
	private boolean landscape;
	private boolean released;

	// D-Pad geometry & state
	private float dpadCx;
	private float dpadCy;
	private float dpadRadius;
	private float dpadDeadzone;
	private float dpadHitRadius;
	private volatile int dpadDirection = DIR_NONE;
	private volatile int[] dpadActiveKeys = EMPTY_KEYS;
	private int dpadRepeatCount;
	private int dpadPointerCount;

	// Diamond button hit radius
	private float actionButtonRadius;
	private float actionButtonHitRadius;
	private int themeBgTop;
	private int themeBgBottom;
	private int themeAccent;
	private float controlZoneTopLineY;

	private final Runnable dpadRepeatRunnable = new Runnable() {
		@Override
		public void run() {
			if (released || target == null || dpadDirection == DIR_NONE || dpadActiveKeys.length == 0) {
				dpadRepeatCount = 0;
				return;
			}
			for (int keyCode : dpadActiveKeys) {
				target.postKeyRepeated(keyCode);
			}
			long delay = dpadRepeatCount > 6 ? 80 : REPEAT_INTERVALS[dpadRepeatCount++];
			handler.postDelayed(this, delay);
		}
	};

	public ClassicsKeyboard(@NonNull ProfileModel settings) {
		this(settings, ClassicsProfile.createDefault());
	}

	public ClassicsKeyboard(@NonNull ProfileModel settings, @NonNull ClassicsProfile profile) {
		this.settings = settings;
		this.profile = profile;
		this.profile.ensureDefaults();

		strokePaint.setStyle(Paint.Style.STROKE);
		fillPaint.setStyle(Paint.Style.FILL);
		glowPaint.setStyle(Paint.Style.FILL);
		textPaint.setTextAlign(Paint.Align.CENTER);
		textPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));

		applyTheme();
		initButtons();

		handlerThread = new HandlerThread("ClassicsKeyboard");
		handlerThread.start();
		handler = new Handler(handlerThread.getLooper());
	}

	private void applyTheme() {
		themeBgTop = parseColor(profile.theme.bgTop, 0xFF1E2235);
		themeBgBottom = parseColor(profile.theme.bgBottom, 0xFF141625);
		themeAccent = parseColor(profile.theme.accentColor, 0xFF9C27B0);
	}

	private void initButtons() {
		buttons.clear();
		addButton(ClassicsProfile.BTN_L, false, COLOR_PILL_BG, COLOR_PILL_PRESSED);
		addButton(ClassicsProfile.BTN_PAUSE, true, COLOR_PILL_BG, themeAccent);
		addButton(ClassicsProfile.BTN_R, false, COLOR_PILL_BG, COLOR_PILL_PRESSED);
		addButton(ClassicsProfile.BTN_A, false, COLOR_BTN_A, brighten(COLOR_BTN_A));
		addButton(ClassicsProfile.BTN_B, false, COLOR_BTN_B, brighten(COLOR_BTN_B));
		addButton(ClassicsProfile.BTN_X, false, COLOR_BTN_X, brighten(COLOR_BTN_X));
		addButton(ClassicsProfile.BTN_Y, false, COLOR_BTN_Y, brighten(COLOR_BTN_Y));
	}

	private void addButton(String id, boolean isPauseButton, int baseColor, int pressedColor) {
		ClassicsProfile.ButtonConfig cfg = profile.getButton(id);
		ActionButton btn = new ActionButton(id, cfg, isPauseButton, baseColor, pressedColor);
		buttons.put(id, btn);
	}

	@NonNull
	public ClassicsProfile getProfile() {
		return profile;
	}

	public void setProfile(@NonNull ClassicsProfile profile) {
		cancel();
		this.profile = profile;
		this.profile.ensureDefaults();
		applyTheme();
		initButtons();
		if (!screen.isEmpty()) {
			layoutControls(screen.width(), screen.height());
		}
		if (target != null && target.isShown()) {
			target.updateSize();
		}
		invalidate();
	}

	public void setView(@Nullable View view) {
		this.overlayView = view;
	}

	public boolean isTouchMode() {
		return profile.isTouchMode();
	}

	public boolean shouldReserveBottom(float displayWidth, float displayHeight) {
		return profile.isGamepadMode() && displayHeight >= displayWidth;
	}

	/**
	 * Computes the portrait control deck height reserved below the J2ME game canvas.
	 * On 20:9 phones this fits a 3:4 game edge-to-edge across width with ~40% controls below.
	 */
	public float getControlZoneHeight(float displayWidth, float displayHeight) {
		if (!shouldReserveBottom(displayWidth, displayHeight)) {
			return 0f;
		}
		float minControls = Math.min(displayHeight * 0.36f, displayWidth * 0.85f);
		float idealControls = displayHeight - (displayWidth * 4f / 3f);
		float maxControls = displayHeight * 0.45f;
		return Math.max(minControls, Math.min(maxControls, Math.max(idealControls, displayHeight * 0.38f)));
	}

	public void release() {
		released = true;
		cancel();
		handler.removeCallbacksAndMessages(null);
		handlerThread.quitSafely();
	}

	@Override
	public void setTarget(Canvas canvas) {
		if (this.target != canvas) {
			cancel();
		}
		this.target = canvas;
	}

	@Override
	public void resize(RectF screen, float left, float top, float right, float bottom) {
		this.screen.set(screen);
		this.virtualScreen.set(left, top, right, bottom);
		layoutControls(screen.width(), screen.height());
		invalidate();
	}

	private void layoutControls(float w, float h) {
		if (w <= 0 || h <= 0) {
			return;
		}
		landscape = w > h;

		if (landscape) {
			controlZone.set(0, 0, w, h);
			controlZoneTopLineY = -1f;
			float pad = Math.min(w, h) * 0.04f;
			float barH = Math.max(h * 0.11f, 36f);
			float pillW = Math.min(w * 0.12f, barH * 2.2f);
			float pillGap = pillW * 0.2f;

			// Top-anchored softkey pills in landscape so they stay clear of thumb areas
			setPillRect(ClassicsProfile.BTN_L, pad, pad, pad + pillW, pad + barH);
			float pauseW = pillW * 0.85f;
			setPillRect(ClassicsProfile.BTN_PAUSE, (w - pauseW) * 0.5f, pad, (w + pauseW) * 0.5f, pad + barH);
			setPillRect(ClassicsProfile.BTN_R, w - pad - pillW, pad, w - pad, pad + barH);

			// Keep D-Pad and ABXY anchored to bottom corners
			float padSize = Math.min(h * 0.44f, w * 0.24f);
			dpadRadius = padSize * 0.5f;
			dpadDeadzone = dpadRadius * 0.22f;
			dpadHitRadius = dpadRadius * 1.25f;
			dpadCx = pad + dpadRadius + pillGap * 0.2f;
			dpadCy = h - pad - dpadRadius;

			float diamondSpread = dpadRadius * 0.66f;
			actionButtonRadius = dpadRadius * 0.36f;
			actionButtonHitRadius = actionButtonRadius * 1.28f;
			float abxyCx = w - pad - dpadRadius - pillGap * 0.2f;
			float abxyCy = dpadCy;
			layoutDiamond(abxyCx, abxyCy, diamondSpread);

			bgPaint.setShader(null);
			return;
		}

		// Portrait: docked control deck below the J2ME game canvas
		float controlH = getControlZoneHeight(w, h);
		float zoneTop = h - controlH;
		controlZone.set(0, zoneTop, w, h);
		controlZoneTopLineY = zoneTop;

		bgPaint.setShader(new LinearGradient(0, zoneTop, 0, h, themeBgTop, themeBgBottom, Shader.TileMode.CLAMP));

		float hPad = w * 0.045f;
		float topPad = Math.max(controlH * 0.035f, 8f);
		float bottomPad = Math.max(controlH * 0.055f, 12f);

		// Softkey bar: L / II / R
		float barH = Math.min(controlH * 0.145f, w * 0.12f);
		float barTop = zoneTop + topPad;
		float barBottom = barTop + barH;
		float usableW = w - hPad * 2f;
		float pillW = Math.min(usableW * 0.29f, barH * 2.75f);
		float pauseW = Math.min(usableW * 0.24f, barH * 2.1f);

		setPillRect(ClassicsProfile.BTN_L, hPad, barTop, hPad + pillW, barBottom);
		setPillRect(ClassicsProfile.BTN_PAUSE, (w - pauseW) * 0.5f, barTop, (w + pauseW) * 0.5f, barBottom);
		setPillRect(ClassicsProfile.BTN_R, w - hPad - pillW, barTop, w - hPad, barBottom);

		// Main control area below L / II / R
		float areaTop = barBottom + Math.max(controlH * 0.045f, 10f);
		float areaBottom = h - bottomPad;
		float areaH = Math.max(areaBottom - areaTop, 1f);
		float halfW = usableW * 0.5f;

		// Left half: 8-way D-Pad
		dpadCx = hPad + halfW * 0.48f;
		dpadCy = areaTop + areaH * 0.50f;
		dpadRadius = Math.min(halfW * 0.45f, areaH * 0.45f);
		dpadDeadzone = dpadRadius * 0.22f;
		dpadHitRadius = dpadRadius * 1.25f;

		// Right half: A / B / X / Y diamond
		float abxyCx = w - hPad - halfW * 0.48f;
		float abxyCy = dpadCy;
		float diamondSpread = Math.min(halfW * 0.29f, areaH * 0.29f);
		actionButtonRadius = Math.min(halfW * 0.175f, areaH * 0.175f);
		actionButtonHitRadius = actionButtonRadius * 1.24f;
		layoutDiamond(abxyCx, abxyCy, diamondSpread);
	}

	private void setPillRect(String id, float left, float top, float right, float bottom) {
		ActionButton btn = buttons.get(id);
		if (btn != null) {
			btn.rect.set(left, top, right, bottom);
			btn.isRound = false;
			btn.cx = btn.rect.centerX();
			btn.cy = btn.rect.centerY();
			btn.radius = Math.min(btn.rect.width(), btn.rect.height()) * 0.5f;
		}
	}

	private void layoutDiamond(float cx, float cy, float spread) {
		setCircleButton(ClassicsProfile.BTN_Y, cx, cy - spread);
		setCircleButton(ClassicsProfile.BTN_X, cx - spread, cy);
		setCircleButton(ClassicsProfile.BTN_B, cx + spread, cy);
		setCircleButton(ClassicsProfile.BTN_A, cx, cy + spread);
	}

	private void setCircleButton(String id, float cx, float cy) {
		ActionButton btn = buttons.get(id);
		if (btn != null) {
			btn.isRound = true;
			btn.cx = cx;
			btn.cy = cy;
			btn.radius = actionButtonRadius;
			btn.rect.set(cx - actionButtonRadius, cy - actionButtonRadius,
					cx + actionButtonRadius, cy + actionButtonRadius);
		}
	}

	@Override
	public void paint(CanvasWrapper g) {
		if (!profile.isGamepadMode() || screen.isEmpty()) {
			return;
		}
		android.graphics.Canvas c = g.getCanvas();
		if (c == null) {
			return;
		}

		if (!landscape) {
			c.drawRect(controlZone, bgPaint);
			if (controlZoneTopLineY >= 0f) {
				strokePaint.setStrokeWidth(Math.max(2f, screen.width() * 0.004f));
				strokePaint.setColor(themeAccent);
				c.drawLine(0, controlZoneTopLineY, screen.width(), controlZoneTopLineY, strokePaint);
			}
		}

		int overlayAlpha = landscape ? 175 : 255;

		drawDpad(c, overlayAlpha);
		for (ActionButton btn : buttons.values()) {
			if (btn.config.visible) {
				drawButton(c, btn, overlayAlpha);
			}
		}
	}

	private void drawDpad(android.graphics.Canvas c, int alpha) {
		float r = dpadRadius;
		float armHalf = r * 0.34f;
		float corner = r * 0.12f;

		// Subtle recessed circular plate behind cross
		fillPaint.setColor(withAlpha(COLOR_DPAD_BASE, landscape ? (int) (alpha * 0.65f) : alpha));
		c.drawCircle(dpadCx, dpadCy, r * 1.04f, fillPaint);

		strokePaint.setStrokeWidth(Math.max(2f, r * 0.025f));
		strokePaint.setColor(withAlpha(COLOR_DPAD_CROSS_STROKE, alpha));
		c.drawCircle(dpadCx, dpadCy, r * 1.04f, strokePaint);

		// Cross arms (horizontal + vertical rounded rects merged via path)
		crossPath.reset();
		dpadTempRect.set(dpadCx - armHalf, dpadCy - r * 0.94f, dpadCx + armHalf, dpadCy + r * 0.94f);
		crossPath.addRoundRect(dpadTempRect, corner, corner, Path.Direction.CW);
		dpadTempRect.set(dpadCx - r * 0.94f, dpadCy - armHalf, dpadCx + r * 0.94f, dpadCy + armHalf);
		crossPath.addRoundRect(dpadTempRect, corner, corner, Path.Direction.CW);

		fillPaint.setColor(withAlpha(COLOR_DPAD_CROSS, alpha));
		c.drawPath(crossPath, fillPaint);
		strokePaint.setColor(withAlpha(COLOR_DPAD_CROSS_STROKE, alpha));
		c.drawPath(crossPath, strokePaint);

		// Recessed center dimple
		fillPaint.setColor(withAlpha(COLOR_DPAD_BASE, alpha));
		c.drawCircle(dpadCx, dpadCy, armHalf * 0.65f, fillPaint);

		// Highlight active cardinal/diagonal direction(s)
		boolean upActive = isUp(dpadDirection);
		boolean downActive = isDown(dpadDirection);
		boolean leftActive = isLeft(dpadDirection);
		boolean rightActive = isRight(dpadDirection);

		float activeOffset = r * 0.62f;
		float glowR = armHalf * 0.85f;
		glowPaint.setColor(withAlpha(themeAccent, landscape ? 170 : 190));

		if (upActive) {
			c.drawCircle(dpadCx, dpadCy - activeOffset, glowR, glowPaint);
		}
		if (downActive) {
			c.drawCircle(dpadCx, dpadCy + activeOffset, glowR, glowPaint);
		}
		if (leftActive) {
			c.drawCircle(dpadCx - activeOffset, dpadCy, glowR, glowPaint);
		}
		if (rightActive) {
			c.drawCircle(dpadCx + activeOffset, dpadCy, glowR, glowPaint);
		}

		// Diagonal corner dots when diagonals are enabled
		if (profile.dpad.diagonals) {
			float diagOffset = r * 0.64f;
			float diagDotR = r * 0.08f;
			drawDiagIndicator(c, dpadCx - diagOffset, dpadCy - diagOffset, diagDotR, dpadDirection == DIR_UP_LEFT, alpha);
			drawDiagIndicator(c, dpadCx + diagOffset, dpadCy - diagOffset, diagDotR, dpadDirection == DIR_UP_RIGHT, alpha);
			drawDiagIndicator(c, dpadCx - diagOffset, dpadCy + diagOffset, diagDotR, dpadDirection == DIR_DOWN_LEFT, alpha);
			drawDiagIndicator(c, dpadCx + diagOffset, dpadCy + diagOffset, diagDotR, dpadDirection == DIR_DOWN_RIGHT, alpha);
		}

		// Directional chevrons
		float chevDist = r * 0.64f;
		float chevSize = r * 0.14f;
		drawChevron(c, dpadCx, dpadCy - chevDist, chevSize, -90f, upActive, alpha);
		drawChevron(c, dpadCx, dpadCy + chevDist, chevSize, 90f, downActive, alpha);
		drawChevron(c, dpadCx - chevDist, dpadCy, chevSize, 180f, leftActive, alpha);
		drawChevron(c, dpadCx + chevDist, dpadCy, chevSize, 0f, rightActive, alpha);
	}

	private void drawDiagIndicator(android.graphics.Canvas c, float x, float y, float r, boolean active, int alpha) {
		if (active) {
			fillPaint.setColor(withAlpha(themeAccent, alpha));
			c.drawCircle(x, y, r * 2.2f, fillPaint);
			fillPaint.setColor(withAlpha(COLOR_DPAD_CHEVRON_ACTIVE, alpha));
			c.drawCircle(x, y, r * 1.15f, fillPaint);
		} else {
			fillPaint.setColor(withAlpha(COLOR_DPAD_CHEVRON, (int) (alpha * 0.35f)));
			c.drawCircle(x, y, r, fillPaint);
		}
	}

	private void drawChevron(android.graphics.Canvas c, float cx, float cy, float size, float angleDeg, boolean active, int alpha) {
		c.save();
		c.translate(cx, cy);
		c.rotate(angleDeg);
		chevronPath.reset();
		chevronPath.moveTo(size * 0.7f, 0);
		chevronPath.lineTo(-size * 0.55f, -size * 0.75f);
		chevronPath.lineTo(-size * 0.55f, size * 0.75f);
		chevronPath.close();
		fillPaint.setColor(withAlpha(active ? COLOR_DPAD_CHEVRON_ACTIVE : COLOR_DPAD_CHEVRON, alpha));
		c.drawPath(chevronPath, fillPaint);
		c.restore();
	}

	private void drawButton(android.graphics.Canvas c, ActionButton btn, int alpha) {
		if (btn.isRound) {
			float r = btn.pressed ? btn.radius * 0.93f : btn.radius;
			// Outer shadow ring
			fillPaint.setColor(withAlpha(0xFF000000, (int) (alpha * 0.38f)));
			c.drawCircle(btn.cx, btn.cy + r * 0.1f, r * 1.03f, fillPaint);

			// Main button body
			int bodyColor = btn.pressed ? btn.pressedColor : btn.baseColor;
			fillPaint.setColor(withAlpha(bodyColor, alpha));
			c.drawCircle(btn.cx, btn.cy, r, fillPaint);

			// Subtle top bevel highlight
			fillPaint.setColor(withAlpha(0xFFFFFFFF, btn.pressed ? 55 : 42));
			c.drawCircle(btn.cx, btn.cy - r * 0.2f, r * 0.65f, fillPaint);

			// Crisp outline
			strokePaint.setStrokeWidth(Math.max(2f, r * 0.07f));
			strokePaint.setColor(withAlpha(btn.pressed ? 0xFFFFFFFF : 0x66FFFFFF, alpha));
			c.drawCircle(btn.cx, btn.cy, r, strokePaint);

			// Label
			String label = btn.config.label != null ? btn.config.label : btn.id;
			textPaint.setTextSize(r * (label.length() > 1 ? 0.68f : 0.92f));
			textPaint.setColor(withAlpha(0xFFFFFFFF, alpha));
			float textY = btn.cy - (textPaint.descent() + textPaint.ascent()) * 0.5f;
			c.drawText(label, btn.cx, textY, textPaint);
		} else {
			// Pill softkey (L / II / R)
			float corner = btn.rect.height() * 0.5f;
			int bodyColor = btn.pressed ? btn.pressedColor : btn.baseColor;
			fillPaint.setColor(withAlpha(bodyColor, alpha));
			c.drawRoundRect(btn.rect, corner, corner, fillPaint);

			strokePaint.setStrokeWidth(Math.max(2f, btn.rect.height() * 0.055f));
			strokePaint.setColor(withAlpha(btn.pressed ? 0xFFFFFFFF : COLOR_PILL_STROKE, alpha));
			c.drawRoundRect(btn.rect, corner, corner, strokePaint);

			String label = btn.config.label != null ? btn.config.label : btn.id;
			textPaint.setTextSize(btn.rect.height() * 0.44f);
			textPaint.setColor(withAlpha(0xFFFFFFFF, alpha));
			float textY = btn.rect.centerY() - (textPaint.descent() + textPaint.ascent()) * 0.5f;
			c.drawText(label, btn.rect.centerX(), textY, textPaint);
		}
	}

	@Override
	public boolean pointerPressed(int pointer, float x, float y) {
		if (!profile.isGamepadMode()) {
			return false;
		}
		// 1. Check softkey & diamond buttons first
		ActionButton hitBtn = findButtonAt(x, y);
		if (hitBtn != null) {
			vibrate(FEEDBACK_DURATION_MS);
			hitBtn.onDown();
			activePointers.put(pointer, new ButtonTarget(hitBtn));
			invalidate();
			return true;
		}

		// 2. Check D-Pad
		if (isWithinDpad(x, y, 1.0f)) {
			DpadTarget dt = new DpadTarget();
			dpadPointerCount++;
			activePointers.put(pointer, dt);
			int dir = computeDpadDirection(x, y);
			dt.direction = dir;
			if (dir != DIR_NONE) {
				vibrate(FEEDBACK_DURATION_MS);
			}
			applyDpadDirection(dir);
			invalidate();
			return true;
		}

		return false;
	}

	@Override
	public boolean pointerDragged(int pointer, float x, float y) {
		if (!profile.isGamepadMode()) {
			return false;
		}
		PointerTarget pt = activePointers.get(pointer);
		if (pt == null) {
			// If a finger started in the dead space of the control deck and slides onto a control, engage it
			if (!landscape && controlZone.contains(x, y)) {
				return pointerPressed(pointer, x, y);
			}
			return false;
		}

		if (pt instanceof DpadTarget dt) {
			// Hysteresis factor while already dragging on the D-Pad keeps thumb sliding reliable
			int newDir = isWithinDpad(x, y, 1.45f) ? computeDpadDirection(x, y) : DIR_NONE;
			if (newDir != dt.direction) {
				dt.direction = newDir;
				if (newDir != DIR_NONE) {
					vibrate(DPAD_TICK_FEEDBACK_MS);
				}
				applyDpadDirection(newDir);
				invalidate();
			}
			return true;
		}

		if (pt instanceof ButtonTarget bt) {
			ActionButton current = bt.button;
			if (hitTestButton(current, x, y)) {
				return true;
			}
			// Pause button cancels cleanly when finger slides off so it never triggers menu accidentally
			if (current.isPauseButton) {
				current.onCancel();
				activePointers.remove(pointer);
				invalidate();
				return true;
			}
			// For A/B/X/Y/L/R: smoothly switch if slid onto another button
			ActionButton next = findButtonAt(x, y);
			current.onUp();
			if (next != null) {
				vibrate(DPAD_TICK_FEEDBACK_MS);
				next.onDown();
				bt.button = next;
			} else {
				activePointers.remove(pointer);
			}
			invalidate();
			return true;
		}
		return false;
	}

	@Override
	public boolean pointerReleased(int pointer, float x, float y) {
		if (!profile.isGamepadMode()) {
			return false;
		}
		PointerTarget pt = activePointers.get(pointer);
		if (pt == null) {
			return false;
		}
		activePointers.remove(pointer);
		if (pt instanceof DpadTarget) {
			dpadPointerCount = Math.max(0, dpadPointerCount - 1);
			if (dpadPointerCount == 0) {
				applyDpadDirection(DIR_NONE);
			}
		} else if (pt instanceof ButtonTarget bt) {
			bt.button.onUp();
		}
		invalidate();
		return true;
	}

	@Override
	public void show() {
		// Control deck stays visible; nothing to fade in.
	}

	@Override
	public void hide() {
		// Control deck stays visible; never auto-hides over gameplay.
	}

	@Override
	public void cancel() {
		activePointers.clear();
		dpadPointerCount = 0;
		handler.removeCallbacks(dpadRepeatRunnable);
		dpadDirection = DIR_NONE;
		dpadRepeatCount = 0;
		for (int code : dpadActiveKeys) {
			releaseKey(code);
		}
		dpadActiveKeys = EMPTY_KEYS;
		for (ActionButton btn : buttons.values()) {
			btn.onCancel();
		}
		// Safety release for any lingering pressed keys
		synchronized (keyLock) {
			if (target != null) {
				for (int i = 0; i < pressedKeyCounts.size(); i++) {
					int code = pressedKeyCounts.keyAt(i);
					if (pressedKeyCounts.valueAt(i) > 0) {
						target.postKeyReleased(code);
					}
				}
			}
			pressedKeyCounts.clear();
		}
		invalidate();
	}

	@Override
	public boolean keyPressed(int keyCode) {
		return false;
	}

	@Override
	public boolean keyRepeated(int keyCode) {
		return false;
	}

	@Override
	public boolean keyReleased(int keyCode) {
		return false;
	}

	@Nullable
	private ActionButton findButtonAt(float x, float y) {
		ActionButton bestRound = null;
		float bestDistSq = Float.MAX_VALUE;
		for (ActionButton btn : buttons.values()) {
			if (!btn.config.visible) {
				continue;
			}
			if (!btn.isRound) {
				float pad = btn.rect.height() * 0.25f;
				if (x >= btn.rect.left - pad && x <= btn.rect.right + pad
						&& y >= btn.rect.top - pad && y <= btn.rect.bottom + pad) {
					return btn;
				}
			} else {
				float dx = x - btn.cx;
				float dy = y - btn.cy;
				float distSq = dx * dx + dy * dy;
				float hitR = actionButtonHitRadius;
				if (distSq <= hitR * hitR && distSq < bestDistSq) {
					bestDistSq = distSq;
					bestRound = btn;
				}
			}
		}
		return bestRound;
	}

	private boolean hitTestButton(ActionButton btn, float x, float y) {
		if (!btn.config.visible) {
			return false;
		}
		if (!btn.isRound) {
			float pad = btn.rect.height() * 0.25f;
			return x >= btn.rect.left - pad && x <= btn.rect.right + pad
					&& y >= btn.rect.top - pad && y <= btn.rect.bottom + pad;
		}
		float dx = x - btn.cx;
		float dy = y - btn.cy;
		float hitR = actionButtonHitRadius * 1.12f;
		return dx * dx + dy * dy <= hitR * hitR;
	}

	private boolean isWithinDpad(float x, float y, float radiusScale) {
		float dx = x - dpadCx;
		float dy = y - dpadCy;
		float hitR = dpadHitRadius * radiusScale;
		return dx * dx + dy * dy <= hitR * hitR;
	}

	private int computeDpadDirection(float x, float y) {
		float dx = x - dpadCx;
		float dy = y - dpadCy;
		float dist = (float) Math.hypot(dx, dy);
		if (dist < dpadDeadzone) {
			return DIR_NONE;
		}
		double deg = Math.toDegrees(Math.atan2(dy, dx));
		if (profile.dpad.diagonals) {
			if (deg >= -22.5 && deg < 22.5) return DIR_RIGHT;
			if (deg >= 22.5 && deg < 67.5) return DIR_DOWN_RIGHT;
			if (deg >= 67.5 && deg < 112.5) return DIR_DOWN;
			if (deg >= 112.5 && deg < 157.5) return DIR_DOWN_LEFT;
			if (deg >= -67.5 && deg < -22.5) return DIR_UP_RIGHT;
			if (deg >= -112.5 && deg < -67.5) return DIR_UP;
			if (deg >= -157.5 && deg < -112.5) return DIR_UP_LEFT;
			return DIR_LEFT;
		} else {
			if (deg >= -45.0 && deg < 45.0) return DIR_RIGHT;
			if (deg >= 45.0 && deg < 135.0) return DIR_DOWN;
			if (deg >= -135.0 && deg < -45.0) return DIR_UP;
			return DIR_LEFT;
		}
	}

	private void applyDpadDirection(int newDir) {
		if (newDir == dpadDirection) {
			return;
		}
		int[] oldKeys = dpadActiveKeys;
		int[] newKeys = resolveDpadKeys(newDir);

		handler.removeCallbacks(dpadRepeatRunnable);
		dpadRepeatCount = 0;
		dpadDirection = newDir;
		dpadActiveKeys = newKeys;

		// Press newly active keys first so shared keys (e.g. UP -> UP_RIGHT) stay continuously held
		for (int key : newKeys) {
			if (!containsKey(oldKeys, key)) {
				pressKey(key);
			}
		}
		for (int key : oldKeys) {
			if (!containsKey(newKeys, key)) {
				releaseKey(key);
			}
		}

		if (newKeys.length > 0 && target != null) {
			handler.postDelayed(dpadRepeatRunnable, INITIAL_REPEAT_DELAY_MS);
		}
	}

	private int[] resolveDpadKeys(int dir) {
		if (dir == DIR_NONE) {
			return EMPTY_KEYS;
		}
		String mode = profile.dpad.mode;
		boolean arrows = ClassicsProfile.DPAD_ARROWS.equals(mode) || ClassicsProfile.DPAD_BOTH.equals(mode);
		boolean numpad = ClassicsProfile.DPAD_NUMPAD.equals(mode) || ClassicsProfile.DPAD_BOTH.equals(mode);
		ClassicsProfile.DiagonalKeyCodes diag = profile.dpad.diagonalKeyCodes;

		int[] buf = new int[4];
		int count = 0;
		switch (dir) {
			case DIR_UP:
				if (arrows) buf[count++] = Canvas.KEY_UP;
				if (numpad) buf[count++] = Canvas.KEY_NUM2;
				break;
			case DIR_DOWN:
				if (arrows) buf[count++] = Canvas.KEY_DOWN;
				if (numpad) buf[count++] = Canvas.KEY_NUM8;
				break;
			case DIR_LEFT:
				if (arrows) buf[count++] = Canvas.KEY_LEFT;
				if (numpad) buf[count++] = Canvas.KEY_NUM4;
				break;
			case DIR_RIGHT:
				if (arrows) buf[count++] = Canvas.KEY_RIGHT;
				if (numpad) buf[count++] = Canvas.KEY_NUM6;
				break;
			case DIR_UP_LEFT:
				if (arrows) {
					buf[count++] = Canvas.KEY_UP;
					buf[count++] = Canvas.KEY_LEFT;
				}
				if (numpad) buf[count++] = diag.ul;
				break;
			case DIR_UP_RIGHT:
				if (arrows) {
					buf[count++] = Canvas.KEY_UP;
					buf[count++] = Canvas.KEY_RIGHT;
				}
				if (numpad) buf[count++] = diag.ur;
				break;
			case DIR_DOWN_LEFT:
				if (arrows) {
					buf[count++] = Canvas.KEY_DOWN;
					buf[count++] = Canvas.KEY_LEFT;
				}
				if (numpad) buf[count++] = diag.dl;
				break;
			case DIR_DOWN_RIGHT:
				if (arrows) {
					buf[count++] = Canvas.KEY_DOWN;
					buf[count++] = Canvas.KEY_RIGHT;
				}
				if (numpad) buf[count++] = diag.dr;
				break;
		}
		if (count == 0) {
			return EMPTY_KEYS;
		}
		int[] out = new int[count];
		System.arraycopy(buf, 0, out, 0, count);
		return out;
	}

	private void pressKey(int keyCode) {
		boolean shouldSend;
		synchronized (keyLock) {
			int count = pressedKeyCounts.get(keyCode, 0);
			pressedKeyCounts.put(keyCode, count + 1);
			shouldSend = count == 0;
		}
		if (shouldSend && target != null) {
			target.postKeyPressed(keyCode);
		}
	}

	private void releaseKey(int keyCode) {
		boolean shouldSend;
		synchronized (keyLock) {
			int count = pressedKeyCounts.get(keyCode, 0);
			if (count <= 1) {
				pressedKeyCounts.delete(keyCode);
				shouldSend = count == 1;
			} else {
				pressedKeyCounts.put(keyCode, count - 1);
				shouldSend = false;
			}
		}
		if (shouldSend && target != null) {
			target.postKeyReleased(keyCode);
		}
	}

	private static boolean containsKey(int[] keys, int targetKey) {
		for (int k : keys) {
			if (k == targetKey) return true;
		}
		return false;
	}

	private void vibrate(int durationMs) {
		if (settings.vkFeedback) {
			ContextHolder.vibrateKey(durationMs);
		}
	}

	private void invalidate() {
		if (overlayView != null) {
			overlayView.postInvalidate();
		}
	}

	private static boolean isUp(int dir) {
		return dir == DIR_UP || dir == DIR_UP_LEFT || dir == DIR_UP_RIGHT;
	}

	private static boolean isDown(int dir) {
		return dir == DIR_DOWN || dir == DIR_DOWN_LEFT || dir == DIR_DOWN_RIGHT;
	}

	private static boolean isLeft(int dir) {
		return dir == DIR_LEFT || dir == DIR_UP_LEFT || dir == DIR_DOWN_LEFT;
	}

	private static boolean isRight(int dir) {
		return dir == DIR_RIGHT || dir == DIR_UP_RIGHT || dir == DIR_DOWN_RIGHT;
	}

	private static int parseColor(String hex, int fallback) {
		try {
			return Color.parseColor(hex);
		} catch (Exception ignored) {
			return fallback;
		}
	}

	private static int withAlpha(int color, int alpha) {
		return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
	}

	private static int brighten(int color) {
		float[] hsv = new float[3];
		Color.colorToHSV(color, hsv);
		hsv[1] = Math.max(0f, hsv[1] * 0.72f);
		hsv[2] = Math.min(1f, hsv[2] * 1.25f);
		return Color.HSVToColor(hsv);
	}

	private interface PointerTarget {
	}

	private static final class DpadTarget implements PointerTarget {
		int direction = DIR_NONE;
	}

	private static final class ButtonTarget implements PointerTarget {
		ActionButton button;

		ButtonTarget(ActionButton button) {
			this.button = button;
		}
	}

	private final class ActionButton implements Runnable {
		final String id;
		final ClassicsProfile.ButtonConfig config;
		final boolean isPauseButton;
		final int baseColor;
		final int pressedColor;
		final RectF rect = new RectF();

		boolean isRound;
		float cx;
		float cy;
		float radius;

		boolean pressed;
		boolean longPressFired;
		int repeatCount;

		private final Runnable longPressRunnable = () -> {
			if (!pressed || released) {
				return;
			}
			longPressFired = true;
			vibrate(FEEDBACK_DURATION_MS);
			openEmulatorMenu();
		};

		ActionButton(String id, ClassicsProfile.ButtonConfig config, boolean isPauseButton, int baseColor, int pressedColor) {
			this.id = id;
			this.config = config;
			this.isPauseButton = isPauseButton;
			this.baseColor = baseColor;
			this.pressedColor = pressedColor;
		}

		void onDown() {
			pressed = true;
			longPressFired = false;
			repeatCount = 0;

			if (isPauseButton) {
				handler.postDelayed(longPressRunnable, LONG_PRESS_MENU_DELAY_MS);
				return;
			}
			for (int keyCode : config.keys) {
				pressKey(keyCode);
			}
			if (config.keys.length > 0 && target != null) {
				handler.postDelayed(this, INITIAL_REPEAT_DELAY_MS);
			}
		}

		void onUp() {
			if (!pressed) {
				return;
			}
			pressed = false;
			handler.removeCallbacks(this);
			handler.removeCallbacks(longPressRunnable);
			repeatCount = 0;

			if (isPauseButton) {
				if (!longPressFired) {
					if (config.keys.length > 0 && target != null) {
						final int[] tapKeys = config.keys.clone();
						for (int keyCode : tapKeys) {
							pressKey(keyCode);
						}
						handler.postDelayed(() -> {
							for (int keyCode : tapKeys) {
								releaseKey(keyCode);
							}
						}, SHORT_TAP_RELEASE_DELAY_MS);
					} else {
						openEmulatorMenu();
					}
				}
				longPressFired = false;
				return;
			}

			for (int keyCode : config.keys) {
				releaseKey(keyCode);
			}
		}

		void onCancel() {
			if (!pressed) {
				return;
			}
			pressed = false;
			longPressFired = false;
			repeatCount = 0;
			handler.removeCallbacks(this);
			handler.removeCallbacks(longPressRunnable);
			if (!isPauseButton) {
				for (int keyCode : config.keys) {
					releaseKey(keyCode);
				}
			}
		}

		@Override
		public void run() {
			if (released || !pressed || target == null) {
				repeatCount = 0;
				return;
			}
			for (int keyCode : config.keys) {
				target.postKeyRepeated(keyCode);
			}
			long delay = repeatCount > 6 ? 80 : REPEAT_INTERVALS[repeatCount++];
			handler.postDelayed(this, delay);
		}

		private void openEmulatorMenu() {
			MicroActivity activity = ContextHolder.getActivity();
			if (activity != null) {
				activity.runOnUiThread(activity::openOptionsMenu);
			}
		}
	}
}
