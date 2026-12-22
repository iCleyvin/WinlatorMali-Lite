package com.winlator.cmod.container;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.winlator.cmod.R;
import com.winlator.cmod.contents.ContentsManager;
import com.winlator.cmod.core.Callback;
import com.winlator.cmod.core.FileUtils;
import com.winlator.cmod.core.MSLink;
import com.winlator.cmod.core.OnExtractFileListener;
import com.winlator.cmod.core.TarCompressorUtils;
import com.winlator.cmod.core.WineInfo;
import com.winlator.cmod.xenvironment.ImageFs;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.net.HttpURLConnection;
import java.net.URL;
import java.io.InputStream;
import java.io.FileOutputStream;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.concurrent.Executors;

public class ContainerManager {
    private final ArrayList<Container> containers = new ArrayList<>();
    private final File homeDir;
    private final Context context;

    private boolean isInitialized = false; // New flag to track initialization

    public ContainerManager(Context context) {
        this.context = context;
        File rootDir = ImageFs.find(context).getRootDir();
        homeDir = new File(rootDir, "home");
        loadContainers();
        isInitialized = true;
    }

    // Check if the ContainerManager is fully initialized
    public boolean isInitialized() {
        return isInitialized;
    }

    public ArrayList<Container> getContainers() {
        return containers;
    }

    public void loadContainers() {
        containers.clear();

        File[] files = homeDir.listFiles();
        if (files != null) {
            for (File file : files) {
                if (file.isDirectory() && file.getName().startsWith(ImageFs.USER + "-")) {
                    int id = -1;
                    try {
                        id = Integer.parseInt(file.getName().replace(ImageFs.USER + "-", ""));

                        Container container = new Container(id, this);
                        container.setRootDir(new File(homeDir, ImageFs.USER + "-" + container.id));

                        File configFile = container.getConfigFile();
                        if (configFile.exists()) {
                            String configStr = FileUtils.readString(configFile);
                            if (configStr != null && !configStr.isEmpty()) {
                                JSONObject data = new JSONObject(configStr);
                                container.loadData(data);
                                containers.add(container);
                            }
                        } else {
                            // Clean up directory if it's empty or has no config
                            File[] contents = file.listFiles();
                            if (contents == null || contents.length == 0) {
                                file.delete();
                            }
                        }
                    } catch (Exception e) {}
                }
            }
        }
        containers.sort(Comparator.comparingInt(c -> c.id));
    }


    public Context getContext() {
        return context;
    }


    public void activateContainer(Container container) {
        container.setRootDir(new File(homeDir, ImageFs.USER+"-"+container.id));
        File file = new File(homeDir, ImageFs.USER);
        file.delete();
        FileUtils.symlink("./"+ImageFs.USER+"-"+container.id, file.getPath());
    }

    // Winlator Mali Lite: why the last createContainer returned null, shown to the player by the caller.
    private volatile String lastError;

    /** Why the last container creation failed, or null. */
    public String getLastError() {
        return lastError;
    }

    public void createContainerAsync(final JSONObject data, ContentsManager contentsManager, Callback<Container> callback) {
        final Handler handler = new Handler();
        Executors.newSingleThreadExecutor().execute(() -> {
            final Container container = createContainer(data, contentsManager);
            handler.post(() -> callback.call(container));
        });
    }

    public void duplicateContainerAsync(Container container, Runnable callback) {
        final Handler handler = new Handler();
        Executors.newSingleThreadExecutor().execute(() -> {
            duplicateContainer(container);
            handler.post(callback);
        });
    }

    public void removeContainerAsync(Container container, Runnable callback) {
        final Handler handler = new Handler();
        Executors.newSingleThreadExecutor().execute(() -> {
            removeContainer(container);
            handler.post(callback);
        });
    }

    // Winlator Mali Lite: a container is built in ".creating-xuser-<id>" and only renamed to "xuser-<id>" once it is
    // complete, settings file included. A creation cut short (the app closed, the phone died) leaves only a staging
    // folder, which the next start removes (StartupCleanup), and never a half-made container in the list.
    public static final String STAGING_PREFIX = ".creating-";
    // Staging folders being written by this process, which the cleanup must not touch.
    private static final java.util.Set<String> stagingInUse = java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    public static boolean isStagingInUse(String name) {
        return stagingInUse.contains(name);
    }

    public File getHomeDir() {
        return homeDir;
    }

    private String freeSpaceNote() {
        return " (free space: " + com.winlator.cmod.core.StringUtils.formatBytes(homeDir.getUsableSpace()) + ")";
    }

