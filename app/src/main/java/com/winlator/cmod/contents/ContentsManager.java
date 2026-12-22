package com.winlator.cmod.contents;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;

import com.winlator.cmod.core.FileUtils;
import com.winlator.cmod.core.TarCompressorUtils;
import com.winlator.cmod.xenvironment.ImageFs;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;

public class ContentsManager {
    public static final String PROFILE_NAME = "profile.json";

    public static final String BANNERLATOR_PROFILES = "https://raw.githubusercontent.com/The412Banner/winlator-contents/main/contents.json";
    public static final String WINNATIVE_PROFILES = "https://raw.githubusercontent.com/nicholasx417/WinNative-Components/refs/heads/main/contents.json";
    public static final String STEVENMXZ_PROFILES = "https://raw.githubusercontent.com/StevenMXZ/Winlator-Contents/main/contents.json";
    public static final String WINLATOR_MALI_BASE_URL = "https://github.com/GunaCharanTeja/Winlator-Extras/releases/download/Sd/";
    public static final String REMOTE_PROFILES = BANNERLATOR_PROFILES;

    public static final String[] DXVK_TRUST_FILES = {"${system32}/d3d8.dll", "${system32}/d3d9.dll", "${system32}/d3d10.dll", "${system32}/d3d10_1.dll",
            "${system32}/d3d10core.dll", "${system32}/d3d11.dll", "${system32}/dxgi.dll", "${syswow64}/d3d8.dll", "${syswow64}/d3d9.dll", "${syswow64}/d3d10.dll",
            "${syswow64}/d3d10_1.dll", "${syswow64}/d3d10core.dll", "${syswow64}/d3d11.dll", "${syswow64}/dxgi.dll"};
    public static final String[] VKD3D_TRUST_FILES = {"${system32}/d3d12core.dll", "${system32}/d3d12.dll",
            "${syswow64}/d3d12core.dll", "${syswow64}/d3d12.dll"};
    public static final String[] BOX64_TRUST_FILES = {"${bindir}/box64"};
    public static final String[] WOWBOX64_TRUST_FILES = {"${system32}/wowbox64.dll"};
    public static final String[] FEXCORE_TRUST_FILES = {
            "${system32}/libwow64fex.dll", "${system32}/libarm64ecfex.dll",
            "${libdir}/wine/aarch64-unix/libwow64fex.so", "${libdir}/wine/aarch64-unix/libarm64ecfex.so"
    };

    public enum InstallFailedReason {
        ERROR_NOSPACE,
        ERROR_BADTAR,
        ERROR_NOPROFILE,
        ERROR_BADPROFILE,
        ERROR_MISSINGFILES,
        ERROR_EXIST,
        ERROR_UNTRUSTPROFILE,
        ERROR_UNKNOWN
    }

    public enum ContentDirName {
        CONTENT_MAIN_DIR_NAME("contents"),
        CONTENT_WINE_DIR_NAME("wine"),
        CONTENT_PROTON_DIR_NAME("proton"),
        CONTENT_DXVK_DIR_NAME("dxvk"),
        CONTENT_VKD3D_DIR_NAME("vkd3d"),
        CONTENT_BOX64_DIR_NAME("box64"),
        CONTENT_WOWBOX64_DIR_NAME("wowbox64"),
        CONTENT_FEXCORE_DIR_NAME("fexcore");

        private String name;

        ContentDirName(String name) {
            this.name = name;
        }

        @NonNull
        @Override
        public String toString() {
            return name;
        }
    }

    private final Context context;
    private final SharedPreferences preferences;
    private HashMap<ContentProfile.ContentType, List<ContentProfile>> profilesMap;
    private ArrayList<ContentProfile> remoteProfiles = new ArrayList<>();

    public ContentsManager(Context context) {
        this.context = context;
        this.preferences = context.getSharedPreferences("contents_manager_prefs", Context.MODE_PRIVATE);
    }

    public void setGraphicsDriverInstalled(String driverVersion, boolean installed) {
        preferences.edit().putBoolean("graphics_driver_installed_" + driverVersion, installed).apply();
    }

    public interface OnInstallFinishedCallback {
        void onFailed(InstallFailedReason reason, Exception e);

        void onSucceed(ContentProfile profile);
    }

    /** Winlator Mali Lite: the failure in words, with the exact error when there is one. */
    public static String describeFailure(InstallFailedReason reason, Exception e) {
        String text = switch (reason) {
            case ERROR_BADTAR -> "Could not unpack it: the file is damaged (an interrupted download?) or is not a .wcp/.tzst/.tar.xz package";
            case ERROR_NOSPACE -> "No space left on the phone while unpacking it. Free some space and try again";
            case ERROR_NOPROFILE -> "Profile not found in package (profile.json missing: this is not a Winlator content package)";
            case ERROR_BADPROFILE -> "Profile cannot be recognized (profile.json is damaged or from another app)";
            case ERROR_EXIST -> "Content already exists";
            case ERROR_MISSINGFILES -> "Content is incomplete";
            case ERROR_UNTRUSTPROFILE -> "Content cannot be trusted";
            default -> "Unable to install content";
        };
        return e != null && e.getMessage() != null ? text + "\n" + e.getMessage() : text;
    }

    // Catalogs list some names twice from different release folders, and these are not always the same
    // file (WinNative's two Proton-11.0-1-arm64ec-steam-unix are 103 MB and 300 MB builds). Keep both and
    // add the release folder, or the file type when the folder matches, so the entries can be told apart.
    private static void labelSameNamedProfiles(ArrayList<ContentProfile> profiles) {
        HashMap<String, Integer> counts = new HashMap<>();
        for (ContentProfile p : profiles) counts.merge(p.type + "|" + p.verName, 1, Integer::sum);
        HashMap<String, Integer> folderCounts = new HashMap<>();
        for (ContentProfile p : profiles) {
            if (counts.get(p.type + "|" + p.verName) > 1) folderCounts.merge(p.type + "|" + p.verName + "|" + releaseFolder(p.remoteUrl), 1, Integer::sum);
        }
        for (ContentProfile p : profiles) {
            if (counts.get(p.type + "|" + p.verName) < 2) continue;
            String folder = releaseFolder(p.remoteUrl);
            boolean folderUnique = folderCounts.get(p.type + "|" + p.verName + "|" + folder) == 1;
            String ext = p.remoteUrl.substring(p.remoteUrl.lastIndexOf('.') + 1);
            p.verName = p.verName + " (" + (folderUnique ? folder : ext) + ")";
        }
    }

    private static String releaseFolder(String url) {
        int i = url.indexOf("/download/");
        if (i < 0) return "";
        String rest = url.substring(i + 10);
        int slash = rest.indexOf('/');
        return slash > 0 ? rest.substring(0, slash) : rest;
    }

