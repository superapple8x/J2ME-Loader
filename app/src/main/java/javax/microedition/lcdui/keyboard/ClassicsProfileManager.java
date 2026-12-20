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

import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.microedition.util.ContextHolder;

import ru.playsoftware.j2meloader.config.Config;
import ru.playsoftware.j2meloader.config.ProfileModel;
import ru.woesss.j2me.jar.Descriptor;

/**
 * Loads, caches, matches, and persists per-game {@link ClassicsProfile} JSON files.
 *
 * <p>Lookup priority:
 * <ol>
 *     <li>User override ({@code params.classicsProfilePath}, {@code <configDir>/classics_profile.json},
 *     or {@code <appDir>/classics_profile.json})</li>
 *     <li>Bundled preset matched by SHA-1 of {@code res.jar}</li>
 *     <li>Bundled preset matched by {@code MIDlet-Name} + {@code MIDlet-Vendor} (exact, then vendor prefix)</li>
 *     <li>Built-in default ({@link ClassicsProfile#createDefault()})</li>
 * </ol>
 */
public final class ClassicsProfileManager {
	private static final String TAG = "ClassicsProfileManager";
	private static final String ASSETS_DIR = "classics_profiles";
	private static final String INDEX_FILE = ASSETS_DIR + "/index.json";

	public static final String SOURCE_USER = "user";
	public static final String SOURCE_SHA1 = "sha1";
	public static final String SOURCE_NAME_VENDOR = "name_vendor";
	public static final String SOURCE_DEFAULT = "default";

	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final Object CACHE_LOCK = new Object();

	private static ProfileIndex cachedIndex;
	private static final Map<String, CachedProfile> PROFILE_CACHE = new HashMap<>();
	private static final Map<String, CachedHash> HASH_CACHE = new HashMap<>();

	private ClassicsProfileManager() {
	}

	@NonNull
	public static ClassicsProfile loadProfile(@NonNull ProfileModel params, @Nullable File appDir) {
		return loadProfileWithSource(params, appDir).profile;
	}

	@NonNull
	public static LoadResult loadProfileWithSource(@NonNull ProfileModel params, @Nullable File appDir) {
		// 1. User override
		File userFile = findExistingUserProfileFile(params, appDir);
		if (userFile != null) {
			ClassicsProfile loaded = readUserProfile(userFile);
			if (loaded != null) {
				Log.i(TAG, "Loaded Classics profile from user override: " + userFile);
				return new LoadResult(loaded, SOURCE_USER, userFile.getName());
			}
		}

		// Extract metadata from appDir if available
		GameMetadata meta = readGameMetadata(appDir);
		ProfileIndex index = getIndex();
		if (index != null && index.profiles != null) {
			// 2. Bundled preset by SHA-1
			if (!meta.sha1.isEmpty()) {
				for (IndexEntry entry : index.profiles) {
					if (entry != null && entry.file != null && entry.matchesSha1(meta.sha1)) {
						ClassicsProfile loaded = loadBundledPreset(entry.file);
						if (loaded != null) {
							Log.i(TAG, "Matched Classics preset by SHA-1: " + entry.file);
							return new LoadResult(loaded, SOURCE_SHA1, entry.file);
						}
					}
				}
			}

			// 3a. Bundled preset by exact midletName + vendor
			if (!meta.midletName.isEmpty() && !meta.vendor.isEmpty()) {
				for (IndexEntry entry : index.profiles) {
					if (entry != null && entry.file != null
							&& entry.matchesNameAndVendorExact(meta.midletName, meta.vendor)) {
						ClassicsProfile loaded = loadBundledPreset(entry.file);
						if (loaded != null) {
							Log.i(TAG, "Matched Classics preset by name+vendor: " + entry.file);
							return new LoadResult(loaded, SOURCE_NAME_VENDOR, entry.file);
						}
					}
				}

				// 3b. Bundled preset by exact midletName + vendor prefix (e.g. "Gameloft SA" vs "Gameloft SA by dedomil.net")
				for (IndexEntry entry : index.profiles) {
					if (entry != null && entry.file != null
							&& entry.matchesNameAndVendorPrefix(meta.midletName, meta.vendor)) {
						ClassicsProfile loaded = loadBundledPreset(entry.file);
						if (loaded != null) {
							Log.i(TAG, "Matched Classics preset by name+vendor prefix: " + entry.file);
							return new LoadResult(loaded, SOURCE_NAME_VENDOR, entry.file);
						}
					}
				}
			}
		}

		// 4. Built-in default
		Log.i(TAG, "Using built-in default Classics profile for: " + meta.midletName);
		return new LoadResult(ClassicsProfile.createDefault(), SOURCE_DEFAULT, null);
	}

