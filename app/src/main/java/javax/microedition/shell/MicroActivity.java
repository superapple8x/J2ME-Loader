/*
 * Copyright 2015-2016 Nickolay Savchenko
 * Copyright 2017-2021 Nikita Shakarun
 * Copyright 2019-2023 Yury Kharchenko
 * Copyright 2022-2024 Arman Jussupgaliyev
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

package javax.microedition.shell;

import static ru.playsoftware.j2meloader.util.Constants.*;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.content.res.TypedArray;
import android.graphics.Color;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.method.DigitsKeyListener;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.activity.SystemBarStyle;
import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.appcompat.widget.AppCompatCheckBox;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.preference.PreferenceManager;

import org.acra.ACRA;
import org.acra.ErrorReporter;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Objects;

import javax.microedition.lcdui.Alert;
import javax.microedition.lcdui.Canvas;
import javax.microedition.lcdui.Displayable;
import javax.microedition.lcdui.Form;
import javax.microedition.lcdui.ViewHandler;
import javax.microedition.lcdui.event.SimpleEvent;
import javax.microedition.lcdui.keyboard.ClassicsKeyboard;
import javax.microedition.lcdui.keyboard.ClassicsProfile;
import javax.microedition.lcdui.keyboard.ClassicsProfileManager;
import javax.microedition.lcdui.keyboard.VirtualKeyboard;
import javax.microedition.location.LocationProviderImpl;
import javax.microedition.util.ContextHolder;

import io.reactivex.SingleObserver;
import io.reactivex.disposables.Disposable;
import ru.playsoftware.j2meloader.BuildConfig;
import ru.playsoftware.j2meloader.R;
import ru.playsoftware.j2meloader.config.Config;
import ru.playsoftware.j2meloader.config.ProfileModel;
import ru.playsoftware.j2meloader.config.ProfilesManager;
import ru.playsoftware.j2meloader.databinding.ActivityMicroBinding;
import ru.playsoftware.j2meloader.util.Constants;
import ru.playsoftware.j2meloader.util.LogUtils;

public class MicroActivity extends AppCompatActivity {
	private static final int ORIENTATION_DEFAULT = 0;
	private static final int ORIENTATION_AUTO = 1;
	private static final int ORIENTATION_PORTRAIT = 2;
	private static final int ORIENTATION_LANDSCAPE = 3;

	private Displayable current;
	private boolean visible;
	private boolean pauseSuppressed;
	private boolean pauseDisabled;
	private boolean actionBarEnabled;
	private boolean statusBarEnabled;
	private boolean cutoutsEnabled;
	private MicroLoader microLoader;
	private String appName;
	private InputMethodManager inputMethodManager;
	private int statusBarInset;
	private int toolbarHeight;
	private int menuKey;
	private boolean keyphone;
	private String appPath;

	public ActivityMicroBinding binding;

	@Override
	public void onCreate(Bundle savedInstanceState) {
		SharedPreferences sp = PreferenceManager.getDefaultSharedPreferences(getApplicationContext());
		keyphone = sp.getBoolean(PREF_KEYPHONE, false);
		if (sp.getBoolean(PREF_BLACK_BACKGROUND, false)) {
			getTheme().applyStyle(R.style.ThemeOverlay_App_Dark, true);
		}
		lockNightMode();

		super.onCreate(savedInstanceState);
		ContextHolder.setCurrentActivity(this);

		binding = ActivityMicroBinding.inflate(getLayoutInflater());
		View view = binding.getRoot();
		setContentView(view);
		setSupportActionBar(binding.toolbar);

		actionBarEnabled = sp.getBoolean(PREF_TOOLBAR, false);
		statusBarEnabled = sp.getBoolean(PREF_STATUSBAR, false);
		cutoutsEnabled = sp.getBoolean(PREF_ADD_CUTOUT_AREA, false) &&
				Build.VERSION.SDK_INT >= Build.VERSION_CODES.P;
		setupInsets();
		if (sp.getBoolean(PREF_KEEP_SCREEN, false)) {
			getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
		}
		ContextHolder.setVibration(sp.getBoolean(PREF_VIBRATION, true));
		Canvas.setScreenshotRawMode(sp.getBoolean(PREF_SCREENSHOT_SWITCH, false));
		Intent intent = getIntent();
		if (BuildConfig.FULL_EMULATOR) {
			appName = intent.getStringExtra(KEY_MIDLET_NAME);
			Uri data = intent.getData();
			if (data == null) {
				showErrorDialog("Invalid intent: app path is null");
				return;
			}
			appPath = data.toString();
		} else {
			appName = getTitle().toString();
			appPath = getApplicationInfo().dataDir + "/files/converted/midlet";
			File dir = new File(appPath);
			if (!dir.exists() && !dir.mkdirs()) {
				throw new RuntimeException("Can't access file system");
			}
		}
		String arguments = intent.getStringExtra(KEY_START_ARGUMENTS);
		if (arguments != null) {
			MidletSystem.setProperty("com.nokia.mid.cmdline", arguments);
			String[] arr = arguments.split(";");
			for (String s: arr) {
				if (s.length() == 0) {
					continue;
				}
				if (s.contains("=")) {
					int i = s.indexOf('=');
					String k = s.substring(0, i);
					String v = s.substring(i + 1);
					MidletSystem.setProperty(k, v);
				} else {
					MidletSystem.setProperty(s, "");
				}
			}
		}
		MidletSystem.setProperty("com.nokia.mid.cmdline.instance", "1");
		microLoader = new MicroLoader(this, appPath);
		if (!microLoader.init()) {
			Config.startApp(this, appName, appPath, true, arguments);
			finish();
			return;
		}
		microLoader.applyConfiguration();
		VirtualKeyboard vk = ContextHolder.getVk();
		ClassicsKeyboard classics = ContextHolder.getClassicsKeyboard();
		int orientation = microLoader.getOrientation();
		if (classics != null) {
			classics.setView(binding.overlayView);
			binding.overlayView.addLayer(classics);
		} else if (vk != null) {
			vk.setView(binding.overlayView);
			binding.overlayView.addLayer(vk);
			if (vk.isPhone()) {
				orientation = ORIENTATION_PORTRAIT;
			}
		}
		setOrientation(orientation);
		pauseDisabled = microLoader.isPauseDisabled();
		menuKey = microLoader.getMenuKeyCode();
		inputMethodManager = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);

		try {
			loadMIDlet();
		} catch (Exception e) {
			e.printStackTrace();
			showErrorDialog(e.toString());
		}
	}

	public void lockNightMode() {
		int current = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
		if (current == Configuration.UI_MODE_NIGHT_YES) {
			AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES);
		} else {
			AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO);
		}
	}

	@Override
	public void onResume() {
		super.onResume();
		visible = true;
		if (!pauseSuppressed) {
			MidletThread.resumeApp();
		}
	}

	@Override
	public void onPause() {
		hideSoftInput();
		if (!pauseSuppressed && !pauseDisabled) {
			visible = false;
			MidletThread.pauseApp();
		}
		super.onPause();
	}

	private void hideSoftInput() {
		if (inputMethodManager != null) {
			IBinder windowToken = binding.displayableContainer.getWindowToken();
			inputMethodManager.hideSoftInputFromWindow(windowToken, 0);
		}
	}

	@Override
	public void onWindowFocusChanged(boolean hasFocus) {
		super.onWindowFocusChanged(hasFocus);
		if (hasFocus && current instanceof Canvas) {
			hideSystemUI();
		}
	}

	@SuppressLint("SourceLockedOrientationActivity")
	private void setOrientation(int orientation) {
		switch (orientation) {
			case ORIENTATION_AUTO:
				setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR);
				break;
			case ORIENTATION_PORTRAIT:
				setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
				break;
			case ORIENTATION_LANDSCAPE:
				setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
				break;
			case ORIENTATION_DEFAULT:
			default:
				setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
				break;
		}
	}

	private void loadMIDlet() throws Exception {
		LinkedHashMap<String, String> midlets = microLoader.loadMIDletList();
		int size = midlets.size();
		String[] midletsNameArray = midlets.values().toArray(new String[0]);
		String[] midletsClassArray = midlets.keySet().toArray(new String[0]);
		if (size == 0) {
			throw new Exception("No MIDlets found");
		} else if (size == 1) {
			MidletThread.create(microLoader, midletsClassArray[0]);
		} else {
			showMidletDialog(midletsNameArray, midletsClassArray);
		}
	}

	private void showMidletDialog(String[] names, final String[] classes) {
		AlertDialog.Builder builder = new AlertDialog.Builder(this)
				.setTitle(R.string.select_dialog_title)
				.setItems(names, (d, n) -> {
					String clazz = classes[n];
					ErrorReporter errorReporter = ACRA.getErrorReporter();
					String report = errorReporter.getCustomData(Constants.KEY_APPCENTER_ATTACHMENT);
					StringBuilder sb = new StringBuilder();
					if (report != null) {
						sb.append(report).append("\n");
					}
					sb.append("Begin app: ").append(names[n]).append(", ").append(clazz);
					errorReporter.putCustomData(Constants.KEY_APPCENTER_ATTACHMENT, sb.toString());
					MidletThread.create(microLoader, clazz);
					MidletThread.resumeApp();
				})
				.setOnCancelListener(d -> {
					d.dismiss();
					MidletThread.notifyDestroyed();
				});
		builder.show();
	}

	void showErrorDialog(String message) {
		AlertDialog.Builder builder = new AlertDialog.Builder(this)
				.setIcon(android.R.drawable.ic_dialog_alert)
				.setTitle(R.string.error)
				.setMessage(message)
				.setPositiveButton(android.R.string.ok, (d, w) -> MidletThread.notifyDestroyed());
		builder.setOnCancelListener(dialogInterface -> MidletThread.notifyDestroyed());
		builder.show();
	}

	private int getToolBarHeight() {
		int[] attrs = new int[]{androidx.appcompat.R.attr.actionBarSize};
		TypedArray ta = obtainStyledAttributes(attrs);
		int toolBarHeight = ta.getDimensionPixelSize(0, -1);
		ta.recycle();
		return toolBarHeight;
	}

	private void setupInsets() {
		EdgeToEdge.enable(
				this,
				SystemBarStyle.dark(ContextCompat.getColor(this, R.color.primary)),
				SystemBarStyle.dark(Color.BLACK)
		);

		ViewCompat.setOnApplyWindowInsetsListener(binding.midletFrame, (v, windowInsets) -> {
			boolean canvas = current instanceof Canvas;
			ClassicsKeyboard classics = ContextHolder.getClassicsKeyboard();
			boolean classicsGamepad = canvas && classics != null && !classics.isTouchMode();
			int typeMask = 0;
			if (statusBarEnabled || !canvas) {
				typeMask |= WindowInsetsCompat.Type.statusBars();
			}
			if (!canvas) {
				typeMask |= WindowInsetsCompat.Type.navigationBars();
			}
			if (!cutoutsEnabled && !classicsGamepad) {
				typeMask |= WindowInsetsCompat.Type.displayCutout();
			}
			Insets insets = windowInsets.getInsets(typeMask);

			if (classicsGamepad) {
				// Let Classics gradient / PNG backdrop fill edge-to-edge behind cutouts & gesture bar
				Insets safeInsets = windowInsets.getInsets(
						WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.systemBars());
				statusBarInset = 0;
				ViewGroup.LayoutParams params = binding.statusbarView.getLayoutParams();
				params.height = 0;
				binding.statusbarView.setLayoutParams(params);
				v.setPadding(0, 0, 0, 0);
				classics.setSafeInsets(safeInsets.left, safeInsets.top, safeInsets.right, safeInsets.bottom);
			} else {
				statusBarInset = insets.top;
				ViewGroup.LayoutParams params = binding.statusbarView.getLayoutParams();
				params.height = insets.top;
				binding.statusbarView.setLayoutParams(params);
				v.setPadding(insets.left, 0, insets.right, insets.bottom);
				if (classics != null) {
					classics.setSafeInsets(0, 0, 0, 0);
				}
			}
			updateOverlayLocation();
			return WindowInsetsCompat.CONSUMED;
		});
	}

	private void updateOverlayLocation() {
		binding.overlayView.setLocation(0, statusBarInset + toolbarHeight);
	}

	private WindowInsetsControllerCompat getWindowInsetsController() {
		Window window = getWindow();
		return WindowCompat.getInsetsController(window, window.getDecorView());
	}

	private void hideSystemUI() {
		int typeMask = WindowInsetsCompat.Type.navigationBars();
		if (!statusBarEnabled) {
			typeMask |= WindowInsetsCompat.Type.statusBars();
		}

		WindowInsetsControllerCompat windowInsetsController = getWindowInsetsController();
		windowInsetsController.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
		windowInsetsController.hide(typeMask);
		// For API < 30
		ViewCompat.requestApplyInsets(binding.midletFrame);
	}

	private void showSystemUI() {
		WindowInsetsControllerCompat windowInsetsController = getWindowInsetsController();
		windowInsetsController.show(WindowInsetsCompat.Type.systemBars());
		// For API < 30
		ViewCompat.requestApplyInsets(binding.midletFrame);
	}

	public void setCurrent(Displayable displayable) {
		ViewHandler.postEvent(new SetCurrentEvent(current, displayable));
		current = displayable;
	}

	public Displayable getCurrent() {
		return current;
	}

	public boolean isVisible() {
		return visible;
	}

	public void setPauseSuppressed(boolean pauseSuppressed) {
		this.pauseSuppressed = pauseSuppressed;
	}

	public void showExitConfirmation() {
		AlertDialog.Builder alertBuilder = new AlertDialog.Builder(this);
		alertBuilder.setTitle(R.string.CONFIRMATION_REQUIRED)
				.setMessage(R.string.FORCE_CLOSE_CONFIRMATION)
				.setPositiveButton(android.R.string.ok, (d, w) -> {
					hideSoftInput();
					MidletThread.destroyApp();
				})
				.setNeutralButton(R.string.action_settings, (d, w) -> {
					hideSoftInput();
					Config.startApp(this, appName, appPath, true);
					MidletThread.destroyApp();
				})
				.setNegativeButton(android.R.string.cancel, null);
		alertBuilder.create().show();
	}

	@Override
	public boolean dispatchKeyEvent(KeyEvent event) {
		if (keyphone) {
			if (event.getKeyCode() == KeyEvent.KEYCODE_MENU) {
				return super.dispatchKeyEvent(remapEvent(event, KeyEvent.KEYCODE_SOFT_LEFT));
			} else if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
				return super.dispatchKeyEvent(remapEvent(event, KeyEvent.KEYCODE_SOFT_RIGHT));
			}
		} else if (event.getKeyCode() == KeyEvent.KEYCODE_MENU) {
			if (current instanceof Canvas && binding.displayableContainer.dispatchKeyEvent(event)) {
				return true;
			} else if (event.getAction() == KeyEvent.ACTION_DOWN) {
				if (event.getRepeatCount() == 0) {
					event.startTracking();
					return true;
				} else if (event.isLongPress()) {
					return onKeyLongPress(event.getKeyCode(), event);
				}
			} else if (event.getAction() == KeyEvent.ACTION_UP) {
				return onKeyUp(event.getKeyCode(), event);
			}
		}
		return super.dispatchKeyEvent(event);
	}

	private KeyEvent remapEvent(KeyEvent event, int newKeyCode) {
		return new KeyEvent(
				event.getDownTime(), event.getEventTime(), event.getAction(),
				newKeyCode,
				event.getRepeatCount(), event.getMetaState(), event.getDeviceId(),
				event.getScanCode(), event.getFlags(), event.getSource());
	}

	@Override
	public void openOptionsMenu() {
		if ((!actionBarEnabled || isClassicsActive()) && current instanceof Canvas) {
			showSystemUI();
		}
		super.openOptionsMenu();
	}

	@Override
	public boolean onKeyLongPress(int keyCode, KeyEvent event) {
		if (keyphone) {
			if (keyCode == KeyEvent.KEYCODE_BACK) {
				showExitConfirmation();
				return true;
			}
			if (keyCode == menuKey || keyCode == KeyEvent.KEYCODE_MENU) {
				openOptionsMenu();
				return true;
			}
		} else if (keyCode == menuKey || keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_MENU) {
			showExitConfirmation();
			return true;
		}
		return super.onKeyLongPress(keyCode, event);
	}

	@Override
	public boolean onKeyDown(int keyCode, KeyEvent event) {
		if (keyCode == KeyEvent.KEYCODE_MENU) {
			return false;
		}
		return super.onKeyDown(keyCode, event);
	}

	@Override
	public boolean onKeyUp(int keyCode, KeyEvent event) {
		if (!keyphone && (keyCode == menuKey || keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_MENU)
				&& (event.getFlags() & (KeyEvent.FLAG_LONG_PRESS | KeyEvent.FLAG_CANCELED)) == 0) {
			openOptionsMenu();
			return true;
		}
		return super.onKeyUp(keyCode, event);
	}

	@Override
	public void onBackPressed() {
		// Intentionally overridden by empty due to support for back-key remapping.
	}

	@Override
	public boolean onCreateOptionsMenu(Menu menu) {
		MenuInflater inflater = getMenuInflater();
		inflater.inflate(R.menu.midlet_displayable, menu);
		menu.findItem(R.id.action_lock_orientation).setVisible(true);
		if (actionBarEnabled) {
			menu.findItem(R.id.action_ime_keyboard).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
			menu.findItem(R.id.action_take_screenshot).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
		}
		if (inputMethodManager == null) {
			menu.findItem(R.id.action_ime_keyboard).setVisible(false);
		}
		if (ContextHolder.getActiveOverlay() == null) {
			menu.findItem(R.id.action_submenu_vk).setVisible(false);
		}
		return true;
	}

	@Override
	public boolean onPrepareOptionsMenu(Menu menu) {
		if (current instanceof Canvas) {
			menu.setGroupVisible(R.id.action_group_canvas, true);
			VirtualKeyboard vk = ContextHolder.getVk();
			ClassicsKeyboard classics = ContextHolder.getClassicsKeyboard();
			boolean isStockVk = vk != null;
			boolean isClassics = classics != null;
			menu.findItem(R.id.action_layout_edit_mode).setVisible(isStockVk);
			menu.findItem(R.id.action_layout_scale_mode).setVisible(isStockVk);
			menu.findItem(R.id.action_hide_buttons).setVisible(isStockVk);
			menu.findItem(R.id.action_layout_edit_finish).setVisible(
					isStockVk && vk.getLayoutEditMode() != VirtualKeyboard.LAYOUT_EOF);
			MenuItem touchToggle = menu.findItem(R.id.action_classics_toggle_touch);
			touchToggle.setVisible(isClassics);
			if (isClassics) {
				touchToggle.setTitle(classics.isTouchMode()
						? R.string.classics_switch_to_gamepad
						: R.string.classics_switch_to_touch);
			}
			menu.findItem(R.id.action_classics_to_classic_vk).setVisible(isClassics);
			menu.findItem(R.id.action_submenu_vk).setVisible(ContextHolder.getActiveOverlay() != null);
		} else {
			menu.setGroupVisible(R.id.action_group_canvas, false);
		}
		return true;
	}

	@Override
	public boolean onOptionsItemSelected(@NonNull MenuItem item) {
		int id = item.getItemId();
		if (id == R.id.action_exit_midlet) {
			showExitConfirmation();
		} else if (id == R.id.action_save_log) {
			saveLog();
		} else if (id == R.id.action_lock_orientation) {
			if (item.isChecked()) {
				VirtualKeyboard vk = ContextHolder.getVk();
				int orientation = vk != null && vk.isPhone() ? ORIENTATION_PORTRAIT : microLoader.getOrientation();
				setOrientation(orientation);
				item.setChecked(false);
			} else {
				item.setChecked(true);
				setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LOCKED);
			}
		} else if (id == R.id.action_ime_keyboard) {
			inputMethodManager.toggleSoftInputFromWindow(binding.displayableContainer.getWindowToken(),
					InputMethodManager.SHOW_FORCED, 0);
		} else if (id == R.id.action_take_screenshot) {
			takeScreenshot();
		} else if (id == R.id.action_limit_fps) {
			showLimitFpsDialog();
		} else if (id == R.id.action_classics_toggle_touch) {
			toggleClassicsTouchMode();
		} else if (id == R.id.action_classics_to_classic_vk) {
			switchKeyboardLayout(VirtualKeyboard.TYPE_PHONE);
		} else if (ContextHolder.getActiveOverlay() != null) {
			// Handled only when a virtual keyboard or Classics gamepad is enabled
			handleVkOptions(id);
		}
		return true;
	}

	private void toggleClassicsTouchMode() {
		ClassicsKeyboard classics = ContextHolder.getClassicsKeyboard();
		if (classics == null) {
			return;
		}
		ClassicsProfile profile = ClassicsProfileManager.copy(classics.getProfile());
		boolean toTouch = !profile.isTouchMode();
		profile.mode = toTouch ? ClassicsProfile.MODE_TOUCH : ClassicsProfile.MODE_GAMEPAD;
		ClassicsProfileManager.saveProfile(microLoader.getParams(), profile);
		classics.setProfile(profile);
		syncClassicsChrome();
		invalidateOptionsMenu();
		binding.overlayView.postInvalidate();
		Toast.makeText(this,
				toTouch ? R.string.classics_mode_touch_toast : R.string.classics_mode_gamepad_toast,
				Toast.LENGTH_SHORT).show();
	}

	private void handleVkOptions(int id) {
		if (id == R.id.action_layout_switch) {
			showSetLayoutDialog();
			return;
		}
		VirtualKeyboard vk = ContextHolder.getVk();
		if (vk == null) {
			return;
		}
		if (id == R.id.action_layout_edit_mode) {
			vk.setLayoutEditMode(VirtualKeyboard.LAYOUT_KEYS);
			Toast.makeText(this, R.string.layout_edit_mode, Toast.LENGTH_SHORT).show();
		} else if (id == R.id.action_layout_scale_mode) {
			vk.setLayoutEditMode(VirtualKeyboard.LAYOUT_SCALES);
			Toast.makeText(this, R.string.layout_scale_mode, Toast.LENGTH_SHORT).show();
		} else if (id == R.id.action_layout_edit_finish) {
			vk.setLayoutEditMode(VirtualKeyboard.LAYOUT_EOF);
			Toast.makeText(this, R.string.layout_edit_finished, Toast.LENGTH_SHORT).show();
			showSaveVkAlert(false);
		} else if (id == R.id.action_hide_buttons) {
			showHideButtonDialog();
		}
	}

	@SuppressLint("CheckResult")
	private void takeScreenshot() {
		microLoader.takeScreenshot((Canvas) current, new SingleObserver<String>() {
			@Override
			public void onSubscribe(@NonNull Disposable d) {
			}

			@Override
			public void onSuccess(@NonNull String s) {
				Toast.makeText(MicroActivity.this, getString(R.string.screenshot_saved)
						+ " " + s, Toast.LENGTH_LONG).show();
				MediaScannerConnection.scanFile(MicroActivity.this, new String[]{s}, null, null);
			}

			@Override
			public void onError(@NonNull Throwable e) {
				e.printStackTrace();
				Toast.makeText(MicroActivity.this, R.string.error, Toast.LENGTH_SHORT).show();
			}
		});
	}

	private void saveLog() {
		try {
			LogUtils.writeLog();
			Toast.makeText(this, R.string.log_saved, Toast.LENGTH_SHORT).show();
		} catch (IOException e) {
			e.printStackTrace();
			Toast.makeText(this, R.string.error, Toast.LENGTH_SHORT).show();
		}
	}

	private void showHideButtonDialog() {
		final VirtualKeyboard vk = ContextHolder.getVk();
		boolean[] states = vk.getKeysVisibility();
		boolean[] changed = states.clone();
		new AlertDialog.Builder(this)
				.setTitle(R.string.hide_buttons)
				.setMultiChoiceItems(vk.getKeyNames(), changed, (dialog, which, isChecked) -> {})
				.setPositiveButton(android.R.string.ok, (dialog, which) -> {
					if (!Arrays.equals(states, changed)) {
						vk.setKeysVisibility(changed);
						showSaveVkAlert(true);
					}
				}).show();
	}

	private void showSaveVkAlert(boolean keepScreenPreferred) {
		AlertDialog.Builder builder = new AlertDialog.Builder(this);
		builder.setTitle(R.string.CONFIRMATION_REQUIRED);
		builder.setMessage(R.string.pref_vk_save_alert);
		builder.setNegativeButton(android.R.string.no, null);
		AlertDialog dialog = builder.create();

		final VirtualKeyboard vk = ContextHolder.getVk();
		if (vk.isPhone()) {
			AppCompatCheckBox cb = new AppCompatCheckBox(this);
			cb.setText(R.string.opt_save_screen_params);
			cb.setChecked(keepScreenPreferred);

			TypedValue out = new TypedValue();
			getTheme().resolveAttribute(androidx.appcompat.R.attr.dialogPreferredPadding, out, true);
			int paddingH = getResources().getDimensionPixelOffset(out.resourceId);
			int paddingT = getResources().getDimensionPixelOffset(androidx.appcompat.R.dimen.abc_dialog_padding_top_material);
			dialog.setView(cb, paddingH, paddingT, paddingH, 0);

			dialog.setButton(dialog.BUTTON_POSITIVE, getText(android.R.string.yes), (d, w) -> {
				if (cb.isChecked()) {
					vk.saveScreenParams();
				}
				vk.onLayoutChanged(VirtualKeyboard.TYPE_CUSTOM);
			});
		} else {
			dialog.setButton(dialog.BUTTON_POSITIVE, getText(android.R.string.yes), (d, w) ->
					ContextHolder.getVk().onLayoutChanged(VirtualKeyboard.TYPE_CUSTOM));
		}
		dialog.show();
	}

	private void showSetLayoutDialog() {
		final VirtualKeyboard vk = ContextHolder.getVk();
		final ClassicsKeyboard classics = ContextHolder.getClassicsKeyboard();
		int currentLayout = classics != null
				? VirtualKeyboard.TYPE_CLASSICS
				: (vk != null ? vk.getLayout() : 0);
		AlertDialog.Builder builder = new AlertDialog.Builder(this)
				.setTitle(R.string.layout_switch)
				.setSingleChoiceItems(R.array.PREF_VK_TYPE_ENTRIES, currentLayout, null)
				.setPositiveButton(android.R.string.ok, (d, w) -> {
					int selected = ((AlertDialog) d).getListView().getCheckedItemPosition();
					switchKeyboardLayout(selected);
				});
		builder.show();
	}

	private void switchKeyboardLayout(int selected) {
		if (selected < 0) {
			return;
		}
		ProfileModel params = microLoader.getParams();
		VirtualKeyboard vk = ContextHolder.getVk();
		ClassicsKeyboard classics = ContextHolder.getClassicsKeyboard();

		if (selected == VirtualKeyboard.TYPE_CLASSICS) {
			if (classics != null) {
				return;
			}
			if (vk != null) {
				binding.overlayView.removeLayer(vk);
				vk.release();
				ContextHolder.setVk(null);
			}
			params.classicsEnabled = true;
			params.vkType = VirtualKeyboard.TYPE_CLASSICS;
			ProfilesManager.saveConfig(params);

			ClassicsProfile profile = ClassicsProfileManager.loadProfile(params, microLoader.getAppDir());
			if (profile.isClassicVkMode()) {
				profile.mode = ClassicsProfile.MODE_GAMEPAD;
				ClassicsProfileManager.saveProfile(params, profile);
			}
			ClassicsKeyboard next = new ClassicsKeyboard(params, profile, microLoader.getAppDir());
			next.setView(binding.overlayView);
			binding.overlayView.addLayer(next);
			ContextHolder.setClassicsKeyboard(next);
			setOrientation(microLoader.getOrientation());
		} else {
			if (classics != null) {
				binding.overlayView.removeLayer(classics);
				classics.release();
				ContextHolder.setClassicsKeyboard(null);
				params.classicsEnabled = false;
				params.vkType = selected;
				ProfilesManager.saveConfig(params);

				VirtualKeyboard next = new VirtualKeyboard(params);
				next.setView(binding.overlayView);
				binding.overlayView.addLayer(next);
				ContextHolder.setVk(next);
				next.setLayout(selected);
				vk = next;
			} else if (vk != null) {
				params.classicsEnabled = false;
				params.vkType = selected;
				ProfilesManager.saveConfig(params);
				vk.setLayout(selected);
			}
			if (vk != null && vk.isPhone()) {
				setOrientation(ORIENTATION_PORTRAIT);
			} else {
				setOrientation(microLoader.getOrientation());
			}
		}

		if (current instanceof Canvas) {
			((Canvas) current).rebindOverlay();
		}
		syncClassicsChrome();
		invalidateOptionsMenu();
		binding.overlayView.postInvalidate();
	}

	private boolean isClassicsActive() {
		return ContextHolder.getClassicsKeyboard() != null;
	}

	private void syncClassicsChrome() {
		if (binding == null) {
			return;
		}
		ActionBar actionBar = getSupportActionBar();
		ClassicsKeyboard classics = ContextHolder.getClassicsKeyboard();
		if (current instanceof Canvas && actionBar != null) {
			LinearLayout.LayoutParams layoutParams = (LinearLayout.LayoutParams) binding.toolbar.getLayoutParams();
			int toolbarPadding = binding.toolbar.getPaddingTop();
			if (classics != null || !actionBarEnabled) {
				actionBar.hide();
				toolbarHeight = 0;
			} else {
				actionBar.show();
				final String title = current.getTitle();
				actionBar.setTitle(title == null ? appName : title);
				toolbarHeight = (int) (getToolBarHeight() / 1.5);
				layoutParams.height = toolbarHeight;
				binding.toolbar.setLayoutParams(layoutParams);
				binding.toolbar.setPadding(0, toolbarPadding, 0, 0);
			}
			updateOverlayLocation();
		}
		if (current instanceof Canvas && classics != null && !classics.isTouchMode()) {
			binding.midletFrame.setBackgroundColor(classics.getThemeBgBottom());
			binding.statusbarView.setBackgroundColor(classics.getThemeBgTop());
		} else {
			binding.midletFrame.setBackgroundColor(Color.BLACK);
			binding.statusbarView.setBackgroundColor(ContextCompat.getColor(this, R.color.primary));
		}
		ViewCompat.requestApplyInsets(binding.midletFrame);
	}

	private void showLimitFpsDialog() {
		EditText editText = new EditText(this);
		editText.setHint(R.string.unlimited);
		editText.setInputType(InputType.TYPE_CLASS_NUMBER);
		editText.setKeyListener(DigitsKeyListener.getInstance("0123456789"));
		editText.setMaxLines(1);
		editText.setSingleLine(true);
		float density = getResources().getDisplayMetrics().density;
		LinearLayout linearLayout = new LinearLayout(this);
		LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
				ViewGroup.LayoutParams.WRAP_CONTENT);
		int margin = (int) (density * 20);
		params.setMargins(margin, 0, margin, 0);
		linearLayout.addView(editText, params);
		int paddingVertical = (int) (density * 16);
		int paddingHorizontal = (int) (density * 8);
		editText.setPadding(paddingHorizontal, paddingVertical, paddingHorizontal, paddingVertical);
		new AlertDialog.Builder(this)
				.setTitle(R.string.PREF_LIMIT_FPS)
				.setView(linearLayout)
				.setPositiveButton(android.R.string.ok, (d, w) -> {
					Editable text = editText.getText();
					int fps = 0;
					try {
						fps = TextUtils.isEmpty(text) ? 0 : Integer.parseInt(text.toString().trim());
					} catch (NumberFormatException ignored) {
					}
					microLoader.setLimitFps(fps);
				})
				.setNegativeButton(android.R.string.cancel, null)
				.setNeutralButton(R.string.reset, ((d, which) -> microLoader.setLimitFps(-1)))
				.show();
	}

	@Override
	public boolean onContextItemSelected(@NonNull MenuItem item) {
		if (current instanceof Form) {
			((Form) current).contextMenuItemSelected(item);
		}

		return super.onContextItemSelected(item);
	}

	public void onActivityResult(int requestCode, int resultCode, Intent data) {
		super.onActivityResult(requestCode, resultCode, data);
		ContextHolder.notifyOnActivityResult(requestCode, resultCode, data);
	}

	public String getAppName() {
		return appName;
	}

	public void toast(@StringRes int message) {
		runOnUiThread(() -> Toast.makeText(this, message, Toast.LENGTH_LONG).show());
	}

	private class SetCurrentEvent extends SimpleEvent {
		private final Displayable current;
		private final Displayable next;

		private SetCurrentEvent(Displayable current, Displayable next) {
			this.current = current;
			this.next = next;
		}

		@Override
		public void process() {
			closeOptionsMenu();
			if (current != null) {
				current.clearDisplayableView();
			}
			if (next instanceof Alert) {
				return;
			}
			binding.displayableContainer.removeAllViews();
			ActionBar actionBar = Objects.requireNonNull(getSupportActionBar());
			LinearLayout.LayoutParams layoutParams = (LinearLayout.LayoutParams) binding.toolbar.getLayoutParams();
			int toolbarPadding = binding.toolbar.getPaddingTop();
			toolbarHeight = 0;
			if (next instanceof Canvas) {
				hideSystemUI();
				if (!actionBarEnabled || isClassicsActive()) {
					actionBar.hide();
				} else {
					final String title = next.getTitle();
					actionBar.setTitle(title == null ? appName : title);
					toolbarHeight = (int) (getToolBarHeight() / 1.5);
					layoutParams.height = toolbarHeight;
				}
			} else {
				showSystemUI();
				actionBar.show();
				final String title = next != null ? next.getTitle() : null;
				actionBar.setTitle(title == null ? appName : title);
				toolbarHeight = getToolBarHeight();
				layoutParams.height = toolbarHeight;
			}
			updateOverlayLocation();
			binding.toolbar.setLayoutParams(layoutParams);
			binding.toolbar.setPadding(0, toolbarPadding, 0, 0);
			ClassicsKeyboard classics = ContextHolder.getClassicsKeyboard();
			if (next instanceof Canvas && classics != null && !classics.isTouchMode()) {
				binding.midletFrame.setBackgroundColor(classics.getThemeBgBottom());
				binding.statusbarView.setBackgroundColor(classics.getThemeBgTop());
			} else {
				binding.midletFrame.setBackgroundColor(Color.BLACK);
				binding.statusbarView.setBackgroundColor(ContextCompat.getColor(MicroActivity.this, R.color.primary));
			}
			invalidateOptionsMenu();
			if (next != null) {
				binding.displayableContainer.addView(next.getDisplayableView());
			}
			ViewCompat.requestApplyInsets(binding.midletFrame);
		}
	}

	@Override
	protected void onDestroy() {
		ClassicsKeyboard classics = ContextHolder.getClassicsKeyboard();
		if (classics != null) {
			classics.release();
			ContextHolder.setClassicsKeyboard(null);
		}
		// Stop the MIDlet thread explicitly (fixes stuck audio)
		MidletThread.destroyApp();
		binding = null;
		super.onDestroy();
	}

	@Override
	public void onPanelClosed(int featureId, Menu menu) {
		if (menu == null) {
			// Some HyperOS devices send null menu when closing the options menu
			return;
		}
		super.onPanelClosed(featureId, menu);
	}

	@Override
	public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
		super.onRequestPermissionsResult(requestCode, permissions, grantResults);
		if (requestCode == 1) {
			synchronized (LocationProviderImpl.permissionLock) {
				LocationProviderImpl.permissionLock.notify();
			}
			LocationProviderImpl.permissionResult = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
		}
	}
}