    private File beginStaging(int id) {
        File stagingDir = new File(homeDir, STAGING_PREFIX + ImageFs.USER + "-" + id);
        stagingInUse.add(stagingDir.getName());
        if (stagingDir.exists()) FileUtils.delete(stagingDir);
        if (!stagingDir.mkdirs()) {
            lastError = "Could not create the folder " + stagingDir + freeSpaceNote();
            return null;
        }
        return stagingDir;
    }

    // Writes the settings file in the staging folder, then moves the folder into place in one step.
    private boolean finishStaging(Container container, File stagingDir, File containerDir) {
        container.saveData();
        File config = container.getConfigFile();
        if (!config.isFile() || config.length() == 0) {
            lastError = "Could not write the container's settings file " + config + freeSpaceNote();
            return false;
        }
        if (containerDir.exists()) {
            lastError = containerDir + " already exists, so the new container was not put there.";
            return false;
        }
        if (!stagingDir.renameTo(containerDir)) {
            lastError = "Could not move " + stagingDir + " to " + containerDir;
            return false;
        }
        container.setRootDir(containerDir);
        return true;
    }

    private void endStaging(File stagingDir) {
        if (stagingDir == null) return;
        if (stagingDir.exists() && !FileUtils.delete(stagingDir))
            Log.e("ContainerManager", "Could not remove " + stagingDir + "; it is removed at the next start");
        stagingInUse.remove(stagingDir.getName());
    }

    private Container createContainer(JSONObject data, ContentsManager contentsManager) {
        lastError = null;
        File stagingDir = null;
        try {
            int id = getNextContainerId();
            data.put("id", id);

            if (!data.has("name")) {
                data.put("name", getNextDefaultContainerName());
            }

            File containerDir = new File(homeDir, ImageFs.USER+"-"+id);
            stagingDir = beginStaging(id);
            if (stagingDir == null) return null;

            Container container = new Container(id, this);
            container.setRootDir(stagingDir);
            container.loadData(data);

            container.setWineVersion(data.getString("wineVersion"));

            if (!extractContainerPatternFile(container, container.getWineVersion(), contentsManager, stagingDir, null)) {
                return null;
            }

            // As in Bannerlator: run as administrator (UAC off), so installers and tools that check the elevation
            // token don't refuse to run; Wine leaves EnableLUA=1 in most prefixPacks.
            try (com.winlator.cmod.core.WineRegistryEditor registryEditor = new com.winlator.cmod.core.WineRegistryEditor(new File(stagingDir, ".wine/system.reg"))) {
                registryEditor.setCreateKeyIfNotExist(true);
                registryEditor.setDwordValue("Software\\Microsoft\\Windows\\CurrentVersion\\Policies\\System", "EnableLUA", 0);
            }

            if (!finishStaging(container, stagingDir, containerDir)) return null;
            loadContainers();
            return container;
        } catch (Exception e) {
            Log.e("ContainerManager", "Could not create the container", e);
            lastError = com.winlator.cmod.core.ErrorReport.describe(e) + freeSpaceNote();
        } finally {
            endStaging(stagingDir);
        }
        return null;
    }


    private void duplicateContainer(Container srcContainer) {
        lastError = null;
        File stagingDir = null;
        try {
            int id = getNextContainerId();
            File dstDir = new File(homeDir, ImageFs.USER + "-" + id);
            stagingDir = beginStaging(id);
            if (stagingDir == null) return;

            if (!FileUtils.copy(srcContainer.getRootDir(), stagingDir, file -> FileUtils.chmod(file, 0771))) {
                lastError = "Could not copy " + srcContainer.getRootDir() + " to " + stagingDir + freeSpaceNote();
                return;
            }
            Container dstContainer = copySettings(srcContainer, id, stagingDir);
            if (finishStaging(dstContainer, stagingDir, dstDir)) loadContainers();
        } finally {
            endStaging(stagingDir);
        }
    }