	/**
	 * Saves a per-game override profile to disk and refreshes the cache.
	 */
	public static boolean saveProfile(@NonNull ProfileModel params, @NonNull ClassicsProfile profile) {
		File targetFile = getWritableUserProfileFile(params);
		if (targetFile == null) {
			Log.w(TAG, "Cannot save Classics profile: target directory is null");
			return false;
		}
		File parent = targetFile.getParentFile();
		if (parent != null && !parent.exists() && !parent.mkdirs()) {
			Log.w(TAG, "Cannot create directory for Classics profile: " + parent);
			return false;
		}
		profile.ensureDefaults();
		try (FileWriter writer = new FileWriter(targetFile)) {
			GSON.toJson(profile, writer);
			writer.flush();
			synchronized (CACHE_LOCK) {
				PROFILE_CACHE.put(fileCacheKey(targetFile),
						new CachedProfile(copy(profile), targetFile.lastModified(), targetFile.length()));
			}
			Log.i(TAG, "Saved Classics profile to " + targetFile);
			return true;
		} catch (Exception e) {
			Log.e(TAG, "Failed to save Classics profile to " + targetFile, e);
			return false;
		}
	}

	/**
	 * Deletes the user override profile (if present), resetting the game back to its preset/default.
	 */
	public static boolean deleteUserProfile(@NonNull ProfileModel params, @Nullable File appDir) {
		boolean deleted = false;
		if (params.classicsProfilePath != null && !params.classicsProfilePath.isEmpty()) {
			File explicit = new File(params.classicsProfilePath);
			if (explicit.isFile()) {
				deleted |= deleteAndEvict(explicit);
			}
		}
		if (params.dir != null) {
			File configOverride = new File(params.dir, Config.MIDLET_CLASSICS_PROFILE_FILE);
			if (configOverride.isFile()) {
				deleted |= deleteAndEvict(configOverride);
			}
		}
		if (appDir != null) {
			File appOverride = new File(appDir, Config.MIDLET_CLASSICS_PROFILE_FILE);
			if (appOverride.isFile()) {
				deleted |= deleteAndEvict(appOverride);
			}
		}
		return deleted;
	}

	public static boolean hasUserProfile(@NonNull ProfileModel params, @Nullable File appDir) {
		return findExistingUserProfileFile(params, appDir) != null;
	}

	@Nullable
	public static File getWritableUserProfileFile(@NonNull ProfileModel params) {
		if (params.classicsProfilePath != null && !params.classicsProfilePath.isEmpty()) {
			return new File(params.classicsProfilePath);
		}
		if (params.dir != null) {
			return new File(params.dir, Config.MIDLET_CLASSICS_PROFILE_FILE);
		}
		return null;
	}

	public static void invalidate(@Nullable File configDir) {
		if (configDir == null) {
			return;
		}
		synchronized (CACHE_LOCK) {
			PROFILE_CACHE.remove(fileCacheKey(new File(configDir, Config.MIDLET_CLASSICS_PROFILE_FILE)));
		}
	}

	public static void clearCache() {
		synchronized (CACHE_LOCK) {
			cachedIndex = null;
			PROFILE_CACHE.clear();
			HASH_CACHE.clear();
		}
	}