    /**
     * One catalog entry (contents.json) as a profile: address, name, the package's own name, type and build. Null
     * when it has no address or is of a type this app cannot install. The Wine downloader reads its entries with this
     * too, so both screens take a catalog entry for the same thing.
     */
    public static ContentProfile readCatalogEntry(JSONObject object, int index) {
        String url = object.optString("remoteUrl", object.optString("url", ""));
        if (url.isEmpty()) return null;

        ContentProfile remoteProfile = new ContentProfile();
        remoteProfile.remoteUrl = url;

        String verName = object.optString("verName", object.optString("versionName", object.optString("name", "")));
        if (verName.isEmpty() || verName.equalsIgnoreCase("null")) {
            try {
                String filename = new File(new java.net.URL(url).getPath()).getName();
                verName = filename.replace(".wcp", "").replace(".tzst", "").replace(".tar.xz", "").replace(".txz", "");
            } catch (Exception e) {
                verName = "Component-" + index;
            }
        }
        remoteProfile.verName = verName;
        // Banner's catalog shows "Proton-10.0-4-arm64ec (v20)" and gives the package's own name apart.
        if (object.has("verName") && object.has("versionName"))
            remoteProfile.packageVerName = object.optString("versionName", null);

        String typeStr = object.optString("type", "").trim();
        ContentProfile.ContentType explicitType = ContentProfile.ContentType.getTypeByName(typeStr);

        if (explicitType == ContentProfile.ContentType.CONTENT_TYPE_WINE && verName.toLowerCase().contains("proton")) {
            // StevenMX lists proton-10-arm64ec as type "Wine".
            remoteProfile.type = ContentProfile.ContentType.CONTENT_TYPE_PROTON;
        } else if (explicitType != null) {
            remoteProfile.type = explicitType;
        } else {
            String lowerAll = (typeStr + " " + verName + " " + url).toLowerCase();

            if (lowerAll.contains("d7vk")) {
                remoteProfile.type = ContentProfile.ContentType.CONTENT_TYPE_D7VK;
            } else if (lowerAll.contains("vkd3d") || lowerAll.contains("d3d12")) {
                remoteProfile.type = ContentProfile.ContentType.CONTENT_TYPE_VKD3D;
            } else if (lowerAll.contains("dxvk") || lowerAll.contains("d8vk") || lowerAll.contains("d9vk") || lowerAll.contains("d3d9") || lowerAll.contains("d3d11") || lowerAll.contains("dxgi")) {
                remoteProfile.type = ContentProfile.ContentType.CONTENT_TYPE_DXVK;
            } else if (lowerAll.contains("fexcore") || lowerAll.contains("fex-core") || lowerAll.contains("wow64fex")) {
                remoteProfile.type = ContentProfile.ContentType.CONTENT_TYPE_FEXCORE;
            } else if (lowerAll.contains("wowbox64") || lowerAll.contains("wow-box64")) {
                remoteProfile.type = ContentProfile.ContentType.CONTENT_TYPE_WOWBOX64;
            } else if (lowerAll.contains("box64") && !lowerAll.contains("fex")) {
                remoteProfile.type = ContentProfile.ContentType.CONTENT_TYPE_BOX64;
            } else if (lowerAll.contains("fex-") || lowerAll.contains("_fex") || lowerAll.contains("-fex") || lowerAll.contains("/fex")) {
                remoteProfile.type = ContentProfile.ContentType.CONTENT_TYPE_FEXCORE;
            } else if (typeStr.equalsIgnoreCase("Proton") || lowerAll.contains("proton") || lowerAll.contains("wine-ge") || lowerAll.contains("winege")) {
                remoteProfile.type = ContentProfile.ContentType.CONTENT_TYPE_PROTON;
            } else if (typeStr.equalsIgnoreCase("Wine") || lowerAll.contains("wine")) {
                remoteProfile.type = ContentProfile.ContentType.CONTENT_TYPE_WINE;
            } else {
                // A type this app can't install (e.g. Banner's "Turnip" GPU driver zips such as
                // Rutabaga) used to fall back to Wine and show up in the Wine list. Skip it.
                return null;
            }
        }

        int verCode = 0;
        if (object.has("verCode")) {
            try {
                verCode = object.getInt("verCode");
            } catch (Exception e) {
                try {
                    verCode = Integer.parseInt(object.getString("verCode").trim());
                } catch (Exception ignored) {}
            }
        } else if (object.has("versionCode")) {
            verCode = object.optInt("versionCode", 0);
        }
        remoteProfile.verCode = verCode;
        return remoteProfile;
    }

    /** Reads a catalog (null clears it); returns why it could not be read, or null. */
    public synchronized String setRemoteProfiles(String json) {
        String problem = null;
        try {
            ArrayList<ContentProfile> newProfiles = new ArrayList<>();

            if (json != null && !json.isEmpty()) {
                JSONArray content = new JSONArray(json);
                for (int i = 0; i < content.length(); i++) {
                    try {
                        JSONObject object = content.getJSONObject(i);
                        ContentProfile remoteProfile = readCatalogEntry(object, i);
                        if (remoteProfile == null) continue;
                        String url = remoteProfile.remoteUrl;
                        // Check explicit date fields in JSON
                        long releaseDate = 0L;
                        String dateStr = object.optString("date", object.optString("releaseDate", object.optString("uploadedAt", "")));
                        if (!dateStr.isEmpty()) {
                            try {
                                releaseDate = java.time.Instant.parse(dateStr).toEpochMilli();
                            } catch (Exception ignored) {}
                        }
                        if (releaseDate == 0L) {
                            releaseDate = estimateReleaseDate(remoteProfile.verName, url);
                        }
                        remoteProfile.releaseDate = releaseDate;

                        newProfiles.add(remoteProfile);
                    } catch (Exception e) {
                        Log.w("ContentsManager", "Error parsing remote profile at index " + i, e);
                    }
                }
            }
            labelSameNamedProfiles(newProfiles);
            remoteProfiles = newProfiles;
        } catch (Exception e) {
            Log.e("ContentsManager", "Failed to parse remote JSON", e);
            remoteProfiles = new ArrayList<>();
            problem = "The catalog is not a valid contents.json: " + e.getMessage();
        }
        syncContents();
        return problem;
    }

    public static final java.util.Map<String, String> sizeCache = new java.util.concurrent.ConcurrentHashMap<>();
    public static final java.util.Map<String, Long> dateCache = new java.util.concurrent.ConcurrentHashMap<>();