    private Container copySettings(Container srcContainer, int id, File dstDir) {
        Container dstContainer = new Container(id, this);
        dstContainer.setRootDir(dstDir);
        dstContainer.setName(srcContainer.getName() + " (" + context.getString(R.string._copy) + ")");
        dstContainer.setScreenSize(srcContainer.getScreenSize());
        dstContainer.setEnvVars(srcContainer.getEnvVars());
        dstContainer.setCPUList(srcContainer.getCPUList());
        dstContainer.setCPUListWoW64(srcContainer.getCPUListWoW64());
        dstContainer.setGraphicsDriver(srcContainer.getGraphicsDriver());
        dstContainer.setDXWrapper(srcContainer.getDXWrapper());
        dstContainer.setDXWrapperConfig(srcContainer.getDXWrapperConfig());
        dstContainer.setAudioDriver(srcContainer.getAudioDriver());
        dstContainer.setWinComponents(srcContainer.getWinComponents());
        dstContainer.setDrives(srcContainer.getDrives());
        dstContainer.setShowFPS(srcContainer.isShowFPS());
        dstContainer.setStartupSelection(srcContainer.getStartupSelection());
        dstContainer.setBox64Preset(srcContainer.getBox64Preset());
        dstContainer.setDesktopTheme(srcContainer.getDesktopTheme());
        dstContainer.setWineVersion(srcContainer.getWineVersion());
        return dstContainer;
    }


    private void removeContainer(Container container) {
        lastError = null;
        if (!FileUtils.delete(container.getRootDir()))
            lastError = "Could not delete everything in " + container.getRootDir() + ": a file there is in use or cannot be removed. "
                + "Close any game using it and try again.";
        loadContainers();
    }

    public ArrayList<Shortcut> loadShortcuts() {
        ArrayList<Shortcut> shortcuts = new ArrayList<>();
        for (Container container : containers) {
            File desktopDir = container.getDesktopDir();
            ArrayList<File> files = new ArrayList<>();
            if (desktopDir.exists())
                files.addAll(Arrays.asList(desktopDir.listFiles()));
            if (files != null) {
                for (File file : files) {
                    String fileName = file.getName();
                    if (fileName.endsWith(".lnk")) {
                        String filePath = file.getPath();
                        File desktopFile = new File(filePath.substring(0, filePath.lastIndexOf(".")) + ".desktop");
                        if (!desktopFile.exists()) {
                            MSLink.createDesktopFile(file, context);
                            shortcuts.add(new Shortcut(container, desktopFile));
                        }
                    }
                    else if (fileName.endsWith(".desktop")) shortcuts.add(new Shortcut(container, file));
                }
            }
        }

        shortcuts.sort(Comparator.comparing(a -> a.name));
        return shortcuts;
    }

    public String getNextDefaultContainerName() {
        String baseName = context.getString(R.string.container) + "-";
        int number = 1;
        while (true) {
            String name = baseName + number;
            boolean exists = false;
            for (Container c : containers) {
                if (c.getName().equalsIgnoreCase(name)) {
                    exists = true;
                    break;
                }
            }
            if (!exists) return name;
            number++;
        }
    }

    public int getNextContainerId() {
        int id = 1;
        while (true) {
            File file = new File(homeDir, ImageFs.USER + "-" + id);
            String stagingName = STAGING_PREFIX + ImageFs.USER + "-" + id;
            // A staging folder with a settings file is a finished container still to be moved into place: keep its id.
            boolean stagingTaken = isStagingInUse(stagingName) || new File(homeDir, stagingName + "/.container").exists();
            if (!file.exists() && !stagingTaken) return id;
            
            // Check if it's a "ghost" directory (exists but no config)
            if (file.isDirectory()) {
                File configFile = new File(file, ".container");
                if (!configFile.exists()) {
                    // Only delete if it's truly empty. If it has files, we skip it to be safe.
                    File[] contents = file.listFiles();
                    if (contents == null || contents.length == 0) {
                        file.delete();
                        if (!stagingTaken) return id;
                    }
                }
            }
            id++;
        }
    }

    public Container getContainerById(int id) {
        for (Container container : containers) if (container.id == id) return container;
        return null;
    }

    // From Bannerlator: the Wine layer's PE files into the prefix. Creation never overwrites an existing file; the
    // in-place layer update (refreshCommonDlls) overwrites only files still carrying Wine's builtin marker.
    private void extractCommonDlls(WineInfo wineInfo, String srcName, String dstName, File containerDir, OnExtractFileListener onExtractFileListener) {
        if (wineInfo == null || wineInfo.path == null || wineInfo.path.isEmpty()) return;
        copyLayerDlls(new File(wineInfo.path), wineInfo.isArm64EC(), srcName, dstName, containerDir, false, onExtractFileListener);
    }