	/**
	 * Loads an optional PNG/image background skin referenced by {@code theme.bgImage}.
	 * Searches absolute paths, {@code <configDir>/<bgImage>}, {@code <appDir>/<bgImage>},
	 * and bundled assets under {@code classics_profiles/<bgImage>}.
	 */
	@Nullable
	public static Bitmap loadBackgroundBitmap(@Nullable String bgImage,
											  @NonNull ProfileModel params,
											  @Nullable File appDir) {
		if (bgImage == null) {
			return null;
		}
		String trimmed = bgImage.trim();
		if (trimmed.isEmpty()) {
			return null;
		}
		File candidate = resolveBackgroundFile(trimmed, params, appDir);
		if (candidate != null) {
			return decodeFileSampled(candidate, 2048);
		}
		// Fallback to bundled asset under classics_profiles/
		AssetManager assets = ContextHolder.getAppContext().getAssets();
		String assetPath = trimmed.startsWith(ASSETS_DIR + "/") ? trimmed : ASSETS_DIR + "/" + trimmed;
		try (InputStream boundsStream = assets.open(assetPath)) {
			BitmapFactory.Options opts = new BitmapFactory.Options();
			opts.inJustDecodeBounds = true;
			BitmapFactory.decodeStream(boundsStream, null, opts);
			opts.inSampleSize = computeInSampleSize(opts.outWidth, opts.outHeight, 2048);
			opts.inJustDecodeBounds = false;
			try (InputStream imgStream = assets.open(assetPath)) {
				return BitmapFactory.decodeStream(imgStream, null, opts);
			}
		} catch (IOException | OutOfMemoryError e) {
			Log.w(TAG, "Background skin not found or unreadable: " + trimmed, e);
			return null;
		}
	}

	@Nullable
	private static File resolveBackgroundFile(@NonNull String path,
											  @NonNull ProfileModel params,
											  @Nullable File appDir) {
		File direct = new File(path);
		if (direct.isAbsolute() && direct.isFile()) {
			return direct;
		}
		if (params.dir != null) {
			File configFile = new File(params.dir, path);
			if (configFile.isFile()) {
				return configFile;
			}
		}
		if (appDir != null) {
			File appFile = new File(appDir, path);
			if (appFile.isFile()) {
				return appFile;
			}
		}
		return null;
	}

	@Nullable
	private static Bitmap decodeFileSampled(@NonNull File file, int maxDim) {
		try {
			BitmapFactory.Options opts = new BitmapFactory.Options();
			opts.inJustDecodeBounds = true;
			BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
			opts.inSampleSize = computeInSampleSize(opts.outWidth, opts.outHeight, maxDim);
			opts.inJustDecodeBounds = false;
			return BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
		} catch (Exception | OutOfMemoryError e) {
			Log.w(TAG, "Failed to decode background skin: " + file, e);
			return null;
		}
	}

	private static int computeInSampleSize(int width, int height, int maxDim) {
		int inSampleSize = 1;
		int largest = Math.max(width, height);
		while (largest / inSampleSize > maxDim) {
			inSampleSize *= 2;
		}
		return Math.max(1, inSampleSize);
	}

	@Nullable
	private static File findExistingUserProfileFile(@NonNull ProfileModel params, @Nullable File appDir) {
		if (params.classicsProfilePath != null && !params.classicsProfilePath.isEmpty()) {
			File explicit = new File(params.classicsProfilePath);
			if (explicit.isFile()) {
				return explicit;
			}
		}
		if (params.dir != null) {
			File configOverride = new File(params.dir, Config.MIDLET_CLASSICS_PROFILE_FILE);
			if (configOverride.isFile()) {
				return configOverride;
			}
		}
		if (appDir != null) {
			File appOverride = new File(appDir, Config.MIDLET_CLASSICS_PROFILE_FILE);
			if (appOverride.isFile()) {
				return appOverride;
			}
		}
		return null;
	}

	private static boolean deleteAndEvict(@NonNull File file) {
		synchronized (CACHE_LOCK) {
			PROFILE_CACHE.remove(fileCacheKey(file));
		}
		return file.delete();
	}