    public static void fetchRemoteSizeAsync(ContentProfile profile, Runnable onFetched) {
        if (profile == null || profile.remoteUrl == null || profile.remoteUrl.isEmpty()) return;
        if (sizeCache.containsKey(profile.remoteUrl)) {
            profile.sizeFormatted = sizeCache.get(profile.remoteUrl);
            if (dateCache.containsKey(profile.remoteUrl)) {
                profile.releaseDate = dateCache.get(profile.remoteUrl);
            }
            if (onFetched != null) onFetched.run();
            return;
        }

        java.util.concurrent.Executors.newSingleThreadExecutor().execute(() -> {
            try {
                java.net.URL url = new java.net.URL(profile.remoteUrl);
                java.net.HttpURLConnection conn = (java.net.HttpURLConnection) url.openConnection();
                conn.setRequestMethod("HEAD");
                conn.setRequestProperty("User-Agent", "Mozilla/5.0");
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);
                conn.connect();

                long length = conn.getContentLengthLong();
                if (length > 0) {
                    profile.size = length;
                    profile.sizeFormatted = Downloader.formatFileSize(length);
                    sizeCache.put(profile.remoteUrl, profile.sizeFormatted);
                }

                long lastModified = conn.getLastModified();
                if (lastModified > 0) {
                    profile.releaseDate = lastModified;
                    dateCache.put(profile.remoteUrl, lastModified);
                }

                if (onFetched != null) onFetched.run();
                conn.disconnect();
            } catch (Exception ignored) {}
        });
    }

    public static long estimateReleaseDate(String verName, String url) {
        if (verName == null) verName = "";
        if (url == null) url = "";
        String combined = (verName + " " + url).toLowerCase();

        // 1. Try 6-digit date like 241214 (YYMMDD -> 2024-12-14)
        java.util.regex.Matcher m6 = java.util.regex.Pattern.compile("(?:20)?(2[0-9])(0[1-9]|1[0-2])(0[1-9]|[12][0-9]|3[01])").matcher(combined);
        if (m6.find()) {
            try {
                int yy = Integer.parseInt(m6.group(1)) + 2000;
                int mm = Integer.parseInt(m6.group(2));
                int dd = Integer.parseInt(m6.group(3));
                return java.time.LocalDate.of(yy, mm, dd).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli();
            } catch (Exception ignored) {}
        }

        // 2. Try 4-digit date like 2608, 2601, 2512 (YYMM -> 2026-08)
        java.util.regex.Matcher m4 = java.util.regex.Pattern.compile("\\b(2[3-9])(0[1-9]|1[0-2])\\b").matcher(combined);
        if (m4.find()) {
            try {
                int yy = Integer.parseInt(m4.group(1)) + 2000;
                int mm = Integer.parseInt(m4.group(2));
                return java.time.LocalDate.of(yy, mm, 1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli();
            } catch (Exception ignored) {}
        }

        // 3. Try Wine version major (wine-11 -> 2026, wine-10 -> 2025, wine-9 -> 2024, wine-8 -> 2023)
        java.util.regex.Matcher mWine = java.util.regex.Pattern.compile("(?:wine|proton)[-_]?(?:ge[-_]?)?([0-9]+)(?:\\.([0-9]+))?").matcher(combined);
        if (mWine.find()) {
            try {
                int major = Integer.parseInt(mWine.group(1));
                int minor = mWine.group(2) != null ? Integer.parseInt(mWine.group(2)) : 0;
                int year = 2015 + major;
                int month = Math.min(12, Math.max(1, (minor % 12) + 1));
                return java.time.LocalDate.of(year, month, 1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli();
            } catch (Exception ignored) {}
        }

        // 4. Try DXVK / D7VK / VKD3D versions
        java.util.regex.Matcher mDxvk = java.util.regex.Pattern.compile("(?:dxvk|d7vk|d8vk|d9vk|vkd3d)[-_]?([0-9]+)\\.([0-9]+)(?:\\.([0-9]+))?").matcher(combined);
        if (mDxvk.find()) {
            try {
                int major = Integer.parseInt(mDxvk.group(1));
                int minor = Integer.parseInt(mDxvk.group(2));
                int patch = mDxvk.group(3) != null ? Integer.parseInt(mDxvk.group(3)) : 0;
                int year = major >= 3 ? 2026 : (major == 2 ? 2022 + Math.min(4, minor / 3) : 2020);
                int month = Math.min(12, Math.max(1, (minor % 12) + 1));
                return java.time.LocalDate.of(year, month, Math.min(28, patch * 3 + 1)).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli();
            } catch (Exception ignored) {}
        }

        // 5. Try WOWBox64 / Box64 versions
        java.util.regex.Matcher mBox = java.util.regex.Pattern.compile("(?:wowbox64|box64)[-_]?0\\.([0-9]+)(?:\\.([0-9]+))?").matcher(combined);
        if (mBox.find()) {
            try {
                int minor = Integer.parseInt(mBox.group(1));
                int patch = mBox.group(2) != null ? Integer.parseInt(mBox.group(2)) : 0;
                int year = minor >= 4 ? 2025 + (patch >= 5 ? 1 : 0) : 2023 + (minor / 2);
                int month = Math.min(12, Math.max(1, (patch * 2 % 12) + 1));
                return java.time.LocalDate.of(year, month, 1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli();
            } catch (Exception ignored) {}
        }

        // 6. Generic semantic version fallback (e.g. 2.7.1, 3.0.1, 0.4.5)
        java.util.regex.Matcher mSem = java.util.regex.Pattern.compile("([0-9]+)\\.([0-9]+)(?:\\.([0-9]+))?").matcher(combined);
        if (mSem.find()) {
            try {
                int major = Integer.parseInt(mSem.group(1));
                int minor = Integer.parseInt(mSem.group(2));
                int patch = mSem.group(3) != null ? Integer.parseInt(mSem.group(3)) : 0;
                int year = major >= 10 ? 2015 + major : (major >= 2 ? 2022 + major : 2023);
                int month = Math.min(12, Math.max(1, (minor % 12) + 1));
                return java.time.LocalDate.of(year, month, Math.min(28, patch + 1)).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli();
            } catch (Exception ignored) {}
        }

        return 0L;
    }

    public synchronized void syncContents() {
        profilesMap = new HashMap<>();

        for (ContentProfile.ContentType type : ContentProfile.ContentType.values()) {
            profilesMap.put(type, new LinkedList<>());
        }

        for (ContentProfile.ContentType type : ContentProfile.ContentType.values()) {
            List<ContentProfile> profiles = profilesMap.get(type);

            // Load local profiles from disk
            File typeFile = getContentTypeDir(context, type);
            File[] fileList = typeFile.listFiles();
            if (fileList != null) {
                for (File file : fileList) {
                    if (!file.isDirectory()) continue;
                    // An empty folder is no content: one left by an older version (a Wine installed without a profile
                    // also got an empty contents/<type>/<name>-1) would hide the real one. Removed once it is clearly
                    // not an install just starting (those fill theirs at once); File.delete only takes it if empty.
                    String[] inside = file.list();
                    if (inside != null && inside.length == 0) {
                        if (System.currentTimeMillis() - file.lastModified() > 60_000L && !file.delete())
                            Log.w("ContentsManager", "Could not remove the empty folder " + file);
                        continue;
                    }
                    File proFile = new File(file, PROFILE_NAME);
                    ContentProfile profile = null;
                    if (proFile.exists() && proFile.isFile()) {
                        profile = readProfile(proFile);
                    }

                    if (profile == null) {
                        profile = createFallbackProfile(type, file);
                    }

                    if (profile != null) {
                        if (profile.type == null) profile.type = type;
                        profile.installDir = file;
                        if (profile.type == type) profiles.add(profile);
                    }
                }
            }

            // Also check /opt/ for installed Wine/Proton runtimes
            if (type == ContentProfile.ContentType.CONTENT_TYPE_WINE || type == ContentProfile.ContentType.CONTENT_TYPE_PROTON) {
                File optDir = new File(context.getFilesDir(), "imagefs/opt");
                File[] optFiles = optDir.listFiles();
                if (optFiles != null) {
                    for (File f : optFiles) {
                        if (f.isDirectory() && (f.getName().startsWith("wine-") || f.getName().startsWith("proton-"))) {
                            ContentProfile p = new ContentProfile();
                            p.type = f.getName().startsWith("proton-") ? ContentProfile.ContentType.CONTENT_TYPE_PROTON : ContentProfile.ContentType.CONTENT_TYPE_WINE;
                            p.verName = f.getName();
                            p.verCode = 1;
                            p.wineBinPath = f.getAbsolutePath() + "/bin";
                            p.wineLibPath = f.getAbsolutePath() + "/lib";
                            p.winePrefixPack = f.getAbsolutePath() + "/prefixPack.txz";
                            p.installDir = f;
                            boolean exists = false;
                            for (ContentProfile cp : profiles) {
                                if (cp.verName != null && cp.verName.equalsIgnoreCase(p.verName)) {
                                    exists = true;
                                    break;
                                }
                            }
                            if (!exists) profiles.add(p);
                        }
                    }
                }
            }

            // Add remote profiles. A catalog entry that is already installed is shown once, as that entry, carrying
            // its installed copy (marked installed, no download button); the installed copy is not listed apart.
            if (remoteProfiles != null) {
                List<ContentProfile> installed = new ArrayList<>(profiles);
                List<ContentProfile> shownAsCatalogEntry = new ArrayList<>();
                for (ContentProfile remote : new ArrayList<>(remoteProfiles)) {
                    if (remote == null || remote.type != type) continue;
                    remote.installedAs = findInstalledCopy(remote, installed);
                    if (remote.installedAs != null) shownAsCatalogEntry.add(remote.installedAs);
                    profiles.add(remote);
                }
                profiles.removeAll(shownAsCatalogEntry);
            }
        }
    }

    private static final String INSTALLED_FROM = "installed_from_url:";

    // The installed copy of a catalog entry: the folder this app installed it into, else the same name and build.
    private ContentProfile findInstalledCopy(ContentProfile remote, List<ContentProfile> installed) {
        String recorded = preferences.getString(INSTALLED_FROM + remote.remoteUrl, null);
        if (recorded != null) {
            for (ContentProfile local : installed)
                if (local.installDir != null && recorded.equals(local.installDir.getAbsolutePath())) return local;
        }
        for (ContentProfile local : installed)
            if (ContentIdentity.isSame(local, remote)) return local;
        return null;
    }

    /** The folder a catalog download from url was installed into, while it is still there; else null. */
    public static File installedFrom(Context context, String url) {
        if (url == null) return null;
        String path = context.getSharedPreferences("contents_manager_prefs", Context.MODE_PRIVATE).getString(INSTALLED_FROM + url, null);
        if (path == null) return null;
        File dir = new File(path);
        return dir.isDirectory() ? dir : null;
    }

    /** Remembers which folder a catalog download was installed into, so its row shows it whatever the names say. */
    public void rememberInstalledFrom(String url, File installDir) {
        if (url == null || installDir == null) return;
        preferences.edit().putString(INSTALLED_FROM + url, installDir.getAbsolutePath()).apply();
    }

    private ContentProfile createFallbackProfile(ContentProfile.ContentType type, File installDir) {
        String dirName = installDir.getName();
        int dashIndex = dirName.lastIndexOf('-');
        if (dashIndex <= 0 || dashIndex >= dirName.length() - 1) return null;

        try {
            ContentProfile profile = new ContentProfile();
            profile.type = type;
            profile.verName = dirName.substring(0, dashIndex);
            profile.verCode = Integer.parseInt(dirName.substring(dashIndex + 1));
            return profile;
        } catch (Exception e) {
            return null;
        }
    }

    public void extraContentFile(Uri uri, OnInstallFinishedCallback callback) {
        String sourceName = null;
        try {
            sourceName = FileUtils.getUriFileName(context, uri);
        } catch (RuntimeException e) {
            // Not a content uri: the name is then read from its path.
        }
        extraContentFile(uri, getTmpDir(context), sourceName, callback);
    }

    /**
     * The imagefs/opt folder name for a Wine tarball without a profile, from its file name: lower case and starting with
     * "wine-" or "proton-", which is what the Wine lists and WineInfo recognise. "GE-Proton10-34.tar.xz" becomes
     * "proton-ge-proton10-34"; "wine-9.0-x86_64.tzst" stays "wine-9.0-x86_64".
     */
    public static String wineFolderName(String fileName) {
        String name = fileName.trim();
        for (String ext : new String[]{".tar.xz", ".tar.zst", ".tzst", ".txz", ".wcp", ".tar"}) {
            if (name.toLowerCase(java.util.Locale.ROOT).endsWith(ext)) {
                name = name.substring(0, name.length() - ext.length());
                break;
            }
        }
        name = name.toLowerCase(java.util.Locale.ROOT);
        if (name.startsWith("wine-") || name.startsWith("proton-")) return name;
        return (name.contains("proton") ? "proton-" : "wine-") + name;
    }

    // Extracts into the given staging directory, so several packages can be installed at the same time.
    public void extraContentFile(Uri uri, File file, OnInstallFinishedCallback callback) {
        extraContentFile(uri, file, null, callback);
    }

    /**
     * "sourceName" is the archive's own file name (from its URL or the file picker): a Wine tarball without a
     * profile.json is installed under it. Downloads are saved under fixed names, so it cannot be read from the uri.
     */
    public void extraContentFile(Uri uri, File file, String sourceName, OnInstallFinishedCallback callback) {
        FileUtils.delete(file);
        file.mkdirs();

        boolean ret = TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, context, uri, file);
        String error = TarCompressorUtils.getLastError();
        // XZ is tried only when the file is not zstd at all. A zstd package that failed on the way (an entry outside
        // its folder, a full phone, a write error) failed for that reason, and a second try would only hide it.
        if (!ret && TarCompressorUtils.isNotThisFormat(error)) {
            FileUtils.delete(file);
            file.mkdirs();
            ret = TarCompressorUtils.extract(TarCompressorUtils.Type.XZ, context, uri, file);
            // Neither format: the XZ attempt says so; otherwise its own reason is the real one.
            error = TarCompressorUtils.getLastError();
        }
        if (!ret) {
            boolean noSpace = error != null && (error.contains("ENOSPC") || error.contains("No space left"));
            InstallFailedReason reason = noSpace ? InstallFailedReason.ERROR_NOSPACE
                : TarCompressorUtils.isBadArchive(error) ? InstallFailedReason.ERROR_BADTAR : InstallFailedReason.ERROR_UNKNOWN;
            callback.onFailed(reason, new java.io.IOException(error));
            return;
        }

        File proFile = new File(file, PROFILE_NAME);
        if (!proFile.exists()) {
            // Auto-detect Wine/Proton tarball without a manifest
            File binDir = new File(file, "bin");
            File libDir = new File(file, "lib");
            if (binDir.exists() && libDir.exists()) {
                String source = sourceName != null && !sourceName.isEmpty() ? sourceName : new File(String.valueOf(uri.getPath())).getName();
                String name = wineFolderName(source);
                ContentProfile autoProfile = new ContentProfile();
                autoProfile.type = name.startsWith("proton-") ? ContentProfile.ContentType.CONTENT_TYPE_PROTON : ContentProfile.ContentType.CONTENT_TYPE_WINE;
                autoProfile.verName = name;
                autoProfile.verCode = 1;
                autoProfile.desc = "Auto-installed Wine runtime";
                autoProfile.wineBinPath = "bin";
                autoProfile.wineLibPath = "lib";
                autoProfile.winePrefixPack = "prefixPack.txz";
                finishInstallWineDirect(file, autoProfile, callback);
                return;
            }

            callback.onFailed(InstallFailedReason.ERROR_NOPROFILE, null);
            return;
        }

        ContentProfile profile = readProfile(proFile);
        if (profile == null) {
            callback.onFailed(InstallFailedReason.ERROR_BADPROFILE, null);
            return;
        }

        callback.onSucceed(profile);
    }

    private void finishInstallWineDirect(File srcDir, ContentProfile profile, OnInstallFinishedCallback callback) {
        File optDir;
        try {
            optDir = com.winlator.cmod.core.PathSafety.child(new File(context.getFilesDir(), "imagefs/opt"), profile.verName);
        } catch (java.io.IOException e) {
            callback.onFailed(InstallFailedReason.ERROR_BADPROFILE, new java.io.IOException("The package's file name \"" + profile.verName
                + "\" cannot be a folder name. " + e.getMessage()));
            return;
        }
        if (optDir.exists()) {
            // Copying into it would mix two builds' files.
            callback.onFailed(InstallFailedReason.ERROR_EXIST, new java.io.IOException(optDir + " is already there. Remove that version in Contents first."));
            return;
        }
        if (!keepOnlyInnerLinks(srcDir, profile, callback)) return;

        // Moved, not copied: a copy left out the tarball's own links (lib/*.so -> ...), and a move keeps them as they are.
        optDir.getParentFile().mkdirs();
        if (srcDir.renameTo(optDir)) {
            profile.installedDirect = true;
            profile.installDir = optDir;
            callback.onSucceed(profile);
            return;
        }
        optDir.mkdirs();

        if (FileUtils.copy(srcDir, optDir)) {
            FileUtils.delete(srcDir);
            profile.installedDirect = true;
            profile.installDir = optDir;
            callback.onSucceed(profile);
        } else {
            FileUtils.delete(optDir);
            callback.onFailed(InstallFailedReason.ERROR_UNKNOWN, new java.io.IOException("Could not copy " + srcDir + " to " + optDir
                + " (free space: " + com.winlator.cmod.core.StringUtils.formatBytes(optDir.getUsableSpace()) + ")"));
        }
    }

    /**
     * A package keeps only the links that lead to its own files: one out of it (to "/", "../../", another app folder)
     * would let whatever reads it later read elsewhere. Those are removed and the player is told which; one that cannot
     * be removed fails the install. Returns whether the install can go on.
     */
    private boolean keepOnlyInnerLinks(File packageDir, ContentProfile profile, OnInstallFinishedCallback callback) {
        // Links into imagefs are the app's own Linux files (a package may point at its libraries): kept as well.
        List<String> removed = removeLinksLeadingOut(packageDir, new File(context.getFilesDir(), "imagefs"));
        for (String link : removed) {
            if (!link.endsWith("(could not be removed)")) continue;
            FileUtils.delete(packageDir);
            callback.onFailed(InstallFailedReason.ERROR_UNKNOWN, new java.io.IOException("The package has a link that leads out of it and could not be removed: " + link));
            return false;
        }
        if (!removed.isEmpty())
            com.winlator.cmod.core.ErrorReport.report(context, "Links removed from " + profile.verName,
                "These links in the package led out of it and were not installed:\n" + String.join("\n", removed.subList(0, Math.min(12, removed.size())))
                    + (removed.size() > 12 ? "\n... (" + removed.size() + " in all)" : ""));
        return true;
    }

    /**
     * Deletes every link under root (links not followed) whose target, resolved, is neither inside root nor inside one
     * of the allowed folders; returns "path -> target" for each.
     */
    static List<String> removeLinksLeadingOut(File root, File... allowed) {
        List<String> removed = new ArrayList<>();
        java.util.ArrayDeque<File> folders = new java.util.ArrayDeque<>();
        folders.add(root);
        while (!folders.isEmpty()) {
            File[] children = folders.poll().listFiles();
            if (children == null) continue;
            for (File child : children) {
                if (FileUtils.isSymlink(child)) {
                    if (com.winlator.cmod.core.PathSafety.isInside(root, child)) continue;
                    boolean intoAllowed = false;
                    for (File dir : allowed) intoAllowed |= com.winlator.cmod.core.PathSafety.isInside(dir, child);
                    if (intoAllowed) continue;
                    String target;
                    try {
                        target = java.nio.file.Files.readSymbolicLink(child.toPath()).toString();
                    } catch (java.io.IOException e) {
                        target = "?";
                    }
                    String path = root.toPath().relativize(child.toPath()) + " -> " + target;
                    removed.add(child.delete() ? path : path + " (could not be removed)");
                }
                else if (child.isDirectory()) folders.add(child);
            }
        }
        return removed;
    }

    /**
     * Copies an installed content's files where its profile says (DLLs into the prefix, box64 into imagefs). Only ever
     * from its own folder and into imagefs. What could not be copied is told when the game starts (a session problem);
     * returns whether everything was.
     */
    public boolean applyContent(ContentProfile profile) {
        if (profile == null) return false;
        String what = profile.type + " " + profile.verName;
        File installDir = profile.installDir != null ? profile.installDir : getInstallDir(context, profile);
        if (profile.installDir == null && !com.winlator.cmod.core.PathSafety.isInside(getContentTypeDir(context, profile.type), installDir)) {
            com.winlator.cmod.core.ErrorReport.addSessionProblem(what + " was not applied: its name does not make a folder inside " + getContentTypeDir(context, profile.type) + ".");
            return false;
        }
        if (!installDir.isDirectory()) {
            com.winlator.cmod.core.ErrorReport.addSessionProblem(what + " could not be applied: its folder " + installDir
                + " is missing. Install it again from Contents, or pick another version.");
            return false;
        }
        File rootDir = new File(context.getFilesDir(), "imagefs");
        List<String> failed = new ArrayList<>();

        // Everything here comes from the package: its own links are never followed nor copied (FileUtils.copyUntrusted),
        // and nothing is written outside imagefs, links in the prefix resolved.
        if (profile.fileList != null && !profile.fileList.isEmpty()) {
            for (ContentProfile.ContentFile file : profile.fileList) {
                if (file.source == null || file.target == null) continue;
                File src = new File(installDir, file.source);
                File dst = new File(getPathFromTemplate(file.target));
                // The names come from the package's profile.json: "../" or an absolute path must not reach anything else.
                if (!com.winlator.cmod.core.PathSafety.isInside(installDir, src)) {
                    failed.add(file.source + ": outside the package's folder, refused");
                    continue;
                }
                if (!src.exists() && !FileUtils.isSymlink(src)) continue;
                failed.addAll(FileUtils.copyUntrusted(src, installDir, dst, rootDir));
            }
        } else {
            // Fallback for directory structures without explicit profile file lists
            File sys32 = new File(rootDir, ImageFs.WINEPREFIX + "/drive_c/windows/system32");
            File syswow64 = new File(rootDir, ImageFs.WINEPREFIX + "/drive_c/windows/syswow64");
            File binDir = new File(rootDir, "usr/local/bin");

            if (profile.type == ContentProfile.ContentType.CONTENT_TYPE_DXVK || profile.type == ContentProfile.ContentType.CONTENT_TYPE_VKD3D) {
                // Check x64 / x86 / x32 subfolders
                File x64Dir = new File(installDir, "x64");
                File x32Dir = new File(installDir, "x32");
                if (!x32Dir.exists() && !FileUtils.isSymlink(x32Dir)) x32Dir = new File(installDir, "x86");

                if (x64Dir.exists() || FileUtils.isSymlink(x64Dir)) failed.addAll(FileUtils.copyUntrusted(x64Dir, installDir, sys32, rootDir));
                if (x32Dir.exists() || FileUtils.isSymlink(x32Dir)) failed.addAll(FileUtils.copyUntrusted(x32Dir, installDir, syswow64, rootDir));

                // If DLLs are placed directly in the install directory root
                File[] rootFiles = installDir.listFiles();
                if (rootFiles != null) {
                    for (File f : rootFiles) {
                        if (!f.getName().toLowerCase().endsWith(".dll") || f.isDirectory() && !FileUtils.isSymlink(f)) continue;
                        failed.addAll(FileUtils.copyUntrusted(f, installDir, new File(sys32, f.getName()), rootDir));
                        failed.addAll(FileUtils.copyUntrusted(f, installDir, new File(syswow64, f.getName()), rootDir));
                    }
                }
            } else if (profile.type == ContentProfile.ContentType.CONTENT_TYPE_BOX64) {
                File box64Bin = new File(installDir, "box64");
                if (box64Bin.exists() || FileUtils.isSymlink(box64Bin)) {
                    File dst = new File(binDir, "box64");
                    List<String> problems = FileUtils.copyUntrusted(box64Bin, installDir, dst, rootDir);
                    if (problems.isEmpty()) FileUtils.chmod(dst, 0755);
                    failed.addAll(problems);
                }
            } else if (profile.type == ContentProfile.ContentType.CONTENT_TYPE_WOWBOX64) {
                File wowDll = new File(installDir, "wowbox64.dll");
                if (wowDll.exists() || FileUtils.isSymlink(wowDll)) failed.addAll(FileUtils.copyUntrusted(wowDll, installDir, new File(sys32, "wowbox64.dll"), rootDir));
            }
        }

        if (failed.isEmpty()) return true;
        com.winlator.cmod.core.ErrorReport.addSessionProblem(what + ": " + failed.size() + " file(s) could not be copied: "
            + String.join(", ", failed.subList(0, Math.min(8, failed.size()))) + (failed.size() > 8 ? "..." : "")
            + " (free space: " + com.winlator.cmod.core.StringUtils.formatBytes(rootDir.getUsableSpace()) + ")");
        return false;
    }

    public String getPathFromTemplate(String template) {
        if (template == null) return "";
        File rootDir = new File(context.getFilesDir(), "imagefs");
        String sys32 = rootDir.getAbsolutePath() + "/" + ImageFs.WINEPREFIX + "/drive_c/windows/system32";
        String syswow64 = rootDir.getAbsolutePath() + "/" + ImageFs.WINEPREFIX + "/drive_c/windows/syswow64";
        String bin = rootDir.getAbsolutePath() + "/usr/local/bin";
        String lib = rootDir.getAbsolutePath() + "/usr/local/lib";

        return template.replace("${system32}", sys32)
                       .replace("${syswow64}", syswow64)
                       .replace("${bindir}", bin)
                       .replace("${libdir}", lib)
                       .replace("${rootdir}", rootDir.getAbsolutePath());
    }

    public void finishInstallContent(ContentProfile profile, OnInstallFinishedCallback callback) {
        finishInstallContent(profile, getTmpDir(context), callback);
    }

    public void finishInstallContent(ContentProfile profile, File stagingDir, OnInstallFinishedCallback callback) {
        if (profile.type == null) {
            callback.onFailed(InstallFailedReason.ERROR_BADPROFILE, new java.io.IOException("profile.json gives no type this app knows"));
            return;
        }
        // The folder is named from the package's own profile.json: it must be one plain name inside contents/<type>.
        File installPath;
        try {
            installPath = com.winlator.cmod.core.PathSafety.child(getContentTypeDir(context, profile.type), profile.verName + "-" + profile.verCode);
        } catch (java.io.IOException e) {
            callback.onFailed(InstallFailedReason.ERROR_BADPROFILE, new java.io.IOException("The package's profile.json names it \""
                + profile.verName + "\", which cannot be a folder name. " + e.getMessage()));
            return;
        }
        if (installPath.exists()) {
            // The same package installed before, whatever name the catalog gave it: not a failure. Only profile.json is
            // compared (this runs on the screen's thread): type, name and build, then all the rest of it.
            PackageMatch match = comparePackages(new File(installPath, PROFILE_NAME), new File(stagingDir, PROFILE_NAME));
            if (match == PackageMatch.SAME) {
                FileUtils.delete(stagingDir);
                profile.installDir = installPath;
                profile.alreadyInstalled = true;
                callback.onSucceed(profile);
                return;
            }
            callback.onFailed(InstallFailedReason.ERROR_EXIST, new java.io.IOException(match == PackageMatch.DIFFERENT_CONTENT
                ? "A different " + profile.verName + " (same name and build) is already installed in " + installPath + ". Remove it in Contents first to replace it."
                : installPath + " is already there. Remove that version in Contents first."));
            return;
        }
        if (!keepOnlyInnerLinks(stagingDir, profile, callback)) return;

        if (!installPath.mkdirs()) {
            callback.onFailed(InstallFailedReason.ERROR_UNKNOWN, new java.io.IOException("Could not create the folder " + installPath));
            return;
        }

        if (!stagingDir.renameTo(installPath)) {
            FileUtils.delete(installPath);
            callback.onFailed(InstallFailedReason.ERROR_UNKNOWN, new java.io.IOException("Could not move " + stagingDir + " to " + installPath));
            return;
        }

        profile.installDir = installPath;
        callback.onSucceed(profile);
    }

    enum PackageMatch { OTHER, SAME, DIFFERENT_CONTENT }

    /**
     * How the installed package's profile.json compares with the one of a package about to be installed: OTHER when
     * type, name or build differ (or one cannot be read), SAME when the whole profile.json is the same (description,
     * file list and all, in any key order), DIFFERENT_CONTENT when only type, name and build match: two builds that
     * share a name ("Wine 9.20-x86_64" build 0 from two sources) are not taken for each other.
     */
    PackageMatch comparePackages(File installedProfile, File stagedProfile) {
        if (!installedProfile.isFile() || !stagedProfile.isFile()) return PackageMatch.OTHER;
        ContentProfile installed = readProfile(installedProfile), staged = readProfile(stagedProfile);
        if (installed == null || staged == null || installed.type == null || installed.type != staged.type
            || installed.verName == null || !installed.verName.equals(staged.verName) || installed.verCode != staged.verCode)
            return PackageMatch.OTHER;
        try {
            Object a = new org.json.JSONTokener(FileUtils.readString(installedProfile)).nextValue();
            Object b = new org.json.JSONTokener(FileUtils.readString(stagedProfile)).nextValue();
            return canonical(a).equals(canonical(b)) ? PackageMatch.SAME : PackageMatch.DIFFERENT_CONTENT;
        } catch (Exception e) {
            return PackageMatch.DIFFERENT_CONTENT;
        }
    }

    // A JSON value as text with its keys sorted, so two equal profiles compare equal whatever their layout.
    private static String canonical(Object value) throws org.json.JSONException {
        if (value instanceof JSONObject) {
            JSONObject object = (JSONObject) value;
            java.util.TreeSet<String> keys = new java.util.TreeSet<>();
            for (java.util.Iterator<String> it = object.keys(); it.hasNext(); ) keys.add(it.next());
            StringBuilder sb = new StringBuilder("{");
            for (String key : keys) sb.append(JSONObject.quote(key)).append(':').append(canonical(object.get(key))).append(',');
            return sb.append('}').toString();
        }
        if (value instanceof JSONArray) {
            JSONArray array = (JSONArray) value;
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < array.length(); i++) sb.append(canonical(array.get(i))).append(',');
            return sb.append(']').toString();
        }
        if (value instanceof String) return JSONObject.quote((String) value);
        return String.valueOf(value);
    }

    public ContentProfile readProfile(File file) {
        try {
            ContentProfile profile = new ContentProfile();
            JSONObject profileJSONObject = new JSONObject(FileUtils.readString(file));
            String typeName = profileJSONObject.optString(ContentProfile.MARK_TYPE, "");
            String verName = profileJSONObject.optString(ContentProfile.MARK_VERSION_NAME, profileJSONObject.optString("verName", profileJSONObject.optString("name", "")));
            int verCode = profileJSONObject.optInt(ContentProfile.MARK_VERSION_CODE, profileJSONObject.optInt("verCode", 0));
            String desc = profileJSONObject.optString(ContentProfile.MARK_DESC, profileJSONObject.optString("description", ""));

            profile.type = ContentProfile.ContentType.getTypeByName(typeName);
            profile.verName = verName;
            profile.verCode = verCode;
            profile.desc = desc;
            profile.releaseDate = estimateReleaseDate(verName, "");

            if (profileJSONObject.has(ContentProfile.MARK_FILE_LIST)) {
                JSONArray filesArray = profileJSONObject.optJSONArray(ContentProfile.MARK_FILE_LIST);
                if (filesArray != null) {
                    List<ContentProfile.ContentFile> fileList = new ArrayList<>();
                    for (int i = 0; i < filesArray.length(); i++) {
                        JSONObject fileObj = filesArray.optJSONObject(i);
                        if (fileObj != null) {
                            ContentProfile.ContentFile cf = new ContentProfile.ContentFile();
                            cf.source = fileObj.optString(ContentProfile.MARK_FILE_SOURCE, "");
                            cf.target = fileObj.optString(ContentProfile.MARK_FILE_TARGET, "");
                            if (!cf.source.isEmpty() && !cf.target.isEmpty()) {
                                fileList.add(cf);
                            }
                        }
                    }
                    profile.fileList = fileList;
                }
            }

            if (typeName.equals(ContentProfile.ContentType.CONTENT_TYPE_WINE.toString()) || typeName.equals(ContentProfile.ContentType.CONTENT_TYPE_PROTON.toString())) {
                JSONObject wineJSONObject = profileJSONObject.optJSONObject(ContentProfile.MARK_WINE);
                if (wineJSONObject != null) {
                    profile.wineLibPath = wineJSONObject.optString(ContentProfile.MARK_WINE_LIBPATH, "lib");
                    profile.wineBinPath = wineJSONObject.optString(ContentProfile.MARK_WINE_BINPATH, "bin");
                    profile.winePrefixPack = wineJSONObject.optString(ContentProfile.MARK_WINE_PREFIX_PACK, "prefixPack.txz");
                }
            }

            return profile;
        } catch (Exception e) {
            return null;
        }
    }

    public static File getContentDir(Context context) {
        File dir = new File(context.getFilesDir(), ContentDirName.CONTENT_MAIN_DIR_NAME.toString());
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public static File getContentTypeDir(Context context, ContentProfile.ContentType type) {
        String subName = switch (type) {
            case CONTENT_TYPE_WINE -> ContentDirName.CONTENT_WINE_DIR_NAME.toString();
            case CONTENT_TYPE_PROTON -> ContentDirName.CONTENT_PROTON_DIR_NAME.toString();
            case CONTENT_TYPE_DXVK -> ContentDirName.CONTENT_DXVK_DIR_NAME.toString();
            case CONTENT_TYPE_VKD3D -> ContentDirName.CONTENT_VKD3D_DIR_NAME.toString();
            case CONTENT_TYPE_BOX64 -> ContentDirName.CONTENT_BOX64_DIR_NAME.toString();
            case CONTENT_TYPE_WOWBOX64 -> ContentDirName.CONTENT_WOWBOX64_DIR_NAME.toString();
            case CONTENT_TYPE_FEXCORE -> ContentDirName.CONTENT_FEXCORE_DIR_NAME.toString();
            case CONTENT_TYPE_D7VK -> "d7vk";
            default -> "misc";
        };
        File dir = new File(getContentDir(context), subName);
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public static File getInstallDir(Context context, ContentProfile profile) {
        return new File(getContentTypeDir(context, profile.type), profile.verName + "-" + profile.verCode);
    }

    private static File getTmpDir(Context context) {
        File dir = new File(context.getCacheDir(), "contents_tmp");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    // Only the Contents screen's own unpacking folder; the rest of the cache belongs to others (a log zip being shared...).
    public static void cleanTmpDir(Context context) {
        FileUtils.delete(new File(context.getCacheDir(), "contents_tmp"));
    }

    public List<ContentProfile> getProfiles(ContentProfile.ContentType type) {
        if (profilesMap == null) syncContents();
        List<ContentProfile> list = profilesMap.get(type);
        return list != null ? list : new ArrayList<>();
    }

    public ContentProfile getProfileByEntryName(String entryName) {
        if (entryName == null || entryName.isEmpty()) return null;
        if (profilesMap == null) syncContents();

        String lowerEntry = entryName.toLowerCase();
        ContentProfile.ContentType preferredType = null;
        String queryVersion = entryName;

        if (lowerEntry.startsWith("fexcore-") || lowerEntry.startsWith("fex-")) {
            preferredType = ContentProfile.ContentType.CONTENT_TYPE_FEXCORE;
            queryVersion = entryName.substring(entryName.indexOf('-') + 1);
        } else if (lowerEntry.startsWith("wowbox64-") || lowerEntry.startsWith("wow-box64-")) {
            preferredType = ContentProfile.ContentType.CONTENT_TYPE_WOWBOX64;
            queryVersion = entryName.substring(entryName.indexOf('-', entryName.indexOf('-') + 1) + 1); // Handles wow-box64-
            if (lowerEntry.startsWith("wowbox64-")) queryVersion = entryName.substring(entryName.indexOf('-') + 1);
        } else if (lowerEntry.startsWith("box64-")) {
            preferredType = ContentProfile.ContentType.CONTENT_TYPE_BOX64;
            queryVersion = entryName.substring(entryName.indexOf('-') + 1);
        } else if (lowerEntry.startsWith("dxvk-")) {
            preferredType = ContentProfile.ContentType.CONTENT_TYPE_DXVK;
            queryVersion = entryName.substring(entryName.indexOf('-') + 1);
        } else if (lowerEntry.startsWith("d7vk-")) {
            preferredType = ContentProfile.ContentType.CONTENT_TYPE_D7VK;
            queryVersion = entryName.substring(entryName.indexOf('-') + 1);
        } else if (lowerEntry.startsWith("vkd3d-")) {
            preferredType = ContentProfile.ContentType.CONTENT_TYPE_VKD3D;
            queryVersion = entryName.substring(entryName.indexOf('-') + 1);
        } else if (lowerEntry.startsWith("proton-")) {
            preferredType = ContentProfile.ContentType.CONTENT_TYPE_PROTON;
            queryVersion = entryName.substring(entryName.indexOf('-') + 1);
        } else if (lowerEntry.startsWith("wine-")) {
            preferredType = ContentProfile.ContentType.CONTENT_TYPE_WINE;
            queryVersion = entryName.substring(entryName.indexOf('-') + 1);
        }

        if (preferredType != null) {
            List<ContentProfile> list = profilesMap.get(preferredType);
            String normalizedQuery = queryVersion.toLowerCase().replaceAll("^(dxvk|vkd3d|box64|wowbox64|fexcore|proton|wine)[-_]", "").trim();
            if (list != null) {
                for (ContentProfile p : list) {
                    if (p == null || p.verName == null) continue;
                    // The settings store a downloaded VKD3D as "verName-verCode" even when the code is 0, which
                    // getEntryName leaves out, so the name with its code is compared as well.
                    if (getEntryName(p).equalsIgnoreCase(entryName) || p.verName.equalsIgnoreCase(queryVersion) || getEntryName(p).equalsIgnoreCase(preferredType.toString() + "-" + queryVersion)
                        || (p.verName + "-" + p.verCode).equalsIgnoreCase(queryVersion)) return p;
                }
                // Names with or without their type prefix ("dxvk-2.5" saved as "2.5"), within this type only.
                for (ContentProfile p : list) {
                    if (p == null || p.verName == null) continue;
                    String normalizedVer = p.verName.toLowerCase().replaceAll("^(dxvk|vkd3d|box64|wowbox64|fexcore|proton|wine)[-_]", "").trim();
                    if (!normalizedQuery.isEmpty() && (normalizedVer.equalsIgnoreCase(normalizedQuery) || (normalizedVer + "-" + p.verCode).equalsIgnoreCase(normalizedQuery))) return p;
                }
            }
            // A graphics wrapper of another type would install the wrong DLLs; the built-in archives are the fallback.
            if (preferredType == ContentProfile.ContentType.CONTENT_TYPE_DXVK || preferredType == ContentProfile.ContentType.CONTENT_TYPE_VKD3D)
                return null;
        }

        String normalizedQuery = entryName.toLowerCase().replaceAll("^(dxvk|vkd3d|box64|wowbox64|fexcore|proton|wine)[-_]", "").trim();

        for (List<ContentProfile> list : profilesMap.values()) {
            for (ContentProfile p : list) {
                if (p == null) continue;
                String entry = getEntryName(p);
                String ver = p.verName != null ? p.verName : "";

                if (entry.equalsIgnoreCase(entryName) || ver.equalsIgnoreCase(entryName)) {
                    return p;
                }

                String normalizedEntry = entry.toLowerCase().replaceAll("^(dxvk|vkd3d|box64|wowbox64|fexcore|proton|wine)[-_]", "").trim();
                String normalizedVer = ver.toLowerCase().replaceAll("^(dxvk|vkd3d|box64|wowbox64|fexcore|proton|wine)[-_]", "").trim();

                if (!normalizedQuery.isEmpty() && (normalizedEntry.equalsIgnoreCase(normalizedQuery) || normalizedVer.equalsIgnoreCase(normalizedQuery))) {
                    return p;
                }
            }
        }
        return null;
    }

    public static String getEntryName(ContentProfile profile) {
        if (profile == null) return "";
        return profile.type.toString() + '-' + profile.verName + (profile.verCode > 0 ? "-" + profile.verCode : "");
    }

    public List<ContentProfile> getInstalledProfiles(ContentProfile.ContentType type) {
        List<ContentProfile> installed = new ArrayList<>();
        
        // 1. Local contents profiles in /contents/<type>/
        File typeFile = getContentTypeDir(context, type);
        File[] fileList = typeFile.listFiles();
        if (fileList != null) {
            for (File file : fileList) {
                if (!file.isDirectory()) continue;
                // An empty folder is no content (syncContents removes those left by older versions).
                String[] inside = file.list();
                if (inside != null && inside.length == 0) continue;
                File proFile = new File(file, PROFILE_NAME);
                ContentProfile profile = null;
                if (proFile.exists() && proFile.isFile()) {
                    profile = readProfile(proFile);
                }

                if (profile == null) {
                    profile = createFallbackProfile(type, file);
                }

                if (profile != null) {
                    if (profile.type == null) profile.type = type;
                    profile.installDir = file;
                    if (profile.type == type) {
                        profile.size = FileUtils.getDirectorySize(file);
                        profile.sizeFormatted = Downloader.formatFileSize(profile.size);
                        profile.releaseDate = estimateReleaseDate(profile.verName, "");
                        installed.add(profile);
                    }
                }
            }
        }

        // 2. /opt/ Wine/Proton directories
        if (type == ContentProfile.ContentType.CONTENT_TYPE_WINE || type == ContentProfile.ContentType.CONTENT_TYPE_PROTON) {
            File optDir = new File(context.getFilesDir(), "imagefs/opt");
            File[] optFiles = optDir.listFiles();
            if (optFiles != null) {
                for (File f : optFiles) {
                    if (f.isDirectory() && (f.getName().startsWith("wine-") || f.getName().startsWith("proton-"))) {
                        boolean isProton = f.getName().startsWith("proton-");
                        if ((type == ContentProfile.ContentType.CONTENT_TYPE_PROTON && isProton) || (type == ContentProfile.ContentType.CONTENT_TYPE_WINE && !isProton)) {
                            ContentProfile p = new ContentProfile();
                            p.type = type;
                            p.verName = f.getName();
                            p.verCode = 1;
                            p.wineBinPath = f.getAbsolutePath() + "/bin";
                            p.wineLibPath = f.getAbsolutePath() + "/lib";
                            p.winePrefixPack = f.getAbsolutePath() + "/prefixPack.txz";
                            p.installDir = f;
                            p.size = FileUtils.getDirectorySize(f);
                            p.sizeFormatted = Downloader.formatFileSize(p.size);
                            p.desc = "Installed Locally on Device (" + p.sizeFormatted + ")";
                            p.releaseDate = estimateReleaseDate(p.verName, "");
                            installed.add(p);
                        }
                    }
                }
            }
        }
        return installed;
    }

    public static String getContainerUsingWine(Context context, ContentProfile profile) {
        if (context == null || profile == null) return null;
        com.winlator.cmod.container.ContainerManager containerManager = new com.winlator.cmod.container.ContainerManager(context);
        String verName = profile.verName != null ? profile.verName.trim() : "";
        String entryName = getEntryName(profile).trim();

        for (com.winlator.cmod.container.Container container : containerManager.getContainers()) {
            String cWine = container.getWineVersion();
            if (cWine != null && !cWine.isEmpty()) {
                cWine = cWine.trim();
                if (cWine.equalsIgnoreCase(verName) || cWine.equalsIgnoreCase(entryName) || cWine.startsWith(verName) || (verName.startsWith(cWine) && !cWine.equals("proton-") && !cWine.equals("wine-"))) {
                    return container.getName();
                }
            }
        }
        return null;
    }

    /** Removes an installed content; returns the folder that could not be deleted, or null when all went. */
    public File removeContent(ContentProfile profile) {
        File failed = null;
        if (profile.installDir != null) {
            // Only the folder it is in: a same-named runtime elsewhere (imagefs/opt) is another install.
            if (profile.installDir.exists() && !FileUtils.delete(profile.installDir)) failed = profile.installDir;
            syncContents();
            return failed;
        }
        // Folders named from a profile: only deleted when they are where such a folder belongs.
        File installPath = getInstallDir(context, profile);
        if (com.winlator.cmod.core.PathSafety.isInside(getContentTypeDir(context, profile.type), installPath)
            && installPath.exists() && !FileUtils.delete(installPath)) failed = installPath;
        File optRoot = new File(context.getFilesDir(), "imagefs/opt");
        File optPath = new File(optRoot, String.valueOf(profile.verName));
        if (com.winlator.cmod.core.PathSafety.checkName(profile.verName) == null && com.winlator.cmod.core.PathSafety.isInside(optRoot, optPath)
            && optPath.exists() && !FileUtils.delete(optPath)) failed = optPath;
        syncContents();
        return failed;
    }

    public List<ContentProfile.ContentFile> getUnTrustedContentFiles(ContentProfile profile) {
        return new ArrayList<>();
    }
}
