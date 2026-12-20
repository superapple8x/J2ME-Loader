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

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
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

import java.io.File;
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

	private static final int COLOR_DPAD_BASE = 0xFF1A1D2C;
	private static final int COLOR_DPAD_RING = 0xFF39405E;
	private static final int COLOR_DPAD_CROSS_TOP = 0xFF414866;
	private static final int COLOR_DPAD_CROSS_BOTTOM = 0xFF23273A;
	private static final int COLOR_DPAD_CROSS_STROKE = 0xFF565E84;
	private static final int COLOR_DPAD_CHEVRON = 0xFFB5BDE0;
	private static final int COLOR_DPAD_CHEVRON_SHADOW = 0xFF121420;
	private static final int COLOR_DPAD_CHEVRON_ACTIVE = 0xFFFFFFFF;
	private static final int COLOR_PILL_TOP = 0xFF3B415E;
	private static final int COLOR_PILL_BOTTOM = 0xFF22263A;
	private static final int COLOR_PILL_STROKE = 0xFF5C648D;
	private static final int COLOR_PILL_PRESSED = 0xFF6A48E8;
	private static final int COLOR_POD_BG = 0x5A111422;
	private static final int COLOR_POD_STROKE = 0x38FFFFFF;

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
	private final RectF frameInnerRect = new RectF();
	private final RectF frameOuterRect = new RectF();
	private final RectF frameShadowRect = new RectF();
	private final RectF dpadTempRect = new RectF();
	private final RectF tempOvalRect = new RectF();
	private final Matrix bgMatrix = new Matrix();

	// Paints
	private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint bgBitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
	private final Paint deckTintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint framePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint dpadCrossPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
	private final Path chevronPath = new Path();
	private final Path crossPath = new Path();
	private final Path backdropCutoutPath = new Path();
	private final Path bezelPath = new Path();

	private ClassicsProfile profile;
	private File appDir;
	private Canvas target;
	private View overlayView;
	private Bitmap bgBitmap;
	private String loadedBgImage = "";
	private boolean landscape;
	private boolean released;

	// Safe area insets (display cutouts / system bars)
	private float safeLeft;
	private float safeTop;
	private float safeRight;
	private float safeBottom;

	// Frame metrics
	private float frameCornerRadius;
	private float frameThickness;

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
	private float abxyCenterX;
	private float abxyCenterY;
	private float abxyPodRadius;
	private int themeBgTop;
	private int themeBgBottom;
	private int themeFrameColor;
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
		this(settings, ClassicsProfile.createDefault(), null);
	}

	public ClassicsKeyboard(@NonNull ProfileModel settings, @NonNull ClassicsProfile profile) {
		this(settings, profile, null);
	}

	public ClassicsKeyboard(@NonNull ProfileModel settings,
							@NonNull ClassicsProfile profile,
							@Nullable File appDir) {
		this.settings = settings;
		this.profile = profile;
		this.appDir = appDir;
		this.profile.ensureDefaults();

		strokePaint.setStyle(Paint.Style.STROKE);
		fillPaint.setStyle(Paint.Style.FILL);
		glowPaint.setStyle(Paint.Style.FILL);
		sheenPaint.setStyle(Paint.Style.FILL);
		framePaint.setStyle(Paint.Style.FILL);
		deckTintPaint.setStyle(Paint.Style.FILL);
		dpadCrossPaint.setStyle(Paint.Style.FILL);
		textPaint.setTextAlign(Paint.Align.CENTER);
		textPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));

		applyTheme();
		initButtons();

		handlerThread = new HandlerThread("ClassicsKeyboard");
		handlerThread.start();
		handler = new Handler(handlerThread.getLooper());
	}

	public void setAppDir(@Nullable File appDir) {
		this.appDir = appDir;
		reloadBackgroundBitmap();
		invalidate();
	}

	public int getThemeBgTop() {
		return themeBgTop;
	}

	public int getThemeBgBottom() {
		return themeBgBottom;
	}

	private void applyTheme() {
		themeBgTop = parseColor(profile.theme.bgTop, 0xFF1E2235);
		themeBgBottom = parseColor(profile.theme.bgBottom, 0xFF141625);
		themeFrameColor = parseColor(profile.theme.frameColor, 0xFF8E35A8);
		themeAccent = parseColor(profile.theme.accentColor, 0xFF9C27B0);
		reloadBackgroundBitmap();
	}

	private void reloadBackgroundBitmap() {
		String requested = profile.theme.bgImage != null ? profile.theme.bgImage.trim() : "";
		if (requested.equals(loadedBgImage)) {
			return;
		}
		if (bgBitmap != null) {
			bgBitmap.recycle();
			bgBitmap = null;
		}
		loadedBgImage = requested;
		if (!requested.isEmpty()) {
			bgBitmap = ClassicsProfileManager.loadBackgroundBitmap(requested, settings, appDir);
		}
		updateBackgroundMatrix();
	}

	private void updateBackgroundMatrix() {
		if (bgBitmap == null || screen.isEmpty()) {
			return;
		}
		float bw = bgBitmap.getWidth();
		float bh = bgBitmap.getHeight();
		float sw = screen.width();
		float sh = screen.height();
		if (bw <= 0 || bh <= 0 || sw <= 0 || sh <= 0) {
			return;
		}
		float scale = Math.max(sw / bw, sh / bh);
		float dx = (sw - bw * scale) * 0.5f;
		float dy = (sh - bh * scale) * 0.5f;
		bgMatrix.reset();
		bgMatrix.setScale(scale, scale);
		bgMatrix.postTranslate(dx, dy);
	}

	private void initButtons() {
		buttons.clear();
		addButton(ClassicsProfile.BTN_L, false, COLOR_PILL_BOTTOM, COLOR_PILL_PRESSED);
		addButton(ClassicsProfile.BTN_PAUSE, true, COLOR_PILL_BOTTOM, themeAccent);
		addButton(ClassicsProfile.BTN_R, false, COLOR_PILL_BOTTOM, COLOR_PILL_PRESSED);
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

	public void setSafeInsets(float left, float top, float right, float bottom) {
		if (left == safeLeft && top == safeTop && right == safeRight && bottom == safeBottom) {
			return;
		}
		safeLeft = Math.max(0f, left);
		safeTop = Math.max(0f, top);
		safeRight = Math.max(0f, right);
		safeBottom = Math.max(0f, bottom);
		if (!screen.isEmpty()) {
			layoutControls(screen.width(), screen.height());
		}
		if (target != null && target.isShown()) {
			target.updateSize();
		}
		invalidate();
	}

	public boolean isTouchMode() {
		return profile.isTouchMode();
	}

	public boolean shouldReserveBottom(float displayWidth, float displayHeight) {
		return profile.isGamepadMode() && displayHeight >= displayWidth;
	}

	/**
	 * Returns {left, top, right, bottom} margins around the portrait J2ME viewport so the
	 * rounded colored bezel floats cleanly over the full-screen gradient / PNG skin.
	 */
	@NonNull
	public float[] getFrameInsets(float displayWidth, float displayHeight) {
		if (!shouldReserveBottom(displayWidth, displayHeight)) {
			return new float[]{0f, 0f, 0f, 0f};
		}
		float thickness = computeFrameThickness(displayWidth);
		float sideMargin = Math.max(displayWidth * 0.025f, 10f);
		float topMargin = Math.max(displayWidth * 0.022f, 10f);
		float seamGap = Math.max(displayWidth * 0.020f, 8f);
		return new float[]{
				safeLeft + sideMargin + thickness,
				safeTop + topMargin + thickness,
				safeRight + sideMargin + thickness,
				seamGap + thickness
		};
	}

	private float computeFrameThickness(float displayWidth) {
		return Math.max(Math.min(displayWidth * 0.020f, 20f), 8f);
	}

	/**
	 * Computes the portrait control deck height reserved below the J2ME game canvas.
	 * On 20:9 phones this fits a framed 3:4 game comfortably across width with ~40% controls below.
	 */
	public float getControlZoneHeight(float displayWidth, float displayHeight) {
		if (!shouldReserveBottom(displayWidth, displayHeight)) {
			return 0f;
		}
		float[] insets = getFrameInsets(displayWidth, displayHeight);
		float availW = Math.max(1f, displayWidth - insets[0] - insets[2]);
		float idealGameSpan = availW * 4f / 3f + insets[1] + insets[3];
		float idealControls = displayHeight - idealGameSpan;
		float minControls = Math.min(displayHeight * 0.35f, displayWidth * 0.82f) + safeBottom * 0.6f;
		float maxControls = displayHeight * 0.48f;
		return Math.max(minControls, Math.min(maxControls, Math.max(idealControls, displayHeight * 0.37f)));
	}

	public void release() {
		released = true;
		cancel();
		handler.removeCallbacksAndMessages(null);
		handlerThread.quitSafely();
		if (bgBitmap != null) {
			bgBitmap.recycle();
			bgBitmap = null;
		}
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
		updateBackgroundMatrix();

		if (landscape) {
			controlZone.set(0, 0, w, h);
			controlZoneTopLineY = -1f;
			backdropCutoutPath.reset();
			bezelPath.reset();
			bgPaint.setShader(null);
			deckTintPaint.setShader(null);
			framePaint.setShader(null);

			float pad = Math.min(w, h) * 0.036f;
			float leftEdge = safeLeft + pad;
			float rightEdge = w - safeRight - pad;
			float topEdge = safeTop + pad;
			float bottomEdge = h - safeBottom - pad;

			float barH = Math.max(Math.min(h * 0.115f, 96f), 42f);
			float pillW = Math.min((rightEdge - leftEdge) * 0.135f, barH * 2.25f);
			float pauseW = Math.min(pillW * 0.82f, barH * 1.85f);

			// Top-anchored softkey pills respecting cutouts
			setPillRect(ClassicsProfile.BTN_L, leftEdge, topEdge, leftEdge + pillW, topEdge + barH);
			float centerMid = (leftEdge + rightEdge) * 0.5f;
			setPillRect(ClassicsProfile.BTN_PAUSE, centerMid - pauseW * 0.5f, topEdge, centerMid + pauseW * 0.5f, topEdge + barH);
			setPillRect(ClassicsProfile.BTN_R, rightEdge - pillW, topEdge, rightEdge, topEdge + barH);

			// Compact D-Pad and ABXY anchored to bottom safe corners
			float availH = Math.max(1f, bottomEdge - topEdge - barH);
			float padSize = Math.min(availH * 0.58f, Math.min(h * 0.44f, (rightEdge - leftEdge) * 0.23f));
			dpadRadius = padSize * 0.5f;
			dpadDeadzone = dpadRadius * 0.22f;
			dpadHitRadius = dpadRadius * 1.25f;
			dpadCx = leftEdge + dpadRadius * 1.06f;
			dpadCy = bottomEdge - dpadRadius * 1.04f;
			updateDpadShader();

			float diamondSpread = dpadRadius * 0.68f;
			actionButtonRadius = dpadRadius * 0.36f;
			actionButtonHitRadius = actionButtonRadius * 1.28f;
			abxyCenterX = rightEdge - dpadRadius * 1.06f;
			abxyCenterY = dpadCy;
			abxyPodRadius = dpadRadius * 1.16f;
			layoutDiamond(abxyCenterX, abxyCenterY, diamondSpread);
			return;
		}

		// Portrait: full-screen gradient / PNG backdrop with rounded framed screen + docked control deck
		float controlH = getControlZoneHeight(w, h);
		float zoneTop = h - controlH;
		controlZone.set(0, zoneTop, w, h);
		controlZoneTopLineY = zoneTop;

		bgPaint.setShader(new LinearGradient(0, 0, w * 0.2f, h, themeBgTop, themeBgBottom, Shader.TileMode.CLAMP));
		deckTintPaint.setShader(new LinearGradient(0, zoneTop, 0, h, 0x26090B16, 0x62090B16, Shader.TileMode.CLAMP));

		// Screen frame geometry synced with Canvas.virtualScreen
		frameThickness = computeFrameThickness(w);
		frameCornerRadius = Math.min(w * 0.032f, 28f);
		if (!virtualScreen.isEmpty()) {
			frameInnerRect.set(virtualScreen);
		} else {
			float[] insets = getFrameInsets(w, h);
			frameInnerRect.set(insets[0], insets[1], w - insets[2], Math.max(insets[1] + 1f, zoneTop - insets[3]));
		}
		frameOuterRect.set(
				frameInnerRect.left - frameThickness,
				frameInnerRect.top - frameThickness,
				frameInnerRect.right + frameThickness,
				frameInnerRect.bottom + frameThickness
		);
		float shadowOffsetY = Math.max(frameThickness * 0.45f, 4f);
		frameShadowRect.set(
				frameOuterRect.left - 2f,
				frameOuterRect.top + shadowOffsetY,
				frameOuterRect.right + 2f,
				frameOuterRect.bottom + shadowOffsetY + 2f
		);

		backdropCutoutPath.reset();
		backdropCutoutPath.setFillType(Path.FillType.EVEN_ODD);
		backdropCutoutPath.addRect(0, 0, w, h, Path.Direction.CW);
		backdropCutoutPath.addRoundRect(frameInnerRect, frameCornerRadius, frameCornerRadius, Path.Direction.CCW);

		float outerCorner = frameCornerRadius + frameThickness * 0.85f;
		bezelPath.reset();
		bezelPath.setFillType(Path.FillType.EVEN_ODD);
		bezelPath.addRoundRect(frameOuterRect, outerCorner, outerCorner, Path.Direction.CW);
		bezelPath.addRoundRect(frameInnerRect, frameCornerRadius, frameCornerRadius, Path.Direction.CCW);

		framePaint.setShader(new LinearGradient(
				0, frameOuterRect.top, 0, frameOuterRect.bottom,
				adjustColor(themeFrameColor, 0.24f),
				adjustColor(themeFrameColor, -0.26f),
				Shader.TileMode.CLAMP
		));

		float hPad = w * 0.045f;
		float leftSafe = safeLeft + hPad;
		float rightSafe = safeRight + hPad;
		float topPad = Math.max(controlH * 0.040f, 10f);
		float bottomPad = safeBottom + Math.max(controlH * 0.055f, 14f);

		// Softkey bar: L / II / R
		float usableW = Math.max(1f, w - leftSafe - rightSafe);
		float barH = Math.min(controlH * 0.145f, w * 0.115f);
		float barTop = zoneTop + topPad;
		float barBottom = barTop + barH;
		float pillW = Math.min(usableW * 0.29f, barH * 2.75f);
		float pauseW = Math.min(usableW * 0.24f, barH * 2.1f);
		float centerMid = leftSafe + usableW * 0.5f;

		setPillRect(ClassicsProfile.BTN_L, leftSafe, barTop, leftSafe + pillW, barBottom);
		setPillRect(ClassicsProfile.BTN_PAUSE, centerMid - pauseW * 0.5f, barTop, centerMid + pauseW * 0.5f, barBottom);
		setPillRect(ClassicsProfile.BTN_R, w - rightSafe - pillW, barTop, w - rightSafe, barBottom);

		// Main control area below L / II / R
		float areaTop = barBottom + Math.max(controlH * 0.04f, 10f);
		float areaBottom = h - bottomPad;
		float areaH = Math.max(areaBottom - areaTop, 1f);
		float halfW = usableW * 0.5f;

		// Left half: 8-way D-Pad
		dpadCx = leftSafe + halfW * 0.48f;
		dpadCy = areaTop + areaH * 0.50f;
		dpadRadius = Math.min(halfW * 0.44f, areaH * 0.44f);
		dpadDeadzone = dpadRadius * 0.22f;
		dpadHitRadius = dpadRadius * 1.25f;
		updateDpadShader();

		// Right half: A / B / X / Y diamond
		abxyCenterX = w - rightSafe - halfW * 0.48f;
		abxyCenterY = dpadCy;
		float diamondSpread = Math.min(halfW * 0.285f, areaH * 0.285f);
		actionButtonRadius = Math.min(halfW * 0.172f, areaH * 0.172f);
		actionButtonHitRadius = actionButtonRadius * 1.24f;
		abxyPodRadius = diamondSpread + actionButtonRadius * 1.15f;
		layoutDiamond(abxyCenterX, abxyCenterY, diamondSpread);
	}

	private void updateDpadShader() {
		if (dpadRadius <= 0f) {
			return;
		}
		dpadCrossPaint.setShader(new LinearGradient(
				dpadCx, dpadCy - dpadRadius, dpadCx, dpadCy + dpadRadius,
				COLOR_DPAD_CROSS_TOP, COLOR_DPAD_CROSS_BOTTOM, Shader.TileMode.CLAMP
		));
	}

	private void setPillRect(String id, float left, float top, float right, float bottom) {
		ActionButton btn = buttons.get(id);
		if (btn != null) {
			btn.rect.set(left, top, right, bottom);
			btn.isRound = false;
			btn.cx = btn.rect.centerX();
			btn.cy = btn.rect.centerY();
			btn.radius = Math.min(btn.rect.width(), btn.rect.height()) * 0.5f;
			btn.normalShader = new LinearGradient(
					0, top, 0, bottom, COLOR_PILL_TOP, COLOR_PILL_BOTTOM, Shader.TileMode.CLAMP);
			btn.pressedShader = new LinearGradient(
					0, top, 0, bottom, adjustColor(btn.pressedColor, 0.2f), adjustColor(btn.pressedColor, -0.22f),
					Shader.TileMode.CLAMP);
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
			btn.normalShader = new LinearGradient(
					0, cy - actionButtonRadius, 0, cy + actionButtonRadius,
					new int[]{adjustColor(btn.baseColor, 0.28f), btn.baseColor, adjustColor(btn.baseColor, -0.28f)},
					new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP);
			btn.pressedShader = new LinearGradient(
					0, cy - actionButtonRadius, 0, cy + actionButtonRadius,
					new int[]{adjustColor(btn.pressedColor, 0.16f), btn.pressedColor, adjustColor(btn.baseColor, -0.18f)},
					new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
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
			// 1. Full-screen gradient backdrop (and optional PNG skin) outside the rounded screen cutout
			if (bgBitmap != null) {
				c.save();
				c.clipPath(backdropCutoutPath);
				c.drawBitmap(bgBitmap, bgMatrix, bgBitmapPaint);
				c.restore();
			} else {
				c.drawPath(backdropCutoutPath, bgPaint);
			}

			// 2. Subtle console deck panel tint over the control region so controls pop cleanly
			c.drawRect(controlZone, deckTintPaint);

			// 3. Soft drop shadow + beveled colored screen bezel around the J2ME viewport
			float outerCorner = frameCornerRadius + frameThickness * 0.85f;
			fillPaint.setColor(0x68000000);
			c.drawRoundRect(frameShadowRect, outerCorner, outerCorner, fillPaint);

			c.drawPath(bezelPath, framePaint);

			// Subtle outer specular rim
			strokePaint.setStrokeWidth(Math.max(1.5f, frameThickness * 0.12f));
			strokePaint.setColor(0x55FFFFFF);
			c.drawRoundRect(frameOuterRect, outerCorner, outerCorner, strokePaint);

			// Crisp inner accent rim around gameplay opening
			strokePaint.setStrokeWidth(Math.max(2f, frameThickness * 0.18f));
			strokePaint.setColor(withAlpha(themeAccent, 215));
			c.drawRoundRect(frameInnerRect, frameCornerRadius, frameCornerRadius, strokePaint);

			// 4. Tasteful glowing seam line separating framed screen from control deck
			if (controlZoneTopLineY >= 0f) {
				strokePaint.setStrokeWidth(Math.max(1.5f, screen.width() * 0.003f));
				strokePaint.setColor(withAlpha(themeAccent, 140));
				c.drawLine(0, controlZoneTopLineY, screen.width(), controlZoneTopLineY, strokePaint);
				strokePaint.setColor(0x28FFFFFF);
				c.drawLine(0, controlZoneTopLineY + strokePaint.getStrokeWidth(),
						screen.width(), controlZoneTopLineY + strokePaint.getStrokeWidth(), strokePaint);
			}
		} else {
			// Compact translucent pods behind D-Pad and ABXY clusters in landscape
			drawLandscapePod(c, dpadCx, dpadCy, dpadRadius * 1.16f);
			drawLandscapePod(c, abxyCenterX, abxyCenterY, abxyPodRadius);
		}

		int overlayAlpha = landscape ? 210 : 255;

		drawDpad(c, overlayAlpha);
		for (ActionButton btn : buttons.values()) {
			if (btn.config.visible) {
				drawButton(c, btn, overlayAlpha);
			}
		}
	}

	private void drawLandscapePod(android.graphics.Canvas c, float cx, float cy, float r) {
		fillPaint.setColor(COLOR_POD_BG);
		c.drawCircle(cx, cy, r, fillPaint);
		strokePaint.setStrokeWidth(Math.max(1.5f, r * 0.02f));
		strokePaint.setColor(COLOR_POD_STROKE);
		c.drawCircle(cx, cy, r, strokePaint);
	}

	private void drawDpad(android.graphics.Canvas c, int alpha) {
		float r = dpadRadius;
		float armHalf = r * 0.34f;
		float corner = r * 0.13f;

		// Outer housing drop shadow
		fillPaint.setColor(withAlpha(0xFF000000, (int) (alpha * 0.42f)));
		c.drawCircle(dpadCx, dpadCy + r * 0.05f, r * 1.08f, fillPaint);

		// Recessed dark-slate housing plate
		fillPaint.setColor(withAlpha(COLOR_DPAD_BASE, landscape ? (int) (alpha * 0.80f) : alpha));
		c.drawCircle(dpadCx, dpadCy, r * 1.06f, fillPaint);

		strokePaint.setStrokeWidth(Math.max(2f, r * 0.03f));
		strokePaint.setColor(withAlpha(COLOR_DPAD_RING, alpha));
		c.drawCircle(dpadCx, dpadCy, r * 1.06f, strokePaint);

		// Inner subtle bezel groove
		strokePaint.setStrokeWidth(Math.max(1f, r * 0.015f));
		strokePaint.setColor(withAlpha(0x40FFFFFF, alpha));
		c.drawCircle(dpadCx, dpadCy, r * 0.99f, strokePaint);

		// Cross drop shadow
		crossPath.reset();
		dpadTempRect.set(dpadCx - armHalf, dpadCy - r * 0.93f + r * 0.04f,
				dpadCx + armHalf, dpadCy + r * 0.93f + r * 0.04f);
		crossPath.addRoundRect(dpadTempRect, corner, corner, Path.Direction.CW);
		dpadTempRect.set(dpadCx - r * 0.93f, dpadCy - armHalf + r * 0.04f,
				dpadCx + r * 0.93f, dpadCy + armHalf + r * 0.04f);
		crossPath.addRoundRect(dpadTempRect, corner, corner, Path.Direction.CW);
		fillPaint.setColor(withAlpha(0xFF000000, (int) (alpha * 0.45f)));
		c.drawPath(crossPath, fillPaint);

		// Cross arms with beveled dark-slate vertical gradient
		crossPath.reset();
		dpadTempRect.set(dpadCx - armHalf, dpadCy - r * 0.94f, dpadCx + armHalf, dpadCy + r * 0.94f);
		crossPath.addRoundRect(dpadTempRect, corner, corner, Path.Direction.CW);
		dpadTempRect.set(dpadCx - r * 0.94f, dpadCy - armHalf, dpadCx + r * 0.94f, dpadCy + armHalf);
		crossPath.addRoundRect(dpadTempRect, corner, corner, Path.Direction.CW);

		dpadCrossPaint.setAlpha(alpha);
		c.drawPath(crossPath, dpadCrossPaint);
		strokePaint.setStrokeWidth(Math.max(1.8f, r * 0.025f));
		strokePaint.setColor(withAlpha(COLOR_DPAD_CROSS_STROKE, alpha));
		c.drawPath(crossPath, strokePaint);

		// Textured recessed center pivot dish with concentric grip rings
		float centerR = armHalf * 0.68f;
		fillPaint.setColor(withAlpha(COLOR_DPAD_BASE, alpha));
		c.drawCircle(dpadCx, dpadCy, centerR, fillPaint);
		strokePaint.setStrokeWidth(Math.max(1f, r * 0.015f));
		strokePaint.setColor(withAlpha(0x38FFFFFF, alpha));
		c.drawCircle(dpadCx, dpadCy, centerR * 0.72f, strokePaint);
		strokePaint.setColor(withAlpha(0x28FFFFFF, alpha));
		c.drawCircle(dpadCx, dpadCy, centerR * 0.38f, strokePaint);

		// Active direction radial glow
		boolean upActive = isUp(dpadDirection);
		boolean downActive = isDown(dpadDirection);
		boolean leftActive = isLeft(dpadDirection);
		boolean rightActive = isRight(dpadDirection);

		float activeOffset = r * 0.62f;
		float glowR = armHalf * 0.98f;
		if (upActive) drawRadialGlow(c, dpadCx, dpadCy - activeOffset, glowR, themeAccent, alpha);
		if (downActive) drawRadialGlow(c, dpadCx, dpadCy + activeOffset, glowR, themeAccent, alpha);
		if (leftActive) drawRadialGlow(c, dpadCx - activeOffset, dpadCy, glowR, themeAccent, alpha);
		if (rightActive) drawRadialGlow(c, dpadCx + activeOffset, dpadCy, glowR, themeAccent, alpha);

		// Diagonal corner dots when diagonals are enabled
		if (profile.dpad.diagonals) {
			float diagOffset = r * 0.64f;
			float diagDotR = r * 0.075f;
			drawDiagIndicator(c, dpadCx - diagOffset, dpadCy - diagOffset, diagDotR, dpadDirection == DIR_UP_LEFT, alpha);
			drawDiagIndicator(c, dpadCx + diagOffset, dpadCy - diagOffset, diagDotR, dpadDirection == DIR_UP_RIGHT, alpha);
			drawDiagIndicator(c, dpadCx - diagOffset, dpadCy + diagOffset, diagDotR, dpadDirection == DIR_DOWN_LEFT, alpha);
			drawDiagIndicator(c, dpadCx + diagOffset, dpadCy + diagOffset, diagDotR, dpadDirection == DIR_DOWN_RIGHT, alpha);
		}

		// Recessed directional chevrons
		float chevDist = r * 0.64f;
		float chevSize = r * 0.145f;
		drawChevron(c, dpadCx, dpadCy - chevDist, chevSize, -90f, upActive, alpha);
		drawChevron(c, dpadCx, dpadCy + chevDist, chevSize, 90f, downActive, alpha);
		drawChevron(c, dpadCx - chevDist, dpadCy, chevSize, 180f, leftActive, alpha);
		drawChevron(c, dpadCx + chevDist, dpadCy, chevSize, 0f, rightActive, alpha);
	}

	private void drawRadialGlow(android.graphics.Canvas c, float cx, float cy, float r, int color, int alpha) {
		glowPaint.setShader(new RadialGradient(
				cx, cy, r,
				withAlpha(color, (int) (alpha * 0.85f)),
				withAlpha(color, 0),
				Shader.TileMode.CLAMP
		));
		c.drawCircle(cx, cy, r, glowPaint);
		glowPaint.setShader(null);
	}

	private void drawDiagIndicator(android.graphics.Canvas c, float x, float y, float r, boolean active, int alpha) {
		if (active) {
			drawRadialGlow(c, x, y, r * 3.0f, themeAccent, alpha);
			fillPaint.setColor(withAlpha(COLOR_DPAD_CHEVRON_ACTIVE, alpha));
			c.drawCircle(x, y, r * 1.2f, fillPaint);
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
		chevronPath.moveTo(size * 0.72f, 0);
		chevronPath.lineTo(-size * 0.56f, -size * 0.76f);
		chevronPath.lineTo(-size * 0.56f, size * 0.76f);
		chevronPath.close();

		// Recessed inset shadow
		c.save();
		c.translate(0f, size * 0.14f);
		fillPaint.setColor(withAlpha(COLOR_DPAD_CHEVRON_SHADOW, (int) (alpha * 0.85f)));
		c.drawPath(chevronPath, fillPaint);
		c.restore();

		fillPaint.setColor(withAlpha(active ? COLOR_DPAD_CHEVRON_ACTIVE : COLOR_DPAD_CHEVRON, alpha));
		c.drawPath(chevronPath, fillPaint);
		c.restore();
	}

	private void drawButton(android.graphics.Canvas c, ActionButton btn, int alpha) {
		if (btn.isRound) {
			float cy = btn.pressed ? btn.cy + btn.radius * 0.05f : btn.cy;
			float r = btn.pressed ? btn.radius * 0.94f : btn.radius;

			// Recessed socket ring
			fillPaint.setColor(withAlpha(0xFF0E101C, (int) (alpha * 0.55f)));
			c.drawCircle(btn.cx, btn.cy, btn.radius * 1.12f, fillPaint);

			// Pressed glow halo
			if (btn.pressed) {
				drawRadialGlow(c, btn.cx, cy, btn.radius * 1.48f, btn.baseColor, alpha);
			}

			// Drop shadow (tighter when pressed)
			float shadowOff = btn.pressed ? r * 0.05f : r * 0.13f;
			fillPaint.setColor(withAlpha(0xFF000000, (int) (alpha * 0.45f)));
			c.drawCircle(btn.cx, cy + shadowOff, r * 1.02f, fillPaint);

			// Beveled multi-stop gradient cap
			Shader capShader = btn.pressed ? btn.pressedShader : btn.normalShader;
			fillPaint.setShader(capShader);
			fillPaint.setAlpha(alpha);
			c.drawCircle(btn.cx, cy, r, fillPaint);
			fillPaint.setShader(null);

			// Crisp glossy upper sheen oval
			tempOvalRect.set(btn.cx - r * 0.62f, cy - r * 0.82f, btn.cx + r * 0.62f, cy - r * 0.08f);
			sheenPaint.setColor(withAlpha(0xFFFFFFFF, btn.pressed ? 50 : 72));
			c.drawOval(tempOvalRect, sheenPaint);

			// Rim stroke
			strokePaint.setStrokeWidth(Math.max(2f, r * 0.07f));
			strokePaint.setColor(withAlpha(btn.pressed ? 0xFFFFFFFF : 0x7AFFFFFF, alpha));
			c.drawCircle(btn.cx, cy, r, strokePaint);

			// Bold centered label with subtle dark shadow for crisp contrast (e.g. yellow Y)
			String label = btn.config.label != null ? btn.config.label : btn.id;
			textPaint.setTextSize(r * (label.length() > 1 ? 0.66f : 0.90f));
			float textY = cy - (textPaint.descent() + textPaint.ascent()) * 0.5f;
			textPaint.setColor(withAlpha(0x88000000, alpha));
			c.drawText(label, btn.cx, textY + Math.max(2f, r * 0.06f), textPaint);
			textPaint.setColor(withAlpha(0xFFFFFFFF, alpha));
			c.drawText(label, btn.cx, textY, textPaint);
		} else {
			// Pill softkey (L / II / R)
			float corner = btn.rect.height() * 0.5f;
			float pressShift = btn.pressed ? btn.rect.height() * 0.03f : 0f;

			// Drop shadow
			tempOvalRect.set(btn.rect.left, btn.rect.top + btn.rect.height() * 0.09f,
					btn.rect.right, btn.rect.bottom + btn.rect.height() * 0.09f);
			fillPaint.setColor(withAlpha(0xFF000000, (int) (alpha * 0.40f)));
			c.drawRoundRect(tempOvalRect, corner, corner, fillPaint);

			// Pill body
			tempOvalRect.set(btn.rect.left, btn.rect.top + pressShift, btn.rect.right, btn.rect.bottom + pressShift);
			fillPaint.setShader(btn.pressed ? btn.pressedShader : btn.normalShader);
			fillPaint.setAlpha(alpha);
			c.drawRoundRect(tempOvalRect, corner, corner, fillPaint);
			fillPaint.setShader(null);

			// Glossy upper-half sheen
			float inset = tempOvalRect.height() * 0.14f;
			dpadTempRect.set(tempOvalRect.left + inset * 1.4f, tempOvalRect.top + inset * 0.55f,
					tempOvalRect.right - inset * 1.4f, tempOvalRect.centerY());
			sheenPaint.setColor(withAlpha(0xFFFFFFFF, btn.pressed ? 34 : 28));
			c.drawRoundRect(dpadTempRect, corner, corner, sheenPaint);

			strokePaint.setStrokeWidth(Math.max(2f, btn.rect.height() * 0.052f));
			strokePaint.setColor(withAlpha(btn.pressed ? 0xFFFFFFFF : COLOR_PILL_STROKE, alpha));
			c.drawRoundRect(tempOvalRect, corner, corner, strokePaint);

			String label = btn.config.label != null ? btn.config.label : btn.id;
			if (btn.isPauseButton && "II".equals(label)) {
				// Crisp rounded pause bars
				float barH = tempOvalRect.height() * 0.40f;
				float barW = Math.max(4f, barH * 0.28f);
				float gap = barW * 0.85f;
				float cx = tempOvalRect.centerX();
				float cy = tempOvalRect.centerY();
				fillPaint.setColor(withAlpha(0xFFFFFFFF, alpha));
				dpadTempRect.set(cx - gap * 0.5f - barW, cy - barH * 0.5f, cx - gap * 0.5f, cy + barH * 0.5f);
				c.drawRoundRect(dpadTempRect, barW * 0.4f, barW * 0.4f, fillPaint);
				dpadTempRect.set(cx + gap * 0.5f, cy - barH * 0.5f, cx + gap * 0.5f + barW, cy + barH * 0.5f);
				c.drawRoundRect(dpadTempRect, barW * 0.4f, barW * 0.4f, fillPaint);
			} else {
				textPaint.setTextSize(tempOvalRect.height() * 0.44f);
				float textY = tempOvalRect.centerY() - (textPaint.descent() + textPaint.ascent()) * 0.5f;
				textPaint.setColor(withAlpha(0x88000000, alpha));
				c.drawText(label, tempOvalRect.centerX(), textY + 2f, textPaint);
				textPaint.setColor(withAlpha(0xFFFFFFFF, alpha));
				c.drawText(label, tempOvalRect.centerX(), textY, textPaint);
			}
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

	/**
	 * Lightens ({@code delta > 0}) or darkens ({@code delta < 0}) an opaque RGB color.
	 */
	private static int adjustColor(int color, float delta) {
		int a = Color.alpha(color);
		int r = Color.red(color);
		int g = Color.green(color);
		int b = Color.blue(color);
		if (delta >= 0f) {
			r = Math.min(255, Math.round(r + (255 - r) * delta));
			g = Math.min(255, Math.round(g + (255 - g) * delta));
			b = Math.min(255, Math.round(b + (255 - b) * delta));
		} else {
			float factor = Math.max(0f, 1f + delta);
			r = Math.round(r * factor);
			g = Math.round(g * factor);
			b = Math.round(b * factor);
		}
		return Color.argb(a, r, g, b);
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
		Shader normalShader;
		Shader pressedShader;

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