	@Nullable
	private static ClassicsProfile readUserProfile(@NonNull File file) {
		String key = fileCacheKey(file);
		long lastMod = file.lastModified();
		long len = file.length();
		synchronized (CACHE_LOCK) {
			CachedProfile cached = PROFILE_CACHE.get(key);
			if (cached != null && cached.lastModified == lastMod && cached.length == len) {
				return copy(cached.profile);
			}
		}
		try (FileReader reader = new FileReader(file)) {
			ClassicsProfile profile = GSON.fromJson(reader, ClassicsProfile.class);
			if (profile == null) {
				return null;
			}
			profile.ensureDefaults();
			synchronized (CACHE_LOCK) {
				PROFILE_CACHE.put(key, new CachedProfile(copy(profile), lastMod, len));
			}
			return profile;
		} catch (Exception e) {
			Log.e(TAG, "Failed to parse user Classics profile: " + file, e);
			return null;
		}
	}

	@Nullable
	private static ClassicsProfile loadBundledPreset(@NonNull String fileName) {
		String assetPath = ASSETS_DIR + "/" + fileName;
		String cacheKey = "asset:" + assetPath;
		synchronized (CACHE_LOCK) {
			CachedProfile cached = PROFILE_CACHE.get(cacheKey);
			if (cached != null) {
				return copy(cached.profile);
			}
		}
		AssetManager assets = ContextHolder.getAppContext().getAssets();
		try (InputStream is = assets.open(assetPath);
			 Reader reader = new InputStreamReader(is, StandardCharsets.UTF_8)) {
			ClassicsProfile profile = GSON.fromJson(reader, ClassicsProfile.class);
			if (profile == null) {
				return null;
			}
			profile.ensureDefaults();
			synchronized (CACHE_LOCK) {
				PROFILE_CACHE.put(cacheKey, new CachedProfile(copy(profile), 0L, 0L));
			}
			return profile;
		} catch (IOException e) {
			Log.e(TAG, "Failed to load bundled Classics preset: " + assetPath, e);
			return null;
		}
	}

	@Nullable
	private static ProfileIndex getIndex() {
		synchronized (CACHE_LOCK) {
			if (cachedIndex != null) {
				return cachedIndex;
			}
		}
		AssetManager assets = ContextHolder.getAppContext().getAssets();
		try (InputStream is = assets.open(INDEX_FILE);
			 Reader reader = new InputStreamReader(is, StandardCharsets.UTF_8)) {
			ProfileIndex index = GSON.fromJson(reader, ProfileIndex.class);
			synchronized (CACHE_LOCK) {
				cachedIndex = index;
			}
			return index;
		} catch (Exception e) {
			Log.e(TAG, "Failed to load Classics profile index: " + INDEX_FILE, e);
			return null;
		}
	}

	@NonNull
	private static GameMetadata readGameMetadata(@Nullable File appDir) {
		if (appDir == null) {
			return GameMetadata.EMPTY;
		}
		String sha1 = "";
		File resJar = new File(appDir, Config.MIDLET_RES_FILE);
		if (resJar.isFile()) {
			sha1 = computeSha1Cached(resJar);
		}
		String name = "";
		String vendor = "";
		File manifest = new File(appDir, Config.MIDLET_MANIFEST_FILE);
		if (manifest.isFile()) {
			try {
				Descriptor descriptor = new Descriptor(manifest, false);
				name = safeTrim(descriptor.getName());
				vendor = safeTrim(descriptor.getVendor());
			} catch (Exception e) {
				Log.w(TAG, "Failed to read manifest for Classics preset matching: " + manifest, e);
			}
		}
		return new GameMetadata(name, vendor, sha1);
	}

	@NonNull
	private static String computeSha1Cached(@NonNull File file) {
		String path = file.getAbsolutePath();
		long lastMod = file.lastModified();
		long len = file.length();
		synchronized (CACHE_LOCK) {
			CachedHash cached = HASH_CACHE.get(path);
			if (cached != null && cached.lastModified == lastMod && cached.length == len) {
				return cached.sha1;
			}
		}
		String sha1 = computeSha1(file);
		if (!sha1.isEmpty()) {
			synchronized (CACHE_LOCK) {
				HASH_CACHE.put(path, new CachedHash(sha1, lastMod, len));
			}
		}
		return sha1;
	}