    static int copyLayerDlls(File layerDir, boolean arm64ec, String srcName, String dstName, File containerDir, boolean overwriteBuiltins, OnExtractFileListener onExtractFileListener) {
        File srcDir = new File(layerDir, "lib/wine/" + srcName);

        File[] srcfiles = srcDir.listFiles(file -> file.isFile());
        if (srcfiles == null) return 0;

        int written = 0;
        for (File file : srcfiles) {
            String dllName = file.getName();
            if (dllName.equals("iexplore.exe") && arm64ec && srcName.equals("aarch64-windows"))
                file = new File(layerDir, "lib/wine/i386-windows/iexplore.exe");
            if (dllName.equals("tabtip.exe") || dllName.equals("icu.dll"))
                continue;
            File dstFile = new File(containerDir, ".wine/drive_c/windows/" + dstName + "/" + dllName);
            if (dstFile.exists()) {
                if (!overwriteBuiltins || !isWineBuiltinPe(dstFile)) continue;
            }
            if (onExtractFileListener != null) {
                dstFile = onExtractFileListener.onExtractFile(dstFile, 0);
                if (dstFile == null) continue;
            }
            if (FileUtils.copy(file, dstFile)) written++;
        }
        return written;
    }

    /** Layer-update refresh of system32 + syswow64 from {@code layerDir}, as in Bannerlator. */
    public static int refreshCommonDlls(File layerDir, boolean arm64ec, File containerDir) {
        int written = copyLayerDlls(layerDir, arm64ec, arm64ec ? "aarch64-windows" : "x86_64-windows", "system32", containerDir, true, null);
        written += copyLayerDlls(layerDir, arm64ec, "i386-windows", "syswow64", containerDir, true, null);
        return written;
    }

    /** True when {@code file} is a PE whose DOS stub carries winebuild's marker (a copy the layer itself produced). */
    public static boolean isWineBuiltinPe(File file) {
        byte[] head = new byte[256];
        int n;
        try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
            n = in.read(head);
        } catch (java.io.IOException e) {
            return false;
        }
        if (n < 64 || head[0] != 'M' || head[1] != 'Z') return false;
        String stub = new String(head, 0, n, java.nio.charset.StandardCharsets.ISO_8859_1);
        return stub.contains("Wine builtin DLL") || stub.contains("Wine placeholder DLL");
    }

    public static String getPatternUrlForWineVersion(String wineVersion) {
        if (wineVersion == null) return null;
        String lower = wineVersion.toLowerCase(Locale.US);
        if (lower.contains("proton-9.0-arm64ec") || lower.contains("proton-9-arm64ec")) {
            return "https://github.com/GunaCharanTeja/Winlator-Extras/releases/download/proton-9-arm64ec/proton-9.0-arm64ec_container_pattern.tzst";
        } else if (lower.contains("proton-10-arm64ec") || lower.contains("proton-10.0-4-arm64ec") || lower.contains("proton-10")) {
            return "https://github.com/GunaCharanTeja/Winlator-Extras/releases/download/Sd/proton-10-arm64ec_container_pattern.tzst";
        } else if (lower.contains("proton-9.0-x86_64") || lower.contains("proton-9-x86_64")) {
            return "https://github.com/GunaCharanTeja/Winlator-Extras/releases/download/Sd/proton-9.0-x86_64_container_pattern.tzst";
        }
        return null;
    }

    private static File downloadContainerPatternSync(Context context, String urlStr, String versionName) {
        try {
            File patternsDir = new File(context.getFilesDir(), "contents/patterns");
            if (!patternsDir.exists()) patternsDir.mkdirs();
            File dest = new File(patternsDir, versionName + "_container_pattern.tzst");

            URL url = new URL(urlStr);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 WinlatorMali");
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);

            int status = conn.getResponseCode();
            if (status == HttpURLConnection.HTTP_MOVED_TEMP || status == HttpURLConnection.HTTP_MOVED_PERM || status == 307 || status == 308) {
                String newUrl = conn.getHeaderField("Location");
                conn = (HttpURLConnection) new URL(newUrl).openConnection();
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 WinlatorMali");
            }

            try (InputStream is = conn.getInputStream(); FileOutputStream fos = new FileOutputStream(dest)) {
                byte[] buffer = new byte[65536];
                int read;
                while ((read = is.read(buffer)) != -1) {
                    fos.write(buffer, 0, read);
                }
            }
            if (dest.exists() && dest.length() > 0) {
                return dest;
            }
        } catch (Exception e) {
            Log.e("ContainerManager", "Failed to download pattern for " + versionName, e);
        }
        return null;
    }

    private void ensureWineRegistryExists(File containerDir) {
        File wineDir = new File(containerDir, ".wine");
        if (!wineDir.exists()) wineDir.mkdirs();

        File systemReg = new File(wineDir, "system.reg");
        if (!systemReg.exists() || systemReg.length() == 0) {
            FileUtils.writeString(systemReg, "WINE REGISTRY Version 2\n;; All keys relative to \\\\Machine\n\n#arch=win64\n\n");
        }

        File userReg = new File(wineDir, "user.reg");
        if (!userReg.exists() || userReg.length() == 0) {
            FileUtils.writeString(userReg, "WINE REGISTRY Version 2\n;; All keys relative to \\\\User\n\n#arch=win64\n\n");
        }

        File userDefReg = new File(wineDir, "userdef.reg");
        if (!userDefReg.exists() || userDefReg.length() == 0) {
            FileUtils.writeString(userDefReg, "WINE REGISTRY Version 2\n;; All keys relative to \\\\User\n\n#arch=win64\n\n");
        }

        File dosdevices = new File(wineDir, "dosdevices");
        if (!dosdevices.exists()) dosdevices.mkdirs();

        File driveC = new File(wineDir, "drive_c");
        if (!driveC.exists()) driveC.mkdirs();

        File windows = new File(driveC, "windows");
        if (!windows.exists()) windows.mkdirs();

        File system32 = new File(windows, "system32");
        if (!system32.exists()) system32.mkdirs();

        File syswow64 = new File(windows, "syswow64");
        if (!syswow64.exists()) syswow64.mkdirs();
    }

    // As in Bannerlator: the Wine/Proton layer's own prefix (a bundled <wineVersion>_container_pattern.tzst, else the
    // layer's prefixPack.txz), then that layer's PE files. No other version's pattern, no fabricated registry: a prefix
    // built from another Wine (or an arm64ec pattern under x86_64 Wine) misbehaves in ways that are hard to trace.
    public boolean extractContainerPatternFile(Container container, String wineVersion, ContentsManager contentsManager, File containerDir, OnExtractFileListener onExtractFileListener) {
        WineInfo wineInfo = WineInfo.fromIdentifier(context, contentsManager, wineVersion);
        String containerPattern = wineVersion + "_container_pattern.tzst";
        // Each place a prefix can come from, with why it failed, so a failure names the real cause (a damaged
        // archive or a full disk, not only "missing").
        StringBuilder tried = new StringBuilder();
        boolean result = TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, context, containerPattern, containerDir, onExtractFileListener);
        if (!result) tried.append("\n- ").append(TarCompressorUtils.getLastError());

        if (!result) {
            File containerPatternFile = new File(wineInfo.path + "/prefixPack.txz");
            result = TarCompressorUtils.extract(TarCompressorUtils.Type.XZ, containerPatternFile, containerDir);
            if (!result) tried.append("\n- ").append(TarCompressorUtils.getLastError());
        }
        // The same layer's own pattern as WineDownloader stores it next to a downloaded build.
        for (String name : new String[]{"prefixPack.tzst", "container_pattern.tzst"}) {
            File own = new File(wineInfo.path, name);
            if (!result && own.isFile()) {
                result = TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, own, containerDir, onExtractFileListener);
                if (!result) tried.append("\n- ").append(TarCompressorUtils.getLastError());
            }
        }
        if (!result) lastError = "No usable Wine prefix for " + wineVersion + ". Tried:" + tried
                + "\nReinstall this Wine version from Contents, or pick another one." + freeSpaceNote();

        if (result) {
            if (wineInfo.isArm64EC())
                extractCommonDlls(wineInfo, "aarch64-windows", "system32", containerDir, onExtractFileListener); // arm64ec only
            else
                extractCommonDlls(wineInfo, "x86_64-windows", "system32", containerDir, onExtractFileListener);

            extractCommonDlls(wineInfo, "i386-windows", "syswow64", containerDir, onExtractFileListener);
        }
        else Log.e("ContainerManager", "No prefix for " + wineVersion + ": neither " + containerPattern + " nor " + wineInfo.path + "/prefixPack.txz");

        return result;
    }

    public Container getContainerForShortcut(Shortcut shortcut) {
        // Search for the container by its ID
        for (Container container : containers) {
            if (container.id == shortcut.getContainerId()) {
                return container;
            }
        }
        return null;  // Return null if no matching container is found
    }

    // Utility method to run on UI thread
    private void runOnUiThread(Runnable action) {
        new Handler(Looper.getMainLooper()).post(action);
    }



}