	@NonNull
	static String computeSha1(@NonNull File file) {
		try (InputStream is = new FileInputStream(file)) {
			MessageDigest md = MessageDigest.getInstance("SHA-1");
			byte[] buffer = new byte[8192];
			int read;
			while ((read = is.read(buffer)) != -1) {
				md.update(buffer, 0, read);
			}
			byte[] digest = md.digest();
			StringBuilder hex = new StringBuilder(digest.length * 2);
			for (byte b : digest) {
				hex.append(Character.forDigit((b >>> 4) & 0xF, 16));
				hex.append(Character.forDigit(b & 0xF, 16));
			}
			return hex.toString();
		} catch (Exception e) {
			Log.w(TAG, "Failed to compute SHA-1 for " + file, e);
			return "";
		}
	}

	@NonNull
	public static ClassicsProfile copy(@NonNull ClassicsProfile source) {
		ClassicsProfile cloned = GSON.fromJson(GSON.toJson(source), ClassicsProfile.class);
		if (cloned == null) {
			cloned = ClassicsProfile.createDefault();
		} else {
			cloned.ensureDefaults();
		}
		return cloned;
	}

	private static String fileCacheKey(@NonNull File file) {
		return "file:" + file.getAbsolutePath();
	}

	@NonNull
	private static String safeTrim(@Nullable String value) {
		return value != null ? value.trim() : "";
	}

	public static final class LoadResult {
		@NonNull
		public final ClassicsProfile profile;
		@NonNull
		public final String source;
		@Nullable
		public final String fileName;

		LoadResult(@NonNull ClassicsProfile profile, @NonNull String source, @Nullable String fileName) {
			this.profile = profile;
			this.source = source;
			this.fileName = fileName;
		}
	}

	private static final class GameMetadata {
		static final GameMetadata EMPTY = new GameMetadata("", "", "");

		final String midletName;
		final String vendor;
		final String sha1;

		GameMetadata(String midletName, String vendor, String sha1) {
			this.midletName = midletName;
			this.vendor = vendor;
			this.sha1 = sha1;
		}
	}

	private static final class CachedProfile {
		final ClassicsProfile profile;
		final long lastModified;
		final long length;

		CachedProfile(ClassicsProfile profile, long lastModified, long length) {
			this.profile = profile;
			this.lastModified = lastModified;
			this.length = length;
		}
	}

	private static final class CachedHash {
		final String sha1;
		final long lastModified;
		final long length;

		CachedHash(String sha1, long lastModified, long length) {
			this.sha1 = sha1;
			this.lastModified = lastModified;
			this.length = length;
		}
	}

	private static final class ProfileIndex {
		int schemaVersion;
		List<IndexEntry> profiles;
	}

	private static final class IndexEntry {
		String file;
		List<String> sha1;
		String midletName;
		String vendor;

		boolean matchesSha1(@NonNull String actualSha1) {
			if (sha1 == null || sha1.isEmpty()) {
				return false;
			}
			for (String candidate : sha1) {
				if (candidate != null && candidate.trim().equalsIgnoreCase(actualSha1)) {
					return true;
				}
			}
			return false;
		}

		boolean matchesNameAndVendorExact(@NonNull String actualName, @NonNull String actualVendor) {
			String expectedName = safeTrim(midletName);
			String expectedVendor = safeTrim(vendor);
			return !expectedName.isEmpty() && !expectedVendor.isEmpty()
					&& expectedName.equalsIgnoreCase(actualName)
					&& expectedVendor.equalsIgnoreCase(actualVendor);
		}

		boolean matchesNameAndVendorPrefix(@NonNull String actualName, @NonNull String actualVendor) {
			String expectedName = safeTrim(midletName);
			String expectedVendor = safeTrim(vendor).toLowerCase(Locale.ROOT);
			String lowerActualVendor = actualVendor.toLowerCase(Locale.ROOT);
			return !expectedName.isEmpty() && !expectedVendor.isEmpty()
					&& expectedName.equalsIgnoreCase(actualName)
					&& lowerActualVendor.startsWith(expectedVendor);
		}
	}
}
